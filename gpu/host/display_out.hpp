// SPDX-License-Identifier: GPL-3.0-or-later

// The host's end of the display link (kernel/display_link.h): the window the library presents
// the panel's pictures into, and each picture's way to the app as the buffer it was drawn in.
//
// The window is an AImageReader's: a buffer queue this process consumes. The library's swapchain
// on it gives each presented frame as an image whose AHardwareBuffer goes to the app, which
// sets it on its panel layer and says when it is off the screen; then the image goes back to
// the queue. Nothing reads or copies a pixel here.
//
// The app listens on a socket this process (adb's shell user) may not connect to, so a relay
// run as the app's user carries the packets: `relay` is its command line, to which the number
// of the inherited socket is appended.
#pragma once
#include <android/data_space.h>
#include <android/hardware_buffer.h>
#include <android/native_window.h>
#include <media/NdkImageReader.h>
#include <reims_vgpu.h>

#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <poll.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <unistd.h>

#include <chrono>
#include <condition_variable>
#include <cstdarg>
#include <cstdio>
#include <ctime>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <utility>
#include <vector>

#include "display_link.h"
#include "test_pattern.h"

class DisplayOut {
 public:
  // `say` writes a line of the host's log.
  explicit DisplayOut(void (*say)(const char* fmt, ...)) : say_(say) {}

  // Experimental TEST_PATTERN (--test-pattern): this process draws a deterministic pattern into
  // the reader's window itself, in place of the library's presents; the buffers still go to the
  // app over the same display link, relay and panel layer. Set before start().
  void set_test_pattern(bool on) { test_pattern_ = on; }
  bool test_pattern() const { return test_pattern_; }

  bool start(uint32_t width, uint32_t height, const std::string& relay) {
    width_ = width, height_ = height, relay_ = relay;
    const char* drv = getenv("IDROID_VULKAN_DRIVER_NAME");
    panvk_ = drv && strcmp(drv, "libvulkan_panfrost.so") == 0;
    reader_ = make_reader(&window_);
    if (!reader_) return false;
    std::thread([this] { link_loop(); }).detach();
    if (test_pattern_)
      std::thread([this] { test_pattern_loop(); }).detach();
    return true;
  }

  ANativeWindow* window() const { return window_; }
  uint32_t width() const { return width_; }
  uint32_t height() const { return height_; }

  // Whether the app shows what is presented now.
  bool showing() {
    std::lock_guard<std::mutex> hold(lock_);
    return link_ >= 0 && showing_ && !retired_;
  }

  // Whether the relay's link is up (the app's listener answered).
  bool linked() {
    std::lock_guard<std::mutex> hold(lock_);
    return link_ >= 0;
  }

  // A second's count, for the log: frames sent, and since the start.
  void note_presented() {
    std::lock_guard<std::mutex> hold(lock_);
    ++presented_;
  }

 private:
  // 120 Hz presentation with async release-fence feedback can legitimately keep 5-6 images
  // in flight at once (app/jni/display.c caches up to kBuffers = 16).
  static constexpr int32_t kImages = 8;
  // One ID scheme per link. Android 11 has no AHardwareBuffer_getId.
  using GetId = int (*)(const AHardwareBuffer*, uint64_t*);
  const GetId get_id_ = reinterpret_cast<GetId>(dlsym(RTLD_DEFAULT, "AHardwareBuffer_getId"));

