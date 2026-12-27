#include "Room.h"

#include <algorithm>
#include <cmath>
#include <stdexcept>

#include "signalsmith-stretch/signalsmith-stretch.h"

namespace riff {
namespace {
using Fft = signalsmith::linear::Pow2RealFFT<float>;
using Bin = std::complex<float>;

std::vector<float> resampled(const std::vector<float>& x, double from, double to, size_t most) {
    if (from == to) return {x.begin(), x.begin() + static_cast<std::ptrdiff_t>(std::min(x.size(), most))};
    const double step = from / to, reach = 16.0 * std::max(1.0, step), cut = std::min(1.0, to / from);
    std::vector<float> y(std::min(most, static_cast<size_t>(static_cast<double>(x.size()) / step) + 1));
    for (size_t i = 0; i < y.size(); ++i) {
        const double at = static_cast<double>(i) * step;
        double sum = 0.0;
        for (auto k = static_cast<int64_t>(std::ceil(at - reach)); k <= static_cast<int64_t>(at + reach); ++k) {
            if (k < 0 || k >= static_cast<int64_t>(x.size())) continue;
            const double t = at - static_cast<double>(k), u = 3.14159265358979 * t * cut;
            sum += x[static_cast<size_t>(k)] * (std::fabs(u) < 1e-9 ? 1.0 : std::sin(u) / u) * (0.5 + 0.5 * std::cos(3.14159265358979 * t / reach)) * cut;
        }
        y[i] = static_cast<float>(sum * step);  // as loud at any rate
    }
    return y;
}
}  // namespace

// Convolution with a stretch of the impulse, in blocks of one size. The result of a block is due as the next begins,
// `lead` blocks into the impulse, so with a lead of two there is a whole block of time to work it out.
struct Room::Part {
    int size, lead, parts, bins, steps;
    Fft fft;
    std::array<std::vector<Bin>, 2> impulse, sum;
    std::array<std::vector<Bin>, 2> spectra;  // of the input, newest at `at`
    std::array<std::vector<float>, 2> in, out, next;
    std::vector<float> time;
    std::vector<float> level;  // of each part of the impulse
    int fill = 0, at = 0, step = 0, held = 0;  // `held`: how many of the spectra are of this sound
    float length = -1.f;
    double blockSeconds;

