// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4 H4 transport boundary. No real hardware open path is compiled.
#pragma once
#include <cstdint>
#include <string>

#include "authorization.hpp"

namespace idroid::experimental::transport {

class ExperimentalTransportBoundary {
 public:
  // Runtime always uses false. Tests may pass true to exercise the state
  // machine with an in-memory mock; no file descriptor is ever opened.
  explicit ExperimentalTransportBoundary(bool mock_backend_enabled = false)
      : mock_backend_enabled_(mock_backend_enabled) {}

  bool open(const auth::ExperimentalGate& gate, uint64_t current_generation);
  void shutdown(const char* reason);
  bool endpoint_open() const { return endpoint_open_; }
  bool hardware_path_compiled() const { return false; }
  bool retry_allowed() const { return false; }
  int retry_count() const { return 0; }
  uint32_t open_attempts() const { return open_attempts_; }
  const std::string& stop_reason() const { return stop_reason_; }

 private:
  bool mock_backend_enabled_ = false;
  bool endpoint_open_ = false;
  uint32_t open_attempts_ = 0;
  std::string stop_reason_ = "default_closed";
};

}  // namespace idroid::experimental::transport