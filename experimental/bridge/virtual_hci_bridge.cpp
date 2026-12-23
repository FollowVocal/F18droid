// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4I protocol-layer Virtual HCI Bridge prototype (offline/mock only).
#include "virtual_hci_bridge.hpp"

#include <algorithm>
#include <cerrno>
#include <cstring>
#include <fcntl.h>
#include <sys/socket.h>
#include <unistd.h>

namespace r11714i {

namespace {

int sendFlags() {
#ifdef MSG_NOSIGNAL
    return MSG_NOSIGNAL;
#else
    return 0;
#endif
}

void putLe16(std::vector<uint8_t>& out, uint16_t value) {
    out.push_back(static_cast<uint8_t>(value & 0xff));
    out.push_back(static_cast<uint8_t>((value >> 8) & 0xff));
}

} // namespace

bool encodeIso(uint16_t handle, uint8_t flags, const std::vector<uint8_t>& data,
               std::vector<uint8_t>& out) {
    if (handle > 0x0fff || flags > 0x0f || data.size() > 4096) return false;
    out.clear();
    out.push_back(static_cast<uint8_t>(r11714h::PacketType::Iso));
    putLe16(out, static_cast<uint16_t>((static_cast<uint16_t>(flags) << 12) | handle));
    putLe16(out, static_cast<uint16_t>(data.size()));
    out.insert(out.end(), data.begin(), data.end());
    return true;
}

// --- BridgeEndpoint -------------------------------------------------------

BridgeEndpoint::~BridgeEndpoint() { close(); }

bool BridgeEndpoint::adopt(int fd, size_t max_tx_buffer) {
    close();
    if (fd < 0 || max_tx_buffer == 0) return false;
    int flags = fcntl(fd, F_GETFL, 0);
    if (flags < 0 || fcntl(fd, F_SETFL, flags | O_NONBLOCK) < 0) {
        ::close(fd);
        return false;
    }
#ifdef SO_NOSIGPIPE
    int one = 1;
    (void)setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, sizeof(one));
#endif
    fd_ = fd;
    max_tx_ = max_tx_buffer;
    tx_.clear();
    tx_offset_ = 0;
    write_failed_ = false;
    return true;
}

void BridgeEndpoint::close() {
    if (fd_ >= 0) {
        ::close(fd_);
        fd_ = -1;
    }
    tx_.clear();
    tx_offset_ = 0;
    write_failed_ = false;
}

bool BridgeEndpoint::sendFrame(const std::vector<uint8_t>& frame) {
    if (fd_ < 0 || write_failed_) return false;
    if (frame.empty()) return true;
    if (tx_offset_ > 0 && tx_offset_ == tx_.size()) {
        tx_.clear();
        tx_offset_ = 0;
    }
    if (frame.size() > max_tx_ || tx_.size() - tx_offset_ + frame.size() > max_tx_) {
        return false;
    }
    tx_.insert(tx_.end(), frame.begin(), frame.end());
    return flush();
}

bool BridgeEndpoint::flush() {
    if (fd_ < 0) return false;
    while (tx_offset_ < tx_.size()) {
        ssize_t n = ::send(fd_, tx_.data() + tx_offset_, tx_.size() - tx_offset_,
                           sendFlags());
        if (n > 0) {
            tx_offset_ += static_cast<size_t>(n);
            continue;
        }
        if (n == 0) break;
        if (errno == EINTR) continue;
        if (errno == EAGAIN || errno == EWOULDBLOCK) break;
        write_failed_ = true;
        return false;
    }
    if (tx_offset_ == tx_.size()) {
        tx_.clear();
        tx_offset_ = 0;
    }
    return true;
}

int BridgeEndpoint::readSome(uint8_t* data, size_t cap) {
    if (fd_ < 0) return -2;
    for (;;) {
        ssize_t n = ::recv(fd_, data, cap, 0);
        if (n > 0) return static_cast<int>(n);
        if (n == 0) return 0;
        if (errno == EINTR) continue;
        if (errno == EAGAIN || errno == EWOULDBLOCK) return -1;
        return -2;
    }
}

