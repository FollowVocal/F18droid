// SPDX-License-Identifier: GPL-3.0-or-later
//
// Host state-machine test for the R116.9-F input investigation.
// It mirrors the baseline PanelView pointer-slot mapping (1197) and the proposed
// bounded cleanup rules, and drives the REAL kernel/hid_format.h touch state and
// iOS-18 packer at the Guest boundary. No Android framework, device or ADB is used.
//
// Build:
//   clang++ -std=gnu++20 -Wall -Wextra -Werror -fsanitize=address,undefined -I. \
//     tests/host/inputlifetest.cpp -o build/host/inputlifetest

#include "kernel/hid_format.h"

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

using namespace hidfmt;

static int failures;
static int checks;
#define CHECK(cond, ...) do { ++checks; if (!(cond)) { ++failures; \
    std::printf("FAIL: " __VA_ARGS__); std::printf("\n"); } } while (0)

static constexpr int kAndroidSlots = 5;
static constexpr int kSynthetic = -2;
static constexpr int kLink = 1;

struct TouchEvent {
    int pointerId;
    int action;    // 0 DOWN, 1 MOVE, 2 UP, 3 CANCEL
    float x, y;
};

struct WireEvent {
    int finger;
    int phase;
    float x, y;
    int source;
};

// ---- Android side: faithful model of PanelView.fingerOf/touch (baseline) ----
// Source lines: app/src/dev/idroid/panel/PanelView.java
//   fingerOf 826-836, touch 1077-1145, cancelContacts 369-382.
struct AndroidPanelModel {
    int pointerOfFinger[kAndroidSlots];
    float fingerX[kAndroidSlots], fingerY[kAndroidSlots];
    bool candidate;  // false = 1197 baseline; true = proposed bounded cleanup
    std::vector<WireEvent> wire;
    int anomalies = 0;

    explicit AndroidPanelModel(bool cand) : candidate(cand) {
        for (int i = 0; i < kAndroidSlots; ++i) {
            pointerOfFinger[i] = -1;
            fingerX[i] = fingerY[i] = 0.5f;
        }
    }

    int fingerOf(int id, bool assign) {
        for (int f = 0; f < kAndroidSlots; ++f)
            if (pointerOfFinger[f] == id) return f;
        if (assign) {
            for (int f = 0; f < kAndroidSlots; ++f)
                if (pointerOfFinger[f] == -1) {
                    pointerOfFinger[f] = id;
                    return f;
                }
        }
        return -1;
    }

    void send(int f, int phase, float x, float y) {
        fingerX[f] = x;
        fingerY[f] = y;
        wire.push_back({f, phase, x, y, kLink});
    }

    // Cancels every real Android pointer slot, but leaves the back-gesture SYNTHETIC slot.
    void cancelAllReal() {
        for (int f = 0; f < kAndroidSlots; ++f) {
            if (pointerOfFinger[f] == -1 || pointerOfFinger[f] == kSynthetic) continue;
            send(f, 3, fingerX[f], fingerY[f]);
            pointerOfFinger[f] = -1;
        }
    }

    // One MotionEvent with actionIndex i and pointer count pc; eventPointerIds are the
    // IDs carried by ACTION_CANCEL (real log has pc=3 ids=[0,1,2]).
    void motion(int action, int actionIndex, const int* ids, int pc, float x, float y) {
        switch (action) {
            case 0:  // ACTION_DOWN
            case 5: {  // ACTION_POINTER_DOWN
                int f = fingerOf(ids[actionIndex], true);
                if (f >= 0) send(f, 0, x, y);
                break;
            }
            case 1:  // ACTION_MOVE
                for (int i = 0; i < pc; ++i) {
                    int f = fingerOf(ids[i], false);
                    if (f >= 0) send(f, 1, x, y);
                }
                break;
            case 2:  // ACTION_UP
            case 6: {  // ACTION_POINTER_UP
                int id = ids[actionIndex];
                int f = fingerOf(id, false);
                if (f >= 0) {
                    send(f, 2, x, y);
                    pointerOfFinger[f] = -1;
                } else {
                    ++anomalies;
                }
                if (candidate && action == 2) {
                    // A final ACTION_UP means Android has no remaining pointers. Any slot
                    // still mapped is stale (e.g. an earlier UP carried the wrong ID).
                    cancelAllReal();
                }
                break;
            }
            case 3:  // ACTION_CANCEL
                for (int i = 0; i < pc; ++i) {
                    int f = fingerOf(ids[i], false);
                    if (f >= 0) {
                        send(f, 3, x, y);
                        pointerOfFinger[f] = -1;
                    } else {
                        ++anomalies;
                    }
                }
                if (candidate) cancelAllReal();
                break;
            default:
                break;
        }
    }

