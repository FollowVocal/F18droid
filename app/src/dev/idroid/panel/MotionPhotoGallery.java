// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Syncs a Guest Live Photo pair (same-stem IMG_*.JPG + IMG_*.MOV written by the Guest
 * PhotoKit import) into Android as ONE standard Motion Photo JPEG (Camera XMP + Container
 * XMP + appended MP4/QuickTime), instead of exposing the still and paired movie as two
 * separate Android gallery entries. Only F18-created Guest Live pairs are touched; normal
 * Camera.app videos are still handled by CameraVideoGallery.
 */
final class MotionPhotoGallery {
    static final String TAG = "iDroidMotionPhoto";
    static final String DEDUP_KEY = "camera_motion_photo_capture_ids";
    static final String RELATIVE_PATH = "DCIM/Camera/F18droid";
    private static final Map<String, Long> LAST_SIZES = new HashMap<>();
    private static final Set<String> IN_FLIGHT = new HashSet<>();

    private MotionPhotoGallery() {}

    static void pollOnce(Context context, File dcimDir) {
        if (context == null || dcimDir == null || !dcimDir.isDirectory()) return;
        if (!CameraVideoGallery.isSyncEnabled(context)) return;
        pollDir(context, dcimDir, 0);
    }

    private static void pollDir(Context context, File dir, int depth) {
        if (depth > 3) return;
        File[] entries = dir.listFiles();
        if (entries == null) return;
        Map<String, File> jpgs = new HashMap<>();
        java.util.List<File> movs = new java.util.ArrayList<>();
        java.util.List<File> subdirs = new java.util.ArrayList<>();
        for (File f : entries) {
            if (f.isDirectory()) { subdirs.add(f); continue; }
            String n = f.getName().toLowerCase(Locale.US);
            if (n.endsWith(".jpg") || n.endsWith(".jpeg")) jpgs.put(stem(f.getName()), f);
            else if (n.endsWith(".mov")) movs.add(f);
        }
        for (File mov : movs) {
            File jpg = jpgs.get(stem(mov.getName()));
            if (jpg != null) syncPair(context, jpg, mov);
        }
        for (File d : subdirs) pollDir(context, d, depth + 1);
    }

    static boolean hasPairedJpeg(File mov) {
        if (mov == null) return false;
        File parent = mov.getParentFile();
        if (parent == null) return false;
        String stem = stem(mov.getName());
        File[] entries = parent.listFiles();
        if (entries == null) return false;
        for (File f : entries) {
            if (!f.isFile()) continue;
            String lower = f.getName().toLowerCase(Locale.US);
            if ((lower.endsWith(".jpg") || lower.endsWith(".jpeg")) && stem(f.getName()).equals(stem)) {
                return true;
            }
        }
        return false;
    }

