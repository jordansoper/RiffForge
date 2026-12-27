#include "FxMore.h"

#include <algorithm>
#include <cmath>

#include "signalsmith-stretch/signalsmith-stretch.h"

namespace riff {
using namespace dsp;

// --- Spectral ------------------------------------------------------------------------------------------------

struct SpectralFx::Work {
    using Bin = std::complex<float>;
    signalsmith::linear::Pow2RealFFT<float> fft{static_cast<size_t>(kSize)};
    std::array<float, kSize> window{}, time{};
    std::array<Bin, kBins> bins{};
    struct Side {
        std::array<float, kSize> in{}, out{};
        std::array<float, kBins> level{}, phase{}, last{}, turn{}, gain{};
    };
    std::array<Side, 2> side{};
    int at = 0, since = 0;
    Rng rng;
};
SpectralFx::SpectralFx() = default;
SpectralFx::~SpectralFx() = default;
void SpectralFx::prepare() {
    if (!mWork) mWork = std::make_unique<Work>();
    for (int i = 0; i < kSize; ++i) mWork->window[static_cast<size_t>(i)] = 0.5f - 0.5f * std::cos(kTwoPi * static_cast<float>(i) / kSize);
    reset();
}
void SpectralFx::reset() noexcept {
    for (auto& s : mWork->side) s = {};
    mWork->at = mWork->since = 0;
}

void SpectralFx::frame(int c, Kind kind, float amount, bool hold, float threshold, float sr) noexcept {
    auto& w = *mWork;
    auto& s = w.side[static_cast<size_t>(c)];
    for (int i = 0; i < kSize; ++i) w.time[static_cast<size_t>(i)] = s.in[static_cast<size_t>((w.at + i) & (kSize - 1))] * w.window[static_cast<size_t>(i)];
    w.fft.fft(w.time.data(), w.bins.data());
    w.bins[0] = 0.f;  // the lowest and the highest, which nobody hears
    const float hop = kHop / sr;
    // Blur: from a tenth of a second to ten.
    const float keep = kind == Blur ? std::exp(-hop / (0.1f * std::pow(100.f, amount))) : 0.f;
    const float full = 4.f / kSize;  // a sine at full level
    for (int b = 1; b < kBins - 1; ++b) {
        const auto k = static_cast<size_t>(b);
        auto& x = w.bins[k];
        const float level = std::abs(x);
        if (kind == Clean) {
            // Together with its neighbours, so that single bins do not twinkle.
            const float open = level * full > threshold ? 1.f : 0.f;
            const float goal = open > 0.f ? 1.f : 1.f - amount;
            s.gain[k] += (goal - s.gain[k]) * (goal > s.gain[k] ? 0.7f : 0.25f);
            x *= s.gain[k];
            continue;
        }
        const float phase = level > 1e-9f ? std::arg(x) : 0.f;
        const float turn = phase - s.last[k];
        s.last[k] = phase;
        if (kind == Whisper) { s.level[k] = level; x = std::polar(level, phase + amount * kPi * w.rng.bipolar()); continue; }
        const bool held = kind == Freeze && hold;
        if (!held) {
            const float was = s.level[k];
            s.level[k] = kind == Freeze ? level : level + (was - level) * keep;
            // The pitch of what is loudest now, or was.
            if (kind == Freeze || level > was * 0.5f) s.turn[k] = turn;
            if (kind == Freeze) s.phase[k] = phase;
        }
        if (kind == Freeze && !hold) continue;
        s.phase[k] = std::remainder(s.phase[k] + s.turn[k], kTwoPi);
        x = std::polar(s.level[k], s.phase[k]);
    }
    w.fft.ifft(w.bins.data(), w.time.data());
    const float scale = 1.f / (1.5f * kSize);  // four windows over each other, twice
    for (int i = 0; i < kSize; ++i) s.out[static_cast<size_t>((w.at + i) & (kSize - 1))] += w.time[static_cast<size_t>(i)] * w.window[static_cast<size_t>(i)] * scale;
}

void SpectralFx::process(Kind kind, float amount, bool hold, float threshold, float mix, float sr, float* l, float* r, int n) noexcept {
    auto& w = *mWork;
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        const auto k = static_cast<size_t>(w.at);
        for (int c = 0; c < 2; ++c) {
            auto& s = w.side[static_cast<size_t>(c)];
            const float dry = s.in[k], wet = s.out[k];  // both from a stretch ago
            s.out[k] = 0.f;
            s.in[k] = ch[c][i];
            ch[c][i] = dry + mix * (wet - dry);
        }
        w.at = (w.at + 1) & (kSize - 1);
        if (++w.since == kHop) { w.since = 0; for (int c = 0; c < 2; ++c) frame(c, kind, amount, hold, threshold, sr); }
    }
}

