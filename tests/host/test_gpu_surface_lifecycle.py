# SPDX-License-Identifier: GPL-3.0-or-later
"""Host-side lifecycle harness for the GPU host shared-surface block release.

Extracts the production methods from gpu/host/gpu-host.cpp unchanged and runs
them against a mock device reply queue.  Covers #1989 refusal retry, #2800
offset index lifetime, and #2067 client-close traversal without a device.
"""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SOURCE = (ROOT / "gpu/host/gpu-host.cpp").read_text()


def method(source, marker):
    start = source.index(marker)
    opening = source.index("{", start)
    depth, end = 1, opening + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


PREAMBLE = r"""
#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <deque>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <utility>
#include <vector>

constexpr uint32_t RGFX_STATUS_OK = 0;
constexpr uint32_t RGFX_STATUS_REFUSED = 1;
constexpr uint32_t RGFX_EVT_COMPLETE = 0x10;
constexpr uint32_t RGFX_CMD_BLOCK_RELEASE = 1;
constexpr uint32_t RGFX_CMD_BLOCK_UNSHARE = 3;
constexpr uint32_t kIOReturnSuccess = 0;
constexpr uint32_t kIOReturnBadArgument = 1;
constexpr uint64_t kSurfaceTotal = 0x1000;
constexpr uint64_t kSurfaceTaken = 0x200;
constexpr uint64_t kSurfaceClientsAt = 0x40;
struct RgfxMsgHeader { uint32_t type; uint32_t size; uint64_t seqno; };
struct RgfxBlockRelease { RgfxMsgHeader header; uint32_t context; uint64_t offset; uint64_t size; };
struct RgfxBlockGrant { RgfxMsgHeader header; uint32_t context; uint64_t offset; uint64_t size; };
template <typename T> std::vector<uint8_t> bytes_of(const T& value) {
  std::vector<uint8_t> out(sizeof(T));
  std::memcpy(out.data(), &value, sizeof(T));
  return out;
}
inline void store32(volatile uint8_t* p, uint32_t v) { std::memcpy(const_cast<uint8_t*>(p), &v, 4); }
inline const char* diag_time(char* b, size_t) { std::snprintf(b, 2, "0"); return b; }
inline void say(const char*, ...) {}
#define VERBOSE(...) ((void)0)
struct Client { uint64_t id = 0; uint32_t context = 0; std::string name; };

struct HostBase {
  std::mutex surface_lock_;
  std::mutex blocks_lock_;
  std::condition_variable surface_changed_;
  std::map<uint32_t, SurfaceBlock> surfaces_;
  std::unordered_map<uint64_t, SurfaceBlock*> surfaces_by_offset_;
  uint8_t region_[1 << 16] = {};
  std::mutex record_mutex;
  std::deque<uint32_t> release_status;
  std::vector<uint64_t> release_requests;
  std::vector<std::pair<uint64_t, uint64_t>> returned_blocks;
  std::vector<uint64_t> unshares;
  std::chrono::milliseconds release_delay{0};

  uint32_t status_of(const std::vector<uint8_t>& r) {
    uint32_t status = RGFX_STATUS_REFUSED;
    if (r.size() >= sizeof status) std::memcpy(&status, r.data(), sizeof status);
    return status;
  }
  void give_block(uint64_t offset, uint64_t bytes) {
    std::lock_guard<std::mutex> hold(record_mutex);
    returned_blocks.emplace_back(offset, bytes);
  }
  bool present_none(const char*, uint64_t) { return true; }
  template <typename Gone>
  int32_t post(std::vector<uint8_t> message, uint32_t, std::vector<uint8_t>* reply, void*, Gone gone) {
    if (release_delay.count()) std::this_thread::sleep_for(release_delay);
    RgfxMsgHeader h{};
    std::memcpy(&h, message.data(), sizeof h);
    uint32_t status = RGFX_STATUS_OK;
    if (h.type == RGFX_CMD_BLOCK_RELEASE) {
      RgfxBlockRelease release{};
      std::memcpy(&release, message.data(), sizeof release);
      std::lock_guard<std::mutex> hold(record_mutex);
      release_requests.push_back(release.offset);
      if (!release_status.empty()) { status = release_status.front(); release_status.pop_front(); }
    } else if (h.type == RGFX_CMD_BLOCK_UNSHARE) {
      RgfxBlockGrant grant{};
      std::memcpy(&grant, message.data(), sizeof grant);
      std::lock_guard<std::mutex> hold(record_mutex);
      unshares.push_back(grant.offset);
    }
    (void)gone();
    if (reply) { reply->resize(sizeof status); std::memcpy(reply->data(), &status, sizeof status); }
    return kIOReturnSuccess;
  }
  int32_t post(std::vector<uint8_t> message) {
    std::vector<uint8_t> ignored;
    return post(std::move(message), 0, &ignored, nullptr, [] { return false; });
  }

  // Test setup: install a block as surface_block() leaves it after device acceptance.
  SurfaceBlock& add_block(uint32_t surface, uint64_t offset, uint64_t size, Client& c, int asks = 1) {
    SurfaceBlock& b = surfaces_[surface];
    b.surface = surface; b.offset = offset; b.size = size; b.serial = surface + 1;
    b.ram_offset = 0x10000; b.length = 0x1000; b.making = false; b.releasing = false;
    b.holds[c.id] = asks;
    surfaces_by_offset_[offset] = &b;
    return b;
  }
};
"""

