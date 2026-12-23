#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Exercise the foreground app's camera encoder bridge (socket mode 8, AVC) with synthetic NV12
frames. Requires a connected device with the app installed, adb and ffmpeg.

Camera-only subset of upstream spikes/camera/test-encoder.py at 4ea48d7c; the AirPlay/display
HEVC mode 9 test is intentionally omitted from this camera port.
"""
import argparse
import struct
import subprocess
import threading


def record(command, width, height, frames, sync=2):
    """The Annex B stream and each frame's size."""
    with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as link:
        def read(count):
            data = link.stdout.read(count)
            if len(data) != count:
                raise RuntimeError("Hardware encoder unavailable")
            return data

        try:
            link.stdin.write(bytes([8]))
            link.stdin.flush()
            link.stdin.write(struct.pack(">II", width, height))
            link.stdin.flush()
            kinds = [7, 8]
            stream = bytearray()
            for size, kind in zip(struct.unpack(f">{len(kinds)}I", read(4 * len(kinds))), kinds):
                param = read(size)
                if (param[0] & 31) != kind:
                    raise ValueError("Invalid parameter set")
                stream.extend(b"\0\0\0\1" + param)
            sizes = []
            # Fill the guest encoder's six slots before reading the first reply.
            for start in range(0, len(frames), 6):
                batch = [bytes([i == sync]) + pixels
                         for i, pixels in enumerate(frames[start:start + 6], start)]
                # Beside the replies, as the guest sends: a large one can wait for its reader.
                writer = threading.Thread(target=lambda: (link.stdin.writelines(batch), link.stdin.flush()))
                writer.start()
                for i in range(start, start + len(batch)):
                    size, = struct.unpack(">i", read(4))
                    if i in (0, sync) and size <= 0:
                        raise ValueError(f"Missing sync frame {i}")
                    stream.extend(read(abs(size)))
                    sizes.append(abs(size))
                writer.join()
            return stream, sizes
        finally:
            link.terminate()


def check_colors(stream, width, height, hold):
    raw = subprocess.check_output(["ffmpeg", "-v", "error", "-xerror", "-f", "h264", "-i", "pipe:0",
                                   "-pix_fmt", "yuv420p", "-f", "rawvideo", "pipe:1"], input=stream)
    frame = width * height * 3 // 2
    if len(raw) != frame * len(COLORS) * hold:
        raise ValueError("Wrong frame count or dimensions")
    for i, expected in enumerate(COLORS):
        actual = tuple(raw[((i + 1) * hold - 1) * frame + offset] for offset in (0, width * height, width * height * 5 // 4))
        if any(abs(a - b) > 8 for a, b in zip(actual, expected)):
            raise ValueError(f"Color {i} expected YUV {expected}, got {actual}")


COLORS = [(81, 90, 240), (145, 54, 34), (41, 240, 110), (235, 128, 128),
          (16, 128, 128), (170, 166, 16), (106, 202, 222)]

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--package", default="dev.idroid.panel")
args = parser.parse_args()
bridge = ["adb", "shell", "-T", "run-as", args.package, "toybox", "nc", "-W", "8", "-U", "files/camera.sock"]
w, h = 1280, 720
hold = 1
solid = [bytes([y]) * (w * h) + bytes([u, v]) * (w * h // 4) for y, u, v in COLORS for _ in range(hold)]
data, _ = record(bridge, w, h, solid)
check_colors(data, w, h, hold)
print("AVC session: sync frames and YUV colors OK")
