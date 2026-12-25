#pragma once
#include <array>

#include "Drum.h"
#include "Dsp.h"
#include "Instruments.h"
#include "Synth.h"
#include "Types.h"

namespace riff {

// Digital waveguide string: a tuned feedback delay with a damping filter in the loop.
class PluckedString {
public:
    static constexpr int kLineSize = 4096;  // power of two; reaches 24 Hz at 96 kHz

    void attach(float* line) { mLine = line; }
    void pluck(float hz, float t60, float damping, float pickPosition, float brightness, float level,
               float sampleRate, dsp::Rng& rng);
    void setDecay(float t60);
    void setDamping(float d) { mDamping = d; }
    // Glides to a new pitch over `steps` samples. From here on the string uses an interpolated
    // read, which can move smoothly; the fixed one is cheaper and brighter.
    void glide(float hz, float sampleRate, int steps);
    // A hammering finger: adds energy to the string without stopping it.
    void strike(float position, float brightness, float level, dsp::Rng& rng);

    float tick() {
        if (mGliding) return tickGliding();
        const float out = mLine[(mWrite - mDelay) & (kLineSize - 1)];
        mLp = out + mDamping * (mLp - out);
        const float y = mLp * mLoss;
        const float tuned = mTune * (y - mApOut) + mApIn;  // fractional delay
        mApIn = y; mApOut = tuned;
        mLine[mWrite & (kLineSize - 1)] = tuned;
        ++mWrite;
        return out;
    }

private:
    float tickGliding() {
        if (mSteps > 0) { --mSteps; mLength += mStep; }
        const auto whole = static_cast<uint32_t>(mLength);
        const float f = mLength - static_cast<float>(whole);
        const auto at = [&](uint32_t d) { return mLine[(mWrite - d) & (kLineSize - 1)]; };
        const float a = at(whole - 1), b = at(whole), c = at(whole + 1), d = at(whole + 2);  // third-order Lagrange
        const float out = -f * (f - 1.f) * (f - 2.f) / 6.f * a + (f + 1.f) * (f - 1.f) * (f - 2.f) / 2.f * b
                          - (f + 1.f) * f * (f - 2.f) / 2.f * c + (f + 1.f) * f * (f - 1.f) / 6.f * d;
        mLp = out + mDamping * (mLp - out);
        mLine[mWrite & (kLineSize - 1)] = mLp * mLoss;
        ++mWrite;
        return out;
    }
    float loopLength(float hz, float sampleRate) const;

    float* mLine = nullptr;
    bool mGliding = false;
    int mSteps = 0;
    float mLength = 100.f, mStep = 0.f, mT60 = 1.f;
    uint32_t mWrite = 0, mDelay = 1;
    float mHz = 100.f;
    float mDamping = 0.f, mLoss = 0.f, mTune = 0.f, mLp = 0.f, mApIn = 0.f, mApOut = 0.f;
};

class Voice {
public:
    static constexpr float kModDepth = 0.5f, kModHz = 5.5f;  // vibrato with the mod wheel all the way up, in semitones each way
    static constexpr int kLineFloats = 2 * PluckedString::kLineSize;

    void attach(float* lines);
    void seed(uint32_t s) { mRng.s = s | 1u; }
    // `take` counts the times this note has been played, so repeats use different recordings.
    void start(Instrument type, int note, float velocity, Articulation art, const Technique& technique,
               float sampleRate, uint32_t age, unsigned take = 0);
    // A drum shaped by the player: struck as `note`, it plays what `kit` has at `from`.
    void startDrum(Instrument kit, int from, int note, float velocity, const DrumTone& tone, float sampleRate, uint32_t age, unsigned take);
    // Moves a ringing string to a new note without picking it again.
    void slur(int note, float velocity, Articulation art, const Technique& technique, uint32_t age, unsigned take = 0);
    // A note of the synthesizer, or of the sampler if there is a zone. `patch` must outlive it, and the zone's sample.
    void startPatch(const SynthPatch* patch, const Zone* zone, int note, int from, float velocity, float sampleRate, uint32_t age);
    void moveTo(int note, float velocity, bool again, uint32_t age);  // a synthesizer playing one note at a time
    void release();  // note-off
    void choke();    // ~4 ms fade, used on retrigger and stop
    void damp();     // the same drum struck again, or a hand on the hats: quick, but not cut dead
    void kill() { mActive = false; }
    // Where the pitch wheel (semitones) and mod wheel (0 to 1) are. The voice gets there smoothly, or at
    // once if it has only just started. Drums and scrapes have no pitch to bend.
    void control(float bend, float mod) {
        if (isKit(mType) || mScrape) return;
        mBendGoal = bend; mModGoal = mod;
        if (mFresh) { mBend = bend; mMod = mod; }
        mBent = bend != 0.f || mod != 0.f || mBend != 0.f || mMod != 0.f || mExtra != 0.f;
    }
    void render(float* left, float* right, int frames);  // adds into the buffers

