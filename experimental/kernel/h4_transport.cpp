// SPDX-License-Identifier: GPL-3.0-or-later
#include "h4_transport.hpp"

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <utility>

#if !defined(_WIN32)
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#endif

namespace r11714h {

namespace {

uint16_t le16(const uint8_t* p) {
    return static_cast<uint16_t>(p[0] | (static_cast<uint16_t>(p[1]) << 8));
}

void put_le16(std::vector<uint8_t>& out, uint16_t v) {
    out.push_back(static_cast<uint8_t>(v & 0xff));
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xff));
}

int hex_nibble(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

bool get_prop(const DtNode& node, const std::string& name, DtProperty& out) {
    for (const auto& p : node.properties) {
        if (p.name == name) { out = p; return true; }
    }
    return false;
}

void find_nodes_named(const DtNode& node, const std::string& name,
                      std::vector<const DtNode*>& out) {
    if (node.name == name) out.push_back(&node);
    for (const auto& c : node.children) find_nodes_named(c, name, out);
}

void find_compatible_nodes(const DtNode& node, const std::string& compatible,
                           std::vector<const DtNode*>& out) {
    DtProperty p;
    if (get_prop(node, "compatible", p)) {
        std::string value(p.value.begin(), p.value.end());
        const size_t nul = value.find('\0');
        if (nul != std::string::npos) value.resize(nul);
        if (value == compatible) out.push_back(&node);
    }
    for (const auto& c : node.children) find_compatible_nodes(c, compatible, out);
}

bool read_mac_prop(const DtNode& node, uint8_t out[6]) {
    DtProperty p;
    if (!get_prop(node, "local-mac-address", p) || p.value.size() != 6) return false;
    std::memcpy(out, p.value.data(), 6);
    return true;
}

bool parse_node(const std::vector<uint8_t>& b, size_t& off, const std::string& parent,
                int depth, DtNode& out) {
    if (depth > 64 || off + 8 > b.size()) return false;
    const uint32_t nprops = static_cast<uint32_t>(b[off]) |
                            (static_cast<uint32_t>(b[off + 1]) << 8) |
                            (static_cast<uint32_t>(b[off + 2]) << 16) |
                            (static_cast<uint32_t>(b[off + 3]) << 24);
    const uint32_t nchildren = static_cast<uint32_t>(b[off + 4]) |
                               (static_cast<uint32_t>(b[off + 5]) << 8) |
                               (static_cast<uint32_t>(b[off + 6]) << 16) |
                               (static_cast<uint32_t>(b[off + 7]) << 24);
    off += 8;
    if (nprops > 4096 || nchildren > 4096) return false;

    std::vector<DtProperty> props;
    props.reserve(nprops);
    for (uint32_t i = 0; i < nprops; ++i) {
        if (off + 36 > b.size()) return false;
        DtProperty p;
        const char* raw = reinterpret_cast<const char*>(b.data() + off);
        size_t n = 0;
        while (n < 32 && raw[n] != '\0') ++n;
        p.name.assign(raw, n);
        const uint32_t raw_len = static_cast<uint32_t>(b[off + 32]) |
                                 (static_cast<uint32_t>(b[off + 33]) << 8) |
                                 (static_cast<uint32_t>(b[off + 34]) << 16) |
                                 (static_cast<uint32_t>(b[off + 35]) << 24);
        p.placeholder = (raw_len & 0x80000000u) != 0;
        const uint32_t len = raw_len & 0x7fffffffu;
        off += 36;
        if (len > b.size() - off) return false;
        p.value.assign(b.begin() + static_cast<std::ptrdiff_t>(off),
                       b.begin() + static_cast<std::ptrdiff_t>(off + len));
        off += len;
        const size_t pad = (4 - (len & 3u)) & 3u;
        if (pad > b.size() - off) return false;
        off += pad;
        props.push_back(std::move(p));
    }

    std::string name;
    for (const auto& p : props) {
        if (p.name == "name" && !p.value.empty()) {
            size_t n = 0;
            while (n < p.value.size() && p.value[n] != 0) ++n;
            name.assign(reinterpret_cast<const char*>(p.value.data()), n);
            break;
        }
    }
    if (name.empty()) name = "?";
    out.name = name;
    out.path = parent.empty() ? "/" + name : parent + "/" + name;
    out.properties = std::move(props);
    out.children.clear();
    for (uint32_t i = 0; i < nchildren; ++i) {
        DtNode child;
        if (!parse_node(b, off, out.path, depth + 1, child)) return false;
        out.children.push_back(std::move(child));
    }
    return true;
}

} // namespace

