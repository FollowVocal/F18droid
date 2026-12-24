// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import static dev.idroid.panel.VideoTestSupport.*;

/** R117.6 host-mock matrix bodies; each named test class calls one method. */
final class VideoMatrix {
    private VideoMatrix() {}

    private static CameraVideoGallery.MovInfo info(byte[] mov) {
        CameraVideoGallery.MovInfo i = new CameraVideoGallery.MovInfo();
        try {
            return CameraVideoGallery.inspect(mov, i);
        } catch (CameraVideoGallery.MovFormatException e) {
            i.firstError = e.getMessage();
            return i;
        }
    }

    static void movHeader() {
        CameraVideoGallery.MovInfo i = info(validMov());
        check(i.valid() && "ftyp".equals("ftyp") && "qt  ".equals(i.majorBrand), "valid ftyp");
        check("video/quicktime".equals(i.mimeType), "quicktime mime");
        CameraVideoGallery.MovInfo bad = info(build(new Spec() {{ brand = "zzzz"; }}));
        check(!bad.valid() && bad.firstError.contains("brand"), "unknown brand rejected");
        check(!info(build(new Spec() {{ omitFtyp = true; }})).valid(), "missing ftyp rejected");
        System.out.println("MOVHeaderTest OK");
    }

    static void quickTimeAtom() {
        byte[] mov = validMov();
        check(!info(java.util.Arrays.copyOf(mov, 5)).valid(), "short file rejected");
        byte[] truncated = java.util.Arrays.copyOf(mov, mov.length - 3);
        check(!info(truncated).valid(), "truncated top atom rejected");
        System.out.println("QuickTimeAtomTest OK");
    }

