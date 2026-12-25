// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Shared host-test support: real files on the host filesystem + real lstat through Python. */
final class StorageTestSupport {
    static int pass, fail;

    static void check(String name, boolean ok) {
        if (ok) { pass++; System.out.println("PASS " + name); }
        else { fail++; System.out.println("FAIL " + name); }
    }

    static void finish(Class<?> testClass) {
        System.out.println("RESULT " + testClass.getSimpleName() + " pass=" + pass + " fail=" + fail);
        System.exit(fail == 0 ? 0 : 1);
    }

    static final class Env implements AutoCloseable {
        final File root, files, home, disks, media, cache, logs, cameraProvider;
        final HostStat stat;

        Env() throws IOException {
            root = Files.createTempDirectory("r1178s1-").toFile();
            files = new File(root, "files");
            home = new File(files, "ios18");
            disks = new File(home, "disks");
            media = new File(home, "root/private/var/mobile/Media/DCIM");
            cache = new File(root, "cache");
            logs = new File(files, "logs");
            cameraProvider = new File(files, "camera-provider");
            mkdirs(root); mkdirs(files); mkdirs(home); mkdirs(disks); mkdirs(media);
            mkdirs(cache); mkdirs(logs); mkdirs(cameraProvider);
            stat = new HostStat();
        }

        File dir(String rel) {
            File d = new File(root, rel);
            mkdirs(d);
            return d;
        }

        File file(String rel, int size, int seed) throws IOException {
            File f = new File(root, rel);
            mkdirs(f.getParentFile());
            byte[] chunk = new byte[64 * 1024];
            for (int i = 0; i < chunk.length; i++) chunk[i] = (byte) (seed + i);
            try (FileOutputStream out = new FileOutputStream(f)) {
                int left = size;
                while (left > 0) {
                    int n = Math.min(left, chunk.length);
                    out.write(chunk, 0, n);
                    left -= n;
                }
            }
            return f;
        }

        File sparse(String rel, long logicalBytes) throws IOException {
            File f = new File(root, rel);
            mkdirs(f.getParentFile());
            // Java RandomAccessFile.setLength() fully allocates on APFS; Python os.truncate creates a real sparse file.
            String script = "import sys\n"
                    + "p=sys.argv[1]; n=int(sys.argv[2])\n"
                    + "with open(p,'wb') as fh:\n"
                    + "    fh.truncate(n)\n"
                    + "    if n:\n"
                    + "        fh.seek(n-1); fh.write(b'Z')\n";
            try {
                Process proc = new ProcessBuilder("python3", "-c", script, f.getAbsolutePath(),
                        Long.toString(logicalBytes)).inheritIO().start();
                int rc = proc.waitFor();
                if (rc != 0) throw new IOException("python3 sparse creation failed rc=" + rc);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted creating sparse file", ie);
            }
            return f;
        }

        StorageManager.Options options() {
            StorageManager.Options o = new StorageManager.Options();
            o.minDuplicateBytes = 1L;
            o.nowMillis = 1_800_000_000_000L;
            return o;
        }

        StorageManager.Report scan() {
            return scan(options());
        }

        StorageManager.Report scan(StorageManager.Options o) {
            return StorageManager.scanTree(root, files, home, o, stat);
        }

        StorageManager.Item find(StorageManager.Report r, String pathSuffix) {
            for (StorageManager.Item it : r.largest) {
                if (it.path.endsWith(pathSuffix)) return it;
            }
            for (StorageManager.DuplicateGroup g : r.duplicates) {
                for (StorageManager.Item it : g.copies) if (it.path.endsWith(pathSuffix)) return it;
            }
            for (StorageManager.HardLinkGroup g : r.hardLinks) {
                for (StorageManager.Item it : g.links) if (it.path.endsWith(pathSuffix)) return it;
            }
            return null;
        }

        @Override public void close() {
            stat.close();
            forceDelete(root);
        }
    }

    static void mkdirs(File d) {
        if (d == null) return;
        if (!d.isDirectory() && !d.mkdirs()) {
            // ignore; test will fail on assertion if the fixture could not be created
        }
    }

    static void forceDelete(File f) {
        if (f == null || !f.exists()) return;
        try {
            if (f.isDirectory()) {
                if (!f.canRead() || !f.canExecute()) f.setReadable(true, false);
                f.setExecutable(true, false);
                File[] kids = f.listFiles();
                if (kids != null) for (File k : kids) forceDelete(k);
            }
            f.delete();
        } catch (Exception ignored) {}
    }

    /** Real lstat over a persistent Python helper: returns actual st_blocks/size/inode/nlink/mode. */
    static final class HostStat implements StorageManager.StatProvider, AutoCloseable {
        private final Process process;
        private final Writer in;
        private final BufferedReader out;

        HostStat() throws IOException {
            String script = "import sys,os,stat,base64\n"
                    + "for line in sys.stdin:\n"
                    + " try:\n"
                    + "  p=base64.b64decode(line.strip()).decode('utf-8')\n"
                    + "  s=os.lstat(p)\n"
                    + "  print('ok',s.st_size,s.st_blocks,s.st_ino,s.st_dev,s.st_nlink,s.st_mode,"
                    + "s.st_mtime_ns//1000000,sep='|',flush=True)\n"
                    + " except OSError as e:\n"
                    + "  print('err',e.errno,sep='|',flush=True)\n";
            process = new ProcessBuilder("python3", "-u", "-c", script).start();
            in = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8);
            out = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        }

        @Override public StorageManager.Stat lstat(File file) {
            try {
                String encoded = Base64.getEncoder().encodeToString(
                        file.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
                in.write(encoded); in.write('\n'); in.flush();
                String line = out.readLine();
                if (line == null || !line.startsWith("ok|")) return StorageManager.Stat.unknown();
                String[] a = line.split("\\|", -1);
                long size = Long.parseLong(a[1]);
                long blocks = Long.parseLong(a[2]);
                long ino = Long.parseLong(a[3]);
                long dev = Long.parseLong(a[4]);
                long nlink = Long.parseLong(a[5]);
                int mode = Integer.parseInt(a[6]);
                long mtime = Long.parseLong(a[7]);
                long physical = blocks * 512L;
                return new StorageManager.Stat(StorageManager.fromMode(mode), size, physical,
                        ino, dev, nlink, mtime, true);
            } catch (Exception e) {
                return StorageManager.Stat.unknown();
            }
        }

        @Override public void close() {
            try { in.close(); } catch (Exception ignored) {}
            try { out.close(); } catch (Exception ignored) {}
            process.destroy();
        }
    }

    static void chmod000(File d) throws IOException {
        Files.setPosixFilePermissions(d.toPath(), PosixFilePermissions.fromString("---------"));
    }

    static void chmod700(File d) throws IOException {
        Files.setPosixFilePermissions(d.toPath(), PosixFilePermissions.fromString("rwx------"));
    }
}