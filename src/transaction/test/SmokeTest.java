package transaction.test;

import transaction.WorkflowController;
import transaction.util.Config;
import transaction.util.RmiUtil;

/**
 * A tiny end-to-end check used during development. The full test suite lives
 * in {@link TestRunner}.
 */
public final class SmokeTest {

    public static void main(String[] args) throws Exception {
        WorkflowController wc = RmiUtil.lookup(WorkflowController.RMIName,
                Config.port("wc.port"), WorkflowController.class);
        if (!wc.reconnect()) {
            throw new IllegalStateException("wc.reconnect() failed");
        }

        int t1 = wc.start();
        check(wc.addFlight(t1, "CA1234", 10, 500), "add flight");
        check(wc.newCustomer(t1, "alice"), "new customer");
        check(wc.reserveFlight(t1, "alice", "CA1234"), "reserve flight");
        check(wc.queryFlight(t1, "CA1234") == 9, "9 seats left in transaction");
        wc.commit(t1);
        System.out.println("t1 committed");

        int t2 = wc.start();
        check(wc.queryFlight(t2, "CA1234") == 9, "9 seats left after commit");
        check(wc.queryCustomerBill(t2, "alice") == 500, "bill is 500");
        wc.commit(t2);
        System.out.println("t2 committed");

        int t3 = wc.start();
        check(wc.deleteCustomer(t3, "alice"), "delete customer");
        wc.commit(t3);
        System.out.println("t3 committed");

        int t4 = wc.start();
        check(wc.queryFlight(t4, "CA1234") == 10, "seat returned after deletion");
        check(wc.queryCustomerBill(t4, "alice") == -1, "customer is gone");
        wc.commit(t4);
        System.out.println("smoke test passed");
    }

    private static void check(boolean condition, String what) {
        if (!condition) {
            throw new IllegalStateException("FAILED: " + what);
        }
        System.out.println("ok: " + what);
    }

    private SmokeTest() {
    }
}