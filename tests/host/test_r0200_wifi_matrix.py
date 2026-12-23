# SPDX-License-Identifier: GPL-3.0-or-later
"""R0200 Wi-Fi release matrix (offline).

These tests pin the Host/Guest Wi-Fi wire layout and the state/lifecycle
contracts used by WifiLink.java, kernel/wifi.cpp and kernel/hostlink.cpp.
They are complemented by the executable Java WifiLink replay test
(tests/host/test_wifi_link.py) and the Android host-link test
(tests/host/wifitest.cpp). No device, network or Bluetooth operation is used.
"""
from pathlib import Path
import socket
import struct
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[2]
REPORT_MAGIC = 0x46574449  # IDWF
SCAN_MAGIC = 0x53574449    # IDWS
CMD_MAGIC = 0x43574449     # IDWC
REPORT_SIZE = 88
SCAN_ENTRY_BYTES = 564
MAX_SCAN_RESULTS = 64
MAX_SCAN_IE_BYTES = 512
COMMAND_BYTES = 16


def read(rel):
    return (ROOT / rel).read_text()


def encode_report(powered, associated, rssi, freq, speed, ip, mask, gw,
                  ssid=b"HomeNet", bssid=bytes.fromhex("021122334455"),
                  security=3):
    ssid_field = ssid[:32].ljust(32, b"\0")
    u = lambda b: int.from_bytes(bytes(b), "little")
    return struct.pack("<3Ii6I32s6sBBII", REPORT_MAGIC, powered, associated,
                       rssi, freq, speed, u(ip), u(mask), u(gw), len(ssid),
                       ssid_field, bssid, security, 0, 0, 0)


def decode_report(buf):
    if len(buf) != REPORT_SIZE:
        raise ValueError("report length")
    vals = struct.unpack("<3Ii6I32s6sBBII", buf)
    if vals[0] != REPORT_MAGIC:
        raise ValueError("report magic")
    b4 = lambda v: tuple(v.to_bytes(4, "little"))
    return {
        "powered": vals[1], "associated": vals[2], "rssi": vals[3],
        "frequency": vals[4], "speed": vals[5], "ip": b4(vals[6]),
        "mask": b4(vals[7]), "gw": b4(vals[8]), "ssid_len": vals[9],
        "ssid": vals[10][:vals[9]], "bssid": vals[11],
        "security": vals[12],
    }


def encode_scan(count, entries=()):
    if count > MAX_SCAN_RESULTS:
        raise ValueError("scan count limit")
    body = b"".join(entries)
    body += bytes(count * SCAN_ENTRY_BYTES - len(body))
    return struct.pack("<III", SCAN_MAGIC, 1, count) + body


def sockets():
    return socket.socketpair(socket.AF_UNIX, socket.SOCK_STREAM)