    // Lifecycle cleanup: proposed candidate calls cancelAllReal() from surfaceDestroyed,
    // onDetachedFromWindow, onWindowFocusChanged(false), and main-thread onPause/onConnection.
    void lifecycleCancel() {
        if (candidate) cancelAllReal();
    }
};

// ---- Guest side: model of kernel/iokit.cpp input_from_host/touch_from_host ----
// Source lines: kernel/iokit.cpp 1922-1941 and 2210-2241. The actual transition and
// packer functions from kernel/hid_format.h are called.
struct GuestModel {
    TouchFinger state[kMaxFingers];
    int source[kMaxFingers];
    int packFailures = 0;
    int cancelEntries = 0;
    int downCount = 0;

    GuestModel() { std::memset(source, 0, sizeof source); }

    int active() const {
        int n = 0;
        for (int i = 0; i < static_cast<int>(kMaxFingers); ++i) if (state[i].down) ++n;
        return n;
    }

    void deliver(const WireEvent& e) {
        if (e.source != kLink) return;
        if (e.finger < 0 || e.finger >= kAndroidSlots) return;
        if (e.phase == 0) {
            // input_from_host: a new DOWN for a finger already down first emits CANCEL.
            if (state[e.finger].down) deliver({e.finger, 3, state[e.finger].x, state[e.finger].y, kLink});
            source[e.finger] = e.source;
        } else if (source[e.finger] != e.source) {
            return;
        }
        uint8_t entry[kTouchEntryMax];
        const float rimX = 2.0f / 25.4f * 460.0f / 1200.0f;
        const float rimY = 2.0f / 25.4f * 460.0f / 2608.0f;
        if (!touch_state_update(state, e.finger, e.phase, e.x, e.y, rimX, rimY)) return;
        size_t n = touch_entry18(state, e.finger, e.phase, 123456789ULL, 0x42ULL, entry, sizeof entry);
        if (!n) { ++packFailures; return; }
        EventHeader h{};
        std::memcpy(&h, entry, sizeof h);
        Digitizer18 hand{};
        std::memcpy(&hand, entry + kHeaderSize, sizeof hand);
        CHECK(h.event_count >= 1u, "event header must have at least the hand");
        // The hand event carries the transition mask; CANCEL must include kEventCancel.
        if (e.phase == 3) {
            CHECK((hand.event_mask & kEventCancel) != 0, "CANCEL entry must carry kEventCancel");
            CHECK((hand.event_mask & kEventRange) != 0 && (hand.event_mask & kEventTouch) != 0,
                  "CANCEL entry must carry Range|Touch");
            ++cancelEntries;
        }
        if (e.phase == 0) ++downCount;
    }

    void host_disconnected() {
        // input_from_host(kDisconnected): every finger down from this source is cancelled.
        for (int i = 0; i < static_cast<int>(kMaxFingers); ++i) {
            if (state[i].down && source[i] == kLink) {
                uint8_t entry[kTouchEntryMax];
                touch_state_update(state, i, 3, state[i].x, state[i].y, 1, 1);
                size_t n = touch_entry18(state, i, 3, 1ULL, 0x42ULL, entry, sizeof entry);
                if (!n) ++packFailures;
                else ++cancelEntries;
            }
        }
    }
};

static void feed(AndroidPanelModel& panel, GuestModel& guest) {
    for (const auto& e : panel.wire) guest.deliver(e);
}

