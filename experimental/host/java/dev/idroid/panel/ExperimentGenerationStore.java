// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;

/**
 * R117.1.4C persistent Guest generation store at files/ios18/experiment-state.json.
 * State is a strict JSON object with experiment_generation and high_water equal;
 * a missing or corrupt state is fail-closed (never reset to 1). Writes use a
 * fsynced temporary file and atomic replace, then directory fsync where supported.
 */
final class ExperimentGenerationStore {
    private final File stateFile;
    private final File ios18Dir;

    ExperimentGenerationStore(File ios18Dir) {
        this.ios18Dir = ios18Dir;
        this.stateFile = new File(ios18Dir, "experiment-state.json");
    }

    synchronized long read() throws IOException {
        if (!stateFile.isFile()) throw new IOException("state_missing_fail_closed");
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
        if (m.size() != 2 || !m.containsKey("experiment_generation")
                || !m.containsKey("high_water")
                || !(m.get("experiment_generation") instanceof Long)
                || !(m.get("high_water") instanceof Long))
            throw new IOException("state fields");
        long g = (Long) m.get("experiment_generation");
        long h = (Long) m.get("high_water");
        if (g < 0 || h < 0 || g != h) throw new IOException("state high_water_mismatch");
        return g;
    }

    /**
     * Deployment-only initialization. It must be called explicitly by a
     * provisioned deployment step; normal boot never resets a missing state.
     */
    synchronized long provision(long initialGeneration) throws IOException {
        if (initialGeneration < 0) throw new IOException("negative generation");
        if (stateFile.exists()) throw new IOException("state already exists");
        writeState(initialGeneration);
        return initialGeneration;
    }

    synchronized long nextGeneration() throws IOException {
        if (!ios18Dir.isDirectory() && !ios18Dir.mkdirs())
            throw new IOException("cannot create state directory");
        long current = read();  // missing/corrupt throws: no automatic reset to 1
        long next = current + 1;
        if (next <= 0) throw new IOException("generation overflow");
        writeState(next);
        return next;
    }

    private void writeState(long generation) throws IOException {
        String json = "{\"experiment_generation\":" + generation
                + ",\"high_water\":" + generation + "}\n";
        File tmp = new File(ios18Dir, "experiment-state.json.tmp");
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        try (FileChannel out = FileChannel.open(tmp.toPath(), StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer buf = ByteBuffer.wrap(bytes);
            while (buf.hasRemaining()) out.write(buf);
            out.force(true);
        }
        try {
            Files.move(tmp.toPath(), stateFile.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        try (FileChannel d = FileChannel.open(ios18Dir.toPath(), StandardOpenOption.READ)) {
            d.force(true);
        } catch (Exception ignored) {
            // Some Android/foreign filesystems do not allow opening a directory;
            // the file fsync + atomic rename remain the durability guarantee.
        }
    }

    synchronized boolean statePresent() { return stateFile.isFile(); }
    File file() { return stateFile; }
}