// --- Beat repeat ---------------------------------------------------------------------------------------------

void BeatRepeat::prepare(float sr) {
    mSr = sr;
    for (auto& b : mBuf) b.assign(static_cast<size_t>(sr * 2.f), 0.f);
    reset();
}

void BeatRepeat::process(const Setting& s, double beat, double bpm, bool playing, float* l, float* r, int n) noexcept {
    const double step = bpm / (60.0 * mSr);
    const float ease = 1.f / (0.004f * mSr);
    for (int i = 0; i < n; ++i, beat += step) {
        bool on = s.now;
        double turn = -1.0;
        if (playing && beat >= 0.0) {
            const double round = std::floor(beat / s.every), in = beat - round * s.every;
            if (in >= s.from && in < s.from + s.lasts) {
                // The same every time the song is played.
                auto h = static_cast<uint32_t>(static_cast<int64_t>(round)) * 2654435761u; h ^= h >> 15; h *= 2246822519u; h ^= h >> 13;
                on |= static_cast<float>(h >> 8) * 0x1p-24f < s.chance;
                turn = round;
            }
        }
        bool cut = false;  // where the sound would jump
        if (on && (!mOn || (!s.now && turn != mRound))) {
            cut = mLevel > 0.f; mRound = turn;
            mLength = std::clamp(static_cast<int>(s.length / step), 64, static_cast<int>(mBuf[0].size()));
            mHave = 0; mTurn = 0; mAt = 0.0; mGain = mSpeed = 1.f; mBack = false;
        }
        mOn = on;
        if (!on && mLevel == 0.f) { mLast[0] = l[i]; mLast[1] = r[i]; continue; }
        float a = l[i], b = r[i];
        if (mHave < mLength) { mBuf[0][static_cast<size_t>(mHave)] = a; mBuf[1][static_cast<size_t>(mHave)] = b; ++mHave; }
        if (mTurn == 0) {  // the first time it is still the sound itself
            if (mHave == mLength) { mTurn = 1; mBack = s.reverse > 0; mLevel = on ? 1.f : mLevel; }
        } else {
            cut |= mTurn == 1 && mAt == 0.0;
            const double place = mBack ? mLength - 1 - mAt : mAt;
            const int k = static_cast<int>(place); const float f = static_cast<float>(place - k);
            const auto at = [&](int c) { const auto& x = mBuf[c]; const float v = x[static_cast<size_t>(k)]; return v + f * (x[static_cast<size_t>(std::min(k + 1, mLength - 1))] - v); };
            const float edge = 0.002f * mSr, near = static_cast<float>(std::min(mAt, mLength - 1 - mAt)), g = mGain * std::clamp(near / edge, 0.f, 1.f);
            a = at(0) * g; b = at(1) * g;
        }
        if (mTurn > 0 || !on) mLevel = on ? 1.f : std::max(0.f, mLevel - ease);
        const bool heard = mTurn > 0 && mLevel > 0.f, first = mTurn > 0 && mAt == 0.0;
        if (heard) { const float dry = s.keep ? 1.f : 1.f - mLevel; l[i] = l[i] * dry + a * mLevel; r[i] = r[i] * dry + b * mLevel; }
        float* ch[2] = {l, r};
        for (int c = 0; c < 2; ++c) {
            if (cut && !(first && s.keep)) mJump[c] = mLast[c] - ch[c][i];
            ch[c][i] += mJump[c]; mJump[c] *= 1.f - ease;
            mLast[c] = ch[c][i];
        }
        if (!heard) continue;
        if ((mAt += mSpeed) >= mLength - 1) {
            mAt = 0.0;
            mGain *= 1.f - s.fade; mSpeed = std::clamp(mSpeed * std::exp2(s.pitch / 12.f), 0.125f, 8.f);
            ++mTurn;
            mBack = s.reverse == 1 || (s.reverse == 2 && mTurn % 2 == 1);
        }
    }
}

