#include "Fx.h"

#include <algorithm>
#include <cmath>

#include "Room.h"

namespace riff {
using namespace dsp;

namespace {
constexpr FxRange pick(int count, int def = 0) { return {0.f, static_cast<float>(count - 1), static_cast<float>(def), true}; }
constexpr FxRange kPercent{0, 100, 0}, kAll{0, 100, 100}, kGainDb{-12, 12, 0}, kLowCut{20, 1000, 20}, kMatch{-18, 18, 0}, kKnob{-1, 1, -1, true};
}  // namespace
#define KNOBS {kKnob, kKnob, kKnob, kKnob, kKnob, kKnob, kKnob, kKnob, kKnob, kKnob, kKnob, kKnob, kKnob, kKnob, kKnob, kKnob}

// What was added to an effect later defaults to doing nothing, so that older projects sound as they did.
const FxRange kFxRanges[kNumFx][kFxParams] = {
    /* Gate: threshold dB, release ms, attack ms, hold ms, floor dB (-80 is silence), detector low cut Hz */
    {{-80, 0, -55}, {5, 500, 60}, {0.1f, 50, 2}, {0, 500, 0}, {-80, 0, -80}, {20, 500, 20}},
    /* Compressor: threshold dB, ratio, attack ms, release ms, make-up dB, mix %, sidechain (0 off, else track + 1), sidechain low-pass (off, on),
       knee dB, detector (peak, RMS), style (clean, opto, FET), detector low cut Hz, automatic make-up (off, on) */
    {{-60, 0, -18}, {1, 20, 4}, {0.1f, 100, 10}, {10, 1000, 120}, {0, 24, 3}, kAll, {0, kMaxTracks, 0, true}, pick(2, 1),
     {0, 24, 6}, pick(2), pick(3), {20, 500, 20}, pick(2)},
    /* Overdrive: drive %, tone %, level dB, voice (screamer, blues, distortion, fuzz, big fuzz), mix % */
    {{0, 100, 30}, {0, 100, 55}, {-24, 24, 0}, pick(5), kAll},
    /* Amp: gain, bass, mid, treble, presence, level dB, channel (clean, crunch, modern, British, bass), cabinet (off, 4x12, 2x12, 1x12, 8x10),
       depth dB, sag %, microphone (centre to edge) % */
    {{0, 10, 6}, {0, 10, 5}, {0, 10, 5}, {0, 10, 5}, {0, 10, 5}, {-24, 12, -6}, pick(5, 2), pick(5, 1), kGainDb, kPercent, kPercent},
    /* EQ: low cut Hz, low dB, lo-mid Hz, lo-mid dB, hi-mid Hz, hi-mid dB, high dB, high cut Hz; low Hz, high Hz, lo-mid Q, hi-mid Q,
       slopes of the cuts (12, 24, 48 dB an octave), level dB. A cut at the end of its range is off. */
    {{20, 500, 20}, {-18, 18, 0}, {100, 2000, 400}, {-18, 18, 0}, {500, 8000, 2500}, {-18, 18, 0}, {-18, 18, 0}, {1000, 20000, 20000},
     {40, 500, 110}, {1500, 16000, 7000}, {0.3f, 12, 1}, {0.3f, 12, 1}, pick(3), pick(3), {-18, 18, 0}},
    /* Chorus: rate Hz, depth %, mix %, voices (1 to 3), width %, low cut Hz, delay ms */
    {{0.05f, 8, 0.8f}, {0, 100, 50}, {0, 100, 40}, pick(3), kAll, kLowCut, {7, 30, 12}},
    /* Delay: division, feedback %, tone %, mix %, kind (ping-pong, stereo, mono), sync (song, free), time ms, low cut Hz, wow %, drive %, duck %, dry (kept, faded) */
    {pick(10, 3), {0, 90, 35}, {0, 100, 60}, {0, 100, 25}, pick(3), pick(2), {20, 1900, 350}, kLowCut, kPercent, kPercent, kPercent, pick(2)},
    /* Reverb: size %, damping %, pre-delay ms, mix %, kind (classic, room, hall, plate, spring, shimmer), low cut Hz, width %, movement %, dry (kept, faded), shimmer %, hold (off, on) */
    {{0, 100, 50}, {0, 100, 40}, {0, 100, 10}, {0, 100, 20}, pick(6), kLowCut, kAll, kPercent, pick(2), {0, 100, 50}, pick(2)},
    /* Neural: input dB, bass, mid, treble, presence, level dB, stereo, cabinet (off, 4x12, file, 2x12, 1x12, 8x10) */
    {{-24, 24, 0}, {0, 10, 5}, {0, 10, 5}, {0, 10, 5}, {0, 10, 5}, {-24, 24, 0}, pick(2, 1), pick(6, 1)},
    /* Limiter: gain dB, ceiling dB, release ms, release (as set, automatic) */ {{0, 24, 0}, {-20, 0, -0.3f}, {10, 1000, 100}, pick(2)},
    /* Multiband: low, mid and high threshold dB, ratio, the two crossovers Hz, make-up dB, mix %, low, mid and high level dB, attack %, release %, listen (all, low, mid, high) */
    {{-60, 0, -20}, {-60, 0, -20}, {-60, 0, -20}, {1, 20, 3}, {40, 1000, 160}, {1000, 12000, 3000}, {0, 24, 2}, kAll, kGainDb, kGainDb, kGainDb, {25, 400, 100}, {25, 400, 100}, pick(4)},
    /* De-esser: frequency Hz, threshold dB, range dB, listen (all, only what is cut), what to turn down (highs, everything) */
    {{2000, 12000, 6000}, {-60, 0, -30}, {0, 24, 10}, pick(2), pick(2)},
    /* Phaser: rate Hz, depth %, feedback %, mix %, stages (4 6 8 12), sync, centre Hz, stereo % */
    {{0.05f, 8, 0.4f}, {0, 100, 70}, {0, 90, 30}, {0, 100, 50}, pick(4, 1), pick(7), {200, 3000, 700}, kAll},
    /* Flanger: rate Hz, depth %, feedback %, mix %, sync, delay ms, stereo % */
    {{0.05f, 5, 0.2f}, {0, 100, 60}, {-90, 90, 40}, {0, 100, 50}, pick(7), {0.1f, 5, 0.6f}, kAll},
    /* Tremolo: rate Hz, depth %, sync, shape (sine, triangle, square, ramp), image (together, side to side), kind (volume, harmonic) */
    {{0.1f, 20, 5}, {0, 100, 60}, pick(7), pick(4), pick(2), pick(2)},
    /* Auto filter: cutoff Hz, resonance %, envelope %, LFO depth %, rate Hz, mix %, sync, type (low, band, high, notch), slope (12, 24 dB an octave), drive dB, stereo %, shape (as Tremolo) */
    {{40, 16000, 900}, {0, 100, 35}, {-100, 100, 0}, {0, 100, 40}, {0.05f, 20, 1}, kAll, pick(7, 2), pick(4), pick(2), {0, 24, 0}, kPercent, pick(4)},
    /* Bitcrusher: drive dB, bits, downsampling, mix %, tone Hz, jitter % */ {{0, 36, 0}, {1, 16, 8}, {1, 40, 6}, kAll, {500, 20000, 20000}, kPercent},
    /* Stereo image: width %, spread %, mono below Hz */ {{0, 200, 120}, {0, 100, 30}, {20, 500, 100}},
    /* Gain: dB (-60 is silence), balance, channels (stereo, swapped, mono, left, right), upside down (neither, left, right, both), mute */
    {{-60, 24, 0}, {-100, 100, 0}, pick(5), pick(4), pick(2)},
    /* Tuner: A4 in Hz, output (through, muted) */ {{430, 450, 440}, pick(2)},
    /* Loudness: target LUFS, only shown */ {{-24, -6, -14}},
    /* Saturator: drive dB, type (tape, tube, transformer, clipper), tone dB, level dB, mix % */ {{0, 36, 8}, pick(4), kGainDb, {-24, 24, 0}, kAll},
    /* Transient shaper: attack %, sustain %, level dB, mix % */ {{-100, 100, 0}, {-100, 100, 0}, {-24, 24, 0}, kAll},
    /* Octaver: one down, two down, one up, dry %, tone Hz */ {{0, 100, 60}, kPercent, kPercent, kAll, {100, 2000, 400}},
    /* Pitch shifter: semitones, cents, mix %, second voice semitones, its level %, dry (kept, faded) */
    {{-12, 12, 7, true}, {-50, 50, 0}, {0, 100, 50}, {-12, 12, 12, true}, kPercent, pick(2, 1)},
    /* Pitch correction: key, scale, speed ms, amount %, A4 in Hz */ {pick(12), pick(7), {1, 500, 40}, kAll, {430, 450, 440}},
    /* Rotary speaker: speed (slow, fast, stopped), drive %, horn against drum, width %, mix % */ {pick(3), {0, 100, 20}, {-100, 100, 0}, kAll, kAll},
    /* Ring modulator: Hz, kind (ring, shift up, shift down), mix % */ {{1, 5000, 200}, pick(3), {0, 100, 50}},
    /* Exciter: above Hz, amount %, level %, listen (all, only what is added) */ {{1000, 10000, 3500}, {0, 100, 40}, {0, 100, 30}, pick(2)},
    /* Graphic EQ: 31 Hz to 16 kHz in octaves, level, all dB */ {kGainDb, kGainDb, kGainDb, kGainDb, kGainDb, kGainDb, kGainDb, kGainDb, kGainDb, kGainDb, kGainDb},
    /* Convolution: mix %, pre-delay ms, length %, low cut Hz, high cut Hz, width %, level dB, dry (kept, faded) */
    {{0, 100, 25}, {0, 190, 0}, {10, 100, 100}, kLowCut, {1000, 20000, 20000}, {0, 150, 100}, {-24, 12, 0}, pick(2)},
    /* Dynamic EQ: for each of three bands Hz, Q, threshold dB and range dB; then attack ms, release ms, listen (all, or what one band hears) */
    {{30, 1000, 250}, {0.3f, 10, 1}, {-60, 0, -30}, {-18, 18, -6}, {200, 8000, 2500}, {0.3f, 10, 1.5f}, {-60, 0, -30}, {-18, 18, -6},
     {1000, 16000, 7000}, {0.3f, 10, 1.5f}, {-60, 0, -36}, {-18, 18, -6}, {0.5f, 100, 8}, {20, 1000, 120}, pick(4)},
    /* Match EQ: fourteen bands from 40 Hz to 16 kHz in dB, amount %, level dB */
    {kMatch, kMatch, kMatch, kMatch, kMatch, kMatch, kMatch, kMatch, kMatch, kMatch, kMatch, kMatch, kMatch, kMatch, kAll, kMatch},
    /* Spectral: kind (freeze, blur, clean, whisper), amount %, hold (off, on), threshold dB, mix % */
    {pick(4), {0, 100, 50}, pick(2), {-90, -10, -50}, kAll},
    /* Beat repeat: length (1/4 1/8 1/8T 1/16 1/16T 1/32), every (1 2 4 8 16 beats), where in it and for how long (in eighths of it), chance %, fading %,
       semitones each time, direction (forwards, backwards, in turn), song (replaced, kept), now (off, on) */
    {pick(6, 3), pick(5, 2), pick(8, 6), pick(8, 1), kAll, {0, 60, 0}, {-12, 12, 0, true}, pick(3), pick(2), pick(2)},
    /* Vocoder: carrier (this track, saw, wide saws, noise), note, chord (one, octave, fifth, major, minor, fourth), pitch (the note, the voice's), bands (8 12 20 32),
       shift semitones, voice from (0 this track, else track + 1), attack ms, release ms, consonants %, mix %, level dB */
    {pick(4, 1), {24, 84, 48, true}, pick(6), pick(2), pick(4, 2), {-12, 12, 0}, {0, kMaxTracks, 0, true}, {1, 50, 3}, {5, 500, 40}, {0, 100, 40}, kAll, {-24, 24, 0}},
    /* Harmonizer: key, scale, steps and level % of three voices, width %, human %, dry %, A4 in Hz */
    {pick(12), pick(7, 1), {-7, 7, 2, true}, {0, 100, 70}, {-7, 7, 0, true}, {0, 100, 70}, {-7, 7, 0, true}, {0, 100, 70}, {0, 100, 60}, {0, 100, 30}, kAll, {430, 450, 440}},
    /* Eight plug-ins from others: how each of sixteen knobs is set, from 0 to 1, or below that as the plug-in has it */
    KNOBS,
    KNOBS,
    KNOBS,
    KNOBS,
    KNOBS,
    KNOBS,
    KNOBS,
    KNOBS,
};

namespace {
// Beats in a sweep, by the "sync" choice; 0 is free.
constexpr double kSync[7] = {0, 4, 2, 1, 0.5, 1.0 / 3, 0.25};

bool chosen(float v) { return v > 0.5f; }
int choice(float v) { return static_cast<int>(v + 0.5f); }

// How much of the dry sound stays: all of it, as `kept` says, or less and less of it from half way.
float dryPart(bool faded, float wet, float kept) { return faded ? std::min(1.f, 2.f - 2.f * wet) : kept; }
float wetPart(bool faded, float wet) { return faded ? std::min(1.f, 2.f * wet) : wet; }

// From 1 at the start of a turn down to 0. Shapes: sine, triangle, square, ramp.
float lfoWave(int shape, double p) {
    const auto x = static_cast<float>(p - std::floor(p));
    switch (shape) {
        case 1: return std::fabs(2.f * x - 1.f);
        case 2: return x < 0.5f ? 1.f : 0.f;
        case 3: return 1.f - x;
        default: return 0.5f + 0.5f * std::cos(kTwoPi * x);
    }
}

// Where a ratio's straight line and its knee put the gain, in dB, for a level `over` the threshold.
float squeeze(float over, float slope, float knee) {
    if (over > knee * 0.5f) return slope * over;
    if (over > -knee * 0.5f) { const float k = over + knee * 0.5f; return slope * k * k / (2.f * knee); }
    return 0.f;
}
}  // namespace

void FxRack::prepare(float sr) {
    mSr = sr;
    mUnits = {};
    mStarted = false;
    for (auto& l : mChorus) l.prepare(static_cast<int>(sr * 0.05f));
    for (auto& l : mDelay) l.prepare(static_cast<int>(sr * 2.f) + 4);
    mPre.prepare(static_cast<int>(sr * 0.2f));
    static constexpr float kMs[kLines] = {29.7f, 37.1f, 41.1f, 43.7f, 53.3f, 61.9f, 71.3f, 79.9f};
    for (int i = 0; i < kLines; ++i) {
        mFdnLen[i] = static_cast<int>(kMs[i] * 0.001f * sr) | 1;
        mFdn[i].prepare(mFdnLen[i] + 1);
    }
    for (auto& l : mFlange) l.prepare(static_cast<int>(sr * 0.013f) + 4);
    static constexpr float kPassMs[4] = {4.77f, 3.6f, 12.73f, 9.31f};  // after Dattorro
    for (int k = 0; k < 4; ++k) {
        mRoom.len[k] = static_cast<int>(kPassMs[k] * 0.001f * sr);
        for (int c = 0; c < 2; ++c) mRoom.pass[c][k].prepare(mRoom.len[k] + 32 * (c + 1));
    }
    mRoom.up.prepare(sr, 8.f, 30.f, 5.f);
    for (auto& l : mSpring.line) l.prepare(static_cast<int>(sr * 0.06f));
    mTuner.ear.prepare(sr, 28.f);
    mLoud.meter.prepare(sr);
    mShift.tape.prepare(sr, 4.f, 26.f, 4.f);
    mShift.late = static_cast<int>(sr * 0.007f);  // on average: it wanders about this
    mCorrect.ear.prepare(sr, 65.f);
    mCorrect.tape.prepare(sr, 2.5f, 19.f, 3.f);
    mCorrect.late = static_cast<int>(sr * 0.003f);
    mRotary.horn.prepare(static_cast<int>(sr * 0.004f)); mRotary.drum.prepare(static_cast<int>(sr * 0.004f));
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
    for (auto& l : mConv.pre) l.prepare(static_cast<int>(sr * 0.2f) + 2);
    if (mSpace && mSpace->room()) mSpace->room()->prepare(sr);
    mSpectral.prepare(); mRepeat.prepare(sr); mVocoder.prepare(sr); mHarmony.prepare(sr);
    mFresh.fill(true);
}

// Clears stale state when an effect joins the chain, so old tails never reappear.
void FxRack::onEnabled(FxType t) {
    mFresh[static_cast<size_t>(t)] = true;
    switch (t) {
        case FxType::Gate: mGateEnv = mGateGain = 0.f; mGateHeld = 0; mGateCut.clear(); break;
        case FxType::Compressor: mCompGainDb = mKeyLow = mCompMean = mCompMemory = 0.f; mCompCut.clear(); break;
        case FxType::Overdrive: mOd = {}; break;
        case FxType::Amp: mAmp = {}; break;
        case FxType::Eq: for (auto* set : {&mEq, &mEqLow, &mEqHigh}) for (auto& b : *set) b.clear(); mEqCuts[0] = mEqCuts[1] = 0; break;
        case FxType::Chorus: for (auto& l : mChorus) l.reset(); mChorusLow[0] = mChorusLow[1] = 0.f; break;
        case FxType::Delay: for (auto& l : mDelay) l.reset(); mDelayLp[0] = mDelayLp[1] = mDelayLow[0] = mDelayLow[1] = mDelayDuck = mDelaySamples = 0.f; break;
        case FxType::Reverb:
            mPre.reset(); for (auto& l : mFdn) l.reset(); mFdnLp.fill(0.f);
            for (auto& side : mRoom.pass) for (auto& l : side) l.reset();
            mRoom.low[0] = mRoom.low[1] = mRoom.back = 0.f; mRoom.up.reset(); mRoom.head = mRoom.up.start();
            for (auto& z : mSpring.z) z[0] = z[1] = 0.f;
            for (auto& l : mSpring.line) l.reset();
            mSpring.lp = mSpring.dc = mSpring.damp[0] = mSpring.damp[1] = 0.f;
            break;
        case FxType::Neural: mNeural = {}; break;
        case FxType::Limiter:
            for (auto& x : mLim.x) std::fill(x.begin(), x.end(), 0.f);
            std::fill(mLim.gain.begin(), mLim.gain.end(), 1.f);
            mLim.n = mLim.head = mLim.tail = 0; mLim.sum = mLim.size; mLim.env = 1.f; mLim.drive = mLim.busy = 0.f;
            break;
        case FxType::Multiband: mMulti.low.clear(); mMulti.high.clear(); mMulti.align.clear(); mMulti.gain = {}; break;
        case FxType::DeEsser: mDeEss.split.clear(); mDeEss.gain = mDeEss.env = 0.f; break;
        case FxType::Phaser: mPhaser = {}; break;
        case FxType::Flanger: for (auto& l : mFlange) l.reset(); break;
        case FxType::Tremolo: mTrem = {}; break;
        case FxType::Filter: mFilter = {}; break;
        case FxType::Crusher: mCrush = {}; break;
        case FxType::Image: mImage.line.reset(); mImage.cut.clear(); break;
        case FxType::Gain: mGain = {}; break;
        case FxType::Tuner: mTuner.ear.reset(); mTuner.open = 1.f; break;
        case FxType::Loudness: mLoud.meter.reset(); mLoud.past = {}; mLoud.at = 0; mLoud.peak = 0.f; mLoud.playing = false; for (auto& r : mLoudSays) r.store(LoudnessMeter::kSilent, std::memory_order_relaxed); break;
        case FxType::Saturator: mSat = {}; break;
        case FxType::Transient: mTrans = {}; break;
        case FxType::Octaver: mOct = {}; break;
        case FxType::PitchShift: mShift.tape.reset(); mShift.head[0] = mShift.head[1] = mShift.tape.start(mShift.late); mShift.dry = 1.f; break;
        case FxType::PitchCorrect: mCorrect.ear.reset(); mCorrect.tape.reset(); mCorrect.head = mCorrect.tape.start(mCorrect.late); mCorrect.by = mCorrect.goal = mCorrect.period = 0.f; mCorrect.note = -1; mCorrect.lost = 0; break;
        case FxType::Rotary: mRotary.split.clear(); mRotary.bright.clear(); mRotary.horn.reset(); mRotary.drum.reset(); break;
        case FxType::RingMod: mRing = {}; break;
        case FxType::Exciter: mExcite = {}; break;
        case FxType::GraphicEq: for (auto& b : mGraphic) b.clear(); break;
        case FxType::Convolution: for (auto& l : mConv.pre) l.reset(); mConv.low[0] = mConv.low[1] = mConv.high[0] = mConv.high[1] = mConv.fade = 0.f; mConv.quiet = 0; mConv.asleep = true; break;
        case FxType::DynamicEq: mDynamic.reset(); break;
        case FxType::MatchEq: for (auto& b : mMatch) b.clear(); break;
        case FxType::Spectral: mSpectral.reset(); break;
        case FxType::BeatRepeat: mRepeat.reset(); break;
        case FxType::Vocoder: mVocoder.reset(); break;
        case FxType::Harmonizer: mHarmony.reset(); break;
        default: break;
    }
}

void FxRack::ToneStack::design(const FxValues& v, int box, float sr) {
    bass.shelf(false, 130.f, (v[1] - 5.f) * 2.6f, sr);
    mid.peak(620.f, 0.8f, (v[2] - 5.f) * 2.4f, sr);
    treble.shelf(true, 2600.f, (v[3] - 5.f) * 2.2f, sr);
    presence.peak(4200.f, 0.9f, (v[4] - 5.f) * 1.8f, sr);
    // The 4x12 is a close-miked closed one, shaped after real reamped guitar: cone thump, scooped mids, bite around
    // 3 kHz, then a steep fall that hides the fizz of a clipped signal. The others are drawn from how such boxes differ.
    struct Bell { float hz, q, db; };
    struct Box { float cut, cutQ; Bell bell[3]; float top[2]; };
    static constexpr Box kBoxes[4] = {
        {60, 0.9f, {{95, 0.8f, 6.5f}, {900, 0.55f, -9}, {2750, 1.4f, 7}}, {5000, 5200}},
        {85, 0.8f, {{130, 1, 4}, {500, 0.6f, -4}, {3200, 1.3f, 6}}, {5600, 6200}},
        {100, 0.9f, {{160, 1, 4}, {700, 0.7f, -3}, {2400, 1.2f, 4}}, {4600, 5600}},
        {42, 0.8f, {{80, 0.9f, 4}, {450, 0.7f, -3}, {1800, 1, 4}}, {4200, 5200}},
    };
    const Box& b = kBoxes[std::clamp(box, 0, 3)];
    cab[0].highPass(b.cut, b.cutQ, sr);
    for (int i = 0; i < 3; ++i) cab[1 + i].peak(b.bell[i].hz, b.bell[i].q, b.bell[i].db, sr);
    cab[4].lowPass(b.top[0], 0.7f, sr);
    cab[5].lowPass(b.top[1], 0.6f, sr);
}

// Recomputes filter coefficients, only when a knob actually moved.
void FxRack::update(FxType t, const FxValues& v) {
    const auto i = static_cast<size_t>(t);
    if (!mFresh[i] && mCached[i] == v) return;
    mFresh[i] = false;
    mCached[i] = v;
    if (t == FxType::Eq) {
        mEq[0].shelf(false, v[8], v[1], mSr);
        mEq[1].peak(v[2], v[10], v[3], mSr);
        mEq[2].peak(v[4], v[11], v[5], mSr);
        mEq[3].shelf(true, v[9], v[6], mSr);
        static constexpr float kQ[3][4] = {{0.70710678f}, {0.54119610f, 1.3065630f}, {0.50979558f, 0.60134489f, 0.89997622f, 2.5629154f}};  // Butterworth
        const bool used[2] = {v[0] > 20.5f, v[7] < 19900.f};
        for (int side = 0; side < 2; ++side) {
            auto& set = side ? mEqHigh : mEqLow;
            const int slope = std::clamp(choice(v[12 + side]), 0, 2), count = used[side] ? 1 << slope : 0;
            for (int k = mEqCuts[side]; k < count; ++k) set[k].clear();
            mEqCuts[side] = count;
            for (int k = 0; k < count; ++k) if (side) set[k].lowPass(v[7], kQ[slope][k], mSr); else set[k].highPass(v[0], kQ[slope][k], mSr);
        }
    } else if (t == FxType::Amp) {
        static constexpr float kTight[5] = {60, 60, 85, 75, 28};  // loose lows turn to mud under gain
        mAmp.tight.highPass(kTight[std::clamp(choice(v[6]), 0, 4)], 0.707f, mSr);
        mAmp.tone.design(v, choice(v[7]) - 1, mSr);
        mAmp.depth.peak(100.f, 0.7f, v[8], mSr);
        mAmp.edge.shelf(true, 2200.f, v[10] * -0.1f, mSr);
    } else if (t == FxType::Neural) {
        const int cab = choice(v[7]);
        mNeural.tone.design(v, cab > 2 ? cab - 2 : 0, mSr);
    } else if (t == FxType::Gate) {
        mGateCut.highPass(v[5], 0.707f, mSr);
    } else if (t == FxType::Compressor) {
        mCompCut.highPass(v[11], 0.707f, mSr);
    } else if (t == FxType::Tremolo) {
        mTrem.split.design(700.f, mSr);
    } else if (t == FxType::Crusher) {
        mCrush.tone.lowPass(v[4], 0.707f, mSr);
    } else if (t == FxType::Saturator) {
        const int type = choice(v[1]);
        // Tape is driven brighter than it is played back, which is why its highs give way first.
        mSat.before.shelf(true, 3000.f, type == 0 ? 5.f : 0.f, mSr);
        mSat.after.shelf(true, 3000.f, type == 0 ? -5.5f : 0.f, mSr);
        mSat.bump.peak(type == 0 ? 70.f : 110.f, 0.8f, type == 0 ? 1.5f : type == 2 ? 2.f : 0.f, mSr);
        mSat.tone.shelf(true, 2500.f, v[2], mSr);
    } else if (t == FxType::Octaver) {
        mOct.in.lowPass(std::min(v[4], 700.f), 0.707f, mSr);
        mOct.out.lowPass(v[4], 0.707f, mSr);
    } else if (t == FxType::Rotary) {
        mRotary.split.design(800.f, mSr);
        mRotary.bright.lowPass(7000.f, 0.6f, mSr);
    } else if (t == FxType::Exciter) {
        mExcite.in.highPass(v[0], 0.707f, mSr);
        mExcite.out.highPass(v[0], 0.707f, mSr);
    } else if (t == FxType::GraphicEq) {
        for (int k = 0; k < 10; ++k) mGraphic[k].peak(31.25f * std::exp2(static_cast<float>(k)), 1.41f, v[k], mSr);
    } else if (t == FxType::MatchEq) {
        for (int k = 0; k < kMatchBands; ++k) mMatch[k].peak(40.f * std::pow(400.f, static_cast<float>(k) / (kMatchBands - 1)), 2.1f, v[k] * v[14] * 0.01f, mSr);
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

int FxRack::latency(uint64_t chain, FxType until) const {
    int sum = 0;
    for (int s = 0; s < kFxSlots; ++s) {
        const auto slot = static_cast<uint8_t>(chain >> (8 * s));
        const auto t = static_cast<FxType>((slot & 0x7F) - 1);
        if (slot == 0) continue;
        if (t == until) break;
        if (slot & 0x80) continue;
        if (t == FxType::Limiter) sum += mLim.size + 5;  // looking ahead, and between the samples
        else if (t == FxType::PitchShift) sum += mShift.late;
        else if (t == FxType::PitchCorrect) sum += mCorrect.late;
        else if (t == FxType::Spectral) sum += SpectralFx::kSize;
        else if (const auto* g = isGuest(t) && mGuests ? (*mGuests)[guestOf(t)].load(std::memory_order_acquire) : nullptr) sum += std::clamp(g->latency(), 0, Guest::kLatest);
    }
    return sum;
}

void FxRack::process(uint64_t chain, const std::array<FxValues, kNumFx>& values, const FxTime& time, const FxKeys& keys, float* l, float* r, int n) {
    uint64_t present = 0;
    const float step = 1.f / (0.008f * mSr);
    for (int s = 0; s < kFxSlots; ++s) {
        const auto slot = static_cast<uint8_t>(chain >> (8 * s));
        const int id = (slot & 0x7F) - 1;
        if (id < 0 || id >= kNumFx || (present & (1ull << id))) continue;
        present |= 1ull << id;
        const auto t = static_cast<FxType>(id);
        const float goal = slot & 0x80 ? 0.f : 1.f;
        Unit& u = mUnits[static_cast<size_t>(id)];
        if (!u.on) {
            if (goal == 0.f) { if (auto* g = isGuest(t) && mGuests ? (*mGuests)[guestOf(t)].load(std::memory_order_acquire) : nullptr) g->rest(); continue; }
            onEnabled(t);
            u = {values[static_cast<size_t>(id)], mStarted ? 0.f : 1.f, true};
        }
        const bool fading = u.blend != goal;
        if (fading) { std::copy_n(l, n, mDry[0].data()); std::copy_n(r, n, mDry[1].data()); }
        if (isGuest(t)) guest(t, values[static_cast<size_t>(id)], time, l, r, n);
        else run(t, values[static_cast<size_t>(id)], time, keys, l, r, n);
        if (fading) {
            for (int i = 0; i < n; ++i) {
                u.blend = goal > u.blend ? std::min(goal, u.blend + step) : std::max(goal, u.blend - step);
                l[i] = mDry[0][i] + u.blend * (l[i] - mDry[0][i]); r[i] = mDry[1][i] + u.blend * (r[i] - mDry[1][i]);
            }
            if (u.blend == 0.f) { u.on = false; reduced(t, 0.f); }
        }
    }
    for (int id = 0; id < kNumFx; ++id)
        if (!(present & (1ull << id)) && mUnits[static_cast<size_t>(id)].on) { mUnits[static_cast<size_t>(id)].on = false; reduced(static_cast<FxType>(id), 0.f); }
    mStarted = true;
    mBegun = nullptr;
}

void FxRack::begin(uint64_t chain, const std::array<FxValues, kNumFx>& values, const float* l, const float* r, int n) {
    const auto t = static_cast<FxType>(static_cast<int>(chain & 0x7F) - 1);
    if (!mGuests || (chain & 0x80) || !isGuest(t)) return;
    auto* g = (*mGuests)[guestOf(t)].load(std::memory_order_acquire);
    if (!g || !g->plays()) return;
    g->ask(mTime, mNotes, values[static_cast<size_t>(t)], l, r, n);
    mBegun = g;
}

// One that does not answer is left out, or if it is an instrument is silent.
void FxRack::guest(FxType t, const FxValues& knobs, const FxTime& time, float* l, float* r, int n) {
    auto* g = mGuests ? (*mGuests)[guestOf(t)].load(std::memory_order_acquire) : nullptr;
    if (!g) return;
    if (g != mBegun) {
        GuestTime then = mTime;  // of the song. This is where the sound is
        then.beat = time.beat;
        while (then.bar > then.beat) then.bar -= 4.0 * then.numerator / then.denominator;
        g->ask(then, mNotes, knobs, l, r, n);
    }
    if (!g->answer(l, r, n) && g->plays()) { std::fill_n(l, n, 0.f); std::fill_n(r, n, 0.f); }
}

// Runs an effect in short pieces for as long as a knob is on its way to where it was put.
void FxRack::run(FxType t, const FxValues& goal, const FxTime& time, const FxKeys& keys, float* l, float* r, int n) {
    constexpr int kPiece = 16;
    auto& now = mUnits[static_cast<size_t>(t)].now;
    const auto& ranges = kFxRanges[static_cast<size_t>(t)];
    const float follow = 1.f - std::exp(-static_cast<float>(kPiece) / (0.015f * mSr));
    for (int at = 0; at < n;) {
        bool moving = false;
        for (size_t p = 0; p < kFxParams; ++p) {
            if (now[p] == goal[p]) continue;
            const float gap = goal[p] - now[p];
            if (ranges[p].step || std::fabs(gap) < 1e-4f * std::max(std::fabs(goal[p]), 0.1f)) { now[p] = goal[p]; continue; }
            now[p] += gap * follow; moving = true;
        }
        const int piece = moving ? std::min(kPiece, n - at) : n - at;
        FxTime then = time;
        then.beat += at * time.bpm / (60.0 * mSr);
        update(t, now);
        apply(t, now, then, keys.after(at), l + at, r + at, piece);
        at += piece;
    }
}

void FxRack::apply(FxType t, const FxValues& v, const FxTime& time, const FxKeys& keys, float* l, float* r, int n) {
    switch (t) {
        case FxType::Gate: gate(v, l, r, n); break;
        case FxType::Compressor: compressor(v, keys.compressor, l, r, n); break;
        case FxType::Overdrive: overdrive(v, l, r, n); break;
        case FxType::Amp: amp(v, l, r, n); break;
        case FxType::Eq: eq(v, l, r, n); break;
        case FxType::Chorus: chorus(v, l, r, n); break;
        case FxType::Delay: delay(v, time.bpm, l, r, n); break;
        case FxType::Reverb: if (choice(v[4]) == 4) spring(v, l, r, n); else reverb(v, l, r, n); break;
        case FxType::Neural: neural(v, l, r, n); break;
        case FxType::Limiter: limiter(v, l, r, n); break;
        case FxType::Multiband: multiband(v, l, r, n); break;
        case FxType::DeEsser: deEsser(v, l, r, n); break;
        case FxType::Phaser: phaser(v, time, l, r, n); break;
        case FxType::Flanger: flanger(v, time, l, r, n); break;
        case FxType::Tremolo: tremolo(v, time, l, r, n); break;
        case FxType::Filter: filter(v, time, l, r, n); break;
        case FxType::Crusher: crusher(v, l, r, n); break;
        case FxType::Image: image(v, l, r, n); break;
        case FxType::Gain: gain(v, l, r, n); break;
        case FxType::Tuner: tuner(v, l, r, n); break;
        case FxType::Loudness: loudness(time, l, r, n); break;
        case FxType::Saturator: saturator(v, l, r, n); break;
        case FxType::Transient: transient(v, l, r, n); break;
        case FxType::Octaver: octaver(v, l, r, n); break;
        case FxType::PitchShift: pitchShift(v, time.live, l, r, n); break;
        case FxType::PitchCorrect: pitchCorrect(v, l, r, n); break;
        case FxType::Rotary: rotary(v, l, r, n); break;
        case FxType::RingMod: ringMod(v, l, r, n); break;
        case FxType::Exciter: exciter(v, l, r, n); break;
        case FxType::GraphicEq: graphicEq(v, l, r, n); break;
        case FxType::Convolution: convolution(v, l, r, n); break;
        case FxType::DynamicEq: dynamicEq(v, l, r, n); break;
        case FxType::MatchEq: matchEq(v, l, r, n); break;
        case FxType::Spectral: spectral(v, l, r, n); break;
        case FxType::BeatRepeat: beatRepeat(v, time, l, r, n); break;
        case FxType::Vocoder: vocoder(v, keys.vocoder, l, r, n); break;
        case FxType::Harmonizer: harmonizer(v, l, r, n); break;
        default: break;
    }
}

void FxRack::gate(const FxValues& v, float* l, float* r, int n) {
    const float open = dbToGain(v[0]), close = open * 0.6f;  // hysteresis prevents chatter
    const float envFall = decayCoef(0.05f, mSr), up = 1.f - decayCoef(v[2] * 0.001f, mSr), down = decayCoef(v[1] * 0.001f, mSr);
    const float floor = v[4] > -79.5f ? dbToGain(v[4]) : 0.f;
    const int hold = static_cast<int>(v[3] * 0.001f * mSr);
    const bool cut = v[5] > 20.5f;
    for (int i = 0; i < n; ++i) {
        const float x = cut ? std::max(std::fabs(mGateCut.tick(l[i], 0)), std::fabs(mGateCut.tick(r[i], 1))) : std::max(std::fabs(l[i]), std::fabs(r[i]));
        mGateEnv = std::max(x, mGateEnv * envFall);
        if (mGateEnv > open || (mGateEnv > close && mGateGain > 0.5f)) { mGateGain += (1.f - mGateGain) * up; mGateHeld = hold; }
        else if (mGateHeld > 0) --mGateHeld;
        else mGateGain *= down;
        const float g = floor + (1.f - floor) * mGateGain;
        l[i] *= g; r[i] *= g;
    }
    reduced(FxType::Gate, std::min(60.f, -20.f * std::log10(floor + (1.f - floor) * mGateGain + 1e-6f)));
}

void FxRack::compressor(const FxValues& v, const float* key, float* l, float* r, int n) {
    const float slope = 1.f / v[1] - 1.f, knee = v[8];
    const int style = choice(v[10]);  // clean, opto, FET
    const float quick = style == 2 ? 0.25f : 1.f;
    const float att = 1.f - std::exp(-1.f / (v[2] * quick * 0.001f * mSr)), rel = 1.f - std::exp(-1.f / (v[3] * 0.001f * mSr));
    const float makeup = dbToGain(v[4] + (chosen(v[12]) ? 0.5f * v[0] * slope : 0.f)), wet = v[5] * 0.01f;
    const float low = onePole(120.f, mSr), mean = 1.f - std::exp(-1.f / (0.015f * mSr));
    const float learn = 1.f - std::exp(-1.f / (0.8f * mSr)), forget = 1.f - std::exp(-1.f / (2.5f * mSr));
    const bool rms = chosen(v[9]), cut = v[11] > 20.5f;
    for (int i = 0; i < n; ++i) {
        float level;
        if (key) {
            mKeyLow += (key[i] - mKeyLow) * low;
            level = std::fabs(chosen(v[7]) ? mKeyLow : cut ? mCompCut.tick(key[i], 0) : key[i]);
        } else if (cut) level = std::max(std::fabs(mCompCut.tick(l[i], 0)), std::fabs(mCompCut.tick(r[i], 1)));
        else level = std::max(std::fabs(l[i]), std::fabs(r[i]));
        mCompMean += (level * level - mCompMean) * mean;
        if (rms) level = std::sqrt(2.f * mCompMean);  // a steady tone reads as its peak
        const float target = squeeze(20.f * std::log10(level + 1e-6f) - v[0], slope, knee);
        // An opto cell lets go quickly at first, then ever more slowly the longer it was lit.
        mCompMemory += (-mCompGainDb - mCompMemory) * (-mCompGainDb > mCompMemory ? learn : forget);
        const float slack = style == 1 ? 1.f / (1.f + 0.5f * mCompMemory) : 1.f;
        mCompGainDb += (target - mCompGainDb) * (target < mCompGainDb ? att : rel * slack);
        const float g = makeup * std::exp(mCompGainDb * 0.1151293f);
        const auto out = [&](float x) { float y = x * g; if (style == 2) y = softSat(1.4f * y) / 1.4f; return x + wet * (y - x); };
        l[i] = out(l[i]); r[i] = out(r[i]);
    }
    reduced(FxType::Compressor, -mCompGainDb);
}

// Mid-focused pedal: bass bypasses the clipper, which is what tightens a high-gain amp.
void FxRack::overdrive(const FxValues& v, float* l, float* r, int n) {
    const int voice = choice(v[3]);
    const float drive = v[0] * 0.01f, mix = v[4] * 0.01f, dc = onePole(10.f, mSr);
    const float lp = onePole(900.f + v[1] * v[1] * 0.75f, mSr);
    //                                        screamer blues distortion fuzz  big fuzz
    static constexpr float kLeast[5] = {6, 4, 12, 24, 20}, kSpan[5] = {36, 32, 36, 32, 34}, kCut[5] = {650, 120, 320, 50, 90};
    static constexpr float kLoud[5] = {0.8f, 0.75f, 0.42f, 0.4f, 0.6f};
    const float gain = dbToGain(kLeast[voice] + drive * kSpan[voice]), level = dbToGain(v[2]) * kLoud[voice], hp = onePole(kCut[voice], mSr);
    const float low = onePole(350.f, mSr), high = onePole(1300.f, mSr), tone = v[1] * 0.01f;
    float* ch[2] = {l, r};
    for (int c = 0; c < 2; ++c) {
        for (int i = 0; i < n; ++i) {
            const float x = ch[c][i];
            mOd.hp[c] += (x - mOd.hp[c]) * hp;
            const float in = (x - mOd.hp[c]) * gain;
            float y;
            if (voice == 0) {
                float a, b;
                mOd.up[c].up(in, a, b);
                y = mOd.down[c].down(softSat(a), softSat(b)) + 0.6f * mOd.hp[c];
            } else {
                const auto bend = [voice](float u) {
                    switch (voice) {
                        case 1: return softSat(u > 0.f ? u : 0.7f * u);              // soft, a little uneven
                        case 2: return std::clamp(1.1f * u, -1.f, 1.f);               // two diodes to earth
                        case 3: return u > 0.f ? softSat(2.f * u) : std::max(-0.55f, u);  // a transistor pushed off its middle
                        default: return softSat(2.5f * softSat(u));                   // one stage into another
                    }
                };
                if (voice < 3) y = mOd.over[c].run(in, bend);
                else y = mOd.over[c].run(in, [&](float u) {  // these all but square the wave, and need eight times the rate
                    float a, b;
                    mOd.more[c].up(u, a, b);
                    return mOd.less[c].down(bend(a), bend(b));
                });
                mOd.dc[c] += (y - mOd.dc[c]) * dc;
                y -= mOd.dc[c];
            }
            if (voice == 4) {  // its tone control goes from the lows to the highs, and leaves a hole between
                mOd.low[c] += (y - mOd.low[c]) * low; mOd.mid[c] += (y - mOd.mid[c]) * high;
                y = 1.4f * ((1.f - tone) * mOd.low[c] + tone * (y - mOd.mid[c]));
            } else { mOd.lp[c] += (y - mOd.lp[c]) * lp; y = mOd.lp[c]; }
            ch[c][i] = x + mix * (y * level - x);
        }
    }
}

void FxRack::amp(const FxValues& v, float* l, float* r, int n) {
    const int channel = choice(v[6]);
    //                                       clean crunch modern British bass
    static constexpr float kBase[5] = {-6, 6, 16, 9, -4}, kSpan[5] = {1.4f, 2.4f, 3.2f, 2.8f, 2.4f}, kSecond[5] = {1, 2.2f, 5, 3, 1.5f};
    static constexpr float kBias[5] = {0.05f, 0.18f, 0.18f, 0.28f, 0.1f}, kLoud[5] = {1.6f, 1, 1, 1, 1.5f}, kCouple[5] = {90, 90, 90, 160, 25};
    const float g1 = dbToGain(kBase[channel] + v[0] * kSpan[channel]), g2 = kSecond[channel];
    const float bias = kBias[channel], rest = softSat(bias);
    const float level = dbToGain(v[5]) * kLoud[channel];
    const bool cab = chosen(v[7]), depth = v[8] != 0.f, edge = cab && v[10] > 0.f;
    // Inter-stage coupling runs at four times the sample rate.
    const float hp = onePole(kCouple[channel], mSr * 4.f), lp = onePole(6000.f, mSr * 4.f), dc = onePole(10.f, mSr);
    // The supply drops under load and takes a moment to come back.
    const float sag = v[9] * 0.01f, load = 1.f - std::exp(-1.f / (0.012f * mSr)), back = 1.f - std::exp(-1.f / (0.16f * mSr));
    for (int i = 0; sag > 0.f && i < n; ++i) {
        const float x = std::min(1.f, std::max(std::fabs(l[i]), std::fabs(r[i])) * g1 * 0.35f);
        mAmp.sag += (x - mAmp.sag) * (x > mAmp.sag ? load : back);
        mDip[i] = 1.f / (1.f + 1.2f * sag * mAmp.sag);
    }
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
            a0 = stage(a0); a1 = stage(a1);  // in this order: it remembers
            const float d0 = mAmp.down2[c].down(a0, a1);
            mAmp.up2[c].up(b, b0, b1);
            b0 = stage(b0); b1 = stage(b1);
            const float d1 = mAmp.down2[c].down(b0, b1);
            float y = mAmp.down1[c].down(d0, d1);
            mAmp.dc[c] += (y - mAmp.dc[c]) * dc;
            y -= mAmp.dc[c];
            if (sag > 0.f) y *= mDip[i];
            y = mAmp.tone.eq(y, c);
            if (depth) y = mAmp.depth.tick(y, c);
            if (cab) y = mAmp.tone.cabinet(y, c);
            if (edge) y = mAmp.edge.tick(y, c);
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
    const int cab = choice(v[7]);
    // Our strings are hotter than an instrument-level recording, which captures expect. On the
    // way out, match the modelled amp's loudness and make up for what the 4x12 filters remove.
    const float in = dbToGain(v[0] - 6.f), out = dbToGain(v[5] + (cab == 1 || cab > 2 ? 10.f : 4.f));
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
            if (cab == 1 || cab > 2) y = mNeural.tone.cabinet(y, c);
            ch[c][i] = y * out;
        }
    if (cab == 2 && mImpulse) mImpulse->process(l, r, n, true);

    const float goal = awake ? 1.f : 0.f, step = 1.f - decayCoef(0.03f, mSr);
    for (int i = 0; i < n; ++i) {
        mNeural.fade += (goal - mNeural.fade) * step;
        l[i] *= mNeural.fade; r[i] *= mNeural.fade;
    }
}

void FxRack::eq(const FxValues& v, float* l, float* r, int n) {
    const auto through = [&](Biquad& b) { for (int i = 0; i < n; ++i) { l[i] = b.tick(l[i], 0); r[i] = b.tick(r[i], 1); } };
    for (int k = 0; k < mEqCuts[0]; ++k) through(mEqLow[k]);
    for (auto& b : mEq) through(b);
    for (int k = 0; k < mEqCuts[1]; ++k) through(mEqHigh[k]);
    if (v[14] != 0.f) { const float g = dbToGain(v[14]); for (int i = 0; i < n; ++i) { l[i] *= g; r[i] *= g; } }
}

void FxRack::chorus(const FxValues& v, float* l, float* r, int n) {
    const int voices = 1 + choice(v[3]);
    const float inc = v[0] / mSr, depth = v[1] * 0.01f * 0.006f * mSr, base = v[6] * 0.001f * mSr, wet = v[2] * 0.01f;
    const float share = 1.f / std::sqrt(static_cast<float>(voices)), apart = 0.25f * v[4] * 0.01f, low = onePole(v[5], mSr);
    const bool cut = v[5] > 20.5f;
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        for (int c = 0; c < 2; ++c) {
            mChorus[c].push(ch[c][i]);
            float y = 0.f;
            for (int k = 0; k < voices; ++k)
                y += mChorus[c].readSmooth(base * (1.f + 0.13f * static_cast<float>(k)) + depth * std::sin(kTwoPi * (mLfo + apart * static_cast<float>(c) + static_cast<float>(k) / static_cast<float>(voices))));
            y *= share;
            if (cut) { mChorusLow[c] += (y - mChorusLow[c]) * low; y -= mChorusLow[c]; }
            ch[c][i] += wet * (y - 0.4f * ch[c][i]);
        }
        mLfo += inc; if (mLfo >= 1.f) mLfo -= 1.f;
    }
}

void FxRack::delay(const FxValues& v, double bpm, float* l, float* r, int n) {
    // 1/16 1/8T 1/8 1/8. 1/4 1/2 1/16T 1/4T 1/4. 1/1
    static constexpr float kBeats[10] = {0.25f, 1.f / 3.f, 0.5f, 0.75f, 1.f, 2.f, 1.f / 6.f, 2.f / 3.f, 1.5f, 4.f};
    float seconds = chosen(v[5]) ? v[6] * 0.001f : kBeats[std::clamp(choice(v[0]), 0, 9)] * 60.f / static_cast<float>(bpm);
    while (seconds > 1.98f) seconds *= 0.5f;  // too long to hold: twice as often is still in time
    const float target = seconds * mSr;
    if (mDelaySamples == 0.f) mDelaySamples = target;
    const int kind = choice(v[4]);
    const bool faded = chosen(v[11]), cut = v[7] > 20.5f;
    const float fb = v[1] * 0.01f, mix = v[3] * 0.01f, wet = wetPart(faded, mix), dry = dryPart(faded, mix, 1.f);
    const float tone = onePole(600.f * std::exp2(v[2] * 0.045f), mSr), low = onePole(v[7], mSr), glide = onePole(4.f, mSr);
    const float wow = v[8] * 0.01f, drive = 1.f + v[9] * 0.05f, duck = v[10] * 0.08f;
    const float hear = 1.f - std::exp(-1.f / (0.005f * mSr)), rest = 1.f - std::exp(-1.f / (0.25f * mSr));
    for (int i = 0; i < n; ++i) {
        mDelaySamples += (target - mDelaySamples) * glide;
        float at = mDelaySamples;
        if (wow > 0.f) {  // the capstan turns unevenly: a slow drift and a faster flutter
            at += wow * mSr * (0.0016f * std::sin(kTwoPi * mDelaySway[0]) + 0.00016f * std::sin(kTwoPi * mDelaySway[1])) + wow * mSr * 0.0018f;
            mDelaySway[0] += 0.55f / mSr; if (mDelaySway[0] >= 1.f) mDelaySway[0] -= 1.f;
            mDelaySway[1] += 6.3f / mSr; if (mDelaySway[1] >= 1.f) mDelaySway[1] -= 1.f;
        }
        float y[2] = {mDelay[0].readSmooth(at), mDelay[1].readSmooth(at)};
        for (int c = 0; c < 2; ++c) {
            if (drive > 1.f) y[c] = softSat(y[c] * drive) / std::sqrt(drive);
            mDelayLp[c] += (y[c] - mDelayLp[c]) * tone; y[c] = mDelayLp[c];
            if (cut) { mDelayLow[c] += (y[c] - mDelayLow[c]) * low; y[c] -= mDelayLow[c]; }
        }
        const float mono = 0.5f * (l[i] + r[i]);
        if (kind == 0) {
            mDelay[0].push(mono + y[1] * fb);
            mDelay[1].push(y[0] * (fb > 0.f ? 1.f : 0.f));
        } else if (kind == 1) { mDelay[0].push(l[i] + y[0] * fb); mDelay[1].push(r[i] + y[1] * fb); }
        else { const float x = mono + 0.5f * (y[0] + y[1]) * fb; mDelay[0].push(x); mDelay[1].push(x); }
        const float level = std::max(std::fabs(l[i]), std::fabs(r[i]));
        mDelayDuck += (level - mDelayDuck) * (level > mDelayDuck ? hear : rest);
        const float w = wet / (1.f + duck * mDelayDuck);
        l[i] = dry * l[i] + y[0] * w; r[i] = dry * r[i] + y[1] * w;
    }
}

// Eight-line feedback delay network with a Hadamard mixing matrix. The later kinds spread what goes in over time
// first, and let the lines wander a little, so that no pitch of their own can build up.
void FxRack::reverb(const FxValues& v, float* l, float* r, int n) {
    struct Kind { float scale, shortest, octaves, early, wander; };
    static constexpr Kind kKinds[6] = {{1, 0.3f, 4.5f, 0, 0}, {0.42f, 0.15f, 3.6f, 0.7f, 0.25f}, {1, 0.6f, 4.3f, 0.15f, 0.5f}, {0.62f, 0.4f, 4, 0, 0.35f}, {}, {1, 1.2f, 3.4f, 0, 0.6f}};
    const int type = std::clamp(choice(v[4]), 0, 5);
    const Kind& kind = kKinds[type];
    const bool classic = type == 0, hold = chosen(v[10]), faded = chosen(v[8]), cut = v[5] > 20.5f, shimmer = type == 5;
    const float t60 = kind.shortest * std::exp2(v[0] * 0.01f * kind.octaves);
    const float damp = hold ? 1.f : onePole(12000.f * std::exp2(-v[1] * 0.035f), mSr), mix = v[3] * 0.01f, wet = wetPart(faded, mix) * 0.7f, dry = dryPart(faded, mix, 1.f - 0.3f * mix);
    const int pre = std::max(1, static_cast<int>(v[2] * 0.001f * mSr));
    const float low = onePole(v[5], mSr), width = v[6] * 0.01f, sway = (kind.wander + v[7] * 0.02f) * 0.00025f * mSr;
    std::array<float, kLines> g{}; std::array<int, kLines> len{};
    float loss = 0.f;
    for (int k = 0; k < kLines; ++k) {
        len[k] = classic ? mFdnLen[k] : static_cast<int>(static_cast<float>(mFdnLen[k]) * kind.scale);
        const float once = hold ? 1.f : std::pow(10.f, -3.f * static_cast<float>(len[k]) / (t60 * mSr));
        g[k] = once * 0.35355339f; loss += (1.f - once * once) * 0.125f;
    }
    // What the octave adds has to stay below what the lines lose.
    const float rise = hold || !shimmer ? 0.f : v[9] * 0.01f * 0.5f * std::sqrt(loss);
    const bool wander = sway > 0.f;
    for (int i = 0; i < n; ++i) {
        mPre.push(hold ? 0.f : 0.5f * (l[i] + r[i]));
        float in[2] = {mPre.read(pre), 0.f};
        in[1] = in[0];
        float early[2]{};
        if (!classic) {
            if (kind.early > 0.f) {
                static constexpr float kTapMs[2][5] = {{3.1f, 11.3f, 17.9f, 26.7f, 38.9f}, {5.3f, 9.7f, 21.1f, 29.9f, 43.3f}}, kTapGain[5] = {0.8f, -0.65f, 0.5f, -0.4f, 0.3f};
                for (int c = 0; c < 2; ++c) for (int k = 0; k < 5; ++k) early[c] += kind.early * kTapGain[k] * mPre.read(pre + static_cast<int>(kTapMs[c][k] * 0.001f * mSr));
            }
            in[0] += mRoom.back * rise; in[1] = in[0];
            for (int c = 0; c < 2; ++c)
                for (int k = 0; k < 4; ++k) {  // all-passes, a little longer on the right
                    Line& p = mRoom.pass[c][k];
                    const float a = k < 2 ? 0.7f : 0.6f, late = p.read(mRoom.len[k] + 23 * c), x = in[c] - a * late;
                    p.push(x); in[c] = late + a * x;
                }
        }
        std::array<float, kLines> s{};
        for (int k = 0; k < kLines; ++k) {
            const float x = wander ? mFdn[k].readSmooth(static_cast<float>(len[k]) - 3.f - sway * (1.f + std::sin(kTwoPi * (mRoom.lfo * static_cast<float>(1 + (k & 1)) + 0.125f * static_cast<float>(k))))) : mFdn[k].read(len[k]);
            mFdnLp[k] += (x - mFdnLp[k]) * damp;
            s[k] = mFdnLp[k];
        }
        if (wander) { mRoom.lfo += 0.43f / mSr; if (mRoom.lfo >= 1.f) mRoom.lfo -= 1.f; }
        float out[2] = {s[0] - s[2] + s[4] - s[6], s[1] - s[3] + s[5] - s[7]};
        for (int step = 1; step < kLines; step <<= 1)
            for (int a = 0; a < kLines; a += step << 1)
                for (int b = a; b < a + step; ++b) { const float x = s[b], y = s[b + step]; s[b] = x + y; s[b + step] = x - y; }
        for (int k = 0; k < kLines; ++k) mFdn[k].push(s[k] * g[k] + in[k & 1] * (k & 1 ? -0.5f : 0.5f));
        if (shimmer) {
            float up, other;
            mRoom.up.push(out[0], out[1]); mRoom.up.read(mRoom.head, 2.f, up, other);
            mRoom.back = softSat(0.35f * (up + other));
        }
        for (int c = 0; c < 2; ++c) {
            out[c] += early[c];
            if (cut) { mRoom.low[c] += (out[c] - mRoom.low[c]) * low; out[c] -= mRoom.low[c]; }
        }
        const float mid = 0.5f * (out[0] + out[1]), side = 0.5f * (out[0] - out[1]) * width;
        l[i] = dry * l[i] + wet * (mid + side);
        r[i] = dry * r[i] + wet * (mid - side);
    }
}

// A spring in a tank: its highs travel slower than its lows, so every bounce comes as a chirp.
void FxRack::spring(const FxValues& v, float* l, float* r, int n) {
    const bool faded = chosen(v[8]), hold = chosen(v[10]);
    const float t60 = 0.8f * std::exp2(v[0] * 0.025f), mix = v[3] * 0.01f, wet = wetPart(faded, mix) * 1.3f, dry = dryPart(faded, mix, 1.f - 0.3f * mix);
    const float top = onePole(4500.f, mSr), damp = onePole(5000.f * std::exp2(-v[1] * 0.02f), mSr), low = onePole(std::max(90.f, v[5]), mSr), width = v[6] * 0.01f;
    const float len[2] = {0.0371f * mSr, 0.0447f * mSr}, sway = (0.15f + v[7] * 0.01f) * 0.0003f * mSr;
    float g[2]; for (int c = 0; c < 2; ++c) g[c] = hold ? 1.f : std::pow(10.f, -3.f * len[c] / (t60 * mSr));
    const int pre = std::max(1, static_cast<int>(v[2] * 0.001f * mSr));
    for (int i = 0; i < n; ++i) {
        mPre.push(hold ? 0.f : 0.5f * (l[i] + r[i]));
        mSpring.lp += (mPre.read(pre) - mSpring.lp) * top;
        float x = mSpring.lp;
        for (auto& z : mSpring.z) {  // y[n] = a x[n] + x[n-2] - a y[n-2]
            const float y = 0.62f * x + z[1];
            z[1] = z[0]; z[0] = x - 0.62f * y; x = y;
        }
        float out[2];
        for (int c = 0; c < 2; ++c) {
            const float y = mSpring.line[c].readSmooth(len[c] + sway * std::sin(kTwoPi * (mSpring.lfo + 0.3f * static_cast<float>(c))));
            mSpring.damp[c] += (y - mSpring.damp[c]) * (hold ? 1.f : damp);
            mSpring.line[c].push(x - mSpring.damp[c] * g[c]);
            mRoom.low[c] += (mSpring.damp[c] - mRoom.low[c]) * low;
            out[c] = mSpring.damp[c] - mRoom.low[c];
        }
        mSpring.lfo += 0.9f / mSr; if (mSpring.lfo >= 1.f) mSpring.lfo -= 1.f;
        const float mid = 0.5f * (out[0] + out[1]), side = 0.5f * (out[0] - out[1]) * width;
        l[i] = dry * l[i] + wet * (mid + side);
        r[i] = dry * r[i] + wet * (mid - side);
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
    const bool automatic = chosen(v[3]);  // short peaks let go at once; what is loud throughout is let go slowly, so it cannot pump
    const float learn = 1.f - std::exp(-1.f / (0.3f * mSr));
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
        s.busy += (1.f - s.env - s.busy) * learn;
        s.env = held < s.env ? held : s.env + (held - s.env) * (automatic ? std::min(1.f, release * 2.f / (1.f + 24.f * s.busy)) : release);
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
    for (int b = 0; b < 3; ++b) { att[b] = 1.f - std::exp(-1.f / (kAttack[b] * v[11] * 0.01f * mSr)); rel[b] = 1.f - std::exp(-1.f / (kRelease[b] * v[12] * 0.01f * mSr)); }
    const int listen = choice(v[13]);
    float trim[3]; for (int b = 0; b < 3; ++b) trim[b] = listen == 0 || listen == b + 1 ? dbToGain(v[8 + b]) : 0.f;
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
            const float target = squeeze(over, slope, knee);
            float& g = mMulti.gain[b];
            g += (target - g) * (target < g ? att[b] : rel[b]);
            most = std::min(most, g);
            const float gain = trim[b] * (1.f - wet + wet * makeup * std::exp(g * 0.1151293f));
            l[i] += band[b][0] * gain; r[i] += band[b][1] * gain;
        }
    }
    reduced(FxType::Multiband, -most);
}

