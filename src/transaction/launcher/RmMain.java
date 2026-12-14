package transaction.launcher;

import transaction.ResourceManager;
import transaction.rm.CustomerResourceManager;
import transaction.rm.StockResourceManager;
import transaction.util.Config;
import transaction.util.RmiUtil;

import java.net.InetAddress;
import java.rmi.registry.Registry;

/**
 * Starts one resource manager:
 *
 * <pre>
 *   java transaction.launcher.RmMain RMFlights
 * </pre>
 *
 * The RM name also selects its port from {@code conf/ddb.conf}.
 */
public final class RmMain {

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("usage: RmMain <RMFlights|RMRooms|RMCars|RMCustomers>");
            System.exit(2);
        }
        String name = args[0];
        if (!isKnown(name)) {
            System.err.println("unknown resource manager: " + name);
            System.exit(2);
        }

        System.setProperty("java.rmi.server.hostname",
                System.getProperty("java.rmi.server.hostname", Config.host()));

        int port = RmiUtil.rmPort(name);
        Registry registry = RmiUtil.createOrGetRegistry(port);

        ResourceManager rm = ResourceManager.RMINameCustomers.equals(name)
                ? new CustomerResourceManager(name)
                : new StockResourceManager(name);
        registry.rebind(name, rm);
        System.out.println("RM ready at " + InetAddress.getLocalHost().getHostAddress()
                + ":" + port + "/" + name);

        Thread.currentThread().join();
    }

    private static boolean isKnown(String name) {
        return ResourceManager.RMINameFlights.equals(name)
                || ResourceManager.RMINameRooms.equals(name)
                || ResourceManager.RMINameCars.equals(name)
                || ResourceManager.RMINameCustomers.equals(name);
    }

    private RmMain() {
    }
}