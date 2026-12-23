// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4H offline tests. All controller interactions use MockH4Io; no device
// node or real HCI command is opened or transmitted by this test binary.
#include "h4_transport.hpp"

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

using namespace r11714h;

static int g_failures = 0;

static void report(const char* name, bool ok, const std::string& detail) {
    std::printf("TEST %s %s %s\n", name, ok ? "PASS" : "FAIL", detail.c_str());
    if (!ok) ++g_failures;
}

static void put32(std::vector<uint8_t>& b, uint32_t v) {
    b.push_back(static_cast<uint8_t>(v & 0xff));
    b.push_back(static_cast<uint8_t>((v >> 8) & 0xff));
    b.push_back(static_cast<uint8_t>((v >> 16) & 0xff));
    b.push_back(static_cast<uint8_t>((v >> 24) & 0xff));
}

struct PropSpec {
    std::string name;
    std::vector<uint8_t> value;
    bool placeholder = false;
};

static void appendProp(std::vector<uint8_t>& out, const std::string& name,
                       const std::vector<uint8_t>& value, bool placeholder = false) {
    uint8_t raw[32] = {0};
    std::memcpy(raw, name.data(), std::min(name.size(), size_t(31)));
    out.insert(out.end(), raw, raw + 32);
    uint32_t l = static_cast<uint32_t>(value.size()) | (placeholder ? 0x80000000u : 0u);
    put32(out, l);
    out.insert(out.end(), value.begin(), value.end());
    while (out.size() & 3u) out.push_back(0);
}

static std::vector<uint8_t> makeNode(const std::vector<PropSpec>& props,
                                     const std::vector<std::vector<uint8_t>>& children) {
    std::vector<uint8_t> out;
    put32(out, static_cast<uint32_t>(props.size()));
    put32(out, static_cast<uint32_t>(children.size()));
    for (const auto& p : props) appendProp(out, p.name, p.value, p.placeholder);
    for (const auto& c : children) out.insert(out.end(), c.begin(), c.end());
    return out;
}

static std::vector<uint8_t> textProp(const std::string& s, bool nul = true) {
    std::vector<uint8_t> v(s.begin(), s.end());
    if (nul) v.push_back(0);
    return v;
}

static std::vector<uint8_t> makeBluetoothTree(const std::vector<uint8_t>& mac, bool with_legacy,
                                              bool legacy_valid) {
    std::vector<PropSpec> bt = {
        {"name", textProp("bluetooth")},
        {"compatible", textProp("bluetooth,n88")},
        {"local-mac-address", mac, true},
    };
    std::vector<std::vector<uint8_t>> arm_children = {makeNode(bt, {})};
    if (with_legacy) {
        std::vector<uint8_t> legacy_mac = legacy_valid
            ? std::vector<uint8_t>{0xa4, 0x83, 0xe7, 0x11, 0x22, 0x33}
            : std::vector<uint8_t>{0, 0, 0, 0, 0, 0};
        std::vector<PropSpec> legacy = {
            {"name", textProp("marconi-bt")},
            {"local-mac-address", legacy_mac, false},
        };
        arm_children.push_back(makeNode(legacy, {}));
    }
    std::vector<PropSpec> arm = {{"name", textProp("arm-io")}};
    std::vector<PropSpec> root = {{"name", textProp("device-tree")}};
    return makeNode(root, {makeNode(arm, arm_children)});
}

static bool open_mock(H4Transport& t, MockH4Io& io) {
    OpenPolicy policy;
    return t.open(&io, policy) && t.markControllerReady(true);
}