  AImageReader* make_reader(ANativeWindow** window) {
    // On ARM Mali with PanVK over mali_kbase, COMPOSER_OVERLAY selects vendor AFBC/tiled
    // layouts that SurfaceFlinger shows black; linear uncompressed buffers stay zero-copy.
    // TEST_PATTERN: this process fills the buffers on the CPU, so the queue also needs CPU use.
    const uint64_t usage = test_pattern_
        ? (AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN |
           AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY)
        : panvk_
        ? (AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
           AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN)
        : (AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY);
    AImageReader* reader = nullptr;
    media_status_t result = AImageReader_newWithUsage(static_cast<int32_t>(width_), static_cast<int32_t>(height_),
                                                      AIMAGE_FORMAT_RGBA_8888, usage, kImages, &reader);
    if (result != AMEDIA_OK || !reader) {
      say_("the display: no image reader (%d)", result);
      return nullptr;
    }
    AImageReader_ImageListener listener = {this, [](void* ctx, AImageReader* source) {
                                             static_cast<DisplayOut*>(ctx)->image_available(source);
                                           }};
    AImageReader_BufferRemovedListener removed = {
        this, [](void* ctx, AImageReader* source, AHardwareBuffer* buffer) {
          static_cast<DisplayOut*>(ctx)->buffer_removed(source, buffer);
        }};
    if (AImageReader_getWindow(reader, window) != AMEDIA_OK || !*window ||
        AImageReader_setImageListener(reader, &listener) != AMEDIA_OK ||
        (!get_id_ && AImageReader_setBufferRemovedListener(reader, &removed) != AMEDIA_OK)) {
      say_("the display: cannot set up the image reader");
      AImageReader_delete(reader);
      return nullptr;
    }
    ANativeWindow_setBuffersDataSpace(*window, ADATASPACE_SRGB);
    return reader;
  }

  // The old images are still acquired. Once the window thread has destroyed its
  // producer, deleting that reader cannot return them to a live swapchain.
  bool replace_reader() {
    ANativeWindow* next_window = nullptr;
    AImageReader* next = make_reader(&next_window);
    if (!next) return false;
    {
      std::lock_guard<std::mutex> hold(lock_);
      next_reader_ = next;
    }
    const bool replaced = rvg_android_replace_native_window(next_window);
    AImageReader* discard = next;
    std::vector<AHardwareBuffer*> drop;
    {
      std::lock_guard<std::mutex> hold(lock_);
      next_reader_ = nullptr;
      if (replaced) {
        discard = reader_;
        reader_ = next;
        held_.clear();  // AImageReader_delete also deletes each acquired image.
        retired_ = false;
      }
      drop = take_fallback_buffers_locked(discard);
    }
    if (!get_id_) AImageReader_setBufferRemovedListener(discard, nullptr);
    release_buffers(drop);
    AImageReader_delete(discard);
    return replaced;
  }

  static double now() {
    return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count();
  }

  // R118-D2-FIX-08.17 (P2): wall-clock time and a stamp (local HH:MM:SS.mmm) for the frame
  // freshness records. now() is monotonic and only measures intervals.
  static double wall_now() {
    return std::chrono::duration<double>(std::chrono::system_clock::now().time_since_epoch()).count();
  }
  static void stamp(char* out, size_t n) {
    const auto tp = std::chrono::system_clock::now();
    const std::time_t s = std::chrono::system_clock::to_time_t(tp);
    const long ms = static_cast<long>(
        std::chrono::duration_cast<std::chrono::milliseconds>(tp.time_since_epoch()).count() % 1000);
    std::tm tm = {};
    localtime_r(&s, &tm);
    std::snprintf(out, n, "%02d:%02d:%02d.%03ld", tm.tm_hour, tm.tm_min, tm.tm_sec, ms);
  }
  // say_ with a leading wall-clock stamp: "<stamp> <message>".
  void say_t_(const char* fmt, ...) {
    char msg[512];
    va_list ap;
    va_start(ap, fmt);
    std::vsnprintf(msg, sizeof msg, fmt, ap);
    va_end(ap);
    char ts[16];
    stamp(ts, sizeof ts);
    say_("%s %s", ts, msg);
  }

  static void release_buffers(const std::vector<AHardwareBuffer*>& buffers) {
    for (AHardwareBuffer* b : buffers) AHardwareBuffer_release(b);
  }

