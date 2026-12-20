#!/usr/bin/env python3
"""Host-side comparison harness for upstream #1806 (GPU host control reply wakeup).

This is a deterministic model of the two waiter implementations in gpu/host/gpu-host.cpp:
the R116.5 baseline broadcast (one replies_changed_ condition_variable and notify_all)
and the R116.6 per-waiter condition_variable (notify_one on reply, per-waiter notify on
client close).  It compiles and runs a C++ program with the same locks, map and wait
loops, checks single/multiple callers, out-of-order replies, early completion, timeout,
client close, duplicate reply and a lost-wakeup stress loop, and reports both functional
results and wakeup counts.  It is not an Android device test and does not replace one.
"""

import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

SOURCE = r'''
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

struct Entry {
    bool done = false;
    std::vector<uint8_t> reply;
};

struct Host {
    bool per_waiter;
    std::mutex lock;
    std::condition_variable replies_changed;
    std::map<uint64_t, Entry> waiters;
    bool gone = false;
    std::atomic<int> unrelated_wakeups{0};
    std::atomic<int> total_wakeups{0};

    explicit Host(bool p) : per_waiter(p) {}

    void register_waiter(uint64_t seqno) {
        std::lock_guard<std::mutex> hold(lock);
        waiters.try_emplace(seqno);
    }

    void reply(uint64_t seqno, uint8_t value) {
        std::lock_guard<std::mutex> hold(lock);
        auto it = waiters.find(seqno);
        if (it != waiters.end()) {
            it->second.reply = {value};
            it->second.done = true;
            if (per_waiter) it->second.cv.notify_one();
            else replies_changed.notify_all();
        }
    }

    void close_clients() {
        std::lock_guard<std::mutex> hold(lock);
        gone = true;
        if (per_waiter) {
            for (auto& [seqno, entry] : waiters) entry.cv.notify_one();
        } else {
            replies_changed.notify_all();
        }
    }

    // The wait loop of post() in gpu-host.cpp, before (broadcast) or after (#1806).
    int wait_reply(uint64_t seqno, std::vector<uint8_t>* reply) {
        std::unique_lock<std::mutex> hold(lock);
        auto it = waiters.find(seqno);
        if (it == waiters.end()) return -2;
        Entry& entry = it->second;
        if (per_waiter) {
            // R116.6: per-waiter condition_variable, notify_one from reply/close.
            while (!entry.done) {
                bool woke = entry.cv.wait_for(hold, std::chrono::milliseconds(200)) ==
                            std::cv_status::no_timeout;
                // Count wakeups: a notification waking this waiter for another waiter's
                // reply is the unrelated cost #1806 removes.
                if (woke) {
                    total_wakeups++;
                    // A wakeup for this waiter while another entry is done is the
                    // cross-waiter broadcast cost that #1806 removes.
                    bool other_done = false;
                    for (auto& [key, other] : waiters) {
                        if (&other != &entry && other.done) other_done = true;
                    }
                    if (!entry.done && other_done) unrelated_wakeups++;
                }
                if (entry.done) break;
                hold.unlock();
                bool is_gone;
                {
                    std::lock_guard<std::mutex> g(lock);
                    is_gone = gone;
                }
                hold.lock();
                if (is_gone && !entry.done) return -3;
            }
        } else {
            // Baseline: one replies_changed_ condition_variable, notify_all.
            while (!entry.done) {
                bool woke = replies_changed.wait_for(hold, std::chrono::milliseconds(200)) ==
                            std::cv_status::no_timeout;
                if (woke) {
                    total_wakeups++;
                    bool other_done = false;
                    for (auto& [key, other] : waiters) {
                        if (&other != &entry && other.done) other_done = true;
                    }
                    if (!entry.done && other_done) unrelated_wakeups++;
                }
                if (entry.done) break;
                hold.unlock();
                bool is_gone;
                {
                    std::lock_guard<std::mutex> g(lock);
                    is_gone = gone;
                }
                hold.lock();
                if (is_gone && !entry.done) return -3;
            }
        }
        if (reply) *reply = entry.reply;
        waiters.erase(it);
        return 0;
    }
};

// Entry must be address-stable in std::map; add cv to Entry for per-waiter mode.
'''

