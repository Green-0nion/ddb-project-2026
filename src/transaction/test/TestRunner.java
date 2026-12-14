package transaction.test;

import transaction.InvalidTransactionException;
import transaction.StockManager;
import transaction.TransactionAbortedException;
import transaction.WorkflowController;

import java.rmi.RemoteException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * End-to-end test suite. It starts real processes, exercises the public WC
 * interface, and simulates crashes by killing those processes at each point of
 * two-phase commit.
 *
 * <p>Run from the project directory after {@code scripts/build.sh}:</p>
 *
 * <pre>
 *   bash scripts/test.sh
 * </pre>
 */
public final class TestRunner {

    private static Cluster cluster;
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        String filter = args.length > 0 ? args[0] : "";

        cluster = new Cluster();
        cluster.stopAll();
        cluster.wipeData();
        cluster.clearLogs();

        try {
            cluster.startAll();
            List<Case> cases = new ArrayList<>();
            cases.add(new Case("T1  admin CRUD and commit/abort", TestRunner::testAdminCrud));
            cases.add(new Case("T2  reservation chain and bill", TestRunner::testReservations));
            cases.add(new Case("T3  itinerary atomicity", TestRunner::testItinerary));
            cases.add(new Case("T4  invalid and boundary inputs", TestRunner::testInvalidInputs));
            cases.add(new Case("T5  concurrent reservations", TestRunner::testConcurrency));
            cases.add(new Case("T6  deadlock detection", TestRunner::testDeadlock));
            cases.add(new Case("T7a RM dies after enlist", TestRunner::testRmAfterEnlist));
            cases.add(new Case("T7b RM dies before prepare", TestRunner::testRmBeforePrepare));
            cases.add(new Case("T7c RM dies after prepare", TestRunner::testRmAfterPrepare));
            cases.add(new Case("T7d TM dies before commit decision", TestRunner::testTmBeforeCommit));
            cases.add(new Case("T7e TM dies after commit decision", TestRunner::testTmAfterCommit));
            cases.add(new Case("T7f RM dies before commit", TestRunner::testRmBeforeCommit));
            cases.add(new Case("T7g RM dies before abort", TestRunner::testRmBeforeAbort));
            cases.add(new Case("T7h WC dies and restarts", TestRunner::testWcCrash));
            cases.add(new Case("T8  durability across a full restart", TestRunner::testDurability));

            for (Case testCase : cases) {
                if (testCase.name.startsWith(filter)) {
                    run(testCase);
                }
            }
        } finally {
            cluster.stopAll();
        }

