#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>

// Small building blocks shared by voices and effects.
namespace riff::dsp {

constexpr float kPi = 3.14159265359f;
constexpr float kTwoPi = 2.f * kPi;

inline float dbToGain(float db) { return std::pow(10.f, db * 0.05f); }
inline float onePole(float hz, float sr) { return 1.f - std::exp(-kTwoPi * hz / sr); }
inline float decayCoef(float t60Seconds, float sr) { return std::exp(-6.9078f / (t60Seconds * sr)); }

// Rational tanh approximation; exact +/-1 at |x| >= 3.
inline float softSat(float x) {
    x = std::clamp(x, -3.f, 3.f);
    const float x2 = x * x;
    return x * (27.f + x2) / (27.f + 9.f * x2);
}

// Rounds off a jump of 2 in a wave at phase 0, for a step of `dt`.
inline float polyBlep(float t, float dt) {
    if (t < dt) { t /= dt; return t + t - t * t - 1.f; }
    if (t > 1.f - dt) { t = (t - 1.f) / dt; return t * t + t + t + 1.f; }
    return 0.f;
}

struct Rng {
    uint32_t s = 0x9E3779B9u;
    float bipolar() {
        s ^= s << 13; s ^= s >> 17; s ^= s << 5;
        return static_cast<float>(static_cast<int32_t>(s)) * (1.f / 2147483648.f);
    }
    float unipolar() { return 0.5f + 0.5f * bipolar(); }
};

// A smooth curve through four samples in a row, `f` of the way from the second to the third.
inline float cubic(float a, float b, float c, float d, float f) {
    const float x = 0.5f * (c - a), y = a - 2.5f * b + 2.f * c - 0.5f * d, z = 0.5f * (d - a) + 1.5f * (b - c);
    return ((z * f + y) * f + x) * f + b;
}

// RBJ cookbook biquad with separate stereo state.
struct Biquad {
    float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
    float z1[2]{}, z2[2]{};

    float tick(float x, int ch) {
        const float y = b0 * x + z1[ch];
        z1[ch] = b1 * x - a1 * y + z2[ch];
        z2[ch] = b2 * x - a2 * y;
        return y;
    }
    void clear() { z1[0] = z1[1] = z2[0] = z2[1] = 0.f; }
    void set(float B0, float B1, float B2, float A0, float A1, float A2) {
        b0 = B0 / A0; b1 = B1 / A0; b2 = B2 / A0; a1 = A1 / A0; a2 = A2 / A0;
    }
    static float omega(float hz, float sr) { return kTwoPi * std::min(hz, sr * 0.45f) / sr; }

    void lowPass(float hz, float q, float sr) {
        const float w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2 * q);
        set((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al);
    }
    void highPass(float hz, float q, float sr) {
        const float w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2 * q);
        set((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al);
    }
    // What the two halves of a Crossover add up to.
    void bandPass(float hz, float q, float sr) {  // as loud as it was in the middle
        const float w = omega(hz, sr), a = std::sin(w) / (2.f * q);
        set(a, 0.f, -a, 1.f + a, -2.f * std::cos(w), 1.f - a);
    }
    void allPass(float hz, float q, float sr) {
        const float w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2 * q);
        set(1 - al, -2 * c, 1 + al, 1 + al, -2 * c, 1 - al);
    }
    void peak(float hz, float q, float db, float sr) {
        const float w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2 * q), A = std::pow(10.f, db / 40);
        set(1 + al * A, -2 * c, 1 - al * A, 1 + al / A, -2 * c, 1 - al / A);
    }
    void shelf(bool high, float hz, float db, float sr) {
        const float w = omega(hz, sr), A = std::pow(10.f, db / 40), k = 2 * std::sqrt(A) * std::sin(w) * 0.70710678f;
        const float c = high ? -std::cos(w) : std::cos(w), s = high ? -1.f : 1.f;
        set(A * ((A + 1) - (A - 1) * c + k), s * 2 * A * ((A - 1) - (A + 1) * c), A * ((A + 1) - (A - 1) * c - k),
            (A + 1) + (A - 1) * c + k, s * -2 * ((A - 1) + (A + 1) * c), (A + 1) + (A - 1) * c - k);
    }
};

// Splits a signal in two (Linkwitz-Riley, 24 dB an octave). The halves add up to it, shifted only in phase.
struct Crossover {
    Biquad lp[2], hp[2];
    void design(float hz, float sr) { for (auto& f : lp) f.lowPass(hz, 0.70710678f, sr); for (auto& f : hp) f.highPass(hz, 0.70710678f, sr); }
    float low(float x, int ch) { return lp[1].tick(lp[0].tick(x, ch), ch); }
    float high(float x, int ch) { return hp[1].tick(hp[0].tick(x, ch), ch); }
    void clear() { for (int i = 0; i < 2; ++i) { lp[i].clear(); hp[i].clear(); } }
};

// Polyphase IIR half-band filter (about 69 dB rejection) for 2x up/down-sampling.
struct HalfBand {
    float xa[4]{}, ya[4]{}, xb[4]{}, yb[4]{};

    static float chain(float v, const float* c, float* x, float* y) {
        for (int i = 0; i < 4; ++i) {
            const float o = c[i] * (v - y[i]) + x[i];
            x[i] = v; y[i] = o; v = o;
        }
        return v;
    }
    float a(float v) {
        static constexpr float c[4] = {0.07711507983f, 0.48207062506f, 0.79682047133f, 0.94125142777f};
        return chain(v, c, xa, ya);
    }
    float b(float v) {
        static constexpr float c[4] = {0.26596852652f, 0.66510415326f, 0.88410150855f, 0.98200541419f};
        return chain(v, c, xb, yb);
    }
    void up(float in, float& o0, float& o1) { o0 = a(in); o1 = b(in); }
    float down(float i0, float i1) { return 0.5f * (a(i1) + b(i0)); }
};

// Runs `f` at four times the sample rate, so that what it adds does not fold back.
struct Over4 {
    HalfBand up1, up2, down1, down2;
    template <class F> float run(float x, F&& f) {
        float a, b, a0, a1, b0, b1;
        up1.up(x, a, b);
        up2.up(a, a0, a1);
        // One after the other: `f` may remember, and arguments have no order of their own.
        a0 = f(a0); a1 = f(a1);
        const float d0 = down2.down(a0, a1);
        up2.up(b, b0, b1);
        b0 = f(b0); b1 = f(b1);
        const float d1 = down2.down(b0, b1);
        return down1.down(d0, d1);
    }
};

// Two versions of a signal a quarter turn apart at every pitch from about 20 Hz up (Olli Niemitalo's all-passes).
struct Quadrature {
    float x[2][4][2]{}, y[2][4][2]{}, late = 0.f;
    void tick(float in, float& re, float& im) {
        static constexpr float c[2][4] = {{0.6923878f, 0.9360654322959f, 0.9882295226860f, 0.9987488452737f}, {0.4021921162426f, 0.8561710882420f, 0.9722909545651f, 0.9952884791278f}};
        float out[2];
        for (int p = 0; p < 2; ++p) {
            float v = in;
            for (int i = 0; i < 4; ++i) {
                const float o = c[p][i] * c[p][i] * (v + y[p][i][1]) - x[p][i][1];
                x[p][i][1] = x[p][i][0]; x[p][i][0] = v; y[p][i][1] = y[p][i][0]; y[p][i][0] = o;
                v = o;
            }
            out[p] = v;
        }
        re = late; late = out[0]; im = out[1];
    }
};

}  // namespace riff::dsp