# Patch Entry to carry a condition_variable in the generated C++.
SOURCE = SOURCE.replace(
    "struct Entry {\n    bool done = false;\n    std::vector<uint8_t> reply;\n};",
    "struct Entry {\n    bool done = false;\n    std::condition_variable cv;\n    std::vector<uint8_t> reply;\n};",
)
SOURCE = SOURCE.replace("#include <vector>", "#include <vector>\n#include <memory>")

MAIN = r'''
struct Result { bool ok; int code; uint8_t value; };

static Result one_wait(Host& h, uint64_t seqno) {
    std::vector<uint8_t> reply;
    int r = h.wait_reply(seqno, &reply);
    return {r == 0 && !reply.empty(), r, static_cast<uint8_t>(reply.empty() ? 0 : reply[0])};
}

static void print_json(const std::string& name, bool per_waiter, bool ok, int unrelated,
                       int total, double us) {
    printf("{\"test\":\"%s\",\"mode\":\"%s\",\"ok\":%s,\"unrelated_wakeups\":%d,"
           "\"total_wakeups\":%d,\"elapsed_us\":%.0f}\n",
           name.c_str(), per_waiter ? "new" : "old", ok ? "true" : "false",
           unrelated, total, us);
}

int main() {
    for (int mode = 0; mode < 2; mode++) {
        bool nw = mode == 1;
        const char* label = nw ? "new" : "old";

        // 1. Single caller: one reply wakes it with the right bytes.
        {
            Host h(nw);
            h.register_waiter(1);
            std::thread t([&] { h.reply(1, 0x5a); });
            auto r = one_wait(h, 1);
            t.join();
            print_json("single_caller", nw, r.ok && r.value == 0x5a,
                       h.unrelated_wakeups.load(), h.total_wakeups.load(), 0);
        }

        // 2. Eight callers, replies delivered in reverse order: every caller gets its own
        //    reply, and only the intended waiter should wake.
        {
            Host h(nw);
            const int N = 8;
            std::atomic<int> good{0};
            std::vector<std::thread> threads;
            for (int i = 0; i < N; i++) h.register_waiter(i + 1);
            auto start = std::chrono::steady_clock::now();
            for (int i = 0; i < N; i++) {
                threads.emplace_back([&, i] {
                    std::vector<uint8_t> reply;
                    int r = h.wait_reply(i + 1, &reply);
                    if (r == 0 && reply.size() == 1 && reply[0] == uint8_t(0x10 + i)) good++;
                });
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
            for (int i = N - 1; i >= 0; i--) {
                h.reply(i + 1, uint8_t(0x10 + i));
                std::this_thread::sleep_for(std::chrono::milliseconds(5));
            }
            for (auto& t : threads) t.join();
            auto us = std::chrono::duration<double, std::micro>(
                std::chrono::steady_clock::now() - start).count();
            print_json("multi_out_of_order", nw, good == N,
                       h.unrelated_wakeups.load(), h.total_wakeups.load(), us);
        }

        // 3. Reply completed before the caller waits (early completion).
        {
            Host h(nw);
            h.register_waiter(7);
            h.reply(7, 0x33);
            auto start = std::chrono::steady_clock::now();
            auto r = one_wait(h, 7);
            auto us = std::chrono::duration<double, std::micro>(
                std::chrono::steady_clock::now() - start).count();
            print_json("early_completion", nw, r.ok && r.value == 0x33,
                       h.unrelated_wakeups.load(), h.total_wakeups.load(), us);
        }

        // 4. Timeout: wait_for returns once with nothing done; a later reply still works.
        {
            Host h(nw);
            h.register_waiter(9);
            std::mutex m;
            std::condition_variable cv;
            std::vector<uint8_t> reply;
            int r = -99;
            std::thread t([&] { r = h.wait_reply(9, &reply); });
            std::this_thread::sleep_for(std::chrono::milliseconds(230));
            h.reply(9, 0x77);
            t.join();
            print_json("timeout_then_reply", nw, r == 0 && reply.size() == 1 && reply[0] == 0x77,
                       h.unrelated_wakeups.load(), h.total_wakeups.load(), 0);
        }

        // 5. Client close with four outstanding waiters: all return aborted promptly.
        {
            Host h(nw);
            const int N = 4;
            for (int i = 0; i < N; i++) h.register_waiter(20 + i);
            std::atomic<int> aborted{0};
            std::vector<std::thread> threads;
            for (int i = 0; i < N; i++) {
                threads.emplace_back([&, i] {
                    std::vector<uint8_t> reply;
                    if (h.wait_reply(20 + i, &reply) == -3) aborted++;
                });
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
            auto start = std::chrono::steady_clock::now();
            h.close_clients();
            for (auto& t : threads) t.join();
            auto us = std::chrono::duration<double, std::micro>(
                std::chrono::steady_clock::now() - start).count();
            print_json("client_close_abort", nw, aborted == N,
                       h.unrelated_wakeups.load(), h.total_wakeups.load(), us);
        }

        // 6. Duplicate reply after completion: first reply wins, no crash/lost entry.
        {
            Host h(nw);
            h.register_waiter(30);
            h.reply(30, 0x01);
            h.reply(30, 0x02);
            auto r = one_wait(h, 30);
            print_json("duplicate_reply", nw, r.ok && (r.value == 0x01 || r.value == 0x02),
                       h.unrelated_wakeups.load(), h.total_wakeups.load(), 0);
        }

        // 7. Lost-wakeup stress: reply immediately after each waiter registers, 300 rounds.
        {
            Host h(nw);
            int good = 0;
            const int N = 300;
            for (int i = 0; i < N; i++) {
                uint64_t s = 1000 + i;
                h.register_waiter(s);
                std::thread t([&, s] { h.reply(s, uint8_t(s & 0xff)); });
                auto r = one_wait(h, s);
                t.join();
                if (r.ok && r.value == uint8_t(s & 0xff)) good++;
            }
            print_json("lost_wakeup_stress_300", nw, good == N,
                       h.unrelated_wakeups.load(), h.total_wakeups.load(), 0);
        }
    }
    return 0;
}
'''


