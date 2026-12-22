// SPDX-License-Identifier: GPL-3.0-or-later
#include "transport.hpp"

namespace idroid::experimental::transport {

bool ExperimentalTransportBoundary::open(const auth::ExperimentalGate& gate,
                                         uint64_t current_generation) {
  ++open_attempts_;
  if (!mock_backend_enabled_) {
    // This build contains no code that opens /dev/idroid-hci*, even if a gate
    // were authorized. Runtime authorization therefore cannot open real H4.
    endpoint_open_ = false;
    stop_reason_ = "hardware_path_not_compiled";
    return false;
  }
  if (!gate.experimental_h4_allowed()) {
    endpoint_open_ = false;
    stop_reason_ = auth::auth_status_name(gate.last_status());
    return false;
  }
  if (gate.authorized_generation() != current_generation) {
    endpoint_open_ = false;
    stop_reason_ = "generation_mismatch";
    return false;
  }
  endpoint_open_ = true;
  stop_reason_.clear();
  return true;
}

void ExperimentalTransportBoundary::shutdown(const char* reason) {
  endpoint_open_ = false;
  stop_reason_ = reason ? reason : "shutdown";
}

}  // namespace idroid::experimental::transport