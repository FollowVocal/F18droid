// SPDX-License-Identifier: GPL-3.0-or-later
#include "nonce_store.hpp"

#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cerrno>
#include <cstdio>
#include <cstring>
#include <vector>

namespace idroid::experimental::runtime {
namespace {

struct Record {
  std::string nonce;
  uint64_t generation = 0;
  std::string state;
  std::string kernel_sha;
};

constexpr const char* kHeader = "# f18droid-used-nonces-v1";
constexpr size_t kMaxFile = 262144;

bool read_all(const std::string& path, std::string& out) {
  int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
  if (fd < 0) return false;
  out.clear();
  char buf[4096];
  for (;;) {
    ssize_t n = ::read(fd, buf, sizeof buf);
    if (n < 0) { if (errno == EINTR) continue; ::close(fd); return false; }
    if (n == 0) break;
    if (out.size() + static_cast<size_t>(n) > kMaxFile) { ::close(fd); errno = EFBIG; return false; }
    out.append(buf, static_cast<size_t>(n));
  }
  ::close(fd);
  return true;
}

bool valid_nonce(const std::string& s) {
  if (s.size() < 8 || s.size() > 128) return false;
  for (char c : s) {
    if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
          (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == ':'))
      return false;
  }
  return true;
}

bool valid_hex64(const std::string& s) {
  if (s.size() != 64) return false;
  for (char c : s)
    if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
  return true;
}

bool parse_uint64(const std::string& s, uint64_t& out) {
  if (s.empty() || s.size() > 20) return false;
  uint64_t v = 0;
  for (char c : s) {
    if (c < '0' || c > '9') return false;
    uint64_t d = static_cast<uint64_t>(c - '0');
    if (v > (UINT64_MAX - d) / 10) return false;
    v = v * 10 + d;
  }
  if (v == 0) return false;
  out = v;
  return true;
}

bool parse_records(const std::string& text, std::vector<Record>& out, std::string& err) {
  out.clear();
  size_t pos = 0;
  bool first = true;
  while (pos < text.size()) {
    size_t nl = text.find('\n', pos);
    std::string line = nl == std::string::npos ? text.substr(pos) : text.substr(pos, nl - pos);
    pos = nl == std::string::npos ? text.size() : nl + 1;
    if (first) {
      if (line != kHeader) { err = "nonce_store_corrupt"; return false; }
      first = false;
      continue;
    }
    if (line.empty()) continue;
    if (line.back() == '\r') line.pop_back();
    std::vector<std::string> f;
    size_t start = 0;
    for (;;) {
      size_t t = line.find('\t', start);
      f.push_back(t == std::string::npos ? line.substr(start) : line.substr(start, t - start));
      if (t == std::string::npos) break;
      start = t + 1;
    }
    if (f.size() != 4) { err = "nonce_store_corrupt"; return false; }
    if (f[0].rfind("nonce=", 0) != 0 || f[1].rfind("generation=", 0) != 0 ||
        f[2].rfind("state=", 0) != 0 || f[3].rfind("kernel_sha256=", 0) != 0) {
      err = "nonce_store_corrupt"; return false;
    }
    Record r;
    r.nonce = f[0].substr(6);
    if (!valid_nonce(r.nonce) || !parse_uint64(f[1].substr(11), r.generation) ||
        !valid_hex64(f[3].substr(14))) { err = "nonce_store_corrupt"; return false; }
    r.state = f[2].substr(6);
    if (r.state != "reserved" && r.state != "consumed") { err = "nonce_store_corrupt"; return false; }
    r.kernel_sha = f[3].substr(14);
    for (const auto& old : out)
      if (old.nonce == r.nonce) { err = "nonce_store_corrupt"; return false; }
    out.push_back(std::move(r));
  }
  if (first) { err = "nonce_store_corrupt"; return false; }
  return true;
}

bool write_atomic(const std::string& path, const std::vector<Record>& records) {
  std::string text = std::string(kHeader) + "\n";
  for (const auto& r : records) {
    text += "nonce=" + r.nonce + "\tgeneration=" + std::to_string(r.generation) +
            "\tstate=" + r.state + "\tkernel_sha256=" + r.kernel_sha + "\n";
  }
  std::string tmp = path + ".tmp";
  int fd = ::open(tmp.c_str(), O_CREAT | O_TRUNC | O_WRONLY | O_CLOEXEC, 0600);
  if (fd < 0) return false;
  size_t off = 0;
  while (off < text.size()) {
    ssize_t n = ::write(fd, text.data() + off, text.size() - off);
    if (n < 0) { if (errno == EINTR) continue; ::close(fd); ::unlink(tmp.c_str()); return false; }
    off += static_cast<size_t>(n);
  }
  if (::fsync(fd) != 0) { ::close(fd); ::unlink(tmp.c_str()); return false; }
  ::close(fd);
  if (::rename(tmp.c_str(), path.c_str()) != 0) { ::unlink(tmp.c_str()); return false; }
  size_t slash = path.find_last_of('/');
  std::string dir = slash == std::string::npos ? "." : path.substr(0, slash);
  int dfd = ::open(dir.c_str(), O_RDONLY | O_DIRECTORY | O_CLOEXEC);
  if (dfd >= 0) { ::fsync(dfd); ::close(dfd); }
  return true;
}

bool load(const std::string& path, std::vector<Record>& records, std::string& status) {
  std::string text;
  if (!read_all(path, text)) {
    if (errno == ENOENT) status = "nonce_not_reserved";
    else if (errno == EFBIG) status = "nonce_store_corrupt";
    else status = "nonce_store_io";
    return false;
  }
  std::string err;
  if (!parse_records(text, records, err)) { status = err; return false; }
  return true;
}

}  // namespace

bool nonce_is_reserved(const std::string& path, const std::string& nonce,
                       uint64_t generation, const std::string& kernel_sha256,
                       std::string& status) {
  std::vector<Record> records;
  if (!load(path, records, status)) return false;
  for (const auto& r : records) {
    if (r.nonce != nonce) continue;
    if (r.state != "reserved") { status = "replay_detected"; return false; }
    if (r.generation != generation || r.kernel_sha != kernel_sha256) {
      status = "nonce_binding_mismatch";
      return false;
    }
    status = "reserved_ok";
    return true;
  }
  status = "nonce_not_reserved";
  return false;
}

bool consume_reserved_nonce(const std::string& path, const std::string& nonce,
                            uint64_t generation, const std::string& kernel_sha256,
                            std::string& status) {
  std::vector<Record> records;
  if (!load(path, records, status)) return false;
  for (auto& r : records) {
    if (r.nonce != nonce) continue;
    if (r.state != "reserved") { status = "replay_detected"; return false; }
    if (r.generation != generation || r.kernel_sha != kernel_sha256) {
      status = "nonce_binding_mismatch";
      return false;
    }
    r.state = "consumed";
    if (!write_atomic(path, records)) { status = "nonce_store_io"; return false; }
    status = "consumed";
    return true;
  }
  status = "nonce_not_reserved";
  return false;
}

}  // namespace idroid::experimental::runtime