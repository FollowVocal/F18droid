// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4H minimal H4 transport / HCI framing / BD_ADDR validation model.
// Fail-closed by design: no real controller operation is authorized while
// OWNER_KEY_CONFIGURED=false; mock tests never touch a device node.
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace r11714h {

enum class PacketType : uint8_t {
    Command = 0x01,
    Acl = 0x02,
    Sco = 0x03,
    Event = 0x04,
    Iso = 0x05,
};

struct Frame {
    PacketType type = PacketType::Command;
    uint16_t opcode = 0;       // Command frames
    uint16_t handle = 0;       // ACL / SCO / ISO frames (12-bit handle)
    uint8_t flags = 0;         // ACL / ISO PB/BC bits
    uint8_t event_code = 0;    // Event frames
    std::vector<uint8_t> payload;
};

enum class DecodeStatus {
    NeedMore,
    FrameReady,
    InvalidType,
    InvalidLength,
    TooLarge,
    FramingError,
};

class H4PacketFramer {
public:
    explicit H4PacketFramer(size_t max_acl_payload = 4096);
    void reset();
    bool feed(const uint8_t* data, size_t len);
    DecodeStatus next(Frame& out);
    size_t buffered() const { return buffer_.size(); }

private:
    std::vector<uint8_t> buffer_;
    size_t max_acl_payload_;
    bool failed_ = false;
};

// H4 packet encoders. They never fabricate a controller response.
bool encodeCommand(uint16_t opcode, const std::vector<uint8_t>& params,
                   std::vector<uint8_t>& out);
bool encodeEvent(uint8_t event_code, const std::vector<uint8_t>& params,
                 std::vector<uint8_t>& out);
bool encodeAcl(uint16_t handle, uint8_t flags, const std::vector<uint8_t>& data,
               std::vector<uint8_t>& out);
bool encodeSco(uint16_t handle, const std::vector<uint8_t>& data,
               std::vector<uint8_t>& out);

struct CommandComplete {
    uint8_t num_hci_command_packets = 0;
    uint16_t opcode = 0;
    std::vector<uint8_t> return_params;
};

struct CommandStatus {
    uint8_t status = 0;
    uint8_t num_hci_command_packets = 0;
    uint16_t opcode = 0;
};

enum class HciParseStatus {
    Ok,
    InvalidLength,
    UnsupportedEvent,
};

HciParseStatus parseCommandComplete(const std::vector<uint8_t>& params,
                                    CommandComplete& out);
HciParseStatus parseCommandStatus(const std::vector<uint8_t>& params,
                                  CommandStatus& out);

enum class BdAddrStatus {
    ValidHardware,
    InvalidLength,
    InvalidHex,
    AllZero,
    Broadcast,
    Multicast,
    LocallyAdministered,
    SyntheticPlaceholder,
};

BdAddrStatus validateBdAddrText(const std::string& text, uint8_t out[6]);
bool isSyntheticPlaceholder(const uint8_t addr[6]);

// Minimal Apple flattened DeviceTree reader (same layout as tools/fwprep).
struct DtProperty {
    std::string name;
    std::vector<uint8_t> value;
    bool placeholder = false;
};

struct DtNode {
    std::string path;
    std::string name;
    std::vector<DtProperty> properties;
    std::vector<DtNode> children;
};

bool parseAppleDeviceTree(const std::vector<uint8_t>& bytes, DtNode& root);

enum class DtMatchStatus {
    NotFound,
    MatchedBluetooth,
    MatchedLegacyService,
    MatchedButUnsupported,
};

struct DtMatchResult {
    DtMatchStatus status = DtMatchStatus::NotFound;
    std::string node_path;
    std::string compatible;
    bool has_local_mac = false;
    uint8_t local_mac[6] = {0, 0, 0, 0, 0, 0};
    BdAddrStatus mac_status = BdAddrStatus::InvalidLength;
};

// Service matching as used by 22G100 bluetoothd FindLocalMacAddress:
// first try legacy "marconi-bt" service, then fall back to the real DT
// "bluetooth" node. A synthetic placeholder address is never valid hardware.
DtMatchResult matchBluetoothService(const DtNode& root);

// Firmware loading is modeled only; this build never claims firmware success.
enum class FirmwareStatus {
    NotAttempted,
    BlockedOwnerKeyNotConfigured,
    BlockedTransportNotReady,
    BlockedControllerNotReady,
    BlockedNoFirmwarePath,
    ReadyForOwnerApprovedLoad,
};

struct FirmwareGateInput {
    bool owner_authorized = false;
    bool transport_ready = false;
    bool controller_ready = false;
    bool hci_ready = false;
    std::string firmware_path;
};

FirmwareStatus evaluateFirmwareGate(const FirmwareGateInput& in);

// Transport state separated from panel state. Opening a socket/device is only
// TransportReady; ControllerReady and HciReady require separate evidence.
enum class TransportState {
    Closed,
    TransportReady,
    ControllerReady,
    HciReady,
    Failed,
    Disconnected,
};

enum class PanelState {
    Disabled,
    TransportReady,
    ControllerReady,
    HciReady,
    Failed,
};

class H4Io {
public:
    virtual ~H4Io() = default;
    virtual bool is_mock() const = 0;
    virtual bool open() = 0;
    virtual void close() = 0;
    virtual bool write_all(const uint8_t* data, size_t len) = 0;
    virtual int read_some(uint8_t* data, size_t len) = 0; // >0 bytes, 0 none, <0 error/closed
    virtual bool is_open() const = 0;
};

struct OpenPolicy {
    bool owner_authorized = false;
    bool production_h4_gate = false;
    bool experimental_h4_default = false;
    std::string device_path;
};

enum class CommandResultKind {
    None,
    CommandComplete,
    CommandStatus,
    Timeout,
    UnexpectedEvent,
    Disconnected,
    InvalidState,
    WriteFailed,
    MalformedEvent,
};

struct CommandResult {
    CommandResultKind kind = CommandResultKind::None;
    uint16_t opcode = 0;
    uint8_t hci_status = 0xff;
    bool success = false;
    uint8_t num_hci_command_packets = 0;
    std::vector<uint8_t> return_params;
    std::string detail;
};

class MockH4Io : public H4Io {
public:
    bool is_mock() const override { return true; }
    bool open() override;
    void close() override;
    bool write_all(const uint8_t* data, size_t len) override;
    int read_some(uint8_t* data, size_t len) override;
    bool is_open() const override { return open_; }

    void queueRead(const std::vector<uint8_t>& bytes);
    void failOpen(bool fail) { fail_open_ = fail; }
    void failWrite(bool fail) { fail_write_ = fail; }
    void queueDisconnect() { disconnect_pending_ = true; }
    void setMaxWriteChunk(size_t n) { max_write_chunk_ = n; }

    const std::vector<uint8_t>& written() const { return written_; }
    int open_count() const { return open_count_; }
    int close_count() const { return close_count_; }

private:
    bool open_ = false;
    bool fail_open_ = false;
    bool fail_write_ = false;
    bool disconnect_pending_ = false;
    size_t max_write_chunk_ = 0;
    int open_count_ = 0;
    int close_count_ = 0;
    std::vector<uint8_t> reads_;
    size_t read_pos_ = 0;
    std::vector<uint8_t> written_;
};

// Real POSIX node implementation is prepared but fail-closed: open() refuses
// unless the caller passes owner_authorized=true AND an explicit device path.
class PosixH4Io : public H4Io {
public:
    explicit PosixH4Io(std::string device_path) : path_(std::move(device_path)) {}
    bool is_mock() const override { return false; }
    bool open() override;
    void close() override;
    bool write_all(const uint8_t* data, size_t len) override;
    int read_some(uint8_t* data, size_t len) override;
    bool is_open() const override { return fd_ >= 0; }
    void set_owner_authorized(bool v) { owner_authorized_ = v; }

private:
    std::string path_;
    int fd_ = -1;
    bool owner_authorized_ = false;
};

class H4Transport {
public:
    H4Transport();
    ~H4Transport();
    H4Transport(const H4Transport&) = delete;
    H4Transport& operator=(const H4Transport&) = delete;

    // Returns false and leaves state Closed on policy/IO failure.
    bool open(H4Io* io, const OpenPolicy& policy);
    // Separate evidence transitions; never called implicitly by open().
    bool markControllerReady(bool evidence);
    bool markHciReady(bool evidence);
    void disconnect();
    void cleanup();

    TransportState state() const { return state_; }
    PanelState panelState() const;
    bool hasPendingCommand() const { return pending_active_; }
    uint16_t pendingOpcode() const { return pending_opcode_; }
    size_t bufferedBytes() const { return framer_.buffered(); }
    int closeCount() const { return close_count_; }

    bool sendCommand(uint16_t opcode, const std::vector<uint8_t>& params,
                     uint64_t now_ms, std::string* error = nullptr);
    CommandResult poll(uint64_t now_ms);
    CommandResult takeLastResult() { return last_result_; }

    void setCommandTimeoutMs(uint64_t ms) { timeout_ms_ = ms; }
    void setAclMaxPayload(size_t n) { framer_ = H4PacketFramer(n); }

private:
    void resetPending();
    void fail(const std::string& detail);

    H4Io* io_ = nullptr;
    std::string device_path_;
    bool owner_authorized_ = false;
    TransportState state_ = TransportState::Closed;
    H4PacketFramer framer_;
    bool pending_active_ = false;
    uint16_t pending_opcode_ = 0;
    uint64_t pending_deadline_ms_ = 0;
    uint64_t timeout_ms_ = 1000;
    CommandResult last_result_;
    int close_count_ = 0;
};

PanelState panelStateFor(TransportState state);

} // namespace r11714h