void FxRack::deEsser(const FxValues& v, float* l, float* r, int n) {
    const float att = 1.f - std::exp(-1.f / (0.001f * mSr)), fall = std::exp(-1.f / (0.06f * mSr));
    const bool listen = chosen(v[3]), wide = chosen(v[4]);
    float most = 0.f;
    for (int i = 0; i < n; ++i) {
        const float hl = mDeEss.split.high(l[i], 0), hr = mDeEss.split.high(r[i], 1);
        const float ll = mDeEss.split.low(l[i], 0), lr = mDeEss.split.low(r[i], 1);
        mDeEss.env = std::max(std::max(std::fabs(hl), std::fabs(hr)), mDeEss.env * fall);
        const float target = -std::clamp(20.f * std::log10(mDeEss.env + 1e-6f) - v[1], 0.f, v[2]);
        mDeEss.gain += (target - mDeEss.gain) * att;
        most = std::min(most, mDeEss.gain);
        const float g = std::exp(mDeEss.gain * 0.1151293f);
        l[i] = listen ? hl * (1.f - g) : (wide ? ll * g : ll) + hl * g;
        r[i] = listen ? hr * (1.f - g) : (wide ? lr * g : lr) + hr * g;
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
void FxRack::phaser(const FxValues& v, const FxTime& time, float* l, float* r, int n) {
    static constexpr int kStages[4] = {4, 6, 8, 12};
    const int stages = kStages[std::clamp(static_cast<int>(v[4] + 0.5f), 0, 3)];
    const float inc = sweep(mPhaser.phase, v[5], v[0], time), apart = 0.25f * v[7] * 0.01f, depth = v[1] * 0.01f * 2.2f, fb = v[2] * 0.01f, wet = v[3] * 0.01f;
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        for (int c = 0; c < 2; ++c) {
            const float hz = v[6] * std::exp2(depth * std::sin(kTwoPi * (static_cast<float>(mPhaser.phase) + apart * static_cast<float>(c))));
            const float t = std::tan(kPi * std::min(hz, mSr * 0.4f) / mSr), a = (t - 1.f) / (t + 1.f);
            float x = ch[c][i] + softSat(mPhaser.last[c] * fb);
            for (int k = 0; k < stages; ++k) { float& z = mPhaser.z[c][k]; const float y = a * x + z; z = x - a * y; x = y; }
            mPhaser.last[c] = x;
            ch[c][i] += wet * (x - ch[c][i]);
        }
        mPhaser.phase += inc; if (mPhaser.phase >= 1.0) mPhaser.phase -= 1.0;
    }
}

void FxRack::flanger(const FxValues& v, const FxTime& time, float* l, float* r, int n) {
    const float inc = sweep(mFlangePhase, v[4], v[0], time), apart = 0.25f * v[6] * 0.01f, base = std::max(2.f, v[5] * 0.001f * mSr), depth = v[1] * 0.01f * 0.0035f * mSr, fb = v[2] * 0.01f, wet = v[3] * 0.01f;
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        for (int c = 0; c < 2; ++c) {
            const float y = mFlange[c].readSmooth(base + depth * (1.f + std::sin(kTwoPi * (static_cast<float>(mFlangePhase) + apart * static_cast<float>(c)))));
            mFlange[c].push(ch[c][i] + softSat(y * fb));
            ch[c][i] = ch[c][i] * (1.f - 0.5f * wet) + y * wet;
        }
        mFlangePhase += inc; if (mFlangePhase >= 1.0) mFlangePhase -= 1.0;
    }
}