H4PacketFramer::H4PacketFramer(size_t max_acl_payload) : max_acl_payload_(max_acl_payload) {}

void H4PacketFramer::reset() {
    buffer_.clear();
    failed_ = false;
}

bool H4PacketFramer::feed(const uint8_t* data, size_t len) {
    if (failed_) return false;
    if (len == 0) return true;
    if (!data) return false;
    if (buffer_.size() + len > 1024 * 1024) {
        failed_ = true;
        buffer_.clear();
        return false;
    }
    buffer_.insert(buffer_.end(), data, data + len);
    return true;
}

DecodeStatus H4PacketFramer::next(Frame& out) {
    out = Frame{};
    if (failed_) return DecodeStatus::FramingError;
    if (buffer_.empty()) return DecodeStatus::NeedMore;
    const uint8_t type_byte = buffer_[0];
    PacketType type;
    size_t header_after_type = 0;
    size_t payload_len = 0;
    switch (type_byte) {
        case 0x01: type = PacketType::Command; header_after_type = 3; break;
        case 0x02: type = PacketType::Acl; header_after_type = 4; break;
        case 0x03: type = PacketType::Sco; header_after_type = 3; break;
        case 0x04: type = PacketType::Event; header_after_type = 2; break;
        case 0x05: type = PacketType::Iso; header_after_type = 4; break;
        default:
            failed_ = true;
            buffer_.clear();
            return DecodeStatus::InvalidType;
    }
    if (buffer_.size() < 1 + header_after_type) return DecodeStatus::NeedMore;

    if (type == PacketType::Command) {
        payload_len = buffer_[3];
    } else if (type == PacketType::Acl || type == PacketType::Iso) {
        payload_len = le16(buffer_.data() + 3);
        if (payload_len > max_acl_payload_) {
            failed_ = true;
            buffer_.clear();
            return DecodeStatus::TooLarge;
        }
    } else if (type == PacketType::Sco) {
        payload_len = buffer_[3];
    } else { // Event
        payload_len = buffer_[2];
    }

    const size_t total = 1 + header_after_type + payload_len;
    if (buffer_.size() < total) return DecodeStatus::NeedMore;

    out.type = type;
    if (type == PacketType::Command) {
        out.opcode = le16(buffer_.data() + 1);
        out.payload.assign(buffer_.begin() + 4, buffer_.begin() + static_cast<std::ptrdiff_t>(total));
    } else if (type == PacketType::Acl || type == PacketType::Iso) {
        const uint16_t hf = le16(buffer_.data() + 1);
        out.handle = static_cast<uint16_t>(hf & 0x0fffu);
        out.flags = static_cast<uint8_t>((hf >> 12) & 0x000fu);
        out.payload.assign(buffer_.begin() + 5, buffer_.begin() + static_cast<std::ptrdiff_t>(total));
    } else if (type == PacketType::Sco) {
        out.handle = static_cast<uint16_t>(le16(buffer_.data() + 1) & 0x0fffu);
        out.payload.assign(buffer_.begin() + 4, buffer_.begin() + static_cast<std::ptrdiff_t>(total));
    } else { // Event
        out.event_code = buffer_[1];
        out.payload.assign(buffer_.begin() + 3, buffer_.begin() + static_cast<std::ptrdiff_t>(total));
    }
    buffer_.erase(buffer_.begin(), buffer_.begin() + static_cast<std::ptrdiff_t>(total));
    return DecodeStatus::FrameReady;
}

