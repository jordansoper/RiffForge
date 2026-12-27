#pragma once
#include <array>
#include <atomic>
#include <vector>

#include "Dsp.h"
#include "FxMore.h"
#include "Guest.h"
#include "Neural.h"
#include "Pitch.h"
#include "Types.h"

namespace riff {

constexpr int kFxParams = 16;
constexpr int kFxSlots = 8;
constexpr int kMatchBands = 14;  // of the match EQ, from 40 Hz to 16 kHz

// Ordinals and parameter order are shared with Kotlin (model/Effects.kt). Append only.
enum class FxType : uint8_t { Gate, Compressor, Overdrive, Amp, Eq, Chorus, Delay, Reverb, Neural,
                              Limiter, Multiband, DeEsser, Phaser, Flanger, Tremolo, Filter, Crusher, Image,
                              Gain, Tuner, Loudness, Saturator, Transient, Octaver, PitchShift, PitchCorrect, Rotary, RingMod, Exciter, GraphicEq,
                              Convolution, DynamicEq, MatchEq, Spectral, BeatRepeat, Vocoder, Harmonizer,
                              Guest1, Guest2, Guest3, Guest4, Guest5, Guest6, Guest7, Guest8,  // plug-ins from others: see Guest.h
                              Count };
constexpr int kNumFx = static_cast<int>(FxType::Count);
constexpr bool isGuest(FxType t) { return t >= FxType::Guest1 && t < FxType::Count; }
constexpr size_t guestOf(FxType t) { return static_cast<size_t>(t) - static_cast<size_t>(FxType::Guest1); }
static_assert(static_cast<int>(FxType::Count) - static_cast<int>(FxType::Guest1) == Guest::kSlots && Guest::kKnobs == kFxParams);
using Guests = std::array<std::atomic<Guest*>, Guest::kSlots>;
static_assert(kNumFx <= 64);  // one bit each in FxRack

// `step`: a choice, which changes at once. All else glides, so that turning a knob is never heard as steps.
struct FxRange { float min, max, def; bool step = false; };
// The single source of truth for ranges; Kotlin reads it through JNI.
extern const FxRange kFxRanges[kNumFx][kFxParams];

using FxValues = std::array<float, kFxParams>;

// Where a block begins, so that what moves in time with the song starts each bar the same way.
// `live`: someone is playing this right now, so nothing may wait for anything.
struct FxTime { double bpm = 120.0, beat = 0.0; bool playing = false, live = false; };

// What an effect listens to in place of what it works on. Null: the same.
struct FxKeys {
    const float *compressor, *vocoder;
    FxKeys(const float* all = nullptr) : compressor(all), vocoder(all) {}
    FxKeys after(int n) const { FxKeys k; k.compressor = compressor ? compressor + n : nullptr; k.vocoder = vocoder ? vocoder + n : nullptr; return k; }
};

// One track's effects: at most one instance of each type, run in a user-defined order.
class FxRack {
public:
    static constexpr size_t kKeyParam = 6;  // of those that can listen to another track: 0, or the track + 1
    void prepare(float sampleRate);  // allocates; never call from the audio thread
    // `chain` holds one byte per slot: type + 1 in the low seven bits, 0x80 = bypassed, 0 = empty.
    // What the Neural effect runs. Null or empty passes audio through. Audio thread.
    void setNeural(NeuralUnit* capture, NeuralUnit* impulse, NeuralUnit* space = nullptr) {
        if (capture != mCapture || impulse != mImpulse) mNeural.fade = 0.f;
        if (space != mSpace) mConv.fade = 0.f;
        mCapture = capture; mImpulse = impulse; mSpace = space;
    }
    // Where to look for the plug-ins from others. Before the first process().
    void setGuests(const Guests* guests) { mGuests = guests; }
    // What those hear of the notes, and when that is. Audio thread, before process().
    void tell(const GuestNotes* notes, const GuestTime& time) { mNotes = notes; mTime = time; }
    // Has a plug-in that plays begin on its block, so that several of them work at once. Audio thread, before process().
    void begin(uint64_t chain, const std::array<FxValues, kNumFx>& values, const float* l, const float* r, int n);
    void process(uint64_t chain, const std::array<FxValues, kNumFx>& values, const FxTime& time, const FxKeys& keys, float* l, float* r, int n);

