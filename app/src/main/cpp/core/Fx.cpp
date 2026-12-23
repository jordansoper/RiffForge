#include "Fx.h"

#include <algorithm>
#include <cmath>

namespace riff {
using namespace dsp;

const FxRange kFxRanges[kNumFx][kFxParams] = {
    /* Gate: threshold dB, release ms */ {{-80, 0, -55}, {5, 500, 60}},
    /* Compressor: threshold dB, ratio, attack ms, release ms, make-up dB, mix %, sidechain (0 off, else track + 1), sidechain low-pass (off, on) */
    {{-60, 0, -18}, {1, 20, 4}, {0.1f, 100, 10}, {10, 1000, 120}, {0, 24, 3}, {0, 100, 100}, {0, kMaxTracks, 0}, {0, 1, 1}},
    /* Overdrive: drive %, tone %, level dB */ {{0, 100, 30}, {0, 100, 55}, {-24, 24, 0}},
    /* Amp: gain, bass, mid, treble, presence, level dB, channel, cabinet */
    {{0, 10, 6}, {0, 10, 5}, {0, 10, 5}, {0, 10, 5}, {0, 10, 5}, {-24, 12, -6}, {0, 2, 2}, {0, 1, 1}},
    /* EQ: low cut Hz, low dB, lo-mid Hz, lo-mid dB, hi-mid Hz, hi-mid dB, high dB, high cut Hz */
    {{20, 500, 20}, {-18, 18, 0}, {100, 2000, 400}, {-18, 18, 0}, {500, 8000, 2500}, {-18, 18, 0}, {-18, 18, 0}, {1000, 20000, 20000}},
    /* Chorus: rate Hz, depth %, mix % */ {{0.05f, 8, 0.8f}, {0, 100, 50}, {0, 100, 40}},
    /* Delay: division, feedback %, tone %, mix % */ {{0, 5, 3}, {0, 90, 35}, {0, 100, 60}, {0, 100, 25}},
    /* Reverb: size %, damping %, pre-delay ms, mix % */ {{0, 100, 50}, {0, 100, 40}, {0, 100, 10}, {0, 100, 20}},
    /* Neural: input dB, bass, mid, treble, presence, level dB, stereo, cabinet (off, 4x12, file) */
    {{-24, 24, 0}, {0, 10, 5}, {0, 10, 5}, {0, 10, 5}, {0, 10, 5}, {-24, 24, 0}, {0, 1, 1}, {0, 2, 1}},
    /* Limiter: gain dB, ceiling dB, release ms */ {{0, 24, 0}, {-20, 0, -0.3f}, {10, 1000, 100}},
    /* Multiband: low, mid and high threshold dB, ratio, the two crossovers Hz, make-up dB, mix % */
    {{-60, 0, -20}, {-60, 0, -20}, {-60, 0, -20}, {1, 20, 3}, {40, 1000, 160}, {1000, 12000, 3000}, {0, 24, 2}, {0, 100, 100}},
    /* De-esser: frequency Hz, threshold dB, range dB, listen (all, only what is cut) */ {{2000, 12000, 6000}, {-60, 0, -30}, {0, 24, 10}, {0, 1, 0}},
    /* Phaser: rate Hz, depth %, feedback %, mix %, stages (4 6 8 12) */ {{0.05f, 8, 0.4f}, {0, 100, 70}, {0, 90, 30}, {0, 100, 50}, {0, 3, 1}},
    /* Flanger: rate Hz, depth %, feedback %, mix % */ {{0.05f, 5, 0.2f}, {0, 100, 60}, {-90, 90, 40}, {0, 100, 50}},
    /* Tremolo: rate Hz, depth %, sync, shape (sine, triangle, square, ramp), image (together, side to side) */
    {{0.1f, 20, 5}, {0, 100, 60}, {0, 6, 0}, {0, 3, 0}, {0, 1, 0}},
    /* Auto filter: cutoff Hz, resonance %, envelope %, LFO depth %, rate Hz, mix %, sync, type (low, band, high) */
    {{40, 16000, 900}, {0, 100, 35}, {-100, 100, 0}, {0, 100, 40}, {0.05f, 20, 1}, {0, 100, 100}, {0, 6, 2}, {0, 2, 0}},
    /* Bitcrusher: drive dB, bits, downsampling, mix % */ {{0, 36, 0}, {1, 16, 8}, {1, 40, 6}, {0, 100, 100}},
    /* Stereo image: width %, spread %, mono below Hz */ {{0, 200, 120}, {0, 100, 30}, {20, 500, 100}},
};

namespace {
// Beats in a sweep, by the "sync" choice; 0 is free.
constexpr double kSync[7] = {0, 4, 2, 1, 0.5, 1.0 / 3, 0.25};
}  // namespace

void FxRack::prepare(float sr) {
    mSr = sr;
    mEnabled = 0;
    for (auto& l : mChorus) l.prepare(static_cast<int>(sr * 0.05f));
    for (auto& l : mDelay) l.prepare(static_cast<int>(sr * 2.f) + 4);
    mPre.prepare(static_cast<int>(sr * 0.11f));
    static constexpr float kMs[kLines] = {29.7f, 37.1f, 41.1f, 43.7f, 53.3f, 61.9f, 71.3f, 79.9f};
    for (int i = 0; i < kLines; ++i) {
        mFdnLen[i] = static_cast<int>(kMs[i] * 0.001f * sr) | 1;
        mFdn[i].prepare(mFdnLen[i] + 1);
    }
    for (auto& l : mFlange) l.prepare(static_cast<int>(sr * 0.012f));
    mImage.line.prepare(static_cast<int>(sr * 0.015f));
    mLim.size = std::max(2, static_cast<int>(sr * 0.0015f));
    int room = 32;
    while (room < mLim.size + 16) room *= 2;
    mLim.mask = room - 1;
    for (auto& x : mLim.x) x.assign(static_cast<size_t>(room), 0.f);
    mLim.need.assign(static_cast<size_t>(room), 1.f);
    mLim.gain.assign(static_cast<size_t>(room), 1.f);
    mLim.least.assign(static_cast<size_t>(room), 0);
    for (int f = 0; f < 3; ++f) {
        float sum = 0.f;
        for (int i = 0; i < 12; ++i) {  // sample -5 to 6, seen from a quarter, half or three quarters past 0
            const float t = static_cast<float>(i - 5) - 0.25f * static_cast<float>(f + 1);
            const float w = 0.5f + 0.5f * std::cos(kPi * t / 6.5f);
            sum += mLim.between[f][i] = std::sin(kPi * t) / (kPi * t) * w;
        }
        for (auto& c : mLim.between[f]) c /= sum;
    }
    mFresh.fill(true);
}

// Clears stale state when an effect joins the chain, so old tails never reappear.
void FxRack::onEnabled(FxType t) {
    mFresh[static_cast<size_t>(t)] = true;
    switch (t) {
        case FxType::Gate: mGateEnv = 0.f; mGateGain = 0.f; break;
        case FxType::Compressor: mCompGainDb = mKeyLow = 0.f; break;
        case FxType::Overdrive: mOd = {}; break;
        case FxType::Amp: mAmp = {}; break;
        case FxType::Eq: for (auto& b : mEq) b.clear(); break;
        case FxType::Chorus: for (auto& l : mChorus) l.reset(); break;
        case FxType::Delay: for (auto& l : mDelay) l.reset(); mDelayLp[0] = mDelayLp[1] = 0.f; mDelaySamples = 0.f; break;
        case FxType::Reverb: mPre.reset(); for (auto& l : mFdn) l.reset(); mFdnLp.fill(0.f); break;
        case FxType::Neural: mNeural = {}; break;
        case FxType::Limiter:
            for (auto& x : mLim.x) std::fill(x.begin(), x.end(), 0.f);
            std::fill(mLim.gain.begin(), mLim.gain.end(), 1.f);
            mLim.n = mLim.head = mLim.tail = 0; mLim.sum = mLim.size; mLim.env = 1.f; mLim.drive = 0.f;
            break;
        case FxType::Multiband: mMulti.low.clear(); mMulti.high.clear(); mMulti.align.clear(); mMulti.gain = {}; break;
        case FxType::DeEsser: mDeEss.split.clear(); mDeEss.gain = mDeEss.env = 0.f; break;
        case FxType::Phaser: mPhaser = {}; break;
        case FxType::Flanger: for (auto& l : mFlange) l.reset(); break;
        case FxType::Tremolo: mTrem = {}; break;
        case FxType::Filter: mFilter = {}; break;
        case FxType::Crusher: mCrush = {}; break;
        case FxType::Image: mImage.line.reset(); mImage.cut.clear(); break;
        default: break;
    }
}

void FxRack::ToneStack::design(const FxValues& v, float sr) {
    bass.shelf(false, 130.f, (v[1] - 5.f) * 2.6f, sr);
    mid.peak(620.f, 0.8f, (v[2] - 5.f) * 2.4f, sr);
    treble.shelf(true, 2600.f, (v[3] - 5.f) * 2.2f, sr);
    presence.peak(4200.f, 0.9f, (v[4] - 5.f) * 1.8f, sr);
    // A close-miked closed-back 4x12, shaped after real reamped guitar: cone thump, scooped
    // mids, bite around 3 kHz, then a steep fall that hides the fizz of a clipped signal.
    cab[0].highPass(60.f, 0.9f, sr);
    cab[1].peak(95.f, 0.8f, 6.5f, sr);
    cab[2].peak(900.f, 0.55f, -9.f, sr);
    cab[3].peak(2750.f, 1.4f, 7.f, sr);
    cab[4].lowPass(5000.f, 0.7f, sr);
    cab[5].lowPass(5200.f, 0.6f, sr);
}

// Recomputes filter coefficients, only when a knob actually moved.
void FxRack::update(FxType t, const FxValues& v) {
    const auto i = static_cast<size_t>(t);
    if (!mFresh[i] && mCached[i] == v) return;
    mFresh[i] = false;
    mCached[i] = v;
    if (t == FxType::Eq) {
        mEq[0].highPass(v[0], 0.707f, mSr);
        mEq[1].shelf(false, 110.f, v[1], mSr);
        mEq[2].peak(v[2], 1.0f, v[3], mSr);
        mEq[3].peak(v[4], 1.0f, v[5], mSr);
        mEq[4].shelf(true, 7000.f, v[6], mSr);
        mEq[5].lowPass(v[7], 0.707f, mSr);
    } else if (t == FxType::Amp) {
        const float ch = v[6];
        mAmp.tight.highPass(ch > 1.5f ? 85.f : 60.f, 0.707f, mSr);  // loose lows turn to mud under gain
        mAmp.tone.design(v, mSr);
    } else if (t == FxType::Neural) {
        mNeural.tone.design(v, mSr);
    } else if (t == FxType::Multiband) {
        const float high = std::max(v[5], v[4] * 1.5f);
        mMulti.low.design(v[4], mSr);
        mMulti.high.design(high, mSr);
        mMulti.align.allPass(high, 0.70710678f, mSr);
    } else if (t == FxType::DeEsser) {
        mDeEss.split.design(v[0], mSr);
    } else if (t == FxType::Image) {
        mImage.cut.highPass(v[2], 0.70710678f, mSr);
    }
}

void FxRack::process(uint64_t chain, const std::array<FxValues, kNumFx>& values, const FxTime& time, const float* key, float* l, float* r, int n) {
    uint32_t enabled = 0;
    for (int s = 0; s < kFxSlots; ++s) {
        const auto slot = static_cast<uint8_t>(chain >> (8 * s));
        const int id = (slot & 0x7F) - 1;
        if (id < 0 || id >= kNumFx || (slot & 0x80) || (enabled & (1u << id))) continue;
        enabled |= 1u << id;
        const auto t = static_cast<FxType>(id);
        const auto& v = values[static_cast<size_t>(id)];
        if (!(mEnabled & (1u << id))) onEnabled(t);
        update(t, v);
        switch (t) {
            case FxType::Gate: gate(v, l, r, n); break;
            case FxType::Compressor: compressor(v, key, l, r, n); break;
            case FxType::Overdrive: overdrive(v, l, r, n); break;
            case FxType::Amp: amp(v, l, r, n); break;
            case FxType::Eq: eq(l, r, n); break;
            case FxType::Chorus: chorus(v, l, r, n); break;
            case FxType::Delay: delay(v, time.bpm, l, r, n); break;
            case FxType::Reverb: reverb(v, l, r, n); break;
            case FxType::Neural: neural(v, l, r, n); break;
            case FxType::Limiter: limiter(v, l, r, n); break;
            case FxType::Multiband: multiband(v, l, r, n); break;
            case FxType::DeEsser: deEsser(v, l, r, n); break;
            case FxType::Phaser: phaser(v, l, r, n); break;
            case FxType::Flanger: flanger(v, l, r, n); break;
            case FxType::Tremolo: tremolo(v, time, l, r, n); break;
            case FxType::Filter: filter(v, time, l, r, n); break;
            case FxType::Crusher: crusher(v, l, r, n); break;
            case FxType::Image: image(v, l, r, n); break;
            default: break;
        }
    }
    for (uint32_t gone = mEnabled & ~enabled; gone; gone &= gone - 1) reduced(static_cast<FxType>(__builtin_ctz(gone)), 0.f);
    mEnabled = enabled;
}

void FxRack::gate(const FxValues& v, float* l, float* r, int n) {
    const float open = dbToGain(v[0]), close = open * 0.6f;  // hysteresis prevents chatter
    const float envFall = decayCoef(0.05f, mSr), up = 1.f - decayCoef(0.002f, mSr), down = decayCoef(v[1] * 0.001f, mSr);
    for (int i = 0; i < n; ++i) {
        mGateEnv = std::max(std::max(std::fabs(l[i]), std::fabs(r[i])), mGateEnv * envFall);
        if (mGateEnv > open || (mGateEnv > close && mGateGain > 0.5f)) mGateGain += (1.f - mGateGain) * up;
        else mGateGain *= down;
        l[i] *= mGateGain; r[i] *= mGateGain;
    }
}

void FxRack::compressor(const FxValues& v, const float* key, float* l, float* r, int n) {
    const float slope = 1.f / v[1] - 1.f, knee = 6.f;
    const float att = 1.f - std::exp(-1.f / (v[2] * 0.001f * mSr)), rel = 1.f - std::exp(-1.f / (v[3] * 0.001f * mSr));
    const float makeup = dbToGain(v[4]), wet = v[5] * 0.01f;
    const float low = onePole(120.f, mSr);
    for (int i = 0; i < n; ++i) {
        float level;
        if (key) {
            mKeyLow += (key[i] - mKeyLow) * low;
            level = std::fabs(v[7] > 0.5f ? mKeyLow : key[i]);
        } else level = std::max(std::fabs(l[i]), std::fabs(r[i]));
        const float over = 20.f * std::log10(level + 1e-6f) - v[0];
        float target = 0.f;
        if (over > knee * 0.5f) target = slope * over;
        else if (over > -knee * 0.5f) { const float k = over + knee * 0.5f; target = slope * k * k / (2.f * knee); }
        mCompGainDb += (target - mCompGainDb) * (target < mCompGainDb ? att : rel);
        const float g = 1.f - wet + wet * makeup * std::exp(mCompGainDb * 0.1151293f);
        l[i] *= g; r[i] *= g;
    }
    reduced(FxType::Compressor, -mCompGainDb);
}

// Mid-focused pedal: bass bypasses the clipper, which is what tightens a high-gain amp.
void FxRack::overdrive(const FxValues& v, float* l, float* r, int n) {
    const float gain = dbToGain(6.f + v[0] * 0.36f), level = dbToGain(v[2]) * 0.8f;
    const float hp = onePole(650.f, mSr), lp = onePole(900.f + v[1] * v[1] * 0.75f, mSr);
    float* ch[2] = {l, r};
    for (int c = 0; c < 2; ++c) {
        for (int i = 0; i < n; ++i) {
            const float x = ch[c][i];
            mOd.hp[c] += (x - mOd.hp[c]) * hp;
            float a, b;
            mOd.up[c].up((x - mOd.hp[c]) * gain, a, b);
            const float y = mOd.down[c].down(softSat(a), softSat(b)) + 0.6f * mOd.hp[c];
            mOd.lp[c] += (y - mOd.lp[c]) * lp;
            ch[c][i] = mOd.lp[c] * level;
        }
    }
}

void FxRack::amp(const FxValues& v, float* l, float* r, int n) {
    const int channel = static_cast<int>(v[6] + 0.5f);  // 0 clean, 1 crunch, 2 modern
    static constexpr float kBase[3] = {-6.f, 6.f, 16.f}, kSpan[3] = {1.4f, 2.4f, 3.2f};
    const float g1 = dbToGain(kBase[channel] + v[0] * kSpan[channel]);
    const float g2 = channel == 2 ? 5.f : (channel == 1 ? 2.2f : 1.f);
    const float bias = channel == 0 ? 0.05f : 0.18f, rest = softSat(bias);
    const float level = dbToGain(v[5]) * (channel == 0 ? 1.6f : 1.f);
    const bool cab = v[7] > 0.5f;
    // Inter-stage coupling runs at four times the sample rate.
    const float hp = onePole(90.f, mSr * 4.f), lp = onePole(6000.f, mSr * 4.f), dc = onePole(10.f, mSr);
    float* ch[2] = {l, r};
    for (int c = 0; c < 2; ++c) {
        const auto stage = [&](float x) {
            x = softSat(x * g1 + bias) - rest;  // asymmetric first tube
            mAmp.hp[c] += (x - mAmp.hp[c]) * hp;
            mAmp.lp[c] += (x - mAmp.hp[c] - mAmp.lp[c]) * lp;
            return softSat(mAmp.lp[c] * g2);
        };
        for (int i = 0; i < n; ++i) {
            float a, b, a0, a1, b0, b1;
            mAmp.up1[c].up(mAmp.tight.tick(ch[c][i], c), a, b);
            mAmp.up2[c].up(a, a0, a1);
            const float d0 = mAmp.down2[c].down(stage(a0), stage(a1));
            mAmp.up2[c].up(b, b0, b1);
            const float d1 = mAmp.down2[c].down(stage(b0), stage(b1));
            float y = mAmp.down1[c].down(d0, d1);
            mAmp.dc[c] += (y - mAmp.dc[c]) * dc;
            y -= mAmp.dc[c];
            y = mAmp.tone.eq(y, c);
            if (cab) y = mAmp.tone.cabinet(y, c);
            ch[c][i] = y * level;
        }
    }
}

// A captured amp. Networks hiss even on silence and cost the same as on music, so the effect
// fades out and sleeps when nothing is playing into it.
void FxRack::neural(const FxValues& v, float* l, float* r, int n) {
    float peak = 0.f;
    for (int i = 0; i < n; ++i) peak = std::max(peak, std::max(std::fabs(l[i]), std::fabs(r[i])));
    mNeural.quiet = peak > 1e-5f ? 0 : std::min(mNeural.quiet + n, 1 << 28);
    const bool awake = mNeural.quiet < static_cast<int>(mSr * 0.4f);  // long enough for cabinet tails
    if (!awake && mNeural.fade < 1e-4f) { mNeural.fade = 0.f; std::fill_n(l, n, 0.f); std::fill_n(r, n, 0.f); return; }

    const bool stereo = v[6] > 0.5f;
    const int cab = static_cast<int>(v[7] + 0.5f);
    // Our strings are hotter than an instrument-level recording, which captures expect. On the
    // way out, match the modelled amp's loudness and make up for what the 4x12 filters remove.
    const float in = dbToGain(v[0] - 6.f), out = dbToGain(v[5] + (cab == 1 ? 10.f : 4.f));
    for (int i = 0; i < n; ++i) {
        if (stereo) { l[i] *= in; r[i] *= in; }
        else l[i] = 0.5f * (l[i] + r[i]) * in;
    }
    if (mCapture) mCapture->process(l, r, n, stereo);
    else if (!stereo) std::copy_n(l, n, r);

    float* ch[2] = {l, r};
    const float dc = onePole(10.f, mSr);
    for (int c = 0; c < 2; ++c)
        for (int i = 0; i < n; ++i) {
            mNeural.dc[c] += (ch[c][i] - mNeural.dc[c]) * dc;
            float y = mNeural.tone.eq(ch[c][i] - mNeural.dc[c], c);
            if (cab == 1) y = mNeural.tone.cabinet(y, c);
            ch[c][i] = y * out;
        }
    if (cab == 2 && mImpulse) mImpulse->process(l, r, n, true);

    const float goal = awake ? 1.f : 0.f, step = 1.f - decayCoef(0.03f, mSr);
    for (int i = 0; i < n; ++i) {
        mNeural.fade += (goal - mNeural.fade) * step;
        l[i] *= mNeural.fade; r[i] *= mNeural.fade;
    }
}

void FxRack::eq(float* l, float* r, int n) {
    for (auto& b : mEq)
        for (int i = 0; i < n; ++i) { l[i] = b.tick(l[i], 0); r[i] = b.tick(r[i], 1); }
}

void FxRack::chorus(const FxValues& v, float* l, float* r, int n) {
    const float inc = v[0] / mSr, depth = v[1] * 0.01f * 0.006f * mSr, base = 0.012f * mSr, wet = v[2] * 0.01f;
    for (int i = 0; i < n; ++i) {
        mChorus[0].push(l[i]); mChorus[1].push(r[i]);
        const float a = std::sin(kTwoPi * mLfo), b = std::sin(kTwoPi * (mLfo + 0.25f));
        l[i] += wet * (mChorus[0].readFrac(base + depth * a) - 0.4f * l[i]);
        r[i] += wet * (mChorus[1].readFrac(base + depth * b) - 0.4f * r[i]);
        mLfo += inc; if (mLfo >= 1.f) mLfo -= 1.f;
    }
}

void FxRack::delay(const FxValues& v, double bpm, float* l, float* r, int n) {
    static constexpr float kBeats[6] = {0.25f, 1.f / 3.f, 0.5f, 0.75f, 1.f, 2.f};  // 1/16 1/8T 1/8 1/8. 1/4 1/2
    const float beats = kBeats[std::clamp(static_cast<int>(v[0] + 0.5f), 0, 5)];
    const float target = std::min(beats * 60.f / static_cast<float>(bpm), 1.98f) * mSr;
    if (mDelaySamples == 0.f) mDelaySamples = target;
    const float fb = v[1] * 0.01f, wet = v[3] * 0.01f, tone = onePole(600.f * std::exp2(v[2] * 0.045f), mSr);
    const float glide = onePole(4.f, mSr);
    for (int i = 0; i < n; ++i) {
        mDelaySamples += (target - mDelaySamples) * glide;
        const float a = mDelay[0].readFrac(mDelaySamples), b = mDelay[1].readFrac(mDelaySamples);
        mDelayLp[0] += (a - mDelayLp[0]) * tone; mDelayLp[1] += (b - mDelayLp[1]) * tone;
        mDelay[0].push(0.5f * (l[i] + r[i]) + mDelayLp[1] * fb);  // ping-pong
        mDelay[1].push(mDelayLp[0] * (fb > 0.f ? 1.f : 0.f));
        l[i] += mDelayLp[0] * wet; r[i] += mDelayLp[1] * wet;
    }
}

// Eight-line feedback delay network with a Hadamard mixing matrix.
void FxRack::reverb(const FxValues& v, float* l, float* r, int n) {
    const float t60 = 0.3f * std::exp2(v[0] * 0.045f);  // 0.3 to about 7 s
    const float damp = onePole(12000.f * std::exp2(-v[1] * 0.035f), mSr), wet = v[3] * 0.01f;
    const int pre = std::max(1, static_cast<int>(v[2] * 0.001f * mSr));
    std::array<float, kLines> g{};
    for (int k = 0; k < kLines; ++k)
        g[k] = std::pow(10.f, -3.f * static_cast<float>(mFdnLen[k]) / (t60 * mSr)) * 0.35355339f;
    for (int i = 0; i < n; ++i) {
        mPre.push(0.5f * (l[i] + r[i]));
        const float in = mPre.read(pre);
        std::array<float, kLines> s{};
        for (int k = 0; k < kLines; ++k) {
            mFdnLp[k] += (mFdn[k].read(mFdnLen[k]) - mFdnLp[k]) * damp;
            s[k] = mFdnLp[k];
        }
        const float outL = s[0] - s[2] + s[4] - s[6], outR = s[1] - s[3] + s[5] - s[7];
        for (int step = 1; step < kLines; step <<= 1)
            for (int a = 0; a < kLines; a += step << 1)
                for (int b = a; b < a + step; ++b) { const float x = s[b], y = s[b + step]; s[b] = x + y; s[b + step] = x - y; }
        for (int k = 0; k < kLines; ++k) mFdn[k].push(s[k] * g[k] + in * (k & 1 ? -0.5f : 0.5f));
        l[i] += wet * (outL * 0.7f - 0.3f * l[i]);
        r[i] += wet * (outR * 0.7f - 0.3f * r[i]);
    }
}

// --- Dynamics ----------------------------------------------------------------------

// Nothing gets past the ceiling, not even between samples. Everything comes out about 1.6 ms late.
void FxRack::limiter(const FxValues& v, float* l, float* r, int n) {
    auto& s = mLim;
    const float goal = dbToGain(v[0]), ceiling = dbToGain(v[1]), release = 1.f - std::exp(-1.f / (v[2] * 0.001f * mSr));
    if (s.drive == 0.f) s.drive = goal;
    const float step = (goal - s.drive) / static_cast<float>(n);
    const int length = s.size;
    float lowest = 1.f;
    const auto at = [&](int64_t i) { return static_cast<size_t>(i & s.mask); };
    for (int i = 0; i < n; ++i) {
        s.drive += step;
        s.x[0][at(s.n)] = l[i] * s.drive; s.x[1][at(s.n)] = r[i] * s.drive;
        const int64_t j = s.n++ - 6;  // the interpolator needs six samples to come
        float peak = 0.f;
        for (const auto& x : s.x) {
            const float near = std::max(std::fabs(x[at(j)]), std::fabs(x[at(j + 1)]));
            peak = std::max(peak, near);
            if (near > 0.4f * ceiling)
                for (const auto& c : s.between) {
                    float y = 0.f;
                    for (int k = 0; k < 12; ++k) y += c[static_cast<size_t>(k)] * x[at(j - 5 + k)];
                    peak = std::max(peak, std::fabs(y));
                }
        }
        const float need = peak > ceiling ? ceiling / peak : 1.f;
        s.need[at(j)] = need;
        while (s.tail > s.head && s.need[at(s.least[at(s.tail - 1)])] >= need) --s.tail;
        s.least[at(s.tail++)] = j;
        while (s.least[at(s.head)] <= j - length) ++s.head;
        const float held = s.need[at(s.least[at(s.head)])];
        s.env = held < s.env ? held : s.env + (held - s.env) * release;
        s.sum += static_cast<double>(s.env) - s.gain[at(j - length)];
        s.gain[at(j)] = s.env;
        const auto g = std::min(1.f, static_cast<float>(s.sum / length));
        lowest = std::min(lowest, g);
        const size_t from = at(j - length + 1);
        l[i] = std::clamp(s.x[0][from] * g, -ceiling, ceiling);
        r[i] = std::clamp(s.x[1][from] * g, -ceiling, ceiling);
    }
    s.drive = goal;
    reduced(FxType::Limiter, -20.f * std::log10(lowest));
}

void FxRack::multiband(const FxValues& v, float* l, float* r, int n) {
    static constexpr float kAttack[3] = {0.02f, 0.01f, 0.004f}, kRelease[3] = {0.2f, 0.12f, 0.08f};
    float att[3], rel[3];
    for (int b = 0; b < 3; ++b) { att[b] = 1.f - std::exp(-1.f / (kAttack[b] * mSr)); rel[b] = 1.f - std::exp(-1.f / (kRelease[b] * mSr)); }
    const float slope = 1.f / v[3] - 1.f, knee = 6.f, makeup = dbToGain(v[6]), wet = v[7] * 0.01f;
    float* ch[2] = {l, r};
    float most = 0.f;
    for (int i = 0; i < n; ++i) {
        float band[3][2];
        for (int c = 0; c < 2; ++c) {
            const float rest = mMulti.low.high(ch[c][i], c);
            band[0][c] = mMulti.align.tick(mMulti.low.low(ch[c][i], c), c);
            band[1][c] = mMulti.high.low(rest, c);
            band[2][c] = mMulti.high.high(rest, c);
            ch[c][i] = 0.f;
        }
        for (int b = 0; b < 3; ++b) {
            const float over = 20.f * std::log10(std::max(std::fabs(band[b][0]), std::fabs(band[b][1])) + 1e-6f) - v[b];
            float target = 0.f;
            if (over > knee * 0.5f) target = slope * over;
            else if (over > -knee * 0.5f) { const float k = over + knee * 0.5f; target = slope * k * k / (2.f * knee); }
            float& g = mMulti.gain[b];
            g += (target - g) * (target < g ? att[b] : rel[b]);
            most = std::min(most, g);
            const float gain = 1.f - wet + wet * makeup * std::exp(g * 0.1151293f);
            l[i] += band[b][0] * gain; r[i] += band[b][1] * gain;
        }
    }
    reduced(FxType::Multiband, -most);
}

void FxRack::deEsser(const FxValues& v, float* l, float* r, int n) {
    const float att = 1.f - std::exp(-1.f / (0.001f * mSr)), fall = std::exp(-1.f / (0.06f * mSr));
    const bool listen = v[3] > 0.5f;
    float most = 0.f;
    for (int i = 0; i < n; ++i) {
        const float hl = mDeEss.split.high(l[i], 0), hr = mDeEss.split.high(r[i], 1);
        const float ll = mDeEss.split.low(l[i], 0), lr = mDeEss.split.low(r[i], 1);
        mDeEss.env = std::max(std::max(std::fabs(hl), std::fabs(hr)), mDeEss.env * fall);
        const float target = -std::clamp(20.f * std::log10(mDeEss.env + 1e-6f) - v[1], 0.f, v[2]);
        mDeEss.gain += (target - mDeEss.gain) * att;
        most = std::min(most, mDeEss.gain);
        const float g = std::exp(mDeEss.gain * 0.1151293f);
        l[i] = listen ? hl * (1.f - g) : ll + hl * g;
        r[i] = listen ? hr * (1.f - g) : lr + hr * g;
    }
    reduced(FxType::DeEsser, -most);
}

// --- Movement ----------------------------------------------------------------------

float FxRack::sweep(double& phase, float sync, float hz, const FxTime& time) const {
    const double beats = kSync[std::clamp(static_cast<int>(sync + 0.5f), 0, 6)];
    if (beats == 0.0) return hz / mSr;
    if (time.playing) { phase = time.beat / beats; phase -= std::floor(phase); }
    return static_cast<float>(time.bpm / (60.0 * beats * mSr));
}

// First-order all-passes, whose notches wander. The right side is a quarter turn ahead.
void FxRack::phaser(const FxValues& v, float* l, float* r, int n) {
    static constexpr int kStages[4] = {4, 6, 8, 12};
    const int stages = kStages[std::clamp(static_cast<int>(v[4] + 0.5f), 0, 3)];
    const float inc = v[0] / mSr, depth = v[1] * 0.01f * 2.2f, fb = v[2] * 0.01f, wet = v[3] * 0.01f;
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        for (int c = 0; c < 2; ++c) {
            const float hz = 700.f * std::exp2(depth * std::sin(kTwoPi * (mPhaser.lfo + 0.25f * static_cast<float>(c))));
            const float t = std::tan(kPi * std::min(hz, mSr * 0.4f) / mSr), a = (t - 1.f) / (t + 1.f);
            float x = ch[c][i] + softSat(mPhaser.last[c] * fb);
            for (int k = 0; k < stages; ++k) { float& z = mPhaser.z[c][k]; const float y = a * x + z; z = x - a * y; x = y; }
            mPhaser.last[c] = x;
            ch[c][i] += wet * (x - ch[c][i]);
        }
        mPhaser.lfo += inc; if (mPhaser.lfo >= 1.f) mPhaser.lfo -= 1.f;
    }
}

