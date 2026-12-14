package transaction.launcher;

import transaction.TransactionManager;
import transaction.TransactionManagerImpl;
import transaction.util.Config;
import transaction.util.RmiUtil;

import java.net.InetAddress;
import java.rmi.registry.Registry;

/**
 * Starts the transaction manager and its own RMI registry.
 */
public final class TmMain {

    public static void main(String[] args) throws Exception {
        System.setProperty("java.rmi.server.hostname",
                System.getProperty("java.rmi.server.hostname", Config.host()));

        int port = Config.port("tm.port");
        Registry registry = RmiUtil.createOrGetRegistry(port);
        TransactionManagerImpl tm = new TransactionManagerImpl();
        registry.rebind(TransactionManager.RMIName, tm);

        System.out.println("TM ready at " + InetAddress.getLocalHost().getHostAddress()
                + ":" + port + "/" + TransactionManager.RMIName);
        Thread.currentThread().join();
    }
}