static void testFraming() {
    bool ok = true;
    std::string detail;
    std::vector<uint8_t> cmd, ev, acl, sco, stream;
    ok &= encodeCommand(0x0c03, {}, cmd);
    ok &= encodeEvent(0x0e, {0x01, 0x03, 0x0c, 0x00}, ev);
    ok &= encodeAcl(0x0040, 0x02, {0xaa, 0xbb, 0xcc}, acl);
    ok &= encodeSco(0x0005, {0x11, 0x22}, sco);
    stream.insert(stream.end(), cmd.begin(), cmd.end());
    stream.insert(stream.end(), acl.begin(), acl.end());
    stream.insert(stream.end(), sco.begin(), sco.end());
    stream.insert(stream.end(), ev.begin(), ev.end());
    H4PacketFramer framer;
    // feed one byte at a time to exercise partial headers and payloads.
    for (uint8_t byte : stream) {
        if (!framer.feed(&byte, 1)) ok = false;
    }
    Frame f;
    if (framer.next(f) != DecodeStatus::FrameReady || f.type != PacketType::Command ||
        f.opcode != 0x0c03 || !f.payload.empty()) ok = false;
    if (framer.next(f) != DecodeStatus::FrameReady || f.type != PacketType::Acl ||
        f.handle != 0x0040 || f.flags != 0x02 || f.payload.size() != 3) ok = false;
    if (framer.next(f) != DecodeStatus::FrameReady || f.type != PacketType::Sco ||
        f.handle != 0x0005 || f.payload.size() != 2) ok = false;
    if (framer.next(f) != DecodeStatus::FrameReady || f.type != PacketType::Event ||
        f.event_code != 0x0e || f.payload.size() != 4) ok = false;
    if (framer.next(f) != DecodeStatus::NeedMore) ok = false;
    detail = "MOCK_VERIFIED command/event/ACL/SCO byte-stream framing";
    report("H4PacketFramingTest", ok, detail);
}

static void testCommandEncoding() {
    bool ok = true;
    std::vector<uint8_t> out;
    ok &= encodeCommand(0x0c03, {}, out);
    const std::vector<uint8_t> reset = {0x01, 0x03, 0x0c, 0x00};
    ok &= (out == reset);
    ok &= encodeCommand(0x1001, {0x11, 0x22}, out);
    const std::vector<uint8_t> expected = {0x01, 0x01, 0x10, 0x02, 0x11, 0x22};
    ok &= (out == expected);
    std::vector<uint8_t> too_long(256, 0x00);
    ok &= !encodeCommand(0x1001, too_long, out);
    ok &= encodeAcl(0x0fff, 0x0a, {0x55}, out);
    ok &= out.size() == 6 && out[0] == 0x02 && out[1] == 0xff && out[2] == 0xaf;
    ok &= !encodeAcl(0x1000, 0, {}, out);
    report("HCICommandEncodingTest", ok, "MOCK_VERIFIED HCI command/ACL/SCO encoding and length rejects");
}

static void testEventParsing() {
    bool ok = true;
    std::vector<uint8_t> ev;
    ok &= encodeEvent(0x0e, {0x01, 0x03, 0x0c, 0x00}, ev);
    H4PacketFramer framer;
    ok &= framer.feed(ev.data(), ev.size());
    Frame f;
    ok &= framer.next(f) == DecodeStatus::FrameReady && f.event_code == 0x0e && f.payload.size() == 4;
    CommandComplete cc;
    ok &= parseCommandComplete(f.payload, cc) == HciParseStatus::Ok;
    ok &= cc.num_hci_command_packets == 1 && cc.opcode == 0x0c03 && cc.return_params.size() == 1 &&
          cc.return_params[0] == 0x00;
    CommandStatus cs;
    ok &= parseCommandStatus({0x00, 0x01, 0x03, 0x0c}, cs) == HciParseStatus::Ok;
    ok &= cs.status == 0 && cs.num_hci_command_packets == 1 && cs.opcode == 0x0c03;
    report("HCIEventParsingTest", ok, "MOCK_VERIFIED event framing + Command Complete/Status parsing");
}

static void testCommandComplete() {
    bool ok = true;
    MockH4Io io;
    H4Transport t;
    t.setCommandTimeoutMs(1000);
    ok &= open_mock(t, io);
    std::vector<uint8_t> ev;
    ok &= encodeEvent(0x0e, {0x01, 0x03, 0x0c, 0x00}, ev);
    io.queueRead(ev);
    std::string err;
    ok &= t.sendCommand(0x0c03, {}, 100, &err);
    const std::vector<uint8_t> expected = {0x01, 0x03, 0x0c, 0x00};
    ok &= io.written() == expected;
    CommandResult r = t.poll(101);
    ok &= r.kind == CommandResultKind::CommandComplete && r.opcode == 0x0c03 &&
          r.hci_status == 0x00 && r.success && !t.hasPendingCommand();
    report("HCICommandCompleteTest", ok, "MOCK_VERIFIED Reset 0x0c03 write + Command Complete parse");
}