// --- Vocoder ---------------------------------------------------------------------------------------------------

void Vocoder::prepare(float sr) {
    mSr = sr;
    mEar.prepare(sr, 65.f);
    mHissIn.highPass(6000.f, 0.7f, sr); mHissOut.highPass(6000.f, 0.7f, sr);
    mBands = 0;
    reset();
}
void Vocoder::reset() noexcept {
    for (auto* set : {&mHear, &mSpeak}) for (auto& b : *set) for (auto& f : b) f.clear();
    mEnv.fill(0.f); mHissIn.clear(); mHissOut.clear(); mHiss = 0.f;
    for (size_t i = 0; i < mPhase.size(); ++i) mPhase[i] = {0.13f * static_cast<float>(i), 0.5f + 0.17f * static_cast<float>(i)};
    mEar.reset();
}
void Vocoder::design(const Setting& s) noexcept {
    if (s.bands == mBands && s.shift == mShift) return;
    if (s.bands != mBands) { mEnv.fill(0.f); for (auto* set : {&mHear, &mSpeak}) for (auto& b : *set) for (auto& f : b) f.clear(); }
    mBands = s.bands; mShift = s.shift;
    const float low = 90.f, high = 9000.f, step = std::pow(high / low, 1.f / static_cast<float>(mBands - 1)), q = 1.1f / (std::sqrt(step) - 1.f / std::sqrt(step));
    for (int b = 0; b < mBands; ++b) {
        const float hz = low * std::pow(step, static_cast<float>(b));
        for (auto& f : mHear[static_cast<size_t>(b)]) f.bandPass(hz, q, mSr);
        for (auto& f : mSpeak[static_cast<size_t>(b)]) f.bandPass(std::clamp(hz * std::exp2(s.shift / 12.f), 40.f, 16000.f), q, mSr);
    }
}

void Vocoder::process(const Setting& s, const float* voice, float* l, float* r, int n) noexcept {
    static constexpr int kChords[6][4] = {{0, 0, 0, 0}, {0, 12, 0, 0}, {0, 7, 12, 0}, {0, 4, 7, 12}, {0, 3, 7, 12}, {0, 5, 7, 12}};
    static constexpr int kNotes[6] = {1, 2, 3, 4, 4, 4};
    design(s);
    const float up = 1.f - std::exp(-1.f / (s.attack * mSr)), down = 1.f - std::exp(-1.f / (s.release * mSr)), glide = 1.f - std::exp(-1.f / (0.02f * mSr));
    const int chord = std::clamp(s.chord, 0, 5), notes = kNotes[chord];
    const float gain = 6.f;
    for (int i = 0; i < n; ++i) {
        const float x = voice[i];
        float a = l[i], b = r[i];
        if (s.carrier > 0) {
            if (s.follow) { if (mEar.push(x) && mEar.hz() > 0.f) mGoal = 69.f + 12.f * std::log2(mEar.hz() / 440.f); } else mGoal = s.note;
            mNote += (mGoal - mNote) * glide;
            a = b = 0.f;
            if (s.carrier == 3) { a = mRng.bipolar() * 0.3f; b = mRng.bipolar() * 0.3f; }
            else for (int k = 0; k < notes; ++k) {
                const float hz = 440.f * std::exp2((mNote - 69.f + static_cast<float>(kChords[chord][k])) / 12.f);
                for (int d = 0; d < (s.carrier == 2 ? 2 : 1); ++d) {
                    auto& p = mPhase[static_cast<size_t>(k)][static_cast<size_t>(d)];
                    const float dt = std::min(0.4f, hz * (s.carrier == 2 ? (d ? 1.006f : 0.994f) : 1.f) / mSr);
                    p += dt; if (p >= 1.f) p -= 1.f;
                    const float saw = (2.f * p - 1.f - polyBlep(p, dt)) * 0.35f;
                    if (s.carrier == 2) (d ? a : b) += saw; else { a += saw; b += saw; }
                }
            }
            const float g = 1.f / std::sqrt(static_cast<float>(notes)); a *= g; b *= g;
        }
        float outL = 0.f, outR = 0.f;
        for (int k = 0; k < mBands; ++k) {
            const auto u = static_cast<size_t>(k);
            const float heard = std::fabs(mHear[u][1].tick(mHear[u][0].tick(x, 0), 0));
            mEnv[u] += (heard - mEnv[u]) * (heard > mEnv[u] ? up : down);
            outL += mSpeak[u][1].tick(mSpeak[u][0].tick(a, 0), 0) * mEnv[u];
            outR += mSpeak[u][1].tick(mSpeak[u][0].tick(b, 1), 1) * mEnv[u];
        }
        // Consonants have no pitch to put on a carrier.
        const float hiss = std::fabs(mHissIn.tick(x, 0));
        mHiss += (hiss - mHiss) * (hiss > mHiss ? up : down);
        const float s2 = mHissOut.tick(mRng.bipolar(), 0) * mHiss * s.hiss * 2.f;
        l[i] = outL * gain * 4.f + s2; r[i] = outR * gain * 4.f + s2;
    }
}

