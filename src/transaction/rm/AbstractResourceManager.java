package transaction.rm;

import lockmgr.DeadlockException;
import lockmgr.LockManager;
import transaction.InvalidTransactionException;
import transaction.ResourceManager;
import transaction.TransactionAbortedException;
import transaction.TransactionManager;
import transaction.util.Config;
import transaction.util.IoUtil;
import transaction.util.RmiUtil;

import java.io.File;
import java.io.IOException;
import java.io.Serializable;
import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared behaviour of all resource managers:
 *
 * <ul>
 *   <li>per-transaction change buffers and strict two-phase locking,</li>
 *   <li>enlisting with the TM on first use,</li>
 *   <li>the participant side of two-phase commit,</li>
 *   <li>shadow-page persistence (two page files plus a master pointer),</li>
 *   <li>restart recovery of prepared transactions.</li>
 * </ul>
 *
 * <p>Subclasses only define the concrete state type, how changes are applied,
 * and the business operations.</p>
 */
public abstract class AbstractResourceManager<S extends Serializable>
        extends UnicastRemoteObject implements ResourceManager {

    protected final String name;
    protected final File dataDir;
    protected final LockManager lockManager = new LockManager();
    protected final Map<Integer, TransactionContext> activeTransactions = new ConcurrentHashMap<>();

    /** Guards {@link #state}. */
    protected final Object stateLock = new Object();

    /** Committed state; every subclass uses a serializable map. */
    protected S state;

    private final File masterFile;
    private final AtomicBoolean dieAfterEnlist = new AtomicBoolean(false);
    private final AtomicBoolean dieBeforePrepare = new AtomicBoolean(false);
    private final AtomicBoolean dieAfterPrepare = new AtomicBoolean(false);
    private final AtomicBoolean dieBeforeCommit = new AtomicBoolean(false);
    private final AtomicBoolean dieBeforeAbort = new AtomicBoolean(false);

    private volatile TransactionManager tm;
    private volatile boolean recovered = false;
    private int pageCounter = 0;

    /** Writes of one transaction, kept in memory until prepare/commit. */
    protected static final class TransactionContext {
        final int xid;
        final Map<String, Serializable> changes = new HashMap<>();

        TransactionContext(int xid) {
            this.xid = xid;
        }
    }

    protected AbstractResourceManager(String name, S initialState) throws RemoteException {
        super();
        this.name = name;
        this.dataDir = new File(Config.dataDir());
        if (!dataDir.exists() && !dataDir.mkdirs()) {
            throw new RemoteException("cannot create data directory: " + dataDir);
        }
        this.masterFile = new File(dataDir, name + ".master");
        this.state = initialState;
        loadSnapshot();
    }

    // ------------------------------------------------------------------
    // ResourceManager: lifecycle
    // ------------------------------------------------------------------

    @Override
    public String getName() {
        return name;
    }

    @Override
    public boolean reconnect() throws RemoteException {
        try {
            tm = RmiUtil.lookup(TransactionManager.RMIName, Config.port("tm.port"), TransactionManager.class);
            ensureRecovered();
            return true;
        } catch (Exception e) {
            tm = null;
            return false;
        }
    }

    @Override
    public boolean dieNow() throws RemoteException {
        System.exit(1);
        return true;
    }

    @Override
    public void setDieAfterEnlist(boolean value) {
        dieAfterEnlist.set(value);
    }

    @Override
    public void setDieBeforePrepare(boolean value) {
        dieBeforePrepare.set(value);
    }

    @Override
    public void setDieAfterPrepare(boolean value) {
        dieAfterPrepare.set(value);
    }

    @Override
    public void setDieBeforeCommit(boolean value) {
        dieBeforeCommit.set(value);
    }

    @Override
    public void setDieBeforeAbort(boolean value) {
        dieBeforeAbort.set(value);
    }

    // ------------------------------------------------------------------
    // Participant side of 2PC
    // ------------------------------------------------------------------

    @Override
    public boolean prepare(int xid)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (dieBeforePrepare.getAndSet(false)) {
            System.exit(1);
        }

        TransactionContext ctx = activeTransactions.get(xid);
        if (ctx == null) {
            return true; // read-only participant: nothing to persist
        }

        Map<String, Serializable> changes;
        synchronized (ctx) {
            if (ctx.changes.isEmpty()) {
                return true;
            }
            changes = new HashMap<>(ctx.changes);
        }

        try {
            IoUtil.writeObject(txFile(xid), changes);
        } catch (IOException e) {
            return false; // vote no
        }

        if (dieAfterPrepare.getAndSet(false)) {
            System.exit(1);
        }
        return true;
    }

    @Override
    public void commit(int xid)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (dieBeforeCommit.getAndSet(false)) {
            System.exit(1);
        }

        TransactionContext ctx = activeTransactions.remove(xid);
        Map<String, Serializable> changes = null;
        if (ctx != null) {
            synchronized (ctx) {
                changes = new HashMap<>(ctx.changes);
            }
        } else {
            File file = txFile(xid);
            if (file.exists()) {
                try {
                    changes = readChanges(file);
                } catch (Exception e) {
                    throw new RemoteException("cannot read prepared state", e);
                }
            }
        }

        if (changes != null && !changes.isEmpty()) {
            synchronized (stateLock) {
                applyChanges(state, changes);
            }
            try {
                persistSnapshot();
            } catch (IOException e) {
                throw new RemoteException("cannot persist committed state", e);
            }
        }

        deleteQuietly(txFile(xid));
        lockManager.unlockAll(xid);
    }

    @Override
    public void abort(int xid) throws RemoteException, InvalidTransactionException {
        if (dieBeforeAbort.getAndSet(false)) {
            System.exit(1);
        }
        activeTransactions.remove(xid);
        deleteQuietly(txFile(xid));
        lockManager.unlockAll(xid);
    }

    // ------------------------------------------------------------------
    // Helpers for subclasses
    // ------------------------------------------------------------------

    /**
     * Joins the transaction (once), takes the row lock, and returns the
     * transaction's change buffer.
     */
    protected TransactionContext beginOperation(int xid, String key, int lockType)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (!recovered) {
            ensureRecovered();
        }

        TransactionContext ctx = activeTransactions.get(xid);
        if (ctx == null) {
            TransactionContext created = new TransactionContext(xid);
            TransactionContext previous = activeTransactions.putIfAbsent(xid, created);
            if (previous != null) {
                ctx = previous;
            } else {
                try {
                    tm().enlist(xid, this);
                } catch (TransactionAbortedException | InvalidTransactionException e) {
                    activeTransactions.remove(xid);
                    throw e;
                } catch (RemoteException e) {
                    activeTransactions.remove(xid);
                    throw e;
                }
                if (dieAfterEnlist.getAndSet(false)) {
                    System.exit(1);
                }
                ctx = activeTransactions.get(xid);
            }
        }

        if (ctx == null) {
            throw new TransactionAbortedException(xid, name + ": cannot join transaction");
        }

        try {
            if (!lockManager.lock(xid, name + ":" + key, lockType)) {
                localAbort(xid, "cannot lock " + key);
            }
        } catch (DeadlockException e) {
            localAbort(xid, "deadlock on " + key);
        }
        return ctx;
    }

    /** Aborts this transaction locally and tells the TM to do the same globally. */
    protected void localAbort(int xid, String reason) throws TransactionAbortedException {
        activeTransactions.remove(xid);
        deleteQuietly(txFile(xid));
        lockManager.unlockAll(xid);
        try {
            TransactionManager manager = tm;
            if (manager != null) {
                manager.voteAbort(xid, name);
            }
        } catch (RemoteException ignored) {
            // the TM will notice through a failed prepare/commit
        }
        throw new TransactionAbortedException(xid, name + ": " + reason);
    }

    /** Applies a transaction's buffered changes to the committed state. */
    protected abstract void applyChanges(S state, Map<String, Serializable> changes);

    // ------------------------------------------------------------------
    // Shadow-page persistence
    // ------------------------------------------------------------------

    private synchronized void persistSnapshot() throws IOException {
        File page;
        synchronized (stateLock) {
            page = new File(dataDir, name + ".page." + (++pageCounter));
            IoUtil.writeObject(page, state);
        }
        File tmp = new File(dataDir, name + ".master.tmp");
        IoUtil.writeText(tmp, page.getName());
        Files.move(tmp.toPath(), masterFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        cleanupOldPages();
    }

    private void loadSnapshot() {
        pageCounter = highestPageNumberOnDisk();
        if (!masterFile.exists()) {
            return;
        }
        try {
            String pageName = IoUtil.readText(masterFile);
            File page = new File(dataDir, pageName);
            if (!page.exists()) {
                return;
            }
            @SuppressWarnings("unchecked")
            S loaded = (S) IoUtil.readObject(page);
            synchronized (stateLock) {
                state = loaded;
            }
        } catch (Exception e) {
            System.err.println(name + ": cannot load snapshot: " + e.getMessage());
        }
    }

    private int highestPageNumberOnDisk() {
        int highest = 0;
        File[] files = dataDir.listFiles((dir, fileName) -> fileName.startsWith(name + ".page."));
        if (files != null) {
            for (File file : files) {
                highest = Math.max(highest, pageNumber(file.getName()));
            }
        }
        return highest;
    }

    private void cleanupOldPages() {
        File[] files = dataDir.listFiles((dir, fileName) -> fileName.startsWith(name + ".page."));
        if (files == null || files.length <= 2) {
            return;
        }
        Arrays.sort(files, Comparator.comparingInt(file -> pageNumber(file.getName())));
        for (int i = 0; i < files.length - 2; i++) {
            deleteQuietly(files[i]);
        }
    }

    private int pageNumber(String fileName) {
        try {
            return Integer.parseInt(fileName.substring((name + ".page.").length()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------
    // Restart recovery
    // ------------------------------------------------------------------

    private synchronized void ensureRecovered() {
        if (recovered) {
            return;
        }
        TransactionManager manager;
        try {
            manager = tm();
        } catch (RemoteException e) {
            return; // retry on the next operation
        }

        for (File file : listTxFiles()) {
            int xid = xidOf(file);
            if (xid < 0) {
                deleteQuietly(file);
                continue;
            }
            try {
                int status = manager.status(xid);
                if (status == TransactionManager.STATUS_COMMITTED) {
                    Map<String, Serializable> changes = readChanges(file);
                    synchronized (stateLock) {
                        applyChanges(state, changes);
                    }
                    persistSnapshot();
                    deleteQuietly(file);
                } else if (status == TransactionManager.STATUS_ABORTED
                        || status == TransactionManager.STATUS_UNKNOWN) {
                    deleteQuietly(file);
                }
                // STATUS_ACTIVE: the TM has not decided yet; keep the file and
                // wait for the TM to send commit or abort.
            } catch (Exception e) {
                return; // TM or disk not ready yet
            }
        }
        recovered = true;
    }

    private File txFile(int xid) {
        return new File(dataDir, name + ".tx." + xid);
    }

    private File[] listTxFiles() {
        File[] files = dataDir.listFiles((dir, fileName) -> fileName.startsWith(name + ".tx."));
        return files == null ? new File[0] : files;
    }

    private int xidOf(File file) {
        try {
            return Integer.parseInt(file.getName().substring((name + ".tx.").length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Serializable> readChanges(File file) throws Exception {
        return (Map<String, Serializable>) IoUtil.readObject(file);
    }

    private void deleteQuietly(File file) {
        if (file.exists() && !file.delete()) {
            System.err.println(name + ": cannot delete " + file);
        }
    }

    private TransactionManager tm() throws RemoteException {
        TransactionManager current = tm;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (tm == null) {
                try {
                    tm = RmiUtil.lookup(TransactionManager.RMIName,
                            Config.port("tm.port"), TransactionManager.class);
                } catch (Exception e) {
                    throw new RemoteException("transaction manager is not reachable", e);
                }
            }
            return tm;
        }
    }
}