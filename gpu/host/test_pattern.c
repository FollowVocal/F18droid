// SPDX-License-Identifier: GPL-3.0-or-later
#include "test_pattern.h"

#include <stdarg.h>
#include <stdio.h>
#include <string.h>

// Compact standard SHA-256 (FIPS 180-4) for host-side verification.
typedef struct {
  uint32_t state[8];
  uint64_t bits;
  uint8_t data[64];
  size_t len;
} Sha256Ctx;

static uint32_t rotr32(uint32_t x, unsigned n) { return (x >> n) | (x << (32 - n)); }

static void sha256_block(Sha256Ctx* c, const uint8_t* p) {
  static const uint32_t k[64] = {
      0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
      0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
      0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
      0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
      0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
      0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
      0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
      0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2};
  uint32_t w[64];
  for (int i = 0; i < 16; ++i) {
    w[i] = ((uint32_t)p[i * 4] << 24) | ((uint32_t)p[i * 4 + 1] << 16) | ((uint32_t)p[i * 4 + 2] << 8) |
           (uint32_t)p[i * 4 + 3];
  }
  for (int i = 16; i < 64; ++i) {
    uint32_t s0 = rotr32(w[i - 15], 7) ^ rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
    uint32_t s1 = rotr32(w[i - 2], 17) ^ rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
    w[i] = w[i - 16] + s0 + w[i - 7] + s1;
  }
  uint32_t a = c->state[0], b = c->state[1], cc = c->state[2], d = c->state[3];
  uint32_t e = c->state[4], f = c->state[5], g = c->state[6], h = c->state[7];
  for (int i = 0; i < 64; ++i) {
    uint32_t S1 = rotr32(e, 6) ^ rotr32(e, 11) ^ rotr32(e, 25);
    uint32_t ch = (e & f) ^ ((~e) & g);
    uint32_t t1 = h + S1 + ch + k[i] + w[i];
    uint32_t S0 = rotr32(a, 2) ^ rotr32(a, 13) ^ rotr32(a, 22);
    uint32_t maj = (a & b) ^ (a & cc) ^ (b & cc);
    uint32_t t2 = S0 + maj;
    h = g; g = f; f = e; e = d + t1; d = cc; cc = b; b = a; a = t1 + t2;
  }
  c->state[0] += a; c->state[1] += b; c->state[2] += cc; c->state[3] += d;
  c->state[4] += e; c->state[5] += f; c->state[6] += g; c->state[7] += h;
}

static void sha256_init(Sha256Ctx* c) {
  static const uint32_t iv[8] = {0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
                                 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19};
  memcpy(c->state, iv, sizeof iv);
  c->bits = 0;
  c->len = 0;
}

static void sha256_update(Sha256Ctx* c, const uint8_t* p, size_t n) {
  c->bits += (uint64_t)n * 8u;
  while (n > 0) {
    size_t take = 64 - c->len;
    if (take > n) take = n;
    memcpy(c->data + c->len, p, take);
    c->len += take;
    p += take;
    n -= take;
    if (c->len == 64) {
      sha256_block(c, c->data);
      c->len = 0;
    }
  }
}

static void sha256_final(Sha256Ctx* c, uint8_t out[32]) {
  uint64_t bits = c->bits;
  uint8_t pad = 0x80;
  sha256_update(c, &pad, 1);
  uint8_t zero = 0;
  while (c->len != 56) sha256_update(c, &zero, 1);
  uint8_t lenb[8];
  for (int i = 0; i < 8; ++i) lenb[i] = (uint8_t)(bits >> (56 - i * 8));
  // Append length without adding to bit counter:
  memcpy(c->data + 56, lenb, 8);
  sha256_block(c, c->data);
  c->len = 0;
  for (int i = 0; i < 8; ++i) {
    out[i * 4] = (uint8_t)(c->state[i] >> 24);
    out[i * 4 + 1] = (uint8_t)(c->state[i] >> 16);
    out[i * 4 + 2] = (uint8_t)(c->state[i] >> 8);
    out[i * 4 + 3] = (uint8_t)(c->state[i]);
  }
}

static void put_pixel(uint8_t* dst, uint32_t stride, uint32_t x, uint32_t y, uint8_t r, uint8_t g,
                      uint8_t b, uint8_t a) {
  uint8_t* p = dst + (size_t)y * stride + (size_t)x * 4;
  p[0] = r; p[1] = g; p[2] = b; p[3] = a;
}

static void fill_rect(uint8_t* dst, uint32_t stride, uint32_t x0, uint32_t y0, uint32_t w, uint32_t h,
                      uint8_t r, uint8_t g, uint8_t b, uint8_t a) {
  for (uint32_t y = y0; y < y0 + h; ++y)
    for (uint32_t x = x0; x < x0 + w; ++x) put_pixel(dst, stride, x, y, r, g, b, a);
}