// --- HandleRouteTable -----------------------------------------------------

void HandleRouteTable::clear() { routes_.clear(); }

void HandleRouteTable::map(uint16_t guest_handle, uint16_t host_handle) {
    if (guest_handle > 0x0fff || host_handle > 0x0fff) return;
    for (auto& route : routes_) {
        if (route.first == guest_handle) {
            route.second = host_handle;
            return;
        }
    }
    routes_.emplace_back(guest_handle, host_handle);
}

bool HandleRouteTable::toHost(uint16_t guest_handle, uint16_t& host_handle) const {
    for (const auto& route : routes_) {
        if (route.first == guest_handle) {
            host_handle = route.second;
            return true;
        }
    }
    return false;
}

bool HandleRouteTable::toGuest(uint16_t host_handle, uint16_t& guest_handle) const {
    for (const auto& route : routes_) {
        if (route.second == host_handle) {
            guest_handle = route.first;
            return true;
        }
    }
    return false;
}

// --- HciBridgeHost --------------------------------------------------------

HciBridgeHost::HciBridgeHost(HciBackend* backend, const BridgePolicy& policy)
    : backend_(backend), policy_(policy), framer_(policy.max_frame_bytes) {}

HciBridgeHost::~HciBridgeHost() { cleanup(); }

bool HciBridgeHost::adopt(int fd) {
    if (!backend_ || fd < 0) return false;
    if (!endpoint_.adopt(fd, policy_.max_tx_buffer)) return false;
    framer_.reset();
    pending_.clear();
    acl_routes_.clear();
    sco_routes_.clear();
    stats_ = BridgeStats{};
    last_command_ = CommandObservation{};
    last_error_.clear();
    timeout_armed_ = false;
    backend_attached_ = true;
    state_ = BridgeState::Connected;
    return true;
}

void HciBridgeHost::disconnect() {
    const bool was_active = endpoint_.isOpen() || state_ != BridgeState::Closed;
    endpoint_.close();
    pending_.clear();
    acl_routes_.clear();
    sco_routes_.clear();
    timeout_armed_ = false;
    if (backend_ && backend_attached_) {
        backend_attached_ = false;
        backend_->onDisconnect();
    }
    if (was_active) state_ = BridgeState::Closed;
}

void HciBridgeHost::cleanup() {
    if (state_ != BridgeState::Closed || endpoint_.isOpen()) {
        disconnect();
        ++cleanup_count_;
    }
}

void HciBridgeHost::fail(const std::string& why, BridgeResult) {
    last_error_ = why;
    endpoint_.close();
    pending_.clear();
    acl_routes_.clear();
    sco_routes_.clear();
    timeout_armed_ = false;
    if (backend_ && backend_attached_) {
        backend_attached_ = false;
        backend_->onDisconnect();
    }
    state_ = BridgeState::Failed;
}

bool HciBridgeHost::mapAclHandle(uint16_t guest_handle, uint16_t host_handle) {
    if (guest_handle > 0x0fff || host_handle > 0x0fff) return false;
    acl_routes_.map(guest_handle, host_handle);
    return true;
}

bool HciBridgeHost::mapScoHandle(uint16_t guest_handle, uint16_t host_handle) {
    if (guest_handle > 0x0fff || host_handle > 0x0fff) return false;
    sco_routes_.map(guest_handle, host_handle);
    return true;
}