static void testCommandStatus() {
    bool ok = true;
    MockH4Io io;
    H4Transport t;
    ok &= open_mock(t, io);
    std::vector<uint8_t> ev;
    ok &= encodeEvent(0x0f, {0x00, 0x01, 0x03, 0x0c}, ev);
    io.queueRead(ev);
    ok &= t.sendCommand(0x0c03, {}, 10);
    CommandResult r = t.poll(11);
    ok &= r.kind == CommandResultKind::CommandStatus && r.opcode == 0x0c03 &&
          r.hci_status == 0x00 && r.success && !t.hasPendingCommand();
    // Non-zero status is a parsed controller failure, never promoted to success.
    MockH4Io io2;
    H4Transport t2;
    ok &= open_mock(t2, io2);
    std::vector<uint8_t> ev2;
    ok &= encodeEvent(0x0f, {0x0c, 0x01, 0x03, 0x0c}, ev2);
    io2.queueRead(ev2);
    ok &= t2.sendCommand(0x0c03, {}, 10);
    CommandResult r2 = t2.poll(11);
    ok &= r2.kind == CommandResultKind::CommandStatus && r2.hci_status == 0x0c && !r2.success;
    report("HCICommandStatusTest", ok, "MOCK_VERIFIED Command Status success/non-zero status");
}

static void testInvalidLength() {
    bool ok = true;
    CommandComplete cc;
    CommandStatus cs;
    ok &= parseCommandComplete({0x01, 0x03}, cc) == HciParseStatus::InvalidLength;
    ok &= parseCommandStatus({0x00, 0x01, 0x03}, cs) == HciParseStatus::InvalidLength;
    std::vector<uint8_t> out;
    ok &= !encodeCommand(0x0001, std::vector<uint8_t>(256, 0), out);
    H4PacketFramer framer(64);
    const std::vector<uint8_t> too_big = {0x02, 0x01, 0x00, 0x41, 0x00};
    ok &= framer.feed(too_big.data(), too_big.size());
    Frame f;
    ok &= framer.next(f) == DecodeStatus::TooLarge;
    framer.reset();
    const std::vector<uint8_t> bad_type = {0x09};
    ok &= framer.feed(bad_type.data(), bad_type.size());
    ok &= framer.next(f) == DecodeStatus::InvalidType;
    framer.reset();
    const std::vector<uint8_t> truncated = {0x04, 0x0e, 0x03, 0x01};
    ok &= framer.feed(truncated.data(), truncated.size());
    ok &= framer.next(f) == DecodeStatus::NeedMore;
    report("HCIInvalidLengthTest", ok, "MOCK_VERIFIED invalid event length / oversized frame / invalid type");
}

static void testUnexpectedEvent() {
    bool ok = true;
    MockH4Io io;
    H4Transport t;
    ok &= open_mock(t, io);
    std::vector<uint8_t> ev;
    ok &= encodeEvent(0x0e, {0x01, 0x01, 0x10, 0x00}, ev); // opcode 0x1001, pending is 0x0c03
    io.queueRead(ev);
    ok &= t.sendCommand(0x0c03, {}, 1);
    CommandResult r = t.poll(2);
    ok &= r.kind == CommandResultKind::UnexpectedEvent && !t.hasPendingCommand();
    // Generic unrelated event while pending is also surfaced, not ignored.
    MockH4Io io2;
    H4Transport t2;
    ok &= open_mock(t2, io2);
    std::vector<uint8_t> ev2;
    ok &= encodeEvent(0x05, {0x00, 0x01, 0x00, 0x00}, ev2);
    io2.queueRead(ev2);
    ok &= t2.sendCommand(0x0c03, {}, 1);
    CommandResult r2 = t2.poll(2);
    ok &= r2.kind == CommandResultKind::UnexpectedEvent && !t2.hasPendingCommand();
    report("HCIUnexpectedEventTest", ok, "MOCK_VERIFIED mismatched opcode and unrelated event");
}

static void testTimeout() {
    bool ok = true;
    MockH4Io io;
    H4Transport t;
    t.setCommandTimeoutMs(50);
    ok &= open_mock(t, io);
    ok &= t.sendCommand(0x0c03, {}, 100);
    ok &= t.poll(149).kind == CommandResultKind::None && t.hasPendingCommand();
    CommandResult r = t.poll(150);
    ok &= r.kind == CommandResultKind::Timeout && !r.success && !t.hasPendingCommand();
    ok &= io.written().size() == 4; // exactly one write, no automatic retry
    ok &= t.poll(200).kind == CommandResultKind::None;
    report("HCITransportTimeoutTest", ok, "MOCK_VERIFIED timeout with no retry and no fake success");
}

