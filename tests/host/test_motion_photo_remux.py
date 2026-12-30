#!/usr/bin/env python3
"""Offline regression test for F18droid Motion Photo remux output.

This test validates the actual production output produced by
MotionPhotoGallery.remuxToMp4() on device. It never implements a substitute
remuxer. Pass either --baseline-motion-jpg (the known-bad 1410 Motion Photo,
expected to FAIL strict AAC decode with 72 video packets mixed into AAC), or
--fixed-motion-jpg (a new Motion Photo captured with the fixed APK), together
with the Guest source MOV.

Requires ffmpeg/ffprobe 6.x (use --ffmpeg / --ffprobe or put them in PATH).
"""
import argparse
import array
import hashlib
import json
import math
import re
import subprocess
import sys
import tempfile
from pathlib import Path

XMP_LENGTH_RE = re.compile(rb'Item:Length="(\d+)"')


def run(cmd, timeout=120):
    p = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    return p.returncode, p.stdout, p.stderr.decode("utf-8", "replace")


def extract_motion_mp4(jpeg_path, out_mp4):
    data = Path(jpeg_path).read_bytes()
    lengths = XMP_LENGTH_RE.findall(data)
    if len(lengths) < 2:
        raise AssertionError(f"no MotionPhoto Item:Length in {jpeg_path}")
    mp4_len = int(lengths[-1])
    if mp4_len <= 0 or mp4_len > len(data):
        raise AssertionError(f"invalid Item:Length {mp4_len} for {len(data)} bytes")
    mp4 = data[-mp4_len:]
    if mp4[4:8] != b"ftyp":
        raise AssertionError(f"appended MP4 does not start with ftyp: {mp4[:16].hex()}")
    Path(out_mp4).write_bytes(mp4)
    return mp4_len, len(data), mp4


def ffprobe_json(ffprobe, path, args):
    rc, out, err = run([ffprobe, "-v", "error"] + args + ["-of", "json", str(path)])
    if rc != 0:
        raise AssertionError(f"ffprobe failed rc={rc}: {err.strip()}")
    return json.loads(out.decode("utf-8"))


def probe_streams(ffprobe, path):
    return ffprobe_json(ffprobe, path, ["-show_streams"])["streams"]


def probe_packets(ffprobe, path, selector):
    select = selector[2:] if selector.startswith("0:") else selector
    return ffprobe_json(ffprobe, path, ["-select_streams", select, "-show_packets", "-show_data_hash", "sha256"])["packets"]


def raw_packets(ffmpeg, path, selector, tmpdir, label):
    raw_file = Path(tmpdir) / f"{label}.raw"
    rc, _, err = run([ffmpeg, "-v", "error", "-y", "-i", str(path), "-map", selector, "-c", "copy", "-f", "data", str(raw_file)])
    if rc != 0:
        raise AssertionError(f"raw packet extraction failed {selector}: {err.strip()}")
    return raw_file.read_bytes()


def split_packets(ffmpeg, ffprobe, path, selector, tmpdir, label):
    packets = probe_packets(ffprobe, path, selector)
    raw = raw_packets(ffmpeg, path, selector, tmpdir, label)
    sizes = [int(p["size"]) for p in packets]
    if sum(sizes) != len(raw):
        raise AssertionError(f"{label}: raw length {len(raw)} != sum packet sizes {sum(sizes)}")
    off = 0
    out = []
    for p, size in zip(packets, sizes):
        payload = raw[off:off + size]
        off += size
        item = dict(p)
        item["bytes"] = payload
        item["sha256"] = hashlib.sha256(payload).hexdigest()
        out.append(item)
    return out


def is_avcc_start_code(payload):
    return payload[:4] == b"\x00\x00\x00\x01"


def contamination_stats(audio_packets, video_packets):
    """Annex-B video NAL leaked into AAC: starts 00 00 00 01 and payload[4:]
    equals a video packet payload[4:] (length-prefixed AVCC body)."""
    video_tails = {v["bytes"][4:] for v in video_packets if len(v["bytes"]) > 4}
    hits = []
    for i, a in enumerate(audio_packets):
        b = a["bytes"]
        if is_avcc_start_code(b) and len(b) > 4 and b[4:] in video_tails:
            hits.append(i)
    return hits


