package transaction;

import transaction.tm.TmLog;
import transaction.tm.TxRecord;
import transaction.util.Config;
import transaction.util.RmiUtil;

import java.io.File;
import java.io.IOException;
import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Coordinator of centralized two-phase commit.
 *
 * <p>The COMMIT/ABORT decision is forced to the log before any participant is
 * told about it. On restart, unfinished transactions are replayed: a logged
 * commit is pushed to the participants again, everything else is aborted.
 * That is what makes the dieTMBeforeCommit / dieTMAfterCommit tests work.</p>
 */
public class TransactionManagerImpl extends UnicastRemoteObject implements TransactionManager {

    private final Map<Integer, TxRecord> transactions = new ConcurrentHashMap<>();
    private final AtomicInteger nextXid = new AtomicInteger(1);
    private final TmLog log;

    private volatile boolean dieBeforeCommit = false;
    private volatile boolean dieAfterCommit = false;

    public TransactionManagerImpl() throws RemoteException {
        super();
        File dataDir = new File(Config.dataDir());
        if (!dataDir.exists() && !dataDir.mkdirs()) {
            throw new RemoteException("cannot create data directory: " + dataDir);
        }
        try {
            this.log = new TmLog(new File(dataDir, "tm.log"));
        } catch (IOException e) {
            throw new RemoteException("cannot open TM log", e);
        }
        recoverFromLog();
        startRecoveryThread();
    }

    // ------------------------------------------------------------------
    // Transaction lifecycle
    // ------------------------------------------------------------------

    @Override
    public int start() throws RemoteException {
        int xid = nextXid.getAndIncrement();
        transactions.put(xid, new TxRecord(xid));
        try {
            log.append("START " + xid);
        } catch (IOException e) {
            transactions.remove(xid);
            throw new RemoteException("cannot log start", e);
        }
        return xid;
    }