bool encodeCommand(uint16_t opcode, const std::vector<uint8_t>& params,
                   std::vector<uint8_t>& out) {
    if (params.size() > 255) return false;
    out.clear();
    out.push_back(static_cast<uint8_t>(PacketType::Command));
    put_le16(out, opcode);
    out.push_back(static_cast<uint8_t>(params.size()));
    out.insert(out.end(), params.begin(), params.end());
    return true;
}

bool encodeEvent(uint8_t event_code, const std::vector<uint8_t>& params,
                 std::vector<uint8_t>& out) {
    if (params.size() > 255) return false;
    out.clear();
    out.push_back(static_cast<uint8_t>(PacketType::Event));
    out.push_back(event_code);
    out.push_back(static_cast<uint8_t>(params.size()));
    out.insert(out.end(), params.begin(), params.end());
    return true;
}

bool encodeAcl(uint16_t handle, uint8_t flags, const std::vector<uint8_t>& data,
               std::vector<uint8_t>& out) {
    if (handle > 0x0fff || flags > 0x0f || data.size() > 4096) return false;
    out.clear();
    out.push_back(static_cast<uint8_t>(PacketType::Acl));
    put_le16(out, static_cast<uint16_t>((static_cast<uint16_t>(flags) << 12) | handle));
    put_le16(out, static_cast<uint16_t>(data.size()));
    out.insert(out.end(), data.begin(), data.end());
    return true;
}

bool encodeSco(uint16_t handle, const std::vector<uint8_t>& data,
               std::vector<uint8_t>& out) {
    if (handle > 0x0fff || data.size() > 255) return false;
    out.clear();
    out.push_back(static_cast<uint8_t>(PacketType::Sco));
    put_le16(out, handle);
    out.push_back(static_cast<uint8_t>(data.size()));
    out.insert(out.end(), data.begin(), data.end());
    return true;
}

HciParseStatus parseCommandComplete(const std::vector<uint8_t>& params,
                                    CommandComplete& out) {
    if (params.size() < 3) return HciParseStatus::InvalidLength;
    out.num_hci_command_packets = params[0];
    out.opcode = le16(params.data() + 1);
    out.return_params.assign(params.begin() + 3, params.end());
    return HciParseStatus::Ok;
}

HciParseStatus parseCommandStatus(const std::vector<uint8_t>& params,
                                  CommandStatus& out) {
    if (params.size() < 4) return HciParseStatus::InvalidLength;
    out.status = params[0];
    out.num_hci_command_packets = params[1];
    out.opcode = le16(params.data() + 2);
    return HciParseStatus::Ok;
}

bool isSyntheticPlaceholder(const uint8_t addr[6]) {
    // tools/fwprep/registry.go fills generic local-mac-address and
    // mac-address-bluetooth0 with 02:d2:7a:00:00:01 / ...:02.
    return addr[0] == 0x02 && addr[1] == 0xd2 && addr[2] == 0x7a;
}