static uint32_t hdr_y(void) { return 128; }
static uint32_t hdr_x(uint32_t i) { return 136 + i * 28; }
static uint32_t ftr_x(uint32_t i) { return 136 + i * 28; }
static uint32_t ftr_y(uint32_t H) { return H - 144; }
static uint32_t chk_top(uint32_t H) { return H - 380; }
static uint32_t chk_cell(void) { return 56; }
static const uint32_t kChkRows = 4;

void tp_fill_pattern_ex(uint8_t* dst, size_t dst_cap, const TestPatternSpec* s, int fill_padding,
                        uint8_t pad_byte) {
  if (!dst || !s || s->width < 1152 || s->height < 900) return;
  if (dst_cap < (size_t)s->stride_bytes * s->height) return;
  if (fill_padding && s->stride_bytes > s->width * 4) {
    for (uint32_t y = 0; y < s->height; ++y) {
      memset(dst + (size_t)y * s->stride_bytes + s->width * 4, pad_byte, s->stride_bytes - s->width * 4);
    }
  }
  const uint32_t W = s->width, H = s->height;
  // Top cyan border and bottom dark-red border (orientation markers).
  fill_rect(dst, s->stride_bytes, 0, 0, W, 8, 0, 255, 255, 255);
  fill_rect(dst, s->stride_bytes, 0, H - 8, W, 8, 128, 0, 0, 255);

  // Header background [8, 152), slate [120, 152) behind binary strip.
  fill_rect(dst, s->stride_bytes, 0, 8, W, 112, 24, 24, 32, 255);
  fill_rect(dst, s->stride_bytes, 0, 120, W, 32, 48, 48, 60, 255);

  // Three vertical primary regions (Red, Green, Blue) in [152, H-380).
  uint32_t third = W / 3;
  fill_rect(dst, s->stride_bytes, 0, 152, third, H - 380 - 152, 255, 0, 0, 255);
  fill_rect(dst, s->stride_bytes, third, 152, third, H - 380 - 152, 0, 255, 0, 255);
  fill_rect(dst, s->stride_bytes, third * 2, 152, W - third * 2, H - 380 - 152, 0, 0, 255, 255);

  // Black-white checkerboard [H-380, H-156): 4 rows of 56x56 squares, top-left black.
  uint32_t ct = chk_top(H);
  for (uint32_t y = 0; y < kChkRows * chk_cell(); y += chk_cell()) {
    for (uint32_t x = 0; x < W; x += chk_cell()) {
      uint32_t w = (W - x < chk_cell()) ? (W - x) : chk_cell();
      int white = ((x / chk_cell() + y / chk_cell()) % 2) == 1;
      fill_rect(dst, s->stride_bytes, x, ct + y, w, chk_cell(), white ? 255 : 0, white ? 255 : 0,
                white ? 255 : 0, 255);
    }
  }

  // Footer slate band [H-156, H-120) for binary buffer_tag strip.
  fill_rect(dst, s->stride_bytes, 0, H - 156, W, 36, 48, 48, 60, 255);

  for (uint32_t i = 0; i < 32; ++i) {
    int bit = (s->frame_id >> (31 - i)) & 1u;
    fill_rect(dst, s->stride_bytes, hdr_x(i), hdr_y(), 20, 20, bit ? 255 : 0, bit ? 255 : 0,
              bit ? 255 : 0, 255);
  }
  for (uint32_t i = 0; i < 32; ++i) {
    int bit = (s->buffer_tag >> (31 - i)) & 1u;
    fill_rect(dst, s->stride_bytes, ftr_x(i), ftr_y(H), 20, 20, bit ? 255 : 0, bit ? 255 : 0,
              bit ? 255 : 0, 255);
  }

  // Four distinct corner localization targets (96x96 at inset 16).
  struct { uint32_t x, y; uint8_t r, g, b, ir, ig, ib; } cm[4] = {
      {16, 16, 255, 255, 255, 255, 0, 0},                        // TL white w/ red dot
      {W - 112, 16, 255, 255, 0, 0, 0, 255},                      // TR yellow w/ blue dot
      {16, H - 112, 0, 255, 255, 0, 0, 0},                        // BL cyan w/ black dot
      {W - 112, H - 112, 255, 0, 255, 255, 255, 0}                 // BR magenta w/ yellow dot
  };
  for (int i = 0; i < 4; ++i) {
    fill_rect(dst, s->stride_bytes, cm[i].x, cm[i].y, 96, 96, cm[i].r, cm[i].g, cm[i].b, 255);
    fill_rect(dst, s->stride_bytes, cm[i].x + 36, cm[i].y + 36, 24, 24, cm[i].ir, cm[i].ig, cm[i].ib, 255);
  }
}

