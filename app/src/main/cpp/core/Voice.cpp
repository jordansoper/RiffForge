#include "Voice.h"

namespace riff {
using namespace dsp;
namespace {
constexpr float kSilence = 1e-4f;  // -80 dB

float midiToHz(int note) { return 440.f * std::exp2((static_cast<float>(note) - 69.f) / 12.f); }

float polyBlep(float t, float dt) {
    if (t < dt) { t /= dt; return t + t - t * t - 1.f; }
    if (t > 1.f - dt) { t = (t - 1.f) / dt; return t * t + t + t + 1.f; }
    return 0.f;
}
float saw(float& phase, float inc) {
    const float v = 2.f * phase - 1.f - polyBlep(phase, inc);
    phase += inc;
    if (phase >= 1.f) phase -= 1.f;
    return v;
}
void wrap(float& p) { if (p >= 1.f) p -= std::floor(p); }
}  // namespace

// --- String ---------------------------------------------------------------

void PluckedString::pluck(float hz, float t60, float damping, float pickPosition, float brightness, float level,
                          float sampleRate, Rng& rng) {
    mHz = hz;
    mDamping = damping;
    setDecay(t60);
    mGliding = false;
    const float total = loopLength(hz, sampleRate);
    mLength = total;
    mDelay = static_cast<uint32_t>(std::max(1.f, std::floor(total - 0.3f)));
    const float frac = total - static_cast<float>(mDelay);
    mTune = (1.f - frac) / (1.f + frac);

    // A pick displaces the string at one point; the pickup sees that as a pulse whose
    // width is the pick position, plus some noise from the pick scraping the winding.
    const int n = static_cast<int>(mDelay);
    const int edge = std::max(1, static_cast<int>(pickPosition * static_cast<float>(n)));
    mLp = mApIn = mApOut = 0.f;
    mWrite = static_cast<uint32_t>(n);
    float lp = 0.f, mean = 0.f;
    for (int i = 0; i < n; ++i) {
        const float pulse = i < edge ? 1.f - pickPosition : -pickPosition;
        lp += (pulse + 0.35f * rng.bipolar() - lp) * brightness;
        mLine[i] = lp * level;
        mean += mLine[i];
    }
    mean /= static_cast<float>(n);  // DC would circulate in the loop
    for (int i = 0; i < n; ++i) mLine[i] -= mean;
    std::fill(mLine + n, mLine + kLineSize, 0.f);  // a later downward glide reads back past the start
    for (int i = 1; i <= std::min(3, n); ++i) mLine[kLineSize - i] = mLine[n - i];
}

float PluckedString::loopLength(float hz, float sampleRate) const {
    // The damping filter delays the loop too; subtract that or the string plays flat.
    const float w = kTwoPi * hz / sampleRate;
    const float filterDelay = std::atan2(mDamping * std::sin(w), 1.f - mDamping * std::cos(w)) / w;
    return std::clamp(sampleRate / hz - filterDelay, 2.f, static_cast<float>(kLineSize - 4));
}

void PluckedString::glide(float hz, float sampleRate, int steps) {
    mGliding = true;
    mHz = hz;
    setDecay(mT60);
    mSteps = steps;
    mStep = (loopLength(hz, sampleRate) - mLength) / static_cast<float>(steps);
}

void PluckedString::strike(float position, float brightness, float level, Rng& rng) {
    const int n = std::max(2, static_cast<int>(mLength));
    const int edge = std::max(1, static_cast<int>(position * static_cast<float>(n)));
    float lp = 0.f;
    for (int i = 0; i < n; ++i) {
        const float pulse = i < edge ? 1.f - position : -position;
        lp += (pulse + 0.1f * rng.bipolar() - lp) * brightness;
        mLine[(mWrite - static_cast<uint32_t>(n - i)) & (kLineSize - 1)] += lp * level;
    }
}

void PluckedString::setDecay(float t60) { mT60 = t60; mLoss = std::pow(10.f, -3.f / (t60 * mHz)); }

// --- Voice lifecycle --------------------------------------------------------

void Voice::attach(float* lines) {
    mStrings[0].attach(lines);
    mStrings[1].attach(lines + PluckedString::kLineSize);
}

void Voice::start(Instrument type, int note, float velocity, Articulation art, const Technique& technique, float sr, uint32_t age) {
    mTechnique = technique; mChoked = mScrape = mMoving = false;
    mRatio = mDetune = 1.f; mClock = mGlide = mGlideStep = mPitch = mVibrato = 0.f; mPoint = mControlLeft = 0;
    mType = type; mNote = note; mAge = age; mSampleRate = sr; mVelocity = velocity;
    mHz = midiToHz(note);
    mActive = true; mReleasing = false;
    mAmp = velocity; mAmpDecay = 1.f; mAttack = 0.f; mAttackInc = 1.f;
    mGate = 1.f; mGateDecay = 1.f;
    mNoise = 0.f; mNoiseDecay = 1.f; mHpState = 0.f;
    mPanL = mPanR = 1.f;
    switch (type) {
        case Instrument::Guitar: startString(false, art); break;
        case Instrument::Bass: startString(true, art); break;
        case Instrument::Drums: startDrum(); break;
        case Instrument::Piano: startPiano(); break;
        default: startSynth(); break;
    }
}

void Voice::release() {
    if (mType == Instrument::Drums || mReleasing) return;  // drums are one-shots
    mReleasing = true;
    float t = 0.25f;
    if (mType == Instrument::Guitar || mType == Instrument::Bass) t = 0.08f;  // fretting hand lifts
    if (mType == Instrument::Pad) t = 1.4f;
    mGateDecay = decay(t);
}

void Voice::choke() {
    mChoked = true;
    mReleasing = true;
    mGateDecay = std::min(mGateDecay, decay(0.004f));
}

void Voice::render(float* l, float* r, int frames) {
    if (!mActive) return;
    switch (mType) {
        case Instrument::Guitar:
        case Instrument::Bass: renderString(l, r, frames); break;
        case Instrument::Drums: renderDrum(l, r, frames); break;
        case Instrument::Piano: renderPiano(l, r, frames); break;
        default: renderSynth(l, r, frames); break;
    }
    if (mGate < kSilence) mActive = false;
}

// --- Guitar and bass ----------------------------------------------------------

void Voice::startString(bool bass, Articulation art) {
    float hz = mHz, t60 = bass ? 9.f : 7.f, damping = bass ? 0.22f : 0.10f, pick = bass ? 0.18f : 0.12f;
    float bright = (bass ? 0.35f : 0.45f) + 0.45f * mVelocity;
    mBody = 0.f; mBodyDecay = 1.f;
    mNoise = 0.10f; mNoiseDecay = decay(0.008f);
    if (art == Articulation::Scrape) { startScrape(); return; }
    float level = 0.9f * mVelocity;
    switch (art) {
        case Articulation::PalmMute:  // the palm soaks up highs fast and leaves a low thump
            t60 = 0.72f * std::pow(0.223f, mTechnique.muteDepth);
            damping = 0.36f + 0.32f * mTechnique.muteDepth;
            bright *= 0.9f - 0.3f * mTechnique.muteDepth;
            mBody = 0.5f; mBodyDecay = decay(0.16f);
            mNoise = 0.16f;
            break;
        case Articulation::Harmonic:  // touching the 7th fret leaves the third harmonic ringing
            mRatio = 3.f; t60 = 5.f; damping = 0.04f; pick = 0.3f; bright = 0.95f;
            break;
        case Articulation::Dead:
            t60 = 0.05f; damping = 0.6f; mNoise = 0.3f; mNoiseDecay = decay(0.02f);
            break;
        case Articulation::Pinch: {
            // The thumb brushes the string as the pick leaves it, killing all but one high
            // partial. Which one depends on the pitch; players aim for a squeal around 1.5 kHz.
            mRatio = std::clamp(std::round(1500.f / hz), 3.f, 8.f);
            if (mRatio == 7.f) mRatio = 6.f;  // the seventh sounds out of tune
            t60 = 4.f; damping = 0.03f; pick = 0.3f; bright = 1.f;
            mNoise = 0.22f; mNoiseDecay = decay(0.015f);
            mBody = 0.28f; mBodyDecay = decay(1.2f);  // some of the fretted note survives, and growls against it
            break;
        }
        case Articulation::Legato: case Articulation::Slide: case Articulation::Tap:
            // Nothing was ringing to slur from, so the fretting finger has to start the string.
            pick = 0.35f; bright *= 0.7f; level *= art == Articulation::Tap ? 0.85f : 0.6f; mNoise = 0.03f;
            break;
        default: break;
    }
    // Upstrokes catch the string nearer the bridge and hit it less hard.
    if (mTechnique.stroke == Technique::Up) { pick *= 0.75f; bright = std::min(1.f, bright * 1.12f); level *= 0.86f; mNoise *= 1.25f; }
    else if (mTechnique.stroke == Technique::Down) { pick *= 1.08f; level *= 1.04f; }
    mMoving = mTechnique.moves();
    mPitch = mMoving ? bendAt(0.f) : 0.f;
    hz *= mRatio * std::exp2(mPitch / 12.f);
    mDouble = !bass;
    // Humanise each pick a little so repeated chugs never sound machine-gunned.
    pick *= 1.f + 0.15f * mRng.bipolar();
    mStrings[0].pluck(hz, t60, damping, pick, bright, level, mSampleRate, mRng);
    if (mDouble) {
        const float cents = 3.f + 2.f * mRng.bipolar();
        mDetune = std::exp2(cents / 1200.f);
        mStrings[1].pluck(hz * mDetune, t60 * 0.95f, damping, pick * 1.2f, bright * 0.95f, level,
                          mSampleRate, mRng);
        mSecondDelay = static_cast<int>((0.004f + 0.007f * mRng.unipolar()) * mSampleRate);
    }
    mPhase[0] = 0.f;
    mInc[0] = mHz / mSampleRate;
    mAmpDecay = decay(t60 * 1.5f);  // only tracks when the voice can be freed
    mAttackInc = 1.f / (0.0006f * mSampleRate);
}

void Voice::slur(int note, float velocity, Articulation art, const Technique& technique, uint32_t age) {
    const float from = 12.f * std::log2(mHz * mRatio) + mPitch;
    mNote = note; mAge = age; mTechnique = technique;
    mHz = midiToHz(note);
    mRatio = 1.f; mClock = 0.f; mPoint = 0; mVibrato = 0.f; mControlLeft = 0;
    mMoving = true;
    // Start exactly where the string is now and close the gap: at once for a hammer, over a
    // moment for a slide. A sequenced slide has already arrived, so its gap is zero.
    mGlide = from - 12.f * std::log2(mHz) - bendAt(0.f);
    mPoint = 0;
    const float seconds = art == Articulation::Slide ? 0.03f + 0.008f * std::min(12.f, std::fabs(mGlide)) : 0.003f;
    mGlideStep = mGlide / std::max(1.f, seconds * mSampleRate / kControl);

    const bool bass = mType == Instrument::Bass;
    const float t60 = bass ? 9.f : 7.f, damping = bass ? 0.22f : 0.10f;
    const float energy = art == Articulation::Slide ? 0.06f : art == Articulation::Tap ? 0.55f : 0.32f;
    for (int i = 0; i < (mDouble ? 2 : 1); ++i) {
        mStrings[i].setDamping(damping);
        mStrings[i].setDecay(t60);
        mStrings[i].strike(0.35f, 0.3f + 0.3f * velocity, energy * velocity, mRng);
    }
    mReleasing = mChoked = false;
    mGateDecay = 1.f;
    mGate = std::max(mGate, 0.9f);  // the finger was barely off the string
    mNoise = art == Articulation::Slide ? 0.f : 0.03f; mNoiseDecay = decay(0.006f);
    mBody = 0.f;
    mAmp = std::max(mAmp, velocity); mAmpDecay = decay(t60 * 1.5f);
}

// Pitch offset in semitones. Called with rising times, so it only ever searches forward.
float Voice::bendAt(float t) {
    const auto& k = mTechnique;
    if (k.points == 0) return 0.f;
    while (mPoint < k.points && k.time[mPoint] <= t) ++mPoint;
    if (mPoint == 0) return k.pitch[0];
    if (mPoint == k.points) return k.pitch[k.points - 1];
    const float a = k.time[mPoint - 1], b = k.time[mPoint];
    return k.pitch[mPoint - 1] + (k.pitch[mPoint] - k.pitch[mPoint - 1]) * (t - a) / (b - a);
}

void Voice::updatePitch() {
    mClock += static_cast<float>(kControl) / mSampleRate;
    mGlide = std::fabs(mGlide) <= std::fabs(mGlideStep) ? 0.f : mGlide - mGlideStep;
    float vibrato = 0.f;
    if (mTechnique.vibratoDepth > 0.f) {
        mVibrato += mTechnique.vibratoHz * static_cast<float>(kControl) / mSampleRate;
        wrap(mVibrato);
        const float in = std::clamp((mClock - 0.08f) / 0.2f, 0.f, 1.f);  // hands settle before they shake
        vibrato = in * mTechnique.vibratoDepth * (0.5f - 0.5f * std::cos(kTwoPi * mVibrato));
    }
    mPitch = bendAt(mClock) + vibrato + mGlide;
    const float hz = mHz * std::exp2(mPitch / 12.f);
    mInc[0] = hz / mSampleRate;
    if (mScrape) return;
    mStrings[0].glide(hz * mRatio, mSampleRate, kControl);
    if (mDouble) mStrings[1].glide(hz * mRatio * mDetune, mSampleRate, kControl);
}

// The pick's edge dragged along a wound string: a click per winding, so its speed is the pitch.
void Voice::startScrape() {
    mScrape = mMoving = true;
    mHz = 1500.f;
    mPitch = bendAt(0.f);
    mInc[0] = mHz * std::exp2(mPitch / 12.f) / mSampleRate;
    mPhase[0] = 1.f;
    mTine = 0.f; mTineDecay = decay(0.0035f);
    mHpState = 0.f; mLp[0] = mLp[1] = 0.f;
    mAmpDecay = decay(30.f);
    mAttackInc = 1.f / (0.01f * mSampleRate);
}

void Voice::renderScrape(float* l, float* r, int frames) {
    for (int i = 0; i < frames; ++i) {
        if (mControlLeft-- <= 0) { updatePitch(); mControlLeft = kControl - 1; }
        mPhase[0] += mInc[0] * (1.f + 0.25f * mRng.bipolar());  // no two windings are quite alike
        if (mPhase[0] >= 1.f) { wrap(mPhase[0]); mTine = 0.6f + 0.4f * mRng.unipolar(); }
        mAttack = std::min(1.f, mAttack + mAttackInc);
        const float g = 0.8f * mTine * mVelocity * mGate * mAttack;
        const float a = (0.5f + 0.5f * mRng.bipolar()) * g, b = (0.5f + 0.5f * mRng.bipolar()) * g;
        mLp[0] += (a - mLp[0]) * 0.02f; mLp[1] += (b - mLp[1]) * 0.02f;  // removed below: no rumble
        l[i] += a - mLp[0]; r[i] += b - mLp[1];
        mTine *= mTineDecay; mAmp *= mAmpDecay; mGate *= mGateDecay;
    }
    if (mAmp < kSilence) mActive = false;
}

void Voice::renderString(float* l, float* r, int frames) {
    if (mScrape) { renderScrape(l, r, frames); return; }
    for (int i = 0; i < frames; ++i) {
        if (mMoving && mControlLeft-- <= 0) { updatePitch(); mControlLeft = kControl - 1; }
        const float n = mRng.bipolar() * mNoise * mVelocity;
        const float body = std::sin(kTwoPi * mPhase[0]) * mBody * mVelocity;
        mPhase[0] += mInc[0]; wrap(mPhase[0]);
        mAttack = std::min(1.f, mAttack + mAttackInc);
        const float g = mGate * mAttack;
        const float a = (mStrings[0].tick() + n + body) * g;
        l[i] += a;
        if (!mDouble) r[i] += a;
        else if (mSecondDelay > 0) --mSecondDelay;
        else r[i] += (mStrings[1].tick() + n + body) * g;
        mNoise *= mNoiseDecay; mBody *= mBodyDecay; mAmp *= mAmpDecay; mGate *= mGateDecay;
    }
    if (mAmp < kSilence) mActive = false;
}

// --- Drums ----------------------------------------------------------------------

void Voice::startDrum() {
    const auto pan = [this](float p) { mPanL = std::min(1.f, 1.f - p); mPanR = std::min(1.f, 1.f + p); };
    const auto sweep = [this](float from, float to, float t60) {
        mInc[0] = from / mSampleRate; mIncFloor = to / mSampleRate; mIncDecay = decay(t60);
    };
    const auto cymbal = [this](float t60, float level, float ring) {
        mTone = 0.f; mMetal = ring; mNoise = level; mNoiseDecay = decay(t60); mNoiseHp = 0.6f; mAmpDecay = mNoiseDecay;
        // Inharmonic square-wave cluster, the classic analogue cymbal recipe.
        static constexpr float kHz[6] = {317.f, 465.f, 562.f, 812.f, 1213.f, 1639.f};
        for (int i = 0; i < 6; ++i) { mPhase[i] = mRng.unipolar(); mInc[i] = kHz[i] * 2.1f / mSampleRate; }
        mIncFloor = mInc[0]; mIncDecay = 1.f;
    };
    mPhase[0] = 0.f; mMetal = 0.f; mAttack = 1.f;
    switch (mNote) {  // General MIDI drum map
        case 35: case 36:  // kick with a clicky metal beater
            sweep(240.f, 47.f, 0.085f);
            mTone = 0.85f; mAmpDecay = decay(0.30f);
            mNoise = 0.9f; mNoiseDecay = decay(0.018f); mNoiseHp = 0.2f;
            break;
        case 37:  // rimshot
            sweep(900.f, 480.f, 0.02f);
            mTone = 0.6f; mAmpDecay = decay(0.06f); mNoise = 0.3f; mNoiseDecay = decay(0.03f); mNoiseHp = 0.2f;
            break;
        case 38: case 40:  // snare
            sweep(340.f, 188.f, 0.05f);
            mTone = 0.65f; mAmpDecay = decay(0.2f);
            mNoise = 1.1f; mNoiseDecay = decay(0.30f); mNoiseHp = 0.10f;
            break;
        case 42: case 44: cymbal(0.08f, 0.35f, 0.5f); pan(-0.3f); break;
        case 46: cymbal(0.7f, 0.32f, 0.5f); pan(-0.3f); break;
        case 49: cymbal(2.4f, 0.5f, 0.35f); pan(-0.5f); break;
        case 57: cymbal(2.1f, 0.5f, 0.4f); pan(0.5f); break;
        case 52: cymbal(1.2f, 0.55f, 0.7f); pan(0.6f); break;
        case 55: cymbal(0.7f, 0.45f, 0.4f); pan(0.2f); break;
        case 51: case 59: cymbal(1.3f, 0.16f, 0.7f); pan(0.45f); break;
        case 53: cymbal(1.5f, 0.12f, 1.4f); pan(0.45f); break;
        default: {  // toms, pitched by note
            const float t = (static_cast<float>(std::clamp(mNote, 41, 50)) - 41.f) / 9.f;
            const float hz = 72.f * std::exp2(t);
            sweep(hz * 2.f, hz, 0.12f);
            mTone = 1.f; mAmpDecay = decay(0.55f);
            mNoise = 0.25f; mNoiseDecay = decay(0.03f); mNoiseHp = 0.1f;
            pan(0.5f - t);
        }
    }
}

void Voice::renderDrum(float* l, float* r, int frames) {
    for (int i = 0; i < frames; ++i) {
        float src = mRng.bipolar();
        float tone = 0.f;
        if (mMetal > 0.f) {
            float m = 0.f;
            for (int k = 0; k < 6; ++k) { m += mPhase[k] < 0.5f ? 1.f : -1.f; mPhase[k] += mInc[k]; wrap(mPhase[k]); }
            src += m * 0.3f * mMetal;
        } else {
            tone = std::sin(kTwoPi * mPhase[0]) * mTone * mAmp;
            mPhase[0] += mInc[0]; wrap(mPhase[0]);
            mInc[0] = mIncFloor + (mInc[0] - mIncFloor) * mIncDecay;
        }
        mHpState += (src - mHpState) * mNoiseHp;
        const float s = (tone + (src - mHpState) * mNoise * mVelocity) * mGate;
        l[i] += s * mPanL; r[i] += s * mPanR;
        mAmp *= mAmpDecay; mNoise *= mNoiseDecay; mGate *= mGateDecay;
    }
    if (mAmp < kSilence && mNoise < kSilence) mActive = false;
}

// --- Acoustic piano: decaying, slightly inharmonic partials ------------------------

void Voice::startPiano() {
    const float key = (static_cast<float>(mNote) - 60.f) / 12.f;  // octaves from middle C
    const float ring = std::clamp(9.f * std::exp2(-key * 0.7f), 0.6f, 22.f);
    const float stiffness = 0.0003f * std::exp2(key * 1.2f);
    const float softness = 0.10f + 0.55f * (1.f - mVelocity) + 0.10f * std::max(0.f, key);
    mNumPartials = 0;
    float sum = 0.f;
    for (int n = 1; n <= kPartials; ++n) {
        const float fn = static_cast<float>(n);
        const float hz = mHz * fn * std::sqrt(1.f + stiffness * fn * fn);
        if (hz > mSampleRate * 0.42f) break;
        const float strike = 0.25f + std::fabs(std::sin(kPi * fn * 0.12f));  // hammer position
        float level = strike * std::exp(-softness * (fn - 1.f)) / std::pow(fn, 0.7f);
        const float w = kTwoPi * hz / mSampleRate, rad = decay(ring / (1.f + 0.4f * (fn - 1.f)));
        auto& p = mPartials[static_cast<size_t>(mNumPartials++)];
        p.c = 2.f * rad * std::cos(w); p.r2 = rad * rad;
        p.y1 = 0.f; p.y2 = -std::sin(w) / rad;  // resonator primed to start at a zero crossing
        const float spread = std::clamp(key * 0.12f + (n & 1 ? 0.12f : -0.12f), -0.5f, 0.5f);
        p.panL = level * (1.f - spread); p.panR = level * (1.f + spread);
        sum += level;
    }
    for (int i = 0; i < mNumPartials; ++i) { mPartials[i].panL *= 0.8f / sum; mPartials[i].panR *= 0.8f / sum; }
    mAmpDecay = decay(ring);
    mAttackInc = 1.f / (0.0015f * mSampleRate);
    mNoise = 0.05f * mVelocity; mNoiseDecay = decay(0.03f); mLp[0] = 0.f;  // hammer knock
}

void Voice::renderPiano(float* l, float* r, int frames) {
    for (int i = 0; i < frames; ++i) {
        float a = 0.f, b = 0.f;
        for (int k = 0; k < mNumPartials; ++k) {
            auto& p = mPartials[k];
            const float y = p.c * p.y1 - p.r2 * p.y2;
            p.y2 = p.y1; p.y1 = y;
            a += y * p.panL; b += y * p.panR;
        }
        mLp[0] += (mRng.bipolar() * mNoise - mLp[0]) * 0.15f;
        mAttack = std::min(1.f, mAttack + mAttackInc);
        const float g = mGate * mAttack;
        l[i] += (a * mVelocity + mLp[0]) * g; r[i] += (b * mVelocity + mLp[0]) * g;
        mNoise *= mNoiseDecay; mAmp *= mAmpDecay; mGate *= mGateDecay;
    }
    if (mAmp < kSilence) mActive = false;
}

// --- Electric piano, lead, pad ---------------------------------------------------------

void Voice::startSynth() {
    const float base = mHz / mSampleRate;
    std::fill(std::begin(mLp), std::end(mLp), 0.f);
    if (mType == Instrument::ElectricPiano) {
        mPhase[0] = mPhase[1] = 0.f;
        mInc[0] = base; mInc[1] = std::min(base * 14.f, 0.45f);
        mIndex = 1.6f * mVelocity; mIndexDecay = decay(1.8f);
        mTine = 0.25f * mVelocity; mTineDecay = decay(0.25f);
        mAmpDecay = decay(6.f);
        mAttackInc = 1.f / (0.002f * mSampleRate);
        return;
    }
    const bool pad = mType == Instrument::Pad;
    static constexpr float kCents[4] = {-7.f, 6.f, -13.f, 12.f};
    for (int i = 0; i < 4; ++i) {
        mPhase[i] = mRng.unipolar();
        mInc[i] = std::min(base * std::exp2((pad ? 1.f : 0.6f) * kCents[i] / 1200.f), 0.45f);
    }
    mAttackInc = 1.f / ((pad ? 0.35f : 0.004f) * mSampleRate);
    mCut = onePole(pad ? 1200.f : 7000.f, mSampleRate);
    mCutFloor = onePole(pad ? 1200.f : 2600.f, mSampleRate);
    mCutDecay = decay(0.8f);
}

void Voice::renderSynth(float* l, float* r, int frames) {
    if (mType == Instrument::ElectricPiano) {
        for (int i = 0; i < frames; ++i) {
            const float mod = std::sin(kTwoPi * mPhase[0]) * mIndex + std::sin(kTwoPi * mPhase[1]) * mTine;
            mAttack = std::min(1.f, mAttack + mAttackInc);
            const float s = 0.45f * std::sin(kTwoPi * mPhase[0] + mod) * mAmp * mAttack * mGate;
            l[i] += s; r[i] += s;
            mPhase[0] += mInc[0]; wrap(mPhase[0]);
            mPhase[1] += mInc[1]; wrap(mPhase[1]);
            mIndex *= mIndexDecay; mTine *= mTineDecay; mAmp *= mAmpDecay; mGate *= mGateDecay;
        }
        if (mAmp < kSilence) mActive = false;
        return;
    }
    for (int i = 0; i < frames; ++i) {
        const float a = saw(mPhase[0], mInc[0]) + saw(mPhase[1], mInc[1]) * 0.5f;
        const float b = saw(mPhase[2], mInc[2]) + saw(mPhase[1], mInc[1]) * 0.5f + saw(mPhase[3], mInc[3]) * 0.3f;
        mLp[0] += (a - mLp[0]) * mCut; mLp[1] += (mLp[0] - mLp[1]) * mCut;
        mLp[2] += (b - mLp[2]) * mCut; mLp[3] += (mLp[2] - mLp[3]) * mCut;
        mAttack = std::min(1.f, mAttack + mAttackInc);
        const float g = 0.22f * mAmp * mAttack * mGate;
        l[i] += mLp[1] * g; r[i] += mLp[3] * g;
        mCut = mCutFloor + (mCut - mCutFloor) * mCutDecay;
        mGate *= mGateDecay;
    }
}

// --- Technique ---------------------------------------------------------------------------

size_t Technique::decode(const float* in, size_t available, Technique& out) {
    constexpr size_t kHead = 6;
    if (available < kHead) return 0;
    for (size_t i = 0; i < kHead; ++i) if (!std::isfinite(in[i])) return 0;
    if (in[5] < 0.f || in[5] > static_cast<float>(kMaxPoints)) return 0;
    const auto n = static_cast<size_t>(in[5]);
    if (available < kHead + 2 * n) return 0;
    out = {};
    out.muteDepth = std::clamp(in[0], 0.f, 1.f);
    out.stroke = static_cast<uint8_t>(std::clamp(in[1], 0.f, 2.f));
    out.string = in[2] < 0.f || in[2] > 32.f ? kAnyString : static_cast<uint8_t>(in[2]);
    out.vibratoDepth = std::clamp(in[3], 0.f, 3.f);
    out.vibratoHz = std::clamp(in[4], 0.f, 12.f);
    float last = 0.f;
    for (size_t i = 0; i < n; ++i) {
        const float t = in[kHead + 2 * i], p = in[kHead + 2 * i + 1];
        if (!std::isfinite(t) || !std::isfinite(p) || t < last) return 0;  // times must not go back
        out.time[i] = last = t;
        out.pitch[i] = std::clamp(p, -36.f, 24.f);
    }
    out.points = static_cast<uint8_t>(n);
    return kHead + 2 * n;
}

}  // namespace riff