BdAddrStatus validateBdAddrText(const std::string& text, uint8_t out[6]) {
    if (text.size() != 17) return BdAddrStatus::InvalidLength;
    uint8_t tmp[6];
    for (int i = 0; i < 6; ++i) {
        const int hi = hex_nibble(text[static_cast<size_t>(i * 3)]);
        const int lo = hex_nibble(text[static_cast<size_t>(i * 3 + 1)]);
        if (hi < 0 || lo < 0) return BdAddrStatus::InvalidHex;
        if (i < 5 && text[static_cast<size_t>(i * 3 + 2)] != ':') return BdAddrStatus::InvalidHex;
        tmp[i] = static_cast<uint8_t>((hi << 4) | lo);
    }
    if (out) std::memcpy(out, tmp, 6);
    bool all_zero = true, all_ff = true;
    for (int i = 0; i < 6; ++i) {
        if (tmp[i] != 0x00) all_zero = false;
        if (tmp[i] != 0xff) all_ff = false;
    }
    if (all_zero) return BdAddrStatus::AllZero;
    if (all_ff) return BdAddrStatus::Broadcast;
    if (isSyntheticPlaceholder(tmp)) return BdAddrStatus::SyntheticPlaceholder;
    if (tmp[0] & 0x01u) return BdAddrStatus::Multicast;
    if (tmp[0] & 0x02u) return BdAddrStatus::LocallyAdministered;
    return BdAddrStatus::ValidHardware;
}

bool parseAppleDeviceTree(const std::vector<uint8_t>& bytes, DtNode& root) {
    if (bytes.size() < 8) return false;
    size_t off = 0;
    root = DtNode{};
    return parse_node(bytes, off, "", 0, root);
}

DtMatchResult matchBluetoothService(const DtNode& root) {
    DtMatchResult r;
    std::vector<const DtNode*> legacy;
    find_nodes_named(root, "marconi-bt", legacy);
    if (!legacy.empty()) {
        const DtNode* node = legacy.front();
        r.status = DtMatchStatus::MatchedLegacyService;
        r.node_path = node->path;
        DtProperty compat;
        if (get_prop(*node, "compatible", compat)) {
            r.compatible.assign(compat.value.begin(), compat.value.end());
            const size_t nul = r.compatible.find('\0');
            if (nul != std::string::npos) r.compatible.resize(nul);
        }
        r.has_local_mac = read_mac_prop(*node, r.local_mac);
        if (r.has_local_mac) {
            // Reuse the same validation rules through a canonical text string.
            char text[18];
            std::snprintf(text, sizeof(text), "%02x:%02x:%02x:%02x:%02x:%02x",
                          r.local_mac[0], r.local_mac[1], r.local_mac[2],
                          r.local_mac[3], r.local_mac[4], r.local_mac[5]);
            r.mac_status = validateBdAddrText(text, nullptr);
        }
        return r;
    }

    std::vector<const DtNode*> bluetooth;
    find_nodes_named(root, "bluetooth", bluetooth);
    if (bluetooth.empty()) find_compatible_nodes(root, "bluetooth,n88", bluetooth);
    if (bluetooth.empty()) return r;
    const DtNode* node = bluetooth.front();
    r.status = DtMatchStatus::MatchedBluetooth;
    r.node_path = node->path;
    DtProperty compat;
    if (get_prop(*node, "compatible", compat)) {
        r.compatible.assign(compat.value.begin(), compat.value.end());
        const size_t nul = r.compatible.find('\0');
        if (nul != std::string::npos) r.compatible.resize(nul);
    }
    r.has_local_mac = read_mac_prop(*node, r.local_mac);
    if (r.has_local_mac) {
        char text[18];
        std::snprintf(text, sizeof(text), "%02x:%02x:%02x:%02x:%02x:%02x",
                      r.local_mac[0], r.local_mac[1], r.local_mac[2],
                      r.local_mac[3], r.local_mac[4], r.local_mac[5]);
        r.mac_status = validateBdAddrText(text, nullptr);
    }
    return r;
}

FirmwareStatus evaluateFirmwareGate(const FirmwareGateInput& in) {
    if (!in.owner_authorized) return FirmwareStatus::BlockedOwnerKeyNotConfigured;
    if (!in.transport_ready) return FirmwareStatus::BlockedTransportNotReady;
    if (!in.controller_ready) return FirmwareStatus::BlockedControllerNotReady;
    if (in.firmware_path.empty()) return FirmwareStatus::BlockedNoFirmwarePath;
    return FirmwareStatus::ReadyForOwnerApprovedLoad;
}

