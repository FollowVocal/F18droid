// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4I protocol-layer Virtual HCI Bridge prototype.
// This file is intentionally transport-agnostic: it adopts an already-open
// stream fd (tests use AF_UNIX socketpair) and never opens device nodes.
#pragma once

#include "h4_transport.hpp"

#include <cstddef>
#include <cstdint>
#include <deque>
#include <string>
#include <tuple>
#include <utility>
#include <vector>

namespace r11714i {

enum class BridgeState {
    Closed,
    Connected,
    Failed,
};

enum class BridgeResult {
    Ok,
    NotConnected,
    Backpressure,
    InvalidFrame,
    ProtocolError,
    Unsupported,
    Rejected,
    Unrouted,
    WriteFailed,
    Timeout,
    Disconnected,
};

struct BridgePolicy {
    size_t max_frame_bytes = 4096;
    size_t max_tx_buffer = 65536;
    size_t max_rx_buffer = 262144;
    size_t max_pending_commands = 8;
    uint64_t command_timeout_ms = 1000;
    bool strict_acl_routes = true;
    bool strict_sco_routes = false;
    bool allow_iso = false;
};

struct BridgeStats {
    uint64_t commands = 0;
    uint64_t events = 0;
    uint64_t acl = 0;
    uint64_t sco = 0;
    uint64_t iso = 0;
    uint64_t rejected = 0;
    uint64_t unrouted = 0;
    uint64_t malformed = 0;
    uint64_t timeouts = 0;
    uint64_t unexpected_events = 0;
    uint64_t backpressure = 0;
};

enum class CommandOutcome {
    None,
    Complete,
    Status,
    Timeout,
    Unexpected,
};

struct CommandObservation {
    CommandOutcome outcome = CommandOutcome::None;
    uint16_t opcode = 0;
    uint8_t hci_status = 0xff;
    bool success = false;
    uint8_t num_hci_command_packets = 0;
};

// H4 ISO encoder; decoding is already provided by r11714h::H4PacketFramer.
bool encodeIso(uint16_t handle, uint8_t flags, const std::vector<uint8_t>& data,
               std::vector<uint8_t>& out);

class BridgeEndpoint {
public:
    BridgeEndpoint() = default;
    ~BridgeEndpoint();
    BridgeEndpoint(const BridgeEndpoint&) = delete;
    BridgeEndpoint& operator=(const BridgeEndpoint&) = delete;

    bool adopt(int fd, size_t max_tx_buffer);
    void close();
    bool isOpen() const { return fd_ >= 0; }
    int fd() const { return fd_; }
    size_t pendingTx() const { return tx_.size(); }

    // Bounded queue + non-blocking flush. Returns false on backpressure or write error.
    bool sendFrame(const std::vector<uint8_t>& frame);
    bool flush();

    // >0 bytes read, 0 peer closed, -1 would block, -2 read error.
    int readSome(uint8_t* data, size_t cap);
    bool writeFailed() const { return write_failed_; }

private:
    int fd_ = -1;
    size_t max_tx_ = 0;
    std::vector<uint8_t> tx_;
    size_t tx_offset_ = 0;
    bool write_failed_ = false;
};

class HciBackend {
public:
    virtual ~HciBackend() = default;
    virtual bool isMock() const = 0;
    virtual bool onCommand(uint16_t opcode, const std::vector<uint8_t>& params) = 0;
    virtual bool onAcl(uint16_t handle, uint8_t flags, const std::vector<uint8_t>& data) = 0;
    virtual bool onSco(uint16_t handle, const std::vector<uint8_t>& data) = 0;
    virtual bool onIso(uint16_t handle, uint8_t flags, const std::vector<uint8_t>& data) = 0;
    virtual void onDisconnect() = 0;
};

class HandleRouteTable {
public:
    void clear();
    void map(uint16_t guest_handle, uint16_t host_handle);
    bool toHost(uint16_t guest_handle, uint16_t& host_handle) const;
    bool toGuest(uint16_t host_handle, uint16_t& guest_handle) const;
    size_t size() const { return routes_.size(); }

private:
    std::vector<std::pair<uint16_t, uint16_t>> routes_;
};

// Host-side bridge between a Guest stream (raw H4 over AF_UNIX/SOCK_STREAM)
// and an explicitly supplied backend. The production backend is not wired here;
// MockHciBackend below is only for offline protocol tests.
class HciBridgeHost {
public:
    explicit HciBridgeHost(HciBackend* backend, const BridgePolicy& policy = {});
    ~HciBridgeHost();
    HciBridgeHost(const HciBridgeHost&) = delete;
    HciBridgeHost& operator=(const HciBridgeHost&) = delete;

    bool adopt(int fd);
    void disconnect();
    void cleanup();

    BridgeState state() const { return state_; }
    bool isMockBackend() const { return backend_ && backend_->isMock(); }
    const BridgePolicy& policy() const { return policy_; }
    const BridgeStats& stats() const { return stats_; }
    const std::string& lastError() const { return last_error_; }

