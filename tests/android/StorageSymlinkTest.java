package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageSymlinkTest {
    public static void main(String[] args) throws Exception {
        File outsideDir = Files.createTempDirectory("r1178s1-outside-").toFile();
        try {
            byte[] big = new byte[1024 * 1024];
            for (int i = 0; i < big.length; i++) big[i] = (byte) (i * 3);
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(outsideDir, "outside.bin"))) {
                out.write(big);
            }
            try (Env e = new Env()) {
                File target = e.file("files/ios18/root/System/target.bin", 256 * 1024, 21);
                File linkFile = new File(e.cache, "link-to-file");
                File linkDir = new File(e.cache, "link-to-outside-dir");
                Files.createSymbolicLink(linkFile.toPath(), target.toPath());
                Files.createSymbolicLink(linkDir.toPath(), Paths.get(outsideDir.getAbsolutePath()));
                StorageManager.Report r = e.scan();
                check("two symlinks counted", r.symlinkCount == 2);
                check("symlink target file counted once (not followed twice)",
                        r.logicalBytes >= 256L * 1024 && r.logicalBytes < 512L * 1024);
                check("symlink to outside dir is not followed", r.logicalBytes < 512L * 1024);
                check("external 1 MiB file not included in largest", r.largest.size() == 1
                        && r.largest.get(0).path.endsWith("root/System/target.bin"));
                check("symlink path classified without following", StorageManager.category(
                        "cache/link-to-outside-dir") == StorageManager.Category.CACHE);
                check("symlink item type not directory", StorageManager.fromMode(0120777)
                        == StorageManager.FileType.SYMLINK);
                check("host stat sees symlinks", e.stat.lstat(linkDir).type == StorageManager.FileType.SYMLINK);
                check("symlink logical is link target path length, not target content",
                        e.stat.lstat(linkDir).logicalBytes < 1024L);
                check("no duplicate groups from links", r.duplicates.isEmpty());
            }
        } finally {
            forceDelete(outsideDir);
        }
        finish(StorageSymlinkTest.class);
    }
}