bool MockH4Io::open() {
    if (fail_open_) return false;
    open_ = true;
    ++open_count_;
    read_pos_ = 0;
    return true;
}

void MockH4Io::close() {
    if (!open_) return;
    open_ = false;
    ++close_count_;
}

bool MockH4Io::write_all(const uint8_t* data, size_t len) {
    if (!open_ || fail_write_ || (!data && len)) return false;
    size_t off = 0;
    while (off < len) {
        size_t n = max_write_chunk_ ? std::min(max_write_chunk_, len - off) : len - off;
        written_.insert(written_.end(), data + off, data + off + n);
        off += n;
    }
    return true;
}

int MockH4Io::read_some(uint8_t* data, size_t len) {
    if (!open_) return -1;
    if (disconnect_pending_) {
        disconnect_pending_ = false;
        return -1;
    }
    if (!data || len == 0) return 0;
    if (read_pos_ >= reads_.size()) return 0;
    const size_t n = std::min(len, reads_.size() - read_pos_);
    std::memcpy(data, reads_.data() + read_pos_, n);
    read_pos_ += n;
    return static_cast<int>(n);
}

void MockH4Io::queueRead(const std::vector<uint8_t>& bytes) {
    reads_.insert(reads_.end(), bytes.begin(), bytes.end());
}

bool PosixH4Io::open() {
    // Fail-closed: real controller access requires explicit owner approval.
    if (!owner_authorized_ || path_.empty()) return false;
#if !defined(_WIN32)
    fd_ = ::open(path_.c_str(), O_RDWR | O_NOCTTY | O_NONBLOCK | O_CLOEXEC);
    return fd_ >= 0;
#else
    return false;
#endif
}

void PosixH4Io::close() {
#if !defined(_WIN32)
    if (fd_ >= 0) {
        ::close(fd_);
        fd_ = -1;
    }
#endif
}