BridgeResult HciBridgeHost::processGuestFrame(const r11714h::Frame& frame) {
    const size_t payload = frame.payload.size();
    if (payload > policy_.max_frame_bytes) {
        stats_.malformed++;
        fail("frame payload exceeds max_frame_bytes", BridgeResult::InvalidFrame);
        return BridgeResult::InvalidFrame;
    }
    switch (frame.type) {
        case r11714h::PacketType::Command: {
            if (payload > 255) {
                stats_.malformed++;
                fail("command payload exceeds 255", BridgeResult::InvalidFrame);
                return BridgeResult::InvalidFrame;
            }
            if (pending_.size() >= policy_.max_pending_commands) {
                stats_.backpressure++;
                fail("pending command queue full", BridgeResult::Backpressure);
                return BridgeResult::Backpressure;
            }
            if (!backend_->onCommand(frame.opcode, frame.payload)) {
                stats_.rejected++;
                return BridgeResult::Ok;
            }
            pending_.push_back(frame.opcode);
            if (!timeout_armed_) {
                pending_deadline_ms_ = last_activity_ms_ + policy_.command_timeout_ms;
                timeout_armed_ = true;
            }
            stats_.commands++;
            return BridgeResult::Ok;
        }
        case r11714h::PacketType::Acl: {
            uint16_t host_handle = frame.handle;
            bool mapped = acl_routes_.toHost(frame.handle, host_handle);
            if (!mapped && policy_.strict_acl_routes) {
                stats_.unrouted++;
                return BridgeResult::Ok;
            }
            if (!backend_->onAcl(host_handle, frame.flags, frame.payload)) {
                stats_.rejected++;
                return BridgeResult::Ok;
            }
            stats_.acl++;
            return BridgeResult::Ok;
        }
        case r11714h::PacketType::Sco: {
            uint16_t host_handle = frame.handle;
            bool mapped = sco_routes_.toHost(frame.handle, host_handle);
            if (!mapped && policy_.strict_sco_routes) {
                stats_.unrouted++;
                return BridgeResult::Ok;
            }
            if (!mapped) host_handle = frame.handle;
            if (!backend_->onSco(host_handle, frame.payload)) {
                stats_.rejected++;
                return BridgeResult::Ok;
            }
            stats_.sco++;
            return BridgeResult::Ok;
        }
        case r11714h::PacketType::Iso: {
            if (!policy_.allow_iso) {
                stats_.rejected++;
                return BridgeResult::Ok;
            }
            uint16_t host_handle = frame.handle;
            bool mapped = sco_routes_.toHost(frame.handle, host_handle);
            if (!mapped && policy_.strict_sco_routes) {
                stats_.unrouted++;
                return BridgeResult::Ok;
            }
            if (!mapped) host_handle = frame.handle;
            if (!backend_->onIso(host_handle, frame.flags, frame.payload)) {
                stats_.rejected++;
                return BridgeResult::Ok;
            }
            stats_.iso++;
            return BridgeResult::Ok;
        }
        case r11714h::PacketType::Event:
            stats_.malformed++;
            fail("Guest must not send Event frames", BridgeResult::ProtocolError);
            return BridgeResult::ProtocolError;
    }
    stats_.malformed++;
    fail("unknown H4 packet type", BridgeResult::ProtocolError);
    return BridgeResult::ProtocolError;
}

BridgeResult HciBridgeHost::enqueueGuestFrame(const std::vector<uint8_t>& encoded) {
    if (!endpoint_.sendFrame(encoded)) {
        stats_.backpressure++;
        BridgeResult result = endpoint_.writeFailed() ? BridgeResult::WriteFailed
                                                      : BridgeResult::Backpressure;
        fail(endpoint_.writeFailed() ? "stream write failed"
                                     : "Guest tx buffer backpressure",
             result);
        return result;
    }
    return BridgeResult::Ok;
}

bool HciBridgeHost::expirePending(uint64_t now_ms) {
    if (!timeout_armed_ || pending_.empty()) return false;
    if (now_ms < pending_deadline_ms_) return false;
    const uint16_t timed_out_opcode = pending_.front();
    pending_.clear();
    timeout_armed_ = false;
    stats_.timeouts++;
    last_command_ = CommandObservation{};
    last_command_.outcome = CommandOutcome::Timeout;
    last_command_.opcode = timed_out_opcode;
    last_error_ = "pending command timed out; no automatic retry";
    return true;
}