        System.out.println();
        System.out.println("passed: " + passed + ", failed: " + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------
    // T1: administrative operations
    // ------------------------------------------------------------------

    private static void testAdminCrud() throws Exception {
        WorkflowController wc = cluster.wc();
        check(wc.reconnect(), "wc.reconnect");

        int x = wc.start();
        check(wc.addFlight(x, "T1-F1", 10, 100), "add flight");
        check(wc.addFlight(x, "T1-F1", 5, 120), "add seats to existing flight");
        eq(15, wc.queryFlight(x, "T1-F1"), "seats after two adds");
        eq(120, wc.queryFlightPrice(x, "T1-F1"), "price is overwritten");
        check(wc.addFlight(x, "T1-F2", 0, -1), "zero-seat flight");
        eq(0, wc.queryFlightPrice(x, "T1-F2"), "price defaults to 0");
        check(!wc.addFlight(x, "T1-F1", -1, 100), "negative seats rejected");
        check(!wc.addFlight(x, null, 1, 100), "null flight rejected");

        check(wc.addRooms(x, "T1-City", 5, 80), "add rooms");
        check(wc.deleteRooms(x, "T1-City", 2), "delete some rooms");
        eq(3, wc.queryRooms(x, "T1-City"), "rooms after delete");
        check(!wc.deleteRooms(x, "T1-City", 4), "cannot delete more than available");
        check(!wc.deleteRooms(x, "T1-City", -1), "negative delete rejected");

        check(wc.addCars(x, "T1-City", 4, 30), "add cars");
        eq(4, wc.queryCars(x, "T1-City"), "cars after add");

        check(wc.newCustomer(x, "T1-Bob"), "new customer");
        check(wc.newCustomer(x, "T1-Bob"), "new customer is idempotent");
        check(!wc.deleteCustomer(x, "T1-City"), "delete non-customer returns false");
        eq(-1, wc.queryCustomerBill(x, "T1-Nobody"), "unknown customer bill");
        check(!wc.deleteCustomer(x, null), "null customer rejected");
        wc.commit(x);

        int y = wc.start();
        eq(15, wc.queryFlight(y, "T1-F1"), "committed flight visible");
        eq(3, wc.queryRooms(y, "T1-City"), "committed rooms visible");
        check(wc.addFlight(y, "T1-F3", 3, 50), "stage an aborted insert");
        wc.abort(y);

        int z = wc.start();
        eq(-1, wc.queryFlight(z, "T1-F3"), "aborted insert is gone");
        wc.commit(z);
    }

    // ------------------------------------------------------------------
    // T2: one customer, several resources
    // ------------------------------------------------------------------

    private static void testReservations() throws Exception {
        WorkflowController wc = cluster.wc();

        int setup = wc.start();
        check(wc.addFlight(setup, "T2-F1", 5, 200), "add flight");
        check(wc.newCustomer(setup, "T2-Amy"), "new customer");
        wc.commit(setup);

        int x = wc.start();
        check(wc.reserveFlight(x, "T2-Amy", "T2-F1"), "reserve flight");
        eq(4, wc.queryFlight(x, "T2-F1"), "one seat taken");
        eq(200, wc.queryCustomerBill(x, "T2-Amy"), "bill after flight");
        check(!wc.reserveFlight(x, "T2-Amy", "T2-F1"), "duplicate reservation rejected");
        eq(4, wc.queryFlight(x, "T2-F1"), "duplicate did not consume a seat");
        check(!wc.reserveFlight(x, "T2-Nobody", "T2-F1"), "unknown customer");
        check(!wc.reserveFlight(x, "T2-Amy", "T2-Nope"), "unknown flight");
        wc.commit(x);

        int y = wc.start();
        eq(4, wc.queryFlight(y, "T2-F1"), "reservation persisted");
        eq(200, wc.queryCustomerBill(y, "T2-Amy"), "bill persisted");

        check(wc.addRooms(y, "T2-City", 2, 50), "add rooms");
        check(wc.addCars(y, "T2-City", 2, 30), "add cars");
        check(wc.reserveRoom(y, "T2-Amy", "T2-City"), "reserve room");
        check(wc.reserveCar(y, "T2-Amy", "T2-City"), "reserve car");
        eq(280, wc.queryCustomerBill(y, "T2-Amy"), "bill sums all reservations");
        wc.commit(y);

        int z = wc.start();
        check(wc.deleteCustomer(z, "T2-Amy"), "delete customer");
        wc.commit(z);

        int w = wc.start();
        eq(-1, wc.queryCustomerBill(w, "T2-Amy"), "customer removed");
        eq(5, wc.queryFlight(w, "T2-F1"), "flight seat returned");
        eq(2, wc.queryRooms(w, "T2-City"), "room returned");
        eq(2, wc.queryCars(w, "T2-City"), "car returned");
        wc.commit(w);
    }

    // ------------------------------------------------------------------
    // T3: multi-resource itinerary
    // ------------------------------------------------------------------

    private static void testItinerary() throws Exception {
        WorkflowController wc = cluster.wc();

        int setup = wc.start();
        check(wc.addFlight(setup, "T3-A", 2, 100), "add flight A");
        check(wc.addFlight(setup, "T3-B", 2, 150), "add flight B");
        check(wc.addRooms(setup, "T3-H", 2, 70), "add rooms");
        check(wc.addCars(setup, "T3-H", 3, 40), "add cars");
        check(wc.newCustomer(setup, "T3-Carl"), "new customer");
        check(wc.newCustomer(setup, "T3-Dana"), "second customer");
        wc.commit(setup);

        int x = wc.start();
        check(wc.reserveItinerary(x, "T3-Carl", Arrays.asList("T3-B", "T3-A"),
                "T3-H", true, true), "reserve full itinerary");
        eq(360, wc.queryCustomerBill(x, "T3-Carl"), "itinerary bill");
        eq(1, wc.queryFlight(x, "T3-A"), "flight A after itinerary");
        eq(1, wc.queryFlight(x, "T3-B"), "flight B after itinerary");
        eq(1, wc.queryRooms(x, "T3-H"), "room after itinerary");
        eq(2, wc.queryCars(x, "T3-H"), "car after itinerary");
        wc.commit(x);

        // A duplicate flight in the same customer aborts the whole itinerary.
        int y = wc.start();
        check(!wc.reserveItinerary(y, "T3-Carl", Arrays.asList("T3-A"),
                null, false, false), "duplicate itinerary rejected");
        expectThrows(TransactionAbortedException.class,
                () -> wc.queryFlight(y, "T3-A"), "itinerary aborted the transaction");

        int z = wc.start();
        eq(1, wc.queryFlight(z, "T3-A"), "partial itinerary rolled back");
        wc.commit(z);

        // A missing flight is discovered while reserving; the transaction is
        // aborted, and no earlier unit is consumed.
        int u = wc.start();
        check(!wc.reserveItinerary(u, "T3-Dana", Arrays.asList("T3-NOPE"),
                null, false, false), "unknown flight fails");
        expectThrows(TransactionAbortedException.class,
                () -> wc.queryFlight(u, "T3-A"), "failed itinerary aborted");

        int v = wc.start();
        eq(1, wc.queryFlight(v, "T3-A"), "unknown flight consumed nothing");
        eq(1, wc.queryFlight(v, "T3-B"), "unknown flight consumed nothing (B)");
        wc.commit(v);

        // A missing room aborts after the flight was already taken.
        int w = wc.start();
        check(!wc.reserveItinerary(w, "T3-Dana", Arrays.asList("T3-B"),
                "T3-Empty", true, true), "missing room fails");
        expectThrows(TransactionAbortedException.class,
                () -> wc.queryFlight(w, "T3-A"), "failed itinerary aborted (room)");

        int check = wc.start();
        eq(1, wc.queryFlight(check, "T3-A"), "room failure rolled back flight A");
        eq(1, wc.queryFlight(check, "T3-B"), "room failure rolled back flight B");
        eq(1, wc.queryRooms(check, "T3-H"), "room count unchanged");
        eq(2, wc.queryCars(check, "T3-H"), "car count unchanged");
        wc.commit(check);
    }

    // ------------------------------------------------------------------
    // T4: invalid input and transaction states
    // ------------------------------------------------------------------

    private static void testInvalidInputs() throws Exception {
        WorkflowController wc = cluster.wc();

        expectThrows(InvalidTransactionException.class,
                () -> wc.queryFlight(-1, "whatever"), "negative xid is not active");

        int x = wc.start();
        check(!wc.addFlight(x, "T4-F1", -5, 100), "negative seats");
        check(!wc.addFlight(x, null, 1, 100), "null flight");
        check(!wc.deleteFlight(x, "T4-Missing"), "delete missing flight");
        check(!wc.deleteRooms(x, "T4-Missing", 1), "delete missing rooms");
        check(!wc.deleteCars(x, "T4-Missing", 1), "delete missing cars");
        eq(-1, wc.queryFlight(x, null), "null flight query");
        eq(-1, wc.queryRooms(x, "T4-Missing"), "unknown rooms");
        eq(-1, wc.queryCarsPrice(x, "T4-Missing"), "unknown car price");
        eq(-1, wc.queryCustomerBill(x, null), "null customer");
        check(!wc.newCustomer(x, null), "null customer creation");
        check(!wc.reserveFlight(x, null, "T4-F1"), "null customer reservation");
        check(!wc.reserveRoom(x, "T4-A", null), "null location reservation");

        check(wc.addFlight(x, "T4-F1", 2, 100), "add flight");
        check(wc.newCustomer(x, "T4-A"), "add customer");
        check(wc.reserveFlight(x, "T4-A", "T4-F1"), "reserve flight");
        wc.commit(x);

        int y = wc.start();
        check(!wc.deleteFlight(y, "T4-F1"), "cannot delete a reserved flight");
        wc.commit(y);

        int z = wc.start();
        check(wc.deleteCustomer(z, "T4-A"), "remove customer");
        wc.commit(z);

        int w = wc.start();
        check(wc.deleteFlight(w, "T4-F1"), "delete unreserved flight");
        wc.commit(w);

        expectThrows(InvalidTransactionException.class,
                () -> wc.commit(987654), "commit unknown xid");
        expectThrows(InvalidTransactionException.class,
                () -> wc.abort(987654), "abort unknown xid");

        int done = wc.start();
        wc.commit(done);
        expectThrows(InvalidTransactionException.class,
                () -> wc.queryFlight(done, "T4-F1"), "query after commit");

        int aborted = wc.start();
        wc.abort(aborted);
        expectThrows(TransactionAbortedException.class,
                () -> wc.queryFlight(aborted, "T4-F1"), "query after abort");
    }

    // ------------------------------------------------------------------
    // T5: concurrency
    // ------------------------------------------------------------------

    private static void testConcurrency() throws Exception {
        WorkflowController wc = cluster.wc();

        int setup = wc.start();
        check(wc.addFlight(setup, "T5-LAST", 1, 100), "one-seat flight");
        check(wc.newCustomer(setup, "T5-A"), "customer A");
        check(wc.newCustomer(setup, "T5-B"), "customer B");
        wc.commit(setup);

        final WorkflowController shared = wc;
        final CountDownLatch gate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Boolean> first = pool.submit(() -> {
            int xid = shared.start();
            gate.await();
            boolean ok = shared.reserveFlight(xid, "T5-A", "T5-LAST");
            shared.commit(xid);
            return ok;
        });
        Future<Boolean> second = pool.submit(() -> {
            int xid = shared.start();
            gate.await();
            boolean ok = shared.reserveFlight(xid, "T5-B", "T5-LAST");
            shared.commit(xid);
            return ok;
        });
        gate.countDown();
        boolean a = first.get(30, TimeUnit.SECONDS);
        boolean b = second.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        check(a ^ b, "exactly one of two concurrent reservations wins");

        int check1 = wc.start();
        eq(0, wc.queryFlight(check1, "T5-LAST"), "only one seat was sold");
        int billA = wc.queryCustomerBill(check1, "T5-A");
        int billB = wc.queryCustomerBill(check1, "T5-B");
        eq(100, Math.max(billA, billB), "winner pays once");
        eq(0, Math.min(billA, billB), "loser has no bill");
        wc.commit(check1);

        // Many reservations of distinct seats all succeed and conserve stock.
        int setup2 = wc.start();
        check(wc.addFlight(setup2, "T5-MANY", 5, 10), "five-seat flight");
        for (int i = 0; i < 5; i++) {
            check(wc.newCustomer(setup2, "T5-C" + i), "customer " + i);
        }
        wc.commit(setup2);

        ExecutorService pool2 = Executors.newFixedThreadPool(5);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            final int index = i;
            results.add(pool2.submit(() -> {
                int xid = shared.start();
                boolean ok = shared.reserveFlight(xid, "T5-C" + index, "T5-MANY");
                shared.commit(xid);
                return ok;
            }));
        }
        int successes = 0;
        for (Future<Boolean> result : results) {
            if (result.get(30, TimeUnit.SECONDS)) {
                successes++;
            }
        }
        pool2.shutdown();
        eq(5, successes, "all five seats sold");

        int check2 = wc.start();
        eq(0, wc.queryFlight(check2, "T5-MANY"), "no seats left");
        int total = 0;
        for (int i = 0; i < 5; i++) {
            total += Math.max(0, wc.queryCustomerBill(check2, "T5-C" + i));
        }
        eq(50, total, "bills add up to five seats");
        wc.commit(check2);
    }