  std::vector<AHardwareBuffer*> take_fallback_buffers_locked(AImageReader* source) {
    std::vector<AHardwareBuffer*> drop;
    for (auto it = fallback_ids_.begin(); it != fallback_ids_.end();) {
      if (!source || it->first.first == source) {
        sent_.erase(it->second);
        drop.push_back(it->first.second);
        it = fallback_ids_.erase(it);
      } else {
        ++it;
      }
    }
    return drop;
  }

  void buffer_removed(AImageReader* source, AHardwareBuffer* buffer) {
    AHardwareBuffer* release = nullptr;
    {
      std::lock_guard<std::mutex> hold(lock_);
      auto it = fallback_ids_.find({source, buffer});
      if (it != fallback_ids_.end()) {
        sent_.erase(it->second);
        release = it->first.second;
        fallback_ids_.erase(it);
      }
    }
    if (release) AHardwareBuffer_release(release);
  }

  // Without platform IDs, retain each live buffer until its reader removes it or
  // the link ends. A recycled address must never reuse an ID the app may have cached.
  uint64_t buffer_id_locked(AImageReader* source, AHardwareBuffer* buffer) {
    uint64_t id = 0;
    if (get_id_) return get_id_(buffer, &id) == 0 ? id : 0;
    const auto key = std::make_pair(source, buffer);
    auto it = fallback_ids_.find(key);
    if (it != fallback_ids_.end()) return it->second;
    AHardwareBuffer_acquire(buffer);
    id = next_fallback_id_++;
    if (next_fallback_id_ == 0) next_fallback_id_ = 1;
    fallback_ids_.emplace(key, id);
    return id;
  }

