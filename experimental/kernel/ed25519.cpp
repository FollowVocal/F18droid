// SPDX-License-Identifier: GPL-3.0-or-later
#include "ed25519.hpp"

#include <cstring>

#include "sha512.hpp"

namespace idroid::experimental::crypto {
namespace {

using u128 = unsigned __int128;
constexpr uint64_t kMask = (1ULL << 51) - 1;

struct Fe {
  uint64_t v[5] = {0, 0, 0, 0, 0};
};

inline Fe fe_zero() { return Fe{}; }
inline Fe fe_one() {
  Fe r;
  r.v[0] = 1;
  return r;
}

void fe_carry(Fe& a) {
  u128 carry = 0;
  for (int i = 0; i < 5; ++i) {
    u128 t = static_cast<u128>(a.v[i]) + carry;
    a.v[i] = static_cast<uint64_t>(t) & kMask;
    carry = t >> 51;
  }
  int guard = 0;
  while (carry && guard++ < 8) {
    u128 t = static_cast<u128>(a.v[0]) + carry * 19;
    a.v[0] = static_cast<uint64_t>(t) & kMask;
    carry = t >> 51;
    for (int i = 1; i < 5 && carry; ++i) {
      u128 x = static_cast<u128>(a.v[i]) + carry;
      a.v[i] = static_cast<uint64_t>(x) & kMask;
      carry = x >> 51;
    }
  }
}

Fe fe_add(const Fe& a, const Fe& b) {
  Fe r;
  for (int i = 0; i < 5; ++i) r.v[i] = a.v[i] + b.v[i];
  fe_carry(r);
  return r;
}

Fe fe_sub(const Fe& a, const Fe& b) {
  // p = 2^255 - 19; add 2p before subtracting to avoid negative limbs.
  static constexpr uint64_t p0 = kMask - 18;
  const uint64_t two_p[5] = {2 * p0, 2 * kMask, 2 * kMask, 2 * kMask, 2 * kMask};
  Fe r;
  for (int i = 0; i < 5; ++i) {
    u128 t = static_cast<u128>(a.v[i]) + two_p[i] - b.v[i];
    r.v[i] = static_cast<uint64_t>(t);
  }
  fe_carry(r);
  return r;
}

Fe fe_neg(const Fe& a) { return fe_sub(fe_zero(), a); }

Fe fe_mul(const Fe& a, const Fe& b) {
  u128 t[9] = {0, 0, 0, 0, 0, 0, 0, 0, 0};
  for (int i = 0; i < 5; ++i)
    for (int j = 0; j < 5; ++j) t[i + j] += static_cast<u128>(a.v[i]) * b.v[j];
  for (int i = 8; i >= 5; --i) t[i - 5] += 19 * t[i];
  u128 carry = 0;
  for (int i = 0; i < 5; ++i) {
    t[i] += carry;
    carry = t[i] >> 51;
    t[i] &= kMask;
  }
  Fe r;
  while (carry) {
    t[0] += carry * 19;
    carry = 0;
    for (int i = 0; i < 5; ++i) {
      t[i] += carry;
      carry = t[i] >> 51;
      t[i] &= kMask;
    }
  }
  for (int i = 0; i < 5; ++i) r.v[i] = static_cast<uint64_t>(t[i]);
  return r;
}

Fe fe_sq(const Fe& a) { return fe_mul(a, a); }

Fe fe_pow_bits(Fe base, const uint8_t exp[32]) {
  Fe r = fe_one();
  for (int bit = 255; bit >= 0; --bit) {
    r = fe_sq(r);
    if ((exp[bit >> 3] >> (bit & 7)) & 1) r = fe_mul(r, base);
  }
  return r;
}

Fe fe_inv(const Fe& a) {
  // p - 2 = 2^255 - 21 = 0x7fff...ffeb.
  uint8_t exp[32];
  memset(exp, 0xff, sizeof exp);
  exp[0] = 0xeb;
  exp[31] = 0x7f;
  return fe_pow_bits(a, exp);
}

Fe fe_pow_252_minus_3(const Fe& a) {
  // (p - 5) / 8 = 2^252 - 3 = 0x0fff...fffd.
  uint8_t exp[32];
  memset(exp, 0xff, sizeof exp);
  exp[0] = 0xfd;
  exp[31] = 0x0f;
  return fe_pow_bits(a, exp);
}

Fe fe_from_u64(uint64_t x) {
  Fe r;
  r.v[0] = x & kMask;
  r.v[1] = x >> 51;
  return r;
}

void fe_to_bytes(const Fe& in, uint8_t out[32]) {
  Fe r = in;
  fe_carry(r);
  // canonical reduction: subtract p if r >= p.
  const uint64_t p[5] = {kMask - 18, kMask, kMask, kMask, kMask};
  auto ge_p = [&]() {
    for (int i = 4; i >= 0; --i) {
      if (r.v[i] != p[i]) return r.v[i] > p[i];
    }
    return true;
  };
  if (ge_p()) {
    u128 borrow = 0;
    for (int i = 0; i < 5; ++i) {
      u128 sub = static_cast<u128>(p[i]) + borrow;
      if (static_cast<u128>(r.v[i]) >= sub) {
        r.v[i] = static_cast<uint64_t>(static_cast<u128>(r.v[i]) - sub);
        borrow = 0;
      } else {
        r.v[i] = static_cast<uint64_t>((static_cast<u128>(1) << 64) + r.v[i] - sub);
        borrow = 1;
      }
    }
  }
  memset(out, 0, 32);
  for (int i = 0; i < 32; ++i) {
    int bit = i * 8;
    int limb = bit / 51;
    int off = bit % 51;
    uint64_t val = r.v[limb] >> off;
    if (off > 43 && limb < 4) val |= r.v[limb + 1] << (51 - off);
    out[i] = static_cast<uint8_t>(val & 0xff);
  }
  out[31] &= 0x7f;
}

bool fe_from_bytes_noncanonical(Fe& r, const uint8_t in[32]) {
  Fe x;
  for (int bit = 0; bit < 255; ++bit) {
    if ((in[bit >> 3] >> (bit & 7)) & 1) x.v[bit / 51] |= 1ULL << (bit % 51);
  }
  uint8_t canon[32];
  fe_to_bytes(x, canon);
  uint8_t masked[32];
  memcpy(masked, in, 32);
  masked[31] &= 0x7f;
  if (memcmp(canon, masked, 32) != 0) return false;
  r = x;
  return true;
}

bool fe_eq(const Fe& a, const Fe& b) {
  uint8_t x[32], y[32];
  fe_to_bytes(a, x);
  fe_to_bytes(b, y);
  return memcmp(x, y, 32) == 0;
}

bool fe_is_zero(const Fe& a) {
  uint8_t b[32];
  fe_to_bytes(a, b);
  for (uint8_t x : b)
    if (x) return false;
  return true;
}

struct Point {
  Fe X, Y, Z, T;
};

Point point_identity() {
  Point p;
  p.X = fe_zero();
  p.Y = fe_one();
  p.Z = fe_one();
  p.T = fe_zero();
  return p;
}

bool point_is_identity(const Point& p) {
  return fe_is_zero(p.X) && fe_eq(p.Y, p.Z);
}

Point point_add(const Point& P, const Point& Q) {
  // Complete twisted Edwards addition for a = -1.
  Fe A = fe_mul(fe_sub(P.Y, P.X), fe_sub(Q.Y, Q.X));
  Fe B = fe_mul(fe_add(P.Y, P.X), fe_add(Q.Y, Q.X));
  // C = T1*T2*2d, with d = -121665/121666 decoded once.
  static const Fe D = [] {
    Fe num = fe_from_u64(121665);
    Fe den = fe_inv(fe_from_u64(121666));
    Fe d = fe_mul(num, den);
    return fe_neg(d);
  }();
  Fe C2 = fe_mul(fe_mul(P.T, Q.T), fe_add(D, D));
  Fe DD = fe_mul(fe_add(P.Z, P.Z), Q.Z);
  Fe E = fe_sub(B, A);
  Fe F = fe_sub(DD, C2);
  Fe G = fe_add(DD, C2);
  Fe H = fe_add(B, A);
  Point R;
  R.X = fe_mul(E, F);
  R.Y = fe_mul(G, H);
  R.T = fe_mul(E, H);
  R.Z = fe_mul(F, G);
  return R;
}

Point point_double(const Point& P) { return point_add(P, P); }

Point point_scalar_mul(const uint8_t scalar[32], const Point& P) {
  Point R = point_identity();
  for (int bit = 255; bit >= 0; --bit) {
    R = point_double(R);
    if ((scalar[bit >> 3] >> (bit & 7)) & 1) R = point_add(R, P);
  }
  return R;
}

bool point_decode_with(Point& P, const uint8_t in[32], const Fe& D, const Fe& sqrt_m1) {
  uint8_t yb[32];
  memcpy(yb, in, 32);
  int sign = (yb[31] >> 7) & 1;
  yb[31] &= 0x7f;
  Fe y;
  if (!fe_from_bytes_noncanonical(y, yb)) return false;
  Fe y2 = fe_sq(y);
  Fe u = fe_sub(y2, fe_one());
  Fe v = fe_add(fe_mul(D, y2), fe_one());
  Fe v2 = fe_sq(v);
  Fe v3 = fe_mul(v2, v);
  Fe v4 = fe_sq(v2);
  Fe v7 = fe_mul(v4, v3);
  Fe uv3 = fe_mul(u, v3);
  Fe uv7 = fe_mul(u, v7);
  Fe x = fe_mul(uv3, fe_pow_252_minus_3(uv7));
  Fe vx2 = fe_mul(v, fe_sq(x));
  if (fe_eq(vx2, u)) {
    // ok
  } else if (fe_eq(vx2, fe_neg(u))) {
    x = fe_mul(x, sqrt_m1);
  } else {
    return false;
  }
  uint8_t xb[32];
  fe_to_bytes(x, xb);
  if ((xb[0] & 1) != sign) {
    if (fe_is_zero(x)) return false;
    x = fe_neg(x);
  }
  P.X = x;
  P.Y = y;
  P.Z = fe_one();
  P.T = fe_mul(x, y);
  return true;
}

struct Constants {
  Fe D;
  Fe SqrtM1;
  Point Base;
  bool base_ok;
  Constants() {
    Fe num = fe_from_u64(121665);
    Fe den = fe_inv(fe_from_u64(121666));
    D = fe_neg(fe_mul(num, den));
    // sqrt(-1) = 2^((p-1)/4), (p-1)/4 = 2^253 - 5.
    uint8_t exp[32];
    memset(exp, 0xff, sizeof exp);
    exp[0] = 0xfb;
    exp[31] = 0x1f;
    SqrtM1 = fe_pow_bits(fe_from_u64(2), exp);
    uint8_t base[32];
    memset(base, 0x66, sizeof base);
    base[0] = 0x58;
    base_ok = point_decode_with(Base, base, D, SqrtM1);
  }
};

const Constants& constants() {
  static const Constants c;
  return c;
}

bool point_encode(const Point& P, uint8_t out[32]) {
  if (fe_is_zero(P.Z)) return false;
  Fe zi = fe_inv(P.Z);
  Fe x = fe_mul(P.X, zi);
  Fe y = fe_mul(P.Y, zi);
  uint8_t xb[32], yb[32];
  fe_to_bytes(x, xb);
  fe_to_bytes(y, yb);
  memcpy(out, yb, 32);
  out[31] |= static_cast<uint8_t>((xb[0] & 1) << 7);
  return true;
}

bool point_eq(const Point& A, const Point& B) {
  uint8_t a[32], b[32];
  if (!point_encode(A, a) || !point_encode(B, b)) return false;
  return memcmp(a, b, 32) == 0;
}

// Group order L = 2^252 + 27742317777372353535851937790883648493.
constexpr uint8_t kL[32] = {
    0xed, 0xd3, 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58,
    0xd6, 0x9c, 0xf7, 0xa2, 0xde, 0xf9, 0xde, 0x14,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10};

void load_u64(const uint8_t* b, uint64_t out[4]) {
  for (int i = 0; i < 4; ++i) {
    uint64_t x = 0;
    for (int j = 7; j >= 0; --j) x = (x << 8) | b[i * 8 + j];
    out[i] = x;
  }
}

bool scalar_lt_L(const uint8_t s[32]) {
  for (int i = 31; i >= 0; --i) {
    if (s[i] != kL[i]) return s[i] < kL[i];
  }
  return false;
}

void scalar_reduce(uint8_t out[32], const uint8_t hash[64]) {
  uint64_t l[4];
  load_u64(kL, l);
  uint64_t r[5] = {0, 0, 0, 0, 0};
  for (int idx = 63; idx >= 0; --idx) {
    uint64_t t[5] = {0, 0, 0, 0, 0};
    uint64_t carry = hash[idx];
    for (int i = 0; i < 4; ++i) {
      u128 x = static_cast<u128>(r[i]) * 256 + carry;
      t[i] = static_cast<uint64_t>(x);
      carry = static_cast<uint64_t>(x >> 64);
    }
    t[4] = carry;
    for (;;) {
      int cmp = 0;
      for (int i = 4; i >= 0; --i) {
        uint64_t bv = i == 4 ? 0 : l[i];
        if (t[i] != bv) {
          cmp = t[i] > bv ? 1 : -1;
          break;
        }
      }
      if (cmp < 0) break;
      u128 borrow = 0;
      for (int i = 0; i < 4; ++i) {
        u128 sub = static_cast<u128>(l[i]) + borrow;
        if (static_cast<u128>(t[i]) >= sub) {
          t[i] = static_cast<uint64_t>(static_cast<u128>(t[i]) - sub);
          borrow = 0;
        } else {
          t[i] = static_cast<uint64_t>((static_cast<u128>(1) << 64) + t[i] - sub);
          borrow = 1;
        }
      }
      t[4] -= static_cast<uint64_t>(borrow);
    }
    for (int i = 0; i < 5; ++i) r[i] = t[i];
  }
  for (int i = 0; i < 4; ++i)
    for (int j = 0; j < 8; ++j) out[i * 8 + j] = static_cast<uint8_t>(r[i] >> (j * 8));
}

bool has_small_order(const Point& P) {
  Point Q = point_double(point_double(point_double(P)));
  return point_is_identity(Q);
}

}  // namespace

bool ed25519_verify(const uint8_t public_key[32], const uint8_t* message,
                    size_t message_len, const uint8_t signature[64]) {
  const Constants& c = constants();
  if (!c.base_ok) return false;
  Point A, R;
  if (!point_decode_with(A, public_key, c.D, c.SqrtM1)) return false;
  if (!point_decode_with(R, signature, c.D, c.SqrtM1)) return false;
  if (has_small_order(A) || has_small_order(R)) return false;
  if (!scalar_lt_L(signature + 32)) return false;

  // k = SHA-512(R || A || M) mod L
  const size_t total = 64 + message_len;
  uint8_t stack_buf[512];
  std::array<uint8_t, 64> hash;
  // Token payloads are small, but handle arbitrary input without exceptions.
  if (total <= sizeof stack_buf) {
    memcpy(stack_buf, signature, 32);
    memcpy(stack_buf + 32, public_key, 32);
    if (message_len) memcpy(stack_buf + 64, message, message_len);
    hash = sha512(stack_buf, total);
  } else {
    // The experimental token canonical payload is bounded well below this
    // limit by the parser; reject oversized inputs rather than allocate.
    return false;
  }
  uint8_t k[32];
  scalar_reduce(k, hash.data());

  Point lhs = point_scalar_mul(signature + 32, c.Base);
  Point rhs = point_add(R, point_scalar_mul(k, A));
  return point_eq(lhs, rhs);
}

}  // namespace idroid::experimental::crypto