    bool active() const { return mActive; }
    bool releasing() const { return mReleasing; }
    int string() const { return mTechnique.string; }
    bool canSlur() const {
        return mActive && !mChoked && !mScrape && mGate > 0.05f && isStringed(mType);
    }
    bool playsOscillators() const { return mPatched && !mSynth.sample(); }
    bool choked() const { return mChoked; }
    const Sample* sample() const { return mPatched ? mSynth.sample() : nullptr; }
    int note() const { return mNote; }
    uint32_t age() const { return mAge; }

private:
    static constexpr int kPartials = 12;
    struct Partial { float c = 0, r2 = 0, y1 = 0, y2 = 0, panL = 0, panR = 0, w = 0, rad = 1, now = 0; };  // w: radians per sample, unbent and as bent

    void startString(bool bass, Articulation art);
    void startScrape();
    void renderScrape(float*, float*, int);
    float bendAt(float seconds);
    void updatePitch();
    void followWheels(int frames);
    void retune();
    void startDrum();
    void startPiano();
    void startSynth();
    void renderString(float*, float*, int);
    void renderDrum(float*, float*, int);
    void renderPiano(float*, float*, int);
    void renderSynth(float*, float*, int);
    // Recorded instruments: up to two takes sounding, two more fading out after a slur, and
    // the fretted note under a pinch harmonic.
    struct Take {
        const Recording* recording = nullptr;  // null when silent
        double pos = 0.0;
        float root = 0.f, shift = 0.f;  // the note it sounds; semitones to add to the voice's pitch
        float step = 1.f, stepInc = 0.f, gain = 0.f, env = 1.f, envInc = 0.f;
        int wait = 0;  // frames
    };
    static constexpr int kTakes = 5, kUnder = 4;
    void startRecorded(Articulation art, unsigned take);
    void slurRecorded(Articulation art, unsigned take, float seconds);
    void setTake(int slot, const InstrumentPack::Pick& pick, float gain, float shift);
    void steer(int frames);
    template <int Channels> bool readTake(Take& t, float* left, float* right, int frames);
    void renderRecorded(float*, float*, int);
    float decay(float t60) const { return dsp::decayCoef(t60, mSampleRate); }

    Instrument mType = Instrument::Guitar;
    bool mActive = false, mReleasing = false;
    int mNote = 0;
    uint32_t mAge = 0;
    float mSampleRate = 48000.f, mHz = 440.f, mVelocity = 0.f;
    dsp::Rng mRng;

    float mAmp = 0.f, mAmpDecay = 1.f, mAttack = 0.f, mAttackInc = 1.f;
    float mGate = 1.f, mGateDecay = 1.f;  // release envelope, applied on top of the body
    float mNoise = 0.f, mNoiseDecay = 1.f, mNoiseHp = 0.f, mHpState = 0.f;
    float mPanL = 1.f, mPanR = 1.f;

    PluckedString mStrings[2];
    int mSecondDelay = 0;  // the double-tracked take is picked slightly late
    bool mDouble = false;
    float mBody = 0.f, mBodyDecay = 1.f;

    static constexpr int kControl = SynthVoice::kChunk;  // samples between pitch updates
    bool mPatched = false;
    SynthVoice mSynth;
    Technique mTechnique;
    bool mMoving = false, mChoked = false, mScrape = false;
    int mControlLeft = 0, mPoint = 0;
    float mRatio = 1.f, mDetune = 1.f;       // harmonic number, second take's tuning
    float mClock = 0.f, mGlide = 0.f, mGlideStep = 0.f, mPitch = 0.f, mVibrato = 0.f;

    bool mBent = false, mFresh = false;
    float mBendGoal = 0.f, mModGoal = 0.f, mBend = 0.f, mMod = 0.f, mModPhase = 0.f;
    float mExtra = 0.f;  // semitones the wheels add
    DrumTone mShape;  // for drums that were set
    std::array<float, 6> mUnbent{};  // mInc as the note started

    const InstrumentPack* mPack = nullptr;  // null for a synthesised voice
    std::array<Take, kTakes> mTakes{};
    bool mTracks = false, mDark = false;    // follows pitch; filtered
    float mPower = 0.f;                     // how loud the voice is now, squared
    float mShade[4]{}, mShadeCut = 1.f, mShadeFloor = 1.f, mShadeDecay = 1.f;

    std::array<Partial, kPartials> mPartials{};
    int mNumPartials = 0;

    float mPhase[6]{}, mInc[6]{};
    float mIncFloor = 0.f, mIncDecay = 1.f, mTone = 0.f, mMetal = 0.f;
    float mIndex = 0.f, mIndexDecay = 1.f, mTine = 0.f, mTineDecay = 1.f;
    float mCut = 0.f, mCutFloor = 0.f, mCutDecay = 1.f, mLp[4]{};
};

}  // namespace riff
