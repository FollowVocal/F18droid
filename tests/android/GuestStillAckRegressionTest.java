// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

/** HOST MOCK regression: CAMERA-10.11 StillImage ACK protocol unchanged by MediaStore work. */
public final class GuestStillAckRegressionTest {
    public static void main(String[] args) {
        String id = "cap-1798108052373-1c4f0c188b7c3b97";
        long ts = 15848306341898L;
        byte[] hostFrame = new byte[1 + 8 + 2 + id.length() + 16];
        hostFrame[0] = 3;
        java.nio.ByteBuffer.wrap(hostFrame).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(1, ts);
        byte[] body = StillAck.bodyFromHostFrame(hostFrame, id, 18874413);
        StillAck ack = StillAck.parseBody(body);
        if (ack == null || !id.equals(ack.captureId) || ack.timestampNs != ts
                || ack.status != StillAck.STATUS_OK || ack.byteCount != 18874413 || ack.errorCode != 0)
            throw new AssertionError("StillAck wire mismatch");
        StillAck.Tracker tracker = new StillAck.Tracker();
        StillAck.Tracker.Entry entry = tracker.expect(id, ts, 1000L);
        StillAck.Tracker.AckResult first = tracker.onAck(ack, 1100L);
        if (first.kind != StillAck.Tracker.Kind.MATCHED || !entry.isAcked())
            throw new AssertionError("ACK not matched: " + first.kind);
        StillAck.Tracker.AckResult duplicate = tracker.onAck(ack, 1150L);
        if (duplicate.kind != StillAck.Tracker.Kind.DUPLICATE)
            throw new AssertionError("duplicate ACK not ignored: " + duplicate.kind);
        StillAck.Tracker.Entry pending = tracker.expect("cap-timeout", 222L, 2000L);
        if (tracker.expire(5000L, 2000L).size() != 1 || !pending.isTimedOut())
            throw new AssertionError("timeout not recorded");
        // Timeout must not remove an already committed Gallery photo.
        byte[] jpeg = MediaStoreTestSupport.cameraJpeg(4096, 3072, null);
        GalleryTestSupport.FakeSink sink = new GalleryTestSupport.FakeSink();
        GalleryTestSupport.FakeDedup dedup = new GalleryTestSupport.FakeDedup();
        CameraGallery.Result saved = MediaStoreTestSupport.mirrorWithSink(jpeg, 777L, sink, dedup,
                MediaStoreTestSupport.mainPortrait(1798108052373L));
        if (!saved.ok || sink.rows.get(saved.uri) == null)
            throw new AssertionError("Gallery photo missing after ACK timeout scenario");
        System.out.println("GuestStillAckRegressionTest: PASS");
    }
}