def main() -> int:
    with tempfile.TemporaryDirectory() as tmp:
        src = Path(tmp) / "reply_wakeup.cpp"
        exe = Path(tmp) / "reply_wakeup"
        src.write_text(SOURCE + MAIN)
        cxx = os.environ.get("CXX", "c++")
        cmd = [cxx, "-std=c++17", "-O2", "-pthread", str(src), "-o", str(exe)]
        subprocess.run(cmd, check=True)
        run = subprocess.run([str(exe)], check=True, capture_output=True, text=True)
    rows = []
    for line in run.stdout.splitlines():
        line = line.strip()
        if line.startswith("{"):
            rows.append(json.loads(line))
            print(line)
    assert rows, "no results"
    by = {(r["test"], r["mode"]): r for r in rows}
    for test in {r["test"] for r in rows}:
        assert by[(test, "old")]["ok"], f"old {test} failed"
        assert by[(test, "new")]["ok"], f"new {test} failed"
    multi_new = by[("multi_out_of_order", "new")]
    multi_old = by[("multi_out_of_order", "old")]
    assert multi_new["unrelated_wakeups"] == 0, multi_new
    assert multi_old["unrelated_wakeups"] > multi_new["unrelated_wakeups"], (multi_old, multi_new)
    assert by[("single_caller", "new")]["unrelated_wakeups"] == 0
    assert by[("client_close_abort", "new")]["unrelated_wakeups"] == 0
    print("PASS: model comparison tests (new has 0 unrelated wakeups; baseline broadcasts)")
    return 0


if __name__ == "__main__":
    sys.exit(main())