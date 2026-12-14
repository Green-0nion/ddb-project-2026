package transaction.rm;

import lockmgr.LockManager;
import transaction.InvalidTransactionException;
import transaction.StockManager;
import transaction.TransactionAbortedException;
import transaction.model.StockItem;

import java.io.Serializable;
import java.rmi.RemoteException;
import java.util.HashMap;
import java.util.Map;

/**
 * Resource manager for FLIGHTS, HOTELS and CARS. The three tables differ only
 * in their name, so one implementation serves all of them.
 */
public class StockResourceManager extends AbstractResourceManager<HashMap<String, StockItem>>
        implements StockManager {

    public StockResourceManager(String name) throws RemoteException {
        super(name, new HashMap<String, StockItem>());
    }

    @Override
    protected void applyChanges(HashMap<String, StockItem> state, Map<String, Serializable> changes) {
        for (Map.Entry<String, Serializable> entry : changes.entrySet()) {
            StockItem item = (StockItem) entry.getValue();
            if (item.isDeleted()) {
                state.remove(entry.getKey());
            } else {
                state.put(entry.getKey(), item);
            }
        }
    }

    @Override
    public int queryNumAvailable(int xid, String key)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (key == null) {
            return -1;
        }
        TransactionContext ctx = beginOperation(xid, key, LockManager.READ);
        synchronized (ctx) {
            StockItem item = view(ctx, key);
            return item == null ? -1 : item.getAvailable();
        }
    }

    @Override
    public int queryPrice(int xid, String key)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (key == null) {
            return -1;
        }
        TransactionContext ctx = beginOperation(xid, key, LockManager.READ);
        synchronized (ctx) {
            StockItem item = view(ctx, key);
            return item == null ? -1 : item.getPrice();
        }
    }

    @Override
    public boolean addResource(int xid, String key, int num, int price)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (key == null || num < 0) {
            return false;
        }
        TransactionContext ctx = beginOperation(xid, key, LockManager.WRITE);
        synchronized (ctx) {
            StockItem item = writable(ctx, key);
            item.setTotal(item.getTotal() + num);
            item.setAvailable(item.getAvailable() + num);
            if (price >= 0) {
                item.setPrice(price);
            }
            return true;
        }
    }

    @Override
    public boolean deleteResource(int xid, String key, int num)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (key == null || num < 0) {
            return false;
        }
        TransactionContext ctx = beginOperation(xid, key, LockManager.WRITE);
        synchronized (ctx) {
            StockItem item = view(ctx, key);
            if (item == null || item.getAvailable() < num) {
                return false;
            }
            StockItem writable = writable(ctx, key);
            writable.setTotal(writable.getTotal() - num);
            writable.setAvailable(writable.getAvailable() - num);
            return true;
        }
    }

    @Override
    public boolean deleteAll(int xid, String key)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (key == null) {
            return false;
        }
        TransactionContext ctx = beginOperation(xid, key, LockManager.WRITE);
        synchronized (ctx) {
            StockItem item = view(ctx, key);
            if (item == null || item.getAvailable() < item.getTotal()) {
                return false; // unknown key, or at least one unit is reserved
            }
            writable(ctx, key).markDeleted();
            return true;
        }
    }

    @Override
    public boolean reserveOne(int xid, String key)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        return reserveOneWithPrice(xid, key) >= 0;
    }

    @Override
    public int reserveOneWithPrice(int xid, String key)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (key == null) {
            return -1;
        }
        TransactionContext ctx = beginOperation(xid, key, LockManager.WRITE);
        synchronized (ctx) {
            StockItem item = view(ctx, key);
            if (item == null || item.getAvailable() <= 0) {
                return -1;
            }
            int price = item.getPrice();
            StockItem writable = writable(ctx, key);
            writable.setAvailable(writable.getAvailable() - 1);
            return price;
        }
    }

    @Override
    public void cancelOne(int xid, String key)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (key == null) {
            return;
        }
        TransactionContext ctx = beginOperation(xid, key, LockManager.WRITE);
        synchronized (ctx) {
            StockItem item = view(ctx, key);
            if (item == null) {
                return;
            }
            StockItem writable = writable(ctx, key);
            if (writable.getAvailable() < writable.getTotal()) {
                writable.setAvailable(writable.getAvailable() + 1);
            }
        }
    }

    @Override
    public boolean hasReservations(int xid, String key)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (key == null) {
            return false;
        }
        TransactionContext ctx = beginOperation(xid, key, LockManager.READ);
        synchronized (ctx) {
            StockItem item = view(ctx, key);
            return item != null && item.getAvailable() < item.getTotal();
        }
    }

    // ------------------------------------------------------------------
    // Change buffer helpers; callers hold the context monitor.
    // ------------------------------------------------------------------

    private StockItem view(TransactionContext ctx, String key) {
        Serializable changed = ctx.changes.get(key);
        if (changed != null) {
            StockItem item = (StockItem) changed;
            return item.isDeleted() ? null : item;
        }
        synchronized (stateLock) {
            StockItem item = state.get(key);
            return item == null || item.isDeleted() ? null : item;
        }
    }

    private StockItem writable(TransactionContext ctx, String key) {
        Serializable changed = ctx.changes.get(key);
        if (changed != null) {
            return (StockItem) changed;
        }
        StockItem copy;
        synchronized (stateLock) {
            StockItem committed = state.get(key);
            copy = committed == null || committed.isDeleted()
                    ? new StockItem(key)
                    : committed.copy();
        }
        ctx.changes.put(key, copy);
        return copy;
    }
}