int main() {
    const int id0[] = {0};
    const int id1[] = {1};
    const int id012[] = {0, 1, 2};

    // 1. Normal DOWN -> MOVE -> UP.
    {
        AndroidPanelModel p(false); GuestModel g;
        p.motion(0, 0, id0, 1, 0.2f, 0.2f);
        p.motion(1, 0, id0, 1, 0.3f, 0.3f);
        p.motion(2, 0, id0, 1, 0.3f, 0.3f);
        feed(p, g);
        CHECK(g.active() == 0, "normal DOWN->MOVE->UP must leave no active finger (got %d)", g.active());
        CHECK(g.downCount == 1, "normal sequence must send exactly one DOWN");
        CHECK(g.packFailures == 0, "packer must not fail");
    }

    // 2. DOWN -> CANCEL clears the active finger.
    {
        AndroidPanelModel p(false); GuestModel g;
        p.motion(0, 0, id0, 1, 0.5f, 0.5f);
        p.motion(3, 0, id0, 1, 0.5f, 0.5f);
        feed(p, g);
        CHECK(g.active() == 0, "DOWN->CANCEL must leave no active finger");
        CHECK(g.cancelEntries == 1, "exactly one Guest CANCEL expected");
    }

    // 3. Two-finger DOWN -> POINTER_UP -> UP.
    {
        AndroidPanelModel p(false); GuestModel g;
        int ids2[] = {0, 1};
        p.motion(0, 0, id0, 1, 0.2f, 0.2f);
        p.motion(5, 1, ids2, 2, 0.8f, 0.8f);  // POINTER_DOWN actionIndex 1 adds pointer id 1
        p.motion(6, 0, ids2, 2, 0.2f, 0.2f);  // POINTER_UP actionIndex 0 lifts pointer id 0
        p.motion(2, 0, id1, 1, 0.8f, 0.8f);
        feed(p, g);
        CHECK(g.active() == 0, "multi-touch pointer-up/up must leave no active finger");
    }

    // 4. The real log sequence: DOWN id=0, then UP id=1 (same downTime).
    {
        AndroidPanelModel p(false); GuestModel g;
        p.motion(0, 0, id0, 1, 0.2f, 0.2f);
        p.motion(2, 0, id1, 1, 0.2f, 0.2f);
        feed(p, g);
        CHECK(p.anomalies == 1, "baseline must record one unmatched UP");
        CHECK(g.active() == 1, "baseline drops UP id=1 and leaves Guest finger active");
    }

    // 5. Proposed bounded cleanup: same anomalous sequence must end with no active finger.
    {
        AndroidPanelModel p(true); GuestModel g;
        p.motion(0, 0, id0, 1, 0.2f, 0.2f);
        p.motion(2, 0, id1, 1, 0.2f, 0.2f);
        feed(p, g);
        CHECK(g.active() == 0, "candidate must release stale finger after final UP mismatch");
    }

    // 6. Repeated DOWN id0 -> UP id1 accumulates stuck Guest fingers in baseline.
    //    This demonstrates a concrete mechanism for multiple simultaneous key previews:
    //    each mismatch leaves one Guest finger down; a later DOWN id=0 reuses slot 0 only,
    //    while id=1/2/... would consume new slots (below).
    {
        AndroidPanelModel p(false); GuestModel g;
        for (int k = 0; k <= kAndroidSlots; ++k) {
            int idk[] = {k};
            p.motion(0, 0, idk, 1, 0.1f + 0.1f * k, 0.5f);
            int next[] = {k + 1};
            p.motion(2, 0, next, 1, 0.1f + 0.1f * k, 0.5f);
            feed(p, g);
        }
        CHECK(g.active() == kAndroidSlots, "baseline mismatch storm must fill all 5 Guest slots (got %d)", g.active());
    }
    {
        AndroidPanelModel p(true); GuestModel g;
        for (int k = 0; k <= kAndroidSlots; ++k) {
            int idk[] = {k};
            p.motion(0, 0, idk, 1, 0.1f + 0.1f * k, 0.5f);
            int next[] = {k + 1};
            p.motion(2, 0, next, 1, 0.1f + 0.1f * k, 0.5f);
            feed(p, g);
        }
        CHECK(g.active() == 0, "candidate mismatch storm must leave 0 active fingers (got %d)", g.active());
    }

    // 7. Real log 3-pointer CANCEL after DOWN id=0: mapped slot is cancelled; no new slot.
    {
        AndroidPanelModel p(false); GuestModel g;
        p.motion(0, 0, id0, 1, 0.4f, 0.4f);
        p.motion(3, 0, id012, 3, 0.4f, 0.4f);
        feed(p, g);
        CHECK(g.active() == 0, "3-pointer CANCEL after DOWN id=0 must clear active finger");
        CHECK(p.anomalies == 2, "ids 1 and 2 were never mapped; baseline records two unmatched IDs on CANCEL");
    }

    // 8. CANCEL that carries only an unknown pointer while slot 0 (id 0) is active.
    //    Baseline leaves slot 0 active forever; candidate cancels all remaining real slots.
    {
        AndroidPanelModel p(false); GuestModel g;
        p.motion(0, 0, id0, 1, 0.4f, 0.4f);
        p.motion(3, 0, id1, 1, 0.4f, 0.4f);
        feed(p, g);
        CHECK(g.active() == 1, "baseline leaves slot 0 active when CANCEL only names id=1");
    }
    {
        AndroidPanelModel p(true); GuestModel g;
        p.motion(0, 0, id0, 1, 0.4f, 0.4f);
        p.motion(3, 0, id1, 1, 0.4f, 0.4f);
        feed(p, g);
        CHECK(g.active() == 0, "candidate cancels unmapped-slot residue on ACTION_CANCEL");
    }

    // 9. Lifecycle pause / surface destruction with a finger down (no Android UP/CANCEL):
    //    baseline only clears local array on link loss; candidate emits CANCEL on lifecycle.
    {
        AndroidPanelModel p(false); GuestModel g;
        p.motion(0, 0, id0, 1, 0.5f, 0.5f);
        p.lifecycleCancel();
        feed(p, g);
        CHECK(g.active() == 1, "baseline lifecycle teardown leaves Guest finger active");
    }
    {
        AndroidPanelModel p(true); GuestModel g;
        p.motion(0, 0, id0, 1, 0.5f, 0.5f);
        p.lifecycleCancel();
        feed(p, g);
        CHECK(g.active() == 0, "candidate lifecycle teardown must emit CANCEL");
    }

    // 10. Link disconnect while Guest finger is down: kernel itself emits CANCEL per finger.
    {
        AndroidPanelModel p(false); GuestModel g;
        p.motion(0, 0, id0, 1, 0.5f, 0.5f);
        feed(p, g);
        CHECK(g.active() == 1, "precondition: one Guest finger active before disconnect");
        g.host_disconnected();
        CHECK(g.active() == 0, "kernel kDisconnected cleanup must cancel active fingers");
        CHECK(g.cancelEntries == 1, "disconnect must produce one CANCEL entry");
    }

    // 11. Duplicate DOWN on the same slot: kernel emits CANCEL then DOWN, still one active.
    {
        AndroidPanelModel p(false); GuestModel g;
        p.motion(0, 0, id0, 1, 0.2f, 0.2f);
        p.motion(2, 0, id1, 1, 0.2f, 0.2f);  // lost UP leaves slot 0 down
        p.motion(0, 0, id0, 1, 0.5f, 0.5f);  // new DOWN reuses slot 0
        feed(p, g);
        CHECK(g.active() == 1, "duplicate DOWN must result in exactly one active finger");
        CHECK(g.cancelEntries == 1, "duplicate DOWN must generate one implicit CANCEL before new DOWN");
    }

    // 12. Back-gesture SYNTHETIC slot must not be cancelled by a real-touch CANCEL.
    {
        AndroidPanelModel p(true); GuestModel g;
        // Occupy slot 0 with SYNTHETIC as backStart() does, slot 1 with real id 0.
        p.pointerOfFinger[0] = kSynthetic;
        p.send(0, 0, 0.0f, 0.5f);
        p.motion(0, 0, id0, 1, 0.5f, 0.5f);
        int ids[] = {0};
        p.motion(3, 0, ids, 1, 0.5f, 0.5f);
        feed(p, g);
        CHECK(g.state[0].down, "SYNTHETIC back-gesture finger must remain active after real touch CANCEL");
        CHECK(!g.state[1].down, "real finger slot must be cancelled");
    }

    // 13. Proposed model: repeated DOWN/CANCEL storm leaves zero active fingers.
    {
        AndroidPanelModel p(true); GuestModel g;
        for (int i = 0; i < 100; ++i) {
            p.motion(0, 0, id0, 1, 0.1f, 0.1f);
            p.motion(3, 0, id012, 3, 0.1f, 0.1f);
            p.motion(0, 0, id0, 1, 0.2f, 0.2f);
            p.motion(2, 0, id1, 1, 0.2f, 0.2f);
            feed(p, g);
            p.wire.clear();
        }
        CHECK(g.active() == 0, "candidate must leave no active finger after 100 anomaly cycles");
        CHECK(g.packFailures == 0, "all packed entries must be valid");
    }

    std::printf("inputlifetest: %d checks, %d failures\n", checks, failures);
    if (failures) return 1;
    std::printf("inputlifetest: all checks passed (TouchFinger state + iOS18 packer; baseline 1197 vs candidate cleanup model)\n");
    return 0;
}