BridgeResult HciBridgeHost::pump(uint64_t now_ms) {
    last_activity_ms_ = now_ms;
    if (state_ != BridgeState::Connected) return BridgeResult::NotConnected;
    if (!endpoint_.flush()) {
        fail("flush failed", endpoint_.writeFailed() ? BridgeResult::WriteFailed
                                                     : BridgeResult::ProtocolError);
        return endpoint_.writeFailed() ? BridgeResult::WriteFailed
                                       : BridgeResult::ProtocolError;
    }

    bool peer_closed = false;
    for (;;) {
        uint8_t buf[4096];
        int n = endpoint_.readSome(buf, sizeof(buf));
        if (n > 0) {
            if (!framer_.feed(buf, static_cast<size_t>(n))) {
                stats_.malformed++;
                fail("rx framing buffer limit", BridgeResult::InvalidFrame);
                return BridgeResult::InvalidFrame;
            }
            if (framer_.buffered() > policy_.max_rx_buffer) {
                stats_.malformed++;
                fail("rx buffer exceeds max_rx_buffer", BridgeResult::InvalidFrame);
                return BridgeResult::InvalidFrame;
            }
            continue;
        }
        if (n == 0) {
            peer_closed = true;
            break;
        }
        if (n == -1) break;
        stats_.malformed++;
        fail("stream read error", BridgeResult::ProtocolError);
        return BridgeResult::ProtocolError;
    }

    for (;;) {
        r11714h::Frame frame;
        r11714h::DecodeStatus status = framer_.next(frame);
        if (status == r11714h::DecodeStatus::NeedMore) break;
        if (status != r11714h::DecodeStatus::FrameReady) {
            stats_.malformed++;
            fail("H4 framing error", BridgeResult::InvalidFrame);
            return BridgeResult::InvalidFrame;
        }
        BridgeResult result = processGuestFrame(frame);
        if (result == BridgeResult::InvalidFrame ||
            result == BridgeResult::ProtocolError ||
            result == BridgeResult::Backpressure ||
            result == BridgeResult::WriteFailed) {
            return result;
        }
    }

    const bool timed_out = expirePending(now_ms);
    if (peer_closed) {
        endpoint_.close();
        pending_.clear();
        acl_routes_.clear();
        sco_routes_.clear();
        timeout_armed_ = false;
        if (backend_ && backend_attached_) {
            backend_attached_ = false;
            backend_->onDisconnect();
        }
        state_ = BridgeState::Closed;
        return BridgeResult::Disconnected;
    }
    if (!endpoint_.flush()) {
        fail("flush failed", endpoint_.writeFailed() ? BridgeResult::WriteFailed
                                                     : BridgeResult::ProtocolError);
        return endpoint_.writeFailed() ? BridgeResult::WriteFailed
                                       : BridgeResult::ProtocolError;
    }
    return timed_out ? BridgeResult::Timeout : BridgeResult::Ok;
}