    // How far a dynamics effect is turning the level down, in dB. Any thread.
    // How many samples late the active effects of a chain are, or those of them ahead of `until`. Any thread.
    int latency(uint64_t chain, FxType until = FxType::Count) const;
    float reduction(FxType t) const { return mReduction[static_cast<size_t>(t)].load(std::memory_order_relaxed); }
    // What an effect that listens has found. Tuner: Hz. PitchCorrect: the note heard and the one it goes to, or -1.
    // Loudness: momentary, short-term and integrated LUFS, and the highest true peak in dB. Any thread.
    static constexpr int kReadings = 4;
    float reading(FxType t, int i) const { const auto* r = readings(t); return r && i >= 0 && i < kReadings ? (*r)[static_cast<size_t>(i)].load(std::memory_order_relaxed) : 0.f; }
    void rest() {
        for (auto& r : mReduction) r.store(0.f, std::memory_order_relaxed);
        for (auto& r : mTunerSays) r.store(0.f, std::memory_order_relaxed);
        for (auto& r : mCorrectSays) r.store(-1.f, std::memory_order_relaxed);
    }

private:
    // Circular delay that reads as silence until written, so "clearing" it is free.
    struct Line {
        std::vector<float> buf;
        int write = 0, filled = 0;
        void prepare(int size) { buf.assign(static_cast<size_t>(size), 0.f); write = filled = 0; }
        void reset() { filled = 0; }
        void push(float v) {
            buf[static_cast<size_t>(write)] = v;
            if (++write == static_cast<int>(buf.size())) write = 0;
            if (filled < static_cast<int>(buf.size())) ++filled;
        }
        float read(int delay) const {  // delay >= 1
            if (delay > filled) return 0.f;
            int i = write - delay;
            if (i < 0) i += static_cast<int>(buf.size());
            return buf[static_cast<size_t>(i)];
        }
        float readFrac(float delay) const {
            const int d = static_cast<int>(delay);
            const float f = delay - static_cast<float>(d);
            return read(d) + f * (read(d + 1) - read(d));
        }
        float readSmooth(float delay) const {  // for a delay that moves: a straight line would dull the sound
            const int d = static_cast<int>(delay);
            return dsp::cubic(read(std::max(1, d - 1)), read(d), read(d + 1), read(d + 2), delay - static_cast<float>(d));
        }
    };

    // Amp controls shared by the modelled and neural amps, which use the same parameter order.
    struct ToneStack {
        dsp::Biquad bass, mid, treble, presence, cab[6];
        // `box`: 0 a 4x12, 1 an open 2x12, 2 a 1x12, 3 an 8x10 for bass.
        void design(const FxValues& v, int box, float sr);
        float eq(float x, int c) { return presence.tick(treble.tick(mid.tick(bass.tick(x, c), c), c), c); }
        float cabinet(float x, int c) { for (auto& f : cab) x = f.tick(x, c); return x * 1.05f; }
    };