  // The reader's thread: a frame the library presented.
  void image_available(AImageReader* source) {
    std::unique_lock<std::mutex> hold(lock_);
    if (source == reader_ && held_.size() == kImages) {
      // SurfaceFlinger may still be scanning out the oldest image.
      ++waited_;
      image_released_.wait(hold, [&] { return held_.size() < kImages || retired_ || source != reader_; });
    }
    // The new producer may draw before the replacement call returns. Drain its
    // frames while there is no link. Never acquire from the retired reader.
    if (source != next_reader_ && (source != reader_ || retired_)) return;
    AImage* image = nullptr;
    int fence = -1;
    media_status_t r = AImageReader_acquireNextImageAsync(source, &image, &fence);
    if (r != AMEDIA_OK || !image) {
      if (++failures_ <= 5) say_("the display: no image of a presented frame (%d)", r);
      return;
    }
    // PanVK's acquire fence is not always signalled cleanly across MediaTek SurfaceFlinger;
    // wait here and publish without a fence only once the fence has signalled.
    if (panvk_ && fence >= 0) {
      pollfd p = {fence, POLLIN, 0};
      int waited;
      do {
        p.revents = 0;
        waited = poll(&p, 1, 200);
      } while (waited < 0 && errno == EINTR);
      if (waited <= 0 || !(p.revents & POLLIN)) {
        if (++failures_ <= 5) say_("the display: PanVK acquire fence did not signal (%d)", waited);
        AImage_deleteAsync(image, fence);
        ++dropped_;
        return;
      }
      close(fence);
      fence = -1;
    }
    AHardwareBuffer* buffer = nullptr;
    if (link_ < 0 || !showing_ || AImage_getHardwareBuffer(image, &buffer) != AMEDIA_OK || !buffer) {
      // R118-D2-FIX-08.16: say why a presented frame is not sent (the first few only): the
      // counter alone cannot tell "no frame came" from "a frame came and the app shows nothing".
      if (drop_notes_ < 5) {
        ++drop_notes_;
        say_("the display: frame seq %u not sent to the app (%s; link %d, showing %d, retired %d)", seq_ + 1,
             link_ < 0 ? "no link" : !showing_ ? "the app shows nothing" : !buffer ? "no buffer" : "?", link_ >= 0,
             showing_ ? 1 : 0, retired_ ? 1 : 0);
      }
      AImage_deleteAsync(image, fence);
      ++dropped_;
      return;
    }
    const uint64_t id = buffer_id_locked(source, buffer);
    if (!id) {
      // A transient platform error must not mix native and generated IDs.
      if (++failures_ <= 5) say_("the display: cannot get a buffer ID");
      AImage_deleteAsync(image, fence);
      ++dropped_;
      return;
    }
    bool ok = true;
    if (!sent_.count(id)) {
      AHardwareBuffer_Desc d = {};
      AHardwareBuffer_describe(buffer, &d);
      DisplayPacket p = {kDisplayBuffer, static_cast<uint32_t>(id), static_cast<uint32_t>(id >> 32), d.width,
                         d.height};
      ok = send(link_, &p, sizeof p, MSG_NOSIGNAL) == static_cast<ssize_t>(sizeof p) &&
           AHardwareBuffer_sendHandleToUnixSocket(buffer, link_) == 0;
      if (ok) sent_.insert(id);
    }
    const uint32_t seq = ++seq_;
    if (ok) {
      DisplayPacket p = {kDisplayFrame, static_cast<uint32_t>(id), static_cast<uint32_t>(id >> 32), seq,
                         (fence >= 0 ? kDisplayAcquireFence : 0u) |
                             (release_fences_ ? kDisplayReleaseFences : 0u)};
      iovec iov = {&p, sizeof p};
      msghdr msg = {};
      msg.msg_iov = &iov;
      msg.msg_iovlen = 1;
      alignas(cmsghdr) char control[CMSG_SPACE(sizeof(int))] = {};
      if (fence >= 0) {
        msg.msg_control = control;
        msg.msg_controllen = sizeof control;
        cmsghdr* cm = CMSG_FIRSTHDR(&msg);
        cm->cmsg_level = SOL_SOCKET;
        cm->cmsg_type = SCM_RIGHTS;
        cm->cmsg_len = CMSG_LEN(sizeof(int));
        memcpy(CMSG_DATA(cm), &fence, sizeof(int));
      }
      ok = sendmsg(link_, &msg, MSG_NOSIGNAL) == static_cast<ssize_t>(sizeof p);
    }
    if (!ok) {
      // An IDBF header may have arrived without its handle. Restart the packet stream.
      shutdown(link_, SHUT_RDWR);
      AImage_deleteAsync(image, fence);
      ++dropped_;
      return;
    }
    if (fence < 0) ++no_fence_;  // DIAG: the app shows it with nothing to wait for
    if (fence >= 0) close(fence);
    held_[seq] = image;
    ++frames_;
    // R118-D2-FIX-08.16: the first frames handed to the app (log only). The per-second count
    // needs a whole second of frames, so one frame is otherwise silent.
    if (++sent_total_ <= 3)
      say_("the display: frame %u to the app (seq %u, %ux%u, buffer %#llx)", (unsigned)sent_total_, seq, width_,
           height_, (unsigned long long)id);
    const double t = now();
    // R118-D2-FIX-08.17 (P2): the first frames and the first frame after a gap of half a
    // second carry their wall-clock time and sequence, so a stopped picture holding on the
    // panel is told from one still being drawn.
    const double w = wall_now();
    if (sent_total_ <= 3 || last_sent_wall_ == 0 || w - last_sent_wall_ >= 0.5) {
      char ts[16];
      stamp(ts, sizeof ts);
      say_("the display: frame-sent t=%s n=%llu seq=%u %ux%u buffer=%#llx gap=%.2f", ts,
           (unsigned long long)sent_total_, seq, width_, height_, (unsigned long long)id,
           last_sent_wall_ == 0 ? 0.0 : w - last_sent_wall_);
    }
    last_sent_wall_ = w;
    if (!since_) since_ = t;
    if (t - since_ >= 1.0) {
      char ts[16];
      stamp(ts, sizeof ts);
      say_("the display: %u frames to the app in %.2f s (at %s, last seq %u, %u presents asked, %u released, "
          "%u dropped, %u waits for release, %zu held, %u with no acquire fence)",
          frames_, t - since_, ts, seq_, presented_, released_, dropped_, waited_, held_.size(), no_fence_);
      since_ = t, frames_ = presented_ = released_ = dropped_ = waited_ = no_fence_ = 0;
    }
  }

