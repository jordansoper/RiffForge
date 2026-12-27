#pragma once
#include <atomic>
#include <memory>
#include <string>

#include "guest/Wire.h"

namespace riff {

// The engine's end of a plug-in that runs in a program of its own (guest/main.cpp).
class GuestClient final : public Guest {
public:
    GuestClient(const std::string& name, bool plays, bool offline) : mWire(SharedWire::make(name)), mPlays(plays), mOffline(offline) {
        for (auto& k : mOwn) k.store(-2.f, std::memory_order_relaxed);
        mKnown.fill(-2.f);
    }
    void ask(const GuestTime& time, const GuestNotes* notes, const std::array<float, kKnobs>& knobs, const float* l, const float* r, int frames) noexcept override;
    bool answer(float* l, float* r, int frames) noexcept override;
    void rest() noexcept override { mMissed = true; }
    int latency() const noexcept override { return (*mWire)->ready.load(std::memory_order_acquire) ? (*mWire)->latency.load(std::memory_order_relaxed) : 0; }
    bool plays() const noexcept override { return mPlays; }

    // The plug-in has this already, so there is no need to tell it. Before the engine hears of it.
    void own(int knob, float value) noexcept { if (knob >= 0 && knob < kKnobs) mOwn[static_cast<size_t>(knob)].store(value, std::memory_order_release); }
    // Whether the plug-in has been started.
    bool ready() const noexcept { return (*mWire)->ready.load(std::memory_order_acquire) != 0; }
    // Blocks it did not answer in time.
    int late() const noexcept { return mLate.load(std::memory_order_relaxed); }

private:
    std::unique_ptr<SharedWire> mWire;
    const bool mPlays, mOffline;
    std::array<std::atomic<float>, kKnobs> mOwn;
    std::array<float, kKnobs> mKnown;
    bool mAsked = false, mMissed = false;
    std::atomic<int> mLate{0};
};

}  // namespace riff
