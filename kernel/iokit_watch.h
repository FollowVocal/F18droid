// R118-D2-FIX-08.17 (P1-A): bookkeeping for IOKit service notifications.
//
// A notification (io_service_add_notification / _64) is an io_iterator plus a port that
// the kernel posts to when a service matching the dictionary is published or terminated.
// The production registry is filled in full before the first guest program runs, so a
// watcher registered later sees its current matches through the iterator and normally
// stays silent; this table is what lets a later publication or termination reach the port
// without the caller holding any lock, and what releases the port right when the iterator
// goes away.
//
// Kept free of kernel dependencies so it can be compiled and stress-tested on the host.
#pragma once

#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

namespace idroid::iokitwatch {

// The notification types of IOKit's io_service_add_notification.
enum Kind : uint8_t {
  kNone = 0,
  kPublish,        // IOServicePublish: current matches, then each new service
  kFirstPublish,   // IOServiceFirstPublish: only services published later
  kMatched,        // IOServiceMatched: as kPublish
  kFirstMatch,     // IOServiceFirstMatch: as kFirstPublish
  kTerminate,      // IOServiceTerminate: current matches, then each terminated service
  kTerminateFirst, // IOServiceTerminateFirst: only services terminated later
};

// Whether a registration hears of services published / terminated after it was made.
inline bool publish_watch(Kind k) { return k == kPublish || k == kMatched || k == kFirstPublish || k == kFirstMatch; }
inline bool terminate_watch(Kind k) { return k == kTerminate || k == kTerminateFirst; }

// Whether a registration takes the current matches into its iterator.
// The guest's IOKit (as D27 and D93 both exercise it in init_data_protection) reads
// the services already present straight out of the iterator returned by a FirstMatch /
// FirstPublish registration, so every publish-class kind is primed here; only
// "terminate first" starts empty. (R118-D2-FIX-08.17 R4 regression fix: priming had
// been restricted to publish/matched/terminate and seputil then missed AppleSEPManager
// and sat in its 60 s wait.)
inline bool initial_matches(Kind k) { return publish_watch(k) || k == kTerminate; }

struct Entry {
  uint64_t id = 0;        // unique for the life of the table (never reused)
  uint64_t iterator = 0;  // the io_iterator's number (the number its port carries)
  uint8_t kind = kNone;
  std::string matching;   // the serialized matching dictionary, parsed again per event
  uint64_t wake = 0;      // captured send right of the notification port (IPC port key)
};

class Table {
 public:
  // Adds a watcher. Returns its id, or 0 when it could not be registered (no kind or no
  // port). The caller has already captured the port right as `wake`.
  uint64_t add(uint64_t iterator, Kind kind, const std::string& matching, uint64_t wake) {
    if (kind == kNone || !wake) return 0;
    std::lock_guard<std::mutex> hold(lock_);
    Entry e;
    e.id = next_.fetch_add(1, std::memory_order_relaxed) + 1;
    e.iterator = iterator;
    e.kind = static_cast<uint8_t>(kind);
    e.matching = matching;
    e.wake = wake;
    entries_.push_back(std::move(e));
    return entries_.back().id;
  }

  // A copy of the watchers, taken under the lock: callers release the lock before posting
  // messages, so a slow receiver never holds up a registration or a release.
  std::vector<Entry> snapshot() const {
    std::lock_guard<std::mutex> hold(lock_);
    return entries_;
  }

  // The iterator was released: its watchers go, other iterators' stay. Returns the port
  // keys (wake rights) of the watchers removed, for the caller to release.
  std::vector<uint64_t> erase_iterator(uint64_t iterator) {
    std::lock_guard<std::mutex> hold(lock_);
    std::vector<Entry> keep;
    std::vector<uint64_t> wakes;
    keep.reserve(entries_.size());
    for (auto& e : entries_) {
      if (e.iterator != iterator) keep.push_back(std::move(e));
      else wakes.push_back(e.wake);
    }
    entries_ = std::move(keep);
    return wakes;
  }

  // Drops one watcher by id (its port is gone). Returns whether it was there.
  bool erase(uint64_t id) {
    std::lock_guard<std::mutex> hold(lock_);
    for (auto it = entries_.begin(); it != entries_.end(); ++it) {
      if (it->id == id) {
        entries_.erase(it);
        return true;
      }
    }
    return false;
  }

  size_t size() const {
    std::lock_guard<std::mutex> hold(lock_);
    return entries_.size();
  }

  // A fork in a guest does not take the parent's threads: the lock may have been held by
  // one of them. The entries are kernel objects and stay.
  void reset_after_fork() { new (&lock_) std::mutex(); }

 private:
  mutable std::mutex lock_;
  std::vector<Entry> entries_;
  std::atomic<uint64_t> next_{0};
};

}  // namespace idroid::iokitwatch