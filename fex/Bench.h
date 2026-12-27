#pragma once
// Plays an instrument into an effect, both of them Windows plug-ins in Wine, and measures whether they keep up.
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <vector>

#include "../desktop/cpp/GuestClient.h"

namespace riff {

class Bench {
public:
    struct Part {
        std::array<std::atomic<uint32_t>, 401> bins{};  // blocks, by the hundredths of their time that they took
        std::atomic<float> worst{0.f};
        void add(float share) noexcept {
            const auto at = static_cast<size_t>(std::clamp(share * 100.f, 0.f, 400.f));
            bins[at].store(bins[at].load(std::memory_order_relaxed) + 1, std::memory_order_relaxed);
            if (share > worst.load(std::memory_order_relaxed)) worst.store(share, std::memory_order_relaxed);
        }
        // What this share of the blocks stays below, in hundredths of their time.
        double below(double share) const {
            uint64_t all = 0, sum = 0;
            for (const auto& b : bins) all += b;
            for (size_t i = 0; i < bins.size(); ++i) if ((sum += bins[i]) >= static_cast<uint64_t>(std::ceil(static_cast<double>(all) * share)) && all) return static_cast<double>(i + 1);
            return 0;
        }
    };
    Bench(GuestClient* plays, GuestClient* effect, double rate) : mPlays(plays), mEffect(effect), mRate(rate) {}

    // Audio thread.
    void render(float* out, int frames, int channels) noexcept {
        for (int at = 0; at < frames; at += kMaxBlock) block(out + at * channels, std::min(kMaxBlock, frames - at), channels);
    }
    Part both, plays, effect;
    std::atomic<uint32_t> blocks{0}, gaps{0};  // a gap is a block that one of them did not answer
    std::atomic<double> seconds{0.0};

private:
    using Clock = std::chrono::steady_clock;
    void block(float* out, int n, int channels) noexcept {
        std::array<float, kMaxBlock> l{}, r{};
        mNotes.count = 0;
        // A new chord twice a second.
        const auto half = static_cast<int64_t>(mRate / 2);
        if (mFrame / half != mChord) {
            static constexpr int kRoots[] = {45, 41, 48, 43};
            for (const int up : {0, 7, 12, 16}) {
                if (mChord >= 0) mNotes.add(0, GuestNote::Off, kRoots[mChord / 4 % 4] + up, 0.f);
                mNotes.add(0, GuestNote::On, kRoots[mFrame / half / 4 % 4] + up, 0.8f);
            }
            mChord = mFrame / half;
        }
        const GuestTime time{120.0, static_cast<double>(mFrame) / mRate * 2.0, 0.0, 4, 4, true};
        std::array<float, Guest::kKnobs> knobs; knobs.fill(-1.f);
        const auto a = Clock::now();
        mPlays->ask(time, &mNotes, knobs, l.data(), r.data(), n);
        const bool first = mPlays->answer(l.data(), r.data(), n);
        const auto b = Clock::now();
        mEffect->ask(time, nullptr, knobs, l.data(), r.data(), n);
        const bool second = mEffect->answer(l.data(), r.data(), n);
        const auto c = Clock::now();
        const float has = static_cast<float>(n / mRate);
        const auto share = [has](auto d) { return std::chrono::duration<float>(d).count() / has; };
        plays.add(share(b - a)); effect.add(share(c - b)); both.add(share(c - a));
        if (!first || !second) gaps.fetch_add(1, std::memory_order_relaxed);
        for (int i = 0; i < n; ++i) for (int k = 0; k < channels; ++k) out[i * channels + k] = 0.4f * std::clamp(k & 1 ? r[static_cast<size_t>(i)] : l[static_cast<size_t>(i)], -1.f, 1.f);
        mFrame += n;
        blocks.fetch_add(1, std::memory_order_relaxed);
        seconds.store(static_cast<double>(mFrame) / mRate, std::memory_order_relaxed);
    }
    GuestClient* mPlays;
    GuestClient* mEffect;
    const double mRate;
    int64_t mFrame = 0, mChord = -1;
    GuestNotes mNotes;
};

}  // namespace riff