BridgeResult HciBridgeHost::deliverFromBackend(const r11714h::Frame& frame) {
    if (state_ != BridgeState::Connected) return BridgeResult::NotConnected;
    if (frame.payload.size() > policy_.max_frame_bytes) {
        stats_.malformed++;
        return BridgeResult::InvalidFrame;
    }
    switch (frame.type) {
        case r11714h::PacketType::Event: {
            if (frame.payload.size() > 255) {
                stats_.malformed++;
                return BridgeResult::InvalidFrame;
            }
            if (frame.event_code == 0x0e) {
                r11714h::CommandComplete cc;
                if (r11714h::parseCommandComplete(frame.payload, cc) !=
                    r11714h::HciParseStatus::Ok) {
                    stats_.malformed++;
                    return BridgeResult::InvalidFrame;
                }
                auto it = std::find(pending_.begin(), pending_.end(), cc.opcode);
                if (it != pending_.end()) {
                    pending_.erase(it);
                    last_command_ = CommandObservation{};
                    last_command_.outcome = CommandOutcome::Complete;
                    last_command_.opcode = cc.opcode;
                    last_command_.num_hci_command_packets = cc.num_hci_command_packets;
                    last_command_.hci_status = cc.return_params.empty()
                                                   ? 0xff
                                                   : cc.return_params[0];
                    last_command_.success = !cc.return_params.empty() &&
                                             cc.return_params[0] == 0x00;
                } else {
                    stats_.unexpected_events++;
                    last_command_ = CommandObservation{};
                    last_command_.outcome = CommandOutcome::Unexpected;
                    last_command_.opcode = cc.opcode;
                }
            } else if (frame.event_code == 0x0f) {
                r11714h::CommandStatus cs;
                if (r11714h::parseCommandStatus(frame.payload, cs) !=
                    r11714h::HciParseStatus::Ok) {
                    stats_.malformed++;
                    return BridgeResult::InvalidFrame;
                }
                auto it = std::find(pending_.begin(), pending_.end(), cs.opcode);
                if (it != pending_.end()) {
                    pending_.erase(it);
                    last_command_ = CommandObservation{};
                    last_command_.outcome = CommandOutcome::Status;
                    last_command_.opcode = cs.opcode;
                    last_command_.num_hci_command_packets = cs.num_hci_command_packets;
                    last_command_.hci_status = cs.status;
                    last_command_.success = cs.status == 0x00;
                } else {
                    stats_.unexpected_events++;
                    last_command_ = CommandObservation{};
                    last_command_.outcome = CommandOutcome::Unexpected;
                    last_command_.opcode = cs.opcode;
                    last_command_.hci_status = cs.status;
                }
            }
            if (pending_.empty()) timeout_armed_ = false;
            std::vector<uint8_t> encoded;
            if (!r11714h::encodeEvent(frame.event_code, frame.payload, encoded)) {
                stats_.malformed++;
                return BridgeResult::InvalidFrame;
            }
            stats_.events++;
            return enqueueGuestFrame(encoded);
        }
        case r11714h::PacketType::Acl: {
            uint16_t guest_handle = frame.handle;
            bool mapped = acl_routes_.toGuest(frame.handle, guest_handle);
            if (!mapped && policy_.strict_acl_routes) {
                stats_.unrouted++;
                return BridgeResult::Unrouted;
            }
            if (!mapped) guest_handle = frame.handle;
            std::vector<uint8_t> encoded;
            if (!r11714h::encodeAcl(guest_handle, frame.flags, frame.payload, encoded)) {
                stats_.malformed++;
                return BridgeResult::InvalidFrame;
            }
            stats_.acl++;
            return enqueueGuestFrame(encoded);
        }
        case r11714h::PacketType::Sco: {
            uint16_t guest_handle = frame.handle;
            bool mapped = sco_routes_.toGuest(frame.handle, guest_handle);
            if (!mapped && policy_.strict_sco_routes) {
                stats_.unrouted++;
                return BridgeResult::Unrouted;
            }
            if (!mapped) guest_handle = frame.handle;
            std::vector<uint8_t> encoded;
            if (!r11714h::encodeSco(guest_handle, frame.payload, encoded)) {
                stats_.malformed++;
                return BridgeResult::InvalidFrame;
            }
            stats_.sco++;
            return enqueueGuestFrame(encoded);
        }
        case r11714h::PacketType::Iso: {
            if (!policy_.allow_iso) return BridgeResult::Unsupported;
            uint16_t guest_handle = frame.handle;
            bool mapped = sco_routes_.toGuest(frame.handle, guest_handle);
            if (!mapped && policy_.strict_sco_routes) {
                stats_.unrouted++;
                return BridgeResult::Unrouted;
            }
            if (!mapped) guest_handle = frame.handle;
            std::vector<uint8_t> encoded;
            if (!encodeIso(guest_handle, frame.flags, frame.payload, encoded)) {
                stats_.malformed++;
                return BridgeResult::InvalidFrame;
            }
            stats_.iso++;
            return enqueueGuestFrame(encoded);
        }
        case r11714h::PacketType::Command:
            stats_.malformed++;
            return BridgeResult::InvalidFrame;
    }
    stats_.malformed++;
    return BridgeResult::InvalidFrame;
}

