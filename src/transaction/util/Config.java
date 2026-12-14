package transaction.util;

import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Properties;

/**
 * Reads conf/ddb.conf. Every process is started from the project root, so the
 * default relative path is enough; -Dddb.conf=&lt;path&gt; overrides it.
 */
public final class Config {

    private static final Properties PROPS = new Properties();

    static {
        String path = System.getProperty("ddb.conf", "conf/ddb.conf");
        try (InputStream in = new FileInputStream(path)) {
            PROPS.load(in);
        } catch (Exception e) {
            System.err.println("[config] cannot load " + path + ": " + e.getMessage());
        }
    }

    private Config() {
    }

    public static String host() {
        return PROPS.getProperty("rmi.host", "localhost");
    }

    public static int port(String key) {
        String value = PROPS.getProperty(key);
        if (value == null) {
            throw new IllegalStateException("missing config entry: " + key);
        }
        return Integer.parseInt(value.trim());
    }

    public static String dataDir() {
        return PROPS.getProperty("data.dir", "data");
    }
}