    // An effect that is in use. `now` follows its knobs, and `blend` fades it in and out.
    struct Unit { FxValues now{}; float blend = 0.f; bool on = false; };
    void onEnabled(FxType t);
    void run(FxType t, const FxValues& goal, const FxTime& time, const FxKeys& keys, float* l, float* r, int n);
    void apply(FxType t, const FxValues& v, const FxTime& time, const FxKeys& keys, float* l, float* r, int n);
    void update(FxType t, const FxValues& v);
    void gate(const FxValues&, float*, float*, int);
    void compressor(const FxValues&, const float* key, float*, float*, int);
    void overdrive(const FxValues&, float*, float*, int);
    void amp(const FxValues&, float*, float*, int);
    void eq(const FxValues&, float*, float*, int);
    void chorus(const FxValues&, float*, float*, int);
    void delay(const FxValues&, double bpm, float*, float*, int);
    void reverb(const FxValues&, float*, float*, int);
    void spring(const FxValues&, float*, float*, int);
    void neural(const FxValues&, float*, float*, int);
    void limiter(const FxValues&, float*, float*, int);
    void multiband(const FxValues&, float*, float*, int);
    void deEsser(const FxValues&, float*, float*, int);
    void phaser(const FxValues&, const FxTime&, float*, float*, int);
    void flanger(const FxValues&, const FxTime&, float*, float*, int);
    void tremolo(const FxValues&, const FxTime&, float*, float*, int);
    void filter(const FxValues&, const FxTime&, float*, float*, int);
    void crusher(const FxValues&, float*, float*, int);
    void image(const FxValues&, float*, float*, int);
    void gain(const FxValues&, float*, float*, int);
    void tuner(const FxValues&, float*, float*, int);
    void loudness(const FxTime&, const float*, const float*, int);
    void saturator(const FxValues&, float*, float*, int);
    void transient(const FxValues&, float*, float*, int);
    void octaver(const FxValues&, float*, float*, int);
    void pitchShift(const FxValues&, bool live, float*, float*, int);
    void pitchCorrect(const FxValues&, float*, float*, int);
    void rotary(const FxValues&, float*, float*, int);
    void ringMod(const FxValues&, float*, float*, int);
    void exciter(const FxValues&, float*, float*, int);
    void graphicEq(const FxValues&, float*, float*, int);
    void convolution(const FxValues&, float*, float*, int);
    void dynamicEq(const FxValues&, float*, float*, int);
    void matchEq(const FxValues&, float*, float*, int);
    void spectral(const FxValues&, float*, float*, int);
    void beatRepeat(const FxValues&, const FxTime&, float*, float*, int);
    void vocoder(const FxValues&, const float* voice, float*, float*, int);
    void harmonizer(const FxValues&, float*, float*, int);
    void guest(FxType t, const FxValues& knobs, const FxTime& time, float* l, float* r, int n);
    void reduced(FxType t, float db) { mReduction[static_cast<size_t>(t)].store(db, std::memory_order_relaxed); }
    // Turns `phase` into where the block begins and returns how far it goes in a sample. `sync` 0 runs at `hz`.
    float sweep(double& phase, float sync, float hz, const FxTime& time) const;

    const Guests* mGuests = nullptr;
    const GuestNotes* mNotes = nullptr;
    GuestTime mTime{};
    Guest* mBegun = nullptr;
    float mSr = 48000.f;
    std::array<Unit, kNumFx> mUnits{};
    bool mStarted = false;
    alignas(16) std::array<float, kMaxBlock> mDry[2]{};
    alignas(16) std::array<float, kMaxBlock> mDip{};
    std::array<FxValues, kNumFx> mCached{};
    std::array<bool, kNumFx> mFresh{};

    float mGateEnv = 0.f, mGateGain = 0.f; int mGateHeld = 0; dsp::Biquad mGateCut;
    float mCompGainDb = 0.f, mKeyLow = 0.f, mCompMean = 0.f, mCompMemory = 0.f; dsp::Biquad mCompCut;
    struct { dsp::HalfBand up[2], down[2]; float hp[2]{}, lp[2]{}, dc[2]{}, mid[2]{}, low[2]{}; dsp::Over4 over[2]; dsp::HalfBand more[2], less[2]; } mOd;
    struct {
        dsp::HalfBand up1[2], up2[2], down1[2], down2[2];
        dsp::Biquad tight;
        ToneStack tone;
        dsp::Biquad depth, edge;
        float hp[2]{}, lp[2]{}, dc[2]{}, sag = 0.f;
    } mAmp;
    struct { ToneStack tone; float dc[2]{}, fade = 0.f; int quiet = 0; } mNeural;
    NeuralUnit *mCapture = nullptr, *mImpulse = nullptr, *mSpace = nullptr;
    std::array<dsp::Biquad, 4> mEq, mEqLow, mEqHigh; int mEqCuts[2]{};  // bells and shelves, then the cuts
    Line mChorus[2]; float mLfo = 0.f, mChorusLow[2]{};
    Line mDelay[2]; float mDelayLp[2]{}, mDelaySamples = 0.f, mDelayLow[2]{}, mDelayDuck = 0.f, mDelaySway[2]{};
    static constexpr int kLines = 8;
    Line mPre; std::array<Line, kLines> mFdn; std::array<int, kLines> mFdnLen{}; std::array<float, kLines> mFdnLp{};
    struct { Line pass[2][4]; std::array<int, 4> len{}; float low[2]{}, lfo = 0.f, back = 0.f, was = 0.f; Shifter up; Shifter::Head head; } mRoom;  // what the later reverbs add
    struct { float z[60][2]{}, lp = 0.f, dc = 0.f; Line line[2]; float damp[2]{}, lfo = 0.f; } mSpring;