// --- VirtualHciDevice -----------------------------------------------------

VirtualHciDevice::VirtualHciDevice(const BridgePolicy& policy)
    : policy_(policy), framer_(policy.max_frame_bytes) {}

VirtualHciDevice::~VirtualHciDevice() { cleanup(); }

bool VirtualHciDevice::connectFd(int fd) {
    if (fd < 0) return false;
    if (!endpoint_.adopt(fd, policy_.max_tx_buffer)) return false;
    framer_.reset();
    pending_.clear();
    stats_ = BridgeStats{};
    last_command_ = CommandObservation{};
    last_error_.clear();
    timeout_armed_ = false;
    state_ = BridgeState::Connected;
    return true;
}

void VirtualHciDevice::disconnect() {
    endpoint_.close();
    pending_.clear();
    timeout_armed_ = false;
    state_ = BridgeState::Closed;
}

void VirtualHciDevice::cleanup() {
    if (state_ != BridgeState::Closed || endpoint_.isOpen()) {
        disconnect();
        ++cleanup_count_;
    }
}

void VirtualHciDevice::fail(const std::string& why, BridgeResult) {
    last_error_ = why;
    endpoint_.close();
    pending_.clear();
    timeout_armed_ = false;
    state_ = BridgeState::Failed;
}

BridgeResult VirtualHciDevice::sendEncoded(const std::vector<uint8_t>& encoded,
                                           BridgeResult encode_result) {
    if (encode_result != BridgeResult::Ok) return encode_result;
    if (state_ != BridgeState::Connected) return BridgeResult::NotConnected;
    if (!endpoint_.sendFrame(encoded)) {
        stats_.backpressure++;
        return endpoint_.writeFailed() ? BridgeResult::WriteFailed
                                       : BridgeResult::Backpressure;
    }
    return BridgeResult::Ok;
}

BridgeResult VirtualHciDevice::sendCommand(uint16_t opcode,
                                           const std::vector<uint8_t>& params,
                                           uint64_t now_ms) {
    if (state_ != BridgeState::Connected) return BridgeResult::NotConnected;
    if (pending_.size() >= policy_.max_pending_commands) {
        stats_.backpressure++;
        return BridgeResult::Backpressure;
    }
    std::vector<uint8_t> encoded;
    if (!r11714h::encodeCommand(opcode, params, encoded)) {
        stats_.malformed++;
        return BridgeResult::InvalidFrame;
    }
    BridgeResult result = sendEncoded(encoded, BridgeResult::Ok);
    if (result != BridgeResult::Ok) return result;
    pending_.push_back(opcode);
    if (!timeout_armed_) {
        pending_deadline_ms_ = now_ms + policy_.command_timeout_ms;
        timeout_armed_ = true;
    }
    stats_.commands++;
    return BridgeResult::Ok;
}

BridgeResult VirtualHciDevice::sendAcl(uint16_t handle, uint8_t flags,
                                       const std::vector<uint8_t>& data) {
    std::vector<uint8_t> encoded;
    if (!r11714h::encodeAcl(handle, flags, data, encoded) ||
        data.size() > policy_.max_frame_bytes) {
        stats_.malformed++;
        return BridgeResult::InvalidFrame;
    }
    BridgeResult result = sendEncoded(encoded, BridgeResult::Ok);
    if (result == BridgeResult::Ok) stats_.acl++;
    return result;
}