static void testDisconnect() {
    bool ok = true;
    MockH4Io io;
    H4Transport t;
    ok &= open_mock(t, io);
    ok &= t.sendCommand(0x0c03, {}, 1);
    io.queueDisconnect();
    CommandResult r = t.poll(2);
    ok &= r.kind == CommandResultKind::Disconnected && !r.success &&
          !t.hasPendingCommand() && t.state() == TransportState::Disconnected;
    ok &= io.close_count() == 1;
    t.cleanup();
    ok &= t.state() == TransportState::Closed && io.close_count() == 1;
    MockH4Io io2;
    ok &= open_mock(t, io2) && t.state() == TransportState::ControllerReady;
    report("HCITransportDisconnectTest", ok, "MOCK_VERIFIED disconnect clears pending/state; reopen works");
}

static void testAddress() {
    bool ok = true;
    uint8_t a[6];
    ok &= validateBdAddrText("a4:83:e7:12:34:56", a) == BdAddrStatus::ValidHardware;
    ok &= validateBdAddrText("00:00:00:00:00:00", a) == BdAddrStatus::AllZero;
    ok &= validateBdAddrText("ff:ff:ff:ff:ff:ff", a) == BdAddrStatus::Broadcast;
    ok &= validateBdAddrText("01:83:e7:12:34:56", a) == BdAddrStatus::Multicast;
    ok &= validateBdAddrText("02:83:e7:12:34:56", a) == BdAddrStatus::LocallyAdministered;
    ok &= validateBdAddrText("02:d2:7a:00:00:01", a) == BdAddrStatus::SyntheticPlaceholder;
    ok &= validateBdAddrText("02:d2:7a:00:00:02", a) == BdAddrStatus::SyntheticPlaceholder;
    ok &= validateBdAddrText("a4:83:e7:12:34", a) == BdAddrStatus::InvalidLength;
    ok &= validateBdAddrText("zz:83:e7:12:34:56", a) == BdAddrStatus::InvalidHex;
    report("BluetoothAddressValidationTest", ok, "STATIC_VERIFIED + MOCK_VERIFIED rejects zero/local/synthetic; never generates MAC");
}

static void testDeviceTree() {
    bool ok = true;
    const std::vector<uint8_t> tree = makeBluetoothTree({0x02, 0xd2, 0x7a, 0, 0, 1}, false, false);
    DtNode root;
    ok &= parseAppleDeviceTree(tree, root);
    DtMatchResult r = matchBluetoothService(root);
    ok &= r.status == DtMatchStatus::MatchedBluetooth;
    ok &= r.node_path == "/device-tree/arm-io/bluetooth";
    ok &= r.compatible == "bluetooth,n88";
    ok &= r.has_local_mac && r.mac_status == BdAddrStatus::SyntheticPlaceholder;
    // Valid-format fixture only proves the validator path; it is never a device MAC.
    const std::vector<uint8_t> valid_tree = makeBluetoothTree({0xa4, 0x83, 0xe7, 0x01, 0x02, 0x03}, false, false);
    DtNode root2;
    ok &= parseAppleDeviceTree(valid_tree, root2);
    DtMatchResult r2 = matchBluetoothService(root2);
    ok &= r2.has_local_mac && r2.mac_status == BdAddrStatus::ValidHardware;
    report("BluetoothDeviceTreeMatchingTest", ok, "STATIC_VERIFIED fixture parser + real-format bluetooth,n88 match; synthetic 02:d2:7a rejected");
}

static void testServiceMatching() {
    bool ok = true;
    DtNode root;
    ok &= parseAppleDeviceTree(makeBluetoothTree({0x02, 0xd2, 0x7a, 0, 0, 1}, false, false), root);
    DtMatchResult r = matchBluetoothService(root);
    ok &= r.status == DtMatchStatus::MatchedBluetooth &&
          r.mac_status == BdAddrStatus::SyntheticPlaceholder;
    DtNode root2;
    ok &= parseAppleDeviceTree(makeBluetoothTree({0x02, 0xd2, 0x7a, 0, 0, 1}, true, true), root2);
    DtMatchResult r2 = matchBluetoothService(root2);
    ok &= r2.status == DtMatchStatus::MatchedLegacyService && r2.mac_status == BdAddrStatus::ValidHardware;
    DtNode empty;
    ok &= parseAppleDeviceTree(makeNode({{"name", textProp("device-tree")}}, {}), empty);
    DtMatchResult r3 = matchBluetoothService(empty);
    ok &= r3.status == DtMatchStatus::NotFound;
    report("BluetoothServiceMatchingTest", ok, "STATIC_VERIFIED marconi-bt vs bluetooth fallback and synthetic-address refusal");
}