// --- Harmonies ---------------------------------------------------------------------------------------------------

void Harmonizer::prepare(float sr) {
    mSr = sr;
    int size = kSize; while (static_cast<float>(size) < sr * 0.08f) size *= 2;
    mBuf.assign(static_cast<size_t>(size), 0.f);
    mEar.prepare(sr, 65.f);
    reset();
}
void Harmonizer::reset() noexcept {
    std::fill(mBuf.begin(), mBuf.end(), 0.f);
    mNow = 0; mMark = 0.0; mPeriod = 0.f; mNote = -1; mLost = 0;
    for (auto& v : mVoices) v = {};
    mEar.reset();
}
float Harmonizer::past(double at) const noexcept {
    const auto k = static_cast<int64_t>(std::floor(at)); const auto f = static_cast<float>(at - static_cast<double>(k));
    const auto mask = static_cast<int64_t>(mBuf.size()) - 1;
    const float a = mBuf[static_cast<size_t>(k & mask)], b = mBuf[static_cast<size_t>((k + 1) & mask)];
    return a + f * (b - a);
}

void Harmonizer::process(const Setting& s, float* l, float* r, int n) noexcept {
    const int scale = kScales[std::clamp(s.scale, 0, 6)];
    const auto fits = [&](int note) { return (scale >> (((note - s.key) % 12 + 12) % 12) & 1) != 0; };
    const float ease = 1.f - std::exp(-1.f / (0.012f * mSr));
    const auto mask = static_cast<int64_t>(mBuf.size()) - 1;
    std::array<float, kVoices> left{}, right{};
    for (size_t v = 0; v < kVoices; ++v) {
        const float pan = s.spread * (v == 0 ? -0.8f : v == 1 ? 0.8f : 0.f);
        left[v] = s.level[v] * std::min(1.f, 1.f - pan); right[v] = s.level[v] * std::min(1.f, 1.f + pan);
    }
    for (int i = 0; i < n; ++i) {
        const float x = 0.5f * (l[i] + r[i]);
        mBuf[static_cast<size_t>(mNow & mask)] = x;
        if (mEar.push(x)) {
            const float hz = mEar.hz();
            if (hz > 0.f) {
                const float heard = 69.f + 12.f * std::log2(hz / s.a4);
                int best = static_cast<int>(std::lround(heard));
                const auto far = [&](int note) { return std::fabs(heard - static_cast<float>(note)); };
                for (int d = 0; d < 7; ++d) { const int c = static_cast<int>(std::lround(heard)); if (fits(c - d) || fits(c + d)) { best = fits(c - d) && (!fits(c + d) || far(c - d) < far(c + d)) ? c - d : c + d; break; } }
                if (mNote < 0 || !fits(mNote) || far(best) + 0.2f < far(mNote)) mNote = best;
                mPeriod = mSr / hz; mLost = 0;
                for (size_t v = 0; v < kVoices; ++v) {
                    int note = mNote;
                    for (int left2 = std::abs(s.steps[v]), way = s.steps[v] < 0 ? -1 : 1; left2 > 0;) { note += way; if (fits(note)) --left2; }
                    auto& w = mVoices[v];
                    w.wander += (mRng.bipolar() - w.wander) * 0.06f;
                    w.goal = static_cast<float>(note - mNote) + s.human * w.wander * 1.2f;  // as in tune as the singer is
                }
            } else if (++mLost > 8) { mPeriod = 0.f; mNote = -1; for (auto& v : mVoices) v.goal = 0.f; }
        }
        // A mark at the same place in every wave. Where there is no pitch, anywhere will do.
        const double period = mPeriod > 0.f ? mPeriod : 0.006 * mSr;
        while (mMark + 2.0 * period <= static_cast<double>(mNow)) mMark += period;
        while (mMark + period > static_cast<double>(mNow)) mMark -= period;
        float a = 0.f, b = 0.f;
        for (size_t v = 0; v < kVoices; ++v) {
            if (s.steps[v] == 0 || s.level[v] <= 0.f) continue;
            auto& w = mVoices[v];
            w.by += (w.goal - w.by) * ease;
            const float ratio = std::clamp(std::exp2(w.by / 12.f), 0.25f, 4.f);
            if ((w.wait -= 1.0) <= 0.0) {
                w.wait += period / ratio;
                if (w.wait < 0.0) w.wait = 0.0;
                auto& g = w.grains[static_cast<size_t>(w.next)];
                w.next = (w.next + 1) % kGrains;
                // Late by a fraction of a sample at the most, which is made up for here.
                g = {mMark - period, 0, static_cast<int>(2.0 * period), 1.f / std::sqrt(std::max(0.5f, ratio))};
            }
            float y = 0.f;
            for (auto& g : w.grains) {
                if (g.at >= g.length) continue;
                y += past(g.from + g.at) * (0.5f - 0.5f * std::cos(kTwoPi * static_cast<float>(g.at) / static_cast<float>(g.length))) * g.gain;
                ++g.at;
            }
            a += y * left[v]; b += y * right[v];
        }
        ++mNow;
        l[i] = l[i] * s.dry + a; r[i] = r[i] * s.dry + b;
    }
}