  // The buffer tag the pattern's footer strip carries (the 08.4 host tests' "TEST").
  static constexpr uint32_t kTestPatternTag = 0x54455354u;

  // FNV-1a 64 over the logical pixels of every 64th row (y % 64 == 0): fast, padding-independent
  // and deterministic; the offline verifier recomputes the same digest from the expected frame.
  static uint64_t pattern_row_digest(const uint8_t* src, uint32_t width, uint32_t height,
                                     uint32_t stride_bytes) {
    uint64_t h = 1469598103934665603ull;
    const size_t row_bytes = static_cast<size_t>(width) * 4u;
    for (uint32_t y = 0; y < height; y += 64) {
      const uint8_t* p = src + static_cast<size_t>(y) * stride_bytes;
      for (size_t i = 0; i < row_bytes; ++i) {
        h ^= p[i];
        h *= 1099511628211ull;
      }
    }
    return h;
  }

  // --test-pattern: 30 frames a second of the deterministic pattern (test_pattern.h) locked
  // straight into the reader's window, in place of the library's presents. Nothing here waits
  // for a guest; the frames take the production path out: AImageReader -> image_available ->
  // relay -> the app's panel layer.
  void test_pattern_loop() {
    pthread_setname_np(pthread_self(), "test-pattern");
    ANativeWindow* w = window_;
    if (!w) return;
    if (width_ < 1152 || height_ < 900) {
      say_("test-pattern: the mode %ux%u is below the pattern's layout minimum 1152x900", width_, height_);
      return;
    }
    const int32_t geo = ANativeWindow_setBuffersGeometry(w, static_cast<int32_t>(width_),
                                                         static_cast<int32_t>(height_),
                                                         WINDOW_FORMAT_RGBA_8888);
    if (geo != 0) say_("test-pattern: setBuffersGeometry returned %d", geo);
    while (!linked()) std::this_thread::sleep_for(std::chrono::milliseconds(50));
    say_("test-pattern: drawing %ux%u RGBA_8888 at 30 frames a second", width_, height_);
    ANativeWindow_acquire(w);
    uint32_t frame = 0, failures = 0;
    const auto period = std::chrono::milliseconds(33);
    auto due = std::chrono::steady_clock::now();
    for (;;) {
      ANativeWindow_Buffer b = {};
      const int32_t r = ANativeWindow_lock(w, &b, nullptr);
      if (r != 0) {
        if (++failures <= 5) say_("test-pattern: cannot lock the window (%d)", r);
        due = std::chrono::steady_clock::now() + period;
        std::this_thread::sleep_for(period);
        continue;
      }
      ++frame;
      TestPatternSpec spec = {};
      spec.width = width_;
      spec.height = height_;
      spec.stride_bytes = static_cast<uint32_t>(b.stride) * 4u;
      spec.format = static_cast<uint32_t>(AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM);
      spec.frame_id = frame;
      spec.buffer_tag = kTestPatternTag;
      const size_t cap = static_cast<size_t>(spec.stride_bytes) * spec.height;
      uint8_t* pixels = static_cast<uint8_t*>(b.bits);
      const bool usable = pixels && b.width == static_cast<int32_t>(width_) &&
                          b.height == static_cast<int32_t>(height_) &&
                          b.format == WINDOW_FORMAT_RGBA_8888 && b.stride >= static_cast<int32_t>(width_) &&
                          spec.stride_bytes >= spec.width * 4u;
      uint64_t digest = 0;
      if (usable) {
        tp_fill_pattern(pixels, cap, &spec);
        digest = pattern_row_digest(pixels, width_, height_, spec.stride_bytes);
      }
      const int32_t posted = ANativeWindow_unlockAndPost(w);
      if (!usable) {
        if (++failures <= 5)
          say_("test-pattern: locked buffer unusable: %dx%d format %d stride %d bits %p", b.width, b.height,
               b.format, b.stride, static_cast<void*>(b.bits));
      } else if (posted != 0) {
        if (++failures <= 5) say_("test-pattern: unlockAndPost returned %d", posted);
      } else {
        say_("test-pattern: frame=%u width=%u height=%u stride=%u format=%s buffer_tag=%#x rowhash=%016llx",
             static_cast<unsigned>(frame), static_cast<unsigned>(width_), static_cast<unsigned>(height_),
             static_cast<unsigned>(b.stride), TP_FORMAT_NAME, static_cast<unsigned>(kTestPatternTag),
             static_cast<unsigned long long>(digest));
      }
      due += period;
      const auto at = std::chrono::steady_clock::now();
      if (due > at) std::this_thread::sleep_until(due); else due = at;
    }
  }