void FxRack::flanger(const FxValues& v, float* l, float* r, int n) {
    const float inc = v[0] / mSr, base = 0.0006f * mSr, depth = v[1] * 0.01f * 0.0035f * mSr, fb = v[2] * 0.01f, wet = v[3] * 0.01f;
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        for (int c = 0; c < 2; ++c) {
            const float y = mFlange[c].readFrac(base + depth * (1.f + std::sin(kTwoPi * (mFlangeLfo + 0.25f * static_cast<float>(c)))));
            mFlange[c].push(ch[c][i] + softSat(y * fb));
            ch[c][i] = ch[c][i] * (1.f - 0.5f * wet) + y * wet;
        }
        mFlangeLfo += inc; if (mFlangeLfo >= 1.f) mFlangeLfo -= 1.f;
    }
}

void FxRack::tremolo(const FxValues& v, const FxTime& time, float* l, float* r, int n) {
    const float inc = sweep(mTrem.phase, v[2], v[0], time), depth = v[1] * 0.01f, ease = onePole(120.f, mSr);
    const int shape = static_cast<int>(v[3] + 0.5f);
    const double apart = v[4] > 0.5f ? 0.5 : 0.0;
    const auto wave = [&](double p) {  // loudest on the beat
        const auto x = static_cast<float>(p - std::floor(p));
        switch (shape) {
            case 1: return std::fabs(2.f * x - 1.f);
            case 2: return x < 0.5f ? 1.f : 0.f;
            case 3: return 1.f - x;
            default: return 0.5f + 0.5f * std::cos(kTwoPi * x);
        }
    };
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        for (int c = 0; c < 2; ++c) {
            const float goal = 1.f - depth * (1.f - wave(mTrem.phase + apart * c));
            mTrem.gain[c] += (goal - mTrem.gain[c]) * ease;  // corners would click
            ch[c][i] *= mTrem.gain[c];
        }
        mTrem.phase += inc; if (mTrem.phase >= 1.0) mTrem.phase -= 1.0;
    }
}