void FxRack::tremolo(const FxValues& v, const FxTime& time, float* l, float* r, int n) {
    const float inc = sweep(mTrem.phase, v[2], v[0], time), depth = v[1] * 0.01f, ease = onePole(120.f, mSr);
    const int shape = choice(v[3]);
    const double apart = chosen(v[4]) ? 0.5 : 0.0;
    const bool harmonic = chosen(v[5]);  // the lows are loud while the highs are soft, as in old amps
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        for (int c = 0; c < 2; ++c) {
            const float goal = 1.f - depth * (1.f - lfoWave(shape, mTrem.phase + apart * c));
            mTrem.gain[c] += (goal - mTrem.gain[c]) * ease;  // corners would click
            if (harmonic) { const float x = ch[c][i]; ch[c][i] = mTrem.split.low(x, c) * mTrem.gain[c] + mTrem.split.high(x, c) * (2.f - depth - mTrem.gain[c]); }
            else ch[c][i] *= mTrem.gain[c];
        }
        mTrem.phase += inc; if (mTrem.phase >= 1.0) mTrem.phase -= 1.0;
    }
}

// A state-variable filter whose cutoff follows a sweep, the level of what comes in, or both.
void FxRack::filter(const FxValues& v, const FxTime& time, float* l, float* r, int n) {
    const float inc = sweep(mFilter.phase, v[6], v[4], time), att = 1.f - std::exp(-1.f / (0.004f * mSr)), rel = 1.f - std::exp(-1.f / (0.15f * mSr));
    const int type = choice(v[7]), shape = choice(v[11]), stages = 1 + choice(v[8]);
    // Two in a row resonate twice, so each does so less.
    const float peak = 0.6f * std::exp2(v[1] * 0.045f), k = 1.f / (stages > 1 ? std::sqrt(peak * 0.7f) : peak);
    const float follow = v[2] * 0.01f * 5.f, depth = v[3] * 0.01f * 3.f, wet = v[5] * 0.01f, drive = dbToGain(v[9]);
    const float ease = shape == 0 ? 1.f : onePole(60.f, mSr);  // corners would click
    const double apart = 0.5 * v[10] * 0.01;
    const bool split = apart > 0.0;
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        const float level = std::max(std::fabs(l[i]), std::fabs(r[i]));
        mFilter.env += (level - mFilter.env) * (level > mFilter.env ? att : rel);
        float g = 0.f, a1 = 0.f, a2 = 0.f, a3 = 0.f;
        for (int c = 0; c < 2; ++c) {
            if (c == 0 || split) {
                const float swing = -2.f * lfoWave(shape, mFilter.phase + apart * c) + 1.f;
                mFilter.lfo[c] = mFilter.fresh ? swing : mFilter.lfo[c] + (swing - mFilter.lfo[c]) * ease;
                const float octaves = follow * std::min(1.f, 2.f * mFilter.env) + depth * mFilter.lfo[c];
                g = std::tan(kPi * std::clamp(v[0] * std::exp2(octaves), 20.f, mSr * 0.42f) / mSr);
                a1 = 1.f / (1.f + g * (g + k)); a2 = g * a1; a3 = g * a2;
            } else mFilter.lfo[c] = mFilter.lfo[0];
            const float in = ch[c][i];
            float x = drive > 1.f ? softSat(in * drive) / std::sqrt(drive) : in;
            for (int s = 0; s < stages; ++s) {
                float& a = mFilter.a[s][c]; float& b = mFilter.b[s][c];
                const float d = x - b, band = a1 * a + a2 * d, low = b + a2 * a + a3 * d;
                a = 2.f * band - a; b = 2.f * low - b;
                x = type == 0 ? low : type == 1 ? k * band : type == 2 ? x - k * band - low : x - k * band;
            }
            ch[c][i] = in + wet * (x - in);
        }
        mFilter.fresh = false;
        mFilter.phase += inc; if (mFilter.phase >= 1.0) mFilter.phase -= 1.0;
    }
}