def strict_decode(ffmpeg, path):
    rc, _, err = run([
        ffmpeg, "-v", "error", "-xerror", "-i", str(path),
        "-map", "0:v:0", "-map", "0:a:0", "-f", "null", "-",
    ])
    return rc, err.strip()


def pcm_stats(ffmpeg, path):
    rc, out, err = run([
        ffmpeg, "-v", "error", "-xerror", "-i", str(path),
        "-map", "0:a:0", "-f", "s16le", "-ac", "1", "-ar", "48000", "-",
    ])
    if rc != 0:
        raise AssertionError(f"independent AAC decode failed rc={rc}: {err.strip()}")
    samples = array.array("h")
    samples.frombytes(out[:len(out) - (len(out) % 2)])
    if sys.byteorder != "little":
        samples.byteswap()
    if not samples:
        raise AssertionError("decoded PCM is empty")
    peak = max(abs(x) for x in samples)
    rms = math.sqrt(sum(x * x for x in samples) / len(samples))
    return {
        "samples": len(samples),
        "duration_s": len(samples) / 48000.0,
        "rms": rms,
        "peak": peak,
        "bytes": len(out),
    }


def first_last_pts(packets):
    pts = [float(p["pts_time"]) for p in packets if p.get("pts_time") not in (None, "N/A")]
    return min(pts), max(pts)


def video_rotation(stream):
    for side in stream.get("side_data_list", []) or []:
        if "rotation" in side:
            try:
                return int(round(float(side["rotation"])))
            except (TypeError, ValueError):
                pass
    tags = stream.get("tags") or {}
    if "rotate" in tags:
        try:
            return int(round(float(tags["rotate"])))
        except (TypeError, ValueError):
            pass
    return None


def test_baseline(args, work):
    mp4_len, total, mp4 = extract_motion_mp4(args.baseline_motion_jpg, Path(work) / "baseline.mp4")
    src_v = split_packets(args.ffmpeg, args.ffprobe, args.source_mov, "0:v:0", work, "src_v")
    fault_v = split_packets(args.ffmpeg, args.ffprobe, args.baseline_motion_jpg and Path(work) / "baseline.mp4", "0:v:0", work, "fault_v")
    fault_a = split_packets(args.ffmpeg, args.ffprobe, Path(work) / "baseline.mp4", "0:a:0", work, "fault_a")
    hits = contamination_stats(fault_a, fault_v)
    rc, err = strict_decode(args.ffmpeg, Path(work) / "baseline.mp4")
    ok = (
        mp4_len == len(mp4)
        and len(fault_v) == len(src_v)
        and len(fault_a) > len(src_v)
        and len(hits) > 0
        and rc != 0
        and ("channel element" in err or "Invalid data" in err)
    )
    result = {
        "name": "T1-baseline-fault-repro",
        "status": "PASS" if ok else "FAIL",
        "motion_jpeg_bytes": total,
        "xmp_item_length": mp4_len,
        "embedded_mp4_bytes": len(mp4),
        "video_packets": len(fault_v),
        "audio_packets": len(fault_a),
        "video_mixed_into_audio_packets": len(hits),
        "strict_text_decode_rc": rc,
        "strict_decode_error": err[:400],
    }
    print(json.dumps(result, indent=2, ensure_ascii=False))
    if not ok:
        raise AssertionError("baseline fault was not reproduced as expected")


