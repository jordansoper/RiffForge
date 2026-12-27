#include "Wavetables.h"

#include <algorithm>
#include <cmath>
#include <complex>
#include <numbers>

#include "signalsmith-stretch/signalsmith-stretch.h"



namespace riff {
namespace {
constexpr float kPi = std::numbers::pi_v<float>;
constexpr int kOvertones = 512;
using Partials = std::array<std::complex<float>, kOvertones + 1>;  // as sine (real) and cosine (imaginary) amounts

float bell(float x) { return std::exp(-x * x); }

using Fft = signalsmith::linear::Pow2RealFFT<float>;

// The spectrum of a wave given as a function of its phase.
template <class F> Partials heard(F f) {
    constexpr size_t n = 2048;
    static Fft fft(n);
    std::array<float, n> x;
    std::array<std::complex<float>, n / 2> y;
    for (size_t i = 0; i < n; ++i) x[i] = f(static_cast<float>(i) / n);
    fft.fft(x.data(), y.data());
    Partials out{};
    for (size_t h = 1; h <= kOvertones; ++h) out[h] = {y[h].imag() * -2.f / n, y[h].real() * 2.f / n};
    return out;
}

// Shape `t` (0 to 1) of a table. The names are in Kotlin (model/Synth.kt).
Partials shape(int table, float t) {
    Partials p{};
    const auto each = [&](auto f) { for (int h = 1; h <= kOvertones; ++h) p[static_cast<size_t>(h)] = f(static_cast<float>(h), h); };
    const auto saw = [](float h) { return 2.f / (kPi * h); };
    switch (table) {
        case 0: {  // sine, triangle, saw, square
            const float at = t * 3.f;
            each([&](float h, int k) {
                const float shapes[4] = {k == 1 ? 1.f : 0.f, k & 1 ? 8.f / (kPi * kPi * h * h) * (k % 4 == 1 ? 1.f : -1.f) : 0.f, saw(h), k & 1 ? 2.f * saw(h) : 0.f};
                const int i = std::min(2, static_cast<int>(at));
                return shapes[i] + (at - static_cast<float>(i)) * (shapes[i + 1] - shapes[i]);
            });
            break;
        }
        case 1:  // a pulse that gets thin
            each([&](float h, int) { const float w = 0.5f - 0.46f * t; return std::complex<float>{saw(h) * (1.f - std::cos(2 * kPi * h * w)), saw(h) * std::sin(2 * kPi * h * w)}; });
            break;
        case 2:  // one overtone after another
            each([&](float h, int k) { return (k == 1 ? 0.6f : 0.f) + bell((h - 1.f - 15.f * t) / 0.8f); });
            break;
        case 3: {  // vowels: oo, oh, ah, eh, ee
            constexpr float at[5][3] = {{2.5f, 6, 19}, {4, 7, 20}, {6, 9, 21}, {4.5f, 15, 21}, {2.3f, 19, 26}};
            const float where = t * 4.f; const int i = std::min(3, static_cast<int>(where)); const float f = where - static_cast<float>(i);
            each([&](float h, int k) {
                float a = 0.15f;
                constexpr float strong[3] = {1.f, 0.6f, 0.35f};
                for (int q = 0; q < 3; ++q) a += 3.f * strong[q] * bell((h - (at[i][q] + f * (at[i + 1][q] - at[i][q]))) / (1.1f + 0.4f * static_cast<float>(q)));
                return a * saw(h) * std::sqrt(h) * (k & 1 ? 1.f : -1.f);
            });
            break;
        }
        case 4: {  // drawbars, pulled out one by one
            constexpr int bars[8] = {1, 2, 3, 4, 6, 8, 10, 12};
            for (int b = 0; b < 8; ++b) p[static_cast<size_t>(bars[b])] = std::clamp(t * 7.f - static_cast<float>(b) + 1.f, 0.f, 1.f) * (b ? 0.7f : 1.f);
            break;
        }
        case 5:  // glass: a few overtones far apart that come and go
            each([&](float h, int k) {
                constexpr int few[7] = {1, 3, 7, 11, 16, 23, 31};
                for (int q = 0; q < 7; ++q) if (k == few[q]) return (q ? 0.55f : 1.f) * (0.5f + 0.5f * std::cos(2 * kPi * (t * (0.5f + 0.35f * static_cast<float>(q)) + 0.17f * static_cast<float>(q * q)))) / std::sqrt(h * 0.5f + 0.5f);
                return 0.f;
            });
            break;
        case 6:  // a saw with a peak that climbs
            each([&](float h, int) { const float peak = std::exp2(5.f * t); return saw(h) * (1.f / (1.f + std::pow(h / (peak * 1.5f), 4.f)) + 3.f * bell((h - peak) / (0.4f + 0.2f * peak))); });
            break;
        case 7:  // a sine folded over again and again
            p = heard([&](float x) { return std::sin((1.f + 7.f * t) * kPi / 2 * std::sin(2 * kPi * x)); });
            break;
        case 8:  // a sine pushed ever further ahead by itself
            p = heard([&](float x) { return std::sin(2 * kPi * x + 3.2f * t * std::sin(2 * kPi * x) + 1.6f * t * t * std::sin(6 * kPi * x)); });
            break;
        default:  // steps: a staircase that gets coarser
            p = heard([&](float x) { const float n = std::exp2(5.f - 4.f * t), y = std::sin(2 * kPi * x) * 0.6f + 0.4f * std::sin(4 * kPi * x); return std::round(y * n) / n; });
            break;
    }
    return p;
}
}  // namespace

std::array<Wavetable, Wavetable::kTables> Wavetable::make() {
    std::array<Wavetable, kTables> all;
    std::vector<std::complex<float>> bins(kLongest / 2);
    std::vector<float> x(kLongest);
    Fft fft;
    for (int t = 0; t < kTables; ++t) for (int f = 0; f < kFrames; ++f) {
        const Partials p = shape(t, static_cast<float>(f) / (kFrames - 1));
        for (int level = kLevels - 1; level >= 0; --level) {
            const auto n = static_cast<size_t>(length(level));
            fft.resize(n);
            std::fill(bins.begin(), bins.end(), std::complex<float>{});
            for (size_t h = 1; h <= static_cast<size_t>(kOvertones >> level); ++h) bins[h] = {p[h].imag() * 0.5f, p[h].real() * -0.5f};
            fft.ifft(bins.data(), x.data());
            all[static_cast<size_t>(t)].mWaves[static_cast<size_t>(level)][static_cast<size_t>(f)].assign(x.begin(), x.begin() + static_cast<std::ptrdiff_t>(n));
        }
        // Equally loud, as far as peaks leave room for it.
        float peak = 1e-6f, power = 0.f;
        for (float v : x) { peak = std::max(peak, std::fabs(v)); power += v * v; }
        const float gain = std::min(1.6f / peak, 0.58f / std::sqrt(power / kLongest + 1e-9f));  // 0.58 is what a saw has
        for (auto& level : all[static_cast<size_t>(t)].mWaves) for (float& v : level[static_cast<size_t>(f)]) v *= gain;
    }
    return all;
}

namespace { const std::array<Wavetable, Wavetable::kTables>* gTables = nullptr; }

void Wavetable::prepare() { static const auto all = make(); gTables = &all; }
const Wavetable& Wavetable::get(int table) noexcept { return (*gTables)[static_cast<size_t>(std::clamp(table, 0, kTables - 1))]; }

Wavetable::Look Wavetable::look(float position, float step) const noexcept {
    int level = 0;
    while (level < kLevels - 1 && step * static_cast<float>(kOvertones >> level) > 0.48f) ++level;
    const float at = std::clamp(position, 0.f, 1.f) * (kFrames - 1);
    const int k = std::min(kFrames - 2, static_cast<int>(at));
    const auto& waves = mWaves[static_cast<size_t>(level)];
    const int n = length(level);
    return {waves[static_cast<size_t>(k)].data(), waves[static_cast<size_t>(k) + 1].data(), at - static_cast<float>(k), static_cast<float>(n), n - 1};
}

}  // namespace riff