    private static String stem(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static void syncPair(Context context, File jpg, File mov) {
        String key = jpg.getAbsolutePath() + "|" + mov.getAbsolutePath();
        long total = jpg.length() + mov.length();
        Long prev;
        synchronized (LAST_SIZES) { prev = LAST_SIZES.put(key, total); }
        if (mov.length() < 1024 || jpg.length() < 1024 || prev == null || prev != total) return;
        if (mov.lastModified() > 0 && System.currentTimeMillis() - mov.lastModified() < 250) return;
        if (!IN_FLIGHT.add(key)) return;
        try {
            byte[] jpeg = readFile(jpg);
            byte[] movBytes = readFile(mov);
            CameraVideoGallery.MovInfo info = new CameraVideoGallery.MovInfo();
            if (!CameraVideoGallery.validateMov(movBytes, info)) {
                Log.w(TAG, "skip pair invalid mov=" + mov.getName() + " err=" + info.firstError);
                return;
            }
            String captureId = "motion-" + CameraGallery.sha256(jpeg) + "-" + CameraGallery.sha256(movBytes);
            Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            SharedPreferences prefs = app.getSharedPreferences(CameraGallery.PREFS, Context.MODE_PRIVATE);
            Set<String> seen = prefs.getStringSet(DEDUP_KEY, new HashSet<String>());
            if (seen.contains(captureId)) return;

            byte[] video = remuxToMp4(app, movBytes, info.rotationDegrees);
            String mime = "video/mp4";
            if (video == null) {
                video = movBytes;
                mime = "video/quicktime";
            }
            long presentationUs = info.durationMs > 0 ? info.durationMs * 1000L / 2L : 1_500_000L;
            Device guest = Device.current(app);
            long stillMillis = info.creationTimeMs > 0 ? info.creationTimeMs : jpg.lastModified();
            int stillOrientation = CameraGallery.exifOrientation(jpeg);
            int[] stillDims = CameraGallery.jpegDimensions(jpeg);
            byte[] normalizedJpeg = CameraGallery.applyGuestDeviceMetadata(app, jpeg, guest.name,
                    guest.version, stillMillis, stillOrientation, stillDims[0], stillDims[1]);
            byte[] motion = buildMotionPhotoJpeg(normalizedJpeg, video, mime, presentationUs);
            if (motion == null) {
                Log.w(TAG, "skip pair build failed stem=" + stem(jpg.getName()));
                return;
            }
            String displayName = safeName(stem(jpg.getName()) + "_F18droid_MOTION.jpg");
            String uri = insertImage(app, displayName, motion, info.creationTimeMs > 0
                    ? info.creationTimeMs : jpg.lastModified());
            if (uri == null) {
                Log.w(TAG, "insert failed stem=" + stem(jpg.getName()));
                return;
            }
            Set<String> updated = new HashSet<>(seen);
            updated.add(captureId);
            prefs.edit().putStringSet(DEDUP_KEY, updated).apply();
            Log.i(TAG, "motion synced file=" + displayName + " uri=" + uri
                    + " jpeg=" + jpeg.length + " video=" + video.length + " mime=" + mime
                    + " sourceMov=" + info.mimeType + " rotation=" + info.rotationDegrees
                    + " durationMs=" + info.durationMs
                    + " presentationUs=" + presentationUs + " bytes=" + motion.length
                    + " virtual_exif=" + (normalizedJpeg != jpeg ? "rewritten" : "unchanged"));
        } catch (Exception e) {
            Log.w(TAG, "motion sync failed stem=" + stem(jpg.getName()) + " err=" + e);
        } finally {
            IN_FLIGHT.remove(key);
        }
    }

    /** Builds a Motion Photo 1.0 JPEG: XMP in the primary JPEG, video appended after EOI. */
    static byte[] buildMotionPhotoJpeg(byte[] jpeg, byte[] video, String videoMime, long presentationUs) {
        if (jpeg == null || jpeg.length < 4 || (jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8
                || video == null || video.length == 0) return null;
        String xml = xmpPacket(video.length, videoMime, presentationUs);
        byte[] xmp = xml.getBytes(StandardCharsets.UTF_8);
        byte[] ns = "http://ns.adobe.com/xap/1.0/\0".getBytes(StandardCharsets.US_ASCII);
        int segmentLen = 2 + ns.length + xmp.length;
        if (segmentLen > 65535) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(jpeg.length + video.length + segmentLen + 4);
        out.write(0xFF); out.write(0xD8);
        out.write(0xFF); out.write(0xE1);
        out.write((segmentLen >> 8) & 0xFF); out.write(segmentLen & 0xFF);
        out.write(ns, 0, ns.length);
        out.write(xmp, 0, xmp.length);
        out.write(jpeg, 2, jpeg.length - 2);
        out.write(video, 0, video.length);
        return out.toByteArray();
    }

    private static String xmpPacket(int videoLength, String videoMime, long presentationUs) {
        return "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"
                + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"F18droid\">\n"
                + " <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n"
                + "  <rdf:Description rdf:about=\"\"\n"
                + "    xmlns:Camera=\"http://ns.google.com/photos/1.0/camera/\"\n"
                + "    xmlns:Container=\"http://ns.google.com/photos/1.0/container/\"\n"
                + "    xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\">\n"
                + "   <Camera:MotionPhoto>1</Camera:MotionPhoto>\n"
                + "   <Camera:MotionPhotoVersion>1</Camera:MotionPhotoVersion>\n"
                + "   <Camera:MotionPhotoPresentationTimestampUs>" + presentationUs + "</Camera:MotionPhotoPresentationTimestampUs>\n"
                + "   <Container:Directory>\n"
                + "    <rdf:Seq>\n"
                + "     <rdf:li rdf:parseType=\"Resource\">\n"
                + "      <Container:Item Item:Semantic=\"Primary\" Item:Mime=\"image/jpeg\" Item:Length=\"0\"/>\n"
                + "     </rdf:li>\n"
                + "     <rdf:li rdf:parseType=\"Resource\">\n"
                + "      <Container:Item Item:Semantic=\"MotionPhoto\" Item:Mime=\"" + videoMime + "\" Item:Length=\"" + videoLength + "\"/>\n"
                + "     </rdf:li>\n"
                + "    </rdf:Seq>\n"
                + "   </Container:Directory>\n"
                + "  </rdf:Description>\n"
                + " </rdf:RDF>\n"
                + "</x:xmpmeta>\n"
                + "<?xpacket end=\"w\"?>";
    }

    private static final class Sample {
        final long ptsUs;
        final int flags;
        final byte[] data;
        Sample(long ptsUs, int flags, byte[] data) { this.ptsUs = ptsUs; this.flags = flags; this.data = data; }
    }

    /** Lossless remux MOV (H.264 + AAC) to MP4 for Android gallery Motion Photo support. */
    static byte[] remuxToMp4(Context context, byte[] mov, int rotationDegrees) {
        File in = null, out = null;
        MediaExtractor extractor = null;
        MediaMuxer muxer = null;
        try {
            File dir = context.getCacheDir();
            if (dir == null) dir = new File(System.getProperty("java.io.tmpdir", "/tmp"));
            in = File.createTempFile("f18-motion-in-", ".mov", dir);
            out = File.createTempFile("f18-motion-out-", ".mp4", dir);
            try (FileOutputStream fos = new FileOutputStream(in)) { fos.write(mov); }
            extractor = new MediaExtractor();
            extractor.setDataSource(in.getAbsolutePath());
            int videoTrack = -1, audioTrack = -1;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m == null) continue;
                if (m.startsWith("video/") && videoTrack < 0) videoTrack = i;
                else if (m.startsWith("audio/") && audioTrack < 0) audioTrack = i;
            }
            if (videoTrack < 0) return null;
            muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (rotationDegrees == 90 || rotationDegrees == 180 || rotationDegrees == 270) {
                muxer.setOrientationHint(rotationDegrees);
            }
            int outVideo = muxer.addTrack(extractor.getTrackFormat(videoTrack));
            int outAudio = audioTrack >= 0 ? muxer.addTrack(extractor.getTrackFormat(audioTrack)) : -1;
            int[] src = {videoTrack, audioTrack};
            int[] dst = {outVideo, outAudio};
            java.util.List<Sample>[] all = new java.util.List[2];
            ByteBuffer buffer = ByteBuffer.allocate(1024 * 1024);
            for (int k = 0; k < 2; k++) {
                all[k] = new java.util.ArrayList<>();
                if (src[k] < 0) continue;
                extractor.selectTrack(src[k]);
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                while (true) {
                    // MediaExtractor can keep samples from previously selected tracks visible after
                    // selectTrack()/seekTo(); never attribute a sample to a track unless the
                    // extractor explicitly reports that exact input track index.
                    int actualTrack = extractor.getSampleTrackIndex();
                    if (actualTrack < 0) break;
                    if (actualTrack != src[k]) {
                        if (!extractor.advance()) break;
                        continue;
                    }
                    int size = extractor.readSampleData(buffer, 0);
                    if (size < 0) break;
                    byte[] data = new byte[size];
                    buffer.position(0);
                    buffer.get(data, 0, size);
                    long pts = extractor.getSampleTime();
                    int flags = extractor.getSampleFlags() & (android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME
                            | android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    all[k].add(new Sample(pts, flags, data));
                    if (!extractor.advance()) break;
                }
                // Unselect the copied track before selecting the next one; otherwise both tracks
                // stay selected and the following loop can read video NAL samples into the AAC
                // output track after seekTo(0, ...).
                extractor.unselectTrack(src[k]);
            }
            muxer.start();
            int[] idx = {0, 0};
            android.media.MediaCodec.BufferInfo info = new android.media.MediaCodec.BufferInfo();
            while (idx[0] < all[0].size() || (audioTrack >= 0 && idx[1] < all[1].size())) {
                int pick = -1;
                for (int k = 0; k < 2; k++) {
                    if (k == 1 && audioTrack < 0) continue;
                    if (idx[k] >= all[k].size()) continue;
                    if (pick < 0 || all[k].get(idx[k]).ptsUs < all[pick].get(idx[pick]).ptsUs) pick = k;
                }
                if (pick < 0) break;
                Sample sm = all[pick].get(idx[pick]++);
                info.offset = 0;
                info.size = sm.data.length;
                info.presentationTimeUs = sm.ptsUs;
                info.flags = sm.flags;
                muxer.writeSampleData(dst[pick], ByteBuffer.wrap(sm.data), info);
            }
            muxer.stop();
            muxer.release();
            muxer = null;
            extractor.release();
            extractor = null;
            byte[] mp4 = readFile(out);
            Log.i(TAG, "remux ok videoTrack=" + videoTrack + " audioTrack=" + audioTrack
                    + " videoSamples=" + all[0].size() + " audioSamples=" + (audioTrack >= 0 ? all[1].size() : 0)
                    + " rotation=" + rotationDegrees + " bytes=" + mp4.length);
            return mp4.length > 0 ? mp4 : null;
        } catch (Exception e) {
            Log.w(TAG, "remux failed; keeping original QuickTime " + e);
            return null;
        } finally {
            if (muxer != null) try { muxer.release(); } catch (RuntimeException ignored) {}
            if (extractor != null) try { extractor.release(); } catch (RuntimeException ignored) {}
            if (in != null) in.delete();
            if (out != null) out.delete();
        }
    }

    private static String safeName(String name) {
        String n = name.replace('/', '_').replace('\\', '_').trim();
        return n.isEmpty() ? "IMG_F18droid_MOTION.jpg" : n;
    }

    private static String insertImage(Context context, String displayName, byte[] data, long dateTaken) {
        ContentResolver resolver = context.getContentResolver();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        ContentValues v = new ContentValues();
        v.put(MediaStore.Images.Media.DISPLAY_NAME, displayName);
        v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        v.put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PATH);
        v.put(MediaStore.Images.Media.DATE_TAKEN, dateTaken > 0 ? dateTaken : System.currentTimeMillis());
        v.put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000L);
        v.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = resolver.insert(collection, v);
        if (uri == null) return null;
        try {
            try (OutputStream os = resolver.openOutputStream(uri, "w")) {
                if (os == null) throw new IOException("openOutputStream null");
                os.write(data);
                os.flush();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            return uri.toString();
        } catch (Exception e) {
            Log.w(TAG, "write motion photo failed uri=" + uri + " err=" + e);
            try { resolver.delete(uri, null, null); } catch (Exception ignored) {}
            return null;
        }
    }

    private static byte[] readFile(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(f.length(), 64L * 1024 * 1024));
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