bool PosixH4Io::write_all(const uint8_t* data, size_t len) {
#if !defined(_WIN32)
    if (fd_ < 0 || (!data && len)) return false;
    size_t off = 0;
    while (off < len) {
        const ssize_t n = ::write(fd_, data + off, len - off);
        if (n < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        off += static_cast<size_t>(n);
    }
    return true;
#else
    (void)data; (void)len; return false;
#endif
}

int PosixH4Io::read_some(uint8_t* data, size_t len) {
#if !defined(_WIN32)
    if (fd_ < 0 || !data || len == 0) return -1;
    const ssize_t n = ::read(fd_, data, len);
    if (n < 0) {
        if (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK) return 0;
        return -1;
    }
    if (n == 0) return -1;
    return static_cast<int>(n);
#else
    (void)data; (void)len; return -1;
#endif
}

PanelState panelStateFor(TransportState state) {
    switch (state) {
        case TransportState::Closed: return PanelState::Disabled;
        case TransportState::TransportReady: return PanelState::TransportReady;
        case TransportState::ControllerReady: return PanelState::ControllerReady;
        case TransportState::HciReady: return PanelState::HciReady;
        case TransportState::Failed:
        case TransportState::Disconnected: return PanelState::Failed;
    }
    return PanelState::Failed;
}

H4Transport::H4Transport() = default;

H4Transport::~H4Transport() { cleanup(); }

void H4Transport::resetPending() {
    pending_active_ = false;
    pending_opcode_ = 0;
    pending_deadline_ms_ = 0;
}

void H4Transport::fail(const std::string& detail) {
    last_result_ = CommandResult{};
    last_result_.kind = CommandResultKind::Disconnected;
    last_result_.detail = detail;
    resetPending();
    if (io_ && io_->is_open()) io_->close();
    state_ = TransportState::Failed;
}

bool H4Transport::open(H4Io* io, const OpenPolicy& policy) {
    cleanup();
    io_ = io;
    owner_authorized_ = policy.owner_authorized;
    device_path_ = policy.device_path;
    last_result_ = CommandResult{};
    if (!io_) { state_ = TransportState::Failed; return false; }
    if (!io->is_mock()) {
        if (!policy.owner_authorized || policy.device_path.empty()) {
            state_ = TransportState::Failed;
            last_result_.kind = CommandResultKind::InvalidState;
            last_result_.detail = "owner_authorization_required";
            return false;
        }
    }
    if (!io->open()) {
        state_ = TransportState::Failed;
        last_result_.kind = CommandResultKind::InvalidState;
        last_result_.detail = "transport_open_failed";
        return false;
    }
    framer_.reset();
    resetPending();
    state_ = TransportState::TransportReady;
    return true;
}

bool H4Transport::markControllerReady(bool evidence) {
    if (!evidence || state_ != TransportState::TransportReady) return false;
    state_ = TransportState::ControllerReady;
    return true;
}

bool H4Transport::markHciReady(bool evidence) {
    if (!evidence || state_ != TransportState::ControllerReady) return false;
    state_ = TransportState::HciReady;
    return true;
}

void H4Transport::disconnect() {
    resetPending();
    if (io_ && io_->is_open()) io_->close();
    state_ = TransportState::Disconnected;
}

void H4Transport::cleanup() {
    resetPending();
    if (io_ && io_->is_open()) io_->close();
    io_ = nullptr;
    owner_authorized_ = false;
    device_path_.clear();
    framer_.reset();
    state_ = TransportState::Closed;
}

PanelState H4Transport::panelState() const { return panelStateFor(state_); }

bool H4Transport::sendCommand(uint16_t opcode, const std::vector<uint8_t>& params,
                              uint64_t now_ms, std::string* error) {
    if (state_ != TransportState::ControllerReady && state_ != TransportState::HciReady) {
        if (error) *error = "controller_not_ready";
        return false;
    }
    if (!io_ || !io_->is_open()) {
        if (error) *error = "transport_not_open";
        return false;
    }
    if (pending_active_) {
        if (error) *error = "command_already_pending";
        return false;
    }
    std::vector<uint8_t> packet;
    if (!encodeCommand(opcode, params, packet)) {
        if (error) *error = "invalid_command";
        return false;
    }
    if (!io_->write_all(packet.data(), packet.size())) {
        if (error) *error = "write_failed";
        resetPending();
        if (io_->is_open()) io_->close();
        state_ = TransportState::Failed;
        return false;
    }
    pending_active_ = true;
    pending_opcode_ = opcode;
    pending_deadline_ms_ = now_ms + timeout_ms_;
    return true;
}

CommandResult H4Transport::poll(uint64_t now_ms) {
    CommandResult none;
    if (!io_ || state_ == TransportState::Closed || state_ == TransportState::Failed ||
        state_ == TransportState::Disconnected) {
        return none;
    }
    if (pending_active_ && now_ms >= pending_deadline_ms_) {
        const uint16_t op = pending_opcode_;
        resetPending();
        last_result_ = CommandResult{};
        last_result_.kind = CommandResultKind::Timeout;
        last_result_.opcode = op;
        last_result_.detail = "hci_command_timeout_no_retry";
        return last_result_;
    }

    uint8_t buf[512];
    for (;;) {
        const int n = io_->read_some(buf, sizeof(buf));
        if (n < 0) {
            const bool was_pending = pending_active_;
            const uint16_t op = pending_opcode_;
            resetPending();
            if (io_->is_open()) io_->close();
            state_ = TransportState::Disconnected;
            last_result_ = CommandResult{};
            last_result_.kind = CommandResultKind::Disconnected;
            last_result_.opcode = was_pending ? op : 0;
            last_result_.detail = "transport_disconnected";
            return last_result_;
        }
        if (n == 0) break;
        if (!framer_.feed(buf, static_cast<size_t>(n))) {
            resetPending();
            state_ = TransportState::Failed;
            last_result_ = CommandResult{};
            last_result_.kind = CommandResultKind::MalformedEvent;
            last_result_.detail = "h4_framer_overflow";
            return last_result_;
        }
    }

    for (;;) {
        Frame frame;
        const DecodeStatus st = framer_.next(frame);
        if (st == DecodeStatus::NeedMore) break;
        if (st != DecodeStatus::FrameReady) {
            resetPending();
            state_ = TransportState::Failed;
            last_result_ = CommandResult{};
            last_result_.kind = CommandResultKind::MalformedEvent;
            last_result_.detail = "h4_decode_error";
            return last_result_;
        }
        if (frame.type != PacketType::Event) {
            if (pending_active_) {
                const uint16_t op = pending_opcode_;
                resetPending();
                last_result_ = CommandResult{};
                last_result_.kind = CommandResultKind::UnexpectedEvent;
                last_result_.opcode = op;
                last_result_.detail = "non_event_frame_while_pending";
                return last_result_;
            }
            continue;
        }
        if (frame.event_code == 0x0e) {
            CommandComplete cc;
            if (parseCommandComplete(frame.payload, cc) != HciParseStatus::Ok) {
                resetPending();
                last_result_ = CommandResult{};
                last_result_.kind = CommandResultKind::MalformedEvent;
                last_result_.detail = "command_complete_invalid_length";
                return last_result_;
            }
            if (!pending_active_ || cc.opcode != pending_opcode_) {
                const uint16_t op = pending_active_ ? pending_opcode_ : cc.opcode;
                resetPending();
                last_result_ = CommandResult{};
                last_result_.kind = CommandResultKind::UnexpectedEvent;
                last_result_.opcode = op;
                last_result_.detail = "command_complete_opcode_mismatch";
                return last_result_;
            }
            resetPending();
            last_result_ = CommandResult{};
            last_result_.kind = CommandResultKind::CommandComplete;
            last_result_.opcode = cc.opcode;
            last_result_.num_hci_command_packets = cc.num_hci_command_packets;
            last_result_.return_params = std::move(cc.return_params);
            last_result_.hci_status = last_result_.return_params.empty() ? 0xff : last_result_.return_params[0];
            last_result_.success = (last_result_.hci_status == 0x00);
            return last_result_;
        }
        if (frame.event_code == 0x0f) {
            CommandStatus cs;
            if (parseCommandStatus(frame.payload, cs) != HciParseStatus::Ok) {
                resetPending();
                last_result_ = CommandResult{};
                last_result_.kind = CommandResultKind::MalformedEvent;
                last_result_.detail = "command_status_invalid_length";
                return last_result_;
            }
            if (!pending_active_ || cs.opcode != pending_opcode_) {
                const uint16_t op = pending_active_ ? pending_opcode_ : cs.opcode;
                resetPending();
                last_result_ = CommandResult{};
                last_result_.kind = CommandResultKind::UnexpectedEvent;
                last_result_.opcode = op;
                last_result_.detail = "command_status_opcode_mismatch";
                return last_result_;
            }
            resetPending();
            last_result_ = CommandResult{};
            last_result_.kind = CommandResultKind::CommandStatus;
            last_result_.opcode = cs.opcode;
            last_result_.hci_status = cs.status;
            last_result_.num_hci_command_packets = cs.num_hci_command_packets;
            last_result_.success = (cs.status == 0x00);
            return last_result_;
        }
        if (pending_active_) {
            const uint16_t op = pending_opcode_;
            resetPending();
            last_result_ = CommandResult{};
            last_result_.kind = CommandResultKind::UnexpectedEvent;
            last_result_.opcode = op;
            last_result_.detail = "unexpected_hci_event";
            return last_result_;
        }
    }
    return none;
}

} // namespace r11714h