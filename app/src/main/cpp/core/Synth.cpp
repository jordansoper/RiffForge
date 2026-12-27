#include "Synth.h"
#include "Wavetables.h"

#include <algorithm>
#include <cmath>

namespace riff {
using namespace dsp;
using P = SynthParam;

const std::array<SynthRange, P::Count> kSynthRanges = {{
    // Oscillators: shape (sine, triangle, saw, square), semitones, cents, pulse width %, level %
    {0, 3, 2}, {-36, 36, 0}, {-100, 100, 0}, {5, 95, 50}, {0, 100, 80},
    {0, 3, 2}, {-36, 36, 0}, {-100, 100, 7}, {5, 95, 50}, {0, 100, 0},
    // Sub %, noise %, how far oscillator 2 bends 1 %, unison voices, detune cents, spread %
    {0, 100, 0}, {0, 100, 0}, {0, 100, 0}, {1, 7, 1}, {0, 100, 15}, {0, 100, 60},
    // Filter: type (low 24, low 12, band, high), Hz, %, %, octaves by its envelope, by the key %, by velocity %; its envelope; that to pitch
    {0, 3, 0}, {20, 20000, 20000}, {0, 100, 0}, {0, 100, 0}, {-7, 7, 0}, {0, 100, 0}, {0, 100, 0},
    {0.1f, 10000, 1}, {1, 20000, 500}, {0, 100, 0}, {1, 20000, 200}, {-48, 48, 0},
    // Volume envelope: ms, ms, %, ms; velocity %
    {0.1f, 10000, 0.1f}, {1, 20000, 800}, {0, 100, 100}, {1, 20000, 60}, {0, 100, 100},
    // LFOs: shape (sine, triangle, square, ramp, random), Hz, sync, target, amount %, fade-in ms
    {0, 4, 0}, {0.02f, 30, 5}, {0, 6, 0}, {0, 7, 0}, {-100, 100, 0}, {0, 5000, 0},
    {0, 4, 0}, {0.02f, 30, 0.5f}, {0, 6, 0}, {0, 7, 1}, {-100, 100, 0}, {0, 5000, 0},
    // Mode (poly, mono, legato), glide ms, volume dB; for the sampler, play to the end, and zones on the same key (together, in turn)
    {0, 2, 0}, {0, 2000, 0}, {-36, 12, 0}, {0, 1, 0}, {0, 1, 0},
    // Engine (analog, wavetable, operators); the table, where in it %, by the filter envelope %, warp (none, sync, bend, mirror), %
    {0, 2, 0}, {0, 9, 0}, {0, 100, 0}, {-100, 100, 0}, {0, 3, 0}, {0, 100, 0},
    // Which operator bends which, how far the fourth bends itself %, how much velocity bends %
    {0, 7, 0}, {0, 100, 0}, {0, 100, 30},
    // Operators: times the note, cents, %, then an envelope of ms, ms, %
    {0.25f, 16, 1}, {-100, 100, 0}, {0, 100, 100}, {0.1f, 10000, 0.1f}, {1, 20000, 800}, {0, 100, 100},
    {0.25f, 16, 1}, {-100, 100, 0}, {0, 100, 40}, {0.1f, 10000, 0.1f}, {1, 20000, 1500}, {0, 100, 50},
    {0.25f, 16, 2}, {-100, 100, 0}, {0, 100, 0}, {0.1f, 10000, 0.1f}, {1, 20000, 800}, {0, 100, 50},
    {0.25f, 16, 1}, {-100, 100, 0}, {0, 100, 0}, {0.1f, 10000, 0.1f}, {1, 20000, 800}, {0, 100, 50},
    // Grains (off, on), where in the recording %, how fast through it %, ms long, how many a second, places %, semitones, sides %, backwards %
    {0, 1, 0}, {0, 100, 0}, {-200, 200, 100}, {10, 500, 90}, {1, 100, 25}, {0, 100, 3}, {0, 24, 0}, {0, 100, 50}, {0, 100, 0},
}};

namespace {
constexpr float kSilence = 1e-4f;
enum Target { ToPitch, ToCutoff, ToVolume, ToWidth, ToPitch2, ToFm, ToPan, ToPosition, kTargets };
// The sine of 2 pi x, to a few millionths.
float turnSine(float x) {
    x -= static_cast<float>(static_cast<int>(x + 64.5f) - 64);  // bends stay well within 64 turns
    const float back = x > 0.25f ? 0.5f - x : x < -0.25f ? -0.5f - x : x, t = kTwoPi * back, q = t * t;
    return t * (1.f + q * (-1.f / 6.f + q * (1.f / 120.f + q * (-1.f / 5040.f + q * (1.f / 362880.f)))));
}
constexpr double kBeats[7] = {0, 4, 2, 1, 0.5, 1.0 / 3, 0.25};  // a sweep, by the "sync" choice; 0 is free

float hzOf(float note) { return 440.f * std::exp2((note - 69.f) / 12.f); }
float frac(float x) { return x - std::floor(x); }

float polyBlamp(float t, float dt) {
    if (t < dt) { t = t / dt - 1.f; return -t * t * t / 3.f; }
    if (t > 1.f - dt) { t = (t - 1.f) / dt + 1.f; return t * t * t / 3.f; }
    return 0.f;
}
float wave(int shape, float p, float dt, float width) {
    switch (shape) {
        case 0: return std::sin(kTwoPi * p);
        case 1: return 4.f * std::fabs(p - 0.5f) - 1.f - 4.f * dt * (polyBlamp(p, dt) - polyBlamp(frac(p + 0.5f), dt));
        case 2: return 2.f * p - 1.f - polyBlep(p, dt);
        default: return (p < width ? 1.f : -1.f) + polyBlep(p, dt) - polyBlep(frac(p - width + 1.f), dt) - (2.f * width - 1.f);
    }
}

// Which operators bend each one, as bits, and which are heard. Named in Kotlin (model/Synth.kt).
struct Algorithm { uint8_t by[4], heard; };
constexpr Algorithm kAlgorithms[8] = {
    {{0b0010, 0b0100, 0b1000, 0}, 0b0001},  // 4 > 3 > 2 > 1
    {{0b0010, 0b1100, 0, 0}, 0b0001},       // 3 and 4 > 2 > 1
    {{0b1010, 0b0100, 0, 0}, 0b0001},       // 4 and 3 > 2 > 1
    {{0b0110, 0b1000, 0b1000, 0}, 0b0001},  // 4 > 2 and 3 > 1
    {{0b0010, 0, 0b1000, 0}, 0b0101},       // 2 > 1, 4 > 3
    {{0b1000, 0b1000, 0b1000, 0}, 0b0111},  // 4 > 1, 2 and 3
    {{0, 0, 0b1000, 0}, 0b0111},            // 1, 2, 4 > 3
    {{0, 0, 0, 0}, 0b1111},                 // 1, 2, 3, 4
};
}  // namespace

void SynthVoice::Envelope::set(const float* adsr, float sr) {
    up = 1000.f / (adsr[0] * sr);
    down = decayCoef(adsr[1] * 0.001f, sr);
    sustain = adsr[2] * 0.01f;
    away = decayCoef(adsr[3] * 0.001f, sr);
}

void SynthVoice::start(const SynthPatch* patch, const Zone* zone, int note, int from, float velocity, float sr, Rng& rng) {
    mPatch = patch; mSampleRate = sr; mVelocity = velocity; mAge = 0.f;
    mNote = note;
    mSlide = static_cast<float>(from - note);
    const float seconds = (*patch)[P::Glide] * 0.001f;
    mSlideStep = seconds > 0.f ? mSlide / seconds : 0.f;
    if (seconds <= 0.f) mSlide = 0.f;
    mAmp = {}; mEnv = {};
    mLfos = {};
    for (auto& l : mLfos) l.held = rng.bipolar();
    // One voice always starts the same way, so basses are even; several start anywhere, or they would begin as one.
    const bool many = patch->choice(P::Unison) > 1;
    for (int u = 0; u < kUnison; ++u) { mPhase1[u] = many ? rng.unipolar() : 0.f; mPhase2[u] = many ? rng.unipolar() : 0.f; }
    mSub = 0.f; mLastFm = 0.f;
    mOps = {}; mOpWas = {}; mFed = {};
    for (auto& op : mOpPhase) for (float& x : op) x = many ? rng.unipolar() : 0.f;
    for (auto& g : mCloud) g.age = 1.f;
    mTravel = 0; mUntilGrain = 0.f;
    mFilter = {}; mG = mLevel = -1.f; mPan = 0.f;

    mSample = zone ? zone->sample.get() : nullptr;
    if (!zone) return;
    const double rate = mSample->rate, all = static_cast<double>(mSample->frames());
    mEnd = zone->end > 0 ? std::min(all, zone->end * rate) : all;
    mStart = std::clamp(zone->start * rate, 0.0, mEnd);
    mReverse = zone->reverse;
    mPos = 0.0;
    mLoopStart = std::clamp(zone->loopStart * rate, mStart, mEnd);
    mLoopEnd = zone->loopEnd > 0 ? std::clamp(zone->loopEnd * rate, mLoopStart, mEnd) : mEnd;
    // From here on positions count from where playing starts, whichever way it goes.
    if (mReverse) { const double a = mEnd - mLoopEnd, b = mEnd - mLoopStart; mLoopStart = a; mLoopEnd = b; }
    else { mLoopStart -= mStart; mLoopEnd -= mStart; }
    mLoop = zone->loop && mLoopEnd - mLoopStart > 16.0;
    mFade = std::clamp(zone->fade * rate, 0.0, std::min(mLoopStart, mLoopEnd - mLoopStart));
    mRoot = static_cast<float>(zone->note) - zone->tune;
    mZoneL = zone->gain * std::min(1.f, 1.f - zone->pan);
    mZoneR = zone->gain * std::min(1.f, 1.f + zone->pan);
}

void SynthVoice::moveTo(int note, float velocity, bool again) {
    const float at = static_cast<float>(mNote) + mSlide, seconds = (*mPatch)[P::Glide] * 0.001f;
    mNote = note;
    mSlide = seconds > 0.f ? at - static_cast<float>(note) : 0.f;
    mSlideStep = seconds > 0.f ? mSlide / seconds : 0.f;
    if (!again) return;
    mVelocity = velocity;
    for (auto& op : mOps) op.stage = Envelope::Attack;
    mAmp.stage = mEnv.stage = Envelope::Attack;  // from where they are, so it cannot click
}

bool SynthVoice::release() {
    if (mSample && !mLoop && (*mPatch)[P::OneShot] > 0.5f && (*mPatch)[P::Grains] < 0.5f) return false;
    for (auto& op : mOps) op.stage = Envelope::Release;
    mAmp.stage = mEnv.stage = Envelope::Release;
    return true;
}

float SynthVoice::lfo(int which, int n, Rng& rng) {
    const auto& p = *mPatch;
    const int at = P::Lfo1Shape + which * (P::Lfo2Shape - P::Lfo1Shape);
    auto& l = mLfos[static_cast<size_t>(which)];
    const double beats = kBeats[std::clamp(p.choice(at + 2), 0, 6)];
    const float x = l.phase, hz = beats > 0 ? static_cast<float>(p.bpm / (60.0 * beats)) : p[at + 1];
    float y = 0.f;
    switch (p.choice(at)) {
        case 0: y = std::sin(kTwoPi * x); break;
        case 1: y = 1.f - 4.f * std::fabs(frac(x + 0.25f) - 0.5f); break;
        case 2: y = x < 0.5f ? 1.f : -1.f; break;
        case 3: y = 1.f - 2.f * x; break;
        default: y = l.held; break;
    }
    l.phase += hz * static_cast<float>(n) / mSampleRate;
    if (l.phase >= 1.f) { l.phase = frac(l.phase); l.held = rng.bipolar(); }
    const float fade = p[at + 5] * 0.001f;
    return y * p[at + 4] * 0.01f * (fade > 0.f ? std::min(1.f, mAge / fade) : 1.f);
}

void SynthVoice::arrangeUnison(int count) {
    const auto& p = *mPatch;
    if (count != mUnisonWas || p[P::Detune] != mDetuneWas || p[P::Spread] != mSpreadWas) {
        mUnisonWas = count; mDetuneWas = p[P::Detune]; mSpreadWas = p[P::Spread];
        const float level = 1.f / std::sqrt(static_cast<float>(count));
        for (int u = 0; u < count; ++u) {
            const float off = count > 1 ? 2.f * static_cast<float>(u) / static_cast<float>(count - 1) - 1.f : 0.f;
            // Neighbours go to opposite sides, so neither side is the sharp one.
            const float pan = off * (u & 1 ? -1.f : 1.f) * mSpreadWas * 0.01f;
            mRatio[u] = std::exp2(off * mDetuneWas / 1200.f);
            mPanL[u] = level * std::min(1.f, 1.f - pan); mPanR[u] = level * std::min(1.f, 1.f + pan);
        }
    }
}

void SynthVoice::oscillate(float* l, float* r, int n, float note1, float note2, float fm, float width, float position, Rng& rng) {
    const auto& p = *mPatch;
    const int count = std::clamp(p.choice(P::Unison), 1, kUnison);
    arrangeUnison(count);
    const int s1 = p.choice(P::Osc1Shape), s2 = p.choice(P::Osc2Shape);
    const float a = p[P::Osc1Level] * 0.01f, b = p[P::Osc2Level] * 0.01f, sub = p[P::SubLevel] * 0.01f, noise = p[P::NoiseLevel] * 0.01f;
    const float w1 = std::clamp(p[P::Osc1Width] * 0.01f + width, 0.03f, 0.97f), w2 = std::clamp(p[P::Osc2Width] * 0.01f + width, 0.03f, 0.97f);
    const float inc1 = hzOf(note1) / mSampleRate, inc2 = hzOf(note2) / mSampleRate;
    const float depth = 1.6f * fm * fm, was = mLastFm, depthStep = (depth - was) / static_cast<float>(n);
    mLastFm = depth;
    const bool waves = p.choice(P::Engine) == P::Waves;
    const int warp = waves ? p.choice(P::Warp) : 0;
    // Warps make a wave steeper, so its overtones reach as much higher.
    const float far = p[P::WarpAmount] * 0.01f, turns = 1.f + 7.f * far * far, knee = 0.5f - 0.45f * far, steep = warp == 1 ? turns : warp == 2 ? 0.5f / knee : warp == 3 ? 2.f : 1.f;
    const auto warped = [&](float x) {
        if (warp == 1) return frac(x * turns);                                                   // sync: starts over before it is through
        if (warp == 2) return x < knee ? 0.5f * x / knee : 0.5f + 0.5f * (x - knee) / (1.f - knee);  // bend: hurries, then dawdles
        const float back = x < 0.5f ? 2.f * x : 2.f - 2.f * x;                                   // mirror: there and back
        return frac(x + far * (std::min(back, 0.9999f) - x) + 1.f);
    };
    const Wavetable& table = Wavetable::get(p.choice(P::Table));
    const bool second = b > 0.f || depth > 0.f || was > 0.f;
    for (int u = 0; u < count; ++u) {
        const float d1 = std::min(inc1 * mRatio[u], 0.45f), d2 = std::min(inc2 * mRatio[u], 0.45f), gl = mPanL[u], gr = mPanR[u];
        const auto look = table.look(position, d1 * steep * (depth > 0.f ? 1.f + 4.f * depth * d2 / d1 : 1.f));
        float &p1 = mPhase1[u], &p2 = mPhase2[u], bend = was;
        for (int i = 0; i < n; ++i) {
            float y = 0.f, at = p1, dt = d1;
            if (second) {
                const float o = wave(s2, p2, d2, w2);
                y = b * o;
                if (bend > 0.f || depth > 0.f) { at = frac(p1 + bend * o); dt = std::min(0.45f, d1 + bend * 4.f * d2); }
                bend += depthStep;
                p2 += d2; if (p2 >= 1.f) p2 -= 1.f;
            }
            if (a > 0.f) {
                if (!waves) y += a * wave(s1, at, dt, w1);
                else if (!warp) y += a * look(at);
                // It fades where it starts over, or the jump would be heard as noise.
                else y += a * look(warped(at)) * (warp == 1 ? std::min(1.f, 6.f * (1.f - at)) : 1.f);
            }
            p1 += d1; if (p1 >= 1.f) p1 -= 1.f;
            l[i] += y * gl; r[i] += y * gr;
        }
    }
    if (sub > 0.f || noise > 0.f) for (int i = 0; i < n; ++i) {
        const float y = sub * std::sin(kTwoPi * mSub);
        mSub += std::min(0.5f * inc1, 0.45f); if (mSub >= 1.f) mSub -= 1.f;
        l[i] += y + noise * rng.bipolar(); r[i] += y + noise * rng.bipolar();
    }
}

// Four sines, of which some bend others and the rest are heard.
void SynthVoice::operate(float* l, float* r, int n, float note, float fm, Rng& rng) {
    const auto& p = *mPatch;
    const auto& how = kAlgorithms[std::clamp(p.choice(P::Algorithm), 0, 7)];
    const int count = std::clamp(p.choice(P::Unison), 1, kUnison);
    arrangeUnison(count);
    const float base = hzOf(note) / mSampleRate, touch = p[P::FmVelocity] * 0.01f, hard = 1.f - touch + touch * mVelocity * mVelocity;
    std::array<float, kOps> inc, to, reach, from, step;
    int heard = 0;
    for (size_t o = 0; o < kOps; ++o) heard += how.heard >> o & 1;
    for (size_t o = 0; o < kOps; ++o) {
        const float* q = &p.v[P::Op1Ratio + o * P::kOpParams];
        // Whole ratios keep a tone, so the knob holds on to them; the halves are for bells.
        inc[o] = base * (std::fabs(q[0] - std::round(q[0])) < 0.04f ? std::round(q[0]) : q[0]) * std::exp2(q[1] / 1200.f);
        const float adsr[4] = {q[3], q[4], q[5], p[P::Release]};
        mOps[o].set(adsr, mSampleRate);
        float env = 0.f;
        for (int i = 0; i < n; ++i) env = mOps[o].tick();
        const float level = q[2] * 0.01f;
        // In turns of phase for what bends.
        to[o] = how.heard >> o & 1 ? 0.8f * level * env / std::sqrt(static_cast<float>(heard)) : 2.f * level * level * env * hard * (1.f + 2.f * fm);
    }
    // No bend goes so far that the sidebands of high notes fold over: they reach about one step beyond its depth in radians.
    for (size_t o = kOps; o-- > 0;) {
        if (inc[o] > 0.45f) { inc[o] = 0.45f; to[o] = 0.f; }
        reach[o] = inc[o];
        int several = 0;
        for (size_t m = o + 1; m < kOps; ++m) several += how.by[o] >> m & 1;
        for (size_t m = o + 1; m < kOps; ++m) if (how.by[o] >> m & 1) {
            const float room = (0.46f - inc[o]) / static_cast<float>(several);
            to[m] = std::min(to[m], std::max(0.f, room / std::max(reach[m], 1e-6f) - 1.f) / kTwoPi);
            if (to[m] > 0.f) reach[o] += (kTwoPi * to[m] + 1.f) * reach[m];
        }
    }
    for (size_t o = 0; o < kOps; ++o) { from[o] = mAge > 0.f ? mOpWas[o] : 0.f; step[o] = (to[o] - from[o]) / static_cast<float>(n); mOpWas[o] = to[o]; }
    const float feed = 0.35f * p[P::Feedback] * 0.01f * p[P::Feedback] * 0.01f, sub = p[P::SubLevel] * 0.01f, noise = p[P::NoiseLevel] * 0.01f;
    for (int u = 0; u < count; ++u) {
        const auto v = static_cast<size_t>(u);
        auto level = from;
        for (int i = 0; i < n; ++i) {
            std::array<float, kOps> y;
            float out = 0.f;
            for (size_t o = kOps; o-- > 0;) {
                float bend = 0.f;
                for (size_t m = o + 1; m < kOps; ++m) if (how.by[o] >> m & 1) bend += y[m];
                if (o == 3 && feed > 0.f) bend += feed * (mFed[v][0] + mFed[v][1]);
                level[o] += step[o];
                const float s = turnSine(mOpPhase[o][v] + bend);
                if (o == 3) { mFed[v][1] = mFed[v][0]; mFed[v][0] = s; }
                y[o] = level[o] * s;
                if (how.heard >> o & 1) out += y[o];
                float& x = mOpPhase[o][v];
                x += inc[o] * mRatio[v]; if (x >= 1.f) x -= 1.f;
            }
            l[i] += out * mPanL[v]; r[i] += out * mPanR[v];
        }
    }
    if (sub > 0.f || noise > 0.f) for (int i = 0; i < n; ++i) {
        const float y = sub * std::sin(kTwoPi * mSub);
        mSub += std::min(0.5f * base, 0.45f); if (mSub >= 1.f) mSub -= 1.f;
        l[i] += y + noise * rng.bipolar(); r[i] += y + noise * rng.bipolar();
    }
}

// Short pieces of the recording, begun again and again: where it is does not depend on how high it sounds.
void SynthVoice::scatter(float* l, float* r, int n, float note, float move, Rng& rng) {
    const auto& p = *mPatch;
    const float *a = mSample->channel(0).data(), *b = mSample->channel(1).data();
    const int64_t frames = mSample->frames();
    const double length = std::max(1.0, mEnd - mStart), pace = mSample->rate / mSampleRate;
    const float size = p[P::GrainSize] * 0.001f * mSampleRate, rate = std::min(p[P::GrainRate], (kGrains - 1) * mSampleRate / size);
    const float level = 1.f / std::sqrt(std::max(1.f, 0.6f * rate * size / mSampleRate));
    mTravel += n * pace * p[P::GrainSpeed] * 0.01 * (mReverse ? -1.0 : 1.0);
    mUntilGrain -= static_cast<float>(n);
    if (mUntilGrain <= 0.f) {
        // Not quite evenly, or the rate would be heard as a note.
        mUntilGrain = std::max(0.f, mUntilGrain + mSampleRate / rate * (1.f + 0.3f * rng.bipolar()));
        for (auto& g : mCloud) if (g.age >= 1.f) {
            const double place = (p[P::GrainPosition] * 0.01 + 0.5 * move + 0.5 * p[P::GrainSpray] * 0.01 * rng.bipolar()) * length + mTravel;
            const bool back = rng.unipolar() * 100.f < p[P::GrainBack];
            g.step = pace * std::exp2((note - mRoot + p[P::GrainPitch] * rng.bipolar()) / 12.0);
            // Round and round in what there is.
            g.at = mStart + place - std::floor(place / length) * length;
            if (back != mReverse) { g.at = std::min(mEnd, g.at + g.step * size); g.step = -g.step; }
            g.age = 0.f; g.aging = 1.f / size;
            const float pan = p[P::GrainSpread] * 0.01f * rng.bipolar();
            g.l = level * std::min(1.f, 1.f - pan) * mZoneL; g.r = level * std::min(1.f, 1.f + pan) * mZoneR;
            break;
        }
    }
    for (auto& g : mCloud) for (int i = 0; i < n && g.age < 1.f; ++i) {
        const auto k = static_cast<int64_t>(std::floor(g.at));
        const auto f = static_cast<float>(g.at - static_cast<double>(k));
        float w = 4.f * g.age * (1.f - g.age); w *= w;
        g.age += g.aging; g.at += g.step;
        if (k < 0 || k + 1 >= frames) continue;
        const auto j = static_cast<size_t>(k);
        l[i] += g.l * w * (a[j] + f * (a[j + 1] - a[j])); r[i] += g.r * w * (b[j] + f * (b[j + 1] - b[j]));
    }
}

// False when the recording is over.
bool SynthVoice::playSample(float* l, float* r, int n, float note) {
    const float *a = mSample->channel(0).data(), *b = mSample->channel(1).data();
    const int64_t frames = mSample->frames();
    const double step = mSample->rate / mSampleRate * std::exp2((note - mRoot) / 12.0), length = mEnd - mStart, span = mLoopEnd - mLoopStart;
    const bool cut = mReverse ? mStart > 0.0 : mEnd < static_cast<double>(frames);
    const auto read = [&](double pos, float gain, float& x, float& y) {
        const double at = mReverse ? mEnd - 1.0 - pos : mStart + pos;
        const auto k = static_cast<int64_t>(std::floor(at));
        const auto f = static_cast<float>(at - static_cast<double>(k));
        const auto i = [&](int64_t j) { return static_cast<size_t>(std::clamp<int64_t>(j, 0, frames - 1)); };
        const size_t i0 = i(k - 1), i1 = i(k), i2 = i(k + 1), i3 = i(k + 2);
        const auto cubic = [f](float p, float q, float s, float t) {
            const float c = 0.5f * (s - p), v = q - s, w = c + v, z = w + v + 0.5f * (t - q);
            return ((z * f - (w + z)) * f + c) * f + q;
        };
        x += gain * cubic(a[i0], a[i1], a[i2], a[i3]);
        y += gain * (a == b ? cubic(a[i0], a[i1], a[i2], a[i3]) : cubic(b[i0], b[i1], b[i2], b[i3]));
    };
    for (int i = 0; i < n; ++i) {
        if (mLoop) { while (mPos >= mLoopEnd) mPos -= span; }
        else if (mPos >= length) return false;
        float x = 0.f, y = 0.f, g = 1.f;
        if (mLoop && mPos > mLoopEnd - mFade) {
            const auto w = static_cast<float>((mPos - (mLoopEnd - mFade)) / mFade);
            read(mPos - span, w, x, y);
            g = 1.f - w;
        } else if (cut && !mLoop) g = std::min(1.f, static_cast<float>((length - mPos) / (step * 96.0)));  // cut off short of its own end
        read(mPos, g, x, y);
        l[i] = x * mZoneL; r[i] = y * mZoneR;
        mPos += step;
    }
    return true;
}

bool SynthVoice::render(float* outL, float* outR, int n, float bend, float& gate, float gateDecay, Rng& rng) {
    const auto& p = *mPatch;
    const float t = static_cast<float>(n) / mSampleRate;
    mAmp.set(&p.v[P::Attack], mSampleRate);
    mEnv.set(&p.v[P::FilterAttack], mSampleRate);
    float env = 0.f;
    for (int i = 0; i < n; ++i) env = mEnv.tick();
    std::array<float, kTargets> mod{};
    for (int k = 0; k < 2; ++k) {
        const int at = P::Lfo1Shape + k * (P::Lfo2Shape - P::Lfo1Shape);
        mod[static_cast<size_t>(std::clamp(p.choice(at + 3), 0, kTargets - 1))] += lfo(k, n, rng);
    }
    // Small amounts are where vibrato is, so that is where the knob is finest.
    const auto semitones = [](float x) { return 12.f * x * std::fabs(x); };
    const float note = static_cast<float>(mNote) + mSlide + bend + p[P::EnvPitch] * env + semitones(mod[ToPitch]);
    if (mSlide != 0.f) { const float by = mSlideStep * t; mSlide = std::fabs(by) >= std::fabs(mSlide) ? 0.f : mSlide - by; }

    alignas(16) std::array<float, kChunk> l{}, r{};
    bool more = true;
    const float fm = std::clamp(p[P::Fm] * 0.01f + mod[ToFm], 0.f, 1.f);
    if (mSample && p[P::Grains] > 0.5f) scatter(l.data(), r.data(), n, note, mod[ToPosition], rng);
    else if (mSample) more = playSample(l.data(), r.data(), n, note);
    else if (p.choice(P::Engine) == P::Operators) operate(l.data(), r.data(), n, note + p[P::Osc1Tune] + p[P::Osc1Fine] * 0.01f, std::max(0.f, mod[ToFm]), rng);
    else oscillate(l.data(), r.data(), n, note + p[P::Osc1Tune] + p[P::Osc1Fine] * 0.01f, note + p[P::Osc2Tune] + p[P::Osc2Fine] * 0.01f + 2.f * semitones(mod[ToPitch2]),
                   fm, mod[ToWidth] * 0.45f, (p[P::Position] + p[P::PositionEnv] * env) * 0.01f + mod[ToPosition], rng);

    const float drive = p[P::Drive] * 0.01f;
    if (drive > 0.f) {
        const float in = 1.f + 9.f * drive, out = 1.f / (1.f + 2.5f * drive);
        for (int i = 0; i < n; ++i) { l[i] = softSat(l[i] * in) * out; r[i] = softSat(r[i] * in) * out; }
    }

    const int type = p.choice(P::FilterType);
    const float octaves = p[P::FilterEnv] * env + p[P::KeyTrack] * 0.01f * (static_cast<float>(mNote) + mSlide - 60.f) / 12.f
                          - p[P::FilterVelocity] * 0.01f * 4.f * (1.f - mVelocity) + 5.f * mod[ToCutoff];
    if (type > 1 || p[P::Cutoff] < 19999.f || octaves < 0.f) {  // wide open it is not there at all
        const float g = std::tan(kPi * std::clamp(p[P::Cutoff] * std::exp2(octaves), 20.f, mSampleRate * 0.42f) / mSampleRate);
        if (mG < 0.f) mG = g;
        const float gStep = (g - mG) / static_cast<float>(n), res = p[P::Resonance] * 0.01f, k2 = 1.42f * std::pow(0.045f, res), trim = 1.f - 0.45f * res;
        for (int stage = type == 0 ? 0 : 1; stage < 2; ++stage) {
            const float k = stage == 0 ? 1.42f : k2, in = stage == 0 ? 1.f : trim;
            float at = mG;
            for (int i = 0; i < n; ++i) {
                at += gStep;
                const float a1 = 1.f / (1.f + at * (at + k)), a2 = at * a1, a3 = at * a2;
                for (int c = 0; c < 2; ++c) {
                    auto& s = mFilter[static_cast<size_t>(stage)][static_cast<size_t>(c)];
                    float& x = c ? r[i] : l[i];
                    const float v0 = x * in, v3 = v0 - s.b, v1 = a1 * s.a + a2 * v3, v2 = s.b + a2 * s.a + a3 * v3;
                    s.a = 2.f * v1 - s.a; s.b = 2.f * v2 - s.b;
                    x = type < 2 ? v2 : type == 2 ? k * v1 : v0 - k * v1 - v2;
                }
            }
        }
        mG = g;
    }

    const float touch = p[P::Velocity] * 0.01f;
    const float level = (mSample ? 1.f : 0.3f) * dbToGain(p[P::Volume]) * (1.f - touch + touch * mVelocity * mVelocity) * std::max(0.f, 1.f + mod[ToVolume] - std::fabs(mod[ToVolume]));
    if (mLevel < 0.f) { mLevel = level; mPan = mod[ToPan]; }
    const float levelStep = (level - mLevel) / static_cast<float>(n), panStep = (mod[ToPan] - mPan) / static_cast<float>(n);
    for (int i = 0; i < n; ++i) {
        mLevel += levelStep; mPan += panStep;
        const float g = mAmp.tick() * mLevel * gate;
        gate *= gateDecay;
        outL[i] += l[i] * g * std::min(1.f, 1.f - mPan); outR[i] += r[i] * g * std::min(1.f, 1.f + mPan);
    }
    mLevel = level; mPan = mod[ToPan];
    mAge += t;
    return more && (mAmp.stage == Envelope::Attack || mAmp.v > kSilence);
}

}  // namespace riff
