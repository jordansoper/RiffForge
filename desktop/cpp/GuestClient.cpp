#include "GuestClient.h"

#include <algorithm>
#include <chrono>
#include <thread>
#include <utility>

namespace riff {

void GuestClient::ask(const GuestTime& time, const GuestNotes* notes, const std::array<float, kKnobs>& knobs, const float* l, const float* r, int frames) noexcept {
    auto& w = **mWire;
    mAsked = false;
    const uint32_t at = w.asked.load(std::memory_order_relaxed);
    if (!w.ready.load(std::memory_order_acquire) || w.answered.load(std::memory_order_acquire) != at) { mMissed = true; return; }
    int n = 0;
    const auto add = [&](const GuestNote& note) { if (n < Wire::kNotes) w.note[n++] = note; };
    if (std::exchange(mMissed, false)) add({0, GuestNote::Hush, 0, 0.f});
    for (int k = 0; k < kKnobs; ++k) {
        const auto i = static_cast<size_t>(k);
        const float v = knobs[i];
        if (v == mKnown[i]) continue;
        mKnown[i] = v;
        if (v >= 0.f && v != mOwn[i].load(std::memory_order_acquire)) add({0, GuestNote::Knob, k, v});
    }
    if (notes) for (int i = 0; i < notes->count; ++i) add(notes->all[static_cast<size_t>(i)]);
    w.notes = n;
    w.frames = frames;
    w.playing = time.playing; w.offline = mOffline;
    w.numerator = time.numerator; w.denominator = time.denominator;
    w.bpm = time.bpm; w.beat = time.beat; w.bar = time.bar;
    std::copy_n(l, frames, w.sound[0]); std::copy_n(r, frames, w.sound[1]);
    w.asked.store(at + 1, std::memory_order_release);
    mWire->ring();
    mAsked = true;
}

bool GuestClient::answer(float* l, float* r, int frames) noexcept {
    using Clock = std::chrono::steady_clock;
    if (!std::exchange(mAsked, false)) return false;
    auto& w = **mWire;
    const uint32_t at = w.asked.load(std::memory_order_relaxed);
    // Most answer within a fraction of a millisecond. One that hangs costs this wait once: it is not asked again until it has answered.
    const auto begun = Clock::now(), until = begun + (mOffline ? std::chrono::milliseconds(10000) : std::chrono::milliseconds(10));
    for (int i = 0; w.answered.load(std::memory_order_acquire) != at; ++i) {
        if (i % 16 != 15) { std::this_thread::yield(); continue; }
        const auto now = Clock::now();
        if (now >= until) { mMissed = true; mLate.fetch_add(1, std::memory_order_relaxed); return false; }
        if (now - begun > std::chrono::microseconds(200)) std::this_thread::sleep_for(std::chrono::microseconds(30));
    }
    std::copy_n(w.sound[0], frames, l); std::copy_n(w.sound[1], frames, r);
    return true;
}

}  // namespace riff