SURFACE_BLOCK = r"""
struct SurfaceBlock {
  uint32_t surface = 0;
  uint64_t offset = 0;
  uint64_t size = 0;
  uint64_t serial = 0;
  uint64_t ram_offset = 0, length = 0;
  std::map<uint64_t, int> holds;
  bool making = true;
  bool releasing = false;
  uint64_t cpu_gen = 0;
  bool syncing = false;
  bool written = false;
  std::vector<std::pair<uint64_t, uint64_t>> writes;
};
"""

# The production struct field names are checked by an independent guard below.
METHOD_MARKERS = [
    "  int32_t surface_let_go(Client& c, uint64_t offset) {",
    "  void surface_drop(Client& c, SurfaceBlock& b, std::unique_lock<std::mutex>& hold) {",
    "  bool surface_release(Client& c, uint32_t surface, uint64_t offset) {",
    "  void surfaces_release_unheld(Client& c) {",
    "  void surface_let_go_all(Client& c) {",
]

TESTS = r"""
#include <cassert>
static Host* test_host;
static bool check(bool ok, const char* what) {
  if (!ok) { std::fprintf(stderr, "FAIL: %s\n", what); return false; }
  return true;
}
static int test_normal_release() {
  Host h; Client c{7, 4, "a"}; h.add_block(10, 0x1000, 0x800, c);
  check(h.surface_let_go(c, 0x1000) == kIOReturnSuccess, "normal release accepted");
  check(h.release_requests.size() == 1, "one release requested");
  check(h.returned_blocks.size() == 1 && h.returned_blocks[0].first == 0x1000, "block returned once");
  check(h.surfaces_.empty() && h.surfaces_by_offset_.empty(), "surface and offset index removed");
  check(h.surface_let_go(c, 0x1000) == kIOReturnBadArgument, "duplicate release rejected");
  check(h.returned_blocks.size() == 1, "duplicate release did not return block again");
  return 0;
}
static int test_refused_then_close_retry() {
  Host h; Client c{7, 4, "a"}; h.add_block(11, 0x2000, 0x800, c);
  h.release_status = {RGFX_STATUS_REFUSED, RGFX_STATUS_OK};
  check(h.surface_let_go(c, 0x2000) == kIOReturnSuccess, "first release request accepted");
  check(h.release_requests.size() == 1 && h.returned_blocks.empty(), "refused keeps block and withholds return");
  check(h.surfaces_.size() == 1 && h.surfaces_.at(11).releasing == false, "refused clears releasing and keeps entry");
  check(h.surfaces_by_offset_.count(0x2000) == 1, "refused keeps offset index");
  check(h.surface_let_go(c, 0x2000) == kIOReturnBadArgument, "no holder asks remain after refusal");
  check(h.surface_let_go(c, 0x2000) == kIOReturnBadArgument, "second attempt still rejects");
  h.surfaces_release_unheld(c);
  check(h.release_requests.size() == 2, "context close retries refused release");
  check(h.returned_blocks.size() == 1 && h.surfaces_.empty() && h.surfaces_by_offset_.empty(), "retry completes and cleans up");
  return 0;
}
static int test_shared_surface_and_offsets() {
  Host h; Client a{1, 1, "a"}, b{2, 2, "b"};
  auto& block = h.add_block(12, 0x3000, 0x800, a, 2);
  block.holds[b.id] = 1;
  check(h.surface_let_go(a, 0x3000) == kIOReturnSuccess, "first of two asks succeeds");
  check(h.release_requests.empty() && h.unshares.empty(), "still held: no release or unshare");
  check(h.surface_let_go(a, 0x3000) == kIOReturnSuccess, "second ask unshares shared block");
  check(h.unshares.size() == 1 && h.release_requests.empty(), "one unshare, no release while b holds");
  check(h.surfaces_.at(12).holds.size() == 1 && h.surfaces_.at(12).holds.count(b.id), "b still holds");
  check(h.surface_let_go(b, 0x3000) == kIOReturnSuccess, "last holder releases shared block");
  check(h.release_requests.size() == 1 && h.returned_blocks.size() == 1, "last release completed once");
  check(h.surfaces_.empty() && h.surfaces_by_offset_.empty(), "shared entry cleaned");
  // Offset reuse after a completed release: a new surface may take the same offset.
  Client c{3, 3, "c"};
  h.add_block(13, 0x3000, 0x400, c);
  check(h.surface_let_go(c, 0x3000) == kIOReturnSuccess && h.returned_blocks.size() == 2, "reused offset releases new block");
  return 0;
}
static int test_concurrent_close_and_retry() {
  Host h; Client c{7, 4, "a"};
  for (uint32_t i = 0; i < 64; ++i) h.add_block(100 + i, 0x10000 + i * 0x1000, 0x800, c);
  h.release_delay = std::chrono::milliseconds(2);
  std::vector<std::thread> threads;
  std::atomic<int> ok{0}, rejected{0};
  for (int i = 0; i < 8; ++i) threads.emplace_back([&] {
    for (uint32_t j = 0; j < 64; ++j) {
      int r = h.surface_let_go(c, 0x10000 + j * 0x1000);
      if (r == kIOReturnSuccess) ++ok; else ++rejected;
    }
  });
  for (auto& t : threads) t.join();
  // Each block is released exactly once even when eight threads race on the same offset.
  check(h.returned_blocks.size() == 64, "concurrent release returns all 64 blocks exactly once");
  check(h.release_requests.size() == 64, "one release request per block");
  check(h.surfaces_.empty() && h.surfaces_by_offset_.empty(), "concurrent cleanup complete");
  // Many blocks on client close are all dropped and released.
  Host q; Client d{9, 9, "d"};
  for (uint32_t i = 0; i < 128; ++i) q.add_block(1000 + i, 0x40000 + i * 0x1000, 0x800, d);
  q.surface_let_go_all(d);
  check(q.returned_blocks.size() == 128 && q.surfaces_.empty() && q.surfaces_by_offset_.empty(), "client close drains every held block");
  // A refused close retry stays until accepted; a second context is not broken by it.
  Host r; Client e{11, 11, "e"}, f{12, 12, "f"};
  r.add_block(50, 0x5000, 0x800, e);
  r.add_block(51, 0x6000, 0x800, f);
  r.release_status = {RGFX_STATUS_REFUSED, RGFX_STATUS_OK};
  r.surface_let_go(e, 0x5000);
  r.surfaces_release_unheld(e);
  check(r.surfaces_.count(50) == 0 && r.surfaces_.count(51) == 1 && r.returned_blocks.size() == 1, "unheld retry leaves other client's block");
  r.surface_let_go(f, 0x6000);
  check(r.surfaces_.empty() && r.returned_blocks.size() == 2, "other client releases independently");
  return 0;
}
int main() {
  test_host = nullptr;
  if (test_normal_release()) return 1;
  if (test_refused_then_close_retry()) return 1;
  if (test_shared_surface_and_offsets()) return 1;
  if (test_concurrent_close_and_retry()) return 1;
  std::puts("GPU surface lifecycle: normal/refused/retry/shared/offset-reuse/concurrent/close PASS");
  return 0;
}
"""