// A state-variable filter whose cutoff follows a sweep, the level of what comes in, or both.
void FxRack::filter(const FxValues& v, const FxTime& time, float* l, float* r, int n) {
    const float inc = sweep(mFilter.phase, v[6], v[4], time), k = 1.f / (0.6f * std::exp2(v[1] * 0.045f));
    const float att = 1.f - std::exp(-1.f / (0.004f * mSr)), rel = 1.f - std::exp(-1.f / (0.15f * mSr));
    const float follow = v[2] * 0.01f * 5.f, depth = v[3] * 0.01f * 3.f, wet = v[5] * 0.01f;
    const int type = static_cast<int>(v[7] + 0.5f);
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        const float level = std::max(std::fabs(l[i]), std::fabs(r[i]));
        mFilter.env += (level - mFilter.env) * (level > mFilter.env ? att : rel);
        const float octaves = follow * std::min(1.f, 2.f * mFilter.env) - depth * std::cos(kTwoPi * static_cast<float>(mFilter.phase));
        const float g = std::tan(kPi * std::clamp(v[0] * std::exp2(octaves), 20.f, mSr * 0.42f) / mSr);
        const float a1 = 1.f / (1.f + g * (g + k)), a2 = g * a1, a3 = g * a2;
        for (int c = 0; c < 2; ++c) {
            const float x = ch[c][i], d = x - mFilter.b[c];
            const float band = a1 * mFilter.a[c] + a2 * d, low = mFilter.b[c] + a2 * mFilter.a[c] + a3 * d;
            mFilter.a[c] = 2.f * band - mFilter.a[c]; mFilter.b[c] = 2.f * low - mFilter.b[c];
            const float y = type == 0 ? low : type == 1 ? k * band : x - k * band - low;
            ch[c][i] = x + wet * (y - x);
        }
        mFilter.phase += inc; if (mFilter.phase >= 1.0) mFilter.phase -= 1.0;
    }
}