    std::array<std::atomic<float>, kNumFx> mReduction{};
    // Looks ahead: the gain is already down when a peak arrives. `need` is what each sample asks for, `least` the
    // positions of the lowest still in the window, and `gain` the eased result, whose average is applied.
    struct {
        std::vector<float> x[2], need, gain;
        std::vector<int64_t> least;
        int64_t n = 0, head = 0, tail = 0;
        int size = 0, mask = 0;
        double sum = 0.0;
        float env = 1.f, drive = 0.f, busy = 0.f;
        std::array<std::array<float, 12>, 3> between{};  // for the peaks between samples
    } mLim;
    struct { dsp::Crossover low, high; dsp::Biquad align; std::array<float, 3> gain{}; } mMulti;
    struct { dsp::Crossover split; float gain = 0.f, env = 0.f; } mDeEss;
    struct { std::array<std::array<float, 12>, 2> z{}; float last[2]{}; double phase = 0.0; } mPhaser;
    Line mFlange[2]; double mFlangePhase = 0.0;
    struct { double phase = 0.0; float gain[2]{1.f, 1.f}; dsp::Crossover split; } mTrem;
    struct { double phase = 0.0; float a[2][2]{}, b[2][2]{}, env = 0.f, lfo[2]{}; bool fresh = true; } mFilter;
    struct { float held[2]{}, count = 1.f; dsp::Biquad tone; dsp::Rng rng; } mCrush;
    struct { Line line; dsp::Biquad cut; } mImage;

    struct { float ll = 1.f, lr = 0.f, rl = 0.f, rr = 1.f; bool fresh = true; } mGain;  // left to left, right to left...
    using Says = std::array<std::atomic<float>, kReadings>;
    Says mTunerSays{}, mCorrectSays{-1.f, -1.f, 0.f, 0.f}, mLoudSays{LoudnessMeter::kSilent, LoudnessMeter::kSilent, LoudnessMeter::kSilent, LoudnessMeter::kSilent};
    const Says* readings(FxType t) const { return t == FxType::Tuner ? &mTunerSays : t == FxType::PitchCorrect ? &mCorrectSays : t == FxType::Loudness ? &mLoudSays : nullptr; }
    struct { PitchTracker ear; float open = 1.f; } mTuner;
    struct { LoudnessMeter meter; std::array<std::array<float, 12>, 2> past{}; int at = 0; float peak = 0.f; bool playing = false; } mLoud;
    struct { dsp::Over4 over[2]; dsp::Biquad before, after, tone, bump; float dc[2]{}; } mSat;
    struct { float fast = 0.f, slow = 0.f, held = 0.f, tail = 0.f, gain = 0.f; } mTrans;
    struct { dsp::Biquad in, out; float env = 0.f, dc = 0.f, one = 1.f, two = 1.f, flip[2]{1.f, 1.f}; bool armed = false; } mOct;
    struct { Shifter tape; Shifter::Head head[2]; int late = 1; float dry = 0.f; } mShift;  // `dry`: how far the dry sound waits for the shifted
    struct { PitchTracker ear; Shifter tape; Shifter::Head head; float by = 0.f, goal = 0.f, period = 0.f; int late = 1, note = -1, lost = 0; } mCorrect;
    struct { dsp::Crossover split; dsp::Biquad bright; Line horn, drum; float hornAt = 0.f, drumAt = 0.f, hornHz = 0.8f, drumHz = 0.67f; } mRotary;
    struct { dsp::Quadrature turn[2]; double phase = 0.0; } mRing;
    struct { dsp::Over4 over[2]; dsp::Biquad in, out; } mExcite;
    std::array<dsp::Biquad, 10> mGraphic;
    struct { Line pre[2]; float low[2]{}, high[2]{}, fade = 0.f; int64_t quiet = 0; bool asleep = true; } mConv;
    alignas(16) std::array<float, kMaxBlock> mWet[2]{}, mSwap{};
    std::array<dsp::Biquad, kMatchBands> mMatch;
    DynamicEq mDynamic;
    SpectralFx mSpectral;
    BeatRepeat mRepeat;
    Vocoder mVocoder;
    Harmonizer mHarmony;
};

}  // namespace riff
