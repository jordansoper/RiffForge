#pragma once
#include <array>
#include <complex>
#include <memory>
#include <vector>

#include "Dsp.h"
#include "Pitch.h"
#include "Types.h"

// Effects that need more than a few lines of their own. FxRack runs them.
namespace riff {

// The steps of a scale above its key, a bit for each: chromatic, major, minor, harmonic minor, major and minor pentatonic, blues.
constexpr int kScales[7] = {0xFFF, 0xAB5, 0x5AD, 0x9AD, 0x295, 0x4A9, 0x4E9};

// Works on what a sound is made of, a short stretch at a time. What comes out is a whole stretch late.
class SpectralFx {
public:
    static constexpr int kSize = 2048, kHop = kSize / 4, kBins = kSize / 2 + 1;
    enum Kind { Freeze, Blur, Clean, Whisper };
    SpectralFx();
    ~SpectralFx();
    void prepare();
    void reset() noexcept;
    // `amount` 0 to 1. Freeze holds while `hold`. Clean takes away what is under `threshold`, an amplitude.
    void process(Kind kind, float amount, bool hold, float threshold, float mix, float sr, float* l, float* r, int n) noexcept;

private:
    struct Work;
    void frame(int c, Kind kind, float amount, bool hold, float threshold, float sr) noexcept;
    std::unique_ptr<Work> mWork;
};

// Plays a moment of the song again and again.
class BeatRepeat {
public:
    struct Setting { double length = 0.25, every = 4, from = 0, lasts = 1; float chance = 1.f, fade = 0.f, pitch = 0.f; int reverse = 0; bool keep = false, now = false; };
    void prepare(float sr);
    void reset() noexcept { mOn = false; mLevel = 0.f; mLast[0] = mLast[1] = mJump[0] = mJump[1] = 0.f; }
    void process(const Setting& s, double beat, double bpm, bool playing, float* l, float* r, int n) noexcept;

private:
    std::vector<float> mBuf[2];
    float mSr = 48000.f, mLevel = 0.f, mGain = 1.f, mSpeed = 1.f;
    bool mOn = false, mBack = false;
    int mLength = 1, mHave = 0, mTurn = 0;
    double mAt = 0.0, mRound = -1.0;
    float mLast[2]{}, mJump[2]{};
};

// Gives one sound the speech of another.
class Vocoder {
public:
    static constexpr int kMost = 32;
    struct Setting { int carrier = 0, chord = 0, bands = 16; float note = 48.f, shift = 0.f, attack = 0.003f, release = 0.05f, hiss = 0.3f; bool follow = false; };
    void prepare(float sr);
    void reset() noexcept;
    // `voice` is mono. The carrier is what `l` and `r` hold, unless the vocoder brings its own.
    void process(const Setting& s, const float* voice, float* l, float* r, int n) noexcept;

private:
    void design(const Setting& s) noexcept;
    float mSr = 48000.f;
    int mBands = 0; float mShift = 0.f;
    std::array<std::array<dsp::Biquad, 2>, kMost> mHear{}, mSpeak{};
    std::array<float, kMost> mEnv{};
    dsp::Biquad mHissIn, mHissOut; float mHiss = 0.f;
    std::array<std::array<float, 2>, 4> mPhase{};
    float mNote = 48.f, mGoal = 48.f;
    PitchTracker mEar;
    dsp::Rng mRng;
};

// Sings along: up to three more voices made from one, each a few steps of the scale away, which keep the sound of the singer.
class Harmonizer {
public:
    static constexpr int kVoices = 3;
    struct Setting { int key = 0, scale = 0; std::array<int, kVoices> steps{}; std::array<float, kVoices> level{}; float spread = 0.f, human = 0.f, dry = 1.f, a4 = 440.f; };
    void prepare(float sr);
    void reset() noexcept;
    void process(const Setting& s, float* l, float* r, int n) noexcept;

private:
    static constexpr int kGrains = 10, kSize = 1 << 13;
    struct Grain { double from = 0.0; int at = 0, length = 0; float gain = 0.f; };
    struct Voice { std::array<Grain, kGrains> grains{}; double wait = 0.0; float by = 0.f, goal = 0.f, wander = 0.f; int next = 0; };
    float past(double at) const noexcept;
    float mSr = 48000.f;
    std::vector<float> mBuf;
    int64_t mNow = 0; double mMark = 0.0;
    float mPeriod = 0.f; int mNote = -1, mLost = 0;
    std::array<Voice, kVoices> mVoices{};
    PitchTracker mEar;
    dsp::Rng mRng;
};

// Three bands that turn up or down only while they are loud.
class DynamicEq {
public:
    static constexpr int kBands = 3;
    struct Band { float hz = 1000.f, q = 1.f, threshold = -30.f, range = 0.f; };
    void reset() noexcept { for (auto& b : mBands) b = {}; }
    // Returns how much is being cut, in dB, where it is most. `listen` 1 to 3 plays only what that band hears.
    float process(const std::array<Band, kBands>& s, float attack, float release, int listen, float sr, float* l, float* r, int n) noexcept;

private:
    struct State { dsp::Biquad hear, bell; float env = 0.f, gain = 0.f; };
    std::array<State, kBands> mBands{};
    std::array<float, kMaxBlock> mSolo[2]{};
};

}  // namespace riff
