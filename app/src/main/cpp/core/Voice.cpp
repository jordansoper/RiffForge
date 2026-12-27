#include "Voice.h"

namespace riff {
using namespace dsp;
namespace {
constexpr float kSilence = 1e-4f;  // -80 dB

float midiToHz(int note) { return 440.f * std::exp2((static_cast<float>(note) - 69.f) / 12.f); }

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

void Voice::start(Instrument type, int note, float velocity, Articulation art, const Technique& technique, float sr, uint32_t age, unsigned take) {
    mTechnique = technique; mChoked = mScrape = mMoving = false;
    mRatio = mDetune = 1.f; mClock = mGlide = mGlideStep = mPitch = mVibrato = 0.f; mPoint = mControlLeft = 0;
    mType = type; mNote = note; mAge = age; mSampleRate = sr; mVelocity = velocity;
    mHz = midiToHz(note);
    mActive = true; mReleasing = false;
    mAmp = velocity; mAmpDecay = 1.f; mAttack = 0.f; mAttackInc = 1.f;
    mGate = 1.f; mGateDecay = 1.f;
    mNoise = 0.f; mNoiseDecay = 1.f; mHpState = 0.f;
    mPanL = mPanR = 1.f;
    mBent = false; mFresh = true;
    mBendGoal = mModGoal = mBend = mMod = mModPhase = mExtra = 0.f;
    mPatched = false;
    mShape = {};
    mPack = InstrumentPack::get(type);
    if (mPack) { startRecorded(art, take); return; }
    switch (type) {
        case Instrument::Guitar: case Instrument::NylonGuitar: case Instrument::SteelGuitar: startString(false, art); break;
        case Instrument::Bass: case Instrument::UprightBass: startString(true, art); break;
        case Instrument::Drums: case Instrument::JazzKit: case Instrument::DrumMachine: case Instrument::StudioKit: startDrum(); break;
        case Instrument::Piano: case Instrument::UprightPiano: startPiano(); break;
        default: startSynth(); break;
    }
    std::copy(std::begin(mInc), std::end(mInc), mUnbent.begin());
}

void Voice::startDrum(Instrument kit, int from, int note, float velocity, const DrumTone& tone, float sr, uint32_t age, unsigned take) {
    start(kit, from, velocity, Articulation::Open, {}, sr, age, take);
    mNote = note;
    mShape = tone;
    if (!mPack) for (auto& inc : mInc) inc *= tone.step();
    if (!mPack) mIncFloor *= tone.step();
    for (auto& t : mTakes) t.step *= tone.step();
}

void Voice::startPatch(const SynthPatch* patch, const Zone* zone, int note, int from, float velocity, float sr, uint32_t age) {
    mTechnique = {}; mScrape = mChoked = false;
    mType = zone ? Instrument::Sampler : Instrument::Synth;
    mNote = note; mAge = age; mSampleRate = sr;
    mActive = mPatched = true; mReleasing = false;
    mGate = mGateDecay = 1.f;
    mPack = nullptr;
    mBent = false; mFresh = true;
    mBendGoal = mModGoal = mBend = mMod = mModPhase = mExtra = 0.f;
    mSynth.start(patch, zone, note, from, velocity, sr, mRng);
}

void Voice::moveTo(int note, float velocity, bool again, uint32_t age) {
    mNote = note; mAge = age;
    mSynth.moveTo(note, velocity, again);
}

void Voice::release() {
    if (mPatched) { if (!mReleasing) mReleasing = mSynth.release(); return; }
    if (isKit(mType) || mReleasing) return;  // drums are one-shots
    mReleasing = true;
    float t = 0.25f;
    if (isStringed(mType)) t = 0.08f;  // fretting hand lifts
    if (mType == Instrument::Pad) t = 1.4f;
    if (mType == Instrument::Strings || mType == Instrument::ChoirAah || mType == Instrument::ChoirOoh) t = 0.5f;
    if (mType == Instrument::Harpsichord) t = 0.12f;
    if (mType == Instrument::DrawbarOrgan) t = 0.05f;
    // Nobody damps these.
    if (mType == Instrument::Harp || mType == Instrument::Marimba || mType == Instrument::Glockenspiel || mType == Instrument::Pizzicato || mType >= Instrument::DanTranh) t = 3.f;
    if (mPack && isPiano(mType)) t = 0.45f;  // felt meets a real string less abruptly
    mGateDecay = std::min(mGateDecay, decay(t));
}

void Voice::choke() {
    mChoked = true;
    mReleasing = true;
    mGateDecay = std::min(mGateDecay, decay(0.004f));
}

void Voice::damp() {
    if (!mPack || !isKit(mType)) { choke(); return; }
    mReleasing = true;
    mGateDecay = std::min(mGateDecay, decay(0.12f));
}

void Voice::render(float* l, float* r, int frames) {
    if (!mActive) return;
    if (mShape && isKit(mType) && !mPatched) {
        for (int at = 0; at < frames && mActive; at += kControl) {
            const int n = std::min(frames - at, kControl);
            float a[kControl]{}, b[kControl]{};
            if (mPack) renderRecorded(a, b, n); else renderDrum(a, b, n);
            if (!mShape.mix(a, b, l + at, r + at, n) || mGate < kSilence) mActive = false;
        }
        return;
    }
    mFresh = false;
    if (mPatched) {
        for (int at = 0; at < frames; at += kControl) {
            const int n = std::min(frames - at, kControl);
            if (mBent) { followWheels(n); mBent = mBendGoal != 0.f || mModGoal != 0.f || mExtra != 0.f; }
            if (!mSynth.render(l + at, r + at, n, mExtra, mGate, mGateDecay, mRng) || mGate < kSilence) { mActive = false; return; }
        }
        return;
    }
    // Strings and recordings work out their pitch as they go; the rest are retuned a few samples at a time.
    if (mBent && !mPack && !isStringed(mType)) {
        while (mBent && mActive && frames > 0) {
            const int n = std::min(frames, kControl);
            followWheels(n);
            retune();
            if (isPiano(mType)) renderPiano(l, r, n); else renderSynth(l, r, n);
            l += n; r += n; frames -= n;
            mBent = mBendGoal != 0.f || mModGoal != 0.f || mExtra != 0.f;
        }
        if (!mActive || frames == 0) { if (mGate < kSilence) mActive = false; return; }
    }
    if (mPack) renderRecorded(l, r, frames);
    else switch (mType) {
        case Instrument::Guitar: case Instrument::NylonGuitar: case Instrument::SteelGuitar:
        case Instrument::Bass: case Instrument::UprightBass: renderString(l, r, frames); break;
        case Instrument::Drums: case Instrument::JazzKit: case Instrument::DrumMachine: case Instrument::StudioKit: renderDrum(l, r, frames); break;
        case Instrument::Piano: case Instrument::UprightPiano: renderPiano(l, r, frames); break;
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

void Voice::slur(int note, float velocity, Articulation art, const Technique& technique, uint32_t age, unsigned take) {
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

    mReleasing = mChoked = false;
    mGateDecay = 1.f;
    mGate = std::max(mGate, 0.9f);  // the finger was barely off the string
    mVelocity = std::max(mVelocity, velocity);
    if (mPack) { slurRecorded(art, take, seconds); return; }

    const bool bass = isBass(mType);
    const float t60 = bass ? 9.f : 7.f, damping = bass ? 0.22f : 0.10f;
    const float energy = art == Articulation::Slide ? 0.06f : art == Articulation::Tap ? 0.55f : 0.32f;
    for (int i = 0; i < (mDouble ? 2 : 1); ++i) {
        mStrings[i].setDamping(damping);
        mStrings[i].setDecay(t60);
        mStrings[i].strike(0.35f, 0.3f + 0.3f * velocity, energy * velocity, mRng);
    }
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

// Moves on by some samples towards where the wheels are, taking about 5 ms.
void Voice::followWheels(int frames) {
    const float n = static_cast<float>(frames), near = std::min(1.f, n / (0.005f * mSampleRate));
    const auto approach = [near](float& at, float goal) { at += (goal - at) * near; if (std::fabs(goal - at) < 1e-3f) at = goal; };
    approach(mBend, mBendGoal);
    approach(mMod, mModGoal);
    if (mMod == 0.f) mModPhase = 0.f;
    mModPhase += kModHz * n / mSampleRate;
    wrap(mModPhase);
    mExtra = mBend + kModDepth * mMod * std::sin(kTwoPi * mModPhase);
}

// Applies the wheels to oscillators and resonators that otherwise keep the pitch they started with.
void Voice::retune() {
    const float ratio = std::exp2(mExtra / 12.f);
    if (isPiano(mType) || mType == Instrument::DrawbarOrgan) {
        for (auto& p : mPartials) {
            if (p.c == 0.f && p.r2 == 0.f) continue;
            const float to = std::min(p.w * ratio, 2.9f);
            // The same loudness and phase at the new speed.
            const float across = (p.y1 * std::cos(p.now) - p.rad * p.y2) / std::sin(p.now), c = std::cos(to);
            p.y2 = (p.y1 * c - across * std::sin(to)) / p.rad;
            p.c = 2.f * p.rad * c;
            p.now = to;
        }
        return;  // an organ's rotor keeps its own time
    }
    for (size_t i = 0; i < mUnbent.size(); ++i) mInc[i] = std::min(mUnbent[i] * ratio, 0.45f);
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
    if (mBent) { followWheels(kControl); mBent = mBendGoal != 0.f || mModGoal != 0.f || mExtra != 0.f; }
    const float hz = mHz * std::exp2((mPitch + mExtra) / 12.f);
    mInc[0] = hz / mSampleRate;
    if (mScrape || mPack) return;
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
        if ((mMoving || mBent) && mControlLeft-- <= 0) { updatePitch(); mControlLeft = kControl - 1; }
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

// --- Recorded instruments ---------------------------------------------------------

void Voice::setTake(int slot, const InstrumentPack::Pick& pick, float gain, float shift) {
    auto& t = mTakes[static_cast<size_t>(slot)];
    t = {};
    t.recording = pick.recording;
    if (!pick.recording) return;
    t.root = pick.pitch;
    t.shift = shift;
    t.gain = gain * pick.recording->gain;
}

void Voice::startRecorded(Articulation art, unsigned take) {
    using Pack = InstrumentPack;
    const bool strings = isStringed(mType);
    mTakes.fill({});
    mDouble = mType == Instrument::Guitar;  // played twice, as rock guitars are; the others are one player
    mDark = false;
    mTracks = true;
    mPower = 0.f;
    std::fill(std::begin(mShade), std::end(mShade), 0.f);
    mAttack = 1.f;
    if (!strings) {
        const float level = isKit(mType) ? mVelocity : mType == Instrument::PipeOrgan ? 0.7f : std::pow(mVelocity, 1.4f);  // a pipe knows no velocity
        setTake(0, mPack->pick(Pack::Note, mNote, mVelocity, take), level * (isKit(mType) ? 1.f : isPiano(mType) ? 2.6f : 2.f), 0.f);
        if (mType == Instrument::ElectricPiano) mGateDecay = decay(16.f);  // the recordings loop before they die away
        steer(0);
        return;
    }
    mMoving = mTechnique.moves();
    mPitch = mMoving ? bendAt(0.f) : 0.f;
    float level = (mDouble ? 1.25f : 2.f) * mVelocity, shift = 0.f, tone = mVelocity;
    auto kind = Pack::Note;
    switch (art) {
        case Articulation::PalmMute: {  // the palm soaks up highs fast and leaves a low thump
            const float depth = mTechnique.muteDepth;
            mDark = true;
            mShadeCut = onePole(9000.f - 4000.f * depth, mSampleRate);
            mShadeFloor = onePole(2200.f - 1400.f * depth, mSampleRate);
            mShadeDecay = decay(0.30f - 0.15f * depth);
            mGateDecay = decay(0.95f * std::pow(0.3f, depth));
            level *= 1.5f;
            break;
        }
        case Articulation::Harmonic:  // touching the 7th fret leaves the third harmonic ringing, almost pure
            shift = 19.02f;
            mDark = true;
            mShadeCut = mShadeFloor = onePole(9.f * mHz, mSampleRate);
            level *= 2.f;
            break;
        case Articulation::Dead: kind = Pack::Dead; level *= 0.55f; break;
        case Articulation::Pinch: {
            // The thumb kills all but one high partial; players aim for a squeal around 1.5 kHz.
            float n = std::clamp(std::round(1500.f / mHz), 3.f, 8.f);
            if (n == 7.f) n = 6.f;  // the seventh sounds out of tune
            shift = 12.f * std::log2(n);
            // Some of the fretted note survives, and growls against it.
            setTake(kUnder, mPack->pick(Pack::Note, mNote, mVelocity, take + 1), 0.6f * level, 0.f);
            break;
        }
        case Articulation::Scrape:
            kind = Pack::Scrape;
            mScrape = mMoving = true;
            mPitch = bendAt(0.f);
            break;
        case Articulation::Legato: case Articulation::Slide: case Articulation::Tap:
            tone *= 0.6f; level *= art == Articulation::Tap ? 0.85f : 0.6f;  // nothing was ringing to slur from
            break;
        default: break;
    }
    // Upstrokes hit the string less hard.
    if (mTechnique.stroke == Technique::Up) { level *= 0.86f; tone *= 0.9f; }
    else if (mTechnique.stroke == Technique::Down) level *= 1.04f;
    mTracks = kind == Pack::Note;
    const int note = kind == Pack::Scrape ? 60 : static_cast<int>(std::lround(static_cast<float>(mNote) + shift));
    for (int i = 0; i < (mDouble ? 2 : 1); ++i) {
        // The second take is another recording, picked slightly late and never quite in tune.
        const auto pick = mPack->pick(kind, note, tone, take + (i ? 2u : 0u));
        setTake(i, pick, level, shift + (i ? 0.03f + 0.02f * mRng.bipolar() : 0.f));
        if (i) mTakes[1].wait = static_cast<int>((0.004f + 0.007f * mRng.unipolar()) * mSampleRate);
    }
    steer(0);
}

// The ringing recording hands over to one of the new note, joined after its pick attack.
void Voice::slurRecorded(Articulation art, unsigned take, float seconds) {
    const bool slide = art == Articulation::Slide;
    const float now = std::sqrt(mPower), floor = (slide ? 0.10f : 0.25f) * mVelocity;
    mTracks = true;
    mTakes[kUnder].envInc = -1.f / (0.02f * mSampleRate);
    for (int i = 0; i < (mDouble ? 2 : 1); ++i) {
        auto& old = mTakes[static_cast<size_t>(i + 2)];
        old = mTakes[static_cast<size_t>(i)];
        const float fade = (slide ? std::max(0.012f, 0.7f * seconds) : 0.008f) * mSampleRate;
        old.envInc = -1.f / fade;
        old.shift = old.shift > 1.f ? 0.f : old.shift;  // a harmonic turns into the plain string
        const auto pick = mPack->pick(InstrumentPack::Note, mNote, 0.8f * mVelocity, take + (i ? 2u : 0u));
        if (!pick.recording) continue;
        const float match = std::max(now, floor * 0.1f) / std::max(1e-5f, pick.recording->settled);
        setTake(i, pick, std::clamp(match, 0.05f, 2.f * mVelocity), i ? 0.03f + 0.02f * mRng.bipolar() : 0.f);
        auto& t = mTakes[static_cast<size_t>(i)];
        t.pos = Recording::kSettled * pick.recording->rate;
        t.env = 0.f;
        t.envInc = 1.f / fade;
    }
    if (mDark) mShadeFloor = 1.f;  // the palm or the finger is off
    mShadeCut = 1.f;
    mDark = false;
    steer(0);
}

// Aims every take at the voice's pitch, reaching it in `frames`; at once if that is 0.
void Voice::steer(int frames) {
    for (auto& t : mTakes) {
        if (!t.recording) continue;
        const float semitones = mTracks ? static_cast<float>(mNote) + mPitch + mExtra + t.shift - t.root : mScrape ? mPitch : 0.f;
        const float step = std::exp2(semitones / 12.f) * static_cast<float>(t.recording->rate) / mSampleRate;
        if (isKit(mType)) t.step = std::exp2((static_cast<float>(mNote) - t.root) / 12.f) * static_cast<float>(t.recording->rate) / mSampleRate;
        else if (frames == 0) t.step = step;
        t.stepInc = frames ? (step - t.step) / static_cast<float>(frames) : 0.f;
    }
}

// Adds a take to the buffers. Returns false once it has nothing more to play.
template <int Channels>
bool Voice::readTake(Take& t, float* l, float* r, int n) {
    const auto& rec = *t.recording;
    const int16_t* pcm = rec.pcm.data();
    int i = 0;
    if (t.wait > 0) { i = std::min(n, t.wait); t.wait -= i; }
    for (; i < n; ++i) {
        const auto k = static_cast<int64_t>(t.pos);
        if (k >= rec.frames) return false;
        const auto f = static_cast<float>(t.pos - static_cast<double>(k));
        const int16_t* p = pcm + k * Channels;
        const auto at = [&](int c) {  // four-point Hermite
            const float a = k > 0 ? p[c - Channels] : 0.f, b = p[c], d = p[c + Channels], e = p[c + 2 * Channels];
            const float c1 = 0.5f * (d - a), c2 = a - 2.5f * b + 2.f * d - 0.5f * e, c3 = 0.5f * (e - a) + 1.5f * (b - d);
            return ((c3 * f + c2) * f + c1) * f + b;
        };
        const float g = t.gain * t.env;
        const float x = at(0) * g;
        l[i] += x;
        r[i] += Channels == 2 ? at(Channels - 1) * g : x;
        t.pos += t.step;
        t.step += t.stepInc;
        if (rec.loopEnd && t.pos >= static_cast<double>(rec.loopEnd)) t.pos -= static_cast<double>(rec.loopEnd - rec.loopStart);
        t.env += t.envInc;
        if (t.env >= 1.f) { t.env = 1.f; t.envInc = 0.f; }
        if (t.env <= 0.f && t.envInc < 0.f) return false;
    }
    return true;
}

void Voice::renderRecorded(float* l, float* r, int frames) {
    const float follow = 1.f - std::exp(-1.f / (0.02f * mSampleRate));
    for (int from = 0; from < frames;) {
        int n = std::min(frames - from, kControl);
        if (mMoving || mBent) {
            if (mControlLeft <= 0) { updatePitch(); steer(mMoving || mBent ? kControl : 0); mControlLeft = kControl; }
            n = std::min(n, mControlLeft);
            mControlLeft -= n;
        }
        // Pinches and slurs overlap takes; a double-tracked pair stays on its own sides.
        float a[kControl]{}, b[kControl]{}, unused[kControl];
        bool sounding = false;
        for (int i = 0; i < kTakes; ++i) {
            auto& t = mTakes[static_cast<size_t>(i)];
            if (!t.recording) continue;
            float *left = a, *right = b;
            if (mDouble && i < kUnder) (i & 1 ? left : right) = unused;
            if (left == unused || right == unused) std::fill_n(unused, n, 0.f);
            const bool more = t.recording->channels == 2 ? readTake<2>(t, left, right, n) : readTake<1>(t, left, right, n);
            if (more) sounding = true; else t.recording = nullptr;
        }
        for (int i = 0; i < n; ++i) {
            if (mDark) {
                mShade[0] += (a[i] - mShade[0]) * mShadeCut; mShade[1] += (mShade[0] - mShade[1]) * mShadeCut;
                mShade[2] += (b[i] - mShade[2]) * mShadeCut; mShade[3] += (mShade[2] - mShade[3]) * mShadeCut;
                a[i] = mShade[1]; b[i] = mShade[3];
                mShadeCut = mShadeFloor + (mShadeCut - mShadeFloor) * mShadeDecay;
            }
            mPower += (a[i] * a[i] - mPower) * follow;
            l[from + i] += a[i] * mGate; r[from + i] += b[i] * mGate;
            mGate *= mGateDecay;
        }
        if (!sounding) { mActive = false; return; }
        from += n;
    }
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
        p.w = p.now = w; p.rad = rad;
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
    if (mType == Instrument::DrawbarOrgan) {  // tone wheels: nine sines, and the click of the key
        static constexpr float kFeet[kPartials] = {0.5f, 1.5f, 1.f, 2.f, 3.f, 4.f, 6.f, 8.f};
        static constexpr float kDrawn[kPartials] = {0.8f, 0.55f, 1.f, 0.6f, 0.3f, 0.35f, 0.12f, 0.15f};
        for (int i = 0; i < kPartials; ++i) {
            const float w = kTwoPi * base * kFeet[i];
            auto& p = mPartials[i];
            p = {};
            if (kFeet[i] == 0.f || w > 2.8f) continue;
            const float at = kTwoPi * mRng.unipolar();
            p.c = 2.f * std::cos(w); p.r2 = 1.f;
            p.w = p.now = w;
            p.y1 = kDrawn[i] * std::sin(at); p.y2 = kDrawn[i] * std::sin(at - w);
        }
        mAmp = 0.8f;
        mAttackInc = 1.f / (0.004f * mSampleRate);
        mPhase[0] = mRng.unipolar(); mInc[0] = 6.4f / mSampleRate;
        return;
    }
    const bool pad = mType == Instrument::Pad;
    if (mType == Instrument::SynthBass || mType == Instrument::Pluck) {
        // Two saws, close enough to beat slowly, through a filter that snaps shut.
        const bool low = mType == Instrument::SynthBass;
        for (int i = 0; i < 4; ++i) {
            mPhase[i] = low ? 0.f : mRng.unipolar();
            mInc[i] = std::min(base * std::exp2((i % 2 ? 4.f : -4.f) / 1200.f) * (low && i >= 2 ? 0.5f : 1.f), 0.45f);
        }
        mAttackInc = 1.f / (0.002f * mSampleRate);
        mCut = onePole(std::min((low ? 900.f : 2500.f) + (low ? 3500.f : 9000.f) * mVelocity, 0.4f * mSampleRate), mSampleRate);
        mCutFloor = onePole(low ? 320.f : 500.f, mSampleRate);
        mCutDecay = decay(low ? 0.45f : 0.35f);
        if (!low) mGateDecay = decay(1.6f);
        mAmp *= low ? 1.9f : 1.6f;
        return;
    }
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
    if (mType == Instrument::DrawbarOrgan) {
        for (int i = 0; i < frames; ++i) {
            float s = 0.f;
            for (int k = 0; k < 8; ++k) {
                auto& p = mPartials[k];
                const float y = p.c * p.y1 - p.r2 * p.y2;
                p.y2 = p.y1; p.y1 = y; s += y;
            }
            mAttack = std::min(1.f, mAttack + mAttackInc);
            s *= 0.055f * mAmp * mAttack * mGate;
            const float turn = 0.25f * std::sin(kTwoPi * mPhase[0]);  // the rotor sweeping past
            mPhase[0] += mInc[0]; wrap(mPhase[0]);
            l[i] += s * (1.f + turn); r[i] += s * (1.f - turn);
            mGate *= mGateDecay;
        }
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
