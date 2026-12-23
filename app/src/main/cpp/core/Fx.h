#pragma once
#include <array>
#include <atomic>
#include <vector>

#include "Dsp.h"
#include "Neural.h"
#include "Types.h"

namespace riff {

constexpr int kFxParams = 8;
constexpr int kFxSlots = 8;

// Ordinals and parameter order are shared with Kotlin (model/Effects.kt). Append only.
enum class FxType : uint8_t { Gate, Compressor, Overdrive, Amp, Eq, Chorus, Delay, Reverb, Neural,
                              Limiter, Multiband, DeEsser, Phaser, Flanger, Tremolo, Filter, Crusher, Image, Count };
constexpr int kNumFx = static_cast<int>(FxType::Count);

struct FxRange { float min, max, def; };
// The single source of truth for ranges; Kotlin reads it through JNI.
extern const FxRange kFxRanges[kNumFx][kFxParams];

using FxValues = std::array<float, kFxParams>;

// Where a block begins, so that what moves in time with the song starts each bar the same way.
struct FxTime { double bpm = 120.0, beat = 0.0; bool playing = false; };

// One track's effects: at most one instance of each type, run in a user-defined order.
class FxRack {
public:
    void prepare(float sampleRate);  // allocates; never call from the audio thread
    // `chain` holds one byte per slot: type + 1 in the low seven bits, 0x80 = bypassed, 0 = empty.
    // What the Neural effect runs. Null or empty passes audio through. Audio thread.
    void setNeural(NeuralUnit* capture, NeuralUnit* impulse) { mCapture = capture; mImpulse = impulse; mNeural.fade = 0.f; }
    // `key` is what a sidechained compressor listens to, or null.
    void process(uint64_t chain, const std::array<FxValues, kNumFx>& values, const FxTime& time, const float* key, float* l, float* r, int n);

    // How far a dynamics effect is turning the level down, in dB. Any thread.
    float reduction(FxType t) const { return mReduction[static_cast<size_t>(t)].load(std::memory_order_relaxed); }
    void rest() { for (auto& r : mReduction) r.store(0.f, std::memory_order_relaxed); }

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
    };

    // Amp controls shared by the modelled and neural amps, which use the same parameter order.
    struct ToneStack {
        dsp::Biquad bass, mid, treble, presence, cab[6];
        void design(const FxValues& v, float sr);
        float eq(float x, int c) { return presence.tick(treble.tick(mid.tick(bass.tick(x, c), c), c), c); }
        float cabinet(float x, int c) { for (auto& f : cab) x = f.tick(x, c); return x * 1.05f; }
    };

    void onEnabled(FxType t);
    void update(FxType t, const FxValues& v);
    void gate(const FxValues&, float*, float*, int);
    void compressor(const FxValues&, const float* key, float*, float*, int);
    void overdrive(const FxValues&, float*, float*, int);
    void amp(const FxValues&, float*, float*, int);
    void eq(float*, float*, int);
    void chorus(const FxValues&, float*, float*, int);
    void delay(const FxValues&, double bpm, float*, float*, int);
    void reverb(const FxValues&, float*, float*, int);
    void neural(const FxValues&, float*, float*, int);
    void limiter(const FxValues&, float*, float*, int);
    void multiband(const FxValues&, float*, float*, int);
    void deEsser(const FxValues&, float*, float*, int);
    void phaser(const FxValues&, float*, float*, int);
    void flanger(const FxValues&, float*, float*, int);
    void tremolo(const FxValues&, const FxTime&, float*, float*, int);
    void filter(const FxValues&, const FxTime&, float*, float*, int);
    void crusher(const FxValues&, float*, float*, int);
    void image(const FxValues&, float*, float*, int);
    void reduced(FxType t, float db) { mReduction[static_cast<size_t>(t)].store(db, std::memory_order_relaxed); }
    // Turns `phase` into where the block begins and returns how far it goes in a sample. `sync` 0 runs at `hz`.
    float sweep(double& phase, float sync, float hz, const FxTime& time) const;

    float mSr = 48000.f;
    uint32_t mEnabled = 0;
    std::array<FxValues, kNumFx> mCached{};
    std::array<bool, kNumFx> mFresh{};

    float mGateEnv = 0.f, mGateGain = 0.f;
    float mCompGainDb = 0.f, mKeyLow = 0.f;
    struct { dsp::HalfBand up[2], down[2]; float hp[2]{}, lp[2]{}; } mOd;
    struct {
        dsp::HalfBand up1[2], up2[2], down1[2], down2[2];
        dsp::Biquad tight;
        ToneStack tone;
        float hp[2]{}, lp[2]{}, dc[2]{};
    } mAmp;
    struct { ToneStack tone; float dc[2]{}, fade = 0.f; int quiet = 0; } mNeural;
    NeuralUnit *mCapture = nullptr, *mImpulse = nullptr;
    std::array<dsp::Biquad, 6> mEq;
    Line mChorus[2]; float mLfo = 0.f;
    Line mDelay[2]; float mDelayLp[2]{}, mDelaySamples = 0.f;
    static constexpr int kLines = 8;
    Line mPre; std::array<Line, kLines> mFdn; std::array<int, kLines> mFdnLen{}; std::array<float, kLines> mFdnLp{};

    std::array<std::atomic<float>, kNumFx> mReduction{};
    // Looks ahead: the gain is already down when a peak arrives. `need` is what each sample asks for, `least` the
    // positions of the lowest still in the window, and `gain` the eased result, whose average is applied.
    struct {
        std::vector<float> x[2], need, gain;
        std::vector<int64_t> least;
        int64_t n = 0, head = 0, tail = 0;
        int size = 0, mask = 0;
        double sum = 0.0;
        float env = 1.f, drive = 0.f;
        std::array<std::array<float, 12>, 3> between{};  // for the peaks between samples
    } mLim;
    struct { dsp::Crossover low, high; dsp::Biquad align; std::array<float, 3> gain{}; } mMulti;
    struct { dsp::Crossover split; float gain = 0.f, env = 0.f; } mDeEss;
    struct { std::array<std::array<float, 12>, 2> z{}; float last[2]{}, lfo = 0.f; } mPhaser;
    Line mFlange[2]; float mFlangeLfo = 0.f;
    struct { double phase = 0.0; float gain[2]{1.f, 1.f}; } mTrem;
    struct { double phase = 0.0; float a[2]{}, b[2]{}, env = 0.f; } mFilter;
    struct { float held[2]{}, count = 1.f; } mCrush;
    struct { Line line; dsp::Biquad cut; } mImage;
};

}  // namespace riff
