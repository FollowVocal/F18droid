// SPDX-License-Identifier: GPL-3.0-or-later
// Deterministic Host TEST_PATTERN generator and pixel verifier (D2 / D3).
// Fixed format RGBA_8888; stride always specified and verified in bytes.
#pragma once
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define TP_FORMAT_NAME "RGBA_8888"
#define TP_BYTES_PER_PIXEL 4u
#define TP_SOURCE_TYPE "TEST_PATTERN"
#define TP_REAL_DESKTOP 0
#define TP_DEFAULT_WIDTH 1206u
#define TP_DEFAULT_HEIGHT 2652u

// Exact non-overlapping layout geometry (width >= 1152, height >= 900 required):
// - Top cyan border: y in [0, 8), (0,255,255); bottom dark-red border: y in [H-8, H), (128,0,0).
// - Header band: [8,120) slate (24,24,32), binary backing band [120,152) (48,48,60).
// - frame_id: 32 MSB-first bits as 20x20 cells at x = 136 + i*28, y = 128 (white=1, black=0).
// - Four distinct corner localization targets (96x96 at inset 16, inner 24x24 dot at +36):
//     TL (16,16) white bg + red dot; TR (W-112,16) yellow bg + blue dot;
//     BL (16,H-112) cyan bg + black dot; BR (W-112,H-112) magenta bg + yellow dot.
// - Three primary vertical fields: y in [152, H-380): Red (0..W/3), Green (W/3..2W/3), Blue (2W/3..W).
// - Checkerboard band [H-380, H-156): 4 rows of 56x56 cells (last col truncated), top-left black,
//   white when ((x/56) + (y/56)) % 2 == 1.
// - Footer binary backing band [H-156, H-120) (48,48,60):
//   buffer_tag: 32 MSB-first bits as 20x20 cells at x = 136 + i*28, y = H-144.
// - Row padding bytes (y*stride_bytes + width*4 .. (y+1)*stride_bytes) filled with 0xCD sentinel.
typedef struct TestPatternSpec {
  uint32_t width;
  uint32_t height;
  uint32_t stride_bytes;  // ALWAYS in bytes, >= width*4
  uint32_t format;        // AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM (=1); verifier rejects non-1
  uint32_t frame_id;
  uint32_t buffer_tag;
} TestPatternSpec;

void tp_fill_pattern(uint8_t* dst, size_t dst_cap, const TestPatternSpec* spec);
void tp_fill_pattern_ex(uint8_t* dst, size_t dst_cap, const TestPatternSpec* spec, int fill_padding,
                        uint8_t pad_byte);

// Returns 1 on PASS, 0 on FAIL (and writes reason into err if non-NULL, max 255 chars).
// Verifies format tag, byte stride, corner targets, decoded 32-bit frame_id strip, decoded
// 32-bit buffer_tag strip, every checkerboard cell center, and primary RGB region interiors,
// plus padding bytes when strict_padding=1 and stride_bytes > width*4.
int tp_verify_pattern(const uint8_t* src, size_t src_cap, const TestPatternSpec* spec,
                      int strict_padding, char* err, size_t err_cap);

int tp_decode_ids(const uint8_t* src, size_t src_cap, uint32_t stride_bytes, uint32_t height,
                  uint32_t* out_frame_id, uint32_t* out_buffer_tag);

void tp_frame_sha256_logical(const uint8_t* src, size_t src_cap, uint32_t width, uint32_t height,
                            uint32_t stride_bytes, uint8_t out_hex[65]);

#ifdef __cplusplus
}
#endif
