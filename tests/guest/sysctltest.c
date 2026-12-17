// SPDX-License-Identifier: GPL-3.0-or-later
// kern.grade_cputype in-guest test (R25): runs under the rebuilt ikernel and checks the
// real sysctl dispatch through libc's sysctlbyname/sysctlnametomib/sysctl wrappers.
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/sysctl.h>
#include <sys/types.h>
#include <unistd.h>

static int npass, nfail;
static void check(const char* what, int ok, const char* detail) {
  if (ok) { ++npass; printf("PASS %s\n", what); }
  else { ++nfail; printf("FAIL %s%s%s\n", what, detail && *detail ? " :: " : "", detail ? detail : ""); }
}

static int gb(const char* tag, uint32_t ct, uint32_t cs, int want) {
  uint32_t tuple[2] = {ct, cs};
  int32_t grade = -12345;
  size_t len = sizeof grade;
  errno = 0;
  int r = sysctlbyname("kern.grade_cputype", &grade, &len, tuple, sizeof tuple);
  int ok = (r == 0 && len == 4 && grade == want);
  char d[160];
  snprintf(d, sizeof d, "r=%d errno=%d grade=%d len=%zu (want %d)", r, errno, grade, len, want);
  check(tag, ok, d);
  return r;
}

int main(void) {
  printf("sysctltest: uid=%d pid=%d\n", getuid(), getpid());
  // 1. grade table (XNU ml_grade_binary, arm64 CPU_SUBTYPE_ARM64E host; iOS max preferred v0)
  gb("arm64e ABI v0 (Setup) = 12", 0x0100000c, 0x80000002, 12);
  gb("arm64e ABI v1 = 11", 0x0100000c, 0x81000002, 11);
  gb("arm64e ABI v2 = 11", 0x0100000c, 0x82000002, 11);
  gb("arm64e ABI v15 = 11", 0x0100000c, 0x8f000002, 11);
  gb("unversioned arm64e = 0", 0x0100000c, 0x00000002, 0);
  gb("arm64 ALL = 9", 0x0100000c, 0x00000000, 9);
  gb("arm64 ALL + feature bits = 9", 0x0100000c, 0x80000000, 9);
  gb("arm64 V8 = 10", 0x0100000c, 0x00000001, 10);
  gb("arm64 V8 + feature bits = 10", 0x0100000c, 0x80000001, 10);
  gb("unknown ARM64 subtype 3 = 0", 0x0100000c, 0x00000003, 0);
  gb("ARM32 armv7 = 0", 0x0000000c, 0x00000009, 0);
  gb("ARM64_32 = 0", 0x0200000c, 0x00000000, 0);
  gb("x86_64 = 0", 0x01000007, 0x00000003, 0);
  gb("zero tuple = 0", 0x00000000, 0x00000000, 0);
  // 2. input lengths: 8/9/16 accepted (first 8 read), 4/7 EINVAL, NULL newp or newlen 0 = no input (grade 0)
  {
    uint32_t t[4] = {0x0100000c, 0x80000002, 0xdeadbeef, 0x0badf00d};
    struct { size_t nl; int want_r; int want_err; int want_grade; const char* tag; } in[] = {
      {9,  0, 0, 12, "newlen 9 accepted"},
      {16, 0, 0, 12, "newlen 16 accepted"},
      {4, -1, EINVAL, 0, "newlen 4 EINVAL"},
      {7, -1, EINVAL, 0, "newlen 7 EINVAL"},
      {0,  0, 0, 0,  "newlen 0 -> no input"},
    };
    for (size_t i = 0; i < sizeof in / sizeof in[0]; ++i) {
      int32_t g = -12345; size_t l = 4; errno = 0;
      int r = sysctlbyname("kern.grade_cputype", &g, &l, t, in[i].nl);
      char d[160];
      snprintf(d, sizeof d, "r=%d errno=%d grade=%d", r, errno, g);
      int ok = (r == in[i].want_r) && (in[i].want_r == 0 ? (g == in[i].want_grade && l == 4) : (errno == in[i].want_err));
      check(in[i].tag, ok, d);
    }
    // NULL newp with newlen 8: SYSCTL_IN returns at once -> no input, grade 0
    int32_t g = -12345; size_t l = 4; errno = 0;
    int r = sysctlbyname("kern.grade_cputype", &g, &l, NULL, 8);
    char d[160]; snprintf(d, sizeof d, "r=%d errno=%d grade=%d", r, errno, g);
    check("newp NULL newlen 8 -> no input, grade 0", r == 0 && g == 0 && l == 4, d);
  }
  // 3. output capacities 0/1/3 (ENOMEM, len 0, buffer untouched) and 4/8 (grade 12, len 4, no overrun)
  {
    uint32_t t[2] = {0x0100000c, 0x80000002};
    struct { size_t cap; int want_r; int want_err; size_t want_len; int want_grade; const char* tag; } oc[] = {
      {0, -1, ENOMEM, 0, 0, "cap 0 -> ENOMEM, len 0"},
      {1, -1, ENOMEM, 0, 0, "cap 1 -> ENOMEM, len 0"},
      {3, -1, ENOMEM, 0, 0, "cap 3 -> ENOMEM, len 0"},
      {4, 0, 0, 4, 12, "cap 4 -> grade 12, len 4"},
      {8, 0, 0, 4, 12, "cap 8 -> grade 12, len 4"},
    };
    for (size_t i = 0; i < sizeof oc / sizeof oc[0]; ++i) {
      struct { uint32_t g1; int32_t grade; uint32_t g2; uint32_t pad; } out = {0xA5A5A5A5u, -12345, 0x5A5A5A5Au, 0xDEADBEEFu};
      size_t l = oc[i].cap; errno = 0;
      int r = sysctlbyname("kern.grade_cputype", &out.grade, &l, t, sizeof t);
      char d[200];
      snprintf(d, sizeof d, "r=%d errno=%d len=%zu grade=%d g1=%#x g2=%#x pad=%#x", r, errno, l, out.grade, out.g1, out.g2, out.pad);
      int ok = (out.g1 == 0xA5A5A5A5u && out.pad == 0xDEADBEEFu);
      if (oc[i].want_r == 0) ok = ok && r == 0 && l == 4 && out.grade == 12 && out.g2 == 0x5A5A5A5Au;
      else ok = ok && r == -1 && errno == ENOMEM && l == 0 && out.grade == -12345 && out.g2 == 0x5A5A5A5Au;
      check(oc[i].tag, ok, d);
    }
    // size-only query (oldp NULL, oldlenp non-NULL)
    size_t l = 0; errno = 0;
    int r = sysctlbyname("kern.grade_cputype", NULL, &l, t, sizeof t);
    char d[120]; snprintf(d, sizeof d, "r=%d errno=%d len=%zu", r, errno, l);
    check("size query: oldp NULL -> len 4", r == 0 && l == 4, d);
    // oldp set, oldlenp NULL: the request's oldlen is 0 -> ENOMEM (XNU sysctl_old_user)
    int32_t g = -12345; errno = 0;
    r = sysctlbyname("kern.grade_cputype", &g, NULL, t, sizeof t);
    snprintf(d, sizeof d, "r=%d errno=%d grade=%d", r, errno, g);
    check("oldlenp NULL -> ENOMEM", r == -1 && errno == ENOMEM && g == -12345, d);
  }
  // 4. invalid pointers -> EFAULT
  {
    uint32_t t[2] = {0x0100000c, 0x80000002}; int32_t g = -12345; size_t l = 4; errno = 0;
    int r = sysctlbyname("kern.grade_cputype", (void*)0x10, &l, t, sizeof t);
    check("unmapped oldp -> EFAULT", r == -1 && errno == EFAULT, "errno");
    errno = 0; l = 4;
    r = sysctlbyname("kern.grade_cputype", &g, &l, (void*)0x10, sizeof t);
    check("unmapped newp -> EFAULT", r == -1 && errno == EFAULT, "errno");
    errno = 0; l = 4;
    r = sysctlbyname("kern.grade_cputype", &g, (size_t*)0x10, t, sizeof t);
    check("unmapped oldlenp -> EFAULT", r == -1 && errno == EFAULT, "errno2");
  }
  // 5. name2oid -> sysctl(OID) gives the same answer as sysctlbyname, and OID isn't a dyn value
  {
    uint32_t t[2] = {0x0100000c, 0x80000002};
    int mib[4] = {-1, -1, -1, -1}; size_t miblen = 4; errno = 0;
    int r = sysctlnametomib("kern.grade_cputype", mib, &miblen);
    char d[200]; snprintf(d, sizeof d, "r=%d errno=%d miblen=%zu mib[0]=%#x", r, errno, miblen, (unsigned)mib[0]);
    check("sysctlnametomib succeeds", r == 0 && miblen >= 1 && mib[0] > 0, d);
    printf("INFO sysctlnametomib(kern.grade_cputype) -> miblen=%zu mib[0]=%#x\n", miblen, (unsigned)mib[0]);
    int32_t g = -12345; size_t l = 4; errno = 0;
    r = (miblen >= 1) ? sysctl(mib, (u_int)miblen, &g, &l, t, sizeof t) : -1;
    snprintf(d, sizeof d, "r=%d errno=%d grade=%d len=%zu", r, errno, g, l);
    check("name2oid->sysctl route gives grade 12", r == 0 && g == 12 && l == 4, d);
    // a different OID (hw.cputype) still answers normally, and a bad name is ENOENT
    int32_t hw = -1; size_t hl = 4;
    r = sysctlbyname("hw.cputype", &hw, &hl, NULL, 0);
    snprintf(d, sizeof d, "r=%d hw=%#x", r, (unsigned)hw);
    check("hw.cputype unaffected", r == 0 && hw == 0x0100000c, d);
    errno = 0;
    r = sysctlbyname("kern.grade_cputype2", &hw, &hl, NULL, 0);  // read: unknown -> ENOENT (a write would be kept as a dyn value, iDroid's convention)
    check("similar name is not grade_cputype", r == -1 && errno == ENOENT, "ENOENT");
    errno = 0;
    r = sysctlbyname("sysctl.proc_cputype", &hw, &hl, NULL, 0);
    snprintf(d, sizeof d, "r=%d errno=%d hw=%#x", r, errno, (unsigned)hw);
    check("sysctl.proc_cputype unaffected", r == 0 && hw == 0x0100000c, d);
  }
  // 6. end-to-end: read /Applications/Setup.app/Setup's Mach-O header and grade it
  {
    FILE* f = fopen("/Applications/Setup.app/Setup", "rb");
    uint32_t hdr[8] = {0};
    if (!f) { check("open Setup.bin", 0, "open failed"); }
    else {
      size_t n = fread(hdr, 1, sizeof hdr, f); fclose(f);
      int okh = (n == sizeof hdr && hdr[0] == 0xfeedfacfu && hdr[1] == 0x0100000cu);
      char d[160]; snprintf(d, sizeof d, "n=%zu magic=%#x cputype=%#x cpusubtype=%#x", n, hdr[0], hdr[1], hdr[2]);
      check("Setup.bin is thin arm64e", okh && hdr[2] == 0x80000002u, d);
      int32_t g = -12345; size_t l = 4; errno = 0;
      uint32_t t[2] = {hdr[1], hdr[2]};
      int r = sysctlbyname("kern.grade_cputype", &g, &l, t, sizeof t);
      snprintf(d, sizeof d, "r=%d errno=%d grade=%d", r, errno, g);
      check("Setup.bin tuple grades 12 (runnable)", r == 0 && g == 12, d);
    }
  }
  printf("sysctltest: %d passed, %d failed\n", npass, nfail);
  return nfail ? 1 : 0;
}
