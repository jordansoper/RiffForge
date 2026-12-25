#pragma once
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <complex>
#include <memory>

namespace riff {

// The latest sound of one channel, left by the audio thread for whoever wants to look at it.
class Spectrum {
public:
    static constexpr int kSize = 4096;
    static constexpr float kSilent = -120.f;

    void watch(int channel) noexcept { mChannel.store(channel, std::memory_order_relaxed); }
    int watched() const noexcept { return mChannel.load(std::memory_order_relaxed); }
    // Audio thread. Null for silence.
    void push(const float* l, const float* r, int n) noexcept {
        uint32_t at = mAt.load(std::memory_order_relaxed);
        for (int i = 0; i < n; ++i) mRing[at++ % kSize].store(l ? 0.5f * (l[i] + r[i]) : 0.f, std::memory_order_relaxed);
        mAt.store(at, std::memory_order_release);
    }
    // The loudest pitch in each of `count` equal steps, by ear, from 20 Hz to 20 kHz: dB, 0 for a full-scale sine. Any one other thread.
    void read(float sr, float* out, int count) const {
        const auto x = std::make_unique<std::array<std::complex<float>, kSize>>();
        const uint32_t at = mAt.load(std::memory_order_acquire);
        for (uint32_t i = 0; i < kSize; ++i) {
            uint32_t to = 0;
            for (uint32_t b = 1, k = i; b < kSize; b <<= 1, k >>= 1) to = to << 1 | (k & 1);
            (*x)[to] = mRing[(at + i) % kSize].load(std::memory_order_relaxed) * (0.5f - 0.5f * std::cos(6.2831853f * static_cast<float>(i) / kSize));
        }
        for (uint32_t half = 1; half < kSize; half <<= 1)
            for (uint32_t k = 0; k < half; ++k) {
                const auto turn = std::polar(1.f, -3.14159265f * static_cast<float>(k) / static_cast<float>(half));
                for (uint32_t i = k; i < kSize; i += half << 1) { const auto a = (*x)[i], b = (*x)[i + half] * turn; (*x)[i] = a + b; (*x)[i + half] = a - b; }
            }
        const auto level = [&](int bin) { return std::abs((*x)[static_cast<size_t>(std::clamp(bin, 1, kSize / 2 - 1))]) * 4.f / kSize; };
        for (int i = 0; i < count; ++i) {
            const auto bin = [&](float step) { return 20.f * std::pow(1000.f, step / static_cast<float>(count)) * kSize / sr; };
            const float from = bin(static_cast<float>(i)), to = bin(static_cast<float>(i + 1));
            float most = 0.f;
            if (to - from < 1.f) { const float mid = 0.5f * (from + to); const int b = static_cast<int>(mid); most = level(b) + (mid - static_cast<float>(b)) * (level(b + 1) - level(b)); }
            else for (int b = static_cast<int>(from + 0.5f); b <= static_cast<int>(to); ++b) most = std::max(most, level(b));
            out[i] = std::max(kSilent, 20.f * std::log10(most + 1e-9f));
        }
    }

private:
    std::array<std::atomic<float>, kSize> mRing{};
    std::atomic<uint32_t> mAt{0};
    std::atomic<int> mChannel{-1};
};

}  // namespace riff