// --- Colour ------------------------------------------------------------------------

// Fewer bits and fewer samples, on purpose without any smoothing.
void FxRack::crusher(const FxValues& v, float* l, float* r, int n) {
    const float drive = dbToGain(v[0]), steps = std::exp2(v[1] - 1.f), rate = 1.f / v[2], wet = v[3] * 0.01f;
    for (int i = 0; i < n; ++i) {
        mCrush.count += rate;
        if (mCrush.count >= 1.f) {
            mCrush.count -= 1.f;
            const auto crush = [&](float x) { return std::round(std::clamp(x * drive, -1.f, 1.f) * steps) / steps; };
            mCrush.held[0] = crush(l[i]); mCrush.held[1] = crush(r[i]);
        }
        l[i] += wet * (mCrush.held[0] - l[i]); r[i] += wet * (mCrush.held[1] - r[i]);
    }
}

// Works only on the difference between the sides, so in mono the sound is as it was.
void FxRack::image(const FxValues& v, float* l, float* r, int n) {
    const float width = v[0] * 0.01f, spread = v[1] * 0.01f * 0.8f;
    const int late = static_cast<int>(0.011f * mSr);
    for (int i = 0; i < n; ++i) {
        const float mid = 0.5f * (l[i] + r[i]);
        mImage.line.push(mid);
        const float side = mImage.cut.tick(0.5f * (l[i] - r[i]) * width + mImage.line.read(late) * spread, 0);
        l[i] = mid + side; r[i] = mid - side;
    }
}

}  // namespace riff
