#pragma once
#include <array>
#include <cstdint>

#include "Arrangement.h"
#include "Dsp.h"

namespace riff {

// What the synthesizer and the sampler can be set to. Shared with SynthParam in Kotlin (model/Synth.kt). Append only.
struct SynthParam {
    enum : int {
        Osc1Shape, Osc1Tune, Osc1Fine, Osc1Width, Osc1Level, Osc2Shape, Osc2Tune, Osc2Fine, Osc2Width, Osc2Level,
        SubLevel, NoiseLevel, Fm, Unison, Detune, Spread,
        FilterType, Cutoff, Resonance, Drive, FilterEnv, KeyTrack, FilterVelocity, FilterAttack, FilterDecay, FilterSustain, FilterRelease, EnvPitch,
        Attack, Decay, Sustain, Release, Velocity,
        Lfo1Shape, Lfo1Rate, Lfo1Sync, Lfo1Target, Lfo1Amount, Lfo1Fade, Lfo2Shape, Lfo2Rate, Lfo2Sync, Lfo2Target, Lfo2Amount, Lfo2Fade,
        Mode, Glide, Volume, OneShot, Turns,
        // The synthesizer's way of making a sound, and what its wavetable is set to.
        Engine, Table, Position, PositionEnv, Warp, WarpAmount,
        // Four operators that bend each other.
        Algorithm, Feedback, FmVelocity,
        Op1Ratio, Op1Fine, Op1Level, Op1Attack, Op1Decay, Op1Sustain,
        Op2Ratio, Op2Fine, Op2Level, Op2Attack, Op2Decay, Op2Sustain,
        Op3Ratio, Op3Fine, Op3Level, Op3Attack, Op3Decay, Op3Sustain,
        Op4Ratio, Op4Fine, Op4Level, Op4Attack, Op4Decay, Op4Sustain,
        // The sampler's clouds of grains.
        Grains, GrainPosition, GrainSpeed, GrainSize, GrainRate, GrainSpray, GrainPitch, GrainSpread, GrainBack,
        Count
    };
    enum Engines { Analog, Waves, Operators };
    enum {
        kOpParams = Op2Ratio - Op1Ratio
    };
};
struct SynthRange { float min, max, def; };
extern const std::array<SynthRange, SynthParam::Count> kSynthRanges;

// A track's settings as they are now, automation included.
struct SynthPatch {
    enum Mode { Poly, Mono, Legato };
    std::array<float, SynthParam::Count> v;
    double bpm = 120.0;
    SynthPatch() { for (size_t i = 0; i < v.size(); ++i) v[i] = kSynthRanges[i].def; }
    float operator[](int p) const { return v[static_cast<size_t>(p)]; }
    int choice(int p) const { return static_cast<int>(v[static_cast<size_t>(p)] + 0.5f); }
};

// One note of the synthesizer or the sampler: oscillators or a recording, then a filter, two envelopes and two LFOs.
// It reads its patch as it goes, so turning a knob is heard at once.
class SynthVoice {
public:
    static constexpr int kChunk = 16;  // samples between looks at the patch

    // Plays `zone` if there is one, or else the oscillators. The pitch slides from the note `from`.
    void start(const SynthPatch* patch, const Zone* zone, int note, int from, float velocity, float sampleRate, dsp::Rng& rng);
    void moveTo(int note, float velocity, bool again);  // slides there; `again` starts the envelopes over
    bool release();  // false if it plays to its end regardless
    // Adds up to kChunk samples, `bend` semitones off. The gate is the owner's. False once it has died away.
    bool render(float* l, float* r, int n, float bend, float& gate, float gateDecay, dsp::Rng& rng);
    const Sample* sample() const { return mSample; }

private:
    static constexpr int kUnison = 7;
    struct Envelope {
        enum Stage : uint8_t { Attack, Decay, Release } stage = Attack;
        float v = 0.f, up = 1.f, down = 1.f, sustain = 1.f, away = 1.f;
        void set(const float* adsr, float sr);
        float tick() {
            if (stage == Attack) { v += up; if (v >= 1.f) { v = 1.f; stage = Decay; } }
            else if (stage == Decay) v = sustain + (v - sustain) * down;
            else v *= away;
            return v;
        }
    };
    struct Lfo { float phase = 0.f, held = 0.f; };
    float lfo(int which, int n, dsp::Rng& rng);
    static constexpr int kOps = 4, kGrains = 24;
    void operate(float* l, float* r, int n, float note, float fm, dsp::Rng& rng);
    void arrangeUnison(int count);
    void scatter(float* l, float* r, int n, float note, float move, dsp::Rng& rng);
    void oscillate(float* l, float* r, int n, float note1, float note2, float fm, float width, float position, dsp::Rng& rng);
    bool playSample(float* l, float* r, int n, float note);

    const SynthPatch* mPatch = nullptr;
    float mSampleRate = 48000.f, mVelocity = 1.f, mAge = 0.f;
    int mNote = 60;
    float mSlide = 0.f, mSlideStep = 0.f;  // semitones still to go, and a second's worth of the way
    Envelope mAmp, mEnv;
    std::array<Lfo, 2> mLfos{};
    std::array<float, kUnison> mPhase1{}, mPhase2{}, mRatio{}, mPanL{}, mPanR{};
    float mSub = 0.f, mLastFm = 0.f, mSpreadWas = -1.f, mDetuneWas = -1.f;
    int mUnisonWas = 0;
    struct Svf { float a = 0.f, b = 0.f; };
    std::array<std::array<Svf, 2>, 2> mFilter{};  // by stage and side
    float mG = -1.f, mLevel = -1.f, mPan = 0.f;

    // Operators, the first of which is always heard.
    std::array<Envelope, kOps> mOps{};
    std::array<float, kOps> mOpWas{};
    std::array<std::array<float, kUnison>, kOps> mOpPhase{};
    std::array<std::array<float, 2>, kUnison> mFed{};

    struct Grain { double at = 0, step = 0; float age = 0.f, aging = 0.f, l = 0.f, r = 0.f; };  // done once its age is 1
    std::array<Grain, kGrains> mCloud{};
    double mTravel = 0;
    float mUntilGrain = 0.f;

    // What to play of a recording, in frames.
    const Sample* mSample = nullptr;
    double mPos = 0, mStart = 0, mEnd = 0, mLoopStart = 0, mLoopEnd = 0, mFade = 0;
    bool mLoop = false, mReverse = false;
    float mRoot = 60.f, mZoneL = 1.f, mZoneR = 1.f;
};

}  // namespace riff
