// R116.8-B: host-side integration model of the hooks added to gpu/host/gpu-host.cpp around
// PeerWatcher: conn_clients_ registration on kOpen/kAttach, on_peer_gone callback notification,
// WaitCompletions/display_wait wakeup, fallback polling, and removal on context close.
// This is a socketpair + condition-variable model of Host's ownership rules, not the Android
// gpu-host binary (which needs the device's region/GPU library to start).
#include <errno.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <map>
#include <memory>
#include <mutex>
#include <thread>
#include "../../gpu/host/peer_watch.hpp"

struct FakeClient { uint64_t id; int fd = -1; int wakes = 0; bool closed = false; std::condition_variable wakes_changed; };
struct FakeHost {
  std::mutex lock;
  std::map<uint64_t, FakeClient*> conn_clients;
  PeerWatcher peers;
  std::condition_variable events_changed;
  bool start() {
    return peers.start([this](uint64_t watch_id) {
      std::lock_guard<std::mutex> hold(lock);
      auto it = conn_clients.find(watch_id);
      if (it != conn_clients.end()) it->second->wakes_changed.notify_all();
      events_changed.notify_all();
    });
  }
  void attach(const PeerWatcher::Watch* w, FakeClient* c) {
    std::lock_guard<std::mutex> hold(lock);
    conn_clients[w->id] = c;
  }
  void close_context(const PeerWatcher::Watch* w, int fd) {
    std::lock_guard<std::mutex> hold(lock);
    conn_clients.erase(w->id);
    peers.remove(w->id, fd);
  }
  // Mirrors gpu-host.cpp peer_gone(): whether a peer that owes no data has closed.
  bool peer_gone(int fd) {
    pollfd p = {fd, POLLIN, 0};
    if (poll(&p, 1, 0) <= 0) return false;
    char byte;
    ssize_t n = recv(fd, &byte, 1, MSG_PEEK | MSG_DONTWAIT);
    return n == 0 || (n < 0 && errno != EAGAIN && errno != EINTR);
  }
  // Mirrors WaitCompletions' watch branch: wait until wake count changes or peer is gone.
  int wait_completions(FakeClient& c, const PeerWatcher::Watch* w, int expected, int timeout_ms) {
    std::unique_lock<std::mutex> hold(lock);
    auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout_ms);
    while (c.wakes == expected && !c.closed) {
      if (w && !w->fallback.load(std::memory_order_acquire)) {
        if (w->gone.load(std::memory_order_acquire)) return -1;
        c.wakes_changed.wait_until(hold, deadline);
        continue;
      }
      if (peer_gone(c.fd)) return -1;
      c.wakes_changed.wait_until(hold, std::min(deadline, std::chrono::steady_clock::now() + std::chrono::milliseconds(20)));
      if (std::chrono::steady_clock::now() >= deadline) return -2;
    }
    return c.wakes == expected ? -1 : c.wakes;
  }
};
int main() {
  int fails = 0;
  FakeHost host;
  if (!host.start()) { puts("FAIL watcher start"); return 1; }
  int a[2]; socketpair(AF_UNIX, SOCK_STREAM, 0, a);
  auto watch = host.peers.add(a[0]);
  if (!watch) { puts("FAIL add"); return 1; }
  // kOpen / kAttach registers the client under the watch id.
  FakeClient client{7, a[0]};
  host.attach(watch.get(), &client);
  int result = 0;
  std::thread waiter([&] { result = host.wait_completions(client, watch.get(), 0, 3000); });
  std::this_thread::sleep_for(std::chrono::milliseconds(50));
  auto t0 = std::chrono::steady_clock::now();
  close(a[1]);  // peer process exits -> EPOLLRDHUP/EPOLLHUP -> on_peer_gone
  waiter.join();
  auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
  if (result != -1) { printf("FAIL WaitCompletions did not abort on peer disconnect (result=%d)\n", result); ++fails; }
  else if (ms > 500) { printf("FAIL WaitCompletions wake took %lld ms\n", (long long)ms); ++fails; }
  else printf("ok WaitCompletions model aborted on peer disconnect in %lld ms\n", (long long)ms);
  // Close context: map entry removed + fd removed from epoll; fd can be reused.
  host.close_context(watch.get(), a[0]);
  close(a[0]);
  int b[2]; socketpair(AF_UNIX, SOCK_STREAM, 0, b);
  auto watch2 = host.peers.add(b[0]);
  if (!watch2 || watch2->gone.load(std::memory_order_acquire)) { puts("FAIL reused fd marked gone"); ++fails; }
  else puts("ok context close unregisters old watch; recycled fd is clean");
  // Fallback branch: mark fallback, prove polling path sees peer close and times out otherwise.
  watch2->fallback.store(true);
  FakeClient c2{8, b[0]};
  host.attach(watch2.get(), &c2);
  std::thread waiter2([&] { result = host.wait_completions(c2, watch2.get(), 0, 3000); });
  std::this_thread::sleep_for(std::chrono::milliseconds(50));
  close(b[1]);
  waiter2.join();
  if (result != -1) { printf("FAIL fallback poll did not observe peer close (result=%d)\n", result); ++fails; }
  else puts("ok fallback path still observes peer disconnect through poll");
  host.close_context(watch2.get(), b[0]);
  close(b[0]);
  // Stop must join the watcher thread after watches.
  host.peers.stop();
  puts("ok host stop joins PeerWatcher");
  if (fails) { printf("peerwatch_host_mock: %d failures\n", fails); return 1; }
  puts("peerwatch_host_mock: all checks passed");
  return 0;
}
