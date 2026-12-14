package transaction.tm;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Append-only, fsync'd transaction log:
 *
 * <pre>
 * START  &lt;xid&gt;
 * ENLIST &lt;xid&gt; &lt;rmName&gt;
 * COMMIT &lt;xid&gt;      (forced before any commit message is sent)
 * ABORT  &lt;xid&gt;
 * END    &lt;xid&gt;      (all participants acknowledged)
 * </pre>
 */
public class TmLog {

    private final File file;
    private final List<String> lines = new ArrayList<>();

    public TmLog(File file) throws IOException {
        this.file = file;
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("cannot create " + parent);
        }
        if (file.exists()) {
            load();
        } else if (!file.createNewFile()) {
            throw new IOException("cannot create " + file);
        }
    }

    public synchronized void append(String line) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.getFD().sync();
        }
        lines.add(line);
    }

    public synchronized List<String> lines() {
        return new ArrayList<>(lines);
    }

    private void load() throws IOException {
        byte[] data = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < data.length) {
                int read = in.read(data, offset, data.length - offset);
                if (read < 0) {
                    break;
                }
                offset += read;
            }
        }
        String text = new String(data, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                lines.add(trimmed);
            }
        }
    }
}