static void testFirmware() {
    bool ok = true;
    FirmwareGateInput f;
    ok &= evaluateFirmwareGate(f) == FirmwareStatus::BlockedOwnerKeyNotConfigured;
    f.owner_authorized = true;
    ok &= evaluateFirmwareGate(f) == FirmwareStatus::BlockedTransportNotReady;
    f.transport_ready = true;
    ok &= evaluateFirmwareGate(f) == FirmwareStatus::BlockedControllerNotReady;
    f.controller_ready = true;
    ok &= evaluateFirmwareGate(f) == FirmwareStatus::BlockedNoFirmwarePath;
    f.firmware_path = "/usr/share/firmware/bluetooth/BCM4387C2_22.6.618.3878_PCIE_Koa_CLPC_OS_LPM_USI_20250305.bin";
    ok &= evaluateFirmwareGate(f) == FirmwareStatus::ReadyForOwnerApprovedLoad;
    // Production gate must remain closed even with a known path when owner auth is absent.
    FirmwareGateInput closed;
    closed.transport_ready = true;
    closed.controller_ready = true;
    closed.hci_ready = true;
    closed.firmware_path = f.firmware_path;
    ok &= evaluateFirmwareGate(closed) == FirmwareStatus::BlockedOwnerKeyNotConfigured;
    report("BluetoothFirmwareLoadingTest", ok, "STATIC_VERIFIED gate only; firmware NOT attempted/loaded");
}

static void testCleanup() {
    bool ok = true;
    {
        MockH4Io io;
        H4Transport t;
        ok &= open_mock(t, io);
        ok &= t.sendCommand(0x0c03, {}, 1);
        ok &= t.hasPendingCommand();
    }
    MockH4Io io;
    H4Transport t;
    ok &= !io.is_open();
    ok &= t.open(&io, OpenPolicy{});
    ok &= io.open_count() == 1;
    t.cleanup();
    ok &= io.close_count() == 1;
    t.cleanup();
    ok &= io.close_count() == 1 && t.state() == TransportState::Closed;
    // Failed open is fail-closed.
    MockH4Io bad;
    bad.failOpen(true);
    H4Transport t2;
    ok &= !t2.open(&bad, OpenPolicy{}) && t2.state() == TransportState::Failed;
    // Real POSIX node must refuse without owner authorization.
    PosixH4Io real("/dev/null");
    H4Transport t3;
    ok &= !t3.open(&real, OpenPolicy{}) && !real.is_open();
    report("BluetoothProcessCleanupTest", ok, "MOCK_VERIFIED destructor/idempotent cleanup; real IO blocked without owner authorization");
}

static void testPanelPolicy() {
    bool ok = true;
    MockH4Io io;
    H4Transport t;
    ok &= t.panelState() == PanelState::Disabled;
    ok &= t.open(&io, OpenPolicy{}) && t.state() == TransportState::TransportReady &&
          t.panelState() == PanelState::TransportReady;
    // Opening transport must not promote to controller or HCI ready.
    ok &= t.panelState() != PanelState::ControllerReady && t.panelState() != PanelState::HciReady;
    ok &= t.markControllerReady(true) && t.panelState() == PanelState::ControllerReady;
    ok &= t.markHciReady(true) && t.panelState() == PanelState::HciReady;
    report("BluetoothPanelStateTransitionTest", ok, "STATIC_VERIFIED + MOCK_VERIFIED state separation");
}

int main() {
    testFraming();
    testCommandEncoding();
    testEventParsing();
    testCommandComplete();
    testCommandStatus();
    testInvalidLength();
    testUnexpectedEvent();
    testTimeout();
    testDisconnect();
    testAddress();
    testDeviceTree();
    testServiceMatching();
    testFirmware();
    testCleanup();
    testPanelPolicy();
    std::printf("SUMMARY cpp_r11714h failures=%d\n", g_failures);
    return g_failures == 0 ? 0 : 1;
}