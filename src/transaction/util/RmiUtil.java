package transaction.util;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;

/**
 * Small helpers around the RMI registry. Each component owns a registry on its
 * configured port, so a component crash never takes the naming service down.
 */
public final class RmiUtil {

    private RmiUtil() {
    }

    /**
     * Creates a registry on the given port, or attaches to one that is already
     * listening there (e.g. after a component restart in the same JVM).
     */
    public static Registry createOrGetRegistry(int port) throws RemoteException {
        try {
            return LocateRegistry.createRegistry(port);
        } catch (RemoteException alreadyRunning) {
            return LocateRegistry.getRegistry(Config.host(), port);
        }
    }

    public static <T extends Remote> T lookup(String name, int port, Class<T> type) throws Exception {
        Registry registry = LocateRegistry.getRegistry(Config.host(), port);
        return type.cast(registry.lookup(name));
    }

    /** Port of a resource manager, looked up from the "rm.&lt;name&gt;.port" entry. */
    public static int rmPort(String rmName) {
        return Config.port("rm." + rmName + ".port");
    }
}