    // ------------------------------------------------------------------
    // T6: deadlock
    // ------------------------------------------------------------------

    private static void testDeadlock() throws Exception {
        WorkflowController wc = cluster.wc();
        StockManager flights = cluster.stock(Cluster.FLIGHTS);
        StockManager rooms = cluster.stock(Cluster.ROOMS);

        int setup = wc.start();
        check(wc.addFlight(setup, "T6-F", 5, 100), "deadlock flight");
        check(wc.addRooms(setup, "T6-H", 5, 50), "deadlock rooms");
        wc.commit(setup);

        final int x1 = wc.start();
        final int x2 = wc.start();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Boolean> one = pool.submit(() -> {
            try {
                if (!flights.reserveOne(x1, "T6-F")) {
                    return false;
                }
                sleep(500);
                return rooms.reserveOne(x1, "T6-H");
            } catch (TransactionAbortedException e) {
                return true; // detected as the deadlock victim
            }
        });
        Future<Boolean> two = pool.submit(() -> {
            try {
                if (!rooms.reserveOne(x2, "T6-H")) {
                    return false;
                }
                sleep(500);
                return flights.reserveOne(x2, "T6-F");
            } catch (TransactionAbortedException e) {
                return true; // detected as the deadlock victim
            }
        });

        boolean firstAborted = one.get(40, TimeUnit.SECONDS);
        boolean secondAborted = two.get(40, TimeUnit.SECONDS);
        pool.shutdown();
        check(firstAborted || secondAborted, "at least one transaction hit the deadlock detector");

        abortQuietly(wc, x1);
        abortQuietly(wc, x2);

        int check = wc.start();
        eq(5, wc.queryFlight(check, "T6-F"), "flight locks and changes released");
        eq(5, wc.queryRooms(check, "T6-H"), "room locks and changes released");
        wc.commit(check);
    }