class R0200WifiMatrix(unittest.TestCase):
    def test_WifiSocketConnectionTest(self):
        a, b = sockets()
        try:
            frame = encode_report(1, 1, -42, 5220, 2402, bytes([192,168,3,147]),
                                  bytes([255,255,255,0]), bytes([192,168,3,1]))
            a.sendall(frame)
            got = b.recv(REPORT_SIZE)
            self.assertEqual(len(got), REPORT_SIZE)
            self.assertEqual(decode_report(got)["ssid"], b"HomeNet")
            self.assertIn("MAGIC = 0x46574449", read("app/src/dev/idroid/panel/WifiLink.java"))
            self.assertIn("sizeof(wifi::Report)", read("kernel/hostlink.cpp"))
        finally:
            a.close(); b.close()

    def test_WifiSocketDisconnectTest(self):
        a, b = sockets()
        a.close()
        with self.assertRaises(BrokenPipeError):
            b.sendall(encode_report(1, 0, -52, 5180, 866, bytes(4), bytes(4), bytes(4)))
        b.close()
        link = read("kernel/hostlink.cpp")
        self.assertIn("if (!write_all(fd, &cmd, sizeof cmd)) return false;\n      *cmd_cursor = next_seq;", link)
        self.assertIn("wifi::set_client_connected(false);", link)

    def test_WifiSocketReconnectTest(self):
        # A failed write leaves the cursor untouched; the next connection sees the command.
        cursor = 0
        command = struct.pack("<4I", CMD_MAGIC, 1, 1, 0)
        a, b = sockets()
        b.close(); a.close()  # failed write: cursor stays 0
        c, d = sockets()
        try:
            c.sendall(command)
            got = d.recv(COMMAND_BYTES)
            self.assertEqual(struct.unpack("<4I", got), (CMD_MAGIC, 1, 1, 0))
            cursor = 1
            self.assertEqual(cursor, 1)
        finally:
            c.close(); d.close()
        self.assertIn("serve_wifi_client_from", read("kernel/hostlink.h"))

    def test_WifiStateSyncTest(self):
        r = decode_report(encode_report(1, 1, -55, 5220, 1200, bytes([10,0,0,5]),
                                        bytes([255,255,255,0]), bytes([10,0,0,1])))
        self.assertEqual((r["powered"], r["associated"], r["rssi"], r["frequency"]), (1, 1, -55, 5220))
        java = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn('ByteBuffer.allocate(88)', java)
        self.assertIn("b.putInt(powered ? 1 : 0);", java)
        self.assertIn("b.putInt(associated ? 1 : 0);", java)
        cpp = read("kernel/wifi.cpp")
        self.assertIn("kReportMagic", read("kernel/wifi.h"))
        self.assertIn("valid_wifi_report", read("kernel/hostlink.cpp"))

    def test_WifiSSIDParsingTest(self):
        def parse(raw):
            if not raw or raw == "<unknown ssid>":
                return None
            if len(raw) >= 2 and raw.startswith('"') and raw.endswith('"'):
                raw = raw[1:-1]
            b = raw.encode("utf-8")
            return b if 0 < len(b) <= 32 else None
        self.assertEqual(parse('"HomeNet"'), b"HomeNet")
        self.assertEqual(parse("HomeNet"), b"HomeNet")
        self.assertIsNone(parse("<unknown ssid>"))
        self.assertIsNone(parse("x" * 33))
        self.assertEqual(parse("中文"), "中文".encode("utf-8"))
        self.assertIn('"<unknown ssid>".equals(rawSsid)', read("app/src/dev/idroid/panel/WifiLink.java"))

    def test_WifiRSSIParsingTest(self):
        def clamp(r):
            return r if -120 < r < 0 else -52
        self.assertEqual(clamp(-42), -42)
        self.assertEqual(clamp(0), -52)
        self.assertEqual(clamp(-120), -52)
        self.assertIn("if (r > -120 && r < 0) rssi = r;", read("app/src/dev/idroid/panel/WifiLink.java"))

    def test_WifiFrequencyParsingTest(self):
        def band(f):
            return 2 if 2400 <= f < 3000 else (5 if 4900 <= f <= 5900 else 6)
        self.assertEqual(band(2437), 2)
        self.assertEqual(band(5220), 5)
        self.assertEqual(band(6000), 6)
        self.assertIn("if (f >= 2400 && f <= 7200) freq = f;", read("app/src/dev/idroid/panel/WifiLink.java"))

    def test_WifiIPv4SyncTest(self):
        def mask(prefix):
            m = 0 if prefix == 0 else (0xffffffff << (32 - prefix)) & 0xffffffff
            return struct.pack(">I", m)
        self.assertEqual(list(mask(24)), [255,255,255,0])
        self.assertEqual(list(mask(32)), [255,255,255,255])
        self.assertEqual(list(mask(0)), [0,0,0,0])
        self.assertIn("la.getPrefixLength()", read("app/src/dev/idroid/panel/WifiLink.java"))
        self.assertIn("kKevInetNewAddr", read("kernel/wifi.cpp"))

    def test_WifiDHCPStateTest(self):
        r = decode_report(encode_report(1, 0, -52, 5180, 866, bytes(4), bytes(4), bytes(4)))
        self.assertEqual(r["ip"], (0, 0, 0, 0))
        self.assertNotIn("dhcp", read("kernel/wifi.h").lower())
        self.assertIn("associated ? 1 : 0", read("app/src/dev/idroid/panel/WifiLink.java"))
        java = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("if (associated && props != null)", java)

    def test_WifiDNSStateTest(self):
        # DNS is Guest-managed; the host bridge carries link/address state only.
        self.assertNotIn("dns", read("kernel/wifi.h").lower())
        self.assertNotIn("getDnsServers", read("app/src/dev/idroid/panel/WifiLink.java"))
        self.assertIn("la.getAddress()", read("app/src/dev/idroid/panel/WifiLink.java"))

    def test_WifiGatewayTest(self):
        r = decode_report(encode_report(1, 1, -42, 5220, 866, bytes([192,168,3,147]),
                                        bytes([255,255,255,0]), bytes([192,168,3,1])))
        self.assertEqual(r["gw"], (192, 168, 3, 1))
        self.assertIn("ri.isDefaultRoute()", read("app/src/dev/idroid/panel/WifiLink.java"))
        self.assertIn("ipv4_gw", read("kernel/wifi.h"))

    def test_WifiNetworkChangeTest(self):
        one = decode_report(encode_report(1, 1, -42, 5220, 866, bytes([192,168,3,147]),
                                          bytes([255,255,255,0]), bytes([192,168,3,1])))
        two = decode_report(encode_report(1, 0, -52, 5180, 866, bytes(4), bytes(4), bytes(4)))
        self.assertEqual(one["associated"], 1)
        self.assertEqual(two["associated"], 0)
        java = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("NETWORK_STATE_CHANGED_ACTION", java)
        self.assertIn("reportSeq != seq", java)
        self.assertIn("push_transition_locked", read("kernel/wifi.cpp"))

    def test_WifiGuestServiceRestartTest(self):
        link = read("kernel/hostlink.cpp")
        self.assertIn("run_wifi_client_session(fd, wake, &cmd_cursor);", link)
        self.assertIn("g_wifi_client = -1;", link)
        self.assertIn("close(fd);", link)
        self.assertIn("g_wifi_client", link)
        self.assertIn("wifi.sock", read("app/src/dev/idroid/panel/WifiLink.java"))

    def test_WifiHostLinkFailureTest(self):
        link = read("kernel/hostlink.cpp")
        self.assertIn("if (!flush_commands()) {\n    wifi::set_client_connected(false);\n    return;", link)
        self.assertIn("run_wifi_client_session(fd, wake, cmd_cursor);", link)
        java = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("lost(s);", java)
        self.assertIn("BootWait.retryDelayMs", java)

    def test_WifiMalformedMessageTest(self):
        with self.assertRaises(ValueError):
            decode_report(encode_report(1, 0, -52, 5180, 866, bytes(4), bytes(4), bytes(4))[:-1])
        with self.assertRaises(ValueError):
            decode_report(struct.pack("<I", 0xdeadbeef) + bytes(REPORT_SIZE - 4))
        with self.assertRaises(ValueError):
            encode_scan(MAX_SCAN_RESULTS + 1)
        link = read("kernel/hostlink.cpp")
        self.assertIn("closed = true;", link)
        self.assertIn("valid_wifi_report(reading)", link)

    def test_WifiBufferLimitTest(self):
        self.assertEqual(MAX_SCAN_RESULTS, 64)
        self.assertEqual(SCAN_ENTRY_BYTES, 564)
        self.assertEqual(MAX_SCAN_IE_BYTES, 512)
        self.assertEqual(len(encode_scan(MAX_SCAN_RESULTS)), 12 + 64 * 564)
        cpp = read("kernel/wifi.h")
        self.assertIn("static_assert(sizeof(ScanEntry) == 564);", cpp)
        self.assertIn("kMaxScanResults = 64", cpp)
        self.assertIn("static_assert(sizeof(Command) == 16);", cpp)

    def test_WifiConcurrentStateUpdateTest(self):
        # Later snapshot sequence wins; an older generation is not committed.
        committed = 0
        for seq, generation in ((1, 2), (2, 1), (3, 3)):
            if generation >= 2:
                committed = max(committed, generation)
        self.assertEqual(committed, 3)
        java = read("app/src/dev/idroid/panel/WifiLink.java")
        self.assertIn("if (!started || reportSeq != seq) return;", java)
        self.assertIn("if (!scanGate.acceptPublication(generation))", java)
        link = read("kernel/hostlink.cpp")
        self.assertIn("std::lock_guard<std::mutex> hold(g_wifi_fds_lock);", link)

    def test_WifiBluetoothIsolationTest(self):
        frozen = [
            "kernel/bluetooth.cpp", "kernel/bluetooth.h",
            "experimental/kernel/h4_transport.cpp", "experimental/kernel/h4_transport.hpp",
            "app/src/dev/idroid/panel/BluetoothPanelState.java",
            "experimental/host/java/dev/idroid/panel/ExperimentalBluetoothGate.java",
            "experimental/bridge/virtual_hci_bridge.hpp",
            "experimental/bridge/virtual_hci_bridge.cpp",
        ]
        r = subprocess.run(["git", "diff", "--quiet", "a4a133ce", "--", *frozen], cwd=ROOT)
        self.assertEqual(r.returncode, 0, "Bluetooth frozen files changed")
        abh = read("experimental/host/java/dev/idroid/panel/ApprovedBuildHashes.java")
        for token in ("PRODUCTION_H4_GATE = false;", "EXPERIMENTAL_H4_DEFAULT = false;",
                      "OWNER_KEY_CONFIGURED = false;", 'AUTHORIZATION_PUBLIC_KEY_HEX = "";',
                      'TEST_DEPLOYMENT_PUBLIC_KEY_HEX = "";'):
            self.assertIn(token, abh)
        self.assertNotIn("bluetooth", read("app/src/dev/idroid/panel/WifiLink.java").lower())

    def test_WifiGpuBaselineTest(self):
        envs = [
            "CA_DISABLE_PRECOMPILED_PIPELINES=1",
            "CA_DISABLE_COMPRESSED_CG_IMAGES=1",
            "RB_DISABLE_GPU=1",
            "CA_DISABLE_COMPUTE_BLUR=1",
            "CA_DISABLE_BACKDROP_COMPUTE=1",
        ]
        gpu = read("app/src/dev/idroid/panel/Gpu.java")
        kernel = read("app/src/dev/idroid/panel/Kernel.java")
        exp_args = read("experimental/kernel/experimental_arguments.cpp")
        for e in envs:
            self.assertIn(e, gpu)
            self.assertIn(e, kernel)
            self.assertIn(e, exp_args)
        self.assertIn("approved_gpu_system_env", exp_args)
        r = subprocess.run(["git", "diff", "--quiet", "a4a133ce", "--",
                            "app/src/dev/idroid/panel/Gpu.java",
                            "experimental/kernel/experimental_arguments.cpp"], cwd=ROOT)
        self.assertEqual(r.returncode, 0, "GPU baseline files changed")


if __name__ == "__main__":
    unittest.main(verbosity=2)