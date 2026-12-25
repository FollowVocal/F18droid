package dev.idroid.panel;

import java.io.File;
import java.nio.file.Files;

import static dev.idroid.panel.StorageTestSupport.*;

public final class StorageProtectedMediaTest {
    public static void main(String[] args) throws Exception {
        try (Env e = new Env()) {
            String dcim = "files/ios18/root/private/var/mobile/Media/DCIM/";
            String photo = "files/ios18/root/private/var/mobile/Media/PhotoData/";
            e.dir("files/ios18/root/private/var/mobile/Media/PhotoData");
            File a = e.file(dcim + "IMG_0001.JPG", 256 * 1024, 71);
            File b = new File(new File(e.root, photo), "IMG_0002.JPG");
            Files.copy(a.toPath(), b.toPath());
            // Camera resources are not whitelisted: they must not enter the safe bucket.
            File cam1 = e.file("files/camera-provider/cam1.bin", 64 * 1024, 72);
            File cam2 = new File(new File(e.root, "files/camera-provider"), "cam2.bin");
            Files.copy(cam1.toPath(), cam2.toPath());
            StorageManager.Report r = e.scan();
            check("two duplicate groups (media + camera resource)", r.duplicates.size() == 2);
            boolean mediaProtected = false, cameraOwner = false;
            for (StorageManager.DuplicateGroup g : r.duplicates) {
                boolean media = g.copies.get(0).path.contains("Media/");
                if (media) {
                    mediaProtected = g.protectedCopies == 2 && g.safeReclaimable == 0
                            && g.ownerApprovalReclaimable == 0 && g.theoreticalReclaimable > 0;
                } else if (g.copies.get(0).path.contains("camera-provider")) {
                    cameraOwner = g.protectedCopies == 0 && g.safeReclaimable == 0
                            && g.ownerApprovalReclaimable > 0;
                }
            }
            check("media duplicates permanently protected", mediaProtected);
            check("camera resources require owner approval, not safe", cameraOwner);
            check("safe reclaimable is zero", r.safeReclaimable == 0L);
            check("owner approval only from camera resources", r.ownerApprovalReclaimable > 0L);
            check("DCIM protected path rule", StorageManager.isProtectedPath(a.getAbsolutePath()));
            check("PhotoData protected path rule", StorageManager.isProtectedPath(b.getAbsolutePath()));
            check("all Guest media under protected root", StorageManager.isProtectedPath(
                    "/data/user/0/p/files/ios18/root/private/var/mobile/Media/DCIM/IMG_0041.MOV"));
            check("guest media category prefers media", StorageManager.category(
                    "files/ios18/root/private/var/mobile/Media/DCIM/a.MOV")
                    == StorageManager.Category.GUEST_MEDIA);
        }
        finish(StorageProtectedMediaTest.class);
    }
}
