// SPDX-License-Identifier: GPL-3.0-or-later

// Host-side compatibility for running the GPU client's handshake test on macOS
// (the kernel targets Linux/Android: SOCK_SEQPACKET, accept4, memfd_create and
// sockaddr_un.sun_len are Linux-only). Included with -include for both the test and
// kernel/gpu.cpp when CXX_HOST is Apple clang; Linux/Android builds do not use it.
#ifndef IDROID_GPUHOST_MACOS_COMPAT_H
#define IDROID_GPUHOST_MACOS_COMPAT_H
#include <string.h>
#include <stdint.h>
#include <sys/socket.h>
#include <sys/un.h>
#ifndef SOCK_CLOEXEC
#define SOCK_CLOEXEC 0
#endif
#ifndef MSG_CMSG_CLOEXEC
#define MSG_CMSG_CLOEXEC 0
#endif
#ifndef MFD_CLOEXEC
#define MFD_CLOEXEC 0
#endif
#ifdef __APPLE__
// macOS has no AF_UNIX SOCK_SEQPACKET: use SOCK_STREAM for this single-request mock.
#undef SOCK_SEQPACKET
#define SOCK_SEQPACKET SOCK_STREAM
static inline int idroid_macos_connect(int fd, const struct sockaddr* addr, socklen_t len) {
  struct sockaddr_un a;
  memset(&a, 0, sizeof a);
  memcpy(&a, addr, len < sizeof(a) ? len : sizeof(a));
  a.sun_len = static_cast<uint8_t>(len);
  return connect(fd, reinterpret_cast<const struct sockaddr*>(&a), len);
}
#define connect idroid_macos_connect
#endif
#endif
