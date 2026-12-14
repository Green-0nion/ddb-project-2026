package transaction;

import java.rmi.RemoteException;
import java.util.List;

/**
 * Resource manager for CUSTOMERS and their RESERVATIONS.
 */
public interface CustomerManager extends ResourceManager {

    /** Creates the customer; succeeds if it already exists. */
    boolean newCustomer(int xid, String custName) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /**
     * Takes a write lock on the customer row. Reserving for the same customer
     * then reuses that lock instead of upgrading a read lock.
     *
     * @return true if the customer exists, false otherwise.
     */
    boolean lockCustomer(int xid, String custName) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /**
     * Deletes the customer and returns the reservations that were removed, so
     * the workflow controller can release the corresponding stock.
     *
     * @return the removed reservations, or null if the customer does not exist.
     */
    List<Reservation> deleteCustomer(int xid, String custName) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** Adds a reservation; fails if the customer is missing or already holds it. */
    boolean addReservation(int xid, String custName, int resvType, String resvKey, int price) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** All reservations of the customer, or null if the customer does not exist. */
    List<Reservation> getReservations(int xid, String custName) throws RemoteException, TransactionAbortedException, InvalidTransactionException;

    /** Sum of the reservation prices, or -1 if the customer does not exist. */
    int queryBill(int xid, String custName) throws RemoteException, TransactionAbortedException, InvalidTransactionException;
}