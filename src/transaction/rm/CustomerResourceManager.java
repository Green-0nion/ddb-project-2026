package transaction.rm;

import lockmgr.LockManager;
import transaction.CustomerManager;
import transaction.InvalidTransactionException;
import transaction.Reservation;
import transaction.TransactionAbortedException;
import transaction.model.Customer;

import java.io.Serializable;
import java.rmi.RemoteException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Resource manager for CUSTOMERS and the reservations they hold.
 */
public class CustomerResourceManager extends AbstractResourceManager<HashMap<String, Customer>>
        implements CustomerManager {

    public CustomerResourceManager(String name) throws RemoteException {
        super(name, new HashMap<String, Customer>());
    }

    @Override
    protected void applyChanges(HashMap<String, Customer> state, Map<String, Serializable> changes) {
        for (Map.Entry<String, Serializable> entry : changes.entrySet()) {
            Customer customer = (Customer) entry.getValue();
            if (customer.isDeleted()) {
                state.remove(entry.getKey());
            } else {
                state.put(entry.getKey(), customer);
            }
        }
    }

    @Override
    public boolean newCustomer(int xid, String custName)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null) {
            return false;
        }
        TransactionContext ctx = beginOperation(xid, custName, LockManager.WRITE);
        synchronized (ctx) {
            if (view(ctx, custName) == null) {
                ctx.changes.put(custName, new Customer(custName));
            }
            return true;
        }
    }

    @Override
    public boolean lockCustomer(int xid, String custName)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null) {
            return false;
        }
        TransactionContext ctx = beginOperation(xid, custName, LockManager.WRITE);
        synchronized (ctx) {
            return view(ctx, custName) != null;
        }
    }

    @Override
    public List<Reservation> deleteCustomer(int xid, String custName)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null) {
            return null;
        }
        TransactionContext ctx = beginOperation(xid, custName, LockManager.WRITE);
        synchronized (ctx) {
            Customer customer = view(ctx, custName);
            if (customer == null) {
                return null;
            }
            List<Reservation> reservations = customer.getReservations();
            writable(ctx, custName).markDeleted();
            return reservations;
        }
    }

    @Override
    public boolean addReservation(int xid, String custName, int resvType, String resvKey, int price)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null || resvKey == null) {
            return false;
        }
        TransactionContext ctx = beginOperation(xid, custName, LockManager.WRITE);
        synchronized (ctx) {
            Customer customer = view(ctx, custName);
            if (customer == null || customer.hasReservation(resvType, resvKey)) {
                return false;
            }
            writable(ctx, custName).addReservation(new Reservation(custName, resvType, resvKey, price));
            return true;
        }
    }

    @Override
    public List<Reservation> getReservations(int xid, String custName)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null) {
            return null;
        }
        TransactionContext ctx = beginOperation(xid, custName, LockManager.READ);
        synchronized (ctx) {
            Customer customer = view(ctx, custName);
            return customer == null ? null : customer.getReservations();
        }
    }

    @Override
    public int queryBill(int xid, String custName)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null) {
            return -1;
        }
        TransactionContext ctx = beginOperation(xid, custName, LockManager.READ);
        synchronized (ctx) {
            Customer customer = view(ctx, custName);
            return customer == null ? -1 : customer.totalBill();
        }
    }

    // ------------------------------------------------------------------
    // Change buffer helpers; callers hold the context monitor.
    // ------------------------------------------------------------------

    private Customer view(TransactionContext ctx, String custName) {
        Serializable changed = ctx.changes.get(custName);
        if (changed != null) {
            Customer customer = (Customer) changed;
            return customer.isDeleted() ? null : customer;
        }
        synchronized (stateLock) {
            Customer customer = state.get(custName);
            return customer == null || customer.isDeleted() ? null : customer;
        }
    }

    private Customer writable(TransactionContext ctx, String custName) {
        Serializable changed = ctx.changes.get(custName);
        if (changed != null) {
            return (Customer) changed;
        }
        Customer copy;
        synchronized (stateLock) {
            Customer committed = state.get(custName);
            copy = committed == null || committed.isDeleted()
                    ? new Customer(custName)
                    : committed.copy();
        }
        ctx.changes.put(custName, copy);
        return copy;
    }
}