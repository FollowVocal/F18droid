# SPDX-License-Identifier: GPL-3.0-or-later
#
# Verified kernel Swap build configuration (R116.8-C-VIII, adopted from C-VII).
#
# PACE=1 restores the eventless-swap pacing behaviour present in the last
# known-good kernel; PACE=0 reproduces the lock-screen flash regression.
# DIAG=0 compiles out the SwapEnd per-swap diagnostic logging; DIAG=1 keeps it
# in the swap synchronization path.  The verified regression-free pair is:
#
#   SWAP_PACE_EXPERIMENT=1
#   SWAP_DIAG_DETAIL=0
#
# Keep these values in source control so a clean rebuild cannot silently
# inherit different CMakeCache or environment state.

set(IDROID_SWAP_PACE_EXPERIMENT 1)
set(IDROID_SWAP_DIAG_DETAIL 0)

if(NOT IDROID_SWAP_PACE_EXPERIMENT MATCHES "^[01]$")
  message(FATAL_ERROR "IDROID_SWAP_PACE_EXPERIMENT must be 0 or 1")
endif()
if(NOT IDROID_SWAP_DIAG_DETAIL MATCHES "^[01]$")
  message(FATAL_ERROR "IDROID_SWAP_DIAG_DETAIL must be 0 or 1")
endif()
