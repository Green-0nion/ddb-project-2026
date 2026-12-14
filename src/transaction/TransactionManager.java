package transaction;

import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * Transaction Manager: transaction id allocation, the coordinator side of
 * two-phase commit, and recovery of in-doubt transactions.
 */
public interface TransactionManager extends Remote {

    /** Result of {@link #status(int)}. */
    int STATUS_UNKNOWN = 0;
    int STATUS_ACTIVE = 1;
    int STATUS_COMMITTED = 2;
    int STATUS_ABORTED = 3;

    /** Starts a transaction and returns its id. */
    int start() throws RemoteException;

    /**
     * Runs two-phase commit for the transaction.
     *
     * @throws TransactionAbortedException if a participant voted no, or the
     *                                     transaction was aborted earlier.
     * @throws InvalidTransactionException if the id is unknown or the
     *                                     transaction has already finished.
     */
    boolean commit(int xid) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    void abort(int xid) throws RemoteException, InvalidTransactionException;

    /** Called by a resource manager the first time it joins the transaction. */
    void enlist(int xid, ResourceManager rm) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** Called by a resource manager that must abort locally (e.g. deadlock). */
    void voteAbort(int xid, String rmName) throws RemoteException;

    /** Current state of the transaction, one of the STATUS_* constants. */
    int status(int xid) throws RemoteException;

    /** Re-resolves participant references and retries unfinished decisions. */
    boolean reconnect() throws RemoteException;

    boolean dieNow() throws RemoteException;

    void setDieBeforeCommit(boolean value) throws RemoteException;

    void setDieAfterCommit(boolean value) throws RemoteException;

    String RMIName = "TM";
}