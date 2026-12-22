// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** R117.1.4 persistent Guest generation store at files/ios18/experiment-state.json. */
final class ExperimentGenerationStore {
    private final File stateFile;
    private final File ios18Dir;

    ExperimentGenerationStore(File ios18Dir) {
        this.ios18Dir = ios18Dir;
        this.stateFile = new File(ios18Dir, "experiment-state.json");
    }

    synchronized long read() throws IOException {
        if (!stateFile.isFile()) return 0;
        if (stateFile.length() > 4096) throw new IOException("state too large");
        byte[] b = new byte[(int) stateFile.length()];
        try (FileInputStream in = new FileInputStream(stateFile)) {
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        Object root;
        try {
            root = ExperimentalStrictJson.parse(new String(b, StandardCharsets.UTF_8));
        } catch (ExperimentalStrictJson.ParseException e) {
            throw new IOException("state malformed: " + e.getMessage());
        }
        if (!(root instanceof Map)) throw new IOException("state root");
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) root;
        if (m.size() != 1 || !m.containsKey("experiment_generation")
                || !(m.get("experiment_generation") instanceof Long))
            throw new IOException("state fields");
        long g = (Long) m.get("experiment_generation");
        if (g <= 0) throw new IOException("generation must be >= 1");
        return g;
    }

    synchronized long nextGeneration() throws IOException {
        if (!ios18Dir.isDirectory() && !ios18Dir.mkdirs())
            throw new IOException("cannot create state directory");
        long next = read() + 1;
        if (next <= 0) throw new IOException("generation overflow");
        String json = "{\"experiment_generation\":" + next + "}\n";
        File tmp = new File(ios18Dir, "experiment-state.json.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (stateFile.exists() && !stateFile.delete()) {
            tmp.delete();
            throw new IOException("cannot replace state");
        }
        if (!tmp.renameTo(stateFile)) {
            tmp.delete();
            throw new IOException("cannot commit state");
        }
        return next;
    }

    File file() { return stateFile; }
}