void tp_fill_pattern(uint8_t* dst, size_t dst_cap, const TestPatternSpec* s) {
  tp_fill_pattern_ex(dst, dst_cap, s, 1, 0xCD);
}

static void errf(char* err, size_t cap, const char* fmt, ...) {
  if (!err || cap == 0) return;
  va_list ap;
  va_start(ap, fmt);
  vsnprintf(err, cap, fmt, ap);
  va_end(ap);
}

static int pixel_is(const uint8_t* src, uint32_t stride, uint32_t x, uint32_t y, uint8_t r, uint8_t g,
                    uint8_t b, uint8_t a) {
  const uint8_t* p = src + (size_t)y * stride + (size_t)x * 4;
  return p[0] == r && p[1] == g && p[2] == b && p[3] == a;
}

int tp_verify_pattern(const uint8_t* src, size_t src_cap, const TestPatternSpec* s,
                      int strict_padding, char* err, size_t err_cap) {
  if (err && err_cap) err[0] = '\0';
  if (!src || !s) { errf(err, err_cap, "null input"); return 0; }
  if (s->width < 1152 || s->height < 900) { errf(err, err_cap, "dimensions below minimum layout 1152x900"); return 0; }
  if (s->format != 1u) {
    errf(err, err_cap, "unsupported format id %u (expected RGBA_8888 format id 1)", s->format);
    return 0;
  }
  if (s->stride_bytes < s->width * TP_BYTES_PER_PIXEL) {
    errf(err, err_cap, "stride_bytes %u smaller than width*4 (%u)", s->stride_bytes, s->width * TP_BYTES_PER_PIXEL);
    return 0;
  }
  if (src_cap < (size_t)s->stride_bytes * s->height) {
    errf(err, err_cap, "buffer cap %zu smaller than stride_bytes*height (%zu)", src_cap,
         (size_t)s->stride_bytes * s->height);
    return 0;
  }
  const uint32_t W = s->width, H = s->height;
  uint32_t third = W / 3;
  uint32_t rb = H - 380;  // bottom of RGB region
  uint32_t ys[3] = {200, 600, rb - 24};
  for (int yi = 0; yi < 3; ++yi) {
    for (int t = 0; t < 3; ++t) {
      uint32_t x0 = (uint32_t)t * third;
      uint32_t tw = (t == 2) ? (W - third * 2) : third;
      uint32_t x = x0 + (yi == 1 ? tw / 2 : tw / 3);
      uint32_t y = ys[yi];
      uint8_t er = (t == 0) ? 255 : 0, eg = (t == 1) ? 255 : 0, eb = (t == 2) ? 255 : 0;
      if (!pixel_is(src, s->stride_bytes, x, y, er, eg, eb, 255)) {
        const uint8_t* p = src + (size_t)y * s->stride_bytes + (size_t)x * 4;
        errf(err, err_cap, "RGB primary field mismatch at (%u,%u): got (%u,%u,%u,%u) want (%u,%u,%u,255)",
             x, y, p[0], p[1], p[2], p[3], er, eg, eb);
        return 0;
      }
    }
  }

  struct { uint32_t x, y; uint8_t r, g, b, ir, ig, ib; } cm[4] = {
      {16, 16, 255, 255, 255, 255, 0, 0},
      {W - 112, 16, 255, 255, 0, 0, 0, 255},
      {16, H - 112, 0, 255, 255, 0, 0, 0},
      {W - 112, H - 112, 255, 0, 255, 255, 255, 0}};
  for (int i = 0; i < 4; ++i) {
    if (!pixel_is(src, s->stride_bytes, cm[i].x + 16, cm[i].y + 16, cm[i].r, cm[i].g, cm[i].b, 255) ||
        !pixel_is(src, s->stride_bytes, cm[i].x + 48, cm[i].y + 48, cm[i].ir, cm[i].ig, cm[i].ib, 255)) {
      errf(err, err_cap, "corner marker %d mismatch (possible rotation/flip/orientation corruption)", i);
      return 0;
    }
  }

  uint32_t dec_frame = 0, dec_tag = 0;
  for (uint32_t i = 0; i < 32; ++i) {
    const uint8_t* p = src + (size_t)hdr_y() * s->stride_bytes + (size_t)(hdr_x(i) + 4) * 4;
    const uint8_t* q = src + (size_t)ftr_y(H) * s->stride_bytes + (size_t)(ftr_x(i) + 4) * 4;
    int b1 = (p[0] == 255 && p[1] == 255 && p[2] == 255) ? 1 : (p[0] == 0 && p[1] == 0 && p[2] == 0 ? 0 : -1);
    int b2 = (q[0] == 255 && q[1] == 255 && q[2] == 255) ? 1 : (q[0] == 0 && q[1] == 0 && q[2] == 0 ? 0 : -1);
    if (b1 < 0 || b2 < 0) { errf(err, err_cap, "binary id cell %u not clean black/white", i); return 0; }
    dec_frame = (dec_frame << 1) | (uint32_t)b1;
    dec_tag = (dec_tag << 1) | (uint32_t)b2;
  }
  if (dec_frame != s->frame_id) { errf(err, err_cap, "decoded frame_id %u != expected %u", dec_frame, s->frame_id); return 0; }
  if (dec_tag != s->buffer_tag) { errf(err, err_cap, "decoded buffer_tag 0x%08x != expected 0x%08x", dec_tag, s->buffer_tag); return 0; }

  // Borders.
  if (!pixel_is(src, s->stride_bytes, W / 2, 2, 0, 255, 255, 255) ||
      !pixel_is(src, s->stride_bytes, W / 2, H - 3, 128, 0, 0, 255)) {
    errf(err, err_cap, "top/bottom orientation border mismatch");
    return 0;
  }

  uint32_t ct = chk_top(H);
  uint32_t cs = chk_cell();
  uint32_t cols = W / cs;
  for (uint32_t gy = 0; gy < kChkRows; ++gy) {
    for (uint32_t gx = 0; gx < cols; ++gx) {
      uint32_t x = gx * cs + cs / 2, y = ct + gy * cs + cs / 2;
      int white = ((gx + gy) % 2) == 1;
      uint8_t v = white ? 255 : 0;
      if (!pixel_is(src, s->stride_bytes, x, y, v, v, v, 255)) {
        errf(err, err_cap, "checkerboard mismatch at cell (%u,%u) pixel (%u,%u)", gx, gy, x, y);
        return 0;
      }
    }
  }

  if (strict_padding && s->stride_bytes > W * 4) {
    for (uint32_t y = 0; y < H; y += 13) {
      const uint8_t* pad = src + (size_t)y * s->stride_bytes + W * 4;
      size_t plen = s->stride_bytes - W * 4;
      for (size_t j = 0; j < plen; ++j) {
        if (pad[j] != 0xCD) {
          errf(err, err_cap, "row %u padding byte %zu corrupted (0x%02x != 0xCD): row stride misread", y, j, pad[j]);
          return 0;
        }
      }
    }
  }
  return 1;
}


