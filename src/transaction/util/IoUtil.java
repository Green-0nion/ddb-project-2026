package transaction.util;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Blocking, fsync'd file writes. Durability matters here: TM decisions and
 * shadow pages must survive a simulated power failure (System.exit).
 */
public final class IoUtil {

    private IoUtil() {
    }

    public static void writeObject(File file, Object value) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file);
             ObjectOutputStream objects = new ObjectOutputStream(out)) {
            objects.writeObject(value);
            objects.flush();
            out.getFD().sync();
        }
    }

    public static Object readObject(File file) throws IOException, ClassNotFoundException {
        try (FileInputStream in = new FileInputStream(file);
             ObjectInputStream objects = new ObjectInputStream(in)) {
            return objects.readObject();
        }
    }

    public static void writeText(File file, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.getFD().sync();
        }
    }

    public static String readText(File file) throws IOException {
        byte[] buffer = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < buffer.length) {
                int read = in.read(buffer, offset, buffer.length - offset);
                if (read < 0) {
                    break;
                }
                offset += read;
            }
        }
        return new String(buffer, StandardCharsets.UTF_8).trim();
    }
}