    Part(int size, int lead, const std::array<std::vector<float>, 2>& h, size_t from, size_t to, double rate, int steps)
        : size(size), lead(lead), parts(std::max(1, static_cast<int>((to - from + static_cast<size_t>(size) - 1) / static_cast<size_t>(size)))), bins(size + 1), steps(steps), blockSeconds(size / rate) {
        fft.resize(static_cast<size_t>(size) * 2);
        time.assign(static_cast<size_t>(size) * 2, 0.f);
        level.assign(static_cast<size_t>(parts), 1.f);
        std::vector<Bin> one(static_cast<size_t>(size) + 1);
        for (size_t c = 0; c < 2; ++c) {
            impulse[c].assign(static_cast<size_t>(parts) * static_cast<size_t>(bins), {});
            spectra[c] = impulse[c];
            sum[c].assign(static_cast<size_t>(bins), {});
            in[c].assign(static_cast<size_t>(size) * 2, 0.f);
            out[c].assign(static_cast<size_t>(size), 0.f); next[c] = out[c];
            for (int p = 0; p < parts; ++p) {
                std::fill(time.begin(), time.end(), 0.f);
                for (size_t i = 0; i < static_cast<size_t>(size); ++i) { const size_t k = from + static_cast<size_t>(p) * static_cast<size_t>(size) + i; if (k < to && k < h[c].size()) time[i] = h[c][k]; }
                forward(time.data(), &impulse[c][static_cast<size_t>(p) * static_cast<size_t>(bins)]);
            }
        }
    }
    // The library packs the highest bin beside the lowest, as both are real.
    void forward(float* x, Bin* y) noexcept {
        fft.fft(x, y);
        y[size] = {y[0].imag(), 0.f}; y[0] = {y[0].real(), 0.f};
    }
    void backward(Bin* y, float* x) noexcept { y[0] = {y[0].real(), y[size].real()}; fft.ifft(y, x); }
    void clear() noexcept {
        for (size_t c = 0; c < 2; ++c) { for (auto* v : {&in[c], &out[c], &next[c]}) std::fill(v->begin(), v->end(), 0.f); }
        fill = 0; step = steps; held = 0;
    }
    // The part of the work that is due by the time `done` of `steps` have passed.
    void work(int done) noexcept {
        while (step < done) {
            const int from = held * step / steps, to = held * (step + 1) / steps;
            for (size_t c = 0; c < 2; ++c) {
                if (step == 0) std::fill(sum[c].begin(), sum[c].end(), Bin{});
                for (int p = from; p < to; ++p) {
                    int k = at - p; if (k < 0) k += parts;
                    const auto* a = reinterpret_cast<const float*>(&spectra[c][static_cast<size_t>(k) * static_cast<size_t>(bins)]);
                    const auto* b = reinterpret_cast<const float*>(&impulse[c][static_cast<size_t>(p) * static_cast<size_t>(bins)]);
                    auto* s = reinterpret_cast<float*>(sum[c].data());
                    const float g = level[static_cast<size_t>(p)];
                    if (g < 1e-6f) continue;
                    for (int i = 0; i < bins * 2; i += 2) {
                        s[i] += g * (a[i] * b[i] - a[i + 1] * b[i + 1]);
                        s[i + 1] += g * (a[i] * b[i + 1] + a[i + 1] * b[i]);
                    }
                }
                if (step + 1 == steps) {
                    backward(sum[c].data(), time.data());
                    const float scale = 1.f / static_cast<float>(size * 2);
                    for (size_t i = 0; i < static_cast<size_t>(size); ++i) next[c][i] = time[static_cast<size_t>(size) + i] * scale;
                }
            }
            ++step;
        }
    }
    // Up to the end of a block at most.
    void run(const float* const* x, float* const* y, int n) noexcept {
        for (size_t c = 0; c < 2; ++c) for (int i = 0; i < n; ++i) { in[c][static_cast<size_t>(size + fill + i)] = x[c][i]; y[c][i] += out[c][static_cast<size_t>(fill + i)]; }
        fill += n;
        if (steps > 1) work(steps * fill / size);
        if (fill < size) return;
        fill = 0;
        if (lead > 1) for (size_t c = 0; c < 2; ++c) std::swap(out[c], next[c]);  // what was worked out during this block
        if (++at == parts) at = 0;
        held = std::min(held + 1, parts);
        for (size_t c = 0; c < 2; ++c) {
            forward(in[c].data(), &spectra[c][static_cast<size_t>(at) * static_cast<size_t>(bins)]);
            std::copy(in[c].begin() + size, in[c].end(), in[c].begin());
        }
        step = 0;
        if (lead == 1) { work(steps); for (size_t c = 0; c < 2; ++c) std::swap(out[c], next[c]); }
    }
    void setLength(float now, double start, double whole) noexcept {
        if (now == length) return;
        length = now;
        // Dies away 60 dB sooner or later than it did: by as much again as it would take to be gone at `now` of the whole.
        const double rate = now >= 0.999f ? 0.0 : 6.9 * (1.0 / std::max(0.02, static_cast<double>(now)) - 1.0) / std::max(0.05, whole);
        for (size_t p = 0; p < level.size(); ++p) level[p] = static_cast<float>(std::exp(-rate * (start + static_cast<double>(p) * blockSeconds)));
    }
};

std::unique_ptr<Room> Room::load(const std::filesystem::path& file, double sampleRate) {
    const auto s = Sample::load(file);
    return std::make_unique<Room>(*s, sampleRate);
}

Room::Room(const Sample& impulse, double sampleRate) {
    const auto most = static_cast<size_t>(kLongest * impulse.rate);
    float peak = 0.f;
    for (int c = 0; c < 2; ++c) for (float v : impulse.channel(c)) peak = std::max(peak, std::fabs(v));
    if (peak < 1e-6f) throw std::runtime_error("The impulse response is silent.");
    // Without the silence before the first sound, nor the hiss after the last.
    const auto first = [&] { for (size_t i = 0; i < impulse.left.size(); ++i) if (std::max(std::fabs(impulse.left[i]), std::fabs(impulse.channel(1)[i])) > peak * 0.02f) return i > 24 ? i - 24 : size_t{0}; return size_t{0}; }();
    size_t last = std::min(impulse.left.size(), first + most);
    while (last > first + 256 && std::max(std::fabs(impulse.left[last - 1]), std::fabs(impulse.channel(1)[last - 1])) < peak * 1e-5f) --last;
    auto s = std::make_shared<Sample>();
    s->rate = impulse.rate;
    double energy = 0.0;
    for (int c = 0; c < 2; ++c) {
        const auto& x = impulse.channel(c);
        std::vector<float> y(x.begin() + static_cast<std::ptrdiff_t>(first), x.begin() + static_cast<std::ptrdiff_t>(last));
        const size_t fade = y.size() / 20;  // a file that ends early should not end with a click
        for (size_t i = 0; i < fade; ++i) y[y.size() - 1 - i] *= static_cast<float>(i) / static_cast<float>(fade);
        for (float v : y) energy += static_cast<double>(v) * v;
        (c ? s->right : s->left) = std::move(y);
    }
    // Files come at any level.
    const auto gain = static_cast<float>(0.7 / std::sqrt(0.5 * energy) * std::sqrt(impulse.rate / 48000.0));
    for (auto* x : {&s->left, &s->right}) for (float& v : *x) v *= gain;
    mSeconds = static_cast<double>(s->left.size()) / s->rate;
    mImpulse = std::move(s);
    build(sampleRate);
}
Room::~Room() = default;

void Room::prepare(double sampleRate) { if (sampleRate != mRate) build(sampleRate); }

void Room::build(double sampleRate) {
    mRate = sampleRate;
    std::array<std::vector<float>, 2> h;
    const double to = sampleRate;
    for (int c = 0; c < 2; ++c) h[static_cast<size_t>(c)] = resampled(mImpulse->channel(c), mImpulse->rate, to, static_cast<size_t>(kLongest * to));
    const size_t n = h[0].size(), far = 2 * kLarge;
    for (size_t c = 0; c < 2; ++c) {
        mHead[c].assign(kSmall, 0.f);
        for (size_t i = 0; i < std::min<size_t>(kSmall, n); ++i) mHead[c][kSmall - 1 - i] = h[c][i];
        mPast[c].assign(kSmall * 2, 0.f);
    }
    mAt = 0;
    mNear = n > kSmall ? std::make_unique<Part>(kSmall, 1, h, kSmall, std::min(n, far), sampleRate, 1) : nullptr;
    mFar = n > far ? std::make_unique<Part>(kLarge, 2, h, far, n, sampleRate, kLarge / kSmall) : nullptr;
    clear();
}

void Room::clear() noexcept {
    for (auto& p : mPast) std::fill(p.begin(), p.end(), 0.f);
    if (mNear) mNear->clear();
    if (mFar) mFar->clear();
}

void Room::process(const float* inL, const float* inR, float* outL, float* outR, int n, float length) noexcept {
    if (mNear) mNear->setLength(length, kSmall / mRate, mSeconds);
    if (mFar) mFar->setLength(length, 2.0 * kLarge / mRate, mSeconds);
    for (int at = 0; at < n;) {
        // Never across the end of a small block, and so not of a large one either.
        const int piece = std::min(n - at, mNear ? kSmall - mNear->fill : n - at);
        const float* x[2] = {inL + at, inR + at};
        float* y[2] = {outL + at, outR + at};
        for (size_t c = 0; c < 2; ++c) {
            int w = mAt;
            for (int i = 0; i < piece; ++i) {
                mPast[c][static_cast<size_t>(w)] = mPast[c][static_cast<size_t>(w + kSmall)] = x[c][i];
                if (++w == kSmall) w = 0;
                const float *p = &mPast[c][static_cast<size_t>(w)], *h = mHead[c].data();
                float four[4]{};
                for (int k = 0; k < kSmall; k += 4) for (int j = 0; j < 4; ++j) four[j] += p[k + j] * h[k + j];
                y[c][i] = four[0] + four[1] + four[2] + four[3];
            }
        }
        mAt = (mAt + piece) % kSmall;
        if (mNear) mNear->run(x, y, piece);
        if (mFar) mFar->run(x, y, piece);
        at += piece;
    }
}

}  // namespace riff
