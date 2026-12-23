// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4I offline protocol-layer Virtual HCI Bridge tests.
// Every test uses AF_UNIX socketpair + MockHciBackend. No device node, no
// Android HAL binder call, no real controller command is issued.
#include "virtual_hci_bridge.hpp"

#include <cerrno>
#include <cstring>
#include <iostream>
#include <string>
#include <sys/socket.h>
#include <unistd.h>
#include <vector>

using namespace r11714i;
using r11714h::Frame;
using r11714h::PacketType;

namespace {

int g_checks = 0;
int g_failures = 0;

void expect(bool cond, const std::string& what) {
    ++g_checks;
    if (!cond) {
        ++g_failures;
        std::cerr << "FAIL: " << what << "\n";
    }
}

bool connectPair(HciBridgeHost& host, VirtualHciDevice& guest, int sv[2]) {
    if (::socketpair(AF_UNIX, SOCK_STREAM, 0, sv) != 0) return false;
    if (!host.adopt(sv[0])) {
        ::close(sv[0]);
        ::close(sv[1]);
        sv[0] = sv[1] = -1;
        return false;
    }
    if (!guest.connectFd(sv[1])) {
        ::close(sv[1]);
        sv[1] = -1;
        return false;
    }
    return true;
}

Frame makeEvent(uint8_t event_code, const std::vector<uint8_t>& params) {
    Frame f;
    f.type = PacketType::Event;
    f.event_code = event_code;
    f.payload = params;
    return f;
}

Frame makeAcl(uint16_t handle, uint8_t flags, const std::vector<uint8_t>& data) {
    Frame f;
    f.type = PacketType::Acl;
    f.handle = handle;
    f.flags = flags;
    f.payload = data;
    return f;
}

Frame makeSco(uint16_t handle, const std::vector<uint8_t>& data) {
    Frame f;
    f.type = PacketType::Sco;
    f.handle = handle;
    f.payload = data;
    return f;
}

Frame makeIso(uint16_t handle, uint8_t flags, const std::vector<uint8_t>& data) {
    Frame f;
    f.type = PacketType::Iso;
    f.handle = handle;
    f.flags = flags;
    f.payload = data;
    return f;
}

void testCommandRoundTrip() {
    BridgePolicy policy;
    MockHciBackend backend;
    HciBridgeHost host(&backend, policy);
    VirtualHciDevice guest(policy);
    int sv[2];
    expect(connectPair(host, guest, sv), "T1 socketpair connect");
    expect(backend.isMock(), "T1 backend explicitly mock");
    expect(host.isMockBackend(), "T1 host sees mock backend");

    expect(guest.sendCommand(0x0c03, {}, 1000) == BridgeResult::Ok,
           "T1 guest sends command");
    expect(host.pump(1000) == BridgeResult::Ok, "T1 host pump command");
    expect(backend.commands.size() == 1, "T1 backend got one command");
    expect(backend.commands.size() == 1 && backend.commands[0].first == 0x0c03,
           "T1 backend opcode preserved");
    expect(host.hasPendingCommand() && host.pendingOpcode() == 0x0c03,
           "T1 host pending opcode tracked");

    // Controller response is explicitly supplied by the test, never synthesized.
    std::vector<uint8_t> cc_payload = {0x01, 0x03, 0x0c, 0x00};
    expect(host.deliverFromBackend(makeEvent(0x0e, cc_payload)) == BridgeResult::Ok,
           "T1 deliver controller Command Complete");
    expect(!host.hasPendingCommand(), "T1 host cleared pending opcode");
    expect(host.lastCommand().outcome == CommandOutcome::Complete &&
               host.lastCommand().opcode == 0x0c03 &&
               host.lastCommand().success,
           "T1 host recorded matched completion");

    std::vector<Frame> out;
    expect(guest.pump(1000, out) == BridgeResult::Ok, "T1 guest pump event");
    expect(out.size() == 1, "T1 guest received one event");
    expect(out.size() == 1 && out[0].type == PacketType::Event &&
               out[0].event_code == 0x0e && out[0].payload == cc_payload,
           "T1 event bytes preserved");
    expect(!guest.hasPendingCommand(), "T1 guest cleared pending on match");
    expect(guest.lastCommand().outcome == CommandOutcome::Complete &&
               guest.lastCommand().success,
           "T1 guest observed matched completion");
}

void testUnexpectedOpcode() {
    BridgePolicy policy;
    MockHciBackend backend;
    HciBridgeHost host(&backend, policy);
    VirtualHciDevice guest(policy);
    int sv[2];
    expect(connectPair(host, guest, sv), "T2 connect");
    expect(guest.sendCommand(0x0c03, {}, 10) == BridgeResult::Ok, "T2 send 0x0c03");
    expect(host.pump(10) == BridgeResult::Ok, "T2 host pump");

    std::vector<uint8_t> wrong_payload = {0x01, 0x01, 0x10, 0x00};
    expect(host.deliverFromBackend(makeEvent(0x0e, wrong_payload)) == BridgeResult::Ok,
           "T2 mismatched completion accepted as real event");
    expect(host.hasPendingCommand() && host.pendingOpcode() == 0x0c03,
           "T2 mismatched event does not clear pending");
    expect(host.lastCommand().outcome == CommandOutcome::Unexpected &&
               host.lastCommand().opcode == 0x1001,
           "T2 host records unexpected opcode");

    std::vector<Frame> out;
    expect(guest.pump(10, out) == BridgeResult::Ok, "T2 guest pump");
    expect(out.size() == 1 && out[0].payload == wrong_payload,
           "T2 guest still receives real unexpected event unchanged");
    expect(guest.hasPendingCommand(), "T2 guest pending remains after mismatch");
    expect(guest.stats().unexpected_events == 1, "T2 guest unexpected counter");

    std::vector<uint8_t> right_payload = {0x01, 0x03, 0x0c, 0x00};
    expect(host.deliverFromBackend(makeEvent(0x0e, right_payload)) == BridgeResult::Ok,
           "T2 matching event delivered");
    out.clear();
    expect(guest.pump(10, out) == BridgeResult::Ok && out.size() == 1,
           "T2 guest receives matching event");
    expect(!guest.hasPendingCommand() && guest.lastCommand().success,
           "T2 guest completes only on matching opcode");
}

void testAclHandleRouting() {
    BridgePolicy policy;
    MockHciBackend backend;
    HciBridgeHost host(&backend, policy);
    VirtualHciDevice guest(policy);
    int sv[2];
    expect(connectPair(host, guest, sv), "T3 connect");
    expect(host.mapAclHandle(0x0040, 0x0081), "T3 map handle");

    expect(guest.sendAcl(0x0040, 0x02, {1, 2, 3}) == BridgeResult::Ok,
           "T3 guest sends ACL");
    expect(host.pump(0) == BridgeResult::Ok, "T3 host pump ACL");
    expect(backend.acl.size() == 1, "T3 backend got ACL");
    expect(backend.acl.size() == 1 && std::get<0>(backend.acl[0]) == 0x0081 &&
               std::get<1>(backend.acl[0]) == 0x02 &&
               std::get<2>(backend.acl[0]) == std::vector<uint8_t>({1, 2, 3}),
           "T3 ACL mapped handle/flags/data to host handle");

    expect(host.deliverFromBackend(makeAcl(0x0081, 0x02, {9, 8})) == BridgeResult::Ok,
           "T3 backend ACL delivered");
    std::vector<Frame> out;
    expect(guest.pump(0, out) == BridgeResult::Ok, "T3 guest pump");
    expect(out.size() == 1 && out[0].type == PacketType::Acl &&
               out[0].handle == 0x0040 && out[0].flags == 0x02 &&
               out[0].payload == std::vector<uint8_t>({9, 8}),
           "T3 reverse ACL maps host handle to guest handle");

    expect(host.deliverFromBackend(makeAcl(0x0099, 0x02, {7})) ==
               BridgeResult::Unrouted,
           "T3 unknown backend ACL handle dropped");
    out.clear();
    expect(guest.pump(0, out) == BridgeResult::Ok && out.empty(),
           "T3 no cross-handle leak to guest");
    expect(guest.sendAcl(0x0055, 0x02, {6}) == BridgeResult::Ok,
           "T3 guest sends unrouted handle");
    expect(host.pump(0) == BridgeResult::Ok, "T3 host handles unrouted");
    expect(backend.acl.size() == 1 && host.stats().unrouted == 2,
           "T3 strict routing blocks unknown guest handle");
}

void testFragmentAndCoalesce() {
    BridgePolicy policy;
    MockHciBackend backend;
    HciBridgeHost host(&backend, policy);
    VirtualHciDevice guest(policy);
    int sv[2];
    expect(connectPair(host, guest, sv), "T4 connect");

    expect(guest.sendCommand(0x1001, {1}, 0) == BridgeResult::Ok, "T4 send first");
    expect(guest.sendCommand(0x1002, {2}, 0) == BridgeResult::Ok, "T4 send second");
    expect(host.pump(0) == BridgeResult::Ok, "T4 host coalesced pump");
    expect(backend.commands.size() == 2, "T4 coalesced frames both decoded");

    std::vector<uint8_t> raw;
    expect(r11714h::encodeCommand(0x1003, {3}, raw), "T4 encode raw command");
    ssize_t n1 = ::send(guest.nativeFd(), raw.data(), 2, 0);
    expect(n1 == 2, "T4 send first fragment");
    expect(host.pump(0) == BridgeResult::Ok, "T4 partial pump");
    expect(backend.commands.size() == 2, "T4 no frame before fragment complete");
    ssize_t n2 = ::send(guest.nativeFd(), raw.data() + 2, raw.size() - 2, 0);
    expect(n2 == static_cast<ssize_t>(raw.size() - 2), "T4 send remaining fragment");
    expect(host.pump(0) == BridgeResult::Ok, "T4 reassembled pump");
    expect(backend.commands.size() == 3 && backend.commands[2].first == 0x1003,
           "T4 fragmented frame reassembled");
}

void testBackpressureAndFramingErrors() {
    {
        BridgePolicy policy;
        policy.max_tx_buffer = 3;
        MockHciBackend backend;
        HciBridgeHost host(&backend, policy);
        VirtualHciDevice guest(policy);
        int sv[2];
        expect(connectPair(host, guest, sv), "T5a connect");
        expect(guest.sendCommand(0x0c03, {}, 0) == BridgeResult::Backpressure,
               "T5a guest tx buffer bound rejects frame");
        expect(guest.stats().backpressure == 1, "T5a backpressure counted");
        expect(!guest.hasPendingCommand(), "T5a rejected command not pending");
        expect(host.pump(0) == BridgeResult::Ok && backend.commands.empty(),
               "T5a backpressured command never reached backend");
    }
    {
        BridgePolicy policy;
        policy.max_tx_buffer = 6;
        MockHciBackend backend;
        HciBridgeHost host(&backend, policy);
        VirtualHciDevice guest(policy);
        int sv[2];
        expect(connectPair(host, guest, sv), "T5b connect");
        std::vector<uint8_t> cc_payload = {0x01, 0x03, 0x0c, 0x00};
        expect(host.deliverFromBackend(makeEvent(0x0e, cc_payload)) ==
                   BridgeResult::Backpressure,
               "T5b host tx buffer bound triggers backpressure");
        expect(host.state() == BridgeState::Failed, "T5b backpressure fails closed");
        expect(backend.disconnects == 1, "T5b backend notified once");
    }
    {
        BridgePolicy policy;
        MockHciBackend backend;
        HciBridgeHost host(&backend, policy);
        VirtualHciDevice guest(policy);
        int sv[2];
        expect(connectPair(host, guest, sv), "T5c connect");
        const uint8_t bad_type = 0x09;
        expect(::send(guest.nativeFd(), &bad_type, 1, 0) == 1, "T5c raw invalid type");
        expect(host.pump(0) == BridgeResult::InvalidFrame, "T5c invalid H4 type");
        expect(host.state() == BridgeState::Failed, "T5c host failed closed");
        expect(backend.commands.empty(), "T5c no backend dispatch on framing error");
        host.cleanup();
        host.cleanup();
        expect(host.cleanupCount() == 1, "T5c cleanup idempotent");
    }
    {
        BridgePolicy policy;
        MockHciBackend backend;
        HciBridgeHost host(&backend, policy);
        VirtualHciDevice guest(policy);
        int sv[2];
        expect(connectPair(host, guest, sv), "T5d connect");
        // ACL header declares 0x1001 (4097) bytes > H4 framer 4096 limit.
        std::vector<uint8_t> oversized = {0x02, 0x00, 0x00, 0x01, 0x10};
        expect(::send(guest.nativeFd(), oversized.data(), oversized.size(), 0) ==
                   static_cast<ssize_t>(oversized.size()),
               "T5d send oversized length header");
        expect(host.pump(0) == BridgeResult::InvalidFrame,
               "T5d oversized declared length rejected");
        expect(host.state() == BridgeState::Failed, "T5d oversized fails closed");
    }
}

void testTimeoutNoRetry() {
    BridgePolicy policy;
    policy.command_timeout_ms = 50;
    MockHciBackend backend;
    HciBridgeHost host(&backend, policy);
    VirtualHciDevice guest(policy);
    int sv[2];
    expect(connectPair(host, guest, sv), "T6 connect");
    expect(guest.sendCommand(0x0c03, {}, 100) == BridgeResult::Ok, "T6 send");
    expect(host.pump(100) == BridgeResult::Ok, "T6 host pump");
    expect(host.pump(149) == BridgeResult::Ok && host.hasPendingCommand(),
           "T6 not expired before deadline");
    expect(host.pump(151) == BridgeResult::Timeout, "T6 host timeout");
    expect(!host.hasPendingCommand(), "T6 host pending cleared on timeout");
    expect(host.lastCommand().outcome == CommandOutcome::Timeout &&
               host.stats().timeouts == 1,
           "T6 host records timeout");
    expect(backend.commands.size() == 1, "T6 no automatic retry");

    std::vector<Frame> out;
    expect(guest.pump(151, out) == BridgeResult::Timeout,
           "T6 guest independently times out");
    expect(out.empty(), "T6 no fabricated event on timeout");
    expect(!guest.hasPendingCommand() && guest.stats().timeouts == 1,
           "T6 guest pending cleared, timeout counted");
    expect(backend.commands.size() == 1, "T6 still exactly one command");
}

void testDisconnectCleanupReconnect() {
    BridgePolicy policy;
    MockHciBackend backend;
    HciBridgeHost host(&backend, policy);
    VirtualHciDevice guest(policy);
    int sv[2];
    expect(connectPair(host, guest, sv), "T7 connect");
    expect(host.mapAclHandle(0x0040, 0x0081), "T7 old route");
    expect(guest.sendCommand(0x0c03, {}, 0) == BridgeResult::Ok, "T7 pending command");
    expect(host.pump(0) == BridgeResult::Ok && host.hasPendingCommand(),
           "T7 host pending before disconnect");

    host.disconnect();
    expect(host.state() == BridgeState::Closed, "T7 host closed");
    expect(!host.hasPendingCommand(), "T7 pending cleared on disconnect");
    expect(backend.disconnects == 1, "T7 backend notified");
    host.cleanup();
    host.cleanup();
    expect(host.cleanupCount() == 0, "T7 cleanup after explicit disconnect is no-op");

    int sv2[2];
    expect(::socketpair(AF_UNIX, SOCK_STREAM, 0, sv2) == 0, "T7 new socketpair");
    expect(host.adopt(sv2[0]), "T7 host reconnect");
    expect(guest.connectFd(sv2[1]), "T7 guest reconnect");
    expect(!host.hasPendingCommand(), "T7 stale pending not resurrected");
    expect(guest.sendAcl(0x0040, 0x02, {1}) == BridgeResult::Ok,
           "T7 send old handle after reconnect");
    expect(host.pump(0) == BridgeResult::Ok && backend.acl.empty() &&
               host.stats().unrouted == 1,
           "T7 old ACL route did not survive reconnect");
    expect(host.mapAclHandle(0x0041, 0x0082), "T7 new route");
    expect(guest.sendAcl(0x0041, 0x02, {2}) == BridgeResult::Ok,
           "T7 send new handle");
    expect(host.pump(0) == BridgeResult::Ok && backend.acl.size() == 1 &&
               std::get<0>(backend.acl[0]) == 0x0082,
           "T7 new route works after reconnect");

    guest.cleanup();
    guest.cleanup();
    expect(guest.cleanupCount() == 1, "T7 guest cleanup idempotent");
}

void testScoAndIso() {
    BridgePolicy policy;
    policy.strict_sco_routes = true;
    policy.allow_iso = true;
    MockHciBackend backend;
    HciBridgeHost host(&backend, policy);
    VirtualHciDevice guest(policy);
    int sv[2];
    expect(connectPair(host, guest, sv), "T8 connect");
    expect(host.mapScoHandle(0x0020, 0x0021), "T8 map SCO/ISO handle");

    expect(guest.sendSco(0x0020, {5, 6}) == BridgeResult::Ok, "T8 guest SCO");
    expect(host.pump(0) == BridgeResult::Ok, "T8 host pump SCO");
    expect(backend.sco.size() == 1 && backend.sco[0].first == 0x0021 &&
               backend.sco[0].second == std::vector<uint8_t>({5, 6}),
           "T8 SCO mapped to host handle");
    expect(host.deliverFromBackend(makeSco(0x0021, {7})) == BridgeResult::Ok,
           "T8 deliver SCO");
    std::vector<Frame> out;
    expect(guest.pump(0, out) == BridgeResult::Ok && out.size() == 1 &&
               out[0].type == PacketType::Sco && out[0].handle == 0x0020,
           "T8 SCO reverse mapped");

    expect(guest.sendIso(0x0020, 0x01, {8, 9}) == BridgeResult::Ok, "T8 guest ISO");
    expect(host.pump(0) == BridgeResult::Ok, "T8 host pump ISO");
    expect(backend.iso.size() == 1 && std::get<0>(backend.iso[0]) == 0x0021 &&
               std::get<1>(backend.iso[0]) == 0x01,
           "T8 ISO mapped to host handle/flags");
    expect(host.deliverFromBackend(makeIso(0x0021, 0x01, {10})) == BridgeResult::Ok,
           "T8 deliver ISO");
    out.clear();
    expect(guest.pump(0, out) == BridgeResult::Ok && out.size() == 1 &&
               out[0].type == PacketType::Iso && out[0].handle == 0x0020 &&
               out[0].flags == 0x01 && out[0].payload == std::vector<uint8_t>({10}),
           "T8 ISO reverse mapped/flags preserved");
    expect(host.deliverFromBackend(makeIso(0x0099, 0x01, {11})) ==
               BridgeResult::Unrouted,
           "T8 unknown ISO handle dropped");

    BridgePolicy no_iso_policy;
    VirtualHciDevice no_iso_guest(no_iso_policy);
    int nsv[2];
    expect(::socketpair(AF_UNIX, SOCK_STREAM, 0, nsv) == 0, "T8b socketpair");
    expect(no_iso_guest.connectFd(nsv[1]), "T8b connect");
    expect(no_iso_guest.sendIso(0x0020, 0x01, {1}) == BridgeResult::Unsupported,
           "T8b ISO disabled rejected locally");
    ::close(nsv[0]);
}

void testWrongDirectionAndControllerCommand() {
    {
        BridgePolicy policy;
        MockHciBackend backend;
        HciBridgeHost host(&backend, policy);
        VirtualHciDevice guest(policy);
        int sv[2];
        expect(connectPair(host, guest, sv), "T9a connect");
        std::vector<uint8_t> event_bytes;
        expect(r11714h::encodeEvent(0x0e, {0x01, 0x03, 0x0c, 0x00}, event_bytes),
               "T9a encode event");
        expect(::send(guest.nativeFd(), event_bytes.data(), event_bytes.size(), 0) ==
                   static_cast<ssize_t>(event_bytes.size()),
               "T9a guest injects Event");
        expect(host.pump(0) == BridgeResult::ProtocolError,
               "T9a Guest Event rejected");
        expect(host.state() == BridgeState::Failed, "T9a host fails closed");
    }
    {
        BridgePolicy policy;
        MockHciBackend backend;
        HciBridgeHost host(&backend, policy);
        VirtualHciDevice guest(policy);
        int sv[2];
        expect(connectPair(host, guest, sv), "T9b connect");
        Frame cmd;
        cmd.type = PacketType::Command;
        cmd.opcode = 0x0c03;
        expect(host.deliverFromBackend(cmd) == BridgeResult::InvalidFrame,
               "T9b controller Command rejected");
    }
    {
        BridgePolicy policy;
        MockHciBackend backend;
        HciBridgeHost host(&backend, policy);
        VirtualHciDevice guest(policy);
        int sv[2];
        expect(connectPair(host, guest, sv), "T9c connect");
        std::vector<uint8_t> cmd_bytes;
        expect(r11714h::encodeCommand(0x0c03, {}, cmd_bytes), "T9c encode command");
        // Write to the peer (host-owned) end so Guest receives a Command frame.
        expect(::send(sv[0], cmd_bytes.data(), cmd_bytes.size(), 0) ==
                   static_cast<ssize_t>(cmd_bytes.size()),
               "T9c inject Command toward Guest");
        std::vector<Frame> out;
        expect(guest.pump(0, out) == BridgeResult::ProtocolError,
               "T9c Guest rejects Host Command");
        expect(guest.state() == BridgeState::Failed, "T9c guest fails closed");
        expect(out.empty(), "T9c invalid command not surfaced as event/ACL");
    }
}

void testMockBackendReject() {
    BridgePolicy policy;
    policy.strict_acl_routes = false;
    MockHciBackend backend;
    backend.reject_commands = true;
    backend.reject_acl = true;
    HciBridgeHost host(&backend, policy);
    VirtualHciDevice guest(policy);
    int sv[2];
    expect(connectPair(host, guest, sv), "T10 connect");
    expect(guest.sendCommand(0x0c03, {}, 0) == BridgeResult::Ok, "T10 guest send cmd");
    expect(host.pump(0) == BridgeResult::Ok, "T10 host pump rejected command");
    expect(host.stats().rejected == 1 && !host.hasPendingCommand(),
           "T10 rejected command not pending and counted");
    expect(guest.sendAcl(0x0040, 0x02, {1}) == BridgeResult::Ok, "T10 guest send ACL");
    expect(host.pump(0) == BridgeResult::Ok && host.stats().rejected == 2,
           "T10 rejected ACL counted");
    expect(backend.commands.empty() && backend.acl.empty(),
           "T10 rejected frames not recorded by backend");
}

} // namespace

int main() {
    testCommandRoundTrip();
    testUnexpectedOpcode();
    testAclHandleRouting();
    testFragmentAndCoalesce();
    testBackpressureAndFramingErrors();
    testTimeoutNoRetry();
    testDisconnectCleanupReconnect();
    testScoAndIso();
    testWrongDirectionAndControllerCommand();
    testMockBackendReject();
    const bool pass = g_failures == 0;
    std::cout << (pass ? "MOCK_VERIFIED" : "FAILED")
              << " R117.1.4I Virtual HCI Bridge tests: " << (g_checks - g_failures)
              << "/" << g_checks << " checks passed\n";
    return pass ? 0 : 1;
}