BridgeResult VirtualHciDevice::sendSco(uint16_t handle,
                                       const std::vector<uint8_t>& data) {
    std::vector<uint8_t> encoded;
    if (!r11714h::encodeSco(handle, data, encoded)) {
        stats_.malformed++;
        return BridgeResult::InvalidFrame;
    }
    BridgeResult result = sendEncoded(encoded, BridgeResult::Ok);
    if (result == BridgeResult::Ok) stats_.sco++;
    return result;
}

BridgeResult VirtualHciDevice::sendIso(uint16_t handle, uint8_t flags,
                                       const std::vector<uint8_t>& data) {
    if (!policy_.allow_iso) {
        stats_.rejected++;
        return BridgeResult::Unsupported;
    }
    std::vector<uint8_t> encoded;
    if (!encodeIso(handle, flags, data, encoded) ||
        data.size() > policy_.max_frame_bytes) {
        stats_.malformed++;
        return BridgeResult::InvalidFrame;
    }
    BridgeResult result = sendEncoded(encoded, BridgeResult::Ok);
    if (result == BridgeResult::Ok) stats_.iso++;
    return result;
}

bool VirtualHciDevice::expirePending(uint64_t now_ms) {
    if (!timeout_armed_ || pending_.empty()) return false;
    if (now_ms < pending_deadline_ms_) return false;
    const uint16_t timed_out_opcode = pending_.front();
    pending_.clear();
    timeout_armed_ = false;
    stats_.timeouts++;
    last_command_ = CommandObservation{};
    last_command_.outcome = CommandOutcome::Timeout;
    last_command_.opcode = timed_out_opcode;
    last_error_ = "command timeout; no fabricated completion and no retry";
    return true;
}

