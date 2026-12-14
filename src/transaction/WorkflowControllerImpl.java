package transaction;

import transaction.util.Config;
import transaction.util.RmiUtil;

import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Front end seen by clients. It validates transaction ids, forwards business
 * calls to the right resource manager, and forwards start/commit/abort to the
 * transaction manager. Cross-resource operations (reservation, customer
 * deletion, itineraries) are composed here; atomicity comes from 2PC.
 */
public class WorkflowControllerImpl extends UnicastRemoteObject implements WorkflowController {

    private StockManager rmFlights;
    private StockManager rmRooms;
    private StockManager rmCars;
    private CustomerManager rmCustomers;
    private TransactionManager tm;

    public WorkflowControllerImpl() throws RemoteException {
        super();
        reconnect(); // best effort; a later reconnect() can repair references
    }

    // ------------------------------------------------------------------
    // Transaction interface
    // ------------------------------------------------------------------

    @Override
    public int start() throws RemoteException {
        ensureConnected();
        return tm.start();
    }

    @Override
    public boolean commit(int xid)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        ensureConnected();
        return tm.commit(xid);
    }

    @Override
    public void abort(int xid) throws RemoteException, InvalidTransactionException {
        ensureConnected();
        tm.abort(xid);
    }

    // ------------------------------------------------------------------
    // Administrative interface
    // ------------------------------------------------------------------

    @Override
    public boolean addFlight(int xid, String flightNum, int numSeats, int price)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmFlights.addResource(xid, flightNum, numSeats, price);
    }

    @Override
    public boolean deleteFlight(int xid, String flightNum)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmFlights.deleteAll(xid, flightNum);
    }

    @Override
    public boolean addRooms(int xid, String location, int numRooms, int price)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmRooms.addResource(xid, location, numRooms, price);
    }

    @Override
    public boolean deleteRooms(int xid, String location, int numRooms)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmRooms.deleteResource(xid, location, numRooms);
    }

    @Override
    public boolean addCars(int xid, String location, int numCars, int price)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmCars.addResource(xid, location, numCars, price);
    }

    @Override
    public boolean deleteCars(int xid, String location, int numCars)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmCars.deleteResource(xid, location, numCars);
    }

    @Override
    public boolean newCustomer(int xid, String custName)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmCustomers.newCustomer(xid, custName);
    }

    @Override
    public boolean deleteCustomer(int xid, String custName)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null) {
            return false;
        }
        checkTransaction(xid);
        List<Reservation> reservations = rmCustomers.deleteCustomer(xid, custName);
        if (reservations == null) {
            return false;
        }
        // Cancel in a stable order so concurrent deletions of different
        // customers cannot deadlock on the same stock rows.
        Collections.sort(reservations, (a, b) -> {
            int byType = typeOrder(a.getResvType()) - typeOrder(b.getResvType());
            return byType != 0 ? byType : a.getResvKey().compareTo(b.getResvKey());
        });
        try {
            for (Reservation reservation : reservations) {
                switch (reservation.getResvType()) {
                    case Reservation.RESERVATION_TYPE_FLIGHT:
                        rmFlights.cancelOne(xid, reservation.getResvKey());
                        break;
                    case Reservation.RESERVATION_TYPE_HOTEL:
                        rmRooms.cancelOne(xid, reservation.getResvKey());
                        break;
                    case Reservation.RESERVATION_TYPE_CAR:
                        rmCars.cancelOne(xid, reservation.getResvKey());
                        break;
                    default:
                        break;
                }
            }
        } catch (RemoteException | TransactionAbortedException | InvalidTransactionException e) {
            // The customer row is already deleted in this transaction's buffer;
            // roll everything back instead of leaving a half-applied deletion.
            abortQuietly(xid);
            throw e;
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Query interface
    // ------------------------------------------------------------------

    @Override
    public int queryFlight(int xid, String flightNum)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmFlights.queryNumAvailable(xid, flightNum);
    }

    @Override
    public int queryFlightPrice(int xid, String flightNum)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmFlights.queryPrice(xid, flightNum);
    }

    @Override
    public int queryRooms(int xid, String location)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmRooms.queryNumAvailable(xid, location);
    }

    @Override
    public int queryRoomsPrice(int xid, String location)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmRooms.queryPrice(xid, location);
    }

    @Override
    public int queryCars(int xid, String location)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmCars.queryNumAvailable(xid, location);
    }

    @Override
    public int queryCarsPrice(int xid, String location)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmCars.queryPrice(xid, location);
    }

    @Override
    public int queryCustomerBill(int xid, String custName)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        checkTransaction(xid);
        return rmCustomers.queryBill(xid, custName);
    }

    // ------------------------------------------------------------------
    // Reservation interface
    // ------------------------------------------------------------------

    @Override
    public boolean reserveFlight(int xid, String custName, String flightNum)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null || flightNum == null) {
            return false;
        }
        checkTransaction(xid);
        if (!rmCustomers.lockCustomer(xid, custName)) {
            return false;
        }
        int price = rmFlights.reserveOneWithPrice(xid, flightNum);
        if (price < 0) {
            return false;
        }
        if (!rmCustomers.addReservation(xid, custName,
                Reservation.RESERVATION_TYPE_FLIGHT, flightNum, price)) {
            rmFlights.cancelOne(xid, flightNum);
            return false;
        }
        return true;
    }

    @Override
    public boolean reserveCar(int xid, String custName, String location)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null || location == null) {
            return false;
        }
        checkTransaction(xid);
        if (!rmCustomers.lockCustomer(xid, custName)) {
            return false;
        }
        int price = rmCars.reserveOneWithPrice(xid, location);
        if (price < 0) {
            return false;
        }
        if (!rmCustomers.addReservation(xid, custName,
                Reservation.RESERVATION_TYPE_CAR, location, price)) {
            rmCars.cancelOne(xid, location);
            return false;
        }
        return true;
    }

    @Override
    public boolean reserveRoom(int xid, String custName, String location)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null || location == null) {
            return false;
        }
        checkTransaction(xid);
        if (!rmCustomers.lockCustomer(xid, custName)) {
            return false;
        }
        int price = rmRooms.reserveOneWithPrice(xid, location);
        if (price < 0) {
            return false;
        }
        if (!rmCustomers.addReservation(xid, custName,
                Reservation.RESERVATION_TYPE_HOTEL, location, price)) {
            rmRooms.cancelOne(xid, location);
            return false;
        }
        return true;
    }

    /**
     * Reserves several flights plus an optional car and room. Everything is
     * checked first; if a reservation fails after some units were already
     * taken, the whole transaction is aborted so the itinerary stays
     * all-or-nothing.
     */
    @Override
    public boolean reserveItinerary(int xid, String custName, List flightNumList,
                                    String location, boolean needCar, boolean needRoom)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        if (custName == null || flightNumList == null) {
            return false;
        }

        List<String> flights = new ArrayList<>();
        for (Object flight : flightNumList) {
            if (!(flight instanceof String)) {
                return false;
            }
            flights.add((String) flight);
        }
        Collections.sort(flights); // deterministic lock order across clients

        checkTransaction(xid);
        if (!rmCustomers.lockCustomer(xid, custName)) {
            return false;
        }
        if ((needCar || needRoom) && location == null) {
            return false;
        }

        // Lock order: customer, then flights sorted by key, then rooms, then
        // cars. Every path that touches several resources uses this order.
        for (String flight : flights) {
            int price = rmFlights.reserveOneWithPrice(xid, flight);
            if (price < 0 || !rmCustomers.addReservation(xid, custName,
                    Reservation.RESERVATION_TYPE_FLIGHT, flight, price)) {
                abortQuietly(xid);
                return false;
            }
        }

        if (needRoom) {
            int price = rmRooms.reserveOneWithPrice(xid, location);
            if (price < 0 || !rmCustomers.addReservation(xid, custName,
                    Reservation.RESERVATION_TYPE_HOTEL, location, price)) {
                abortQuietly(xid);
                return false;
            }
        }

        if (needCar) {
            int price = rmCars.reserveOneWithPrice(xid, location);
            if (price < 0 || !rmCustomers.addReservation(xid, custName,
                    Reservation.RESERVATION_TYPE_CAR, location, price)) {
                abortQuietly(xid);
                return false;
            }
        }

        return true;
    }

    // ------------------------------------------------------------------
    // Technical / testing interface
    // ------------------------------------------------------------------

    @Override
    public boolean reconnect() throws RemoteException {
        try {
            TransactionManager newTm = RmiUtil.lookup(TransactionManager.RMIName,
                    Config.port("tm.port"), TransactionManager.class);
            StockManager newFlights = RmiUtil.lookup(ResourceManager.RMINameFlights,
                    RmiUtil.rmPort(ResourceManager.RMINameFlights), StockManager.class);
            StockManager newRooms = RmiUtil.lookup(ResourceManager.RMINameRooms,
                    RmiUtil.rmPort(ResourceManager.RMINameRooms), StockManager.class);
            StockManager newCars = RmiUtil.lookup(ResourceManager.RMINameCars,
                    RmiUtil.rmPort(ResourceManager.RMINameCars), StockManager.class);
            CustomerManager newCustomers = RmiUtil.lookup(ResourceManager.RMINameCustomers,
                    RmiUtil.rmPort(ResourceManager.RMINameCustomers), CustomerManager.class);

            tm = newTm;
            rmFlights = newFlights;
            rmRooms = newRooms;
            rmCars = newCars;
            rmCustomers = newCustomers;

            boolean flightsOk = newFlights.reconnect();
            boolean roomsOk = newRooms.reconnect();
            boolean carsOk = newCars.reconnect();
            boolean customersOk = newCustomers.reconnect();
            boolean tmOk = newTm.reconnect();
            return flightsOk && roomsOk && carsOk && customersOk && tmOk;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean dieNow(String who) throws RemoteException {
        if (TransactionManager.RMIName.equals(who) || "ALL".equals(who)) {
            try {
                tm.dieNow();
            } catch (RemoteException ignored) {
            }
        }
        if (ResourceManager.RMINameFlights.equals(who) || "ALL".equals(who)) {
            try {
                rmFlights.dieNow();
            } catch (RemoteException ignored) {
            }
        }
        if (ResourceManager.RMINameRooms.equals(who) || "ALL".equals(who)) {
            try {
                rmRooms.dieNow();
            } catch (RemoteException ignored) {
            }
        }
        if (ResourceManager.RMINameCars.equals(who) || "ALL".equals(who)) {
            try {
                rmCars.dieNow();
            } catch (RemoteException ignored) {
            }
        }
        if (ResourceManager.RMINameCustomers.equals(who) || "ALL".equals(who)) {
            try {
                rmCustomers.dieNow();
            } catch (RemoteException ignored) {
            }
        }
        if (WorkflowController.RMIName.equals(who) || "ALL".equals(who)) {
            System.exit(1);
        }
        return true;
    }

    @Override
    public boolean dieRMAfterEnlist(String who) throws RemoteException {
        StockManager rm = stockManager(who);
        if (rm == null) {
            return false;
        }
        rm.setDieAfterEnlist(true);
        return true;
    }

    @Override
    public boolean dieRMBeforePrepare(String who) throws RemoteException {
        StockManager rm = stockManager(who);
        if (rm == null) {
            return false;
        }
        rm.setDieBeforePrepare(true);
        return true;
    }

    @Override
    public boolean dieRMAfterPrepare(String who) throws RemoteException {
        StockManager rm = stockManager(who);
        if (rm == null) {
            return false;
        }
        rm.setDieAfterPrepare(true);
        return true;
    }

    @Override
    public boolean dieTMBeforeCommit() throws RemoteException {
        tm.setDieBeforeCommit(true);
        return true;
    }

    @Override
    public boolean dieTMAfterCommit() throws RemoteException {
        tm.setDieAfterCommit(true);
        return true;
    }

    @Override
    public boolean dieRMBeforeCommit(String who) throws RemoteException {
        StockManager rm = stockManager(who);
        if (rm == null) {
            return false;
        }
        rm.setDieBeforeCommit(true);
        return true;
    }

    @Override
    public boolean dieRMBeforeAbort(String who) throws RemoteException {
        StockManager rm = stockManager(who);
        if (rm == null) {
            return false;
        }
        rm.setDieBeforeAbort(true);
        return true;
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private static int typeOrder(int resvType) {
        switch (resvType) {
            case Reservation.RESERVATION_TYPE_FLIGHT:
                return 0;
            case Reservation.RESERVATION_TYPE_HOTEL:
                return 1;
            case Reservation.RESERVATION_TYPE_CAR:
                return 2;
            default:
                return 3;
        }
    }

    private StockManager stockManager(String who) {
        if (ResourceManager.RMINameFlights.equals(who)) {
            return rmFlights;
        }
        if (ResourceManager.RMINameRooms.equals(who)) {
            return rmRooms;
        }
        if (ResourceManager.RMINameCars.equals(who)) {
            return rmCars;
        }
        return null;
    }

    private void ensureConnected() throws RemoteException {
        if (tm == null || rmFlights == null || rmRooms == null
                || rmCars == null || rmCustomers == null) {
            if (!reconnect()) {
                throw new RemoteException("not connected to all components; call reconnect()");
            }
        }
    }

    private void checkTransaction(int xid)
            throws RemoteException, TransactionAbortedException, InvalidTransactionException {
        ensureConnected();
        int status = tm.status(xid);
        if (status == TransactionManager.STATUS_ABORTED) {
            throw new TransactionAbortedException(xid, "transaction was aborted");
        }
        if (status != TransactionManager.STATUS_ACTIVE) {
            throw new InvalidTransactionException(xid, "transaction is not active");
        }
    }

    private void abortQuietly(int xid) {
        try {
            tm.abort(xid);
        } catch (Exception ignored) {
            // the transaction is already being rolled back
        }
    }
}