// --- Colour ------------------------------------------------------------------------

// Fewer bits and fewer samples, on purpose without any smoothing.
void FxRack::crusher(const FxValues& v, float* l, float* r, int n) {
    const float drive = dbToGain(v[0]), steps = std::exp2(v[1] - 1.f), rate = 1.f / v[2], wet = v[3] * 0.01f;
    const float jitter = v[5] * 0.009f;
    const bool tone = v[4] < 19900.f;
    for (int i = 0; i < n; ++i) {
        mCrush.count += jitter > 0.f ? rate * (1.f + jitter * mCrush.rng.bipolar()) : rate;
        if (mCrush.count >= 1.f) {
            mCrush.count -= 1.f;
            const auto crush = [&](float x) { return std::round(std::clamp(x * drive, -1.f, 1.f) * steps) / steps; };
            mCrush.held[0] = crush(l[i]); mCrush.held[1] = crush(r[i]);
        }
        const float a = tone ? mCrush.tone.tick(mCrush.held[0], 0) : mCrush.held[0], b = tone ? mCrush.tone.tick(mCrush.held[1], 1) : mCrush.held[1];
        l[i] += wet * (a - l[i]); r[i] += wet * (b - r[i]);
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

void FxRack::gain(const FxValues& v, float* l, float* r, int n) {
    const float g = chosen(v[4]) || v[0] < -59.5f ? 0.f : dbToGain(v[0]), balance = v[1] * 0.01f;
    const int route = choice(v[2]), flip = choice(v[3]);
    const float gl = g * std::min(1.f, 1.f - balance) * (flip == 1 || flip == 3 ? -1.f : 1.f), gr = g * std::min(1.f, 1.f + balance) * (flip >= 2 ? -1.f : 1.f);
    static constexpr float kRoutes[5][4] = {{1, 0, 0, 1}, {0, 1, 1, 0}, {0.5f, 0.5f, 0.5f, 0.5f}, {1, 0, 1, 0}, {0, 1, 0, 1}};  // what the left, then the right, takes of each
    const float* k = kRoutes[route];
    const float ll = gl * k[0], lr = gl * k[1], rl = gr * k[2], rr = gr * k[3], ease = onePole(40.f, mSr);
    if (mGain.fresh) { mGain.ll = ll; mGain.lr = lr; mGain.rl = rl; mGain.rr = rr; mGain.fresh = false; }
    for (int i = 0; i < n; ++i) {
        mGain.ll += (ll - mGain.ll) * ease; mGain.lr += (lr - mGain.lr) * ease; mGain.rl += (rl - mGain.rl) * ease; mGain.rr += (rr - mGain.rr) * ease;
        const float a = l[i], b = r[i];
        l[i] = mGain.ll * a + mGain.lr * b; r[i] = mGain.rl * a + mGain.rr * b;
    }
}

void FxRack::tuner(const FxValues& v, float* l, float* r, int n) {
    const float goal = chosen(v[1]) ? 0.f : 1.f, ease = onePole(40.f, mSr);
    for (int i = 0; i < n; ++i) {
        if (mTuner.ear.push(0.5f * (l[i] + r[i]))) mTunerSays[0].store(mTuner.ear.hz(), std::memory_order_relaxed);
        mTuner.open += (goal - mTuner.open) * ease;
        l[i] *= mTuner.open; r[i] *= mTuner.open;
    }
}

namespace {
// Peaks between the samples, at four times the rate: a 12-tap windowed sinc for each quarter.
// Made before any sound, as the audio thread must not wait for it.
const auto kBetween = [] {
    std::array<std::array<float, 12>, 3> t{};
    for (int q = 0; q < 3; ++q)
        for (int k = 0; k < 12; ++k) {
            const float x = static_cast<float>(k) - 5.f - 0.25f * static_cast<float>(q + 1);
            t[q][k] = std::sin(kPi * x) / (kPi * x) * (0.5f + 0.5f * std::cos(kPi * x / 6.5f));
        }
    return t;
}();
}  // namespace

// Changes nothing. What is counted starts afresh whenever the song does.
void FxRack::loudness(const FxTime& time, const float* l, const float* r, int n) {
    auto& m = mLoud;
    if (time.playing && !m.playing) { m.meter.restart(); m.peak = 0.f; }
    m.playing = time.playing;
    bool news = false;
    for (int i = 0; i < n; ++i) {
        news |= m.meter.push(l[i], r[i]);
        m.past[0][static_cast<size_t>(m.at)] = l[i]; m.past[1][static_cast<size_t>(m.at)] = r[i];
        if (++m.at == 12) m.at = 0;
        for (auto& past : m.past) {
            m.peak = std::max(m.peak, std::fabs(past[static_cast<size_t>((m.at + 11) % 12)]));
            for (const auto& taps : kBetween) {
                float y = 0.f;
                for (int k = 0, j = m.at; k < 12; ++k) { y += past[static_cast<size_t>(j)] * taps[static_cast<size_t>(k)]; if (++j == 12) j = 0; }
                m.peak = std::max(m.peak, std::fabs(y));
            }
        }
    }
    if (!news) return;
    const float says[kReadings] = {m.meter.momentary(), m.meter.shortTerm(), m.meter.integrated(), std::max(LoudnessMeter::kSilent, 20.f * std::log10(m.peak + 1e-9f))};
    for (int i = 0; i < kReadings; ++i) mLoudSays[static_cast<size_t>(i)].store(says[i], std::memory_order_relaxed);
}

void FxRack::saturator(const FxValues& v, float* l, float* r, int n) {
    const int type = choice(v[1]);
    const float drive = dbToGain(v[0]), level = dbToGain(v[3]) / std::pow(drive, 0.7f), wet = v[4] * 0.01f, dc = onePole(8.f, mSr);
    const float bias = type == 1 ? 0.25f : type == 2 ? 0.08f : 0.f, rest = softSat(bias);
    float* ch[2] = {l, r};
    for (int c = 0; c < 2; ++c)
        for (int i = 0; i < n; ++i) {
            const float x = ch[c][i];
            float y = type == 0 ? mSat.before.tick(x, c) : x;
            y = mSat.over[c].run(y * drive, [&](float u) { return type == 3 ? std::clamp(u, -1.f, 1.f) : softSat(u + bias) - rest; });
            if (type == 0) y = mSat.after.tick(y, c);
            if (type == 0 || type == 2) y = mSat.bump.tick(y, c);
            mSat.dc[c] += (y - mSat.dc[c]) * dc;
            y = mSat.tone.tick(y - mSat.dc[c], c) * level;
            ch[c][i] = x + wet * (y - x);
        }
}

// Compares quick and slow followers of the level, so it works the same on loud and soft hits.
void FxRack::transient(const FxValues& v, float* l, float* r, int n) {
    const auto follow = [&](float ms) { return 1.f - std::exp(-1.f / (ms * 0.001f * mSr)); };
    const float up = follow(0.5f), late = follow(18.f), fall = follow(60.f), tail = follow(350.f), ease = follow(1.f);
    const float attack = v[0] * 0.01f, sustain = v[1] * 0.01f, level = dbToGain(v[2]), wet = v[3] * 0.01f;
    auto& t = mTrans;
    for (int i = 0; i < n; ++i) {
        const float x = std::max(std::fabs(l[i]), std::fabs(r[i]));
        t.fast += (x - t.fast) * (x > t.fast ? up : fall);
        t.slow += (x - t.slow) * (x > t.slow ? late : fall);
        t.tail += (x - t.tail) * (x > t.tail ? up : tail);
        const float hit = std::min(18.f, 20.f * std::log10((t.fast + 1e-5f) / (t.slow + 1e-5f)));
        const float ring = std::min(24.f, 20.f * std::log10((t.tail + 1e-5f) / (t.fast + 1e-5f)));
        const float goal = std::clamp(attack * std::max(0.f, hit) * 1.2f + sustain * std::max(0.f, ring) * 1.2f, -24.f, 18.f);
        t.gain += (goal - t.gain) * ease;
        const float g = 1.f + wet * (level * std::exp(t.gain * 0.1151293f) - 1.f);
        l[i] *= g; r[i] *= g;
    }
}

// As the old pedals do it: the lows turned over every other cycle, and folded up for the octave above.
void FxRack::octaver(const FxValues& v, float* l, float* r, int n) {
    const float one = v[0] * 0.014f, two = v[1] * 0.014f, up = v[2] * 0.02f, dry = v[3] * 0.01f;
    const float fall = decayCoef(0.08f, mSr), dc = onePole(30.f, mSr), ease = onePole(900.f, mSr);
    auto& o = mOct;
    for (int i = 0; i < n; ++i) {
        const float x = 0.5f * (l[i] + r[i]), low = o.in.tick(o.in.tick(x, 0), 1);
        o.env = std::max(std::fabs(low), o.env * fall);
        if (low < -0.25f * o.env) o.armed = true;
        else if (o.armed && low > 0.f && o.env > 1e-4f) { o.armed = false; o.one = -o.one; if (o.one > 0.f) o.two = -o.two; }
        o.flip[0] += (o.one - o.flip[0]) * ease; o.flip[1] += (o.two - o.flip[1]) * ease;
        const float folded = std::fabs(x);
        o.dc += (folded - o.dc) * dc;
        const float below = o.out.tick(low * (one * o.flip[0] + two * o.flip[1]), 0), y = below + up * (folded - o.dc);
        l[i] = l[i] * dry + y; r[i] = r[i] * dry + y;
    }
}

void FxRack::pitchShift(const FxValues& v, bool live, float* l, float* r, int n) {
    const float first = std::exp2((std::round(v[0]) + v[1] * 0.01f) / 12.f), second = std::exp2((std::round(v[3]) + v[1] * 0.01f) / 12.f);
    const float mix = v[2] * 0.01f, other = v[4] * 0.01f, ease = onePole(40.f, mSr);
    const bool faded = chosen(v[5]);
    const float wet = wetPart(faded, mix), dry = dryPart(faded, mix, 1.f);
    for (int i = 0; i < n; ++i) {
        mShift.tape.push(l[i], r[i]);
        float a, b, c = 0.f, d = 0.f;
        mShift.tape.read(mShift.head[0], first, a, b);
        if (other > 0.f) mShift.tape.read(mShift.head[1], second, c, d);
        mShift.dry += ((live ? 0.f : 1.f) - mShift.dry) * ease;
        const float x = l[i] + mShift.dry * (mShift.tape.past(0, mShift.late) - l[i]), y = r[i] + mShift.dry * (mShift.tape.past(1, mShift.late) - r[i]);
        l[i] = dry * x + wet * (a + other * c); r[i] = dry * y + wet * (b + other * d);
    }
}

void FxRack::pitchCorrect(const FxValues& v, float* l, float* r, int n) {
    // chromatic, major, minor, harmonic minor, major and minor pentatonic, blues: a bit for each step above the key
    static constexpr int kScales[7] = {0xFFF, 0xAB5, 0x5AD, 0x9AD, 0x295, 0x4A9, 0x4E9};
    const int root = choice(v[0]), scale = kScales[choice(v[1])];
    const float speed = 1.f - std::exp(-1.f / (v[2] * 0.001f * mSr)), amount = v[3] * 0.01f;
    auto& m = mCorrect;
    for (int i = 0; i < n; ++i) {
        if (m.ear.push(0.5f * (l[i] + r[i]))) {
            const float hz = m.ear.hz();
            if (hz > 0.f) {
                const float heard = 69.f + 12.f * std::log2(hz / v[4]);
                const auto fits = [&](int note) { return (scale >> (((note - root) % 12 + 12) % 12) & 1) != 0; };
                const auto far = [&](int note) { return std::fabs(heard - static_cast<float>(note)); };
                int best = -1;
                for (int k = static_cast<int>(heard) - 4; k <= static_cast<int>(heard) + 5; ++k) if (fits(k) && (best < 0 || far(k) < far(best))) best = k;
                // Stays on its note until another is clearly nearer, so that vibrato does not make it jump.
                if (m.note < 0 || !fits(m.note) || far(best) + 0.2f < far(m.note)) m.note = best;
                m.goal = (static_cast<float>(m.note) - heard) * amount; m.period = mSr / hz; m.lost = 0;
                mCorrectSays[0].store(heard, std::memory_order_relaxed); mCorrectSays[1].store(static_cast<float>(m.note), std::memory_order_relaxed);
            } else if (++m.lost > 8) {  // between notes, and for what has no pitch
                m.goal = m.period = 0.f; m.note = -1;
                mCorrectSays[0].store(-1.f, std::memory_order_relaxed); mCorrectSays[1].store(-1.f, std::memory_order_relaxed);
            }
        }
        m.by += (m.goal - m.by) * speed;
        m.tape.push(l[i], r[i]);
        m.tape.read(m.head, 1.f + m.by * (0.05776227f + m.by * 0.00166825f), l[i], r[i], m.period);  // 2^(by/12)
    }
}

// A horn and a drum, each turning in front of two microphones and taking its own time to change speed.
void FxRack::rotary(const FxValues& v, float* l, float* r, int n) {
    static constexpr float kHorn[3] = {0.8f, 6.7f, 0.f}, kDrum[3] = {0.67f, 5.7f, 0.f};
    const int speed = choice(v[0]);
    const float drive = dbToGain(v[1] * 0.24f), back = 1.f / std::sqrt(drive), balance = v[2] * 0.01f;
    const float horn = std::min(1.f, 1.f + balance), drum = std::min(1.f, 1.f - balance), width = v[3] * 0.01f, wet = v[4] * 0.01f;
    const float hornUp = 1.f - std::exp(-1.f / (0.5f * mSr)), drumUp = 1.f - std::exp(-1.f / (2.f * mSr));
    auto& t = mRotary;
    for (int i = 0; i < n; ++i) {
        t.hornHz += (kHorn[speed] - t.hornHz) * hornUp; t.drumHz += (kDrum[speed] - t.drumHz) * drumUp;
        t.hornAt += t.hornHz / mSr; if (t.hornAt >= 1.f) t.hornAt -= 1.f;
        t.drumAt -= t.drumHz / mSr; if (t.drumAt < 0.f) t.drumAt += 1.f;  // the other way round
        const float in = 0.5f * (l[i] + r[i]), x = v[1] > 0.f ? softSat(in * drive) * back : in;
        t.drum.push(t.split.low(x, 0)); t.horn.push(t.bright.tick(t.split.high(x, 0), 0));
        float out[2];
        for (int c = 0; c < 2; ++c) {
            const float at = static_cast<float>(c) * 0.25f, h = std::cos(kTwoPi * (t.hornAt + at)), d = std::cos(kTwoPi * (t.drumAt + at));
            const float a = t.horn.readSmooth(mSr * (0.0009f - 0.00045f * h)), b = t.drum.readSmooth(mSr * (0.0009f - 0.0003f * d));
            out[c] = 1.4f * (horn * a * (0.65f + 0.35f * h) + drum * b * (0.8f + 0.2f * d));
        }
        const float mid = 0.5f * (out[0] + out[1]), side = 0.5f * (out[0] - out[1]) * width;
        l[i] += wet * (mid + side - l[i]); r[i] += wet * (mid - side - r[i]);
    }
}

void FxRack::ringMod(const FxValues& v, float* l, float* r, int n) {
    const int kind = choice(v[1]);
    const float wet = v[2] * 0.01f;
    float* ch[2] = {l, r};
    for (int i = 0; i < n; ++i) {
        const float a = kTwoPi * static_cast<float>(mRing.phase), s = std::sin(a), co = std::cos(a);
        for (int c = 0; c < 2; ++c) {
            float re, im;
            mRing.turn[c].tick(ch[c][i], re, im);
            const float y = kind == 0 ? ch[c][i] * s : kind == 1 ? re * co + im * s : re * co - im * s;
            ch[c][i] += wet * (y - ch[c][i]);
        }
        mRing.phase += v[0] / mSr; if (mRing.phase >= 1.0) mRing.phase -= 1.0;
    }
}

// Adds overtones of the highs, which the recording itself may lack.
void FxRack::exciter(const FxValues& v, float* l, float* r, int n) {
    const float drive = dbToGain(6.f + v[1] * 0.3f), level = v[2] * 0.01f * 1.5f / std::sqrt(drive), rest = softSat(0.3f);
    const bool listen = chosen(v[3]);
    float* ch[2] = {l, r};
    for (int c = 0; c < 2; ++c)
        for (int i = 0; i < n; ++i) {
            const float high = mExcite.in.tick(ch[c][i], c);
            const float y = mExcite.out.tick(mExcite.over[c].run(high * drive, [&](float u) { return softSat(u + 0.3f) - rest; }), c) * level;
            ch[c][i] = listen ? y : ch[c][i] + y;
        }
}

void FxRack::graphicEq(const FxValues& v, float* l, float* r, int n) {
    for (int k = 0; k < 10; ++k) {
        if (v[k] == 0.f) { mGraphic[k].clear(); continue; }
        for (int i = 0; i < n; ++i) { l[i] = mGraphic[k].tick(l[i], 0); r[i] = mGraphic[k].tick(r[i], 1); }
    }
    if (v[10] != 0.f) { const float g = dbToGain(v[10]); for (int i = 0; i < n; ++i) { l[i] *= g; r[i] *= g; } }
}

// --- Rooms, spectra and voices -----------------------------------------------------

// A recorded room. It sleeps once all it was given has died away.
void FxRack::convolution(const FxValues& v, float* l, float* r, int n) {
    Room* const room = mSpace ? mSpace->room() : nullptr;
    if (!room) return;  // the sound as it is, until a room is chosen
    float peak = 0.f;
    for (int i = 0; i < n; ++i) peak = std::max(peak, std::max(std::fabs(l[i]), std::fabs(r[i])));
    mConv.quiet = peak > 1e-6f ? 0 : mConv.quiet + n;
    const bool faded = chosen(v[7]);
    const float mix = v[0] * 0.01f, wet = wetPart(faded, mix) * dbToGain(v[6]), dry = dryPart(faded, mix, 1.f);
    if (mConv.quiet > static_cast<int64_t>((room->seconds() + 0.4) * mSr)) { mConv.asleep = true; for (int i = 0; i < n; ++i) { l[i] *= dry; r[i] *= dry; } return; }
    if (mConv.asleep) { room->clear(); for (auto& p : mConv.pre) p.reset(); mConv.asleep = false; }
    const int pre = static_cast<int>(v[1] * 0.001f * mSr) + 1;
    float* in[2] = {mDip.data(), mSwap.data()};
    float* ch[2] = {l, r};
    for (int c = 0; c < 2; ++c) for (int i = 0; i < n; ++i) { mConv.pre[c].push(ch[c][i]); in[c][i] = mConv.pre[c].read(pre); }
    room->process(in[0], in[1], mWet[0].data(), mWet[1].data(), n, v[2] * 0.01f);
    const bool cutLow = v[3] > 20.5f, cutHigh = v[4] < 19900.f;
    const float low = onePole(v[3], mSr), high = onePole(v[4], mSr), width = v[5] * 0.01f, ease = 1.f - decayCoef(0.01f, mSr);
    for (int i = 0; i < n; ++i) {
        mConv.fade += (1.f - mConv.fade) * ease;
        float y[2] = {mWet[0][i], mWet[1][i]};
        for (int c = 0; c < 2; ++c) {
            if (cutLow) { mConv.low[c] += (y[c] - mConv.low[c]) * low; y[c] -= mConv.low[c]; }
            if (cutHigh) { mConv.high[c] += (y[c] - mConv.high[c]) * high; y[c] = mConv.high[c]; }
        }
        const float mid = 0.5f * (y[0] + y[1]), side = 0.5f * (y[0] - y[1]) * width, w = wet * mConv.fade;
        l[i] = dry * l[i] + w * (mid + side); r[i] = dry * r[i] + w * (mid - side);
    }
}

void FxRack::dynamicEq(const FxValues& v, float* l, float* r, int n) {
    std::array<DynamicEq::Band, DynamicEq::kBands> bands;
    for (size_t b = 0; b < bands.size(); ++b) bands[b] = {v[b * 4], v[b * 4 + 1], v[b * 4 + 2], v[b * 4 + 3]};
    reduced(FxType::DynamicEq, mDynamic.process(bands, v[12] * 0.001f, v[13] * 0.001f, choice(v[14]), mSr, l, r, n));
}

void FxRack::matchEq(const FxValues& v, float* l, float* r, int n) {
    for (int k = 0; k < kMatchBands; ++k) {
        if (v[k] == 0.f) continue;
        for (int i = 0; i < n; ++i) { l[i] = mMatch[k].tick(l[i], 0); r[i] = mMatch[k].tick(r[i], 1); }
    }
    const float g = dbToGain(v[15]);
    for (int i = 0; i < n; ++i) { l[i] *= g; r[i] *= g; }
}

void FxRack::spectral(const FxValues& v, float* l, float* r, int n) {
    mSpectral.process(static_cast<SpectralFx::Kind>(choice(v[0])), v[1] * 0.01f, chosen(v[2]), dbToGain(v[3]), v[4] * 0.01f, mSr, l, r, n);
}

void FxRack::beatRepeat(const FxValues& v, const FxTime& time, float* l, float* r, int n) {
    static constexpr double kLengths[6] = {1, 0.5, 1.0 / 3, 0.25, 1.0 / 6, 0.125};
    BeatRepeat::Setting s;
    s.length = kLengths[choice(v[0])];
    s.every = static_cast<double>(1 << choice(v[1]));
    s.from = s.every * choice(v[2]) / 8.0; s.lasts = s.every * (choice(v[3]) + 1) / 8.0;
    s.chance = v[4] * 0.01f; s.fade = v[5] * 0.01f; s.pitch = v[6]; s.reverse = choice(v[7]); s.keep = chosen(v[8]); s.now = chosen(v[9]);
    mRepeat.process(s, time.beat, time.bpm, time.playing, l, r, n);
}

void FxRack::vocoder(const FxValues& v, const float* voice, float* l, float* r, int n) {
    static constexpr int kBands[4] = {8, 12, 20, 32};
    if (!voice) { for (int i = 0; i < n; ++i) mDip[i] = 0.5f * (l[i] + r[i]); voice = mDip.data(); }
    Vocoder::Setting s;
    s.carrier = choice(v[0]); s.note = v[1]; s.chord = choice(v[2]); s.follow = chosen(v[3]); s.bands = kBands[choice(v[4])]; s.shift = v[5];
    s.attack = v[7] * 0.001f; s.release = v[8] * 0.001f; s.hiss = v[9] * 0.01f;
    std::copy_n(l, n, mWet[0].data()); std::copy_n(r, n, mWet[1].data());
    mVocoder.process(s, voice, mWet[0].data(), mWet[1].data(), n);
    const float mix = v[10] * 0.01f, g = dbToGain(v[11]);
    for (int i = 0; i < n; ++i) { l[i] += mix * (mWet[0][i] * g - l[i]); r[i] += mix * (mWet[1][i] * g - r[i]); }
}

void FxRack::harmonizer(const FxValues& v, float* l, float* r, int n) {
    Harmonizer::Setting s;
    s.key = choice(v[0]); s.scale = choice(v[1]);
    for (size_t k = 0; k < Harmonizer::kVoices; ++k) { s.steps[k] = static_cast<int>(std::lround(v[2 + 2 * k])); s.level[k] = v[3 + 2 * k] * 0.01f; }
    s.spread = v[8] * 0.01f; s.human = v[9] * 0.01f; s.dry = v[10] * 0.01f; s.a4 = v[11];
    mHarmony.process(s, l, r, n);
}

}  // namespace riff
