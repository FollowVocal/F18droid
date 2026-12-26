// SPDX-License-Identifier: GPL-3.0-or-later
// Darwin lacks Linux abstract sockets. Map only the address and socket kind; run
// the production relay against real local Unix connections and process exits.
#include <errno.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <poll.h>

static int unix_socket(int domain, int type, int protocol) {
  (void)type;
  return socket(domain, SOCK_STREAM, protocol);
}

static int namespace_connect(int fd, const struct sockaddr* addr, socklen_t length) {
  const struct sockaddr_un* abstract = (const struct sockaddr_un*)addr;
  struct sockaddr_un path = {0};
  const char* root = getenv("FIX086_SOCKET_DIR");
  if (!root || abstract->sun_path[0] != 0 || length <= offsetof(struct sockaddr_un, sun_path) + 1) {
    errno = EINVAL;
    return -1;
  }
  size_t name_size = length - offsetof(struct sockaddr_un, sun_path) - 1;
  int n = snprintf(path.sun_path, sizeof(path.sun_path), "%s/%.*s", root,
                   (int)name_size, abstract->sun_path + 1);
  if (n < 0 || (size_t)n >= sizeof(path.sun_path)) {
    errno = ENAMETOOLONG;
    return -1;
  }
  path.sun_family = AF_UNIX;
  return connect(fd, (struct sockaddr*)&path, SUN_LEN(&path));
}

#ifndef SOCK_CLOEXEC
#define SOCK_CLOEXEC 0
#endif
#ifndef MSG_NOSIGNAL
#define MSG_NOSIGNAL 0
#endif
#ifndef MSG_CMSG_CLOEXEC
#define MSG_CMSG_CLOEXEC 0
#endif
#ifndef POLLRDHUP
#define POLLRDHUP POLLHUP
#endif

static ssize_t darwin_sendmsg(int fd, const struct msghdr* original, int flags) {
  struct msghdr msg = *original;
  if (msg.msg_controllen == 0) msg.msg_control = NULL;
  return sendmsg(fd, &msg, flags & ~MSG_NOSIGNAL);
}

#define socket unix_socket
#define connect namespace_connect
#define sendmsg darwin_sendmsg
#include "../../../tools/display-relay.c"