def test_fixed(args, work):
    fixed_mp4_path = Path(work) / "fixed.mp4"
    mp4_len, total, mp4 = extract_motion_mp4(args.fixed_motion_jpg, fixed_mp4_path)
    src_streams = probe_streams(args.ffprobe, args.source_mov)
    out_streams = probe_streams(args.ffprobe, fixed_mp4_path)
    src_v_stream = next(s for s in src_streams if s["codec_type"] == "video")
    src_a_stream = next(s for s in src_streams if s["codec_type"] == "audio")
    out_v_stream = next(s for s in out_streams if s["codec_type"] == "video")
    out_a_stream = next(s for s in out_streams if s["codec_type"] == "audio")
    src_v = split_packets(args.ffmpeg, args.ffprobe, args.source_mov, "0:v:0", work, "src_v")
    src_a = split_packets(args.ffmpeg, args.ffprobe, args.source_mov, "0:a:0", work, "src_a")
    out_v = split_packets(args.ffmpeg, args.ffprobe, fixed_mp4_path, "0:v:0", work, "out_v")
    out_a = split_packets(args.ffmpeg, args.ffprobe, fixed_mp4_path, "0:a:0", work, "out_a")
    hits = contamination_stats(out_a, out_v)
    src_a_hashes = {p["sha256"] for p in src_a}
    out_a_hashes = [p["sha256"] for p in out_a]
    non_source_audio = [i for i, h in enumerate(out_a_hashes) if h not in src_a_hashes]
    decoded = pcm_stats(args.ffmpeg, fixed_mp4_path)
    rc, strict_err = strict_decode(args.ffmpeg, fixed_mp4_path)

    # T2 track ownership
    t2_ok = (
        len(out_v) == len(src_v)
        and len(out_a) >= len(src_a) - 2
        and len(out_a) <= len(src_a)
        and len(non_source_audio) == 0
        and len(hits) == 0
        and all(not is_avcc_start_code(p["bytes"]) for p in out_a)
        and all(p["bytes"][:1] != b"\x00" for p in out_a if p["bytes"][:4] == b"\x00\x00\x00\x01")
    )
    # T3 strict full decode
    t3_ok = rc == 0 and strict_err == ""
    # T4 independent PCM decode
    t4_ok = decoded["samples"] > 0 and decoded["rms"] > 0 and decoded["peak"] > 0 and abs(decoded["duration_s"] - float(out_a_stream.get("duration", 0))) < 0.08
    # T5 video completeness & orientation
    src_rot = video_rotation(src_v_stream)
    out_rot = video_rotation(out_v_stream)
    video_hash_match = [p["sha256"] for p in out_v] == [p["sha256"] for p in src_v]
    # T6 sync
    src_v0, src_v1 = first_last_pts(src_v)
    src_a0, src_a1 = first_last_pts(src_a)
    out_v0, out_v1 = first_last_pts(out_v)
    out_a0, out_a1 = first_last_pts(out_a)
    # Match the first output audio packet to its source packet PTS (source has 2 pre-roll packets
    # with larger negative PTS that MediaExtractor intentionally starts after).
    src_pts_by_hash = {}
    for sp in src_a:
        src_pts_by_hash.setdefault(sp["sha256"], float(sp["pts_time"]))
    matched_source_pts = src_pts_by_hash.get(out_a[0]["sha256"])
    t6_ok = (
        abs(out_v0 - src_v0) <= 0.002
        and matched_source_pts is not None
        and abs(out_a0 - matched_source_pts) <= 0.002
        and abs((out_a0 - out_v0) - (matched_source_pts - src_v0)) <= 0.002
        and abs((out_v1 - out_v0) - (src_v1 - src_v0)) <= 0.05
        and abs((out_a1 - out_a0) - (src_a1 - matched_source_pts)) <= 0.05
        and abs(float(out_v_stream.get("duration", 0)) - float(src_v_stream.get("duration", 0))) <= 0.05
        and abs(float(out_a_stream.get("duration", 0)) - float(src_a_stream.get("duration", 0))) <= 0.08
    )
    # T7 input track layout handling: actual Guest MOV is video + timed metadata + audio;
    # output must be exactly video + audio, selected by MIME rather than track number.
    src_types = [s["codec_type"] for s in src_streams]
    out_types = [s["codec_type"] for s in out_streams]
    t7_ok = (
        src_types.count("video") == 1 and src_types.count("audio") == 1
        and len(out_types) == 2 and out_types.count("video") == 1 and out_types.count("audio") == 1
        and src_v_stream["codec_name"] == out_v_stream["codec_name"]
        and src_a_stream["codec_name"] == out_a_stream["codec_name"]
        and src_a_stream.get("sample_rate") == out_a_stream.get("sample_rate")
        and src_a_stream.get("channels") == out_a_stream.get("channels")
    )
    results = [
        {"name": "T2-track-ownership-no-contamination", "status": "PASS" if t2_ok else "FAIL",
         "video_packets": len(out_v), "source_video_packets": len(src_v),
         "audio_packets": len(out_a), "source_audio_packets": len(src_a),
         "non_source_audio_packets": len(non_source_audio),
         "video_mixed_into_audio_packets": len(hits),
         "source_audio_packets_omitted": len(src_a) - len(out_a)},
        {"name": "T3-full-strict-av-decode", "status": "PASS" if t3_ok else "FAIL",
         "ffmpeg_rc": rc, "error": strict_err[:400]},
        {"name": "T4-independent-aac-pcm-decode", "status": "PASS" if t4_ok else "FAIL",
         "decoded": decoded},
        {"name": "T5-video-completeness-orientation", "status": "PASS" if (len(out_v) == len(src_v) and video_hash_match and src_rot == out_rot) else "FAIL",
         "out_video_packets": len(out_v), "source_video_packets": len(src_v),
         "video_payload_hashes_all_match": video_hash_match,
         "source_rotation": src_rot, "out_rotation": out_rot,
         "out_video_duration": out_v_stream.get("duration")},
        {"name": "T6-av-sync-relative-timing", "status": "PASS" if t6_ok else "FAIL",
         "source_first_video_pts": src_v0, "out_first_video_pts": out_v0,
         "source_matched_audio_pts": matched_source_pts, "out_first_audio_pts": out_a0,
         "source_last_video_pts": src_v1, "out_last_video_pts": out_v1,
         "source_last_audio_pts": src_a1, "out_last_audio_pts": out_a1,
         "out_relative_av_offset": out_a0 - out_v0,
         "source_relative_matched_offset": None if matched_source_pts is None else matched_source_pts - src_v0},
        {"name": "T7-track-layout-metadata-middle", "status": "PASS" if t7_ok else "FAIL",
         "source_stream_types": src_types, "out_stream_types": out_types,
         "source_audio": [src_a_stream.get("codec_name"), src_a_stream.get("sample_rate"), src_a_stream.get("channels")],
         "out_audio": [out_a_stream.get("codec_name"), out_a_stream.get("sample_rate"), out_a_stream.get("channels")]},
    ]
    summary = {
        "name": "fixed-motion-photo",
        "status": "PASS" if all(r["status"] == "PASS" for r in results) else "FAIL",
        "motion_jpeg_bytes": total,
        "xmp_item_length": mp4_len,
        "embedded_mp4_bytes": len(mp4),
        "source_mov_bytes": Path(args.source_mov).stat().st_size,
        "tests": results,
    }
    rendered = json.dumps(summary, indent=2, ensure_ascii=False)
    if args.json_out:
        Path(args.json_out).write_text(rendered + "\n")
    print(rendered)
    if not all(r["status"] == "PASS" for r in results):
        raise AssertionError("one or more fixed Motion Photo checks failed")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--source-mov", required=True)
    ap.add_argument("--baseline-motion-jpg")
    ap.add_argument("--fixed-motion-jpg")
    ap.add_argument("--ffmpeg", default="ffmpeg")
    ap.add_argument("--ffprobe", default="ffprobe")
    ap.add_argument("--json-out")
    args = ap.parse_args()
    if not args.baseline_motion_jpg and not args.fixed_motion_jpg:
        ap.error("provide --baseline-motion-jpg and/or --fixed-motion-jpg")
    with tempfile.TemporaryDirectory(prefix="f18-motion-test-") as work:
        if args.baseline_motion_jpg:
            test_baseline(args, work)
        if args.fixed_motion_jpg:
            test_fixed(args, work)
    print("ALL REQUESTED MOTION PHOTO TESTS PASSED")


if __name__ == "__main__":
    main()