    // ------------------------------------------------------------------
    // T7: failures at each 2PC point
    // ------------------------------------------------------------------

    private static void testRmAfterEnlist() throws Exception {
        WorkflowController wc = cluster.wc();
        int xid = wc.start();
        check(wc.dieRMAfterEnlist(Cluster.FLIGHTS), "arm RM death");

        expectThrows(RemoteException.class,
                () -> wc.addFlight(xid, "T7A-F", 5, 100), "RM dies while enlisting");
        cluster.awaitDead(Cluster.FLIGHTS);
        cluster.restart(Cluster.FLIGHTS);

        WorkflowController ready = reconnect();
        abortQuietly(ready, xid);
        eventually("enlist failure leaves no row", () -> seats(ready, "T7A-F") == -1);
    }

    private static void testRmBeforePrepare() throws Exception {
        WorkflowController wc = cluster.wc();
        int xid = wc.start();
        check(wc.addFlight(xid, "T7B-F", 5, 100), "write before failure");
        check(wc.dieRMBeforePrepare(Cluster.FLIGHTS), "arm RM death");

        expectThrows(TransactionAbortedException.class, () -> wc.commit(xid), "commit fails");
        cluster.awaitDead(Cluster.FLIGHTS);
        cluster.restart(Cluster.FLIGHTS);

        WorkflowController ready = reconnect();
        abortQuietly(ready, xid);
        eventually("prepare failure leaves no row", () -> seats(ready, "T7B-F") == -1);
    }