    @Override
    public void enlist(int xid, ResourceManager rm)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        TxRecord rec = transactions.get(xid);
        if (rec == null) {
            throw new InvalidTransactionException(xid, "unknown transaction");
        }
        String name = rm.getName();
        synchronized (rec) {
            if (rec.state == TxRecord.State.COMMITTED) {
                throw new InvalidTransactionException(xid, "already committed");
            }
            if (rec.state == TxRecord.State.ABORTED) {
                throw new TransactionAbortedException(xid, "already aborted");
            }
            if (rec.state != TxRecord.State.ACTIVE) {
                throw new InvalidTransactionException(xid, "commit already in progress");
            }
            if (rec.participants.containsKey(name)) {
                return;
            }
            rec.participants.put(name, rm);
            try {
                log.append("ENLIST " + xid + " " + name);
            } catch (IOException e) {
                rec.participants.remove(name);
                throw new RemoteException("cannot log enlist", e);
            }
        }
    }

    @Override
    public boolean commit(int xid)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        TxRecord rec = transactions.get(xid);
        if (rec == null) {
            throw new InvalidTransactionException(xid, "unknown transaction");
        }

        List<String> names;
        synchronized (rec) {
            if (rec.state == TxRecord.State.COMMITTED) {
                throw new InvalidTransactionException(xid, "already committed");
            }
            if (rec.state == TxRecord.State.ABORTED) {
                throw new TransactionAbortedException(xid, "already aborted");
            }
            if (rec.state != TxRecord.State.ACTIVE) {
                throw new TransactionAbortedException(xid, "commit already in progress");
            }
            rec.state = TxRecord.State.PREPARING;
            names = new ArrayList<>(rec.participants.keySet());
        }

        // ----- phase one: collect votes -----
        boolean allPrepared = true;
        for (String name : names) {
            try {
                ResourceManager rm = participant(rec, name);
                if (!rm.prepare(xid)) {
                    allPrepared = false;
                    break;
                }
            } catch (TransactionAbortedException | InvalidTransactionException | RemoteException e) {
                allPrepared = false;
                break;
            }
        }

        if (!allPrepared) {
            abortInternal(rec);
            throw new TransactionAbortedException(xid, "a participant voted to abort");
        }

        // ----- decision: force it to disk before telling anybody -----
        boolean abortedDuringPrepare;
        synchronized (rec) {
            abortedDuringPrepare = rec.state == TxRecord.State.ABORTED;
            if (!abortedDuringPrepare) {
                if (dieBeforeCommit) {
                    dieBeforeCommit = false;
                    System.exit(1);
                }
                try {
                    log.append("COMMIT " + xid);
                } catch (IOException e) {
                    throw new RemoteException("cannot force commit record", e);
                }
                rec.decisionLogged = true;
                rec.state = TxRecord.State.COMMITTED;
                rec.pending = true;
            }
        }

        if (abortedDuringPrepare) {
            abortInternal(rec);
            throw new TransactionAbortedException(xid, "aborted during prepare");
        }

        if (dieAfterCommit) {
            dieAfterCommit = false;
            System.exit(1);
        }

        // ----- phase two: deliver the decision -----
        boolean allAcknowledged = true;
        for (String name : names) {
            try {
                participant(rec, name).commit(xid);
            } catch (Exception e) {
                allAcknowledged = false;
            }
        }

        if (allAcknowledged) {
            finish(rec);
        }
        return true;
    }

    @Override
    public void abort(int xid) throws RemoteException, InvalidTransactionException {
        TxRecord rec = transactions.get(xid);
        if (rec == null) {
            throw new InvalidTransactionException(xid, "unknown transaction");
        }
        synchronized (rec) {
            if (rec.state == TxRecord.State.COMMITTED) {
                throw new InvalidTransactionException(xid, "already committed");
            }
            if (rec.state == TxRecord.State.ABORTED && !rec.pending) {
                return;
            }
        }
        abortInternal(rec);
    }

    @Override
    public void voteAbort(int xid, String rmName) throws RemoteException {
        TxRecord rec = transactions.get(xid);
        if (rec == null) {
            return;
        }
        synchronized (rec) {
            if (rec.state == TxRecord.State.COMMITTED || rec.state == TxRecord.State.ABORTED) {
                return;
            }
            rec.state = TxRecord.State.ABORTED;
        }
        abortInternal(rec);
    }

    @Override
    public int status(int xid) throws RemoteException {
        TxRecord rec = transactions.get(xid);
        if (rec == null) {
            return STATUS_UNKNOWN;
        }
        switch (rec.state) {
            case COMMITTED:
                return STATUS_COMMITTED;
            case ABORTED:
                return STATUS_ABORTED;
            default:
                return STATUS_ACTIVE;
        }
    }

    @Override
    public boolean reconnect() throws RemoteException {
        boolean ok = true;
        for (TxRecord rec : transactions.values()) {
            for (String name : new ArrayList<>(rec.participants.keySet())) {
                try {
                    refreshParticipant(rec, name);
                } catch (Exception e) {
                    ok = false;
                }
            }
        }
        return ok;
    }

    @Override
    public boolean dieNow() throws RemoteException {
        System.exit(1);
        return true;
    }

    @Override
    public void setDieBeforeCommit(boolean value) {
        dieBeforeCommit = value;
    }

    @Override
    public void setDieAfterCommit(boolean value) {
        dieAfterCommit = value;
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private void abortInternal(TxRecord rec) {
        List<String> names;
        boolean logOk = true;
        synchronized (rec) {
            if (rec.state == TxRecord.State.COMMITTED) {
                return;
            }
            if (!rec.decisionLogged) {
                try {
                    log.append("ABORT " + rec.xid);
                    rec.decisionLogged = true;
                } catch (IOException e) {
                    logOk = false;
                }
            }
            rec.state = TxRecord.State.ABORTED;
            rec.pending = true;
            names = new ArrayList<>(rec.participants.keySet());
        }

        boolean allAcknowledged = true;
        for (String name : names) {
            try {
                participant(rec, name).abort(rec.xid);
            } catch (Exception e) {
                allAcknowledged = false;
            }
        }
        if (allAcknowledged && logOk) {
            finish(rec);
        }
    }

    private void finish(TxRecord rec) {
        synchronized (rec) {
            try {
                log.append("END " + rec.xid);
            } catch (IOException e) {
                return;
            }
            rec.pending = false;
            // Keep the record so late callers still see COMMITTED/ABORTED, but
            // drop the stubs; a completed transaction no longer needs them.
            rec.participants.clear();
        }
    }

    private ResourceManager participant(TxRecord rec, String name) throws RemoteException {
        ResourceManager rm;
        synchronized (rec) {
            rm = rec.participants.get(name);
        }
        if (rm != null) {
            return rm;
        }
        return refreshParticipant(rec, name);
    }

    private ResourceManager refreshParticipant(TxRecord rec, String name) throws RemoteException {
        ResourceManager rm;
        try {
            rm = RmiUtil.lookup(name, RmiUtil.rmPort(name), ResourceManager.class);
        } catch (Exception e) {
            throw new RemoteException("cannot look up " + name, e);
        }
        synchronized (rec) {
            rec.participants.put(name, rm);
        }
        return rm;
    }

    // ------------------------------------------------------------------
    // Restart recovery
    // ------------------------------------------------------------------

    private static final class RecoveredTx {
        final int xid;
        final Set<String> participants = new LinkedHashSet<>();
        String decision;
        boolean finished;

        RecoveredTx(int xid) {
            this.xid = xid;
        }
    }

    private void recoverFromLog() {
        Map<Integer, RecoveredTx> recovered = new LinkedHashMap<>();
        int maxXid = 0;

        for (String line : log.lines()) {
            String[] parts = line.split("\\s+");
            if (parts.length < 2) {
                continue;
            }
            int xid;
            try {
                xid = Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) {
                continue;
            }
            maxXid = Math.max(maxXid, xid);
            RecoveredTx rec = recovered.get(xid);
            if (rec == null) {
                rec = new RecoveredTx(xid);
                recovered.put(xid, rec);
            }
            switch (parts[0]) {
                case "ENLIST":
                    if (parts.length >= 3) {
                        rec.participants.add(parts[2]);
                    }
                    break;
                case "COMMIT":
                    rec.decision = "COMMIT";
                    break;
                case "ABORT":
                    rec.decision = "ABORT";
                    break;
                case "END":
                    rec.finished = true;
                    break;
                default:
                    break;
            }
        }

        nextXid.set(maxXid + 1);

        for (RecoveredTx recoveredTx : recovered.values()) {
            if (recoveredTx.finished) {
                continue;
            }
            TxRecord rec = new TxRecord(recoveredTx.xid);
            for (String name : recoveredTx.participants) {
                rec.participants.put(name, null);
            }
            if ("COMMIT".equals(recoveredTx.decision)) {
                rec.state = TxRecord.State.COMMITTED;
                rec.decisionLogged = true;
            } else {
                // No decision means the coordinator died before deciding, so
                // aborting is always safe.
                rec.state = TxRecord.State.ABORTED;
                rec.decisionLogged = "ABORT".equals(recoveredTx.decision);
            }
            rec.pending = true;
            transactions.put(rec.xid, rec);
        }
    }

    private void startRecoveryThread() {
        Thread thread = new Thread(() -> {
            while (true) {
                try {
                    retryPending();
                } catch (Exception ignored) {
                    // keep retrying; a participant may simply be down
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }, "tm-recovery");
        thread.setDaemon(true);
        thread.start();
    }

    private void retryPending() {
        for (TxRecord rec : new ArrayList<>(transactions.values())) {
            if (!rec.pending) {
                continue;
            }
            TxRecord.State state;
            List<String> names;
            synchronized (rec) {
                state = rec.state;
                if (state != TxRecord.State.COMMITTED && state != TxRecord.State.ABORTED) {
                    continue;
                }
                names = new ArrayList<>(rec.participants.keySet());
            }

            if (state == TxRecord.State.ABORTED && !ensureAbortLogged(rec)) {
                continue;
            }

            boolean allAcknowledged = true;
            for (String name : names) {
                try {
                    ResourceManager rm = refreshParticipant(rec, name);
                    if (state == TxRecord.State.COMMITTED) {
                        rm.commit(rec.xid);
                    } else {
                        rm.abort(rec.xid);
                    }
                } catch (Exception e) {
                    allAcknowledged = false;
                    break;
                }
            }
            if (allAcknowledged) {
                finish(rec);
            }
        }
    }

    private boolean ensureAbortLogged(TxRecord rec) {
        synchronized (rec) {
            if (rec.decisionLogged) {
                return true;
            }
            try {
                log.append("ABORT " + rec.xid);
                rec.decisionLogged = true;
                return true;
            } catch (IOException e) {
                return false;
            }
        }
    }
}