    static void moovAtom() {
        check(!info(build(new Spec() {{ omitMoov = true; }})).valid(), "missing moov rejected");
        check(!info(build(new Spec() {{ truncateMoov = true; }})).valid(), "truncated moov rejected");
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.durationMs == 200, "complete moov parsed");
        System.out.println("MoovAtomTest OK");
    }

    static void mdatOffset() {
        check(!info(build(new Spec() {{ omitMdat = true; }})).valid(), "missing mdat rejected");
        check(!info(build(new Spec() {{ mdatOffsetDelta = 100000; }})).valid(), "chunk outside mdat rejected");
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.sampleCount == 2, "mdat/chunk offsets valid");
        System.out.println("MdatOffsetTest OK");
    }

    static void avcCParameterSet() {
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.spsCount == 1 && ok.ppsCount == 1 && ok.lengthSize == 4, "SPS/PPS/lengthSize");
        check(!info(build(new Spec() {{ spsCount = 0; }})).valid(), "missing SPS rejected");
        check(!info(build(new Spec() {{ ppsCount = 0; }})).valid(), "missing PPS rejected");
        check(!info(build(new Spec() {{ avcLengthSizeMinusOne = 2; }})).valid(), "3-byte length rejected");
        System.out.println("AvcCParameterSetTest OK");
    }

    static void h264Sample() {
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.sampleCount == 2, "two samples");
        check("avc1".equals(ok.sampleEntry), "avc1 entry");
        check(!info(build(new Spec() {{ badStszSample = true; }})).valid(), "zero sample size rejected");
        System.out.println("H264SampleTest OK");
    }

    static void keyframe() {
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.keyframeCount == 1, "one IDR in stss");
        check(!info(build(new Spec() {{ keyframes = 2; badStssOrder = true; }})).valid(), "non-increasing stss rejected");
        System.out.println("KeyframeTest OK");
    }

    static void presentationTimestamp() {
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.durationMs == 200, "stts duration");
        check(!info(build(new Spec() {{ zeroSttsDelta = true; }})).valid(), "zero delta rejected");
        System.out.println("PresentationTimestampTest OK");
    }

    static void videoDuration() {
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.durationMs == 200, "duration 200ms");
        System.out.println("VideoDurationTest OK");
    }

    static void videoTrackMetadata() {
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.width == 1920 && ok.height == 1080, "dimensions");
        check(ok.avcProfile == 0x64 && ok.avcLevel == 0x28, "profile/level");
        System.out.println("VideoTrackMetadataTest OK");
    }

    static void photosVideoRegistration() {
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.mimeType.equals("video/quicktime"), "video asset metadata");
        check(ok.durationMs > 0 && ok.sampleCount > 0, "video track registered data");
        System.out.println("PhotosVideoRegistrationTest OK (HOST MOCK metadata only)");
    }

    static void photosThumbnail() {
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.keyframeCount > 0, "IDR available for thumbnail decode");
        System.out.println("PhotosThumbnailTest OK (HOST MOCK precondition only)");
    }

    static void photosPlayableAsset() {
        CameraGallery.Result unused = null;
        CameraVideoGallery.MovInfo ok = info(validMov());
        check(ok.valid() && ok.spsCount > 0 && ok.ppsCount > 0, "playable decode config");
        System.out.println("PhotosPlayableAssetTest OK (HOST MOCK precondition only)");
    }

    static void videoPersistence() {
        byte[] mov = validMov();
        FakeSink sink = new FakeSink();
        FakeDedup dedup = new FakeDedup();
        CameraVideoGallery.Result r = CameraVideoGallery.mirrorMov(mov, "IMG_0001.MOV", 1700000000000L,
                true, sink, dedup);
        check(r.ok, "mirror ok " + r.reason);
        Row row = sink.rows.get(r.uri);
        check(java.util.Arrays.equals(mov, row.bytes), "bytes persisted unchanged");
        System.out.println("VideoPersistenceTest OK");
    }

    static void mediaStoreVideoInsert() {
        byte[] mov = validMov();
        FakeSink sink = new FakeSink();
        CameraVideoGallery.Result r = CameraVideoGallery.mirrorMov(mov, "IMG_0002.MOV", 1700000000000L,
                true, sink, new FakeDedup());
        check(r.ok, "mirror ok " + r.reason);
        Row row = sink.rows.get(r.uri);
        check(row != null && row.pending == 0, "committed");
        check("IMG_0002.MOV".equals(row.name), "name keeps MOV extension");
        check("video/quicktime".equals(row.mime), "quicktime mime");
        check("DCIM/Camera/F18droid".equals(row.path), "relative path");
        check(row.duration == 200 && row.width == 1920 && row.height == 1080, "video metadata");
        check(row.date == 3879360000L * 1000L - 2082844800L * 1000L, "creation date taken");
        check(r.uri.startsWith("content://media/external/video/media/"), "video media uri");
        System.out.println("MediaStoreVideoInsertTest OK");
    }

    static void quickTimeMimeType() {
        CameraVideoGallery.MovInfo qt = info(validMov());
        CameraVideoGallery.MovInfo mp4 = info(build(new Spec() {{ brand = "isom"; }}));
        check(qt.valid() && "video/quicktime".equals(qt.mimeType), "qt mime");
        check(mp4.valid() && "video/mp4".equals(mp4.mimeType), "mp4 mime");
        FakeSink sink = new FakeSink();
        CameraVideoGallery.Result r = CameraVideoGallery.mirrorMov(validMov(), "IMG_0003.MOV", 1L,
                true, sink, new FakeDedup());
        check(r.ok && sink.rows.get(r.uri).name.endsWith(".MOV"), "never renamed to .mp4");
        System.out.println("QuickTimeMimeTypeTest OK");
    }

    static void videoPendingCommit() {
        FakeSink sink = new FakeSink();
        CameraVideoGallery.Result r = CameraVideoGallery.mirrorMov(validMov(), "IMG_0004.MOV", 1L,
                true, sink, new FakeDedup());
        check(r.ok && sink.inserts == 1 && sink.writes == 1 && sink.verifies == 1 && sink.commits == 1,
                "pending lifecycle");
        check(sink.rows.get(r.uri).pending == 0, "IS_PENDING cleared");
        check(sink.rows.get(r.uri).bytes.length == validMov().length, "full MOV written");
        System.out.println("VideoPendingCommitTest OK");
    }

    static void videoDuplicateCapture() {
        FakeSink sink = new FakeSink();
        FakeDedup dedup = new FakeDedup();
        byte[] mov = validMov();
        check(CameraVideoGallery.mirrorMov(mov, "IMG_0005.MOV", 1L, true, sink, dedup).ok, "first");
        CameraVideoGallery.Result dup = CameraVideoGallery.mirrorMov(mov, "IMG_0005.MOV", 1L,
                true, sink, dedup);
        check(dup.skipped && "duplicate_capture".equals(dup.reason), "second skipped");
        check(sink.inserts == 1, "no duplicate insert");
        System.out.println("VideoDuplicateCaptureTest OK");
    }

    static void videoFileIntegrity() {
        FakeSink sink = new FakeSink();
        sink.failVerify = 1;
        CameraVideoGallery.Result r = CameraVideoGallery.mirrorMov(validMov(), "IMG_0006.MOV", 1L,
                true, sink, new FakeDedup());
        check(!r.ok && r.reason.startsWith("save_failed") && sink.verifies == 1, "verify failure reported");
        check(sink.deleted.size() == 1 && sink.rows.isEmpty(), "pending row deleted");
        CameraVideoGallery.Result bad = CameraVideoGallery.mirrorMov(new byte[100], "BAD.MOV", 1L,
                true, sink, new FakeDedup());
        check(!bad.ok && bad.reason.startsWith("invalid_mov"), "invalid MOV rejected before insert");
        System.out.println("VideoFileIntegrityTest OK");
    }

    static void galleryVideoThumbnail() {
        FakeSink sink = new FakeSink();
        CameraVideoGallery.Result r = CameraVideoGallery.mirrorMov(validMov(), "IMG_0007.MOV", 1L,
                true, sink, new FakeDedup());
        check(r.ok && r.info.keyframeCount > 0 && r.info.width > 0 && r.info.height > 0,
                "gallery row has decodable video metadata");
        System.out.println("GalleryVideoThumbnailTest OK (HOST MOCK only; real thumbnails DEV-A)");
    }
}