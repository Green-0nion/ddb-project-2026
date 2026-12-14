package transaction.launcher;

import transaction.WorkflowController;
import transaction.WorkflowControllerImpl;
import transaction.util.Config;
import transaction.util.RmiUtil;

import java.net.InetAddress;
import java.rmi.registry.Registry;

/**
 * Starts the workflow controller and its own RMI registry.
 */
public final class WcMain {

    public static void main(String[] args) throws Exception {
        System.setProperty("java.rmi.server.hostname",
                System.getProperty("java.rmi.server.hostname", Config.host()));

        int port = Config.port("wc.port");
        Registry registry = RmiUtil.createOrGetRegistry(port);
        WorkflowControllerImpl wc = new WorkflowControllerImpl();
        registry.rebind(WorkflowController.RMIName, wc);

        System.out.println("WC ready at " + InetAddress.getLocalHost().getHostAddress()
                + ":" + port + "/" + WorkflowController.RMIName);
        Thread.currentThread().join();
    }
}