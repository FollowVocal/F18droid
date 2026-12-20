// R116.8-A extra host test for #1829 PeerWatcher: fd reuse after peer disconnect, watcher
// thread exit on stop, and repeated start/stop without fd leaks.
#include <sys/socket.h>
#include <unistd.h>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <mutex>
#include <thread>
#include <vector>
#include <dirent.h>
#include "../../gpu/host/peer_watch.hpp"

static int fd_count() {
  int n = 0;
  DIR* d = opendir("/proc/self/fd");
  if (!d) return -1;
  while (readdir(d)) ++n;
  closedir(d);
  return n;
}
static bool wait_for(std::atomic<int>& v, int want, int ms) {
  auto end = std::chrono::steady_clock::now() + std::chrono::milliseconds(ms);
  while (std::chrono::steady_clock::now() < end) {
    if (v.load() == want) return true;
    std::this_thread::sleep_for(std::chrono::milliseconds(2));
  }
  return v.load() == want;
}
int main() {
  int failures = 0;
  // 1. Reuse the client fd number immediately after removing it from the watcher.
  PeerWatcher w;
  std::atomic<int> gone{0};
  if (!w.start([&](uint64_t) { gone.fetch_add(1); })) { puts("FAIL start"); return 1; }
  int a[2]; socketpair(AF_UNIX, SOCK_STREAM, 0, a);
  auto wa = w.add(a[0]);
  close(a[1]);
  if (!wait_for(gone, 1, 500)) { puts("FAIL disconnect not observed"); ++failures; }
  w.remove(wa->id, a[0]);
  close(a[0]);
  int b[2]; socketpair(AF_UNIX, SOCK_STREAM, 0, b);
  auto wb = w.add(b[0]);
  int after_reuse = gone.load();
  std::this_thread::sleep_for(std::chrono::milliseconds(100));
  if (gone.load() != after_reuse || wb->gone.load()) {
    puts("FAIL fd reuse spuriously marked the new peer gone"); ++failures;
  } else {
    puts("ok fd reuse: new socket with recycled fd is not marked gone");
  }
  close(b[1]);
  if (!wait_for(gone, after_reuse + 1, 500)) {
    puts("FAIL new peer disconnect not observed after fd reuse"); ++failures;
  } else {
    puts("ok fd reuse: new peer disconnect triggers once");
  }
  w.remove(wb->id, b[0]);
  close(b[0]);
  // 2. stop() joins the watcher thread promptly and is idempotent; restart works.
  auto t0 = std::chrono::steady_clock::now();
  w.stop();
  auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - t0).count();
  w.stop();
  if (ms > 500) { printf("FAIL stop took %lld ms\n", (long long)ms); ++failures; }
  else printf("ok watcher thread exit after stop (%lld ms) and idempotent stop\n", (long long)ms);
  // 3. Repeated start/stop does not leak fds (epoll fd + eventfd per cycle).
  int before = fd_count();
  for (int i = 0; i < 30; ++i) {
    PeerWatcher x;
    if (!x.start([&](uint64_t) {})) { puts("FAIL restart"); ++failures; break; }
  }
  int after = fd_count();
  if (before != after) { printf("FAIL fd leak: before=%d after=%d\n", before, after); ++failures; }
  else printf("ok repeated start/stop closed epoll/eventfd (fd count %d)\n", before);
  if (failures) { printf("peerwatch_extra: %d failures\n", failures); return 1; }
  puts("peerwatch_extra: all checks passed");
  return 0;
}