    private static void testRmAfterPrepare() throws Exception {
        WorkflowController wc = cluster.wc();
        int xid = wc.start();
        check(wc.addFlight(xid, "T7C-F", 5, 100), "write before failure");
        check(wc.dieRMAfterPrepare(Cluster.FLIGHTS), "arm RM death");

        expectThrows(TransactionAbortedException.class, () -> wc.commit(xid), "commit fails");
        cluster.awaitDead(Cluster.FLIGHTS);
        cluster.restart(Cluster.FLIGHTS);

        WorkflowController ready = reconnect();
        abortQuietly(ready, xid);
        eventually("prepared-but-aborted row is discarded", () -> seats(ready, "T7C-F") == -1);
    }

    private static void testTmBeforeCommit() throws Exception {
        WorkflowController wc = cluster.wc();
        int xid = wc.start();
        check(wc.addFlight(xid, "T7D-F", 5, 100), "write before failure");
        check(wc.dieTMBeforeCommit(), "arm TM death");

        expectThrows(RemoteException.class, () -> wc.commit(xid), "commit fails");
        cluster.awaitDead(Cluster.TM);
        cluster.restart(Cluster.TM);

        WorkflowController ready = reconnect();
        eventually("no commit decision means abort", () -> seats(ready, "T7D-F") == -1);
    }

    private static void testTmAfterCommit() throws Exception {
        WorkflowController wc = cluster.wc();
        int xid = wc.start();
        check(wc.addFlight(xid, "T7E-F", 5, 100), "write before failure");
        check(wc.dieTMAfterCommit(), "arm TM death");

        expectThrows(RemoteException.class, () -> wc.commit(xid), "commit fails");
        cluster.awaitDead(Cluster.TM);
        cluster.restart(Cluster.TM);

        WorkflowController ready = reconnect();
        eventually("logged commit is replayed", () -> seats(ready, "T7E-F") == 5);
    }

    private static void testRmBeforeCommit() throws Exception {
        WorkflowController wc = cluster.wc();
        int xid = wc.start();
        check(wc.addFlight(xid, "T7F-F", 5, 100), "write before failure");
        check(wc.dieRMBeforeCommit(Cluster.FLIGHTS), "arm RM death");

        wc.commit(xid); // the decision is already committed
        cluster.awaitDead(Cluster.FLIGHTS);
        cluster.restart(Cluster.FLIGHTS);

        WorkflowController ready = reconnect();
        eventually("RM applies the committed transaction on restart",
                () -> seats(ready, "T7F-F") == 5);
    }