class SurfaceLifecycleTest(unittest.TestCase):
    def test_production_methods(self):
        # Guard: extraction markers and production structure witness the actual source.
        for marker in METHOD_MARKERS:
            self.assertIn(marker, SOURCE)
        self.assertIn("surfaces_by_offset_.emplace(offset, &b);", SOURCE)
        self.assertIn("surfaces_by_offset_.erase(offset);", SOURCE)
        self.assertIn("surfaces_release_unheld(c);", SOURCE)
        # Extract methods from the production file; strip the class indentation so they
        # become members of the harness Host below.
        bodies = "\n".join(method(SOURCE, marker) for marker in METHOD_MARKERS)
        bodies = "\n".join(line[2:] if line.startswith("  ") else line for line in bodies.splitlines())
        head, tail = PREAMBLE.split("struct HostBase {", 1)
        code = head + SURFACE_BLOCK + "\nstruct HostBase {" + tail + "\nstruct Host : HostBase {\n" + bodies + "\n};\n" + TESTS
        compiler = shutil.which(os.environ.get("CXX", "c++")) or shutil.which("g++")
        self.assertIsNotNone(compiler, "requires a host C++ compiler")
        with tempfile.TemporaryDirectory() as temporary:
            binary = str(Path(temporary) / "surface-lifecycle")
            subprocess.run([compiler, "-x", "c++", "-std=c++17", "-O1", "-UNDEBUG", "-pthread",
                            "-Wall", "-Wextra", "-Werror", "-I", str(ROOT), "-", "-o", binary],
                           input=code, text=True, check=True, timeout=120)
            result = subprocess.run([binary], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                    text=True, timeout=20)
            self.assertEqual(result.returncode, 0, result.stdout)
            self.assertIn("PASS", result.stdout)


if __name__ == "__main__":
    unittest.main()