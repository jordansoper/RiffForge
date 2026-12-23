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
        Mode, Glide, Volume, OneShot, Turns, Count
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
    void oscillate(float* l, float* r, int n, float note1, float note2, float fm, float width, dsp::Rng& rng);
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

    // What to play of a recording, in frames.
    const Sample* mSample = nullptr;
    double mPos = 0, mStart = 0, mEnd = 0, mLoopStart = 0, mLoopEnd = 0, mFade = 0;
    bool mLoop = false, mReverse = false;
    float mRoot = 60.f, mZoneL = 1.f, mZoneR = 1.f;
};

}  // namespace riff