    private static void testRmBeforeAbort() throws Exception {
        WorkflowController wc = cluster.wc();
        int xid = wc.start();
        check(wc.addFlight(xid, "T7G-F", 5, 100), "write before failure");
        check(wc.dieRMBeforeAbort(Cluster.FLIGHTS), "arm RM death");

        wc.abort(xid);
        cluster.awaitDead(Cluster.FLIGHTS);
        cluster.restart(Cluster.FLIGHTS);

        WorkflowController ready = reconnect();
        eventually("aborted transaction leaves no row", () -> seats(ready, "T7G-F") == -1);
    }

    private static void testWcCrash() throws Exception {
        WorkflowController wc = cluster.wc();
        int xid = wc.start();
        check(wc.addFlight(xid, "T7H-F", 5, 100), "write before WC crash");
        wc.commit(xid);

        expectThrows(RemoteException.class,
                () -> wc.dieNow(WorkflowController.RMIName), "kill WC");
        cluster.awaitDead(Cluster.WC);
        cluster.restart(Cluster.WC);

        WorkflowController ready = reconnect();
        eventually("committed data survives WC restart", () -> seats(ready, "T7H-F") == 5);
    }

    // ------------------------------------------------------------------
    // T8: durability
    // ------------------------------------------------------------------

    private static void testDurability() throws Exception {
        WorkflowController wc = cluster.wc();

        int xid = wc.start();
        check(wc.addFlight(xid, "T8-F", 7, 90), "committed before crash");
        wc.commit(xid);

        int active = wc.start();
        check(wc.addFlight(active, "T8-UNCOMMITTED", 3, 10), "uncommitted before crash");

        // Simulated power failure: every process dies without a clean shutdown.
        cluster.stopAll();
        cluster.startAll();

        WorkflowController ready = reconnect();
        eventually("committed data survives a full crash", () -> seats(ready, "T8-F") == 7);
        eventually("uncommitted data disappears", () -> seats(ready, "T8-UNCOMMITTED") == -1);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static WorkflowController reconnect() throws Exception {
        final WorkflowController wc = cluster.wc();
        eventually("all components reconnect", () -> {
            try {
                return wc.reconnect();
            } catch (RemoteException e) {
                return false;
            }
        });
        return wc;
    }

    private static int seats(WorkflowController wc, String flight) throws Exception {
        int xid = wc.start();
        int seats = wc.queryFlight(xid, flight);
        wc.commit(xid);
        return seats;
    }

    private static void abortQuietly(WorkflowController wc, int xid) {
        try {
            wc.abort(xid);
        } catch (Exception ignored) {
            // may have been aborted already by the deadlock detector
        }
    }

    private static void run(Case testCase) {
        System.out.print(testCase.name + " ... ");
        long start = System.currentTimeMillis();
        try {
            testCase.body.run();
            passed++;
            System.out.println("PASS (" + (System.currentTimeMillis() - start) + " ms)");
        } catch (Throwable error) {
            failed++;
            System.out.println("FAIL");
            error.printStackTrace(System.out);
            // Leave the cluster in a usable state for the next case.
            try {
                cluster.stopAll();
                cluster.startAll();
                reconnect();
            } catch (Exception ignored) {
                // the next case will report its own failure
            }
        }
    }

    private static void check(boolean condition, String what) {
        if (!condition) {
            throw new AssertionError("FAILED: " + what);
        }
    }

    private static void eq(int expected, int actual, String what) {
        if (expected != actual) {
            throw new AssertionError("FAILED: " + what + " (expected " + expected + ", got " + actual + ")");
        }
    }

    private static void expectThrows(Class<? extends Throwable> type, CheckedRunnable body, String what)
            throws Exception {
        try {
            body.run();
        } catch (Throwable error) {
            if (type.isInstance(error)) {
                return;
            }
            throw new AssertionError("FAILED: " + what + " threw " + error.getClass().getName()
                    + " instead of " + type.getName(), error);
        }
        throw new AssertionError("FAILED: " + what + " did not throw " + type.getName());
    }

    private static void eventually(String what, CheckedBoolean condition) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        Throwable last = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                if (condition.get()) {
                    return;
                }
            } catch (Throwable error) {
                last = error;
            }
            sleep(200);
        }
        throw new AssertionError("FAILED (timed out): " + what, last);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private interface CheckedRunnable {
        void run() throws Exception;
    }

    private interface CheckedBoolean {
        boolean get() throws Exception;
    }

    private static final class Case {
        final String name;
        final CheckedRunnable body;

        Case(String name, CheckedRunnable body) {
            this.name = name;
            this.body = body;
        }
    }

    private TestRunner() {
    }
}