    bool mapAclHandle(uint16_t guest_handle, uint16_t host_handle);
    bool mapScoHandle(uint16_t guest_handle, uint16_t host_handle);
    bool hasPendingCommand() const { return !pending_.empty(); }
    uint16_t pendingOpcode() const { return pending_.empty() ? 0 : pending_.front(); }
    const CommandObservation& lastCommand() const { return last_command_; }
    int cleanupCount() const { return cleanup_count_; }

    // Pump inbound Guest bytes and expiry. Returns Ok for a healthy cycle, or
    // Timeout when a pending command timed out, or a fatal protocol result.
    BridgeResult pump(uint64_t now_ms);

    // Controller -> Guest path. Only Event/ACL/SCO/ISO are accepted; Command
    // frames from a controller are rejected. No event is synthesized here.
    BridgeResult deliverFromBackend(const r11714h::Frame& frame);

private:
    void fail(const std::string& why, BridgeResult result);
    BridgeResult processGuestFrame(const r11714h::Frame& frame);
    BridgeResult enqueueGuestFrame(const std::vector<uint8_t>& encoded);
    bool expirePending(uint64_t now_ms);

    HciBackend* backend_ = nullptr;
    BridgePolicy policy_;
    BridgeEndpoint endpoint_;
    r11714h::H4PacketFramer framer_;
    HandleRouteTable acl_routes_;
    HandleRouteTable sco_routes_;
    std::deque<uint16_t> pending_;
    BridgeState state_ = BridgeState::Closed;
    BridgeStats stats_;
    CommandObservation last_command_;
    std::string last_error_;
    int cleanup_count_ = 0;
    uint64_t pending_deadline_ms_ = 0;
    uint64_t last_activity_ms_ = 0;
    bool timeout_armed_ = false;
    bool backend_attached_ = false;
};

// Guest-side Virtual HCI device. Sends raw H4 Command/ACL/SCO/ISO to the Host
// bridge and accepts only real Event/ACL/SCO/ISO bytes returned by the Host.
class VirtualHciDevice {
public:
    explicit VirtualHciDevice(const BridgePolicy& policy = {});
    ~VirtualHciDevice();
    VirtualHciDevice(const VirtualHciDevice&) = delete;
    VirtualHciDevice& operator=(const VirtualHciDevice&) = delete;

    bool connectFd(int fd);
    void disconnect();
    void cleanup();

    BridgeState state() const { return state_; }
    const BridgePolicy& policy() const { return policy_; }
    const BridgeStats& stats() const { return stats_; }
    const std::string& lastError() const { return last_error_; }
    int nativeFd() const { return endpoint_.fd(); }
    int cleanupCount() const { return cleanup_count_; }
    bool hasPendingCommand() const { return !pending_.empty(); }
    const CommandObservation& lastCommand() const { return last_command_; }

    BridgeResult sendCommand(uint16_t opcode, const std::vector<uint8_t>& params,
                             uint64_t now_ms);
    BridgeResult sendAcl(uint16_t handle, uint8_t flags,
                         const std::vector<uint8_t>& data);
    BridgeResult sendSco(uint16_t handle, const std::vector<uint8_t>& data);
    BridgeResult sendIso(uint16_t handle, uint8_t flags,
                         const std::vector<uint8_t>& data);

    // Reads/decode frames into out; never invents an event or command result.
    BridgeResult pump(uint64_t now_ms, std::vector<r11714h::Frame>& out);

private:
    void fail(const std::string& why, BridgeResult result);
    BridgeResult sendEncoded(const std::vector<uint8_t>& encoded, BridgeResult encode_result);
    bool expirePending(uint64_t now_ms);

    BridgePolicy policy_;
    BridgeEndpoint endpoint_;
    r11714h::H4PacketFramer framer_;
    std::deque<uint16_t> pending_;
    BridgeState state_ = BridgeState::Closed;
    BridgeStats stats_;
    CommandObservation last_command_;
    std::string last_error_;
    int cleanup_count_ = 0;
    uint64_t pending_deadline_ms_ = 0;
    bool timeout_armed_ = false;
};

// Explicit test-only backend. It records what the bridge forwarded and never
// generates controller events by itself. Tests must call
// HciBridgeHost::deliverFromBackend() with an explicit event to model a
// controller response.
class MockHciBackend : public HciBackend {
public:
    bool isMock() const override { return true; }
    bool onCommand(uint16_t opcode, const std::vector<uint8_t>& params) override;
    bool onAcl(uint16_t handle, uint8_t flags, const std::vector<uint8_t>& data) override;
    bool onSco(uint16_t handle, const std::vector<uint8_t>& data) override;
    bool onIso(uint16_t handle, uint8_t flags, const std::vector<uint8_t>& data) override;
    void onDisconnect() override;

    bool reject_commands = false;
    bool reject_acl = false;
    uint64_t disconnects = 0;
    std::vector<std::pair<uint16_t, std::vector<uint8_t>>> commands;
    std::vector<std::tuple<uint16_t, uint8_t, std::vector<uint8_t>>> acl;
    std::vector<std::pair<uint16_t, std::vector<uint8_t>>> sco;
    std::vector<std::tuple<uint16_t, uint8_t, std::vector<uint8_t>>> iso;
};

} // namespace r11714i