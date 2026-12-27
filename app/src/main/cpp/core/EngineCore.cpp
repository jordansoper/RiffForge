#include "EngineCore.h"
#include "Wavetables.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <new>
#include <thread>
#include <utility>

namespace riff {
namespace {
constexpr auto kRelaxed = std::memory_order_relaxed;
bool validTrack(int t) { return t >= 0 && t < kMaxTracks; }
bool validChannel(int c) { return c >= 0 && c < kChannels; }

// Transparent below 0.7, then bends smoothly into a hard ceiling of 1.0.
float softClip(float x) {
    const float a = std::fabs(x);
    if (a <= 0.7f) return x;
    return std::copysign(0.7f + 0.3f * std::tanh((a - 0.7f) / 0.3f), x);
}
void raisePeak(std::atomic<float>& slot, float v) {  // losing a race costs one meter frame
    if (v > slot.load(kRelaxed)) slot.store(v, kRelaxed);
}
}  // namespace

EngineCore::EngineCore() : mStringMemory(static_cast<float*>(std::calloc(static_cast<size_t>(kMaxTracks * kVoicesPerTrack * Voice::kLineFloats), sizeof(float)))),
                           mSong(new Arrangement) {
    if (!mStringMemory) throw std::bad_alloc();
    float* memory = mStringMemory.get();
    uint32_t seed = 0x9E3779B9u;
    for (int t = 0; t < kMaxTracks; ++t) {
        for (auto& v : mVoices[t]) {
            v.attach(memory);
            v.seed(seed *= 0x01000193u);
            memory += Voice::kLineFloats;
        }
    }
    for (int t = 0; t < kChannels; ++t) {
        for (int f = 0; f < kNumFx; ++f)
            for (int p = 0; p < kFxParams; ++p) mParams[t].fx[f][p].store(kFxRanges[f][p].def, kRelaxed);
    }
    Wavetable::prepare();
    for (auto& p : mParams) for (int k = 0; k < SynthParam::Count; ++k) p.synth[k].store(kSynthRanges[k].def, kRelaxed);
    mLastKey.fill(-1);
    prepare(48000.0);
}

EngineCore::~EngineCore() {
    delete mIncoming.load();
    delete mSong;
    Arrangement* s;
    while (mRetired.pop(s)) delete s;
    for (auto& c : mChannels) for (auto* u : c.neural) delete u;
    for (auto& p : mParams) for (auto& u : p.neural) delete u.load();
    reclaim();
}

void EngineCore::prepare(double sampleRate) {
    std::lock_guard racks(mRackLock);
    mSampleRate = static_cast<float>(sampleRate);
    mTransport.setSampleRate(sampleRate);
    mGainSmooth = 1.f - std::exp(-1.f / (0.005f * mSampleRate));
    mClickEnv = 0.f;
    mNumHeld = 0;
    for (auto& t : mVoices) for (auto& v : t) v.kill();
    mPlayers.fill({});
    mRendered = 0;
    for (auto& t : mChannels) {
        for (auto* u : t.neural) if (u) u->prepare(sampleRate);
        if (auto* r = t.fx.get()) r->prepare(mSampleRate);
        t.idleFrames = 1 << 30;
        t.late.prepare(mSampleRate);
        if (auto* d = t.dry.load()) d->prepare(mSampleRate);
        t.near = t.far = t.first = {};
    }
    for (auto& k : mKeysLate) k.prepare(mSampleRate);
    mClickLate.prepare(mSampleRate);
    mClickTap = {};
    // No stream is running, so this thread may act as the consumer. Transport events
    // are honoured; notes queued for the old stream are dropped.
    Event e;
    while (mEvents.pop(e))
        if (e.type != Event::Type::NoteOn && e.type != Event::Type::NoteOff) handle(e);
}

// --- Control side -----------------------------------------------------------

void EngineCore::setArrangement(Arrangement next) {
    next.tidy();
    delete mIncoming.exchange(new Arrangement(std::move(next)), std::memory_order_acq_rel);
    Arrangement* old;
    while (mRetired.pop(old)) delete old;
}

void EngineCore::setNeural(int t, NeuralUnit::Kind kind, std::unique_ptr<NeuralUnit> unit) {
    if (!validChannel(t) || !unit) return;
    if (!mChannels[t].fx.get()) makeRack(t);
    delete mParams[t].neural[kind].exchange(unit.release(), std::memory_order_acq_rel);
    reclaim();
}
void EngineCore::afterRender() const {
    const uint32_t now = mRenders.load();
    if (now & 1) while (mRenders.load() == now) std::this_thread::sleep_for(std::chrono::microseconds(200));
}
void EngineCore::reclaim() {
    NeuralUnit* u;
    while (mRetiredNeural.pop(u)) delete u;
}

void EngineCore::setBpm(double bpm) noexcept {
    if (std::isfinite(bpm)) mBpm.store(std::clamp(bpm, 20.0, 400.0), kRelaxed);
}
void EngineCore::setRate(double rate) noexcept {
    if (std::isfinite(rate)) mRate.store(std::clamp(rate, 0.1, 10.0), kRelaxed);
}
void EngineCore::setTimeSignature(int num, int den) noexcept {
    // MIDI can only express power-of-two denominators.
    if (num < 1 || num > 32 || den < 1 || den > 32 || (den & (den - 1)) != 0) return;
    mTimeSig.store((static_cast<uint32_t>(num) << 8) | static_cast<uint32_t>(den), kRelaxed);
}
void EngineCore::setLoop(bool on, double start, double end) noexcept {
    mLoopStart.store(start, kRelaxed);
    mLoopEnd.store(end, kRelaxed);
    mLoop.store(on && start >= 0.0 && end - start >= 0.25, kRelaxed);
}
void EngineCore::setMasterGain(float g) noexcept {
    if (std::isfinite(g)) mMasterGain.store(std::clamp(g, 0.f, 2.f), kRelaxed);
}
void EngineCore::setInstrument(int t, int i) noexcept {
    if (validTrack(t) && i >= 0 && i < static_cast<int>(Instrument::Count)) mParams[t].instrument.store(static_cast<uint8_t>(i), kRelaxed);
}
void EngineCore::setTrackMix(int t, float gain, float pan, bool mute, bool solo) noexcept {
    if (!validChannel(t) || !std::isfinite(gain) || !std::isfinite(pan)) return;
    mParams[t].gain.store(std::clamp(gain, 0.f, 2.f), kRelaxed);
    mParams[t].pan.store(std::clamp(pan, -1.f, 1.f), kRelaxed);
    mParams[t].mute.store(mute, kRelaxed);
    mParams[t].solo.store(solo, kRelaxed);
}
void EngineCore::makeRack(int t) {
    std::lock_guard lock(mRackLock);
    if (mChannels[t].fx.get()) return;
    auto r = std::make_unique<FxRack>();
    r->prepare(mSampleRate);
    r->setGuests(&mParams[t].guests);
    mChannels[t].fx.made.store(r.release(), std::memory_order_release);
}
void EngineCore::setFxChain(int t, uint64_t chain) noexcept {
    if (!validChannel(t)) return;
    if (chain && !mChannels[t].fx.get()) makeRack(t);
    mParams[t].chain.store(chain, std::memory_order_release);
}
Guest* EngineCore::setGuest(int t, int slot, Guest* guest) {
    if (!validChannel(t) || slot < 0 || slot >= Guest::kSlots) return guest;
    if (guest && !mChannels[t].fx.get()) makeRack(t);
    auto* old = mParams[t].guests[static_cast<size_t>(slot)].exchange(guest, std::memory_order_acq_rel);
    afterRender();
    return old;
}
void EngineCore::setFxParam(int t, int fx, int p, float v) noexcept {
    if (!validChannel(t) || fx < 0 || fx >= kNumFx || p < 0 || p >= kFxParams || !std::isfinite(v)) return;
    mParams[t].fx[fx][p].store(std::clamp(v, kFxRanges[fx][p].min, kFxRanges[fx][p].max), kRelaxed);
}

void EngineCore::setSynthParam(int t, int p, float v) noexcept {
    if (validTrack(t) && p >= 0 && p < SynthParam::Count && std::isfinite(v)) mParams[t].synth[p].store(std::clamp(v, kSynthRanges[p].min, kSynthRanges[p].max), kRelaxed);
}

void EngineCore::setDrum(int t, int note, const DrumSetting* s) noexcept {
    if (!validTrack(t) || note < 0 || note > 127) return;
    auto& d = mParams[t].drums[note];
    if (s) {
        d.mute.store(s->mute, kRelaxed);
        d.kit.store(static_cast<int16_t>(s->kit), kRelaxed);
        d.note.store(static_cast<int16_t>(s->note), kRelaxed);
        for (size_t i = 0; i < s->v.size(); ++i) d.v[i].store(std::isfinite(s->v[i]) ? std::clamp(s->v[i], kDrumRanges[i].min, kDrumRanges[i].max) : kDrumRanges[i].def, kRelaxed);
    }
    d.set.store(s != nullptr, std::memory_order_release);
}
DrumSetting EngineCore::Drum::load() const noexcept {
    DrumSetting s;
    s.mute = mute.load(kRelaxed);
    const int k = kit.load(kRelaxed), n = note.load(kRelaxed);
    if (k >= 0 && k < static_cast<int>(Instrument::Count) && isKit(static_cast<Instrument>(k))) s.kit = static_cast<Instrument>(k);
    if (n >= 0 && n <= 127) s.note = n;
    for (size_t i = 0; i < v.size(); ++i) s.v[i] = v[i].load(kRelaxed);
    return s;
}

void EngineCore::setWheel(int t, int wheel, float v) noexcept {
    if (!validTrack(t) || wheel < 0 || wheel >= kWheels || !std::isfinite(v)) return;
    mParams[t].wheels[wheel].store(v, kRelaxed);
    mParams[t].wheelMoves[wheel].fetch_add(1, std::memory_order_release);
}

void EngineCore::setArp(int t, uint32_t packed) noexcept { if (validTrack(t)) mParams[t].arp.store(packed, kRelaxed); }
void EngineCore::setClick(float level, int sound, int division, bool accent) noexcept {
    if (std::isfinite(level)) mClickLevel.store(std::clamp(level, 0.f, 4.f), kRelaxed);
    if (sound >= 0 && sound < static_cast<int>(ClickSound::Count)) mClickSound.store(sound, kRelaxed);
    mClickDivision.store(std::clamp(division, 1, 8), kRelaxed);
    mClickAccent.store(accent, kRelaxed);
}
float EngineCore::reduction(int c, int fx) const noexcept { return validChannel(c) && fx >= 0 && fx < kNumFx && mChannels[c].fx.get() ? mChannels[c].fx.get()->reduction(static_cast<FxType>(fx)) : 0.f; }
float EngineCore::reading(int c, int fx, int i) const noexcept { return validChannel(c) && fx >= 0 && fx < kNumFx && mChannels[c].fx.get() ? mChannels[c].fx.get()->reading(static_cast<FxType>(fx), i) : 0.f; }

void EngineCore::setRouting(int t, int bus, const std::array<float, kBuses>& sends) noexcept {
    if (!validTrack(t)) return;
    mParams[t].bus.store(bus >= 0 && bus < kBuses ? bus : -1, kRelaxed);
    if (!mChannels[t].dry.load(kRelaxed) && std::any_of(sends.begin(), sends.end(), [](float s) { return s < 0.f; })) {
        std::lock_guard lock(mRackLock);
        if (!mChannels[t].dry.load(kRelaxed)) {
            auto l = std::make_unique<Late>();
            l->prepare(mSampleRate);
            mChannels[t].dry.store(l.release(), std::memory_order_release);
        }
    }
    for (int b = 0; b < kBuses; ++b) mParams[t].sends[b].store(std::isfinite(sends[b]) ? std::clamp(sends[b], -2.f, 2.f) : 0.f, kRelaxed);
}

// --- Notes --------------------------------------------------------------------

void EngineCore::noteOn(int t, int note, float velocity, Articulation art, const Technique& technique) noexcept {
    auto& voices = mVoices[t];
    const auto type = static_cast<Instrument>(mParams[t].instrument.load(kRelaxed));
    tell(t, GuestNote::On, note, velocity);
    if (isPatched(type)) { playPatch(type, t, note, velocity); return; }
    if (!hasVoices(type)) return;
    DrumSetting drum;
    DrumTone tone;
    if (isKit(type)) {
        if (const auto& d = mParams[t].drums[note]; d.set.load(std::memory_order_acquire)) { drum = d.load(); if (!drum.mute) tone = DrumTone(drum, mSampleRate); }
        if (drum.mute || playSample(t, note, velocity, tone)) return;
    }
    const bool closedHat = isKit(type) && (note == 42 || note == 44);

    const int string = isStringed(type) ? technique.string : kAnyString;

    if (isStringed(type) && (art == Articulation::Legato || art == Articulation::Slide || art == Articulation::Tap)) {
        Voice* ringing = nullptr;  // the latest note, on this string if we know which
        for (auto& v : voices)
            if (v.canSlur() && v.string() == string && (!ringing || v.age() > ringing->age())) ringing = &v;
        if (ringing) { ringing->slur(note, velocity, art, technique, mAge++, mTakes[t][note]++); return; }
    }

    for (auto& v : voices) {
        if (!v.active()) continue;
        // Restriking a string (or closing the hat) damps what was ringing.
        const bool same = string == kAnyString || v.string() == kAnyString ? v.note() == note : v.string() == string;
        if (same || (closedHat && v.note() == 46)) v.damp();
    }
    if (tone) freeVoice(t).startDrum(drum.kit == Instrument::Count ? type : drum.kit, drum.note < 0 ? note : drum.note, note, velocity, tone, mSampleRate, mAge++, mTakes[t][note]++);
    else freeVoice(t).start(type, note, velocity, art, technique, mSampleRate, mAge++, mTakes[t][note]++);
    mChannels[t].idleFrames = 0;
}

Voice& EngineCore::freeVoice(int t) noexcept {
    auto& voices = mVoices[t];
    Voice* best = &voices[0];
    for (auto& v : voices) {
        if (!v.active()) return v;
        // Steal one that is on its way out, or else the oldest.
        if (v.releasing() != best->releasing() ? v.releasing() : v.age() < best->age()) best = &v;
    }
    return *best;
}

void EngineCore::playPatch(Instrument type, int t, int note, float velocity) noexcept {
    const auto& patch = mPatches[t];
    auto& keys = mPressed[t];
    const int mode = patch.choice(SynthParam::Mode);
    std::array<const Zone*, 4> zones{};
    int count = 0;
    if (type == Instrument::Sampler) {
        for (const auto& z : mSong->zones) if (count < 4 && z.track == t && z.plays(note, velocity)) zones[count++] = &z;
        if (!count) return;
        if (patch[SynthParam::Turns] > 0.5f) { zones[0] = zones[mTakes[t][note]++ % count]; count = 1; }
    }
    keys.lift(note);
    keys.press(note);
    mChannels[t].idleFrames = 0;
    const int last = std::exchange(mLastKey[t], note);
    for (auto& v : mVoices[t]) {
        if (!v.active() || v.choked()) continue;
        if (mode == SynthPatch::Poly) { if (v.note() == note) v.choke(); continue; }
        if (type == Instrument::Synth && !v.releasing() && v.playsOscillators()) { v.moveTo(note, velocity, mode == SynthPatch::Mono, mAge++); return; }
        v.choke();
    }
    const int from = last >= 0 && mode != SynthPatch::Legato ? last : note;
    for (int i = 0; i < (type == Instrument::Sampler ? count : 1); ++i)
        freeVoice(t).startPatch(&patch, zones[i], note, from, velocity, mSampleRate, mAge++);
}

void EngineCore::noteOff(int t, int note, int string) noexcept {
    tell(t, GuestNote::Off, note, 0.5f);
    auto& keys = mPressed[t];
    keys.lift(note);
    // One note at a time: the key before it, if still down, has its turn again.
    if (keys.count && mPatches[t].choice(SynthParam::Mode) != SynthPatch::Poly)
        for (auto& v : mVoices[t])
            if (v.active() && !v.choked() && !v.releasing() && v.note() == note && v.playsOscillators()) {
                mLastKey[t] = keys.notes[keys.count - 1];
                v.moveTo(mLastKey[t], 0.f, false, mAge++);
                return;
            }
    for (auto& v : mVoices[t])
        if (v.active() && v.note() == note && (string == kAnyString || v.string() == string)) v.release();
}

void EngineCore::tell(int t, GuestNote::Kind kind, int key, float value) noexcept {
    auto& h = mHosting[t];
    if (!h.any) return;
    if (kind == GuestNote::On) h.keys.set(static_cast<size_t>(key & 127));
    else if (kind == GuestNote::Off) { if (!h.keys[static_cast<size_t>(key & 127)]) return; h.keys.reset(static_cast<size_t>(key & 127)); }
    else if (kind == GuestNote::Hush) h.keys.reset();
    h.notes.add(mFrame, kind, key, value);
}

void EngineCore::chokeAll() noexcept {
    for (int t = 0; t < kMaxTracks; ++t) tell(t, GuestNote::Hush, 0, 0.f);
    for (auto& t : mVoices)
        for (auto& v : t)
            if (v.active()) v.choke();
    for (auto& p : mPlayers) p.fade(mSampleRate * 0.004f);
    for (auto& k : mPressed) k.count = 0;
    for (auto& k : mByHand) k.reset();
    mLastKey.fill(-1);
    mNumHeld = 0;
    for (auto& a : mArps) a.ringing = 0;
}

// --- Arpeggiator --------------------------------------------------------------------

void EngineCore::arpPlay(int t, const Arp::Key& key, int octave, double end) noexcept {
    auto& a = mArps[t];
    const int note = key.note + 12 * octave > 127 ? key.note : key.note + 12 * octave;
    Technique technique = key.technique;
    if (octave) technique.string = kAnyString;
    noteOn(t, note, key.velocity, key.articulation, technique);
    if (a.ringing < static_cast<int>(a.ring.size())) a.ring[a.ringing++] = {static_cast<uint8_t>(note), end};
}

void EngineCore::arpOn(int t, const Event& e) noexcept {
    auto& a = mArps[t];
    const Arp::Key key{e.note, e.velocity, e.articulation, e.technique};
    for (int i = 0; i < a.count; ++i) if (a.keys[i].note == e.note) { a.keys[i] = key; return; }
    if (a.count == static_cast<int>(a.keys.size())) return;
    a.keys[a.count++] = key;
    if (a.count == 1) {
        a.step = 0;
        if (!mTransport.playing()) { hushArp(t); a.clock = 0.0; a.tick = 0; return; }
        // Just behind a step counts as on it, and otherwise the next one is waited for.
        const double now = mTransport.position();
        a.tick = a.set.next(now);
        if (now - a.set.at(a.tick - 1) <= a.set.step * 0.25) --a.tick;
    } else if (a.set.order == ArpSetting::Chord && a.step > 0 && arpBeat(t) - a.fired <= a.set.step * 0.25) {
        arpPlay(t, key, a.octave, a.end);  // fingers never land together
    }
}

bool EngineCore::arpOff(int t, int note) noexcept {
    auto& a = mArps[t];
    for (int i = 0; i < a.count; ++i) if (a.keys[i].note == note) {
        std::move(a.keys.begin() + i + 1, a.keys.begin() + a.count, a.keys.begin() + i);
        --a.count;
        return true;
    }
    return false;
}

void EngineCore::hushArp(int t) noexcept {
    auto& a = mArps[t];
    for (int i = 0; i < a.ringing; ++i) noteOff(t, a.ring[i].note);
    a.ringing = 0;
}

// The song has jumped: whatever is held goes on from there.
void EngineCore::realignArps() noexcept {
    for (int t = 0; t < kMaxTracks; ++t) {
        hushArp(t);
        mArps[t].tick = mArps[t].set.next(arpBeat(t));
        mArps[t].fired = -1e18;
    }
}

// Plays the steps due on this frame, and returns how many frames may pass before the next.
int EngineCore::runArps(int maxFrames) noexcept {
    double next = maxFrames;
    for (int t = 0; t < kMaxTracks; ++t) {
        auto& a = mArps[t];
        const uint32_t packed = mParams[t].arp.load(kRelaxed);
        if (packed != a.packed) {
            a.packed = packed;
            a.set = ArpSetting::decode(packed);
            hushArp(t);
            if (!a.set.on) a.count = 0;
            a.tick = a.set.next(arpBeat(t));
        }
        if (!a.count && !a.ringing) continue;
        const double now = arpBeat(t), inc = mTransport.increment();
        const auto due = [&](double beat) {
            const double f = std::ceil((beat - now) / inc - 1e-4);
            if (f <= 0.0) return true;
            next = std::min(next, f);
            return false;
        };
        const auto end = [&] {
            for (int i = 0; i < a.ringing;) {
                if (due(a.ring[i].end)) { noteOff(t, a.ring[i].note); a.ring[i] = a.ring[--a.ringing]; } else ++i;
            }
        };
        end();
        if (a.count && due(a.set.at(a.tick))) {
            hushArp(t);
            const double at = a.set.at(a.tick), length = a.set.at(a.tick + 1) - at;
            a.fired = now;
            a.end = std::max(at + a.set.gate * length, now + 0.05 * length);
            if (a.set.order == ArpSetting::Chord) {
                a.octave = static_cast<int>(a.step % a.set.octaves);
                for (int i = 0; i < a.count; ++i) arpPlay(t, a.keys[i], a.octave, a.end);
            } else {
                const int k = a.set.pick(a.count * a.set.octaves, a.step, a.tick);
                int which = k % a.count;
                if (a.set.order != ArpSetting::AsPlayed)  // the key with that many below it
                    for (int i = 0; i < a.count; ++i) {
                        int below = 0;
                        for (int j = 0; j < a.count; ++j) below += a.keys[j].note < a.keys[i].note;
                        if (below == k % a.count) { which = i; break; }
                    }
                arpPlay(t, a.keys[which], k / a.count, a.end);
            }
            ++a.step; ++a.tick;
            due(a.set.at(a.tick));
            end();
        }
    }
    const int n = std::max(1, static_cast<int>(next));
    if (!mTransport.playing()) for (auto& a : mArps) if (a.count || a.ringing) a.clock += n * mTransport.increment();
    return n;
}

// --- Transport and sequencer -----------------------------------------------------

// Moves the playhead. Notes before `firstNote` are skipped, which keeps count-ins silent.
void EngineCore::locate(double position, double firstNote) noexcept {
    const double from = firstNote - 1e-9;
    const auto first = [&](const auto& list, const auto& before) { return static_cast<size_t>(std::partition_point(list.begin(), list.end(), before) - list.begin()); };
    mCursor = first(mSong->notes, [&](const SeqNote& n) { return n.start < from; });
    mClipCursor = first(mSong->clips, [&](const Clip& c) { return c.start < from; });
    mTempoCursor = first(mSong->tempos, [&](const TempoChange& t) { return t.at <= firstNote + 1e-9; });
    mMeterCursor = first(mSong->meters, [&](const MeterChange& m) { return m.at <= firstNote + 1e-9; });
    mTransport.setBpm(tempo());
    mTransport.seek(position);
    refreshMeter();
    mNextClick = static_cast<int64_t>(std::ceil((position - mMeterStart) / mClickBeat - 1e-6));
    mLoopArmed = false;
    mResumeAt = firstNote;
    mResume = true;
}

double EngineCore::tempo() const noexcept { return (mTempoCursor ? mSong->tempos[mTempoCursor - 1].bpm : mBpm.load(kRelaxed)) * mRate.load(kRelaxed); }

// Follows the time signature in force. `exactly`: it changed on this very frame.
void EngineCore::refreshMeter(bool exactly) noexcept {
    const uint32_t sig = mTimeSig.load(kRelaxed);
    const MeterChange now = mMeterCursor ? mSong->meters[mMeterCursor - 1] : MeterChange{0.0, static_cast<int>(sig >> 8), static_cast<int>(sig & 0xFF)};
    const int division = mClickDivision.load(kRelaxed);
    const double beat = 4.0 / now.den / division;
    if (beat == mClickBeat && now.num * division == mClicksPerBar && now.at == mMeterStart) return;
    mClickBeat = beat;
    mClicksPerBar = now.num * division;
    mClicksPerBeat = division;
    mMeterStart = now.at;
    mNextClick = exactly ? 0 : static_cast<int64_t>(std::ceil((mTransport.position() - now.at) / beat - 1e-6));
}

// --- Samples ----------------------------------------------------------------------

EngineCore::Player& EngineCore::freePlayer() noexcept {
    Player* best = &mPlayers[0];
    const auto rank = [](const Player& p) { return !p.sample ? 0 : p.slope < 0.f ? 1 : p.clip < 0 ? 2 : 3; };
    for (auto& p : mPlayers) if (rank(p) < rank(*best)) best = &p;
    return *best;
}

// A drum swapped for a sample. False if the kit's own is to play.
bool EngineCore::playSample(int t, int note, float velocity, const DrumTone& tone) noexcept {
    const Zone* zone = nullptr;
    for (const auto& z : mSong->zones) if (z.track == t && z.note == note) zone = &z;
    const bool closedHat = note == 42 || note == 44;
    for (auto& p : mPlayers)
        if (p.sample && p.clip < 0 && p.track == t && (p.note == note || (closedHat && p.note == 46))) p.fade(mSampleRate * 0.01f);
    if (!zone) return false;
    for (auto& v : mVoices[t]) if (v.active() && closedHat && v.note() == 46) v.choke();
    auto& p = freePlayer();
    p = {zone->sample.get(), -1, t, note, 0.0, zone->sample->rate / mSampleRate * tone.step(), velocity * velocity, 1.f, 0.f};
    p.tone = tone;
    mChannels[t].idleFrames = 0;
    return true;
}

void EngineCore::startClip(const Clip& c, double at) noexcept {
    const double begin = c.offset + (at > c.start ? mSong->seconds(c.start, at, mBpm.load(kRelaxed)) : 0.0);
    // Joining part-way through needs a short fade, or it clicks. A true start keeps its attack.
    const bool whole = begin == 0.0;
    freePlayer() = {c.sample.get(), c.id, c.track, 0, begin * c.sample->rate, c.sample->rate / mSampleRate, c.gain, whole ? 1.f : 0.f, whole ? 0.f : 1.f / (mSampleRate * 0.004f),
                     c.offset * c.sample->rate, c.end, c.in, c.out, c.levels.empty() ? nullptr : &c.levels};
}

void EngineCore::renderPlayers(int from, int n) noexcept {
    for (auto& p : mPlayers) {
        if (!p.sample) continue;
        auto& ch = mChannels[p.track];
        ch.idleFrames = 0;
        const int64_t frames = p.sample->frames();
        // The part at hand: all of a sample in memory, or one block of a file.
        const Stream* const stream = p.sample->stream.get();
        const float *l = stream ? nullptr : p.sample->channel(0).data(), *r = stream ? nullptr : p.sample->channel(1).data();
        int64_t first = 0, last = stream ? 0 : frames;
        const auto at = [&](int64_t k) {
            if (k >= first && k < last) return;
            first = k >> Stream::kShift << Stream::kShift; last = first + Stream::kBlock;
            l = stream->block(k >> Stream::kShift);
            r = l && stream->file.channels() == 2 ? l + Stream::kBlock : l;
        };
        const double rate = p.sample->rate, now = (p.pos - p.start) / rate, then = now + n * p.step / rate;
        const bool fading = p.clip >= 0 && ((p.in.length > 0 && now < p.in.end()) || (p.out.length > 0 && then > p.out.at));
        // Worked out every few frames, with a straight line between.
        constexpr int kLevelStep = 16;
        float level = p.levels ? Level::gain(*p.levels, now) : 1.f, levelBy = 0.f;
        // A drum that was set goes by way of its shaping.
        std::array<float, kMaxBlock> dryL, dryR;
        const bool toned = static_cast<bool>(p.tone);
        if (toned) { std::fill_n(dryL.begin(), n, 0.f); std::fill_n(dryR.begin(), n, 0.f); }
        float* const outL = toned ? dryL.data() : &ch.left[from];
        float* const outR = toned ? dryR.data() : &ch.right[from];
        for (int i = from; i < from + n; ++i) {
            const auto k = static_cast<int64_t>(p.pos);
            if (k >= frames) { p.sample = nullptr; break; }
            const auto f = static_cast<float>(p.pos - static_cast<double>(k));
            const int64_t k1 = std::min(k + 1, frames - 1);
            float g = p.gain * p.env;
            if (fading) { const double t = (p.pos - p.start) / rate; g *= p.in.rise(t) * p.out.fall(t); }
            if (p.levels) {
                if ((i - from) % kLevelStep == 0) {
                    const double t = (p.pos - p.start) / rate;
                    level = Level::gain(*p.levels, t);
                    levelBy = (Level::gain(*p.levels, t + kLevelStep * p.step / rate) - level) / kLevelStep;
                }
                g *= level; level += levelBy;
            }
            at(k);
            if (l) {
                const float a = l[k - first], b = r[k - first];
                at(k1);
                if (p.dry && p.slope >= 0.f) { p.dry = false; p.env = g = 0.f; p.slope = 1.f / (mSampleRate * 0.004f); }
                outL[i - from] += g * (a + f * ((l ? l[k1 - first] : 0.f) - a));
                outR[i - from] += g * (b + f * ((l ? r[k1 - first] : 0.f) - b));
            } else if (!p.dry) { p.dry = true; lostAudio(); }
            p.pos += p.step;
            p.env = std::min(1.f, p.env + p.slope);
            if (p.env <= 0.f) { p.sample = nullptr; break; }
        }
        if (toned && !p.tone.mix(dryL.data(), dryR.data(), &ch.left[from], &ch.right[from], n)) p.sample = nullptr;
    }
}

EngineCore::Clock EngineCore::clock() const noexcept {
    for (;;) {
        const uint32_t before = mClockVersion.load(std::memory_order_acquire);
        Clock c{mClockPlaying.load(std::memory_order_acquire), mClockBeat.load(std::memory_order_acquire), mClockFrom.load(std::memory_order_acquire),
                mClockFrame.load(std::memory_order_acquire), mJumpsOut.load(std::memory_order_acquire), mLapsOut.load(std::memory_order_acquire)};
        if (!(before & 1) && mClockVersion.load(kRelaxed) == before) return c;
    }
}

void EngineCore::handle(const Event& e) noexcept {
    if (e.type == Event::Type::Play || e.type == Event::Type::Seek || e.type == Event::Type::Stop) { ++mJumps; if (e.type != Event::Type::Stop) mClockStart = e.position; }
    switch (e.type) {
        case Event::Type::NoteOn:
            if (!validTrack(e.track)) break;
            mByHand[e.track].set(e.note & 127);
            mChannels[e.track].touched = static_cast<int>(mSampleRate * 2.f);
            if (ArpSetting::decode(mParams[e.track].arp.load(kRelaxed)).on) { mArps[e.track].set = ArpSetting::decode(mArps[e.track].packed = mParams[e.track].arp.load(kRelaxed)); arpOn(e.track, e); }
            else noteOn(e.track, e.note, e.velocity, e.articulation, e.technique);
            break;
        case Event::Type::NoteOff:
            if (validTrack(e.track)) mByHand[e.track].reset(e.note & 127);
            if (validTrack(e.track) && !arpOff(e.track, e.note)) noteOff(e.track, e.note);
            break;
        case Event::Type::Play:
            chokeAll();
            releaseWheels();
            locate(e.position - e.countIn, e.position);
            mCountInEnd = e.countIn > 0.0 ? e.position : -1e18;
            mTransport.play(e.position - e.countIn);
            mRecording = e.record;
            mRecordFrom = e.recordFrom < 0.0 ? e.position : e.recordFrom;
            mRecordTo = e.recordTo;
            mCapturing = false;
            realignArps();
            break;
        case Event::Type::Seek:
            if (mTransport.playing()) chokeAll();
            locate(e.position, e.position);
            mCountInEnd = -1e18;
            if (mTransport.playing()) realignArps();
            break;
        case Event::Type::Stop: mTransport.stop(); chokeAll(); for (auto& a : mArps) a.count = 0; mRecording = mCapturing = false; break;
        case Event::Type::AllNotesOff: chokeAll(); for (auto& a : mArps) a.count = 0; break;
        case Event::Type::Record:
            if (!mTransport.playing()) break;
            if (!mRecording) { mRecording = true; mCapturing = false; mRecordFrom = e.recordFrom < 0.0 ? mTransport.position() : e.recordFrom; }
            mRecordTo = e.recordTo;
            if (!mCapturing && mRecordTo <= mRecordFrom) mRecording = false;  // not after all
            break;
    }
}

void EngineCore::adoptArrangement() noexcept {
    if (!mIncoming.load(kRelaxed) || !mRetired.push(mSong)) return;
    // Only this thread takes non-null values out, so the exchange cannot return null.
    mSong = mIncoming.exchange(nullptr, std::memory_order_acq_rel);
    const double now = mTransport.position();
    const bool armed = mLoopArmed;
    const int64_t click = mNextClick;
    const double meterStart = mMeterStart, clickBeat = mClickBeat;
    // The old arrangement may be freed from here on, so nothing may keep playing a sample that
    // the new one does not hold. Clips that did not change carry on.
    for (auto& p : mPlayers) {
        if (!p.sample) continue;
        bool keep = false;
        if (p.clip < 0) for (const auto& z : mSong->zones) keep |= z.sample.get() == p.sample;
        else for (const auto& c : mSong->clips) {
            if (c.id != p.clip || c.track != p.track || c.sample.get() != p.sample || c.start > now || c.end <= now) continue;
            const double at = (c.offset + mSong->seconds(c.start, now, mBpm.load(kRelaxed))) * c.sample->rate;
            if (std::fabs(at - p.pos) > 48.0) continue;
            keep = true;
            p.gain = c.gain;
            p.end = c.end;
            p.in = c.in; p.out = c.out; p.levels = c.levels.empty() ? nullptr : &c.levels;
        }
        if (!keep) p.sample = nullptr;
    }
    for (auto& t : mVoices) for (auto& v : t)
        if (v.active() && v.sample() && std::none_of(mSong->zones.begin(), mSong->zones.end(), [&](const Zone& z) { return z.sample.get() == v.sample(); })) v.kill();
    // Notes that sound may now end sooner, or not be there at all.
    std::array<double, kMaxTracks * kVoicesPerTrack> ends{};
    for (int i = 0; i < mNumHeld; ++i) ends[i] = now;
    if (mNumHeld) for (const auto& n : mSong->notes) {
        if (n.start > now + 1e-9) break;
        if (n.end <= now) continue;
        for (int i = 0; i < mNumHeld; ++i)
            if (mHeld[i].track == n.track && mHeld[i].note == n.note && mHeld[i].string == n.technique.string) ends[i] = std::max(ends[i], n.end);
    }
    for (int i = 0; i < mNumHeld; ++i) mHeld[i].end = std::min(mHeld[i].end, ends[i]);
    locate(now, std::max(now, mCountInEnd));
    // Not a real jump: the click and cycle carry on as they were.
    mLoopArmed = armed;
    if (meterStart == mMeterStart && clickBeat == mClickBeat) mNextClick = click;
}

void EngineCore::adoptNeural() noexcept {
    for (int t = 0; t < kChannels; ++t) {
        auto& track = mChannels[t];
        bool changed = false;
        for (int k = 0; k < NeuralUnit::KindCount; ++k) {
            auto& incoming = mParams[t].neural[k];
            if (!incoming.load(kRelaxed)) continue;
            if (track.neural[k] && !mRetiredNeural.push(track.neural[k])) continue;  // full: retry next time
            track.neural[k] = incoming.exchange(nullptr, std::memory_order_acq_rel);
            changed = true;
        }
        if (changed) track.fx.get()->setNeural(track.neural[NeuralUnit::Capture], track.neural[NeuralUnit::Impulse], track.neural[NeuralUnit::Space]);
    }
}

// Fires everything due at the current frame and returns how many frames may be rendered
// before the next event, so notes start on their exact sample.
int EngineCore::runDueEvents(int maxFrames) noexcept {
    double next = maxFrames;
    const auto due = [&](double beat) {
        const double f = mTransport.framesUntil(beat);
        if (f <= 0.0) return true;
        next = std::min(next, f);
        return false;
    };

    // First, because a new tempo moves everything after it.
    const auto tempoChanges = [&] {
        while (mTempoCursor < mSong->tempos.size() && due(mSong->tempos[mTempoCursor].at)) { ++mTempoCursor; mTransport.setBpm(tempo()); }
    };
    tempoChanges();
    if (mRecording) due(mCapturing ? mRecordTo : mRecordFrom);  // so a take starts and ends on its exact frame
    if (mLoop.load(kRelaxed)) {
        const double end = mLoopEnd.load(kRelaxed);
        if (mTransport.framesUntil(end) > 0.0) mLoopArmed = true;  // starting past the end plays on
        if (mLoopArmed && due(end)) {
            for (int i = 0; i < mNumHeld; ++i) noteOff(mHeld[i].track, mHeld[i].note, mHeld[i].string);
            mNumHeld = 0;
            for (auto& p : mPlayers) if (p.clip >= 0) p.fade(mSampleRate * 0.004f);
            const double start = mLoopStart.load(kRelaxed);
            mCountInEnd = -1e18;
            locate(start, start);
            releaseWheels();
            realignArps();
            ++mLaps;
        }
    }
    tempoChanges();  // again: the cycle may have jumped
    while (mMeterCursor < mSong->meters.size() && due(mSong->meters[mMeterCursor].at)) { ++mMeterCursor; refreshMeter(true); }
    for (int i = 0; i < mNumHeld;) {  // ends before starts, so repeated notes retrigger
        if (due(mHeld[i].end)) { noteOff(mHeld[i].track, mHeld[i].note, mHeld[i].string); mHeld[i] = mHeld[--mNumHeld]; }
        else ++i;
    }
    for (; mCursor < mSong->notes.size(); ++mCursor) {
        const auto& n = mSong->notes[mCursor];
        if (!due(n.start)) break;
        noteOn(n.track, n.note, n.velocity, n.articulation, n.technique);
        if (mNumHeld < static_cast<int>(mHeld.size())) {
            mHeld[mNumHeld++] = {n.end, n.track, n.note, n.technique.string};
            due(n.end);
        }
    }
    for (auto& p : mPlayers) {
        if (!p.sample || p.clip < 0 || p.slope < 0.f) continue;
        if (due(p.end)) p.fade(mSampleRate * 0.004f);
    }
    if (mResume && due(mResumeAt)) {
        mResume = false;
        for (size_t i = 0; i < mClipCursor; ++i) {
            const auto& c = mSong->clips[i];
            const bool playing = std::any_of(mPlayers.begin(), mPlayers.end(), [&](const Player& p) { return p.sample && p.clip == c.id && p.slope >= 0.f; });
            if (c.end > mResumeAt + 1e-9 && !playing) { startClip(c, mResumeAt); due(c.end); }
        }
    }
    for (; mClipCursor < mSong->clips.size() && due(mSong->clips[mClipCursor].start); ++mClipCursor) {
        startClip(mSong->clips[mClipCursor], mSong->clips[mClipCursor].start);
        due(mSong->clips[mClipCursor].end);
    }
    while (due(mMeterStart + static_cast<double>(mNextClick) * mClickBeat)) {
        const bool counting = mMeterStart + static_cast<double>(mNextClick) * mClickBeat < mCountInEnd - 1e-6;
        if (counting || mMetronome.load(kRelaxed)) {
            const bool down = mNextClick % mClicksPerBar == 0 && mClickAccent.load(kRelaxed), beat = mNextClick % mClicksPerBeat == 0;
            strikeClick(down ? 0.5f : beat ? 0.3f : 0.12f, down ? 2 : beat ? 1 : 0);
        }
        ++mNextClick;
    }
    return std::max(1, static_cast<int>(next));
}

// --- Audio ------------------------------------------------------------------------

void EngineCore::capture(const std::vector<int>& inputs) noexcept {
    const int n = std::min(static_cast<int>(inputs.size()), kMaxInputs);
    for (int i = 0; i < n; ++i) mCapture[static_cast<size_t>(i)].store(inputs[static_cast<size_t>(i)], kRelaxed);
    mCaptures.store(n, kRelaxed);  // the Play event that follows makes these known to the audio thread
}

void EngineCore::render(float* out, int frames, int channels, const float* input, int inputs) noexcept {
    mRenders.fetch_add(1);
    adoptArrangement();
    adoptNeural();
    mTransport.setBpm(tempo());
    refreshMeter();
    mFrame = 0;
    for (int t = 0; t < kMaxTracks; ++t) {
        auto& h = mHosting[t];
        const bool any = std::any_of(mParams[t].guests.begin(), mParams[t].guests.end(), [](const auto& g) { return g.load(kRelaxed) != nullptr; });
        if (any && !h.any) { h.wheels = {}; h.keys.reset(); }
        h.any = any;
    }
    Event e;
    while (mEvents.pop(e)) handle(e);

    while (frames > 0) {
        const int n = std::min(frames, kMaxBlock);
        renderBlock(out, n, channels, input, inputs);
        out += n * channels;
        if (input) input += n * inputs;
        frames -= n;
        mRendered += n;
    }
    mPlayingOut.store(mTransport.playing(), kRelaxed);
    mPositionOut.store(mTransport.position(), kRelaxed);
    const uint32_t version = mClockVersion.load(kRelaxed);
    mClockVersion.store(version + 1, kRelaxed);
    mClockPlaying.store(mTransport.playing(), std::memory_order_release);
    mClockBeat.store(mTransport.position(), std::memory_order_release);
    mClockFrom.store(mClockStart, std::memory_order_release);
    mClockFrame.store(mRendered, std::memory_order_release);
    mJumpsOut.store(mJumps, std::memory_order_release);
    mLapsOut.store(mLaps, std::memory_order_release);
    mClockVersion.store(version + 2, std::memory_order_release);
    mRecordingOut.store(mRecording, std::memory_order_release);
    mRenders.fetch_add(1);
}

// The song has the wheels again, wherever the player left theirs.
void EngineCore::releaseWheels() noexcept {
    for (int t = 0; t < kMaxTracks; ++t)
        for (int k = 0; k < kWheels; ++k) mWheels[t].moves[k] = mParams[t].wheelMoves[k].load(std::memory_order_acquire);
}

// Works out where every track's wheels are and tells its voices.
void EngineCore::turnWheels(double position) noexcept {
    for (int t = 0; t < kMaxTracks; ++t)
        for (int k = 0; k < kWheels; ++k) mWheels[t].now[k] = mParams[t].wheels[k].load(kRelaxed);
    if (mTransport.playing()) for (const auto& lane : mSong->lanes) {
        if (lane.fx != Lane::Performance) continue;
        auto& w = mWheels[lane.channel];
        if (mParams[lane.channel].wheelMoves[lane.param].load(std::memory_order_acquire) != w.moves[lane.param]) continue;
        w.now[lane.param] = lane.value(position + 1e-9);
    }
    for (int t = 0; t < kMaxTracks; ++t) {
        auto& w = mWheels[t];
        const float bend = std::clamp(w.now[Lane::Bend], -48.f, 48.f), mod = std::clamp(std::max(w.now[Lane::Mod], w.now[Lane::Pressure]), 0.f, 1.f);
        if (awake(t)) for (auto& v : mVoices[t]) if (v.active()) v.control(bend, mod);
        if (auto& h = mHosting[t]; h.any) {
            const float turn = std::clamp(bend / 2.f, -1.f, 1.f);  // two semitones each way, as synthesizers have it
            if (turn != h.wheels[0]) tell(t, GuestNote::Bend, 0, h.wheels[0] = turn);
            if (mod != h.wheels[1]) tell(t, GuestNote::Mod, 0, h.wheels[1] = mod);
        }
    }
}

// `pitch`: 2 for the first beat of a bar, 1 for the others, 0 for what is between them.
void EngineCore::strikeClick(float level, int pitch) noexcept {
    struct Tone { float hz[3], ratio, decay; };
    static constexpr Tone kTones[] = {{{988.f, 1175.f, 1760.f}, 1.f, 0.05f}, {{850.f, 1000.f, 1400.f}, 2.76f, 0.018f}, {{0.f, 0.f, 0.f}, 1.f, 0.004f}, {{480.f, 562.f, 760.f}, 1.504f, 0.07f}};
    mClicking = static_cast<ClickSound>(mClickSound.load(kRelaxed));
    const auto& t = kTones[static_cast<size_t>(mClicking)];
    mClickPhase = mClickPhase2 = 0.25f;  // start at the crest for a crisp onset
    mClickInc = t.hz[pitch] / mSampleRate;
    mClickInc2 = mClickInc * t.ratio;
    mClickDecay = dsp::decayCoef(t.decay, mSampleRate);
    mClickEnv = level * mClickLevel.load(kRelaxed);
    mClickLast = 0.f;
}

void EngineCore::renderClick(int from, int to) noexcept {
    for (int i = from; i < to; ++i) {
        float x = 0.f;
        switch (mClicking) {
            case ClickSound::Tick: {  // noise without its lows
                mClickNoise = mClickNoise * 1664525u + 1013904223u;
                const float n = static_cast<float>(static_cast<int32_t>(mClickNoise)) * 4.6566e-10f;
                x = 1.2f * (n - mClickLast);
                mClickLast = n;
                break;
            }
            case ClickSound::Wood: x = 0.7f * std::sin(dsp::kTwoPi * mClickPhase) + 0.5f * std::sin(dsp::kTwoPi * mClickPhase2); break;
            case ClickSound::Bell: x = 0.8f * (std::tanh(2.f * std::sin(dsp::kTwoPi * mClickPhase)) + std::tanh(2.f * std::sin(dsp::kTwoPi * mClickPhase2))) * 0.6f; break;
            default: x = std::sin(dsp::kTwoPi * mClickPhase);
        }
        mClick[i] = x * mClickEnv;
        mClickPhase += mClickInc; mClickPhase2 += mClickInc2;
        mClickPhase -= std::floor(mClickPhase); mClickPhase2 -= std::floor(mClickPhase2);
        mClickEnv *= mClickDecay;
    }
}

int EngineCore::lateness(bool withMaster) const noexcept {
    int tracks = 0, buses = 0;
    for (int c = 0; c < kMasterChannel; ++c) (c < kMaxTracks ? tracks : buses) = std::max(c < kMaxTracks ? tracks : buses, mChannels[c].fx.latency(mParams[c].chain.load(kRelaxed)));
    return tracks + buses + (withMaster ? mChannels[kMasterChannel].fx.latency(mParams[kMasterChannel].chain.load(kRelaxed)) : 0);
}

// Decides how long each channel is held back, so that all of them are heard in time with each other. Whoever plays along
// must hear themselves at once, so what is played by hand is not held back, and nothing is while the song stands still.
void EngineCore::align(int frames, bool input) noexcept {
    const bool playing = mTransport.playing();
    std::array<int, kChannels> own{};
    int tracks = 0, buses = 0;
    for (int c = 0; c < kChannels; ++c) {
        own[c] = mChannels[c].fx.latency(mChannels[c].chain);
        if (c < kMaxTracks) tracks = std::max(tracks, own[c]); else if (c < kMasterChannel) buses = std::max(buses, own[c]);
    }
    for (int c = 0; c < kChannels; ++c) {
        auto& ch = mChannels[c];
        const bool track = c < kMaxTracks;
        if (track && mByHand[c].any()) ch.touched = static_cast<int>(mSampleRate * 2.f);
        const bool live = !playing || (input && track && mMonitors[c].load(kRelaxed) != 0) || ch.touched > 0;
        ch.touched = std::max(0, ch.touched - frames);
        ch.live = live;
        ch.arrival = !playing || track ? 0 : c < kMasterChannel ? tracks : tracks + buses;
        ch.toBus = live ? 0 : tracks - own[c];
        ch.toMaster = live ? 0 : (track ? tracks + buses : buses) - own[c];
    }
}

// What the compressor and the vocoder of a channel listen to, as late as what they work on. Null for itself.
FxKeys EngineCore::keysFor(int c, int frames) noexcept {
    FxKeys keys;
    keys.compressor = keyFor(c, FxType::Compressor, mKey, frames);
    keys.vocoder = keyFor(c, FxType::Vocoder, mVoice, frames);
    return keys;
}
const float* EngineCore::keyFor(int c, FxType fx, std::array<float, kMaxBlock>& to, int frames) noexcept {
    const auto& ch = mChannels[c];
    const int source = static_cast<int>(ch.values[static_cast<size_t>(fx)][FxRack::kKeyParam]) - 1;
    if (!validTrack(source)) return nullptr;
    const int late = ch.arrival + ch.fx.latency(ch.chain, fx);
    if (late == 0) return mKeys[source].data();
    Late::Tap tap{late};
    mKeysLate[source].read(tap, late, to.data(), mSpare.data(), frames);
    return to.data();
}

// Works out every control for this block: what the user set, then automation over it.
void EngineCore::loadControls(double position) noexcept {
    mAnySolo = false;
    for (int t = 0; t < kMaxTracks; ++t) mAnySolo |= mParams[t].solo.load(kRelaxed);
    for (int c = 0; c < kChannels; ++c) {
        const auto& p = mParams[c];
        mGain[c] = c == kMasterChannel ? mMasterGain.load(kRelaxed) : p.gain.load(kRelaxed);
        mPan[c] = p.pan.load(kRelaxed);
        for (uint64_t chain = mChannels[c].chain; chain; chain >>= 8) {  // only of the plug-ins it has
            const int f = static_cast<int>(chain & 0x7F) - 1;
            if (f >= 0 && f < kNumFx) for (int k = 0; k < kFxParams; ++k) mChannels[c].values[f][k] = p.fx[f][k].load(kRelaxed);
        }
    }
    for (int t = 0; t < kMaxTracks; ++t) {
        if (!isPatched(static_cast<Instrument>(mParams[t].instrument.load(kRelaxed)))) continue;
        mPatches[t].bpm = mTransport.increment() * 60.0 * mSampleRate;
        for (int k = 0; k < SynthParam::Count; ++k) mPatches[t].v[k] = mParams[t].synth[k].load(kRelaxed);
    }
    for (const auto& lane : mSong->lanes) {
        if (lane.fx == Lane::Performance) continue;
        // Later, where the sound is.
        const auto& ch = mChannels[lane.channel];
        const int late = lane.fx == Lane::Synth ? 0 : ch.arrival + (lane.fx != Lane::Mix ? 0 : ch.fx.latency(ch.chain));
        const float v = lane.value(position - late * mTransport.increment());
        if (lane.fx == Lane::Synth) { mPatches[lane.channel].v[lane.param] = std::clamp(v, kSynthRanges[lane.param].min, kSynthRanges[lane.param].max); continue; }
        if (lane.fx != Lane::Mix) {
            const auto& range = kFxRanges[lane.fx][lane.param];
            mChannels[lane.channel].values[lane.fx][lane.param] = std::clamp(v, range.min, range.max);
        } else if (lane.param == Lane::Volume) mGain[lane.channel] = std::clamp(v, 0.f, 2.f);
        else mPan[lane.channel] = std::clamp(v, -1.f, 1.f);
    }
}

// Tells the plug-ins from others what they need to know, and has the instruments among them begin.
void EngineCore::askGuests(int frames) noexcept {
    const double bar = mClicksPerBar * mClickBeat, at = mFxTime.beat - mMeterStart;
    const int beats = mClicksPerBar / mClicksPerBeat;
    const GuestTime time{mFxTime.bpm, mFxTime.beat, mMeterStart + std::floor(at / bar) * bar, beats, static_cast<int>(std::lround(4.0 * beats / bar)), mFxTime.playing};
    for (int c = 0; c < kChannels; ++c) {
        auto* r = mChannels[c].fx.get();
        if (!r) continue;
        r->tell(c < kMaxTracks ? &mHosting[c].notes : nullptr, time);
        if (c < kMaxTracks && mHosting[c].any && awake(c)) r->begin(mChannels[c].chain, mChannels[c].values, mChannels[c].left.data(), mChannels[c].right.data(), frames);
    }
}

// Runs a track's or bus's effects and adds it to wherever it is routed.
void EngineCore::processChannel(int c, int frames, float* mixL, float* mixR) noexcept {
    auto& ch = mChannels[c];
    const auto& p = mParams[c];
    const bool track = c < kMaxTracks;
    const bool audible = !p.mute.load(kRelaxed) && (!track || !mAnySolo || p.solo.load(kRelaxed));
    const float gain = audible ? mGain[c] : 0.f;
    const float goalL = gain * std::min(1.f, 1.f - mPan[c]), goalR = gain * std::min(1.f, 1.f + mPan[c]);
    // Once voices and effect tails have died away, an idle channel costs nothing. The next sound finds
    // its levels already there, not on their way from what they were.
    if (!awake(c)) {
        if (auto* r = ch.asleep ? nullptr : ch.fx.get()) r->rest();
        if (mSpectrum.watched() == c) mSpectrum.push(nullptr, nullptr, frames);
        ch.asleep = true;
        return;
    }
    if (ch.asleep) {
        ch.asleep = false;
        ch.gainL = goalL; ch.gainR = goalR;
        if (track) for (int b = 0; b < kBuses; ++b) { const float s = p.sends[b].load(kRelaxed); ch.send[b] = std::max(s, 0.f); ch.early[b] = std::max(-s, 0.f); }
        ch.heard = audible ? 1.f : 0.f;
    }

    FxTime time = mFxTime;
    time.beat -= ch.arrival * mTransport.increment();
    time.live = ch.live;
    if (auto* r = ch.fx.get()) r->process(ch.chain, ch.values, time, keysFor(c, frames), ch.left.data(), ch.right.data(), frames);
    if (mSpectrum.watched() == c) mSpectrum.push(ch.left.data(), ch.right.data(), frames);

    // What goes out before the fader. A track that is muted, or not the one soloed, is silent there too.
    auto* dry = track ? ch.dry.load(std::memory_order_acquire) : nullptr;
    if (dry) {
        for (int i = 0; i < frames; ++i) {
            ch.heard += ((audible ? 1.f : 0.f) - ch.heard) * mGainSmooth;
            mDry[0][i] = ch.left[i] * ch.heard; mDry[1][i] = ch.right[i] * ch.heard;
        }
        dry->push(mDry[0].data(), mDry[1].data(), frames);
        if (ch.toBus != 0 || ch.first.now != 0 || ch.first.in > 0.f) dry->read(ch.first, ch.toBus, mDry[0].data(), mDry[1].data(), frames);
    }

    float peak = 0.f, raw = 0.f;
    for (int i = 0; i < frames; ++i) {
        ch.gainL += (goalL - ch.gainL) * mGainSmooth;
        ch.gainR += (goalR - ch.gainR) * mGainSmooth;
        raw = std::max(raw, std::max(std::fabs(ch.left[i]), std::fabs(ch.right[i])));
        ch.left[i] *= ch.gainL; ch.right[i] *= ch.gainR;
        peak = std::max(peak, std::max(std::fabs(ch.left[i]), std::fabs(ch.right[i])));
    }
    raisePeak(mPeaks[c], peak);
    const bool sounding = raw > 1e-5f || (track && std::any_of(mVoices[c].begin(), mVoices[c].end(), [](const Voice& v) { return v.active(); }));
    ch.idleFrames = sounding ? 0 : ch.idleFrames + frames;

    ch.late.push(ch.left.data(), ch.right.data(), frames);
    // As it was before the delay, unless there is one.
    const auto held = [&](Late::Tap& tap, int by, auto& to) -> bool {
        if (by == 0 && tap.now == 0 && tap.in == 0.f) return false;
        ch.late.read(tap, by, to[0].data(), to[1].data(), frames);
        return true;
    };
    const bool near = track && held(ch.near, ch.toBus, mNear), far = held(ch.far, ch.toMaster, mFar);
    const float* busL = near ? mNear[0].data() : ch.left.data();
    const float* busR = near ? mNear[1].data() : ch.right.data();
    const float* outL = far ? mFar[0].data() : ch.left.data();
    const float* outR = far ? mFar[1].data() : ch.right.data();

    const int bus = track ? p.bus.load(kRelaxed) : -1;
    if (bus >= 0) {
        mixL = mChannels[kFirstBus + bus].left.data();
        mixR = mChannels[kFirstBus + bus].right.data();
        if (sounding) mChannels[kFirstBus + bus].idleFrames = 0;
    }
    for (int i = 0; i < frames; ++i) { mixL[i] += (bus >= 0 ? busL : outL)[i]; mixR[i] += (bus >= 0 ? busR : outR)[i]; }
    for (int b = 0; track && b < kBuses; ++b) {
        const float now = p.sends[b].load(kRelaxed), from = ch.send[b], to = std::max(now, 0.f), fromEarly = ch.early[b], toEarly = dry ? std::max(-now, 0.f) : 0.f;
        ch.send[b] = to; ch.early[b] = toEarly;
        const bool early = fromEarly != 0.f || toEarly != 0.f;
        if (from == 0.f && to == 0.f && !early) continue;
        auto& dest = mChannels[kFirstBus + b];
        if (sounding) dest.idleFrames = 0;
        for (int i = 0; i < frames; ++i) {  // ramp across the block, so moving a send cannot click
            const float way = static_cast<float>(i + 1) / static_cast<float>(frames), g = from + (to - from) * way;
            dest.left[i] += g * busL[i]; dest.right[i] += g * busR[i];
            if (early) { const float e = fromEarly + (toEarly - fromEarly) * way; dest.left[i] += e * mDry[0][i]; dest.right[i] += e * mDry[1][i]; }
        }
    }
    if (far) { std::copy_n(outL, frames, ch.left.data()); std::copy_n(outR, frames, ch.right.data()); }
}

void EngineCore::renderBlock(float* out, int frames, int channels, const float* input, int inputs) noexcept {
    for (auto& c : mChannels) {
        std::fill_n(c.left.begin(), frames, 0.f);
        std::fill_n(c.right.begin(), frames, 0.f);
    }
    for (int pos = 0; pos < frames;) {
        mFrame = pos;
        const int n = runArps(mTransport.playing() ? runDueEvents(frames - pos) : frames - pos);
        turnWheels(mTransport.position());
        for (int t = 0; t < kMaxTracks; ++t) if (awake(t))
            for (auto& v : mVoices[t]) v.render(&mChannels[t].left[pos], &mChannels[t].right[pos], n);
        renderPlayers(pos, n);
        renderClick(pos, pos + n);
        // Once begun a take runs on through the cycle, one pass after another.
        if (mRecording && mTransport.playing() && mTransport.framesUntil(mRecordFrom) <= 0.0) mCapturing = true;
        if (mCapturing && mTransport.playing() && mTransport.framesUntil(mRecordTo) <= 0.0) mRecording = mCapturing = false;
        if (input && mCapturing) {
            const int count = mCaptures.load(kRelaxed);
            for (int k = 0; k < count; ++k) {
                const int from = mCapture[static_cast<size_t>(k)].load(kRelaxed);
                for (int i = 0; i < n; ++i) mCaptured[static_cast<size_t>(i * count + k)] = from >= 0 && from < inputs ? input[(pos + i) * inputs + from] : 0.f;
            }
            mRecorded.push(mCaptured.data(), static_cast<size_t>(n * count));
        }
        mTransport.advance(n);
        pos += n;
    }
    if (input) for (int t = 0; t < kMaxTracks; ++t) {
        const int m = mMonitors[t].load(kRelaxed);
        if (m == 0) continue;
        const int left = std::abs(m) - 1, right = m < 0 ? left + 1 : left;
        auto& ch = mChannels[t];
        ch.idleFrames = 0;
        if (left < inputs) for (int i = 0; i < frames; ++i) ch.left[i] += input[i * inputs + left];
        if (right < inputs) for (int i = 0; i < frames; ++i) ch.right[i] += input[i * inputs + right];
    }

    // Expression comes before the effects, as a volume pedal does.
    for (int t = 0; t < kMaxTracks; ++t) {
        auto& w = mWheels[t]; auto& ch = mChannels[t];
        const float x = std::clamp(w.now[Lane::Expression], 0.f, 1.f), goal = x * x;
        if (ch.asleep) w.level = goal;
        if (goal == 1.f && w.level == 1.f) continue;
        for (int i = 0; i < frames; ++i) {
            w.level += (goal - w.level) * mGainSmooth;
            ch.left[i] *= w.level; ch.right[i] *= w.level;
        }
        if (std::fabs(goal - w.level) < 1e-5f) w.level = goal;
    }

    for (int c = 0; c < kChannels; ++c) mChannels[c].chain = mParams[c].chain.load(std::memory_order_acquire);
    // Nobody can tell whether a plug-in that plays is about to, so it is awake for as long as there is something to play.
    for (int t = 0; t < kMaxTracks; ++t)
        if (mHosting[t].any && static_cast<Instrument>(mParams[t].instrument.load(kRelaxed)) == Instrument::Plugin && (mTransport.playing() || mHosting[t].keys.any() || mHosting[t].notes.count)) mChannels[t].idleFrames = 0;
    align(frames, input != nullptr);
    loadControls(mTransport.position());
    std::bitset<kMaxTracks + 1> keyed;  // 0 is one that listens to itself
    for (const auto& c : mChannels) for (auto fx : {FxType::Compressor, FxType::Vocoder}) keyed.set(static_cast<size_t>(c.values[static_cast<size_t>(fx)][FxRack::kKeyParam]));
    for (int t = 0; t < kMaxTracks; ++t)
        if (keyed[static_cast<size_t>(t) + 1]) {
            for (int i = 0; i < frames; ++i) mKeys[t][i] = 0.5f * (mChannels[t].left[i] + mChannels[t].right[i]);
            mKeysLate[t].push(mKeys[t].data(), mKeys[t].data(), frames);
        }

    auto& master = mChannels[kMasterChannel];
    const double inc = mTransport.increment();
    mFxTime = {inc * 60.0 * mSampleRate, mTransport.position() - inc * frames, mTransport.playing()};
    askGuests(frames);
    for (int c = 0; c < kMasterChannel; ++c) processChannel(c, frames, master.left.data(), master.right.data());
    const uint64_t chain = master.chain;
    FxTime late = mFxTime;
    late.beat -= master.arrival * inc;
    late.live = master.live;
    // The click waits for the music.
    mClickLate.push(mClick.data(), mClick.data(), frames);
    if (const int by = mTransport.playing() ? lateness() : 0; by > 0 || mClickTap.now > 0 || mClickTap.in > 0.f) mClickLate.read(mClickTap, by, mClick.data(), mSpare.data(), frames);
    if (auto* r = master.fx.get()) r->process(chain, master.values, late, keysFor(kMasterChannel, frames), master.left.data(), master.right.data(), frames);
    if (mSpectrum.watched() == kMasterChannel) mSpectrum.push(master.left.data(), master.right.data(), frames);

    for (auto& h : mHosting) h.notes.count = 0;

    // With a limiter in charge nothing should bend, up to its ceiling. Beyond full scale there is no choice.
    bool limited = false;
    for (int s = 0; s < kFxSlots; ++s) limited |= static_cast<uint8_t>(chain >> (8 * s)) == static_cast<int>(FxType::Limiter) + 1;
    const auto tame = [&](float x) { return limited ? std::clamp(x, -1.f, 1.f) : softClip(x); };
    float peakL = 0.f, peakR = 0.f;
    for (int i = 0; i < frames; ++i) {
        mMaster += (mGain[kMasterChannel] - mMaster) * mGainSmooth;
        const float l = tame(master.left[i] * mMaster + mClick[i]), r = tame(master.right[i] * mMaster + mClick[i]);
        peakL = std::max(peakL, std::fabs(l)); peakR = std::max(peakR, std::fabs(r));
        if (channels == 1) out[i] = 0.5f * (l + r);
        else {
            out[i * channels] = l; out[i * channels + 1] = r;
            for (int c = 2; c < channels; ++c) out[i * channels + c] = 0.f;
        }
    }
    raisePeak(mPeaks[kMasterChannel], peakL);
    raisePeak(mPeaks[kMasterChannel + 1], peakR);
}

}  // namespace riff
