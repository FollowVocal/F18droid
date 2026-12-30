// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <stddef.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>

#define IDROID_DISPLAY_SOCKET_ENV "IDROID_DISPLAY_SOCKET"

static inline socklen_t display_socket_address(const char* name, struct sockaddr_un* address) {
  const char prefix[] = "idroid-display-";
  if (!name || strncmp(name, prefix, sizeof(prefix) - 1) != 0) return 0;
  size_t size = strlen(name);
  if (size <= sizeof(prefix) - 1 || size >= sizeof(address->sun_path)) return 0;
  for (const char* p = name; *p; ++p) {
    if ((*p < 'a' || *p > 'z') && (*p < '0' || *p > '9') && *p != '-') return 0;
  }
  memset(address, 0, sizeof(*address));
  address->sun_family = AF_UNIX;
  memcpy(address->sun_path + 1, name, size);
  return (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + size);
}
