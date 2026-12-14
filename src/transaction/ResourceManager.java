package transaction;

import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * Common part of every resource manager: lifecycle, the participant side of
 * two-phase commit, and failure-injection hooks used by the tests.
 *
 * <p>The business operations live in {@link StockManager} (flights, rooms,
 * cars) and {@link CustomerManager} (customers and their reservations).</p>
 */
public interface ResourceManager extends Remote {

    String getName() throws RemoteException;

    /** Reconnects to the TM and recovers prepared transactions. */
    boolean reconnect() throws RemoteException;

    boolean dieNow() throws RemoteException;

    // ----- participant side of 2PC -----

    /**
     * Durably saves this transaction's changes and votes yes.
     *
     * @return true if the RM is prepared to commit, false if it votes no.
     */
    boolean prepare(int xid) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** Applies the prepared changes and releases all locks. */
    void commit(int xid) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** Discards the transaction's changes and releases all locks. */
    void abort(int xid) throws RemoteException, InvalidTransactionException;

    // ----- failure injection -----

    void setDieAfterEnlist(boolean value) throws RemoteException;

    void setDieBeforePrepare(boolean value) throws RemoteException;

    void setDieAfterPrepare(boolean value) throws RemoteException;

    void setDieBeforeCommit(boolean value) throws RemoteException;

    void setDieBeforeAbort(boolean value) throws RemoteException;

    String RMINameFlights = "RMFlights";
    String RMINameRooms = "RMRooms";
    String RMINameCars = "RMCars";
    String RMINameCustomers = "RMCustomers";
}