int tp_decode_ids(const uint8_t* src, size_t src_cap, uint32_t stride_bytes, uint32_t height,
                  uint32_t* out_frame_id, uint32_t* out_buffer_tag) {
  if (!src || !out_frame_id || !out_buffer_tag) return 0;
  if (height < 900 || src_cap < (size_t)stride_bytes * height) return 0;
  uint32_t f = 0, t = 0;
  for (uint32_t i = 0; i < 32; ++i) {
    uint32_t hx = 136 + i * 28;
    const uint8_t* p = src + (size_t)128 * stride_bytes + (size_t)(hx + 4) * 4;
    const uint8_t* q = src + (size_t)(height - 144) * stride_bytes + (size_t)(136 + i * 28 + 4) * 4;
    int b1 = (p[0] == 255 && p[1] == 255 && p[2] == 255) ? 1 : (p[0] == 0 && p[1] == 0 && p[2] == 0 ? 0 : -1);
    int b2 = (q[0] == 255 && q[1] == 255 && q[2] == 255) ? 1 : (q[0] == 0 && q[1] == 0 && q[2] == 0 ? 0 : -1);
    if (b1 < 0 || b2 < 0) return 0;
    f = (f << 1) | (uint32_t)b1;
    t = (t << 1) | (uint32_t)b2;
  }
  *out_frame_id = f;
  *out_buffer_tag = t;
  return 1;
}

void tp_frame_sha256_logical(const uint8_t* src, size_t src_cap, uint32_t width, uint32_t height,
                            uint32_t stride_bytes, uint8_t out_hex[65]) {
  static const char* hexd = "0123456789abcdef";
  out_hex[0] = '\0';
  if (!src || src_cap < (size_t)stride_bytes * height || stride_bytes < width * 4) return;
  Sha256Ctx c;
  sha256_init(&c);
  for (uint32_t y = 0; y < height; ++y) {
    sha256_update(&c, src + (size_t)y * stride_bytes, (size_t)width * 4);
  }
  uint8_t dig[32];
  sha256_final(&c, dig);
  for (int i = 0; i < 32; ++i) {
    out_hex[i * 2] = hexd[dig[i] >> 4];
    out_hex[i * 2 + 1] = hexd[dig[i] & 0xf];
  }
  out_hex[64] = '\0';
}