// --- Dynamic EQ ----------------------------------------------------------------------------------------------------

float DynamicEq::process(const std::array<Band, kBands>& s, float attack, float release, int listen, float sr, float* l, float* r, int n) noexcept {
    constexpr int kPiece = 16;
    const float up = 1.f - std::exp(-1.f / (attack * sr)), down = 1.f - std::exp(-1.f / (release * sr)), fall = decayCoef(0.15f, sr);
    float cut = 0.f;
    for (size_t k = 0; k < kBands; ++k) {
        auto& b = mBands[k]; const auto& set = s[k];
        const bool heard = listen == static_cast<int>(k) + 1;
        if (set.range == 0.f && b.gain == 0.f && !heard) continue;
        b.hear.bandPass(set.hz, set.q, sr);
        for (int at = 0; at < n; at += kPiece) {
            const int piece = std::min(kPiece, n - at);
            float goal = b.gain;
            for (int i = at; i < at + piece; ++i) {
                const float a = b.hear.tick(l[i], 0), c = b.hear.tick(r[i], 1), x = std::max(std::fabs(a), std::fabs(c));
                if (heard) { mSolo[0][static_cast<size_t>(i)] = a; mSolo[1][static_cast<size_t>(i)] = c; }
                b.env = std::max(x, b.env * fall);
            }
            const float over = 20.f * std::log10(b.env + 1e-9f) - set.threshold;
            const float want = std::copysign(std::min(std::fabs(set.range), std::max(0.f, over) * 0.75f), set.range);
            goal += (want - goal) * (1.f - std::pow(1.f - (std::fabs(want) > std::fabs(goal) ? up : down), static_cast<float>(piece)));
            b.gain = std::fabs(goal) < 1e-3f && want == 0.f ? 0.f : goal;
            b.bell.peak(set.hz, set.q, b.gain, sr);
            for (int i = at; i < at + piece; ++i) { l[i] = b.bell.tick(l[i], 0); r[i] = b.bell.tick(r[i], 1); }
        }
        cut = std::max(cut, -b.gain);
    }
    if (listen > 0) { std::copy_n(mSolo[0].data(), n, l); std::copy_n(mSolo[1].data(), n, r); }
    return cut;
}

}  // namespace riff