BridgeResult VirtualHciDevice::pump(uint64_t now_ms,
                                    std::vector<r11714h::Frame>& out) {
    if (state_ != BridgeState::Connected) return BridgeResult::NotConnected;
    if (!endpoint_.flush()) {
        fail("flush failed", endpoint_.writeFailed() ? BridgeResult::WriteFailed
                                                     : BridgeResult::ProtocolError);
        return endpoint_.writeFailed() ? BridgeResult::WriteFailed
                                       : BridgeResult::ProtocolError;
    }

    bool peer_closed = false;
    for (;;) {
        uint8_t buf[4096];
        int n = endpoint_.readSome(buf, sizeof(buf));
        if (n > 0) {
            if (!framer_.feed(buf, static_cast<size_t>(n))) {
                stats_.malformed++;
                fail("rx framing buffer limit", BridgeResult::InvalidFrame);
                return BridgeResult::InvalidFrame;
            }
            if (framer_.buffered() > policy_.max_rx_buffer) {
                stats_.malformed++;
                fail("rx buffer exceeds max_rx_buffer", BridgeResult::InvalidFrame);
                return BridgeResult::InvalidFrame;
            }
            continue;
        }
        if (n == 0) {
            peer_closed = true;
            break;
        }
        if (n == -1) break;
        stats_.malformed++;
        fail("stream read error", BridgeResult::ProtocolError);
        return BridgeResult::ProtocolError;
    }

    for (;;) {
        r11714h::Frame frame;
        r11714h::DecodeStatus status = framer_.next(frame);
        if (status == r11714h::DecodeStatus::NeedMore) break;
        if (status != r11714h::DecodeStatus::FrameReady) {
            stats_.malformed++;
            fail("H4 framing error", BridgeResult::InvalidFrame);
            return BridgeResult::InvalidFrame;
        }
        if (frame.payload.size() > policy_.max_frame_bytes) {
            stats_.malformed++;
            fail("frame payload exceeds max_frame_bytes", BridgeResult::InvalidFrame);
            return BridgeResult::InvalidFrame;
        }
        switch (frame.type) {
            case r11714h::PacketType::Event: {
                if (frame.event_code == 0x0e) {
                    r11714h::CommandComplete cc;
                    if (r11714h::parseCommandComplete(frame.payload, cc) !=
                        r11714h::HciParseStatus::Ok) {
                        stats_.malformed++;
                        fail("malformed Command Complete", BridgeResult::InvalidFrame);
                        return BridgeResult::InvalidFrame;
                    }
                    auto it = std::find(pending_.begin(), pending_.end(), cc.opcode);
                    if (it != pending_.end()) {
                        pending_.erase(it);
                        last_command_ = CommandObservation{};
                        last_command_.outcome = CommandOutcome::Complete;
                        last_command_.opcode = cc.opcode;
                        last_command_.num_hci_command_packets =
                            cc.num_hci_command_packets;
                        last_command_.hci_status = cc.return_params.empty()
                                                       ? 0xff
                                                       : cc.return_params[0];
                        last_command_.success = !cc.return_params.empty() &&
                                                 cc.return_params[0] == 0x00;
                    } else {
                        stats_.unexpected_events++;
                    }
                } else if (frame.event_code == 0x0f) {
                    r11714h::CommandStatus cs;
                    if (r11714h::parseCommandStatus(frame.payload, cs) !=
                        r11714h::HciParseStatus::Ok) {
                        stats_.malformed++;
                        fail("malformed Command Status", BridgeResult::InvalidFrame);
                        return BridgeResult::InvalidFrame;
                    }
                    auto it = std::find(pending_.begin(), pending_.end(), cs.opcode);
                    if (it != pending_.end()) {
                        pending_.erase(it);
                        last_command_ = CommandObservation{};
                        last_command_.outcome = CommandOutcome::Status;
                        last_command_.opcode = cs.opcode;
                        last_command_.num_hci_command_packets =
                            cs.num_hci_command_packets;
                        last_command_.hci_status = cs.status;
                        last_command_.success = cs.status == 0x00;
                    } else {
                        stats_.unexpected_events++;
                    }
                }
                if (pending_.empty()) timeout_armed_ = false;
                stats_.events++;
                out.push_back(frame);
                break;
            }
            case r11714h::PacketType::Acl:
                stats_.acl++;
                out.push_back(frame);
                break;
            case r11714h::PacketType::Sco:
                stats_.sco++;
                out.push_back(frame);
                break;
            case r11714h::PacketType::Iso:
                if (!policy_.allow_iso) {
                    stats_.rejected++;
                    break;
                }
                stats_.iso++;
                out.push_back(frame);
                break;
            case r11714h::PacketType::Command:
                stats_.malformed++;
                fail("Host must not send Command frames to Guest",
                     BridgeResult::ProtocolError);
                return BridgeResult::ProtocolError;
        }
    }

    const bool timed_out = expirePending(now_ms);
    if (peer_closed) {
        endpoint_.close();
        pending_.clear();
        timeout_armed_ = false;
        state_ = BridgeState::Closed;
        return BridgeResult::Disconnected;
    }
    return timed_out ? BridgeResult::Timeout : BridgeResult::Ok;
}

// --- MockHciBackend -------------------------------------------------------

bool MockHciBackend::onCommand(uint16_t opcode,
                               const std::vector<uint8_t>& params) {
    if (reject_commands) return false;
    commands.emplace_back(opcode, params);
    return true;
}

bool MockHciBackend::onAcl(uint16_t handle, uint8_t flags,
                           const std::vector<uint8_t>& data) {
    if (reject_acl) return false;
    acl.emplace_back(handle, flags, data);
    return true;
}

bool MockHciBackend::onSco(uint16_t handle, const std::vector<uint8_t>& data) {
    sco.emplace_back(handle, data);
    return true;
}

bool MockHciBackend::onIso(uint16_t handle, uint8_t flags,
                           const std::vector<uint8_t>& data) {
    iso.emplace_back(handle, flags, data);
    return true;
}

void MockHciBackend::onDisconnect() { disconnects++; }

} // namespace r11714i