  // The relay, for as long as it lives, again and again: the app may come and go.
  void link_loop() {
    pthread_setname_np(pthread_self(), "display-link");
    for (;;) {
      int sv[2];
      if (socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0, sv) != 0) {
        say_("the display: no socket pair (%s)", strerror(errno));
        return;
      }
      const std::string command = "exec " + relay_ + " " + std::to_string(sv[1]);
      const pid_t pid = fork();
      if (pid == 0) {
        fcntl(sv[1], F_SETFD, 0);
        for (int fd = 3; fd < 1024; ++fd)
          if (fd != sv[1]) close(fd);
        execl("/system/bin/sh", "sh", "-c", command.c_str(), static_cast<char*>(nullptr));
        _exit(127);
      }
      close(sv[1]);
      if (pid < 0) {
        close(sv[0]);
        say_("the display: no relay (%s)", strerror(errno));
        return;
      }
      {
        std::lock_guard<std::mutex> hold(lock_);
        link_ = sv[0];
      }
      for (;;) {
        DisplayPacket p;
        iovec iov = {&p, sizeof p};
        alignas(cmsghdr) char control[CMSG_SPACE(sizeof(int))] = {};
        msghdr msg = {};
        msg.msg_iov = &iov;
        msg.msg_iovlen = 1;
        msg.msg_control = control;
        msg.msg_controllen = sizeof control;
        ssize_t n;
        do n = recvmsg(sv[0], &msg, MSG_CMSG_CLOEXEC);
        while (n < 0 && errno == EINTR);
        int fence = -1;
        size_t descriptors = 0;
        for (cmsghdr* c = n > 0 ? CMSG_FIRSTHDR(&msg) : nullptr; c; c = CMSG_NXTHDR(&msg, c)) {
          if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS) continue;
          const size_t count = (c->cmsg_len - CMSG_LEN(0)) / sizeof(int);
          descriptors += count;
          for (size_t i = 0; i < count; ++i) {
            int fd;
            memcpy(&fd, CMSG_DATA(c) + i * sizeof(int), sizeof fd);
            if (fence < 0) fence = fd;
            else close(fd);
          }
        }
        const bool received = n == static_cast<ssize_t>(sizeof p) && !(msg.msg_flags & (MSG_TRUNC | MSG_CTRUNC));
        const bool released = received && p.magic == kDisplayReleased;
        const bool with_fence = released && p.b == kDisplayReleaseFence;
        if (!received || (released && p.b && !with_fence) || descriptors != static_cast<size_t>(with_fence)) {
          if (fence >= 0) close(fence);
          if (n > 0) say_("the display: incomplete release packet");
          break;
        }
        std::lock_guard<std::mutex> hold(lock_);
        if (released) {
          auto it = held_.find(p.a);
          if (it != held_.end()) {
            AImage_deleteAsync(it->second, fence);
            fence = -1;
            held_.erase(it);
            image_released_.notify_one();
            ++released_;
          }
        } else if (p.magic == kDisplayShowing) {
          // Older APKs can acknowledge a buffer while SurfaceFlinger still uses it.
          const bool compatible = p.c == kDisplayVersion;
          const bool showing = compatible && p.a != 0;
          if (showing != showing_)
            say_t_("the display: the app %s (gen %d)", showing ? "shows it" : "has no surface", ++link_gens_);
          // Losing the layer does not release submitted images. The app can still acknowledge them.
          release_fences_ = compatible && p.b != 0;
          showing_ = showing;
        }
        if (fence >= 0) close(fence);
      }
      // Wake any producer send before taking its lock and closing the link.
      shutdown(sv[0], SHUT_RDWR);
      std::vector<AHardwareBuffer*> drop;
      bool retired;
      {
        std::lock_guard<std::mutex> hold(lock_);
        if (showing_) say_t_("the display: the app is gone (gen %d)", link_gens_);
        link_ = -1;
        showing_ = false;
        release_fences_ = false;
        sent_.clear();
        drop = take_fallback_buffers_locked(nullptr);
        // Keep unresolved images acquired while this producer still owns the queue.
        retired = retired_ = !held_.empty();
        image_released_.notify_one();
      }
      release_buffers(drop);
      close(sv[0]);
      int status = 0;
      pid_t ended;
      do ended = waitpid(pid, &status, 0);
      while (ended < 0 && errno == EINTR);
      // The relay ends with 0 (this end closed) or 3 (the app went); anything else is a relay
      // that cannot run, or run-as refusing the package.
      if (ended < 0) {
        say_("the display: waiting for the relay failed (%s)", strerror(errno));
        return;
      }
      if (!WIFEXITED(status) || (WEXITSTATUS(status) != 0 && WEXITSTATUS(status) != 3)) {
        say_("the display: the relay cannot run (%s: status %#x); frames go the panel link's way", relay_.c_str(),
            status);
        return;
      }
      if (retired && !replace_reader()) {
        say_("the display: cannot replace the retired queue; frames go the panel link's way");
        return;
      }
      std::this_thread::sleep_for(std::chrono::milliseconds(500));
    }
  }

  void (*say_)(const char* fmt, ...);
  uint32_t width_ = 0, height_ = 0;
  std::string relay_;
  bool panvk_ = false;
  bool test_pattern_ = false;  // --test-pattern: this process draws the pattern (set before start)
  ANativeWindow* window_ = nullptr;  // initial window, for graphics device creation only

  std::mutex lock_;  // all below
  AImageReader* reader_ = nullptr;
  AImageReader* next_reader_ = nullptr;
  std::condition_variable image_released_;
  int link_ = -1;
  bool showing_ = false;
  bool release_fences_ = false;
  bool retired_ = false;
  std::set<uint64_t> sent_;          // the buffers this link's app knows
  std::map<std::pair<AImageReader*, AHardwareBuffer*>, uint64_t> fallback_ids_;
  uint64_t next_fallback_id_ = 1;
  std::map<uint32_t, AImage*> held_;  // the frames the app has, by sequence
  uint32_t seq_ = 0;
  double since_ = 0;
  uint32_t frames_ = 0, presented_ = 0, released_ = 0, dropped_ = 0, waited_ = 0, failures_ = 0;
  uint32_t no_fence_ = 0;  // DIAG: frames sent to the app without an acquire fence
  uint64_t sent_total_ = 0;  // R118-D2-FIX-08.16: frames sent to the app, never reset (log only)
  uint32_t drop_notes_ = 0;  // R118-D2-FIX-08.16: how many dropped frames the log has named
  double last_sent_wall_ = 0;  // R118-D2-FIX-08.17 (P2): wall-clock time of the last frame sent to the app
  int link_gens_ = 0;          // R118-D2-FIX-08.17 (P2): showing-state changes on the app link
};
