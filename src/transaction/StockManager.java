package transaction;

import java.rmi.RemoteException;

/**
 * Resource manager for a table of countable resources (flights, rooms, cars).
 * All three tables share the same shape: a key, a unit price, a total count and
 * an available count.
 */
public interface StockManager extends ResourceManager {

    /** Available units, or -1 if the key does not exist. */
    int queryNumAvailable(int xid, String key) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** Price per unit, or -1 if the key does not exist. */
    int queryPrice(int xid, String key) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /**
     * Adds units to an existing entry or creates it. A negative price keeps the
     * current price (and stays 0 for a newly created entry).
     */
    boolean addResource(int xid, String key, int num, int price) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** Removes units from both the total and the available count. */
    boolean deleteResource(int xid, String key, int num) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** Removes an entire entry; fails if any unit is currently reserved. */
    boolean deleteAll(int xid, String key) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** Reserves one unit; fails if none is available. */
    boolean reserveOne(int xid, String key) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /**
     * Reserves one unit under a single write lock and returns its price. This
     * avoids the read-then-upgrade pattern, which two concurrent transactions
     * would turn into a lock upgrade deadlock.
     *
     * @return the price, or -1 if the key does not exist or is sold out.
     */
    int reserveOneWithPrice(int xid, String key) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** Returns one reserved unit (used when a customer is deleted). */
    void cancelOne(int xid, String key) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** True if at least one unit of the entry is reserved. */
    boolean hasReservations(int xid, String key) throws RemoteException, TransactionAbortedException, InvalidTransactionException;
}