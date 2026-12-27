// Host tests: cmake -S app/src/main/cpp/tests -B build-host && cmake --build build-host && ctest --test-dir build-host
#include <unistd.h>

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <new>
#include <thread>
#include <vector>
#include <algorithm>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <memory>
#include <string>

#include "../core/EngineCore.h"
#include "../core/Instruments.h"
#include "../core/Offline.h"
#include "../core/Room.h"
#include "../core/Wavetables.h"
#include "../core/Streamer.h"
#include "../core/Recorder.h"

using namespace riff;

static thread_local bool gForbidAlloc = false;
static std::atomic<int> gAllocs{0};
void* operator new(size_t n) {
    if (gForbidAlloc) ++gAllocs;
    if (void* p = std::malloc(n ? n : 1)) return p;
    throw std::bad_alloc();
}
void* operator new(size_t n, const std::nothrow_t&) noexcept { if (gForbidAlloc) ++gAllocs; return std::malloc(n ? n : 1); }
void operator delete(void* p) noexcept { if (gForbidAlloc) ++gAllocs; std::free(p); }
void operator delete(void* p, size_t) noexcept { operator delete(p); }

static int gFailures = 0;
#define CHECK(c) do { if (!(c)) { std::printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); ++gFailures; } } while (0)

static std::vector<float> run(EngineCore& e, int frames, int burst = 96) {
    std::vector<float> buf(static_cast<size_t>(frames) * 2);
    gForbidAlloc = true;
    for (int i = 0; i < frames; i += burst) e.render(&buf[i * 2], std::min(burst, frames - i), 2);
    gForbidAlloc = false;
    return buf;
}
static double rms(const std::vector<float>& b, size_t from, size_t to) {
    double s = 0;
    for (size_t i = from * 2; i < to * 2; ++i) s += double(b[i]) * b[i];
    return std::sqrt(s / double((to - from) * 2));
}
static Event note(int track, int n, Articulation a = Articulation::Open, float v = 0.9f) {
    return {Event::Type::NoteOn, uint8_t(track), uint8_t(n), a, v};
}
static bool sane(const std::vector<float>& b) {
    for (float x : b) if (!std::isfinite(x) || std::fabs(x) > 1.f) return false;
    return true;
}
static size_t firstSound(const std::vector<float>& b) {
    for (size_t i = 0; i < b.size(); ++i) if (std::fabs(b[i]) > 1e-4f) return i / 2;
    return SIZE_MAX;
}
static std::unique_ptr<EngineCore> engine(Instrument i = Instrument::Guitar) {
    auto e = std::make_unique<EngineCore>();
    e->setMetronome(false);
    e->setInstrument(0, int(i));
    run(*e, 4800);  // let gains settle
    return e;
}
static uint64_t chain(std::initializer_list<FxType> fx) {
    uint64_t c = 0; int s = 0;
    for (auto f : fx) c |= uint64_t(int(f) + 1) << (8 * s++);
    return c;
}
static uint64_t allFx() {
    return chain({FxType::Gate, FxType::Compressor, FxType::Overdrive, FxType::Amp, FxType::Eq, FxType::Chorus, FxType::Delay, FxType::Reverb});
}
// Fundamental frequency by autocorrelation with parabolic interpolation.
static double pitch(const std::vector<float>& b, double guess) {
    const int from = 12000, len = 16000, lo = int(48000 / guess * 0.9), hi = int(48000 / guess * 1.1) + 2;
    std::vector<double> r(size_t(hi + 1));
    for (int lag = lo; lag <= hi; ++lag) for (int i = 0; i < len; ++i) r[lag] += double(b[(from + i) * 2]) * b[(from + i + lag) * 2];
    int k = lo + 1;
    for (int i = lo + 1; i < hi; ++i) if (r[i] > r[k]) k = i;
    return 48000 / (k + 0.5 * (r[k - 1] - r[k + 1]) / (r[k - 1] - 2 * r[k] + r[k + 1]));
}

static void clickHasNoDrift() {
    Transport t; t.setSampleRate(44100); t.setBpm(173.3); t.play(0);
    const double perBeat = 60.0 * 44100 / 173.3;
    int64_t frame = 0; int bad = 0;
    for (int k = 0; k < 5000; ++k) {  // half an hour
        const int n = int(t.framesUntil(k)); t.advance(n); frame += n;
        if (std::fabs(double(frame) - perBeat * k) > 1.001) ++bad;
    }
    CHECK(bad == 0);
}

static void tempoChangeKeepsPosition() {
    Transport t; t.setSampleRate(48000); t.setBpm(120); t.play(0);
    t.advance(12000); t.setBpm(240);
    CHECK(std::fabs(t.position() - 0.5) < 1e-9);
    CHECK(t.framesUntil(1.0) == 6000);
}

static void sequencedNotesStartOnTheirExactFrame() {
    for (int burst : {96, 257, 1000}) {
        auto e = engine(Instrument::Drums);
        e->setBpm(120); e->setSequence({{0.5, 0.6, 0, 36, Articulation::Open, 1.f}});
        run(*e, 96); e->post({Event::Type::Play});
        const auto at = firstSound(run(*e, 48000, burst));
        // A synthesised drum's first sample is near zero; a recorded one has a moment of air before it.
        CHECK(at >= 12000 && at <= (InstrumentPack::get(Instrument::Drums) ? 12048 : 12004));
    }
}

static void loopRepeatsAndEditsApplyLive() {
    auto e = engine(Instrument::Drums);
    e->setBpm(120); e->setLoop(true, 0, 1);
    e->setSequence({{0, 0.1, 0, 37, Articulation::Open, 1.f}});
    e->post({Event::Type::Play});
    auto b = run(*e, 24000 * 4);
    for (size_t k = 0; k < 4; ++k) { CHECK(rms(b, k * 24000, k * 24000 + 500) > 0.02); CHECK(rms(b, k * 24000 + 20000, k * 24000 + 23900) < 1e-3); }
    CHECK(e->position() <= 1.0 + 1e-6);
    e->setSequence({});
    run(*e, 24000);
    CHECK(rms(run(*e, 24000), 0, 24000) < 1e-4);
}

static void sequencedNotesEndAndSurviveDeletion() {
    auto e = engine(Instrument::Lead);  // sustains forever unless released
    e->setBpm(120); e->setSequence({{0, 1, 0, 60, Articulation::Open, 1.f}});
    e->post({Event::Type::Play});
    CHECK(rms(run(*e, 12000), 6000, 12000) > 0.02);
    e->setSequence({});  // deleting a sounding note must not leave it stuck
    run(*e, 48000);
    CHECK(rms(run(*e, 4800), 0, 4800) < 1e-4);
}

// Launching a cell cuts off what the track was playing, at a moment that is still to come.
static void soundingNotesFollowTheNewArrangement() {
    auto e = engine(Instrument::Lead);
    e->setBpm(120); e->setSequence({{0, 64, 0, 60, Articulation::Open, 1.f}});
    e->post({Event::Type::Play});
    run(*e, 24000);
    e->setSequence({{0, 2, 0, 60, Articulation::Open, 1.f}, {4, 5, 0, 64, Articulation::Open, 1.f}});
    auto b = run(*e, 24000);
    CHECK(rms(b, 0, 2400) > 0.02 && rms(b, 21600, 24000) > 0.02);  // goes on until beat 2
    run(*e, 24000);
    CHECK(rms(run(*e, 23900), 0, 23900) < 1e-3);
    CHECK(rms(run(*e, 12000), 2000, 12000) > 0.02);  // and what comes next is in time
}

static void countInClicksButHoldsNotes() {
    auto e = engine(Instrument::Drums);
    e->setBpm(120); e->setSequence({{3, 3.1, 0, 49, Articulation::Open, 1.f}, {4, 4.1, 0, 38, Articulation::Open, 1.f}});
    run(*e, 96);
    Event play{Event::Type::Play}; play.position = 4; play.countIn = 4;
    e->post(play);
    auto b = run(*e, 24000 * 5);
    for (size_t k = 0; k < 4; ++k) CHECK(rms(b, k * 24000, k * 24000 + 500) > 0.05);
    CHECK(rms(b, 3 * 24000 + 8000, 4 * 24000 - 10) < 1e-4);  // the crash at beat 3 stayed silent
    CHECK(rms(b, 4 * 24000, 4 * 24000 + 2000) > 0.05);
}

static void everyInstrumentSounds() {
    for (int i = 0; i < int(Instrument::Count); ++i) {
        const auto type = Instrument(i);
        auto e = engine(type); e->post(note(0, isKit(type) || isBass(type) ? 38 : 64));
        auto b = run(*e, 24000);
        const double level = rms(b, 0, 24000);
        if (!hasVoices(type)) { CHECK(level == 0); continue; }
        // Changing a track's instrument should not make anyone reach for the volume.
        if (level < 0.015 || level > 0.3 || !sane(b)) { std::printf("instrument %d sounds at %.3f\n", i, level); ++gFailures; }
    }
}

// A held note goes on evenly: no fading, pumping or clicking where the recording loops.
static void heldNotesHold() {
    for (int i = 0; i < int(Instrument::Count); ++i) {
        const auto type = Instrument(i);
        if (!isHeld(type)) continue;
        const bool low = type == Instrument::Tuba, high = type == Instrument::Violin || type == Instrument::Flute || type == Instrument::Oboe;
        for (int n : low ? std::vector<int>{34, 46} : high ? std::vector<int>{67, 81} : std::vector<int>{50, 64}) {
            auto e = engine(type); e->post(note(0, n));
            const auto b = run(*e, 48000 * 8);
            const double first = rms(b, 48000, 96000), last = rms(b, 48000 * 7, 48000 * 8);
            double least = 9, most = 0, jump = 0, usual = 0;
            for (size_t w = 48000; w + 9600 <= 48000 * 8; w += 4800) { const double v = rms(b, w, w + 9600); least = std::min(least, v); most = std::max(most, v); }
            for (size_t k = 48000; k + 480 <= 48000 * 8; k += 480) {  // the sharpest bend in the wave, against how sharp it usually is
                double bend = 0;
                for (size_t j = k; j < k + 480; ++j) bend = std::max(bend, std::fabs(double(b[2 * j]) - 2 * b[2 * j - 2] + b[2 * j - 4]));
                jump = std::max(jump, bend); usual += bend / 700;
            }
            if (std::fabs(20 * std::log10(last / first)) > 3 || most / least > 3 || jump > 5 * usual) {
                std::printf("instrument %d note %d: %.1f dB later, swings %.1f, sharpest bend %.1f\n", i, n, 20 * std::log10(last / first), most / least, jump / usual); ++gFailures;
            }
            e->post({Event::Type::NoteOff, 0, uint8_t(n)}); run(*e, 48000);
            CHECK(rms(run(*e, 4800), 0, 4800) < 1e-3);
        }
    }
}

static void pitchedInstrumentsAreInTune() {
    const auto check = [](Instrument i, int n) {
        auto e = engine(i); e->post(note(0, n, Articulation::Open, 0.7f));
        const double want = 440 * std::exp2((n - 69) / 12.0), cents = 1200 * std::log2(pitch(run(*e, 48000), want) / want);
        const bool keys = InstrumentPack::get(i) && (isPiano(i) || i == Instrument::ElectricPiano || i > Instrument::Master);  // real ones are tuned by ear
        const bool blown = keys && isHeld(i);  // players settle into a note over its first moments, which this measures
        // The overtones of tuned metal are not in tune with it, so its pitch cannot be read this closely; a long string starts sharp.
        const bool metal = i >= Instrument::Kalimba, zither = i == Instrument::DanTranh;
        if (std::fabs(cents) > (metal ? 50 : zither ? 20 : blown ? 15 : keys ? 10 : 6)) { std::printf("instrument %d note %d is %.1f cents off\n", int(i), n, cents); ++gFailures; }
    };
    for (int n : {28, 33, 36, 40, 52, 64, 76}) check(Instrument::Guitar, n);  // 8-string low E upwards
    for (int n : {23, 28, 40, 52}) check(Instrument::Bass, n);
    for (int n : {36, 48, 60, 72}) { check(Instrument::Piano, n); check(Instrument::ElectricPiano, n); }
    for (int n : {45, 57, 69}) check(Instrument::NylonGuitar, n);
    for (int n : {28, 38, 47}) { check(Instrument::UprightBass, n); check(Instrument::Tuba, n); }
    for (auto i : {Instrument::UprightPiano, Instrument::PipeOrgan, Instrument::Harp, Instrument::Strings, Instrument::DrawbarOrgan, Instrument::Pluck})
        for (int n : {48, 60, 72}) check(i, n);
    for (auto i : {Instrument::Trombone, Instrument::FrenchHorn, Instrument::Bassoon}) for (int n : {48, 55, 62}) check(i, n);
    for (auto i : {Instrument::Violin, Instrument::Trumpet, Instrument::Flute, Instrument::Clarinet, Instrument::Oboe, Instrument::Marimba}) for (int n : {64, 70, 79}) check(i, n);
    if (!InstrumentPack::get(Instrument::SteelGuitar)) return;  // these exist only as recordings
    for (auto i : {Instrument::SteelGuitar, Instrument::Banjo, Instrument::Cello, Instrument::TenorSax, Instrument::BaritoneSax}) for (int n : {45, 52, 61}) check(i, n);
    for (auto i : {Instrument::Accordion, Instrument::Harpsichord, Instrument::DanTranh, Instrument::AltoSax, Instrument::ChoirAah, Instrument::ChoirOoh}) for (int n : {55, 60, 70}) check(i, n);
    for (auto i : {Instrument::Ukulele, Instrument::Erhu, Instrument::SopranoSax, Instrument::Harmonica, Instrument::SteelDrum, Instrument::Handpan, Instrument::Kalimba}) for (int n : {64, 67, 74}) check(i, n);
    for (int n : {67, 76, 84}) check(Instrument::Recorder, n);
}

static void articulationsDiffer() {
    const auto level = [](Articulation a, size_t from, size_t to) {
        auto e = engine(); e->post(note(0, 36, a));
        return rms(run(*e, 48000), from, to);
    };
    CHECK(level(Articulation::PalmMute, 0, 2400) > 0.05);
    CHECK(level(Articulation::PalmMute, 24000, 36000) < 0.1 * level(Articulation::Open, 24000, 36000));
    CHECK(level(Articulation::Dead, 9600, 24000) < 0.1 * level(Articulation::PalmMute, 4800, 9600));
    auto e = engine(); e->post(note(0, 40, Articulation::Harmonic));
    const double want = 3 * 440 * std::exp2((40 - 69) / 12.0);
    CHECK(std::fabs(pitch(run(*e, 48000), want) / want - 1) < 0.01);
}

static void noteOffAndPanicSilence() {
    for (auto type : {Event::Type::NoteOff, Event::Type::AllNotesOff}) {
        auto e = engine(); e->post(note(0, 40)); run(*e, 4800);
        e->post({type, 0, 40}); run(*e, 24000);
        CHECK(rms(run(*e, 4800), 0, 4800) < 1e-3);
    }
}

static void muteSoloAndPan() {
    auto e = engine();
    e->setTrackMix(5, 0.7f, 0, false, true); run(*e, 9600);
    e->post(note(0, 40));
    CHECK(rms(run(*e, 4800), 0, 4800) < 1e-3);
    e->setTrackMix(5, 0.7f, 0, false, false); run(*e, 4800);
    CHECK(rms(run(*e, 4800), 0, 4800) > 0.01);
    e->setTrackMix(0, 0.7f, 1.f, false, false); run(*e, 9600);
    auto b = run(*e, 4800); double l = 0, r = 0;
    for (size_t i = 0; i < 4800; ++i) { l += std::fabs(b[2 * i]); r += std::fabs(b[2 * i + 1]); }
    CHECK(l < 0.01 * r);
}

static void effectsSurviveExtremes() {
    for (int fx = 0; fx < kNumFx; ++fx) for (int extreme = 0; extreme < 2; ++extreme) {
        auto e = engine(); e->setFxChain(0, uint64_t(fx + 1));
        for (int p = 0; p < kFxParams; ++p) e->setFxParam(0, fx, p, extreme ? 1e9f : -1e9f);  // clamped
        e->post(note(0, 36, Articulation::Open, 1.f));
        CHECK(sane(run(*e, 24000)));
    }
}

static void silenceStaysSilentThroughEveryEffect() {
    auto e = engine(); e->setFxChain(0, allFx());
    e->post(note(0, 40, Articulation::Dead, 0.f));  // wakes the track without exciting it
    CHECK(rms(run(*e, 9600), 0, 9600) < 1e-5);
}

static void delayRepeatsInTimeAndTailsDie() {
    auto e = engine(Instrument::Drums); e->setBpm(120);
    e->setFxChain(0, chain({FxType::Delay}));
    e->setFxParam(0, int(FxType::Delay), 0, 4);   // quarter notes = 24000 frames
    e->setFxParam(0, int(FxType::Delay), 3, 100);
    e->post(note(0, 37));
    auto b = run(*e, 60000);
    CHECK(rms(b, 24000, 25000) > 0.02); CHECK(rms(b, 20000, 23900) < 1e-3); CHECK(rms(b, 48000, 49000) > 0.005);
    e->setFxChain(0, 0); run(*e, 4800); e->setFxChain(0, chain({FxType::Delay}));
    CHECK(rms(run(*e, 48000), 0, 48000) < 1e-3);  // no stale echo after re-enabling
}

static void ampAliasingIsLow() {
    FxRack rack; rack.prepare(48000);
    std::array<FxValues, kNumFx> v{};
    for (int f = 0; f < kNumFx; ++f) for (int p = 0; p < kFxParams; ++p) v[f][p] = kFxRanges[f][p].def;
    v[int(FxType::Amp)][7] = 0;  // no cabinet, worst case
    const int n = 48000; const double f0 = 3000 + 7;
    std::vector<float> l(n), r(n);
    for (int i = 0; i < n; ++i) l[i] = r[i] = 0.5f * float(std::sin(2 * M_PI * f0 * i / 48000));
    for (int i = 0; i < n; i += 240) rack.process(uint64_t(int(FxType::Amp) + 1), v, {}, nullptr, &l[i], &r[i], 240);
    double total = 0, harmonic = 0;  // project out the true harmonics; what remains is aliasing
    std::vector<double> res(l.begin() + n / 2, l.end());
    for (double x : res) total += x * x;
    for (int h = 1; h * f0 < 24000; ++h) {
        double c = 0, s = 0; const double w = 2 * M_PI * f0 * h / 48000;
        for (size_t i = 0; i < res.size(); ++i) { c += res[i] * std::cos(w * double(i)); s += res[i] * std::sin(w * double(i)); }
        harmonic += 2 * (c * c + s * s) / double(res.size());
    }
    const double db = 10 * std::log10(std::max(1e-12, (total - harmonic) / total));
    std::printf("amp aliasing %.1f dB\n", db);
    CHECK(db < -30);  // 1/n harmonics folding around 192 kHz limit this to about -36
}

static void denseLoadStaysBoundedWithoutAllocating() {
    auto e = std::make_unique<EngineCore>();
    std::vector<SeqNote> song;
    for (int i = 0; i < 2000; ++i) song.push_back({i * 0.05, i * 0.05 + 0.3, uint8_t(i % 8), uint8_t(24 + i * 7 % 60), Articulation(i & 3), 1.f});
    for (int t = 0; t < 8; ++t) { e->setInstrument(t, t * 5 % int(Instrument::Count)); e->setFxChain(t, allFx()); }
    e->setSequence(song); e->setLoop(true, 0, 16); e->post({Event::Type::Play});
    gAllocs = 0;
    for (int i = 0; i < 60; ++i) {
        CHECK(sane(run(*e, 4000, 333)));
        e->setSequence(song);
    }
    CHECK(gAllocs == 0);
}

static void invalidInputIsIgnored() {
    auto e = engine();
    e->setTrackMix(99, 1, 0, false, false); e->setTrackMix(0, NAN, 0, false, false); e->setBpm(NAN); e->setTimeSignature(4, 3);
    e->setInstrument(0, 77); e->setFxParam(0, 50, 0, 1); e->setFxChain(0, ~0ull); e->setLoop(true, 3, 3);
    e->setSequence({{NAN, 1, 0, 60}, {0, 1, 99, 60}, {2, 1, 0, 60}});
    e->post({Event::Type::NoteOn, 200, 40, Articulation::Open, 1.f}); e->post({Event::Type::Play});
    CHECK(sane(run(*e, 960)));
}

static void prepareDropsStaleNotesButKeepsTransport() {
    auto e = engine();
    e->post(note(0, 40)); e->post({Event::Type::Play});
    e->prepare(44100);
    CHECK(rms(run(*e, 4800), 0, 4800) < 1e-6);
    CHECK(e->playing());
}

static void queueIsOrderedAcrossThreads() {
    static SpscQueue<int, 64> q;
    constexpr int kN = 200000;
    std::thread producer([] { for (int i = 0; i < kN;) if (q.push(i)) ++i; else std::this_thread::yield(); });
    bool ok = true;
    for (int i = 0, v; i < kN;) if (q.pop(v)) ok &= v == i++; else std::this_thread::yield();
    producer.join();
    CHECK(ok);
    SpscQueue<int, 4> small;
    for (int i = 0; i < 4; ++i) CHECK(small.push(i));
    CHECK(!small.push(4));
}

static const std::string kA1 = CAPTURES "Example High Gain A1.nam", kA2 = CAPTURES "Example High Gain A2.nam";

static std::filesystem::path writeWav(const char* name, const std::vector<float>& x, uint32_t rate) {
    const auto path = std::filesystem::temp_directory_path() / (std::to_string(getpid()) + name);
    std::ofstream f(path, std::ios::binary);
    const auto u32 = [&](uint32_t v) { f.write(reinterpret_cast<const char*>(&v), 4); };
    const uint32_t bytes = uint32_t(x.size() * 4);
    f << "RIFF"; u32(36 + bytes); f << "WAVEfmt "; u32(16); u32(3 | 1u << 16); u32(rate); u32(rate * 4); u32(4 | 32u << 16); f << "data"; u32(bytes);
    f.write(reinterpret_cast<const char*>(x.data()), bytes);
    return path;
}

static void capturesAreLoudnessMatchedAndDistort() {
    double level[2];
    for (int k = 0; k < 2; ++k) {
        auto e = engine();
        e->setNeural(0, NeuralUnit::Capture, NeuralUnit::loadCapture(k ? kA2 : kA1, 48000));
        e->setFxChain(0, chain({FxType::Neural}));
        e->post(note(0, 36)); e->post(note(0, 43)); e->post(note(0, 48));
        const auto b = run(*e, 48000);
        CHECK(sane(b));
        level[k] = rms(b, 4800, 48000);
        // Compression is what a cranked amp does: a second later the chord has barely decayed.
        CHECK(rms(b, 40000, 48000) > 0.35 * rms(b, 4800, 12800));
        double side = 0; for (size_t i = 9600; i < b.size(); i += 2) side = std::max(side, double(std::fabs(b[i] - b[i + 1])));
        CHECK(side > 0.02);  // double tracking survives
        e->setFxParam(0, int(FxType::Neural), 6, 0.f);
        run(*e, 48000);  // the old right-channel filter state has to die away
        const auto m = run(*e, 4800);
        side = 0; for (size_t i = 0; i < m.size(); i += 2) side = std::max(side, double(std::fabs(m[i] - m[i + 1])));
        CHECK(side < 3e-4);  // rounding in the cabinet's low filters never quite settles
        std::printf("capture %d rms %.3f\n", k + 1, level[k]);
    }
    CHECK(level[0] > 0.04 && level[0] < 0.6 && level[1] > 0.04 && level[1] < 0.6);
}

static void capturesSleepOnSilenceAndUnload() {
    auto e = engine();
    e->setNeural(0, NeuralUnit::Capture, NeuralUnit::loadCapture(kA1, 48000));
    e->setFxChain(0, chain({FxType::Neural}));
    e->post(note(0, 40)); run(*e, 9600);
    e->post({Event::Type::AllNotesOff});
    CHECK(rms(run(*e, 48000), 47000, 48000) == 0.0);
    e->post(note(0, 40));
    CHECK(rms(run(*e, 9600), 4800, 9600) > 0.03);
    e->setNeural(0, NeuralUnit::Capture, std::make_unique<NeuralUnit>());
    CHECK(sane(run(*e, 4800)));
}

static void impulsesKeepTheirGainAcrossSampleRates() {
    double level[2];
    for (int k = 0; k < 2; ++k) {
        const double rate = k ? 48000 : 44100;
        std::vector<float> ir(size_t(rate * 0.1));
        for (size_t i = 0; i < ir.size(); ++i) ir[i] = float(0.3 * std::exp(-double(i) / rate * 400) * std::sin(6.2831853 * 900 * double(i) / rate));
        const auto path = writeWav(k ? "a.wav" : "b.wav", ir, uint32_t(rate));
        auto e = engine();
        e->setNeural(0, NeuralUnit::Impulse, NeuralUnit::loadImpulse(path, 48000));
        std::filesystem::remove(path);
        e->setFxParam(0, int(FxType::Neural), 7, 2.f);
        e->setFxChain(0, chain({FxType::Neural}));
        e->post(note(0, 48));
        level[k] = rms(run(*e, 24000), 2400, 24000);
    }
    CHECK(level[1] > 1e-3); CHECK(std::fabs(level[0] / level[1] - 1) < 0.03);
    std::printf("impulse rms %.4f / %.4f\n", level[0], level[1]);
}

static void unusableFilesAreRefused() {
    const auto refused = [](auto&& f) { try { f(); return false; } catch (const std::exception&) { return true; } };
    const auto path = std::filesystem::temp_directory_path() / (std::to_string(getpid()) + "bad.nam");
    for (const char* text : {"", "not json", "{}", R"({"version":"0.5.0","architecture":"Nope","config":{},"weights":[]})", R"({"version":"99.0.0","architecture":"LSTM","config":{},"weights":[]})"}) {
        std::ofstream(path) << text;
        CHECK(refused([&] { NeuralUnit::loadCapture(path, 48000); }));
    }
    CHECK(refused([&] { NeuralUnit::loadImpulse(path, 48000); }));
    std::filesystem::remove(path);
    CHECK(refused([&] { NeuralUnit::loadCapture("/no/such/file.nam", 48000); }));
    const auto silent = writeWav("silent.wav", std::vector<float>(100), 48000);
    CHECK(refused([&] { NeuralUnit::loadImpulse(silent, 48000); }));
    std::filesystem::remove(silent);
}

// --- Dynamics, movement and colour ---------------------------------------------------------

struct Rack {  // one effect at a time, on any signal
    FxRack fx;
    std::array<FxValues, kNumFx> v{};
    Rack(float sr = 48000) { fx.prepare(sr); for (int f = 0; f < kNumFx; ++f) for (int p = 0; p < kFxParams; ++p) v[f][p] = kFxRanges[f][p].def; }
    void run(FxType t, std::vector<float>& l, std::vector<float>& r, FxTime time = {}, int block = 240) {
        for (size_t i = 0; i < l.size(); i += block) {
            const int n = int(std::min<size_t>(block, l.size() - i));
            fx.process(chain({t}), v, time, nullptr, &l[i], &r[i], n);
            time.beat += n * time.bpm / 60 / 48000;
        }
    }
    float& at(FxType t, int p) { return v[size_t(t)][size_t(p)]; }
};
static std::vector<float> tone(double hz, float level, int n = 48000) {
    std::vector<float> x(n);
    for (int i = 0; i < n; ++i) x[i] = level * float(std::sin(2 * M_PI * hz * i / 48000));
    return x;
}
static double level(const std::vector<float>& x, size_t from, size_t to) { double s = 0; for (size_t i = from; i < to; ++i) s += double(x[i]) * x[i]; return std::sqrt(s / double(to - from)); }
static double db(double a, double b) { return 20 * std::log10(a / b); }
static double loudest(const std::vector<float>& x) { double m = 0; for (float v : x) m = std::max<double>(m, std::fabs(v)); return m; }

static void limiterHoldsItsCeiling() {
    dsp::Rng rng;
    for (float release : {10.f, 300.f}) {
        Rack k; k.at(FxType::Limiter, 0) = 18; k.at(FxType::Limiter, 1) = -1; k.at(FxType::Limiter, 2) = release;
        std::vector<float> l(96000), r(96000);
        for (size_t i = 0; i < l.size(); ++i) { const float burst = i / 9000 % 2 ? 0.02f : 0.9f; l[i] = rng.bipolar() * burst; r[i] = i % 7001 ? 0.f : 1.f; }
        k.run(FxType::Limiter, l, r, {}, 113);
        CHECK(loudest(l) <= dsp::dbToGain(-1) + 1e-6); CHECK(loudest(r) <= dsp::dbToGain(-1) + 1e-6);
        std::printf("limited noise reaches %.2f\n", loudest(l)); CHECK(loudest(l) > 0.5);
        CHECK(k.fx.reduction(FxType::Limiter) > 3);
    }
    // Quiet music passes untouched, 77 samples late.
    Rack k; auto l = tone(440, 0.5f), r = l; const auto dry = l;
    k.run(FxType::Limiter, l, r);
    double off = 0; for (size_t i = 200; i < l.size(); ++i) off = std::max<double>(off, std::fabs(l[i] - dry[i - 77]));
    CHECK(off < 1e-5); CHECK(k.fx.reduction(FxType::Limiter) == 0);
    // A tone at a quarter of the sample rate, whose samples all miss its peaks by 3 dB.
    std::vector<float> a(48000); for (size_t i = 0; i < a.size(); ++i) a[i] = float(std::sin(M_PI / 2 * double(i) + M_PI / 4));
    auto b = a; k.run(FxType::Limiter, a, b);
    CHECK(std::fabs(db(loudest(a), std::sqrt(0.5)) + 0.3) < 0.2);
}

static void bandsAreTamedApart() {
    Rack k; const auto low = tone(60, 0.5f), high = tone(8000, 0.5f);
    std::vector<float> both(48000); for (size_t i = 0; i < both.size(); ++i) both[i] = low[i] + 0.05f * high[i];
    // With nothing to do, the bands add up to what went in, at any pitch.
    for (int b = 0; b < 3; ++b) k.at(FxType::Multiband, b) = 0;
    k.at(FxType::Multiband, 6) = 0;
    for (double hz : {50., 160., 700., 3000., 9000.}) { auto l = tone(hz, 0.1f), r = l; Rack q = Rack(); q.v = k.v; q.run(FxType::Multiband, l, r); CHECK(std::fabs(db(level(l, 24000, 48000), 0.1 / std::sqrt(2))) < 0.1); }
    k.at(FxType::Multiband, 0) = -40;
    auto l = both, r = both; k.run(FxType::Multiband, l, r);
    double in = 0, out = 0; for (size_t i = 24000; i < 48000; ++i) { in += both[i] * high[i]; }
    double c = 0, q = 0; for (size_t i = 24000; i < 48000; ++i) { const double w = 2 * M_PI * 8000 * double(i) / 48000; c += l[i] * std::cos(w); q += l[i] * std::sin(w); }
    out = std::hypot(c, q) * 0.5; CHECK(std::fabs(db(out, in)) < 0.3);
    CHECK(db(level(l, 24000, 48000), level(both, 24000, 48000)) < -15);

    // Sibilance goes, the voice stays.
    for (double hz : {300., 9000.}) { Rack d; auto x = tone(hz, 0.5f), y = x; d.run(FxType::DeEsser, x, y); const double by = db(level(x, 24000, 48000), 0.5 / std::sqrt(2)); CHECK(hz < 1000 ? std::fabs(by) < 0.3 : by > -10 && by < -7.3); }
}

static void movementFollowsTheSong() {
    // Square, in quarters, from the middle of a beat: off first, then on with the next beat.
    Rack k; k.at(FxType::Tremolo, 1) = 100; k.at(FxType::Tremolo, 2) = 3; k.at(FxType::Tremolo, 3) = 2;
    std::vector<float> l(48000, 0.5f), r = l; k.run(FxType::Tremolo, l, r, {120, 7.5, true});
    CHECK(level(l, 6000, 11900) < 0.01); CHECK(level(l, 14000, 23900) > 0.49); CHECK(level(l, 26000, 35900) < 0.01);
    k.at(FxType::Tremolo, 4) = 1; l.assign(48000, 0.5f); r = l; k.run(FxType::Tremolo, l, r, {120, 0, true});
    CHECK(level(l, 2000, 11900) > 0.49); CHECK(level(r, 2000, 11900) < 0.01);

    // Low pass and high pass, standing still, then opened by a loud sound.
    for (int type : {0, 2}) {
        Rack f; f.at(FxType::Filter, 1) = 0; f.at(FxType::Filter, 3) = 0; f.at(FxType::Filter, 7) = float(type);
        auto a = tone(100, 0.3f), b = a; f.run(FxType::Filter, a, b); auto c = tone(8000, 0.3f), d = c; f.run(FxType::Filter, c, d);
        const double lo = db(level(a, 24000, 48000), 0.3 / std::sqrt(2)), hi = db(level(c, 24000, 48000), 0.3 / std::sqrt(2));
        CHECK(type ? lo < -30 && hi > -1 : lo > -1 && hi < -30);
    }
    Rack f; f.at(FxType::Filter, 3) = 0; f.at(FxType::Filter, 0) = 300; auto a = tone(2000, 0.5f), b = a; f.run(FxType::Filter, a, b);
    f.at(FxType::Filter, 2) = 100; auto c = tone(2000, 0.5f), d = c; f.run(FxType::Filter, c, d);
    CHECK(db(level(c, 24000, 48000), level(a, 24000, 48000)) > 15);
}

static void colourAndWidth() {
    Rack k; k.at(FxType::Crusher, 1) = 3; k.at(FxType::Crusher, 2) = 10;
    auto l = tone(200, 0.9f), r = l; k.run(FxType::Crusher, l, r);
    int changes = 0; for (size_t i = 1; i < l.size(); ++i) { changes += l[i] != l[i - 1]; CHECK(std::fabs(l[i] * 4 - std::round(l[i] * 4)) < 1e-5f); }
    CHECK(changes > 400 && changes <= 4800);

    Rack w; auto a = tone(440, 0.4f), b = a; const auto dry = a; w.run(FxType::Image, a, b);
    double apart = 0, sum = 0; for (size_t i = 0; i < a.size(); ++i) { apart += std::fabs(a[i] - b[i]); sum = std::max<double>(sum, std::fabs(0.5 * (a[i] + b[i]) - dry[i])); }
    CHECK(apart / 48000 > 0.05); CHECK(sum < 1e-5);  // the same as before in mono

    // Whatever the knobs say, nothing runs away.
    dsp::Rng rng;
    for (int id = 0; id < kNumFx; ++id) {
        const auto t = static_cast<FxType>(id);
        // How loud the knobs alone may make it.
        const double bound = t == FxType::Neural ? 2000 : t == FxType::Multiband || t == FxType::Amp || t == FxType::Gain || t == FxType::Eq || t == FxType::GraphicEq || t == FxType::Compressor || t == FxType::Transient || t == FxType::DynamicEq || t == FxType::MatchEq ? 400 : 60;
        for (int turn = 0; turn < 40; ++turn) {
            Rack x(turn % 2 ? 48000 : 192000);
            for (int p = 0; p < kFxParams; ++p) { const auto g = kFxRanges[int(t)][p]; x.at(t, p) = turn % 4 == 0 ? g.max : turn % 4 == 1 ? g.min : g.min + (g.max - g.min) * rng.unipolar(); }
            std::vector<float> p(12000), q(12000); for (size_t i = 0; i < p.size(); ++i) p[i] = q[i] = rng.bipolar();
            gAllocs = 0;
            x.run(t, p, q, {97, -3.3, turn % 3 == 0}, 1 + turn * 6);
            CHECK(gAllocs == 0);
            const double most = std::max(loudest(p), loudest(q));
            if (!(std::isfinite(most) && most < bound)) std::printf("effect %d turn %d: %f\n", int(t), turn, most);
            CHECK(std::isfinite(most) && most < bound);
        }
    }
}

static double part(const std::vector<float>& x, double hz, size_t from = 24000) {  // how much of one pitch, as an amplitude
    double c = 0, s = 0; const double w = 2 * M_PI * hz / 48000;
    for (size_t i = from; i < x.size(); ++i) { c += x[i] * std::cos(w * double(i)); s += x[i] * std::sin(w * double(i)); }
    return 2 * std::hypot(c, s) / double(x.size() - from);
}

static void knobsAndSwitchesDoNotClick() {
    // A jump would spread over all pitches. What is far above a low tone shows it.
    const auto clicks = [](FxType t, auto&& change) {
        Rack k; auto l = tone(100, 0.4f, 24000), r = l;
        k.run(t, l, r); change(k);
        l = tone(100, 0.4f, 24000); r = l;
        k.run(t, l, r);
        dsp::Biquad hp[2]; for (auto& f : hp) f.highPass(6000, 0.7f, 48000);
        double most = 0; for (size_t i = 0; i < 12000; ++i) { const float y = hp[1].tick(hp[0].tick(l[i], 0), 0); if (i > 60) most = std::max<double>(most, std::fabs(y)); }
        std::printf("click %.5f\n", most); return most;
    };
    CHECK(clicks(FxType::Gain, [](Rack& k) { k.at(FxType::Gain, 0) = -20; }) < 1e-3);
    CHECK(clicks(FxType::Gain, [](Rack& k) { k.at(FxType::Gain, 3) = 3; }) < 1e-3);
    CHECK(clicks(FxType::Eq, [](Rack& k) { k.at(FxType::Eq, 1) = 12; }) < 1e-3);
    CHECK(clicks(FxType::GraphicEq, [](Rack& k) { k.at(FxType::GraphicEq, 2) = -12; }) < 1e-3);
    CHECK(clicks(FxType::Delay, [](Rack& k) { k.at(FxType::Delay, 3) = 0; }) < 1e-3);
    // Bypassing fades rather than cuts.
    FxRack fx; fx.prepare(48000); Rack k; k.at(FxType::Gain, 0) = 12;
    double jump = 0; float last = 0; auto x = tone(100, 0.2f);
    for (size_t i = 0; i < x.size(); i += 240) {
        std::vector<float> y(x.begin() + long(i), x.begin() + long(i) + 240), z = y;
        fx.process(chain({FxType::Gain}) | (i / 12000 % 2 ? 0x80 : 0), k.v, {}, nullptr, y.data(), z.data(), 240);
        for (float v : y) { jump = std::max<double>(jump, std::fabs(v - last)); last = v; }
    }
    CHECK(jump < 0.02);  // the loud tone itself moves by 0.0104
}

static void equalisersHitTheirMarks() {
    const auto at = [](Rack& k, FxType t, double hz) { Rack q; q.v = k.v; auto l = tone(hz, 0.1f), r = l; q.run(t, l, r); return db(part(l, hz), 0.1); };
    Rack g; for (int b = 0; b < 10; ++b) g.at(FxType::GraphicEq, b) = b == 5 ? 9.f : 0.f;
    CHECK(std::fabs(at(g, FxType::GraphicEq, 1000) - 9) < 0.2); CHECK(std::fabs(at(g, FxType::GraphicEq, 125)) < 0.5); CHECK(std::fabs(at(g, FxType::GraphicEq, 8000)) < 0.5);
    double before = 0;
    for (int slope = 0; slope < 3; ++slope) {  // an octave below the corner: 12, 24 and 48 dB down, and 3 dB at it
        Rack e; e.at(FxType::Eq, 0) = 200; e.at(FxType::Eq, 12) = float(slope);
        CHECK(std::fabs(at(e, FxType::Eq, 200) + 3) < 0.2);
        const double down = at(e, FxType::Eq, 100); CHECK(std::fabs(down + 12 * (1 << slope)) < 1); CHECK(down < before); before = down;
    }
    Rack narrow; narrow.at(FxType::Eq, 2) = 1000; narrow.at(FxType::Eq, 3) = 12; const double wide = at(narrow, FxType::Eq, 1400); narrow.at(FxType::Eq, 10) = 8;
    CHECK(std::fabs(at(narrow, FxType::Eq, 1000) - 12) < 0.2); CHECK(at(narrow, FxType::Eq, 1400) < wide - 3);
}

static void pitchToolsAreInTune() {
    for (int semitones : {-12, -5, 7, 12}) {
        Rack k; k.at(FxType::PitchShift, 0) = float(semitones); k.at(FxType::PitchShift, 2) = 100;
        auto l = tone(220, 0.4f, 96000), r = l; k.run(FxType::PitchShift, l, r);
        const double want = 220 * std::exp2(semitones / 12.0), got = part(l, want, 48000);
        std::printf("shift by %d: %.3f of 0.4, rest %.3f\n", semitones, got, part(l, 220, 48000));
        CHECK(got > 0.33); CHECK(part(l, 220, 48000) < 0.02);
    }
    Rack t; for (double hz : {30.87, 82.41, 110., 440., 987.}) {
        std::vector<float> l(48000); for (size_t i = 0; i < l.size(); ++i) for (int h = 1; h < 6; ++h) l[i] += float(0.2 / h * std::sin(2 * M_PI * hz * h * double(i) / 48000 + h));
        auto r = l; const auto dry = l; t.run(FxType::Tuner, l, r);
        const double cents = 1200 * std::log2(t.fx.reading(FxType::Tuner, 0) / hz); std::printf("tuner %.2f Hz: %.2f cents off\n", hz, cents);
        CHECK(std::fabs(cents) < 2); CHECK(l == dry);
    }
    std::vector<float> none(48000); auto too = none; t.run(FxType::Tuner, none, too); CHECK(t.fx.reading(FxType::Tuner, 0) == 0);
    // 40 cents above A goes to A; in C major, a B flat a little sharp goes to B.
    for (const auto& [from, to, scale] : {std::tuple{0.4, 0.0, 0}, {1.1, 2.0, 1}}) {
        Rack c; c.at(FxType::PitchCorrect, 1) = float(scale); c.at(FxType::PitchCorrect, 2) = 5;
        auto l = tone(220 * std::exp2(from / 12), 0.4f, 96000), r = l; c.run(FxType::PitchCorrect, l, r);
        const double got = part(l, 220 * std::exp2(to / 12), 72000); std::printf("corrected: %.3f of 0.4\n", got); CHECK(got > 0.33);
        CHECK(std::fabs(c.fx.reading(FxType::PitchCorrect, 1) - (57 + to)) < 0.01);
    }
    Rack o; o.at(FxType::Octaver, 0) = 100; o.at(FxType::Octaver, 3) = 0; auto l = tone(110, 0.4f), r = l; o.run(FxType::Octaver, l, r);
    CHECK(part(l, 55) > 0.2); CHECK(part(l, 55) > 3 * part(l, 110));
    Rack f; f.at(FxType::RingMod, 0) = 100; f.at(FxType::RingMod, 2) = 100;
    for (int kind = 0; kind < 3; ++kind) {
        f.at(FxType::RingMod, 1) = float(kind); auto a = tone(1000, 0.4f), b = a; f.run(FxType::RingMod, a, b);
        const double up = part(a, 1100), down = part(a, 900); CHECK(kind == 2 ? up < 0.004 : up > (kind ? 0.39 : 0.19)); CHECK(kind == 1 ? down < 0.004 : down > (kind ? 0.39 : 0.19));
    }
}

static void roomsAreAsRecorded() {
    // Against plain convolution, through all three ways it is worked out, in blocks of odd sizes.
    dsp::Rng rng;
    Sample h; h.rate = 48000; h.left.resize(30000); h.right.resize(30000);
    for (size_t i = 0; i < h.left.size(); ++i) { const float e = std::exp(-float(i) / 7000); h.left[i] = rng.bipolar() * e; h.right[i] = rng.bipolar() * e; }
    h.left[0] = h.right[0] = 1;
    double energy = 0; for (const auto* x : {&h.left, &h.right}) for (size_t i = 0; i < x->size(); ++i) { const double v = double((*x)[i]) * std::min(1.0, double(x->size() - 1 - i) / 1500); energy += v * v; }
    const double gain = 0.7 / std::sqrt(0.5 * energy);
    Room room(h, 48000);
    std::vector<float> l(40000), r(40000), a(40000), b(40000); for (size_t i = 0; i < 3000; ++i) { l[i] = rng.bipolar(); r[i] = rng.bipolar(); }
    gAllocs = 0; gForbidAlloc = true;
    for (size_t i = 0, k = 0; i < l.size(); ++k) { const int n = int(std::min<size_t>(1 + k * 37 % 256, l.size() - i)); room.process(&l[i], &r[i], &a[i], &b[i], n, 1.f); i += size_t(n); }
    gForbidAlloc = false; CHECK(gAllocs == 0);
    double off = 0, size = 0;
    for (size_t i : {0u, 1u, 127u, 128u, 129u, 2000u, 8191u, 8192u, 8300u, 12287u, 12288u, 20000u, 31000u, 32900u, 39000u}) {
        for (int c = 0; c < 2; ++c) {
            const auto &x = c ? r : l, &t = c ? h.right : h.left; const auto& y = c ? b : a;
            double want = 0; for (size_t k = 0; k < 3000 && k <= i; ++k) if (i - k < t.size()) want += double(x[k]) * t[i - k] * std::min(1.0, double(t.size() - 1 - (i - k)) / 1500) * gain;
            off = std::max(off, std::fabs(want - y[i])); size = std::max(size, std::fabs(want));
        }
    }
    std::printf("room: %.6f off, of %.3f\n", off, size); CHECK(off < 1e-4 * size);

    // As an effect: silent rooms are refused, a shorter one dies sooner, and with none chosen the sound stays as it is.
    bool refused = false; try { Sample none; none.left.resize(1000); Room x(none, 48000); } catch (const std::exception&) { refused = true; }
    CHECK(refused);
    const auto path = writeWav("room.wav", h.left, 48000);
    auto unit = NeuralUnit::load(NeuralUnit::Space, path, 48000); std::filesystem::remove(path);
    double late[2];
    for (int k = 0; k < 2; ++k) {
        Rack x; x.fx.setNeural(nullptr, nullptr, unit.get()); x.at(FxType::Convolution, 0) = 100; x.at(FxType::Convolution, 7) = 1; x.at(FxType::Convolution, 2) = k ? 30.f : 100.f;
        auto p = tone(500, 0.4f, 48000); std::fill(p.begin() + 12000, p.end(), 0.f); auto q = p; x.run(FxType::Convolution, p, q);
        CHECK(level(p, 6000, 12000) > 0.02); late[k] = level(p, 24000, 30000); CHECK(loudest(std::vector<float>(p.begin() + 47000, p.end())) < 1e-6);
    }
    CHECK(late[1] < 0.3 * late[0]); CHECK(late[0] > 1e-4);
    Rack none; auto p = tone(500, 0.4f), q = p; const auto dry = p; none.run(FxType::Convolution, p, q); CHECK(p == dry);
}

static void equalisersListen() {
    // Loud lows are turned down and soft ones left alone; the highs stay.
    const auto through = [](float hz, float at, float range) { Rack k; k.at(FxType::DynamicEq, 0) = 200; for (int b : {1, 2}) k.at(FxType::DynamicEq, 4 * b + 3) = 0; k.at(FxType::DynamicEq, 3) = range; auto l = tone(hz, at), r = l; k.run(FxType::DynamicEq, l, r); return db(level(l, 24000, 48000), at / std::sqrt(2)); };
    CHECK(through(200, 0.5f, -9) < -8.5); CHECK(std::fabs(through(200, 0.01f, -9)) < 0.1); CHECK(std::fabs(through(5000, 0.5f, -9)) < 0.2); CHECK(through(200, 0.5f, 6) > 5.5);
    Rack m; m.at(FxType::MatchEq, 7) = 9;
    const double hz = 40 * std::pow(400, 7 / 13.0);
    const auto at = [&](double f) { Rack k; k.v = m.v; auto l = tone(f, 0.1f), r = l; k.run(FxType::MatchEq, l, r); return db(level(l, 24000, 48000), 0.1 / std::sqrt(2)); };
    CHECK(std::fabs(at(hz) - 9) < 0.2); CHECK(std::fabs(at(hz / 6)) < 0.5); m.at(FxType::MatchEq, 14) = 0; CHECK(std::fabs(at(hz)) < 0.01);
}

static void spectraFreezeAndClean() {
    // With nothing to do it gives back what it got, as late as it says.
    Rack k; k.at(FxType::Spectral, 0) = 0; auto l = tone(440, 0.3f), r = l; const auto dry = l; k.run(FxType::Spectral, l, r, {}, 113);
    double off = 0; for (size_t i = 6000; i < l.size(); ++i) off = std::max<double>(off, std::fabs(l[i] - dry[i - 2048]));
    std::printf("spectral: %.6f off\n", off); CHECK(off < 1e-4); CHECK(k.fx.latency(chain({FxType::Spectral})) == 2048);
    // Held, it goes on for as long as you like, on the same pitch.
    k.at(FxType::Spectral, 2) = 1; std::vector<float> a(96000), b(96000); k.run(FxType::Spectral, a, b);
    std::printf("frozen: %.3f, %.3f of it 440 Hz\n", level(a, 72000, 96000), part(a, 440, 72000)); CHECK(std::fabs(db(level(a, 72000, 96000), 0.3 / std::sqrt(2))) < 1.5);
    CHECK(part(a, 440, 72000) > 0.15); CHECK(part(a, 550, 72000) < 0.03);
    // Hiss goes, the tone above it stays.
    dsp::Rng rng; Rack c; c.at(FxType::Spectral, 0) = 2; c.at(FxType::Spectral, 1) = 100; c.at(FxType::Spectral, 3) = -40;
    std::vector<float> n(48000); for (float& v : n) v = 0.02f * rng.bipolar(); auto m = n; const double before = level(n, 24000, 48000); c.run(FxType::Spectral, n, m);
    CHECK(db(level(n, 24000, 48000), before) < -30); auto t = tone(1000, 0.3f), u = t; c.run(FxType::Spectral, t, u); CHECK(std::fabs(part(t, 1000) - 0.3) < 0.01);
}

static void momentsRepeatOnTheBeat() {
    // 120 a minute: a sixteenth is 6000 samples. Every bar, from its fourth beat on for a beat.
    std::vector<float> l(96000), r; for (size_t i = 0; i < l.size(); ++i) l[i] = float(i) / 96000; r = l; const auto dry = l;
    Rack k; k.run(FxType::BeatRepeat, l, r, {120, 0, true}, 113);
    for (size_t i = 0; i < 72000; i += 97) CHECK(l[i] == dry[i]);
    for (size_t i = 400; i < 5800; i += 97) for (size_t turn = 1; turn < 4; ++turn) CHECK(std::fabs(l[72000 + turn * 6000 + i] - dry[72000 + i + turn]) < 1e-3);
    // Without a chance it never does, and by hand it does at once, song or none.
    Rack never; never.at(FxType::BeatRepeat, 4) = 0; l = r = dry; never.run(FxType::BeatRepeat, l, r, {120, 0, true}); CHECK(l == dry);
    Rack hand; hand.at(FxType::BeatRepeat, 9) = 1; l = r = dry; hand.run(FxType::BeatRepeat, l, r); CHECK(std::fabs(l[50000] - dry[2000]) < 0.01);
    // Neither beginning nor ending clicks.
    Rack c; auto a = tone(100, 0.4f, 96000), b = a; c.run(FxType::BeatRepeat, a, b, {120, 0, true});
    double jump = 0; for (size_t i = 1; i < a.size(); ++i) jump = std::max<double>(jump, std::fabs(a[i] - a[i - 1])); std::printf("repeat jumps by %.4f\n", jump); CHECK(jump < 0.03);
}

static void voicesSpeakAndSing() {
    // The carrier takes on how loud the voice is at each pitch: a low voice opens the lows only.
    const auto speak = [](double voice, FxTime time = {}) {
        Rack k; std::vector<float> key = tone(voice, 0.4f), l(48000), r(48000);
        dsp::Rng rng; for (size_t i = 0; i < l.size(); ++i) l[i] = r[i] = 0.3f * rng.bipolar();
        k.at(FxType::Vocoder, 0) = 0; k.at(FxType::Vocoder, 9) = 0;
        for (size_t i = 0; i < l.size(); i += 240) k.fx.process(chain({FxType::Vocoder}), k.v, time, &key[i], &l[i], &r[i], 240);
        dsp::Biquad low, high; low.lowPass(900, 0.7f, 48000); high.highPass(900, 0.7f, 48000); auto h = l; for (float& v : l) v = low.tick(v, 0); for (float& v : h) v = high.tick(v, 0);
        std::printf("vocoder at %.0f Hz: %.3f below, %.3f above\n", voice, level(l, 24000, 48000), level(h, 24000, 48000)); return db(level(l, 24000, 48000), level(h, 24000, 48000));
    };
    CHECK(speak(250) > 12); CHECK(speak(3000) < -12);
    // Its own carrier plays the note, and nothing without a voice.
    Rack v; v.at(FxType::Vocoder, 1) = 57; auto l = tone(220, 0.4f), r = l; for (size_t i = 0; i < l.size(); ++i) l[i] = r[i] = l[i] * 0.5f + 0.2f * float(std::sin(2 * M_PI * 660 * double(i) / 48000));
    v.run(FxType::Vocoder, l, r); CHECK(part(l, 220) > 0.03); std::printf("vocoder: %.3f loud\n", level(l, 24000, 48000)); CHECK(level(l, 24000, 48000) > 0.05 && level(l, 24000, 48000) < 0.7);

    // C sung in C major: the third above is E, and the sixth below E. From D, a third is F, and so a minor one.
    const auto sing = [](int note, int steps, int want) {
        Rack k; k.at(FxType::Harmonizer, 2) = float(steps); k.at(FxType::Harmonizer, 3) = 100; k.at(FxType::Harmonizer, 8) = 0; k.at(FxType::Harmonizer, 9) = 0; k.at(FxType::Harmonizer, 10) = 0;
        std::vector<float> x(96000); const double hz = 440 * std::exp2((note - 69) / 12.0); for (size_t i = 0; i < x.size(); ++i) for (int h = 1; h < 12; ++h) x[i] += float(0.25 / h * std::sin(2 * M_PI * hz * h * double(i) / 48000));
        auto y = x; k.run(FxType::Harmonizer, x, y, {}, 113);
        const double to = 440 * std::exp2((want - 69) / 12.0), got = part(x, to, 48000), old = part(x, hz, 48000); std::printf("harmony of %d: %.3f at %d, %.3f left, %.3f in all\n", note, got, want, old, level(x, 48000, 96000));
        return got > 0.1 && old < 0.3 * got;
    };
    CHECK(sing(60, 2, 64)); CHECK(sing(62, 2, 65)); CHECK(sing(60, -5, 52)); CHECK(sing(60, 4, 67)); CHECK(sing(48, 7, 60));
}

static void loudnessFollowsTheStandard() {
    // EBU Tech 3341, cases 1 and 2: a stereo sine of 1 kHz at -23 dBFS reads -23 LUFS, and one at -33 reads -33. Case 3: quiet parts are gated.
    for (float at : {-23.f, -33.f}) {
        Rack k; auto l = tone(1000, dsp::dbToGain(at), 48000 * 5), r = l; k.run(FxType::Loudness, l, r, {120, 0, true});
        for (int i = 0; i < 3; ++i) CHECK(std::fabs(k.fx.reading(FxType::Loudness, i) - at) < 0.1);
        CHECK(std::fabs(k.fx.reading(FxType::Loudness, 3) - at) < 0.2);
    }
    Rack k; std::vector<float> l; for (auto [at, seconds] : {std::pair{-36.f, 3}, {-23.f, 18}, {-36.f, 3}}) { const auto x = tone(1000, dsp::dbToGain(at), 48000 * seconds); l.insert(l.end(), x.begin(), x.end()); }
    auto r = l; k.run(FxType::Loudness, l, r, {120, 0, true}); CHECK(std::fabs(k.fx.reading(FxType::Loudness, 2) + 23) < 0.1);
    // Samples that miss the peak by 3 dB.
    Rack p; std::vector<float> a(48000); for (size_t i = 0; i < a.size(); ++i) a[i] = 0.5f * float(std::sin(M_PI / 2 * double(i) + M_PI / 4));
    auto b = a; p.run(FxType::Loudness, a, b); std::printf("true peak %.2f of -6.02 dB\n", p.fx.reading(FxType::Loudness, 3)); CHECK(std::fabs(p.fx.reading(FxType::Loudness, 3) + 6.02) < 0.4);
}

static void dynamicsDoAsAsked() {
    const auto hit = [](float attack, float sustain, size_t from, size_t to) {
        Rack k; k.at(FxType::Transient, 0) = attack; k.at(FxType::Transient, 1) = sustain;
        auto l = tone(200, 0.3f); for (size_t i = 0; i < l.size(); ++i) l[i] *= i < 12000 ? 0.f : float(std::exp(-double(i - 12000) / 6000)); auto r = l;
        k.run(FxType::Transient, l, r); return level(l, from, to);
    };
    CHECK(db(hit(100, 0, 12000, 12400), hit(0, 0, 12000, 12400)) > 3); CHECK(db(hit(-100, 0, 12000, 12400), hit(0, 0, 12000, 12400)) < -3);
    CHECK(db(hit(0, 100, 24000, 36000), hit(0, 0, 24000, 36000)) > 3); CHECK(db(hit(0, -100, 24000, 36000), hit(0, 0, 24000, 36000)) < -3);
    CHECK(std::fabs(db(hit(100, 0, 24000, 36000), hit(0, 0, 24000, 36000))) < 1);

    // The gate's floor and hold.
    Rack g; g.at(FxType::Gate, 0) = -20; g.at(FxType::Gate, 1) = 5; g.at(FxType::Gate, 3) = 200; g.at(FxType::Gate, 4) = -12;
    auto l = tone(500, 0.5f); for (size_t i = 12000; i < l.size(); ++i) l[i] *= 0.02f; auto r = l; const auto dry = l; g.run(FxType::Gate, l, r);
    CHECK(std::fabs(db(level(l, 14000, 20000), level(dry, 14000, 20000))) < 0.1); CHECK(std::fabs(db(level(l, 36000, 48000), level(dry, 36000, 48000)) + 12) < 0.2);
    CHECK(std::fabs(g.fx.reduction(FxType::Gate) - 12) < 0.3);

    // Every style settles where threshold and ratio say: 12 dB over at 4 to 1 is 9 dB down.
    for (int style = 0; style < 2; ++style) for (int rms = 0; rms < 2; ++rms) {
        Rack c; c.at(FxType::Compressor, 0) = -18; c.at(FxType::Compressor, 4) = 0; c.at(FxType::Compressor, 9) = float(rms); c.at(FxType::Compressor, 10) = float(style); c.at(FxType::Compressor, 2) = 1; c.at(FxType::Compressor, 3) = 500;
        auto a = tone(1000, dsp::dbToGain(-6), 96000), b = a; c.run(FxType::Compressor, a, b); CHECK(std::fabs(c.fx.reduction(FxType::Compressor) - 9) < 0.6);
    }
}

static void coloursAddOvertonesWithoutFoldingBack() {
    const auto dirt = [](FxType t, auto&& set, double hz) {  // what is neither the tone nor an overtone of it, against all
        Rack k; set(k); auto l = tone(hz, 0.5f), r = l; k.run(t, l, r);
        double all = 0; for (size_t i = 24000; i < l.size(); ++i) all += 2.0 * l[i] * l[i] / 24000;
        double good = 0; for (int h = 1; h * hz < 24000; ++h) good += std::pow(part(l, h * hz), 2);
        return 10 * std::log10(std::max(1e-12, (all - good) / all));
    };
    for (int voice = 0; voice < 5; ++voice) { const double d = dirt(FxType::Overdrive, [&](Rack& k) { k.at(FxType::Overdrive, 0) = 60; k.at(FxType::Overdrive, 3) = float(voice); }, 2998); std::printf("overdrive %d aliasing %.1f dB\n", voice, d); CHECK(d < -32); }
    for (int type = 0; type < 4; ++type) { const double d = dirt(FxType::Saturator, [&](Rack& k) { k.at(FxType::Saturator, 0) = 18; k.at(FxType::Saturator, 1) = float(type); }, 2998); std::printf("saturator %d aliasing %.1f dB\n", type, d); CHECK(d < -34); }
    Rack e; auto l = tone(5000, 0.3f), r = l; const double before = part(l, 10000); e.run(FxType::Exciter, l, r); CHECK(before < 1e-4 && part(l, 10000) > 2e-3);
    Rack low; auto a = tone(100, 0.3f), b = a; const auto dry = a; low.run(FxType::Exciter, a, b); double off = 0; for (size_t i = 0; i < a.size(); ++i) off = std::max<double>(off, std::fabs(a[i] - dry[i])); CHECK(off < 0.01);
}

static void roomsRingEvenlyAndDie() {
    dsp::Rng rng;
    for (int kind = 0; kind < 6; ++kind) for (float size : {20.f, 100.f}) {
        Rack k; k.at(FxType::Reverb, 0) = size; k.at(FxType::Reverb, 3) = 100; k.at(FxType::Reverb, 4) = float(kind); k.at(FxType::Reverb, 8) = 1; k.at(FxType::Reverb, 9) = 100;
        std::vector<float> l(48000 * 7), r; for (int i = 0; i < 4800; ++i) l[size_t(i)] = 0.3f * rng.bipolar();
        r = l; k.run(FxType::Reverb, l, r);
        const double early = level(l, 6000, 12000), late = level(l, 48000 * 6, 48000 * 7);
        std::printf("reverb %d size %.0f: %.4f, then %.6f\n", kind, size, early, late);
        CHECK(early > 0.003); CHECK(late < early * (size > 50 ? 0.7 : 0.02));
        CHECK(l != r);
    }
    // Held, it neither dies nor grows, and takes nothing new in.
    for (int kind : {0, 2, 4, 5}) {
        Rack k; k.at(FxType::Reverb, 0) = 60; k.at(FxType::Reverb, 3) = 100; k.at(FxType::Reverb, 4) = float(kind); k.at(FxType::Reverb, 8) = 1;
        std::vector<float> l(24000), r; for (auto& x : l) x = 0.3f * rng.bipolar(); r = l; k.run(FxType::Reverb, l, r);
        k.at(FxType::Reverb, 10) = 1; l.assign(48000 * 5, 0.f); r = l; k.run(FxType::Reverb, l, r);
        const double by = db(level(l, 48000 * 4, 48000 * 5), level(l, 48000, 96000)); std::printf("held reverb %d: %.1f dB in 3 s\n", kind, by); CHECK(by > -4 && by < 1);
    }
}

static void delaysAndRotors() {
    Rack k; k.at(FxType::Delay, 5) = 1; k.at(FxType::Delay, 6) = 250; k.at(FxType::Delay, 4) = 1; k.at(FxType::Delay, 3) = 100; k.at(FxType::Delay, 11) = 1;
    std::vector<float> l(48000), r(48000); for (int i = 0; i < 480; ++i) l[size_t(i)] = 0.5f * float(std::sin(i * 0.2)); k.run(FxType::Delay, l, r);
    CHECK(level(l, 0, 11900) < 1e-4); CHECK(level(l, 12000, 12480) > 0.1); CHECK(level(r, 0, 48000) < 1e-6);  // free time, wet alone, sides apart
    // The horn speeds up in about a second.
    Rack t; t.at(FxType::Rotary, 0) = 1; t.at(FxType::Rotary, 1) = 0; auto a = tone(3000, 0.4f, 96000), b = a; t.run(FxType::Rotary, a, b);
    double low = 1, high = 0; for (size_t i = 48000; i + 480 < a.size(); i += 480) { const double x = level(a, i, i + 480); low = std::min(low, x); high = std::max(high, x); }
    CHECK(high > 1.5 * low); CHECK(level(a, 48000, 96000) > 0.1);
}

// The output bends near full scale, unless a limiter keeps it from getting there.
static void limiterOwnsTheOutput() {
    auto e = engine(Instrument::Audio);
    std::vector<float> in(48000, 0.f); for (int i = 0; i < 48000; ++i) in[i] = 0.95f * float(std::sin(i * 0.05));
    e->setTrackMix(0, 1, 0, false, false); e->setMonitor(0);
    const auto play = [&] { std::vector<float> out(96000); for (int i = 0; i < 48000; i += 240) e->render(&out[i * 2], 240, 2, &in[i]); return out; };
    const auto soft = play(); CHECK(loudest(soft) < 0.93);
    e->setFxChain(kMasterChannel, chain({FxType::Limiter})); (void)play();
    CHECK(std::fabs(loudest(play()) - 0.95) < 0.002);
    e->setFxParam(kMasterChannel, int(FxType::Limiter), 0, 12);
    CHECK(loudest(play()) <= dsp::dbToGain(-0.3f) + 1e-5); CHECK(e->reduction(kMasterChannel, int(FxType::Limiter)) > 9);
}

static void spectrumShowsWhatIsPlayed() {
    auto e = engine(Instrument::Audio); e->setTrackMix(0, 1, 0, false, false); e->setMonitor(0); e->watchSpectrum(0);
    std::vector<float> in(480), out(960); long at = 0;
    for (int b = 0; b < 40; ++b) { for (auto& x : in) x = 0.5f * float(std::sin(2 * M_PI * 1000 * double(at++) / 48000)); e->render(out.data(), 480, 2, in.data()); }
    float v[120]; e->spectrum(v, 120);
    const int top = int(std::max_element(v, v + 120) - v); std::printf("spectrum: %.1f dB at step %d\n", v[top], top);
    CHECK(std::abs(top - 67) <= 1); CHECK(std::fabs(v[top] + 6) < 1.5); CHECK(v[20] < -70); CHECK(v[110] < -70);  // 1 kHz is 67.9 steps up
}

// --- Arpeggiator --------------------------------------------------------------------------------

static uint32_t arp(int order, int step, int octaves, int gate = 80, int swing = 50) { return 1u | uint32_t(order) << 1 | uint32_t(step) << 4 | uint32_t(octaves - 1) << 7 | uint32_t(gate) << 9 | uint32_t(swing) << 16; }

// When each note begins, from a click made of one sample.
static std::vector<std::pair<int, int>> steps(EngineCore& e, int frames, int burst = 96) {
    const auto b = run(e, frames, burst); std::vector<std::pair<int, int>> out;
    // Each key plays a click of its own size, so the sound says which one it was.
    for (int i = 0; i < frames; ++i) if (std::fabs(b[size_t(i) * 2]) > 0.002f) out.push_back({i, int(std::lround(b[size_t(i) * 2] * 200))});
    return out;
}
static std::unique_ptr<EngineCore> clicks() {
    auto e = std::make_unique<EngineCore>();
    e->setMetronome(false); e->setInstrument(0, int(Instrument::Drums)); e->setTrackMix(0, 1, 0, false, false); e->setFxChain(0, 0);
    Arrangement a;
    for (int k = 0; k < 6; ++k) { auto s = std::make_shared<Sample>(); s->rate = 48000; s->left = {0.05f * float(k + 1)}; a.zones.push_back({0, std::array{60, 64, 67, 72, 76, 79}[size_t(k)], s}); }
    e->setArrangement(std::move(a)); run(*e, 9600);
    return e;
}
static std::vector<int> sizes(const std::vector<std::pair<int, int>>& s) { std::vector<int> v; for (auto [at, k] : s) v.push_back(k / 10); return v; }

static void arpeggiatorStepsExactly() {
    const auto hold = [](EngineCore& e, std::initializer_list<int> keys) { for (int k : keys) e.post(note(0, k, Articulation::Open, 1.f)); };
    // Standing still it starts at once, in sixteenths of 6000 frames at 120.
    auto e = clicks(); e->setArp(0, arp(ArpSetting::Up, 4, 2)); hold(*e, {67, 60, 64});
    auto s = steps(*e, 42000);
    CHECK(sizes(s) == (std::vector<int>{1, 2, 3, 4, 5, 6, 1}));
    for (size_t i = 0; i < s.size(); ++i) CHECK(s[i].first == int(i) * 6000);
    e->post({Event::Type::NoteOff, 0, 64}); CHECK(sizes(steps(*e, 24000)) == (std::vector<int>{6, 1, 3, 4}));  // steps 7 to 10 of four notes
    e->post({Event::Type::AllNotesOff}); CHECK(steps(*e, 24000).empty());

    const auto order = [&](int o, int octaves, int frames = 48000) { auto x = clicks(); x->setArp(0, arp(o, 4, octaves)); hold(*x, {67, 60, 64}); return sizes(steps(*x, frames)); };
    CHECK(order(ArpSetting::Down, 1) == (std::vector<int>{3, 2, 1, 3, 2, 1, 3, 2}));
    CHECK(order(ArpSetting::UpDown, 1) == (std::vector<int>{1, 2, 3, 2, 1, 2, 3, 2}));
    CHECK(order(ArpSetting::AsPlayed, 2) == (std::vector<int>{3, 1, 2, 6, 4, 5, 3, 1}));
    const auto any = order(ArpSetting::Random, 1); CHECK(any.size() == 8 && *std::min_element(any.begin(), any.end()) >= 1 && *std::max_element(any.begin(), any.end()) <= 3);
    CHECK(order(ArpSetting::Chord, 1, 12000) == (std::vector<int>{6, 6}));  // 1 + 2 + 3 at once

    // The same as in ArpeggiatorTest.kt.
    const auto random = ArpSetting::decode(arp(ArpSetting::Random, 4, 1)); int k = 0;
    for (int want : {0, 3, 3, 0, 0, 3, 3, 3, 3, 4, 2, 0}) { CHECK(random.pick(5, 0, k) == want); ++k; }

    // With the song running, on the song's own steps, swung, and not again until the next.
    e = clicks(); e->setArp(0, arp(ArpSetting::Up, 2, 1, 80, 75)); e->post({Event::Type::Play});
    run(*e, 1000); hold(*e, {60}); s = steps(*e, 47000);
    CHECK(s.size() == 4 && s[0].first == 0 && s[1].first == 18000 - 1000 && s[2].first == 24000 - 1000 && s[3].first == 42000 - 1000);
    e->post({Event::Type::NoteOff, 0, 60}); run(*e, 5000); hold(*e, {60});  // too late for beat 2
    s = steps(*e, 43000); CHECK(!s.empty() && s[0].first == 66000 - 53000);
    // Round the cycle it stays on the beat.
    e = clicks(); e->setArp(0, arp(ArpSetting::Up, 0, 1)); e->setLoop(true, 0, 1.25); hold(*e, {60}); e->post({Event::Type::Play});
    s = steps(*e, 60000); CHECK(s.size() == 4 && s[1].first == 24000 && s[2].first == 30000 && s[3].first == 54000);

    // On a real instrument the gate lets go, and turning it off leaves nothing hanging.
    auto p = engine(Instrument::DrawbarOrgan); p->setArp(0, arp(ArpSetting::Up, 0, 1, 25)); p->post(note(0, 60));
    auto b = run(*p, 24000); CHECK(rms(b, 2000, 5000) > 0.01); CHECK(rms(b, 18000, 23000) < 1e-3);
    p->setArp(0, 0); run(*p, 24000); b = run(*p, 24000); CHECK(rms(b, 0, 24000) < 1e-4);
    p->post(note(0, 60)); b = run(*p, 24000); CHECK(rms(b, 12000, 24000) > 0.01);  // an ordinary key again
    p->post({Event::Type::NoteOff, 0, 60}); run(*p, 24000); CHECK(rms(run(*p, 9600), 0, 9600) < 1e-4);
}

static void controlThreadRacesRender() {  // meaningful under ThreadSanitizer
    auto e = std::make_unique<EngineCore>();
    const auto ir = writeWav("race.wav", {1.f, 0.5f, 0.25f}, 48000);
    std::atomic<bool> done{false};
    std::thread ui([&] {
        for (int i = 0; i < 3000; ++i) {
            const int t = i & 3;
            e->post(note(t, 30 + i % 40)); e->setBpm(60 + i % 200); e->setTrackMix(t, 0.5f, 0.1f, i & 4, false);
            e->setTimeSignature(5 + i % 3, 8); e->setWheel(t, i % kWheels, float(i % 5) * 0.25f); e->takePeak(t); (void)e->position(); (void)e->reduction(t, i % kNumFx); e->setSynthParam(t, i % SynthParam::Count, float(i % 9)); e->setArp(t, i & 16 ? arp(i % 6, i % 7, 1 + i % 4) : 0); e->setInstrument(t, i & 32 ? int(Instrument::Synth) : i % 7);
            e->setFxChain(t, i & 8 ? allFx() : 0); e->setFxParam(t, i % kNumFx, i % kFxParams, float(i % 10));
            e->setSequence({{0, 1, 0, 60, Articulation::Open, 1.f}, {i % 5 * 0.1, 2, 1, 40, Articulation::Open, 1.f}});
            e->setLoop(i & 1, 0, 1);
            if (i % 10 == 0) {
                e->setNeural(t, NeuralUnit::Impulse, i % 20 ? NeuralUnit::loadImpulse(ir, 48000) : std::make_unique<NeuralUnit>());
                e->setFxParam(t, int(FxType::Neural), 7, 2.f); e->setFxChain(t, chain({FxType::Neural}));
            }
            if (i % 50 == 0) e->post({i % 100 ? Event::Type::Stop : Event::Type::Play});
            std::this_thread::yield();
        }
        done = true;
    });
    bool ok = true;
    while (!done) ok &= sane(run(*e, 240));
    ui.join();
    std::filesystem::remove(ir);
    CHECK(ok);
}

// --- Guitar techniques -------------------------------------------------------------------

static Technique curve(std::initializer_list<std::pair<float, float>> points, uint8_t string = 0) {
    Technique t; t.string = string;
    for (auto [at, semis] : points) { t.time[t.points] = at; t.pitch[t.points++] = semis; }
    return t;
}
// Frequency around `at` seconds from the left channel, searched within a tone of `guess`.
static double pitchAt(const std::vector<float>& b, double at, double guess) {
    const size_t from = size_t(at * 48000); const int len = 6000;
    const int lo = int(48000 / guess * 0.88), hi = int(48000 / guess * 1.13) + 2;
    std::vector<double> r(size_t(hi + 1));
    for (int lag = lo; lag <= hi; ++lag) {
        double x = 0, a = 0, c = 0;
        for (int i = 0; i < len; ++i) { const double p = b[(from + i) * 2], q = b[(from + i + lag) * 2]; x += p * q; a += p * p; c += q * q; }
        r[lag] = x / std::sqrt(a * c + 1e-20);
    }
    int k = lo + 1;
    for (int i = lo + 1; i < hi; ++i) if (r[i] > r[k]) k = i;
    const double d = (r[k - 1] - r[k + 1]) / (2 * (r[k - 1] - 2 * r[k] + r[k + 1]));
    return 48000.0 / (k + d);
}
static double cents(double hz, double midi) { return 1200 * std::log2(hz / (440 * std::exp2((midi - 69) / 12))); }
static double hzOf(double midi) { return 440 * std::exp2((midi - 69) / 12); }
static float biggestStep(const std::vector<float>& b, size_t from, size_t to) {
    float m = 0; for (size_t i = from + 1; i < to; ++i) m = std::max(m, std::fabs(b[i * 2] - b[i * 2 - 2])); return m;
}

static void bendsAndDivesLandInTune() {
    for (int base : {40, 52, 64}) {
        auto e = engine();
        Event n = note(0, base); n.technique = curve({{0.f, 0.f}, {0.2f, 2.f}, {0.7f, 2.f}, {0.9f, 0.f}});
        e->post(n);
        auto b = run(*e, 72000);
        CHECK(sane(b));
        CHECK(std::fabs(cents(pitchAt(b, 0.40, hzOf(base + 2)), base + 2)) < 6);
        CHECK(std::fabs(cents(pitchAt(b, 1.10, hzOf(base)), base)) < 6);
        CHECK(biggestStep(b, 9600, 60000) < 0.35f);  // no clicks while moving
    }
    auto e = engine(Instrument::Bass);
    Event dive = note(0, 24); dive.technique = curve({{0.f, 0.f}, {0.6f, -12.f}});  // 32 Hz down to 16 Hz: needs more line than there is
    e->post(dive);
    CHECK(sane(run(*e, 96000)));
}

static void vibratoSwingsAboveTheNote() {
    auto e = engine();
    Event n = note(0, 57); n.technique.vibratoDepth = 0.8f; n.technique.vibratoHz = 1.f;  // slow, so each extreme can be measured
    e->post(n);
    auto b = run(*e, 110000);
    CHECK(std::fabs(cents(pitchAt(b, 0.44, hzOf(57.8)), 57.8)) < 12);
    CHECK(std::fabs(cents(pitchAt(b, 0.94, hzOf(57)), 57)) < 12);
}

static void legatoContinuesTheString() {
    for (auto art : {Articulation::Legato, Articulation::Slide, Articulation::Tap}) {
        auto e = engine();
        Event a = note(0, 45), c = note(0, 48, art);
        a.technique.string = c.technique.string = 1;
        e->post(a); run(*e, 24000);
        e->post({Event::Type::NoteOff, 0, 45}); e->post(c);  // as the sequencer orders them
        auto b = run(*e, 48000);
        CHECK(std::fabs(cents(pitchAt(b, 0.3, hzOf(48)), 48)) < 6);
        CHECK(rms(b, 24000, 40000) > 0.02);
        CHECK(biggestStep(b, 0, 2000) < 0.45f);
        e->post({Event::Type::NoteOff, 0, 48});  // the slurred note answers to its new pitch
        run(*e, 48000);
        CHECK(rms(run(*e, 4800), 0, 4800) < 1e-4);
        e->post(c);  // with nothing ringing it still sounds
        CHECK(rms(run(*e, 9600), 0, 9600) > 0.01);
    }
    // Pull-offs are softer than picking the same note.
    const auto level = [](Articulation art) {
        auto e = engine(); Event a = note(0, 48), c = note(0, 45, art);
        a.technique.string = c.technique.string = 1;
        e->post(a); run(*e, 24000); e->post(c);
        const auto b = run(*e, 2400); return biggestStep(b, 0, 2400);
    };
    CHECK(level(Articulation::Legato) < 0.8f * level(Articulation::Open));
}

static void oneNotePerString() {
    const auto together = [](uint8_t second) {
        auto e = engine(); Event a = note(0, 45), c = note(0, 48, Articulation::PalmMute);
        a.technique.string = 1; c.technique.string = second;
        e->post(a); run(*e, 4800); e->post(c); run(*e, 48000);
        return rms(run(*e, 4800), 0, 4800);
    };
    CHECK(together(1) < 0.1 * together(2));  // the mute has died; only another string still rings
}

static void pinchSquealsMuteDeepensStrokesDiffer() {
    const auto play = [](Articulation art, float depth, uint8_t stroke) {
        auto e = engine(); Event n = note(0, 45, art); n.technique.muteDepth = depth; n.technique.stroke = stroke;
        e->post(n); return run(*e, 24000);
    };
    const auto partial = [](const std::vector<float>& b, double hz) {  // Hann-windowed DFT at one frequency
        double re = 0, im = 0;
        for (int i = 0; i < 19200; ++i) {
            const double w = 0.5 - 0.5 * std::cos(6.283185307 * i / 19200), ph = 6.283185307 * hz * i / 48000;
            re += b[size_t(2400 + i) * 2] * w * std::cos(ph); im += b[size_t(2400 + i) * 2] * w * std::sin(ph);
        }
        return std::sqrt(re * re + im * im);
    };
    const auto squeal = play(Articulation::Pinch, 0.5f, 0), plain = play(Articulation::Open, 0.5f, 0);
    CHECK(partial(squeal, 8 * hzOf(45)) > 3 * partial(squeal, hzOf(45)));   // squeals over the note,
    CHECK(partial(squeal, 8 * hzOf(45)) < 20 * partial(squeal, hzOf(45)));  // without losing it
    CHECK(partial(plain, 8 * hzOf(45)) < 0.5 * partial(plain, hzOf(45)));
    const auto light = play(Articulation::PalmMute, 0.f, 0), mid = play(Articulation::PalmMute, 0.5f, 0), tight = play(Articulation::PalmMute, 1.f, 0);
    CHECK(rms(light, 7200, 14400) > 1.5 * rms(mid, 7200, 14400) && rms(mid, 7200, 14400) > 1.5 * rms(tight, 7200, 14400));
    const double down = rms(play(Articulation::Open, 0.5f, Technique::Down), 0, 9600), up = rms(play(Articulation::Open, 0.5f, Technique::Up), 0, 9600);
    CHECK(up < down && up > 0.5 * down);
    auto e = engine(); Event s = note(0, 40, Articulation::Scrape); s.technique = curve({{0.f, 0.f}, {0.8f, -24.f}});
    e->post(s); auto b = run(*e, 38400);
    CHECK(sane(b) && rms(b, 4800, 33600) > 0.01);
    e->post({Event::Type::NoteOff, 0, 40}); run(*e, 24000);
    CHECK(rms(run(*e, 4800), 0, 4800) < 1e-4);
}

static void sequencedSlideIsContinuous() {
    auto e = engine();
    SeqNote a{0.0, 1.0, 0, 45, Articulation::Open, 0.9f, curve({{0.f, 0.f}, {0.4f, 0.f}, {0.5f, 5.f}}, 1)};
    SeqNote c{1.0, 3.0, 0, 50, Articulation::Slide, 0.9f, curve({}, 1)};
    e->setSequence({a, c});
    e->post({Event::Type::Play});
    auto b = run(*e, 72000);
    CHECK(std::fabs(cents(pitchAt(b, 0.2, hzOf(45)), 45)) < 6);
    CHECK(std::fabs(cents(pitchAt(b, 0.52, hzOf(50)), 50)) < 10);  // there at once: no second glide
    CHECK(std::fabs(cents(pitchAt(b, 1.0, hzOf(50)), 50)) < 6);
    CHECK(biggestStep(b, 23000, 26000) < 0.35f);
}

static void malformedTechniquesAreRefused() {
    Technique t;
    const float ok[] = {0.2f, 2.f, 3.f, 0.5f, 5.f, 2.f, 0.f, 0.f, 0.1f, 2.f};
    CHECK(Technique::decode(ok, 10, t) == 10 && t.string == 3 && t.points == 2 && t.pitch[1] == 2.f);
    CHECK(Technique::decode(ok, 9, t) == 0 && Technique::decode(ok, 5, t) == 0);
    float many[] = {0, 0, 0, 0, 0, 13.f}; CHECK(Technique::decode(many, 6, t) == 0);
    float back[] = {0, 0, 0, 0, 0, 2.f, 0.5f, 0.f, 0.1f, 0.f}; CHECK(Technique::decode(back, 10, t) == 0);
    float nan[] = {0, 0, NAN, 0, 0, 0}; CHECK(Technique::decode(nan, 6, t) == 0);
}

// --- Song map, samples, mixer, input, export ---------------------------------------------------

static std::shared_ptr<const Sample> sine(double hz, double seconds, float level = 0.5f, double rate = 48000) {
    auto s = std::make_shared<Sample>();
    s->rate = rate;
    for (int i = 0; i < int(seconds * rate); ++i) s->left.push_back(level * float(std::sin(2 * M_PI * hz * i / rate)));
    return s;
}
static double level(const std::vector<float>& b, double from, double to) { return rms(b, size_t(from * 48000), size_t(to * 48000)); }
static std::unique_ptr<EngineCore> audioEngine() { auto e = engine(Instrument::Audio); e->setTrackMix(0, 1, 0, false, false); run(*e, 4800); return e; }

static void tempoAndMeterFollowTheMap() {
    auto e = engine();
    e->setBpm(120);
    e->setMetronome(true);
    Arrangement a;
    a.tempos = {{4, 60}, {6, 240}};  // 2 s, then 2 s, then fast
    a.meters = {{4, 3, 8}};
    a.notes = {{6, 6.5, 0, 40, Articulation::Open, 0.9f}};
    CHECK(std::fabs(a.seconds(0, 8, 120) - 4.5) < 1e-9);
    CHECK(std::fabs(a.seconds(5, 7, 120) - 1.25) < 1e-9);
    e->setArrangement(a);
    e->post({Event::Type::Play});
    run(*e, 48000 * 3);
    CHECK(std::fabs(e->position() - 5) < 1e-6);
    run(*e, 48000 + 24000);
    CHECK(std::fabs(e->position() - 8) < 1e-6);

    // Clicks: quarters to beat 4, then eighths at half the tempo, so both land every half second.
    e->setMetronome(true);
    e->setSequence({});
    a.notes.clear();
    e->setArrangement(a);
    e->post({Event::Type::Play});
    const auto b = run(*e, 48000 * 4 - 100);
    std::vector<int> at;
    double last = -1e9;
    for (int i = 0; i < int(b.size() / 2); ++i) { if (std::fabs(b[i * 2]) > 0.1f && i - last > 9000) at.push_back(i); if (std::fabs(b[i * 2]) > 0.01f) last = i; }
    CHECK(at.size() == 8);
    for (size_t i = 0; i < at.size(); ++i) CHECK(std::abs(at[i] - int(i) * 24000) <= 1);
    // Bar lines of 3/8 from beat 4: the first, then every third click, is the loud one.
    const auto loud = [&](int i) { return level(b, at[i] / 48000.0, at[i] / 48000.0 + 0.01); };
    CHECK(loud(4) > loud(5) * 1.3 && loud(7) > loud(6) * 1.3 && loud(4) > loud(6) * 1.3);

    // Jumping lands on the tempo in force there.
    Event seek{Event::Type::Play}; seek.position = 6.5; e->post(seek);
    run(*e, 12000);
    CHECK(std::fabs(e->position() - 7.5) < 1e-6);
}

static void loopsCrossTempoChanges() {
    auto e = engine();
    e->setBpm(120);
    Arrangement a; a.tempos = {{2, 240}};
    e->setArrangement(a);
    e->setLoop(true, 0, 4);  // 1 s + 0.5 s
    e->post({Event::Type::Play});
    for (int i = 1; i <= 6; ++i) { run(*e, 72000); CHECK(std::fabs(std::remainder(e->position(), 4.0)) < 1e-4); }
}

static void clipsPlayInPlaceAndSurviveEdits() {
    auto e = audioEngine();
    e->setBpm(120);
    Arrangement a;
    auto tone = sine(1000, 3);
    a.clips = {{1, 3, 7, 0, 0.0, 1.f, tone}};  // 0.5 s to 1.5 s
    a.tempos = {{2, 60}};                      // so really to 2.0 s
    e->setArrangement(a);
    e->post({Event::Type::Play});
    auto b = run(*e, 48000);
    CHECK(level(b, 0, 0.499) < 1e-6);
    CHECK(std::fabs(level(b, 0.55, 0.95) - 0.5 / std::sqrt(2)) < 0.01);
    // An edit elsewhere must not disturb it: the wave carries on exactly.
    a.notes = {{100, 101, 0, 40}};
    e->setArrangement(a);
    b = run(*e, 48000 + 4800);
    float worst = 0;
    for (int i = 0; i < 47000; ++i) worst = std::max(worst, std::fabs(b[i * 2] - 0.5f * float(std::sin(2 * M_PI * 1000 * (24000 + i) / 48000.0))));
    CHECK(worst < 0.001f);
    CHECK(level(b, 1.02, 1.09) < 1e-6);
    CHECK(biggestStep(b, 0, 52000) < 0.08f);  // ends without a click

    // Starting inside the clip picks up at the right sample, tempo change included.
    Event play{Event::Type::Play}; play.position = 2.5; e->post(play);
    b = run(*e, 9600);
    worst = 0;
    for (int i = 480; i < 9600; ++i) worst = std::max(worst, std::fabs(b[i * 2] - 0.5f * float(std::sin(2 * M_PI * 1000 * (48000 + i) / 48000.0))));
    CHECK(worst < 0.001f);
    e->setSequence({});  // deleting a sounding clip frees its audio
    a = {}; tone.reset();
    CHECK(sane(run(*e, 4800)));
}

static void loopedAndOffsetClips() {
    auto e = audioEngine();
    e->setBpm(120);
    Arrangement a; a.clips = {{0, 8, 1, 0, 0.25, 0.5f, sine(500, 5, 0.5f, 24000)}};
    e->setArrangement(a);
    e->setLoop(true, 1, 2);
    e->post({Event::Type::Play});
    const auto b = run(*e, 48000 * 3);
    CHECK(std::fabs(level(b, 0.1, 2.9) - 0.25 / std::sqrt(2)) < 0.01);
    CHECK(biggestStep(b, 100, 140000) < 0.06f);
}

static void samplesPlayFromNotes() {
    auto e = engine(Instrument::Sampler);
    Arrangement a; a.zones = {{0, 60, sine(440, 2)}, {0, 84, sine(100, 2)}};
    e->setArrangement(a);
    e->post(note(0, 67));
    auto b = run(*e, 48000);
    CHECK(std::fabs(pitch(b, 660) - 440 * std::exp2(7 / 12.0)) < 1.0);
    e->post({Event::Type::NoteOff, 0, 67});
    b = run(*e, 9600);
    CHECK(level(b, 0.1, 0.2) < 1e-5);

    e->setInstrument(0, int(Instrument::Drums));  // one drum replaced, the rest as before
    a.zones = {{0, 38, sine(440, 0.5)}};
    e->setArrangement(a);
    e->post(note(0, 38));
    e->post({Event::Type::NoteOff, 0, 38});
    b = run(*e, 48000);
    CHECK(level(b, 0.2, 0.4) > 0.05);  // one-shot: ignores the note-off
    CHECK(level(b, 0.55, 0.9) < 1e-5);
    e->post(note(0, 36));
    CHECK(level(run(*e, 9600), 0, 0.1) > 0.01);
}

using SP = SynthParam;
static std::unique_ptr<EngineCore> patched(std::initializer_list<std::pair<int, float>> set, Instrument type = Instrument::Synth) {
    auto e = engine(type);
    for (auto [p, v] : set) e->setSynthParam(0, p, v);
    run(*e, 480);
    return e;
}
static double powerAt(const std::vector<float>& b, double from, double to, double hz) {
    double re = 0, im = 0, sum = 0;
    for (int i = int(from * 48000); i < int(to * 48000); ++i) {
        const double u = (i - from * 48000) / ((to - from) * 48000), w = 0.5 - 0.5 * std::cos(2 * M_PI * u);
        re += w * b[size_t(i) * 2] * std::cos(2 * M_PI * hz * i / 48000); im += w * b[size_t(i) * 2] * std::sin(2 * M_PI * hz * i / 48000); sum += w;
    }
    return 2 * std::hypot(re, im) / sum;
}

static void drumsPlayAsSet() {
    using P = DrumParam;
    const auto hit = [](const DrumSetting* set, int n = 38, bool sample = false, float v = 0.9f) {
        auto e = engine(Instrument::Drums);
        if (sample) { Arrangement a; a.zones = {{0, n, sine(440, 1)}}; e->setArrangement(a); }
        e->setDrum(0, n, set);
        e->post(note(0, n, Articulation::Open, v));
        return run(*e, 48000);
    };
    for (bool sample : {false, true}) {
        const auto with = [&](std::initializer_list<std::pair<int, float>> values) {
            DrumSetting s; for (auto [p, v] : values) s.v[size_t(p)] = v;
            return hit(&s, 38, sample);
        };
        const auto plain = hit(nullptr, 38, sample), same = with({});
        const double was = rms(plain, 0, 24000);
        double off = 0;
        for (size_t i = 0; i < plain.size(); ++i) off = std::max(off, double(std::fabs(plain[i] - same[i])));
        CHECK(was > 0.005 && off < 1e-4);  // nothing set changes nothing
        CHECK(std::fabs(rms(with({{P::Volume, -12}}), 0, 24000) / was - 0.251) < 0.01);
        CHECK(rms(with({{P::Length, 60}}), 9600, 24000) < 0.02 * rms(plain, 9600, 24000) + 1e-6);
        const auto left = with({{P::Pan, -100}});
        double l = 0, r = 0; for (size_t i = 0; i < 24000; ++i) { l += std::fabs(left[2 * i]); r += std::fabs(left[2 * i + 1]); }
        CHECK(l > 10 && r < 1e-3);
        CHECK(rms(with({{P::Attack, 12}}), 0, 480) > 1.8 * rms(plain, 0, 480));
        CHECK(std::fabs(rms(with({{P::Attack, 12}}), 12000, 24000) / rms(plain, 12000, 24000) - 1) < 0.02);
        const double tone = sample ? 440 : 0;
        if (tone > 0) {
            CHECK(std::fabs(pitch(with({{P::Tune, 12}}), 880) - 880) < 2);
            CHECK(std::fabs(powerAt(with({{P::MidFreq, 440}, {P::Mid, 6}}), 0.2, 0.6, 440) / powerAt(plain, 0.2, 0.6, 440) - 1.995) < 0.05);
            CHECK(powerAt(with({{P::Drive, 100}}), 0.2, 0.6, 1320) > 20 * powerAt(plain, 0.2, 0.6, 1320));
        }
        for (float x : {-1e9f, 1e9f, NAN}) {
            DrumSetting wild; wild.v.fill(x);
            CHECK(sane(hit(&wild, 38, sample)));
        }
        DrumSetting mute; mute.mute = true;
        CHECK(rms(hit(&mute, 38, sample), 0, 48000) < 1e-7);
    }
    // A pad can have a piece of another kit, which is still damped as what it is struck as.
    DrumSetting bell; bell.kit = Instrument::DrumMachine; bell.note = 56;
    auto e = engine(Instrument::DrumMachine);
    e->post(note(0, 56));
    const auto cowbell = run(*e, 24000), swapped = hit(&bell);
    double off = 0; for (size_t i = 0; i < 48000; ++i) off = std::max(off, double(std::fabs(cowbell[i] - swapped[i])));
    CHECK(off < 1e-4);
    DrumSetting ride; ride.note = 51;
    e = engine(Instrument::Drums); e->setDrum(0, 46, &ride);
    e->post(note(0, 46)); run(*e, 9600); e->post(note(0, 42, Articulation::Open, 0.05f)); run(*e, 24000);
    auto rings = engine(Instrument::Drums); rings->setDrum(0, 46, &ride);
    rings->post(note(0, 46)); run(*rings, 9600); run(*rings, 24000);
    CHECK(rms(run(*e, 9600), 0, 9600) < 0.3 * rms(run(*rings, 9600), 0, 9600));
    // Only this track, only this drum, and gone when taken away.
    e->setDrum(-1, 38, &ride); e->setDrum(0, 128, &ride); e->setDrum(kMaxTracks, 0, &ride);
    DrumSetting mute; mute.mute = true;
    e = engine(Instrument::Drums); e->setDrum(1, 38, &mute); e->setDrum(0, 36, &mute); e->setDrum(0, 38, &mute); e->setDrum(0, 38, nullptr);
    e->post(note(0, 38));
    CHECK(rms(run(*e, 9600), 0, 9600) > 0.005);
}

static void synthIsInTuneAndClean() {
    for (int shape = 0; shape < 4; ++shape) for (int key : {33, 57, 81}) {
        auto e = patched({{SP::Osc1Shape, float(shape)}});
        e->post(note(0, key));
        const auto b = run(*e, 48000);
        CHECK(sane(b) && std::fabs(cents(pitchAt(b, 0.5, hzOf(key)), key)) < 2);
        CHECK(level(b, 0.2, 0.8) > 0.03 && level(b, 0.2, 0.8) < 0.4);
    }
    // Harmonics that would fold back to where they can be heard (below 17 kHz) are kept well down.
    for (int shape : {1, 2, 3}) {
        auto e = patched({{SP::Osc1Shape, float(shape)}});
        e->post(note(0, 97));
        const auto b = run(*e, 48000);
        const double f = hzOf(97), first = powerAt(b, 0.2, 0.9, f);
        double worst = 0;
        for (int k = 14; k < 21; ++k) worst = std::max(worst, powerAt(b, 0.2, 0.9, std::fabs(48000 - k * f)));
        if (worst > first * 0.02) std::printf("shape %d folds back at %.1f dB\n", shape, 20 * std::log10(worst / first));
        CHECK(worst < first * 0.02);
    }
    // Each oscillator, the sub and the tuning knobs.
    const auto peakAt = [](std::initializer_list<std::pair<int, float>> set, double hz) { auto e = patched(set); e->post(note(0, 69)); return powerAt(run(*e, 48000), 0.2, 0.9, hz); };
    CHECK(peakAt({{SP::Osc1Shape, 0}, {SP::Osc1Tune, 7}}, 440 * std::exp2(7 / 12.0)) > 0.03);
    CHECK(peakAt({{SP::Osc1Level, 0}, {SP::Osc2Level, 80}, {SP::Osc2Shape, 0}, {SP::Osc2Tune, -12}, {SP::Osc2Fine, 0}}, 220) > 0.03);
    CHECK(peakAt({{SP::Osc1Level, 0}, {SP::SubLevel, 80}}, 220) > 0.03 && peakAt({{SP::Osc1Shape, 0}}, 220) < 1e-4);
    CHECK(peakAt({{SP::Osc1Shape, 0}, {SP::Osc2Shape, 0}, {SP::Osc2Fine, 0}, {SP::Osc2Tune, 12}, {SP::Fm, 40}}, 1320) > 0.005);
    CHECK(patched({{SP::Osc1Level, 0}, {SP::NoiseLevel, 50}}) != nullptr);
    // Several voices spread to both sides and keep the pitch.
    auto e = patched({{SP::Unison, 7}, {SP::Detune, 20}, {SP::Spread, 100}});
    e->post(note(0, 57));
    const auto b = run(*e, 96000);
    double apart = 0, all = 0;
    for (size_t i = 0; i < b.size(); i += 2) { apart += std::pow(b[i] - b[i + 1], 2); all += std::pow(b[i] + b[i + 1], 2); }
    CHECK(sane(b) && apart > all * 0.05 && apart < all);
}

static void wavetablesMorph() {
    const auto began = std::chrono::steady_clock::now(); Wavetable::prepare(); const double ready = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - began).count();
    const auto play = [](std::initializer_list<std::pair<int, float>> set, int key, int frames = 48000) { auto e = patched(set); e->setSynthParam(0, SP::Engine, 1); e->post(note(0, key)); return run(*e, frames); };
    double least = 1, most = 0;
    for (int t = 0; t < Wavetable::kTables; ++t) for (float where : {0.f, 50.f, 100.f}) {
        const auto b = play({{SP::Table, float(t)}, {SP::Position, where}}, 57, 24000);
        CHECK(sane(b) && std::fabs(cents(pitchAt(b, 0.2, 220), 57)) < 3);
        least = std::min(least, level(b, 0.1, 0.4)); most = std::max(most, level(b, 0.1, 0.4));
        // What folds back stays far below the note, for every shape.
        const auto high = play({{SP::Table, float(t)}, {SP::Position, where}}, 97);
        const double f = hzOf(97), first = level(high, 0.2, 0.9);
        double worst = 0; for (int k = 14; k < 21; ++k) worst = std::max(worst, powerAt(high, 0.2, 0.9, std::fabs(48000 - k * f)));
        if (worst > first * 0.01) std::printf("table %d at %.0f folds back at %.1f dB\n", t, where, 20 * std::log10(worst / first));
        CHECK(worst < first * 0.01);
    }
    std::printf("wavetables: ready after %.0f ms, %.3f to %.3f loud\n", ready, least, most);
    CHECK(least > 0.035 && most < 0.25);
    // From a sine to a square: the third overtone comes, the second goes.
    CHECK(powerAt(play({{SP::Position, 0}}, 57), 0.2, 0.9, 660) < 1e-3); CHECK(powerAt(play({{SP::Position, 100}}, 57), 0.2, 0.9, 660) > 0.02); CHECK(powerAt(play({{SP::Position, 100}}, 57), 0.2, 0.9, 440) < 2e-3);
    // Moved by its envelope and by an LFO, without a step.
    const auto swept = play({{SP::Table, 2}, {SP::PositionEnv, 100}, {SP::FilterAttack, 900}}, 57);
    CHECK(powerAt(swept, 0.05, 0.15, 220 * 8) < 0.1 * powerAt(swept, 0.35, 0.5, 220 * 8)); CHECK(biggestStep(swept, 0, 47000) < 0.2f);
    const auto moved = play({{SP::Lfo1Target, 7}, {SP::Lfo1Amount, 100}, {SP::Lfo1Rate, 2}}, 57); CHECK(powerAt(moved, 0.1, 0.4, 660) > 0.005);
    // Warps add overtones to a sine and keep the note.
    for (int w = 1; w < 4; ++w) { const auto b = play({{SP::Warp, float(w)}, {SP::WarpAmount, 60}}, 57); double more = 0; for (int h = 2; h < 9; ++h) more += powerAt(b, 0.2, 0.9, 220 * h); if (!(more > 0.01)) std::printf("warp %d adds %.4f\n", w, more); CHECK(sane(b) && more > 0.01); for (double off : {330.0, 550.0}) CHECK(powerAt(b, 0.2, 0.9, off) < 0.003); }
}

static void operatorsBendEachOther() {
    const auto play = [](std::initializer_list<std::pair<int, float>> set, int key = 57, float velocity = 1.f) {
        auto e = patched(set); e->setSynthParam(0, SP::Engine, 2); Event n = note(0, key); n.velocity = velocity; e->post(n); return run(*e, 48000);
    };
    const auto at = [](const std::vector<float>& b, double hz, double from = 0.2, double to = 0.9) { return powerAt(b, from, to, hz); };
    // One alone is a sine. With another at twice the note, only odd overtones.
    const auto one = play({{SP::Op2Level, 0}}); CHECK(at(one, 220) > 0.05 && at(one, 440) < 1e-4 && at(one, 660) < 1e-4);
    const auto two = play({{SP::Op2Ratio, 2}, {SP::Op2Level, 60}, {SP::Op2Sustain, 100}}); CHECK(at(two, 660) > 0.005 && at(two, 440) < 1e-4);
    // Not a whole ratio makes a bell: 220 +- 3.5 * 220.
    CHECK(at(play({{SP::Op2Ratio, 3.5f}, {SP::Op2Level, 60}, {SP::Op2Sustain, 100}}), 990) > 0.005);
    // Side by side, each is heard at its own ratio, and as loud together as one alone, near enough.
    const auto side = play({{SP::Algorithm, 7}, {SP::Op2Ratio, 2}, {SP::Op3Ratio, 3}, {SP::Op4Ratio, 5}, {SP::Op2Level, 100}, {SP::Op3Level, 100}, {SP::Op4Level, 100}, {SP::Op2Sustain, 100}, {SP::Op3Sustain, 100}, {SP::Op4Sustain, 100}});
    for (int h : {1, 2, 3, 5}) CHECK(at(side, 220 * h) > 0.02); CHECK(at(side, 880) < 1e-4); CHECK(std::fabs(db(level(side, 0.2, 0.9), level(one, 0.2, 0.9))) < 1);
    // What bends dies away on its own, and a soft touch bends less.
    const auto fades = play({{SP::Op2Level, 70}, {SP::Op2Decay, 200}, {SP::Op2Sustain, 0}}); CHECK(at(fades, 440, 0.01, 0.06) > 20 * at(fades, 440, 0.7, 0.9)); CHECK(at(fades, 220, 0.7, 0.9) > 0.05);
    const auto relative = [&](const std::vector<float>& b) { return at(b, 440) / at(b, 220); };
    CHECK(relative(play({{SP::Op2Level, 40}, {SP::Op2Sustain, 100}, {SP::FmVelocity, 100}}, 57, 0.4f)) < 0.5 * relative(play({{SP::Op2Level, 40}, {SP::Op2Sustain, 100}, {SP::FmVelocity, 100}})));
    CHECK(at(play({{SP::Algorithm, 7}, {SP::Op1Level, 0}, {SP::Op2Level, 0}, {SP::Op4Level, 100}, {SP::Op4Sustain, 100}, {SP::Feedback, 80}}), 440) > 0.01);
    // High notes with everything up do not turn into noise.
    for (int how = 0; how < 8; ++how) {
        const auto b = play({{SP::Algorithm, float(how)}, {SP::Op2Level, 100}, {SP::Op3Level, 100}, {SP::Op4Level, 100}, {SP::Op2Sustain, 100}, {SP::Op3Sustain, 100}, {SP::Op4Sustain, 100}, {SP::Op3Ratio, 1}}, 97);
        const double f = hzOf(97); double worst = 0; for (int k = 14; k < 21; ++k) worst = std::max(worst, powerAt(b, 0.2, 0.9, std::fabs(48000 - k * f)));
        if (worst > 0.05 * level(b, 0.2, 0.9)) std::printf("algorithm %d folds back at %.1f dB\n", how, db(worst, level(b, 0.2, 0.9))); CHECK(sane(b) && worst < 0.05 * level(b, 0.2, 0.9));
    }
}

static void grainsHoldAMoment() {
    // Half a second at 262 Hz, then half a second at 523 Hz.
    auto s = std::make_shared<Sample>(); for (int i = 0; i < 48000; ++i) s->left.push_back(0.5f * float(std::sin(2 * M_PI * (i < 24000 ? 261.626 : 523.251) * i / 48000)));
    const auto play = [&](std::initializer_list<std::pair<int, float>> set, int key = 60) {
        auto e = engine(Instrument::Sampler); e->setSynthParam(0, SP::Grains, 1); e->setSynthParam(0, SP::GrainSpray, 0); e->setSynthParam(0, SP::GrainSpeed, 0); for (auto [p, v] : set) e->setSynthParam(0, p, v);
        Arrangement a; a.zones = {{0, 60, s}}; e->setArrangement(a); e->post(note(0, key)); return run(*e, 48000 * 3);
    };
    // Held at one place it goes on for longer than the recording, and a higher key does not move the place.
    const auto low = play({{SP::GrainPosition, 20}}); CHECK(sane(low)); CHECK(powerAt(low, 1.5, 2.9, 261.626) > 0.02 && powerAt(low, 1.5, 2.9, 523.251) < 0.002);
    const auto up = play({{SP::GrainPosition, 20}}, 67); CHECK(powerAt(up, 1.5, 2.9, 392) > 0.02 && powerAt(up, 1.5, 2.9, 784) < 0.002);
    CHECK(powerAt(play({{SP::GrainPosition, 70}}), 1.5, 2.9, 523.251) > 0.02);
    // At half speed the second half comes after a second, at the same pitch.
    const auto slow = play({{SP::GrainSpeed, 50}}); CHECK(powerAt(slow, 0.2, 0.8, 261.626) > 10 * powerAt(slow, 0.2, 0.8, 523.251)); CHECK(powerAt(slow, 1.2, 1.8, 523.251) > 10 * powerAt(slow, 1.2, 1.8, 261.626));
    CHECK(biggestStep(low, 0, 140000) < 0.1f);
    // Backwards at random, spread to both sides, and gone when let go.
    auto e = engine(Instrument::Sampler); for (auto [p, v] : {std::pair<int, float>{SP::Grains, 1}, {SP::GrainBack, 50}, {SP::GrainSpread, 100}, {SP::GrainSpray, 100}, {SP::GrainPitch, 12}, {SP::OneShot, 1}, {SP::Release, 100}}) e->setSynthParam(0, p, v);
    Arrangement a; a.zones = {{0, 60, s}}; e->setArrangement(a); e->post(note(0, 60)); const auto b = run(*e, 48000); double apart = 0; for (size_t i = 0; i < b.size(); i += 2) apart += std::fabs(b[i] - b[i + 1]); CHECK(sane(b) && apart > 100);
    e->post({Event::Type::NoteOff, 0, 60}); CHECK(level(run(*e, 48000), 0.7, 1) == 0);
    for (int n = 0; n < 16; ++n) e->post(note(0, 48 + n)); e->setSynthParam(0, SP::GrainRate, 100); e->setSynthParam(0, SP::GrainSize, 200);
    const auto from = std::chrono::steady_clock::now(); run(*e, 48000); std::printf("grains: 16 notes take %.1f%% of real time\n", 100 * std::chrono::duration<double>(std::chrono::steady_clock::now() - from).count());
}

static void synthEnvelopesKeepTime() {
    auto e = patched({{SP::Osc1Shape, 0}, {SP::Attack, 200}, {SP::Decay, 300}, {SP::Sustain, 50}, {SP::Release, 400}});
    e->post(note(0, 69));
    auto b = run(*e, 48000);
    const double top = level(b, 0.195, 0.21), half = level(b, 0.095, 0.105);
    CHECK(std::fabs(half / top - 0.5) < 0.05 && std::fabs(level(b, 0.8, 1.0) / top - 0.5) < 0.05);
    CHECK(biggestStep(b, 0, 47000) < 0.03f);
    e->post({Event::Type::NoteOff, 0, 69});
    b = run(*e, 48000);
    CHECK(std::fabs(20 * std::log10(level(b, 0.195, 0.205) / (top * 0.5)) + 30) < 2);  // half the time, half of 60 dB
    CHECK(level(b, 0.8, 1.0) == 0);
}

static void synthFilterAndModulation() {
    const auto at = [](std::initializer_list<std::pair<int, float>> set, double hz) { auto e = patched(set); e->post(note(0, 45)); return powerAt(run(*e, 48000), 0.3, 0.9, hz); };
    const double open = at({}, 1760), low24 = at({{SP::Cutoff, 440}}, 1760), low12 = at({{SP::FilterType, 1}, {SP::Cutoff, 440}}, 1760);
    CHECK(std::fabs(20 * std::log10(low12 / open) + 24) < 2 && std::fabs(20 * std::log10(low24 / open) + 48) < 3);
    CHECK(at({{SP::FilterType, 3}, {SP::Cutoff, 2000}}, 110) < at({}, 110) * 0.02);
    CHECK(at({{SP::Cutoff, 880}, {SP::Resonance, 90}}, 880) > at({{SP::Cutoff, 880}}, 880) * 4);
    CHECK(at({{SP::Cutoff, 200}, {SP::FilterEnv, 5}, {SP::FilterSustain, 100}}, 1760) > low24 * 20);
    // An LFO on the pitch, free and in time with the song.
    const auto swings = [](std::initializer_list<std::pair<int, float>> set, double seconds) {
        auto e = patched(set); e->setBpm(120); e->post(note(0, 69));
        const auto b = run(*e, 48000 * 2);
        int crossings = 0; double was = 0;
        for (double t = 0.1; t < 0.1 + seconds; t += 0.01) { const double c = cents(pitchAt(b, t, 440), 69); if (c * was < 0) ++crossings; if (std::fabs(c) > 1) was = c; }
        return crossings;
    };
    CHECK(std::abs(swings({{SP::Osc1Shape, 0}, {SP::Lfo1Amount, 25}, {SP::Lfo1Rate, 4}}, 1.5) - 12) <= 1);
    CHECK(std::abs(swings({{SP::Osc1Shape, 0}, {SP::Lfo1Amount, 25}, {SP::Lfo1Sync, 3}}, 1.5) - 6) <= 1);
    CHECK(swings({{SP::Osc1Shape, 0}}, 1.5) == 0);
}

static void synthPlaysOneNoteAtATime() {
    auto e = patched({{SP::Osc1Shape, 0}, {SP::Mode, SynthPatch::Legato}, {SP::Glide, 200}});
    e->post(note(0, 57));
    auto b = run(*e, 24000);
    CHECK(std::fabs(cents(pitchAt(b, 0.1, 220), 57)) < 3);  // nothing to slide from
    e->post(note(0, 69));
    b = run(*e, 48000);
    std::vector<double> ups;  // the pitch half way through the slide, from where the wave rises through zero
    for (size_t i = 3840; i < 5760; ++i) if (b[i * 2] < 0 && b[i * 2 + 2] >= 0) ups.push_back(double(i) + b[i * 2] / double(b[i * 2] - b[i * 2 + 2]));
    CHECK(std::fabs(cents(48000 * double(ups.size() - 1) / (ups.back() - ups.front()), 63)) < 60);
    CHECK(std::fabs(cents(pitchAt(b, 0.4, 440), 69)) < 3 && biggestStep(b, 0, 47000) < 0.04f);
    CHECK(powerAt(b, 0.25, 0.5, 220) < 0.002);
    e->post({Event::Type::NoteOff, 0, 69});  // back to the key still held
    b = run(*e, 48000);
    CHECK(std::fabs(cents(pitchAt(b, 0.4, 220), 57)) < 3);
    e->post({Event::Type::NoteOff, 0, 57});
    CHECK(level(run(*e, 24000), 0.3, 0.5) == 0);
    // A note left by the instrument before is not taken over.
    auto x = engine(Instrument::Lead);
    x->setSynthParam(0, SP::Mode, SynthPatch::Mono);
    x->post(note(0, 57)); run(*x, 480);
    x->setInstrument(0, int(Instrument::Synth));
    x->post(note(0, 69));
    CHECK(sane(run(*x, 9600)));
}

static void anyPatchStaysSane() {
    uint32_t seed = 7;
    const auto next = [&] { seed = seed * 1664525u + 1013904223u; return float(seed >> 8) / float(1 << 24); };
    for (int k = 0; k < 120; ++k) {
        auto e = engine(k % 3 ? Instrument::Synth : Instrument::Sampler);
        Arrangement a; a.zones = {{0, 60, sine(261.63, 0.3)}};
        a.zones[0].loop = k & 1; a.zones[0].reverse = k & 2; a.zones[0].loopStart = next() * 0.4 - 0.05; a.zones[0].loopEnd = next() * 0.4; a.zones[0].fade = next() * 0.4; a.zones[0].start = next() * 0.3; a.zones[0].end = next() * 0.3;
        e->setArrangement(a);
        for (int round = 0; round < 3; ++round) {
            for (int p = 0; p < SP::Count; ++p) {
                const float u = next(); const auto& r = kSynthRanges[size_t(p)];
                e->setSynthParam(0, p, p == SP::Attack || p == SP::FilterAttack ? u * 20 : u < 0.1f ? r.min : u > 0.9f ? r.max : r.min + u * (r.max - r.min));
            }
            for (int n : {24, 60, 67, 108}) e->post(note(0, n));
            const auto b = run(*e, 4800);
            float top = 0; for (float v : b) top = std::max(top, std::fabs(v));
            if (!sane(b) || top > 40) std::printf("patch %d peaks at %.1f\n", k, top);
            CHECK(sane(b) && top < 40);
            e->post({Event::Type::NoteOff, 0, 60});
        }
    }
    auto e = engine(Instrument::Synth);
    e->setSynthParam(99, 0, 1); e->setSynthParam(0, -1, 1); e->setSynthParam(0, SP::Count, 1); e->setSynthParam(0, SP::Cutoff, NAN);
}

static void synthFollowsAutomationAndCostsLittle() {
    auto e = patched({{SP::Osc1Shape, 2}});
    e->setBpm(60);
    Arrangement a;
    a.notes = {{0, 2, 0, 45, Articulation::Open, 0.9f}};
    a.lanes = {{0, Lane::Synth, SP::Cutoff, {{0, 100.f}, {1, 100.f}, {1, 20000.f}}}, {0, Lane::Synth, 999, {{0, 1.f}}}, {kMasterChannel, Lane::Synth, 0, {{0, 1.f}}}};
    e->setArrangement(a);
    e->post({Event::Type::Play});
    const auto b = run(*e, 96000);
    CHECK(powerAt(b, 0.3, 0.9, 1760) < powerAt(b, 1.3, 1.9, 1760) * 0.01);

    auto x = patched({{SP::Unison, 7}, {SP::Osc2Level, 80}, {SP::Cutoff, 3000}, {SP::Drive, 20}, {SP::SubLevel, 50}});
    for (int n = 0; n < 16; ++n) x->post(note(0, 48 + n));
    const auto from = std::chrono::steady_clock::now();
    run(*x, 48000);
    std::printf("synth: 16 notes of 7 voices take %.1f%% of real time\n", 100 * std::chrono::duration<double>(std::chrono::steady_clock::now() - from).count());
    for (int engine : {1, 2}) {
        x->setSynthParam(0, SP::Engine, float(engine)); x->setSynthParam(0, SP::Op3Level, 50); x->setSynthParam(0, SP::Op4Level, 50);
        const auto began = std::chrono::steady_clock::now(); run(*x, 48000);
        std::printf("synth engine %d: 16 notes of 7 voices take %.1f%% of real time\n", engine, 100 * std::chrono::duration<double>(std::chrono::steady_clock::now() - began).count());
    }
}

static void samplerZonesPlayAsSet() {
    const auto play = [](Zone z, int key, float v, std::initializer_list<std::pair<int, float>> set = {}, int frames = 48000) {
        auto e = patched(set, Instrument::Sampler);
        Arrangement a; a.zones = {std::move(z)};
        e->setArrangement(a);
        e->post(note(0, key, Articulation::Open, v));
        return run(*e, frames);
    };
    Zone z{0, 69, sine(440, 1)};
    CHECK(std::fabs(cents(pitchAt(play(z, 72, 0.9f), 0.3, hzOf(72)), 72)) < 2);
    z.tune = 0.5f;
    CHECK(std::fabs(cents(pitchAt(play(z, 69, 0.9f), 0.3, 440), 69) - 50) < 2);
    z.tune = 0; z.low = 60; z.high = 70; z.softest = 0.5f; z.hardest = 0.8f;
    CHECK(level(play(z, 71, 0.6f), 0, 0.5) == 0 && level(play(z, 70, 0.4f), 0, 0.5) == 0 && level(play(z, 70, 0.9f), 0, 0.5) == 0 && level(play(z, 60, 0.6f), 0, 0.5) > 0.01);
    z.low = z.high = -1; z.softest = 0; z.hardest = 1;
    const double full = level(play(z, 69, 1), 0.1, 0.5);
    z.gain = 0.5f; CHECK(std::fabs(level(play(z, 69, 1), 0.1, 0.5) / full - 0.5) < 0.01);
    z.gain = 1; z.pan = -1;
    { const auto b = play(z, 69, 1); float right = 0; for (size_t i = 1; i < b.size(); i += 2) right = std::max(right, std::fabs(b[i])); CHECK(right < 1e-5f); }
    z.pan = 0;
    // Only the part between the ends, either way round.
    auto two = std::make_shared<Sample>(*sine(440, 1));
    for (size_t i = 24000; i < 48000; ++i) two->left[i] = float(0.5 * std::sin(2 * M_PI * 880 * double(i) / 48000));
    if (!two->right.empty()) two->right = two->left;
    z.sample = two; z.start = 0.5;
    CHECK(std::fabs(pitchAt(play(z, 69, 1), 0.2, 880) - 880) < 2 && level(play(z, 69, 1), 0.55, 0.9) == 0);
    z.start = 0; z.end = 0.25;
    { const auto b = play(z, 69, 1); CHECK(level(b, 0.27, 0.9) == 0 && biggestStep(b, 100, 20000) < 0.05f); }
    z.end = 0; z.reverse = true;
    { const auto b = play(z, 69, 1); CHECK(std::fabs(pitchAt(b, 0.2, 880) - 880) < 2 && std::fabs(pitchAt(b, 0.7, 440) - 440) < 2); }
    // A loop holds for as long as the key, without a seam where its ends do not meet.
    for (bool back : {false, true}) {
        Zone l{0, 69, sine(441, 1)}; l.loop = true; l.reverse = back; l.loopStart = 0.4; l.loopEnd = 0.7003; l.fade = 0.1;
        const auto b = play(l, 69, 1, {}, 48000 * 4);
        CHECK(level(b, 3, 3.9) > full * 0.5 && biggestStep(b, 100, 190000) < 0.05f);
    }
    // Zones on the same key sound together, or in turn.
    for (bool turns : {false, true}) {
        auto e = patched({{SP::Turns, turns ? 1.f : 0.f}}, Instrument::Sampler);
        Arrangement a; a.zones = {{0, 60, sine(440, 1)}, {0, 60, sine(880, 1)}};
        e->setArrangement(a);
        e->post(note(0, 60)); const auto one = run(*e, 24000);
        e->post(note(0, 60)); const auto other = run(*e, 24000);
        CHECK(powerAt(one, 0.1, 0.4, 440) > 0.05 && (powerAt(one, 0.1, 0.4, 880) > 0.05) == !turns);
        CHECK(powerAt(other, 0.1, 0.4, 880) > 0.05 && (powerAt(other, 0.1, 0.4, 440) > 0.05) == !turns);
    }
    // To the end after a tap, and gone at once when its file is.
    auto e = patched({{SP::OneShot, 1}}, Instrument::Sampler);
    Arrangement a; a.zones = {{0, 60, sine(440, 1)}};
    e->setArrangement(a);
    e->post(note(0, 60)); e->post({Event::Type::NoteOff, 0, 60});
    CHECK(level(run(*e, 24000), 0.3, 0.5) > 0.05);
    e->setArrangement(Arrangement{});
    CHECK(level(run(*e, 4800), 0.01, 0.1) == 0);
}

static void automationTakesOver() {
    auto e = audioEngine();
    e->setBpm(60);
    Arrangement a;
    a.clips = {{0, 4, 1, 0, 0, 1.f, sine(1000, 5)}};
    a.lanes = {{0, Lane::Mix, Lane::Volume, {{1, 0.f}, {3, 1.f}}}, {0, Lane::Mix, Lane::Pan, {{0, -1.f}}}};
    CHECK(a.lanes[0].value(0) == 0.f && a.lanes[0].value(2) == 0.5f && a.lanes[0].value(9) == 1.f);
    e->setArrangement(a);
    e->post({Event::Type::Play});
    const auto b = run(*e, 48000 * 4);
    CHECK(level(b, 0.2, 0.9) < 1e-4);
    const auto left = [&](double t) { double s = 0; for (int i = int(t * 48000); i < int(t * 48000) + 480; ++i) s += double(b[i * 2]) * b[i * 2]; return std::sqrt(s / 480); };
    CHECK(std::fabs(left(2) - 0.177) < 0.01 && std::fabs(left(3.5) - 0.354) < 0.01);
    double right = 0; for (size_t i = 1; i < b.size(); i += 2) right = std::max(right, double(std::fabs(b[i])));
    CHECK(right < 1e-4);

    // The master volume and an effect knob.
    a.lanes = {{kMasterChannel, Lane::Mix, Lane::Volume, {{0, 0.5f}}}, {0, int(FxType::Overdrive), 2, {{0, -24.f}, {4, -24.f}}}};
    e->setFxChain(0, chain({FxType::Overdrive}));
    e->setArrangement(a);
    e->post({Event::Type::Play});
    const double quiet = level(run(*e, 48000), 0.5, 1);
    a.lanes.clear();
    e->setArrangement(a);
    CHECK(quiet < level(run(*e, 48000), 0.5, 1) * 0.1);
}

static void wheelsBendEveryInstrument() {
    for (int i = 0; i < int(Instrument::Count); ++i) {
        const auto type = Instrument(i);
        if (!hasVoices(type) || isKit(type)) continue;
        const int key = isBass(type) || type == Instrument::SynthBass ? 40 : type == Instrument::Glockenspiel ? 84 : 60;
        auto e = engine(type);
        // Struck bars go out of tune as they die away, so each moment is compared with itself unbent.
        auto x = engine(type); x->post(note(0, key));
        const auto same = run(*x, 67200);
        const double early = cents(pitchAt(same, 0.45, hzOf(key)), key), late = cents(pitchAt(same, 1.05, hzOf(key)), key);
        e->post(note(0, key));
        run(*e, 9600);
        e->setWheel(0, Lane::Bend, 2.f);
        const auto up = run(*e, 28800);
        e->setWheel(0, Lane::Bend, 0.f);
        const auto back = run(*e, 28800);
        CHECK(sane(up) && sane(back));
        const double a = cents(pitchAt(up, 0.25, hzOf(key + 2)), key + 2), b = cents(pitchAt(back, 0.25, hzOf(key)), key);
        // The recordings of real players waver a little.
        if (std::fabs(a - early) > 25 || std::fabs(b - late) > 25) { std::printf("instrument %d: %.1f then %.1f plain, %.1f bent, %.1f back\n", i, early, late, a, b); CHECK(false); }
        CHECK(level(up, 0.2, 0.5) > 1e-3 && level(up, 0.2, 0.5) < 4 * level(up, 0, 0.05) + 0.05);
    }
}

static void songMovesTheWheelsUntilThePlayerDoes() {
    auto e = engine(Instrument::Sampler);
    e->setBpm(60);
    Arrangement a;
    a.zones = {{0, 69, sine(440, 8)}};
    a.notes = {{0, 8, 0, 69, Articulation::Open, 1.f}};
    a.lanes = {{0, Lane::Performance, Lane::Bend, {{0, 0.f}, {1, 0.f}, {1, 2.f}, {2, 2.f}, {2, -12.f}}}};
    e->setArrangement(a);
    e->setWheel(0, Lane::Bend, 7.f);  // where the wheel was left does not matter
    e->post({Event::Type::Play});
    auto b = run(*e, 48000 * 3);
    CHECK(std::fabs(cents(pitchAt(b, 0.5, 440), 69)) < 3 && std::fabs(cents(pitchAt(b, 1.5, hzOf(71)), 71)) < 3 && std::fabs(cents(pitchAt(b, 2.5, 220), 57)) < 3);
    CHECK(biggestStep(b, 100, 140000) < 0.08f);
    e->setWheel(0, Lane::Bend, 5.f);
    CHECK(std::fabs(cents(pitchAt(run(*e, 24000), 0.2, hzOf(74)), 74)) < 3);
    e->post({Event::Type::Play});
    CHECK(std::fabs(cents(pitchAt(run(*e, 24000), 0.2, 440), 69)) < 3);

    // Round the cycle the song has it back too.
    e->setLoop(true, 0, 1);
    e->post({Event::Type::Play});
    e->setWheel(0, Lane::Bend, 5.f);
    b = run(*e, 96000);
    CHECK(std::fabs(cents(pitchAt(b, 1.4, 440), 69)) < 3);
}

static void modWheelAndExpression() {
    const auto wobble = [](Instrument type, int wheel, float to) {
        auto e = engine(type);
        Arrangement a; a.zones = {{0, 60, sine(261.63, 5)}};
        e->setArrangement(a);
        e->setWheel(0, wheel, to);
        e->post(note(0, 60));
        const auto b = run(*e, 72000);
        double lo = 1e9, hi = -1e9;
        for (double t = 0.4; t < 1.1; t += 0.02) { const double c = cents(pitchAt(b, t, hzOf(60)), 60); lo = std::min(lo, c); hi = std::max(hi, c); }
        return hi - lo;
    };
    for (auto type : {Instrument::Lead, Instrument::Sampler, Instrument::DrawbarOrgan}) {
        const double still = wobble(type, Lane::Mod, 0.f);
        if (still >= 10) std::printf("instrument %d wobbles by %.1f\n", int(type), still);
        CHECK(still < 10);
        // The measurement averages over most of a swing, so it sees less than there is.
        CHECK(wobble(type, Lane::Mod, 1.f) > 15 && wobble(type, Lane::Pressure, 1.f) > 15);
    }
    auto e = engine(Instrument::Sampler);
    Arrangement a; a.zones = {{0, 60, sine(261.63, 5)}};
    e->setArrangement(a);
    e->post(note(0, 60));
    const double full = level(run(*e, 24000), 0.2, 0.5);
    e->setWheel(0, Lane::Expression, 0.5f);
    const auto b = run(*e, 24000);
    CHECK(std::fabs(level(b, 0.2, 0.5) - full / 4) < full * 0.02 && biggestStep(b, 0, 24000) < 0.05f);
    e->setWheel(0, Lane::Expression, 0.f);
    CHECK(level(run(*e, 24000), 0.2, 0.5) < 1e-4);
    e->setWheel(0, 9, 1.f); e->setWheel(99, 0, 1.f); e->setWheel(0, 0, NAN); e->setWheel(0, 0, 1e30f);
    CHECK(sane(run(*e, 4800)));
}

static void busesSendsAndMasterEffects() {
    auto e = audioEngine();
    Arrangement a; a.clips = {{0, 40, 1, 0, 0, 1.f, sine(1000, 10, 0.2f)}};
    e->setArrangement(a);
    e->post({Event::Type::Play});
    const double plain = level(run(*e, 24000), 0.2, 0.5);
    e->setTrackMix(kFirstBus + 1, 0.5f, 0, false, false);
    e->setRouting(0, 1, {});
    CHECK(std::fabs(level(run(*e, 24000), 0.2, 0.5) / plain - 0.5) < 0.01);
    e->takePeak(kFirstBus + 1); run(*e, 4800);
    CHECK(std::fabs(e->takePeak(kFirstBus + 1) - 0.1f) < 0.005f);
    e->setTrackMix(kFirstBus, 1, 0, false, false);
    e->setRouting(0, -1, {0.5f, 0, 0, 0});
    CHECK(std::fabs(level(run(*e, 24000), 0.2, 0.5) / plain - 1.5) < 0.02);
    e->setTrackMix(0, 1, 0, false, true);  // soloing a track keeps its buses
    CHECK(std::fabs(level(run(*e, 24000), 0.2, 0.5) / plain - 1.5) < 0.02);
    e->setRouting(0, -1, {});
    e->setFxChain(kMasterChannel, chain({FxType::Eq}));
    e->setFxParam(kMasterChannel, int(FxType::Eq), 5, -18);
    e->setFxParam(kMasterChannel, int(FxType::Eq), 4, 1000);
    CHECK(level(run(*e, 24000), 0.2, 0.5) < plain * 0.3);

    // A reverb on a bus rings on after the track stops.
    e->setFxChain(kMasterChannel, 0);
    e->setFxChain(kFirstBus, chain({FxType::Reverb}));
    e->setRouting(0, -1, {1.f, 0, 0, 0});
    run(*e, 48000);
    e->post({Event::Type::Stop});
    CHECK(level(run(*e, 24000), 0.1, 0.3) > 1e-4);
}

static void sidechainDucks() {
    auto e = audioEngine();
    e->setInstrument(1, int(Instrument::Audio));
    e->setTrackMix(1, 0, 0, false, false);  // the key works even with its fader down
    Arrangement a;
    a.clips = {{0, 8, 1, 0, 0, 1.f, sine(1000, 5, 0.2f)}, {2, 4, 2, 1, 0, 1.f, sine(60, 5, 0.9f)}};
    e->setBpm(120);
    e->setFxChain(0, chain({FxType::Compressor}));
    const int comp = int(FxType::Compressor);
    e->setFxParam(0, comp, 0, -30); e->setFxParam(0, comp, 1, 20); e->setFxParam(0, comp, 2, 1); e->setFxParam(0, comp, 4, 0);
    e->setFxParam(0, comp, 6, 2);  // listen to track 1 (counted from 0)
    e->setArrangement(a);
    e->post({Event::Type::Play});
    const auto b = run(*e, 48000 * 3);
    CHECK(std::fabs(level(b, 0.3, 0.9) - 0.2 / std::sqrt(2)) < 0.01);
    CHECK(level(b, 1.2, 1.9) < 0.03);
    CHECK(level(b, 2.7, 3.0) > 0.12);
}

// A vocoder on one track speaks with what another track plays.
static void anotherTrackSpeaks() {
    auto e = audioEngine();
    e->setInstrument(1, int(Instrument::Audio));
    e->setTrackMix(1, 0, 0, false, false);
    Arrangement a;
    a.clips = {{0, 8, 1, 0, 0, 1.f, sine(1000, 5, 0.2f)}, {2, 4, 2, 1, 0, 1.f, sine(1000, 5, 0.6f)}};
    e->setBpm(120); e->setFxChain(0, chain({FxType::Vocoder}));
    e->setFxParam(0, int(FxType::Vocoder), 0, 0); e->setFxParam(0, int(FxType::Vocoder), 6, 2);
    e->setArrangement(a); e->post({Event::Type::Play});
    const auto b = run(*e, 48000 * 3);
    CHECK(level(b, 0.3, 0.9) < 1e-4); CHECK(level(b, 1.2, 1.9) > 0.01); CHECK(level(b, 2.7, 3.0) < 1e-3);
}

static void inputIsMonitoredAndRecorded() {
    auto e = audioEngine();
    const auto path = std::filesystem::temp_directory_path() / (std::to_string(getpid()) + "riff-take.wav");
    // The input is a ramp of frame numbers, so what is recorded says exactly when it was heard.
    int64_t clock = 0;
    const auto play = [&](int frames) {
        std::vector<float> in(96), out(192);
        double sum = 0;
        for (int i = 0; i < frames; i += 96) {
            for (auto& x : in) x = float(clock++) / 1e6f;
            gForbidAlloc = true; e->render(out.data(), 96, 2, in.data()); gForbidAlloc = false;
            for (float x : out) sum += std::fabs(x);
        }
        return sum;
    };
    CHECK(play(960) == 0);  // not monitored: silent
    e->setMonitor(0);
    CHECK(play(960) > 0);
    e->setMonitor(0, -1);
    play(48000 * 4);
    Recorder r(*e);
    r.start({{path}}, 48000);
    e->setBpm(120);
    e->setLoop(true, 0, 1);  // a take goes round with the cycle, and is written in one piece
    Event go{Event::Type::Play}; go.position = 0.3; go.countIn = 2; go.record = true;
    e->post(go);
    const int64_t begun = clock;
    play(48000);
    CHECK(e->recording());
    play(48000);
    CHECK(e->position() < 1);
    e->post({Event::Type::Stop});
    play(96);
    CHECK(!e->recording());
    const int64_t frames = r.finish();
    CHECK(frames == 48000);
    const auto s = Sample::load(path);
    CHECK(s->frames() == frames && s->right.empty() && s->rate == 48000);
    bool exact = true;
    for (int64_t i = 0; i < frames; ++i) exact &= s->left[size_t(i)] == float(begun + 48000 + i) / 1e6f;
    CHECK(exact);
    std::filesystem::remove(path);
    CHECK(r.finish() == 0);
}

static void severalInputsAtOnce() {
    auto e = audioEngine();
    constexpr int kInputs = 6;
    const auto dir = std::filesystem::temp_directory_path();
    std::vector<std::filesystem::path> files;
    for (int i = 0; i < 3; ++i) files.push_back(dir / (std::to_string(getpid()) + "riff-input" + std::to_string(i) + ".wav"));
    for (int t = 0; t < 3; ++t) { e->setInstrument(t, int(Instrument::Audio)); e->setTrackMix(t, 1, 0, false, false); }
    // Input k holds k + 1, and a frame number in its small digits.
    int64_t clock = 0;
    std::vector<float> out(192);
    const auto value = [](int64_t frame, int k) { return float(k + 1) * 0.01f + float(frame) * 1e-8f; };
    const auto play = [&](int frames) {
        std::vector<float> in(96 * kInputs);
        for (int i = 0; i < frames; i += 96) {
            for (int f = 0; f < 96; ++f, ++clock) for (int k = 0; k < kInputs; ++k) in[size_t(f * kInputs + k)] = value(clock, k);
            gForbidAlloc = true; e->render(out.data(), 96, 2, in.data(), kInputs); gForbidAlloc = false;
        }
    };
    const auto heard = [&] { play(9600); return std::pair{out[190], out[191]}; };
    e->setMonitor(0, 1); const auto one = heard();
    CHECK(one.first > 0.01f && std::fabs(one.first - one.second) < 1e-6f);
    e->setMonitor(1, 4, true); const auto two = heard();
    CHECK(std::fabs((two.first - one.first) / one.first - 2.5f) < 0.02f); CHECK(std::fabs((two.second - one.second) / one.second - 3.f) < 0.02f);  // 5 and 6 against 2
    e->setMonitor(0, -1); e->setMonitor(1, 20); heard(); CHECK(heard().first == 0.f);  // there is no such input
    e->setMonitor(1, -1);
    Recorder r(*e);
    r.start({{files[0], 3}, {files[1], 2, true}, {files[2], 3}}, 48000);  // two of them share an input
    Event go{Event::Type::Play}; go.record = true;
    e->post(go);
    const int64_t begun = clock;
    play(48000); e->post({Event::Type::Stop}); play(96);
    CHECK(r.finish() == 48000);
    const auto a = Sample::load(files[0]), b = Sample::load(files[1]), c = Sample::load(files[2]);
    CHECK(a->right.empty() && !b->right.empty() && b->frames() == 48000 && a->left == c->left);
    bool exact = a->frames() == 48000;
    for (int64_t i = 0; exact && i < 48000; ++i) exact = a->left[size_t(i)] == value(begun + i, 3) && b->left[size_t(i)] == value(begun + i, 2) && b->right[size_t(i)] == value(begun + i, 3);
    CHECK(exact);
    for (const auto& f : files) std::filesystem::remove(f);
}

static void wavFilesRoundTrip() {
    const auto path = std::filesystem::temp_directory_path() / (std::to_string(getpid()) + "riff-wav.wav");
    std::vector<float> x;
    for (int i = 0; i < 20000; ++i) x.push_back(std::sin(float(i) * 0.05f) * (i % 2 ? 0.9f : -0.4f));
    for (auto [format, error] : {std::pair{WavWriter::Pcm16, 6e-5f}, {WavWriter::Pcm24, 3e-7f}, {WavWriter::Float32, 0.f}}) {
        { WavWriter w(path, 2, 44100, format); w.write(x.data(), 4000); w.write(x.data() + 8000, 6000); w.finish(); }
        const auto s = Sample::load(path);
        CHECK(s->frames() == 10000 && s->rate == 44100);
        float worst = 0;
        for (size_t i = 0; i < 10000; ++i) worst = std::max({worst, std::fabs(s->left[i] - x[i * 2]), std::fabs(s->right[i] - x[i * 2 + 1])});
        CHECK(worst <= error);
    }
    const auto refused = [&] { try { Sample::load(path); return false; } catch (const std::exception&) { return true; } };
    std::ofstream(path, std::ios::binary) << "RIFF1234WAVEfmt "; CHECK(refused());
    std::ofstream(path, std::ios::binary) << "hello"; CHECK(refused());
    std::filesystem::remove(path); CHECK(refused());
}

// Long files are read while they play. What comes out must be what would have, had they been in memory.
static void longFilesPlayFromStorage() {
    const auto dir = std::filesystem::temp_directory_path();
    const auto file = [&](const char* n) { return dir / (std::to_string(getpid()) + "riff-long-" + n + ".wav"); };
    const auto noise = [&](const char* n, int channels, int seconds, uint32_t seed) {
        WavWriter w(file(n), channels, 48000, WavWriter::Float32);
        std::vector<float> x(size_t(48000 * channels));
        for (int s = 0; s < seconds; ++s) { for (auto& v : x) { seed = seed * 1664525u + 1013904223u; v = (float(seed >> 8) / float(1 << 24) - 0.5f) * 0.2f; } w.write(x.data(), 48000); }
        w.finish();
    };
    noise("mono", 1, 60, 1); noise("stereo", 2, 40, 2); noise("short", 1, 3, 3);
    CHECK(!Sample::open(file("short"))->stream);
    const auto song = [&](bool whole) {
        const auto get = [&](const char* n) { return whole ? Sample::load(file(n)) : Sample::open(file(n)); };
        Arrangement a;
        a.tempos = {{8, 90}, {20, 150}};
        const auto mono = get("mono"), stereo = get("stereo");
        CHECK(whole == !mono->stream && mono->frames() == 48000 * 60 && stereo->channel(1).empty() == !whole);
        a.clips = {{0, 60, 1, 0, 0.3, 1.f, mono}, {1.5, 40, 2, 1, 5.01, 0.8f, stereo, {0, 1, 1.f}, {}}, {30, 60, 3, 1, 0, 0.8f, mono}, {2, 6, 4, 2, 0, 1.f, get("short")}, {40, 200, 5, 2, 39, 1.f, stereo}};
        return a;
    };
    const auto tracks = [](EngineCore& e) { for (int t = 0; t < 3; ++t) { e.setInstrument(t, int(Instrument::Audio)); e.setTrackMix(t, 0.7f, 0, false, false); } e.setMetronome(false); };
    const auto same = [](const std::vector<float>& a, const std::vector<float>& b) { float worst = 0; for (size_t i = 0; i < a.size(); ++i) worst = std::max(worst, std::fabs(a[i] - b[i])); return a.size() == b.size() && worst < 1e-6f; };
    const auto exported = [&](bool whole) {
        auto o = std::make_unique<Offline>();
        tracks(o->core); o->setArrangement(song(whole));
        o->render(file("mix"), 3, 25, false, WavWriter::Float32);
        CHECK(o->streamer.held() <= Streamer::kSpare + (32u << 20) && (o->streamer.held() > 0) == !whole);
        return Sample::load(file("mix"))->left;
    };
    const auto wanted = exported(true);
    CHECK(rms(wanted, 0, wanted.size() / 2) > 0.01 && same(wanted, exported(false)));

    // Live, with a thread reading. This goes about ten times as fast as a song does.
    const auto live = [&](bool whole) {
        auto e = std::make_unique<EngineCore>();
        Streamer s(*e);
        e->prepare(48000); tracks(*e);
        std::vector<float> all, block(192);
        const auto go = [&](double seconds) {
            for (int i = 0; i < int(seconds * 500); ++i) {
                gForbidAlloc = true; e->render(block.data(), 96, 2); gForbidAlloc = false;
                all.insert(all.end(), block.begin(), block.end());
                if (!whole && i % 5 == 0) std::this_thread::sleep_for(std::chrono::milliseconds(1));
            }
        };
        const auto jump = [&](Event::Type type, double to) { Event v{type}; v.position = to; s.settle(to); e->post(v); };
        auto a = song(whole); s.follow(a); e->setArrangement(std::move(a));
        go(0.1); jump(Event::Type::Play, 2); go(6);
        jump(Event::Type::Seek, 45); go(4);
        e->setLoop(true, 3, 8); jump(Event::Type::Seek, 5); go(8);  // round it more than twice
        e->setLoop(false, 0, 0); jump(Event::Type::Play, 1); go(1);
        CHECK(e->starved() == 0);
        return all;
    };
    CHECK(same(live(true), live(false)));

    // A file that goes away is silent, and is said to be missing.
    auto o = std::make_unique<Offline>();
    tracks(o->core); o->setArrangement(song(false));
    std::filesystem::remove(file("mono"));
    bool said = false;
    try { o->render(file("mix"), 0, 2, false, WavWriter::Float32); } catch (const std::exception&) { said = true; }
    CHECK(said);
    // One that comes late starts softly.
    {
        auto e = std::make_unique<EngineCore>(); e->prepare(48000); tracks(*e);
        Arrangement a; a.clips = {{0, 40, 1, 0, 0, 1.f, Sample::open(file("stereo"))}};
        Streamer s(*e);
        e->setArrangement(a); e->post({Event::Type::Play});
        CHECK(rms(run(*e, 4800), 0, 4800) < 1e-6 && e->starved() == 1);
        s.follow(a, false); s.fill(e->position());
        const auto x = run(*e, 9600);
        CHECK(std::fabs(x[1]) < 0.002 && level(x, 0.05, 0.2) > 0.01 && e->starved() == 1);
    }
    for (const char* n : {"mono", "stereo", "short", "mix"}) std::filesystem::remove(file(n));
}

static void clipsFade() {
    // 120 bpm. A second of fade in, a second of fade out, on a two-second clip.
    const auto play = [](Clip c, double from = 0, int frames = 48000 * 3) {
        auto e = audioEngine();
        Arrangement a; a.clips = {std::move(c)}; e->setArrangement(std::move(a));
        Event go{Event::Type::Play}; go.position = from; e->post(go);
        return run(*e, frames);
    };
    const auto tone = sine(1000, 10);
    const double full = level(play({0, 4, 1, 0, 0, 1.f, tone}), 0.9, 1.1);
    const auto line = play({0, 4, 1, 0, 1.0, 1.f, tone, {0, 1, 1.f}, {1, 1, 1.f}});
    CHECK(std::fabs(level(line, 0.24, 0.26) / full - 0.25) < 0.02 && std::fabs(level(line, 0.74, 0.76) / full - 0.75) < 0.02);
    CHECK(std::fabs(level(line, 1.24, 1.26) / full - 0.75) < 0.02 && std::fabs(level(line, 1.74, 1.76) / full - 0.25) < 0.02);
    CHECK(level(line, 2.0, 2.5) < 1e-3);
    // Joined part-way, a fade is where it would have been.
    CHECK(std::fabs(level(play({0, 4, 1, 0, 1.0, 1.f, tone, {0, 1, 1.f}, {1, 1, 1.f}}, 1.0), 0.24, 0.26) / full - 0.75) < 0.02);
    // The first sound on a track is as loud as the rest: its level is already set.
    CHECK(level(play({0, 4, 1, 0, 0, 1.f, tone}), 0.0, 0.002) / full > 0.95);
    // One part of a longer fade.
    CHECK(std::fabs(level(play({0, 4, 1, 0, 0, 1.f, tone, {-1, 2, 1.f}, {}}), 0.0, 0.02) / full - 0.5) < 0.05);

    // Two different sounds crossfaded with even power stay equally loud; the same sound with straight lines does too.
    const auto cross = [&](std::shared_ptr<const Sample> b, float power) {
        auto e = audioEngine();
        Arrangement a; a.clips = {{0, 4, 1, 0, 0, 1.f, tone, {}, {1, 1, power}}, {2, 6, 2, 0, 1.0, 1.f, std::move(b), {0, 1, power}, {}}};
        e->setArrangement(std::move(a)); e->post({Event::Type::Play});
        const auto out = run(*e, 48000 * 3);
        double low = 9, high = 0;
        for (double t = 0.5; t < 2.5; t += 0.05) { const double l = level(out, t, t + 0.05) / full; low = std::min(low, l); high = std::max(high, l); }
        CHECK(low > 0.93 && high < 1.07);
    };
    cross(sine(1730, 10), 0.5f);
    cross(tone, 1.f);
}
// A line over a clip is followed in dB, wherever playback joins it and while it is redrawn.
static void clipsFollowTheirLine() {
    const auto tone = sine(1000, 4);
    Arrangement a; a.clips = {{0, 8, 1, 0, 0.0, 0.3f, tone, {}, {}, {{0.0, -60}, {0.5, -60}, {0.500001, 0}, {1.0, 0}, {2.0, -20}, {3.0, 6}}}};
    a.tidy();
    CHECK(Level::gain(a.clips[0].levels, 0.2) == 0.f && std::fabs(Level::gain(a.clips[0].levels, 1.5) - 0.3162f) < 1e-3f && std::fabs(Level::gain(a.clips[0].levels, 9) - 1.9953f) < 1e-3f);
    Arrangement plain = a; plain.clips[0].levels.clear();
    const auto play = [](const Arrangement& what, double from) { auto e = audioEngine(); e->setArrangement(what); Event go{Event::Type::Play}; go.position = from; e->post(go); return run(*e, 48000 * 3); };
    for (double from : {0.0, 2.6}) {
        const auto with = play(a, from), without = play(plain, from);
        double worst = 0;
        for (size_t i = 960; i < with.size(); ++i) {
            const double t = from / 2 + double(i / 2) / 48000;
            if (std::fabs(t - 0.5) < 0.001) continue;
            worst = std::max(worst, std::fabs(double(with[i]) - without[i] * double(Level::gain(a.clips[0].levels, t))));
        }
        std::printf("line over a clip from beat %.1f: off by %.5f\n", from, worst);
        CHECK(worst < 0.001);
    }
    // Drawn anew, and taken away, while it plays.
    auto e = audioEngine(); e->setArrangement(a); Event go{Event::Type::Play}; go.position = 3.0; e->post(go); run(*e, 9600);
    e->setArrangement(plain); run(*e, 480); const auto after = run(*e, 9600), other = play(plain, 3.0);
    float loud = 0, same = 0; for (size_t i = 0; i < 9600; ++i) { loud = std::max(loud, std::fabs(after[i])); same = std::max(same, std::fabs(other[i + 20000])); }
    CHECK(std::fabs(loud - same) < 0.02f * same);
}
static void punchRecordsOnlyItsRange() {
    auto e = audioEngine();
    int64_t clock = 0;
    const auto play = [&](int frames) {
        std::vector<float> in(96), out(192);
        for (int i = 0; i < frames; i += 96) {
            for (auto& x : in) x = float(clock++) / 1e6f;
            gForbidAlloc = true; e->render(out.data(), 96, 2, in.data()); gForbidAlloc = false;
        }
    };
    const auto path = std::filesystem::temp_directory_path() / (std::to_string(getpid()) + "riff-punch.wav");
    Recorder r(*e);
    r.start({{path}}, 48000);
    Event go{Event::Type::Play}; go.record = true; go.recordFrom = 1; go.recordTo = 3;  // 0.5 s to 1.5 s
    e->post(go);
    const int64_t begun = clock;
    play(96 * 750);
    CHECK(e->recording());
    play(96 * 500);
    CHECK(!e->recording() && e->playing());  // the song goes on
    const int64_t frames = r.finish();
    CHECK(frames >= 48000 && frames < 48000 + 256);
    const auto s = Sample::load(path);
    CHECK(s->left[0] == float(begun + 24000) / 1e6f && s->left[47999] == float(begun + 71999) / 1e6f);
    std::filesystem::remove(path);
}
// Into a cell of Live Loops: playback goes on untouched, and the end can be decided late.
static void recordsWhilePlaying() {
    auto e = audioEngine();
    int64_t clock = 0;
    const auto play = [&](int frames) {
        std::vector<float> in(96), out(192);
        for (int i = 0; i < frames; i += 96) {
            for (auto& x : in) x = float(clock++) / 1e6f;
            gForbidAlloc = true; e->render(out.data(), 96, 2, in.data()); gForbidAlloc = false;
        }
    };
    const auto record = [&](double from, double to) { Event r{Event::Type::Record}; r.recordFrom = from; r.recordTo = to; e->post(r); };
    const auto path = std::filesystem::temp_directory_path() / (std::to_string(getpid()) + "riff-cell.wav");
    e->setBpm(120);
    record(0, 4); play(96); CHECK(!e->recording());  // nothing plays
    e->post({Event::Type::Play}); play(9600);
    const int64_t begun = clock - 9600;
    const int jumps = e->clock().jumps;
    for (int round = 0; round < 2; ++round) {
        Recorder r(*e);
        r.start({{path}}, 48000);
        const double from = 1 + round * 4;
        record(from, round ? 1e18 : from + 2);
        while (e->position() < from + 1) play(96);
        CHECK(e->recording());
        if (round) record(from, from + 2);  // only now it is known where
        while (e->position() < from + 2.1) play(96);
        CHECK(!e->recording() && e->playing() && e->clock().jumps == jumps);
        CHECK(r.finish() == 48000);
        const auto s = Sample::load(path);
        const int64_t first = begun + int64_t(from * 24000);
        CHECK(s->left[0] == float(first) / 1e6f && s->left[47999] == float(first + 47999) / 1e6f);
    }
    record(100, 1e18); play(96); CHECK(e->recording());
    record(100, 0); play(96); CHECK(!e->recording());  // not after all
    std::filesystem::remove(path);
}

static void timeCanFollowAnotherDevice() {
    auto e = audioEngine();
    e->setBpm(120); e->post({Event::Type::Play});
    run(*e, 48000); const double one = e->position();
    e->setRate(1.05); run(*e, 48000); const double two = e->position();
    e->setRate(std::nan("")); e->setRate(0.5); run(*e, 48000);
    CHECK(std::fabs(one - 2) < 0.01 && std::fabs(two - one - 2.1) < 0.02 && std::fabs(e->position() - two - 1) < 0.02);
    // Changes of tempo are scaled too.
    Arrangement a; a.tempos = {{0, 60}}; e->setRate(2); e->setArrangement(std::move(a));
    e->post({Event::Type::Play}); run(*e, 48000);
    CHECK(std::fabs(e->position() - 2) < 0.02);
}

static std::vector<float> oneSide(const std::vector<float>& x) { std::vector<float> y; for (size_t i = 0; i < x.size(); i += 2) y.push_back(x[i]); return y; }
static void sendsCanLeaveBeforeTheFader() {
    auto e = engine(Instrument::Audio);
    e->setInstrument(1, int(Instrument::Audio));
    e->setMasterGain(1);
    e->setTrackMix(kFirstBus, 1, 0, false, false);
    Arrangement a; a.clips = {{0, 60, 1, 0, 0, 1.f, sine(400, 31, 0.1f)}}; e->setArrangement(std::move(a));
    // How loud the bus is, and how much it jumps, once the track is set like this.
    std::array<float, kBuses> send{};
    double jump = 0;
    const auto bus = [&](float fader, float level, bool mute = false, bool other = false, float pan = 0.f) {
        send[0] = level; e->setRouting(0, -1, send); e->setTrackMix(0, fader, pan, mute, false); e->setTrackMix(1, 1, 0, false, other);
        float most = 0, last = 0; std::vector<float> out(480);
        for (int i = 0; i < 100; ++i) {
            e->render(out.data(), 240, 2);
            for (int k = 0; k < 240; ++k) { const float x = e->left(kFirstBus)[k]; if (i > 0 || k > 0) jump = std::max<double>(jump, std::fabs(x - last)); last = x; if (i >= 60) most = std::max(most, std::fabs(x)); }
        }
        return most;
    };
    e->post({Event::Type::Play});
    bus(1, 0);
    jump = 0;
    CHECK(std::fabs(bus(0.5f, 1) - 0.05f) < 1e-3f);   // after the fader
    CHECK(std::fabs(bus(0.5f, -1) - 0.1f) < 1e-3f);   // before it
    CHECK(std::fabs(bus(0, -0.5f) - 0.05f) < 1e-3f);  // though it is all the way down
    CHECK(std::fabs(bus(0.5f, -1, false, false, 1) - 0.1f) < 1e-3f);  // nor panned
    CHECK(bus(1, -1, true) < 1e-3f);           // but muted is muted
    CHECK(bus(1, -1, false, true) < 1e-3f);    // and another track soloed
    CHECK(std::fabs(bus(1, -1) - 0.1f) < 1e-3f);
    CHECK(bus(1, 0) < 1e-4f);
    CHECK(jump < 0.012);  // the tone itself moves by 0.0052
    // Playing on it costs no memory.
    gAllocs = 0; std::vector<float> out(480); e->setRouting(0, -1, send); for (int i = 0; i < 50; ++i) e->render(out.data(), 240, 2);
    CHECK(gAllocs == 0);
}

static void clicksAreChosen() {
    // Where clicks begin in two bars of 3/4 at 120, and how loud each is.
    const auto clicks = [](float level, int sound, int division, bool accent, int64_t change = -1) {
        auto e = engine(); e->setMetronome(true); e->setTimeSignature(3, 4); e->setBpm(120); e->setMasterGain(1);
        if (change < 0) e->setClick(level, sound, division, accent);
        e->post({Event::Type::Play});
        std::vector<float> x;
        for (int i = 0; i < 600; ++i) { if (i * 240 == change) e->setClick(level, sound, division, accent); const auto y = oneSide(run(*e, 240)); x.insert(x.end(), y.begin(), y.end()); }
        std::vector<std::pair<int, float>> found;
        for (size_t i = 0; i + 960 < x.size(); i += 960) { float m = 0; size_t at = i; for (size_t k = i; k < i + 960; ++k) if (std::fabs(x[k]) > m) { m = std::fabs(x[k]); at = k; } if (m > 0.02f && (found.empty() || int(i) - found.back().first > 4000)) found.push_back({int(at), m}); }
        CHECK(sane(x));
        return found;
    };
    const auto usual = clicks(1, 0, 1, true);
    CHECK(usual.size() == 6); CHECK(usual[0].second > 1.5f * usual[1].second); CHECK(std::fabs(usual[3].second - usual[0].second) < 0.02f);
    for (int sound = 0; sound < int(EngineCore::ClickSound::Count); ++sound) {
        const auto x = clicks(1, sound, 2, true);
        CHECK(x.size() == 12);
        for (size_t i = 0; i < x.size(); ++i) CHECK(std::abs(x[i].first - int(i) * 12000) < 200);
        CHECK(x[0].second > x[2].second && x[2].second > x[1].second);
    }
    const auto even = clicks(0.5f, 0, 1, false);
    CHECK(even.size() == 6); CHECK(std::fabs(even[0].second - 0.5f * usual[1].second) < 0.01f); CHECK(std::fabs(even[0].second - even[1].second) < 0.01f);
    CHECK(clicks(0, 0, 4, true).empty());
    // Changed while it plays: from there on, and still on the beat.
    const auto later = clicks(1, 0, 3, true, 60000);
    CHECK(later.size() == 3 + 10); for (const auto& c : later) CHECK(c.first % 8000 < 200);
}

static void stemsAddUpToTheMix() {
    const auto dir = std::filesystem::temp_directory_path();
    const auto file = [&](const char* n) { return dir / (std::to_string(getpid()) + "riff-stem-" + n + ".wav"); };
    auto o = std::make_unique<Offline>();
    auto& e = o->core;
    for (int t = 0; t < 3; ++t) { e.setInstrument(t, int(Instrument::Audio)); e.setTrackMix(t, t == 2 ? 0.5f : 0.8f, t * 0.3f, false, false); }
    e.setMasterGain(1.f);
    e.setTrackMix(kFirstBus, 0.6f, 0, false, false);
    std::array<float, kBuses> send{}; send[0] = 0.5f;
    e.setRouting(0, -1, send);  // straight out, and a little into the bus
    e.setRouting(1, 0, {});     // only into the bus
    e.setTrackMix(2, 0.5f, 0, true, false);  // muted
    Arrangement a;
    a.clips = {{0, 4, 1, 0, 0, 1.f, sine(400, 3, 0.05f)}, {1, 4, 2, 1, 0, 1.f, sine(900, 3, 0.05f)}, {0, 4, 3, 2, 0, 1.f, sine(1500, 3, 0.05f)}};
    e.setArrangement(std::move(a));
    std::vector<Offline::Stem> stems = {{0, file("0")}, {1, file("1")}, {2, file("2")}, {kFirstBus, file("bus")}};
    o->render(file("mix"), 0, 2, false, WavWriter::Float32, &stems);
    const auto mix = Sample::load(file("mix"));
    std::vector<std::shared_ptr<const Sample>> got;
    for (const auto& s : stems) got.push_back(Sample::load(s.file));
    CHECK(stems[0].peak > 0.03f && stems[1].peak > 0.02f && stems[2].peak < 1e-4f && stems[3].peak > 0.02f);
    float worst = 0;
    CHECK(mix->frames() == 96000);
    for (const auto& g : got) CHECK(g->frames() == 96000);
    for (size_t i = 0; i < 96000; ++i) worst = std::max(worst, std::fabs(mix->left[i] - got[0]->left[i] - got[3]->left[i]));
    CHECK(worst < 2e-3f);
    for (const auto& s : stems) std::filesystem::remove(s.file);
    std::filesystem::remove(file("mix"));
}
// A click in a file at each beat, on a track of its own, and where its sound comes out.
static std::shared_ptr<const Sample> tick(double seconds, double at) {
    auto s = std::make_shared<Sample>(*sine(100, seconds, 0.f));
    std::fill(s->left.begin(), s->left.end(), 0.f);
    // A soft bump: any plug-in passes it on in one piece.
    for (int i = -48; i <= 48; ++i) s->left[size_t(at * 48000) + 48 + size_t(i)] = 0.25f * (0.5f + 0.5f * std::cos(3.14159265f * float(i) / 48));
    return s;
}
static double centre(const std::vector<float>& x) {  // of the energy
    double a = 0, b = 1e-30;
    for (size_t i = 0; i < x.size(); ++i) { a += double(i) * x[i] * x[i]; b += double(x[i]) * x[i]; }
    return a / b;
}
static void tracksWaitForSlowPlugIns() {
    const uint64_t limiter = chain({FxType::Limiter}), shift = chain({FxType::PitchShift}), correct = chain({FxType::PitchCorrect});
    // Which track is heard, its effects, those of the others; into a bus, a send only, or straight out.
    const auto where = [&](uint64_t own, uint64_t other, uint64_t busFx, uint64_t masterFx, int way, int& late) {
        auto e = engine(Instrument::Audio);
        e->setInstrument(1, int(Instrument::Audio));
        e->setTrackMix(0, 1, 0, false, false); e->setTrackMix(kFirstBus, 1, 0, false, false); e->setMasterGain(1);
        e->setMetronome(false);
        std::array<float, kBuses> send{};
        if (way == 2) send[0] = 1;
        if (way == 3) send[0] = -1;  // before the fader
        if (way) e->setRouting(0, way == 1 ? 0 : -1, send);
        e->setFxChain(0, own); e->setFxChain(1, other); e->setFxChain(kFirstBus, busFx); e->setFxChain(kMasterChannel, masterFx);
        if (own == shift) { e->setFxParam(0, int(FxType::PitchShift), 0, 0.f); e->setFxParam(0, int(FxType::PitchShift), 2, 0.f); }  // only its dry sound
        Arrangement a; a.clips = {{0, 4, 1, 0, 0, 1.f, tick(2, 0.5)}};
        e->setArrangement(std::move(a));
        run(*e, 9600); e->post({Event::Type::Play});
        late = e->lateness();
        const auto x = oneSide(run(*e, 48000));
        CHECK(loudest(x) > 0.1);
        return centre(x) - late;
    };
    int late = 0;
    const double at = where(0, 0, 0, 0, 0, late);
    CHECK(late == 0 && std::fabs(at - 24048) < 1);
    for (const auto& c : std::vector<std::array<uint64_t, 4>>{{0, limiter, 0, 0}, {limiter, 0, 0, 0}, {0, shift, 0, 0}, {shift, limiter, 0, 0}, {0, correct, limiter, 0}, {limiter, shift, limiter, limiter}, {0, 0, 0, limiter}})
        for (int way = 0; way < 4; ++way) {
            const double x = where(c[0], c[1], c[2], c[3], way, late);
            if (std::fabs(x - at) > 1.5) std::printf("  way %d: %.1f frames off, of %d\n", way, x - at, late);
            CHECK(late > 0 && std::fabs(x - at) < 1.5);
        }
}
static void nothingWaitsForThePlayer() {
    const auto first = [](const std::vector<float>& x) { size_t i = 0; while (i < x.size() && std::fabs(x[i]) < 1e-3f) ++i; return i; };
    const auto time = [&](bool playing, uint64_t other, bool input) {
        auto e = engine(input ? Instrument::Audio : Instrument::Drums);
        e->setMetronome(false); e->setFxChain(1, other);
        if (playing) e->post({Event::Type::Play});
        run(*e, 9600);
        if (!input) { Event on{Event::Type::NoteOn}; on.track = 0; on.note = 38; on.velocity = 1.f; e->post(on); return first(run(*e, 4800)); }
        e->setMonitor(0);
        std::vector<float> in(4800, 0.2f), out(4800 * 2), x;
        e->render(out.data(), 4800, 2, in.data());
        for (size_t i = 0; i < 4800; ++i) x.push_back(out[i * 2]);
        return first(x);
    };
    for (bool input : {false, true}) {
        const size_t alone = time(false, 0, input);
        CHECK(time(true, 0, input) == alone);
        CHECK(time(true, chain({FxType::PitchShift, FxType::Limiter}), input) == alone);
    }
}
static void clickAndExportKeepTimeWithSlowPlugIns() {
    const auto click = [](uint64_t fx, int& late) {
        auto e = engine(); e->setMetronome(true); e->setFxChain(1, fx);
        run(*e, 9600); e->post({Event::Type::Play}); late = e->lateness();
        return centre(oneSide(run(*e, 12000)));
    };
    int late = 0; const double at = click(0, late);
    const double held = click(chain({FxType::PitchShift}), late);
    CHECK(late > 100 && std::fabs(held - late - at) < 1);

    const auto dir = std::filesystem::temp_directory_path();
    const auto file = [&](const char* n) { return dir / (std::to_string(getpid()) + "riff-late-" + n + ".wav"); };
    auto o = std::make_unique<Offline>(); auto& e = o->core;
    for (int t = 0; t < 2; ++t) { e.setInstrument(t, int(Instrument::Audio)); e.setTrackMix(t, 1, 0, false, false); }
    e.setMasterGain(1.f);
    e.setFxChain(1, chain({FxType::PitchShift})); e.setFxChain(kFirstBus, chain({FxType::Limiter})); e.setFxChain(kMasterChannel, chain({FxType::Limiter}));
    Arrangement a; a.clips = {{0, 4, 1, 0, 0, 1.f, tick(2, 0.5)}};
    e.setArrangement(std::move(a));
    std::vector<Offline::Stem> stems = {{0, file("stem")}};
    o->render(file("mix"), 0, 2, false, WavWriter::Float32, &stems);
    const auto mix = Sample::load(file("mix")), stem = Sample::load(file("stem"));
    CHECK(mix->frames() == 96000 && stem->frames() == 96000);
    CHECK(std::fabs(centre({mix->left.begin(), mix->left.end()}) - 24048) < 1.5);
    CHECK(std::fabs(centre({stem->left.begin(), stem->left.end()}) - 24048) < 1.5);
    std::filesystem::remove(file("mix")); std::filesystem::remove(file("stem"));
}
// The same song, only later: what ducks a bus, what moves by itself and echoes in time all move along.
static void allElseMovesAlongWithSlowPlugIns() {
    const auto play = [](uint64_t slow, int& late) {
        auto e = engine(Instrument::Audio);
        e->setInstrument(2, int(Instrument::Audio));
        for (int c : {0, 2, int(kFirstBus)}) e->setTrackMix(c, 1, 0, c == 0, false);
        e->setMasterGain(1);
        e->setRouting(2, 0, {});
        e->setFxChain(1, slow);
        e->setFxChain(kFirstBus, chain({FxType::Compressor}));
        const int comp = int(FxType::Compressor);
        e->setFxParam(kFirstBus, comp, 0, -40.f); e->setFxParam(kFirstBus, comp, 6, 1.f);
        Arrangement a;
        a.clips = {{1, 1, 1, 0, 0, 1.f, sine(300, 1, 0.5f)}, {0, 4, 2, 2, 0, 1.f, sine(700, 2, 0.2f)}};
        Lane fade; fade.channel = uint8_t(kFirstBus); fade.fx = Lane::Mix; fade.param = Lane::Volume; fade.points = {{0, 0.5f}, {3, 1.f}};
        a.lanes = {fade};
        e->setArrangement(std::move(a));
        run(*e, 9600); e->post({Event::Type::Play}); late = e->lateness();
        return oneSide(run(*e, 60000));
    };
    int none = 0, late = 0;
    const auto plain = play(0, none), held = play(chain({FxType::PitchShift}), late);
    CHECK(none == 0 && late == 336);
    CHECK(level(plain, 0.1, 0.4) > 0);
    float worst = 0, most = 0;
    for (size_t i = 2400; i < 59000; ++i) { worst = std::max(worst, std::fabs(held[i + size_t(late)] - plain[i])); most = std::max(most, std::fabs(plain[i])); }
    std::printf("moved along to within %.4f of %.2f\n", double(worst), double(most));
    CHECK(most > 0.05f && worst < 0.02f * most);
}
// How late the pitch tools really are, by the envelope of a voice that swells and fades.
static void pitchToolsAreSoon() {
    const auto late = [](FxType type, double hz, float semis) {
        auto fx = std::make_unique<FxRack>(); fx->prepare(48000);
        std::array<FxValues, kNumFx> v; for (int f = 0; f < kNumFx; ++f) for (int p = 0; p < kFxParams; ++p) v[f][p] = kFxRanges[f][p].def;
        if (type == FxType::PitchShift) { v[int(type)][0] = semis; v[int(type)][2] = 100.f; }
        const int n = 48000 * 4; std::vector<float> l(n), r, in;
        for (int i = 0; i < n; ++i) { double x = 0; for (int h = 1; h < 6; ++h) x += std::sin(6.283185307 * hz * h * i / 48000.) / h; l[size_t(i)] = float(0.2 * x * (1 + 0.8 * std::sin(6.283185307 * 3 * i / 48000.))); }
        in = r = l;
        for (int i = 0; i < n; i += 96) fx->process(chain({type}), v, {24000, i / 24000., true}, nullptr, &l[size_t(i)], &r[size_t(i)], 96);
        const auto phase = [&](const std::vector<float>& x) { double c = 0, s = 0; for (int i = 48000; i < n; ++i) { const double a = 6.283185307 * 3 * i / 48000., e = double(x[size_t(i)]) * x[size_t(i)]; c += e * std::cos(a); s += e * std::sin(a); } return std::atan2(-c, s); };
        return (phase(l) - phase(in)) / (6.283185307 * 3) * 1000;
    };
    for (double hz : {82.4, 110., 220.}) for (float s : {-12.f, -5.f, 7.f, 12.f}) {
        const double ms = late(FxType::PitchShift, hz, s); std::printf("shift %3.0f at %.0f Hz: %.1f ms late\n", double(s), hz, ms); CHECK(ms > 0 && ms < 16);
    }
    for (double hz : {100., 150., 225., 450.}) { const double ms = late(FxType::PitchCorrect, hz, 0); std::printf("correction at %.0f Hz: %.1f ms late\n", hz, ms); CHECK(ms > 0 && ms < 10); }
}
static void songsDecodeAndRefuseNonsense() {
    const auto s = sine(100, 0.1);
    const auto find = [&](int f, bool) { return f == 0 ? s : nullptr; };
    const std::vector<double> ok = {1, 4, 90, 1, 8, 3, 4, 2, 0, 4, 11, 2, 0.5, 0.8, 0, 0, 1, 0.5, 1, 1, 0.5, 0, 4, 12, 2, 0, 1, 9, 0, 0, 1, 0, 0, 1, 1, 3, 36, 0, 30, 40, 0, 1, 1, 0, 0, 0, 0, 1, 0, 0.01, 0.05, 0.01, 1, 20, -1, 0, 2, 0, 0.1, 4, 0.9, 1, 0, 2, 0, -6, 0.05, 3};
    Arrangement a;
    CHECK(a.decodeSong(ok.data(), ok.size(), find));
    a.tidy();
    CHECK(a.tempos.size() == 1 && a.meters.size() == 1 && a.clips.size() == 1 && a.clips[0].id == 11 && a.zones.size() == 1 && a.lanes.size() == 1 && a.lanes[0].points.size() == 2 && a.clips[0].levels.size() == 2 && a.clips[0].levels[1].db == 3.f);
    for (size_t n = 0; n < ok.size(); ++n) { std::vector<double> part(ok.begin(), ok.begin() + long(n)); Arrangement x; CHECK(!x.decodeSong(part.data(), n, find)); }
    uint32_t seed = 1;
    auto e = engine();
    for (int k = 0; k < 400; ++k) {
        auto bad = ok;
        for (int j = 0; j < 3; ++j) {
            seed = seed * 1664525u + 1013904223u;
            static constexpr double kOdd[] = {-1, 1e18, NAN, 255, 0.5, -1e9, INFINITY, 21};
            bad[(seed >> 8) % bad.size()] = kOdd[(seed >> 20) % 8];
        }
        Arrangement x; x.decodeSong(bad.data(), bad.size(), find);
        e->setArrangement(x);
        e->post({Event::Type::Play});
        CHECK(sane(run(*e, 192)));
    }
}

static void exportMatchesPlayback() {
    const auto path = std::filesystem::temp_directory_path() / (std::to_string(getpid()) + "riff-export.wav");
    const auto song = [](EngineCore& e) {
        e.setInstrument(0, int(Instrument::Piano));
        e.setBpm(120);
        e.setSequence({{0, 1, 0, 60, Articulation::Open, 0.9f}, {1, 2, 0, 64, Articulation::Open, 0.9f}});
    };
    auto o = std::make_unique<Offline>();
    song(o->core);
    o->render(path, 0, 1.0, false, WavWriter::Float32);
    const auto fixed = Sample::load(path);
    CHECK(fixed->frames() == 48000 && o->progress == 1.f);
    auto e = std::make_unique<EngineCore>();
    song(*e); e->setMetronome(false); run(*e, 4864);
    e->post({Event::Type::Play});
    const auto live = run(*e, 48000);
    float worst = 0;
    for (size_t i = 0; i < 48000; ++i) worst = std::max(worst, std::fabs(live[i * 2] - fixed->left[i]));
    CHECK(worst < 1e-4f);

    auto t = std::make_unique<Offline>();
    song(t->core);
    t->render(path, 0, 1.0, true, WavWriter::Pcm24);
    const auto tail = Sample::load(path);
    CHECK(tail->frames() > 48000 + 24000 && tail->frames() <= 48000 * 16);
    CHECK(std::fabs(tail->left.back()) < 1e-3f);
    auto x = std::make_unique<Offline>();
    x->cancelled = true;
    bool stopped = false;
    try { x->render(path, 0, 1, false, WavWriter::Pcm16); } catch (const std::exception&) { stopped = true; }
    CHECK(stopped);
    std::filesystem::remove(path);
}

// --- Recorded instruments ------------------------------------------------------------

static std::vector<uint8_t> packFile(const char* name) {
    std::ifstream f(std::string(CAPTURES) + "../instruments/" + name + ".pack", std::ios::binary);
    return {std::istreambuf_iterator<char>(f), {}};
}
static void loadPacks() {
    const std::pair<Instrument, const char*> all[] = {{Instrument::Guitar, "guitar"}, {Instrument::Bass, "bass"},
        {Instrument::Drums, "drums"}, {Instrument::Piano, "piano"}, {Instrument::ElectricPiano, "rhodes"},
        {Instrument::NylonGuitar, "nylon"}, {Instrument::UprightBass, "uprightbass"}, {Instrument::UprightPiano, "upright"},
        {Instrument::PipeOrgan, "organ"}, {Instrument::Harp, "harp"}, {Instrument::Marimba, "marimba"}, {Instrument::Glockenspiel, "glockenspiel"},
        {Instrument::Strings, "strings"}, {Instrument::Pizzicato, "pizzicato"}, {Instrument::Violin, "violin"}, {Instrument::Trumpet, "trumpet"},
        {Instrument::Trombone, "trombone"}, {Instrument::FrenchHorn, "horn"}, {Instrument::Tuba, "tuba"}, {Instrument::Flute, "flute"},
        {Instrument::Clarinet, "clarinet"}, {Instrument::Oboe, "oboe"}, {Instrument::Bassoon, "bassoon"}, {Instrument::JazzKit, "jazzkit"},
        {Instrument::DrumMachine, "drummachine"}, {Instrument::StudioKit, "studiokit"},
        {Instrument::SteelGuitar, "acoustic"}, {Instrument::Ukulele, "ukulele"}, {Instrument::Banjo, "banjo"}, {Instrument::Cello, "cello"}, {Instrument::Erhu, "erhu"},
        {Instrument::SopranoSax, "sopranosax"}, {Instrument::AltoSax, "altosax"}, {Instrument::TenorSax, "tenorsax"}, {Instrument::BaritoneSax, "baritonesax"},
        {Instrument::Recorder, "recorder"}, {Instrument::Harmonica, "harmonica"}, {Instrument::Accordion, "accordion"},
        {Instrument::ChoirAah, "choiraah"}, {Instrument::ChoirOoh, "choirooh"}, {Instrument::Harpsichord, "harpsichord"}, {Instrument::DanTranh, "dantranh"},
        {Instrument::Kalimba, "kalimba"}, {Instrument::SteelDrum, "steeldrum"}, {Instrument::Handpan, "handpan"}};
    for (const auto& [type, name] : all) {
        const auto bytes = packFile(name);
        InstrumentPack::publish(type, InstrumentPack::load(bytes.data(), bytes.size(), type));
        CHECK(InstrumentPack::get(type));
    }
}
static void damagedPacksAreRefused() {
    const auto good = packFile("rhodes");
    CHECK(good.size() > 1000);
    const auto refused = [](const std::vector<uint8_t>& b) {
        try { InstrumentPack::load(b.data(), b.size(), Instrument::ElectricPiano); } catch (const std::exception&) { return true; }
        return false;
    };
    CHECK(refused({}));
    CHECK(refused(std::vector<uint8_t>(good.begin(), good.begin() + 100)));
    CHECK(refused(std::vector<uint8_t>(good.begin(), good.end() - 5000)));  // the last recording runs off the end
    for (const char* index : {"0 60 0 127 1 0 0 0 4\n\nabcd", "9 60 0 127 1 0 0 0 4\n\nabcd", "0 60 0 127 1 0 0 0 99\n\nabcd", "0 60 x\n\nabcd", "\n\n"})
        CHECK(refused(std::vector<uint8_t>(index, index + std::strlen(index))));
}
static void everyKeyHasARecording() {
    for (auto type : {Instrument::Guitar, Instrument::Bass, Instrument::Piano, Instrument::ElectricPiano})
        for (int n = 0; n < 128; ++n)
            for (float v : {0.01f, 0.5f, 1.f}) {
                const auto p = InstrumentPack::get(type)->pick(InstrumentPack::Note, n, v, 7);
                CHECK(p.recording && p.recording->frames > 0);
                // In the usual range nothing is stretched far enough to sound like a toy.
                const int low = type == Instrument::Bass ? 23 : type == Instrument::Guitar ? 33 : 26, high = type == Instrument::Bass ? 63 : 88;
                if (n >= low && n <= high) CHECK(std::fabs(p.pitch - float(n)) < 3.6f);
            }
    for (int n : {35, 36, 37, 38, 40, 41, 42, 43, 44, 45, 46, 47, 48, 49, 50, 51, 52, 53, 55, 57, 59})
        for (auto kit : {Instrument::Drums, Instrument::JazzKit, Instrument::DrumMachine, Instrument::StudioKit})
            CHECK(InstrumentPack::get(kit)->pick(InstrumentPack::Note, n, 0.9f, 0).recording);
    CHECK(!InstrumentPack::get(Instrument::Drums)->pick(InstrumentPack::Note, 90, 0.9f, 0).recording);
}
static void repeatsUseDifferentTakes() {
    for (auto [type, n] : {std::pair{Instrument::Guitar, 40}, {Instrument::Drums, 38}, {Instrument::Drums, 36}, {Instrument::Bass, 28}}) {
        const auto* pack = InstrumentPack::get(type);
        CHECK(pack->pick(InstrumentPack::Note, n, 0.9f, 0).recording != pack->pick(InstrumentPack::Note, n, 0.9f, 1).recording);
        CHECK(pack->pick(InstrumentPack::Note, n, 0.1f, 0).recording != pack->pick(InstrumentPack::Note, n, 0.99f, 0).recording);
    }
    // The double-tracked guitar is two performances, not one copied across.
    auto e = engine();
    e->post(note(0, 40));
    const auto b = run(*e, 48000);
    double same = 0, l = 0, r = 0;
    for (size_t i = 2000; i < 40000; ++i) { same += double(b[2 * i]) * b[2 * i + 1]; l += double(b[2 * i]) * b[2 * i]; r += double(b[2 * i + 1]) * b[2 * i + 1]; }
    CHECK(l > 0 && r > 0 && same / std::sqrt(l * r) < 0.95);
}
static void harderIsLouder() {
    for (auto type : {Instrument::Guitar, Instrument::Bass, Instrument::Drums, Instrument::Piano, Instrument::ElectricPiano}) {
        double last = 0;
        for (float v : {0.2f, 0.4f, 0.6f, 0.8f, 1.f}) {
            auto e = engine(type);
            e->post(note(0, type == Instrument::Bass ? 33 : type == Instrument::Drums ? 38 : 57, Articulation::Open, v));
            const auto b = run(*e, 9600);
            const double now = rms(b, 0, 9600);
            CHECK(now > last * 1.05);
            last = now;
        }
    }
}
static void electricPianoLoopsAndDiesAway() {
    auto e = engine(Instrument::ElectricPiano);
    e->post(note(0, 60));
    const auto b = run(*e, 48000 * 9);
    CHECK(rms(b, 48000 * 8, 48000 * 9) > 1e-4);
    CHECK(rms(b, 48000 * 8, 48000 * 9) < 0.3 * rms(b, 0, 48000));
}

// Other devices are kept in time by where the engine says it is, so that must hold on every frame.
static void clockFollowsPlayback() {
    auto e = engine();
    e->setBpm(120); e->setLoop(true, 0, 2);
    const auto before = e->clock();
    CHECK(!before.playing && before.frame == 4800);
    e->post({Event::Type::Play}); run(*e, 24000);
    auto c = e->clock();
    CHECK(c.playing && c.jumps == before.jumps + 1 && c.laps == before.laps && c.frame == 28800 && std::fabs(c.beat - 1) < 1e-6);
    run(*e, 48000);  // 1 more second: once round the two-beat cycle
    c = e->clock();
    CHECK(c.laps == before.laps + 1 && c.jumps == before.jumps + 1 && std::fabs(c.beat - 1) < 1e-6);
    Event play{Event::Type::Play}; play.position = 8; play.countIn = 4;
    e->post(play); run(*e, 480);
    c = e->clock();
    CHECK(c.from == 8 && c.beat < 4.1 && c.jumps == before.jumps + 2);
    e->post({Event::Type::Stop}); run(*e, 480);
    CHECK(!e->clock().playing && e->clock().jumps == before.jumps + 3);
    e->prepare(48000);
    run(*e, 96); CHECK(e->clock().frame == 96);

    std::atomic<bool> done{false};
    e->setLoop(false, 0, 0); e->post({Event::Type::Play}); run(*e, 96);
    const auto start = e->clock();
    std::thread reader([&] { while (!done) { const auto k = e->clock(); if (std::fabs((k.beat - start.beat) - double(k.frame - start.frame) / 24000) > 1e-6) { ++gFailures; break; } } });
    run(*e, 480000, 96);
    done = true; reader.join();
}

// Stands in for a plug-in in another program: clicks when a key goes down and lets through what comes in at half, `late` frames later.
struct FakeGuest final : Guest {
    explicit FakeGuest(int late, bool instrument) : late(late), instrument(instrument) {}
    void ask(const GuestTime& t, const GuestNotes* n, const std::array<float, kKnobs>& k, const float* l, const float* r, int frames) noexcept override {
        time = t; knobs = k; ++asks;
        std::copy_n(l, frames, in[0].begin()); std::copy_n(r, frames, in[1].begin());
        hits.fill(0.f);
        for (int i = 0; n && i < n->count; ++i) {
            const auto& e = n->all[size_t(i)];
            if (e.frame < 0 || e.frame >= frames) ++wrong;
            if (e.kind == GuestNote::On) { hits[size_t(e.frame)] += 0.25f; ++on; } else if (e.kind == GuestNote::Off) ++off; else if (e.kind == GuestNote::Hush) ++hushed; else if (e.kind == GuestNote::Bend) bend = e.value;
        }
    }
    bool answer(float* l, float* r, int frames) noexcept override {
        if (dumb) return false;
        for (int i = 0; i < frames; ++i) {
            auto &a = line[0][at], &b = line[1][at];
            const float x = in[0][size_t(i)] * 0.5f + hits[size_t(i)], y = in[1][size_t(i)] * 0.5f + hits[size_t(i)];
            l[i] = late ? a : x; r[i] = late ? b : y;
            a = x; b = y;
            if (late) at = (at + 1) % size_t(late);
        }
        return true;
    }
    void rest() noexcept override { ++rests; }
    int latency() const noexcept override { return late; }
    bool plays() const noexcept override { return instrument; }
    const int late; const bool instrument;
    bool dumb = false;
    int on = 0, off = 0, hushed = 0, wrong = 0, asks = 0, rests = 0; float bend = 0.f;
    size_t at = 0;
    GuestTime time; std::array<float, kKnobs> knobs{}; std::array<float, 8192> hits{};
    std::array<std::array<float, 8192>, 2> in{}, line{};
};

static void guestsPlayInTime() {
    // Two instruments, one of which answers late: they are still heard together.
    FakeGuest soon(0, true), late(700, true);
    auto e = engine(Instrument::Plugin);
    e->setInstrument(1, int(Instrument::Plugin));
    for (int t : {0, 1}) { e->setTrackMix(t, 1.f, 0.f, false, false); e->setFxChain(t, chain({FxType::Guest1})); }
    CHECK(e->setGuest(0, 0, &soon) == nullptr); CHECK(e->setGuest(1, 0, &late) == nullptr); CHECK(e->setGuest(1, 8, &late) == &late);
    e->setBpm(120);
    e->setSequence({{0.25, 0.5, 0, 60, Articulation::Open, 1.f}, {0.25, 0.5, 1, 60, Articulation::Open, 1.f}});
    run(*e, 9600); e->post({Event::Type::Play});
    const auto b = run(*e, 48000, 257);
    int heard = 0; size_t where = 0;
    for (size_t i = 0; i < b.size(); i += 2) if (std::fabs(b[i]) > 1e-3f) { ++heard; where = i / 2; }
    std::printf("guests: %d frame(s), at %zu\n", heard, where);
    CHECK(heard == 1); CHECK(where == 6000 + 700);
    CHECK(soon.on == 1 && soon.off == 1 && late.on == 1 && late.off == 1 && !soon.wrong && !late.wrong);
    CHECK(soon.time.playing && soon.time.bpm == 120 && soon.time.numerator == 4 && soon.time.denominator == 4 && std::fabs(soon.time.beat - 2.0) < 0.05 && soon.time.bar == 0.0);

    // Knobs are as the plug-in has them until they are set.
    CHECK(soon.knobs[3] == -1.f);
    e->setFxParam(0, int(FxType::Guest1), 3, 0.75f); run(*e, 4800); CHECK(soon.knobs[3] == 0.75f && late.knobs[3] == -1.f);
    e->setWheel(0, 0, 1.f); run(*e, 4800); CHECK(soon.bend == 0.5f && late.bend == 0.f);
    // Panic hushes it, and it stays awake for a key.
    const int before = soon.hushed; e->post({Event::Type::Stop}); run(*e, 4800); e->post({Event::Type::AllNotesOff}); run(*e, 480); CHECK(soon.hushed > before);
    run(*e, 48000 * 5); e->post(note(0, 64)); run(*e, 4800); CHECK(soon.on == 2);
    // One that does not answer is silent. Switched off, it is told that it misses something.
    soon.dumb = true; e->post(note(0, 65)); CHECK(rms(run(*e, 4800), 0, 4800) == 0.0); soon.dumb = false;
    const int rested = soon.rests; e->setFxChain(0, chain({FxType::Guest1}) | 0x80); run(*e, 9600); CHECK(soon.rests > rested);
    CHECK(e->setGuest(0, 0, nullptr) == &soon); CHECK(e->setGuest(1, 0, nullptr) == &late);
    const int asked = soon.asks; run(*e, 4800); CHECK(soon.asks == asked);
}

static void guestsAreEffectsToo() {
    // Among other effects, and left out when it does not answer.
    auto level = [](bool there, bool dumb) {
        FakeGuest g(0, false); g.dumb = dumb;
        auto e = engine(Instrument::Lead);
        e->setFxChain(0, chain({FxType::Gain, FxType::Guest3})); if (there) e->setGuest(0, 2, &g);
        e->post(note(0, 60));
        const double r = rms(run(*e, 24000), 12000, 24000);
        CHECK(!there || (g.on == 1 && g.asks > 0));
        return r;
    };
    const double dry = level(false, false);
    CHECK(dry > 0.01); CHECK(std::fabs(level(true, false) / dry - 0.5) < 0.02); CHECK(std::fabs(level(true, true) / dry - 1.0) < 1e-3);
}

static void guestsComeAndGoWhilePlaying() {
    auto e = engine(Instrument::Plugin);
    e->setFxChain(0, chain({FxType::Guest1}));
    std::atomic<bool> done{false};
    std::thread audio([&] { std::vector<float> b(512); while (!done) e->render(b.data(), 256, 2); });
    for (int i = 0; i < 300; ++i) { auto* old = e->setGuest(0, 0, new FakeGuest(i % 3 * 100, true)); e->post(note(0, 40 + i % 40)); delete old; }
    delete e->setGuest(0, 0, nullptr);
    done = true; audio.join();
}

int main(int argc, char**) {
    if (argc > 1) {  // only what has threads, for the thread sanitizer
        clockFollowsPlayback(); inputIsMonitoredAndRecorded(); severalInputsAtOnce(); longFilesPlayFromStorage(); punchRecordsOnlyItsRange(); queueIsOrderedAcrossThreads();
        controlThreadRacesRender(); guestsComeAndGoWhilePlaying(); loadPacks(); controlThreadRacesRender();
        return gFailures != 0;
    }
    clockFollowsPlayback();
    tempoAndMeterFollowTheMap(); loopsCrossTempoChanges(); clipsPlayInPlaceAndSurviveEdits(); loopedAndOffsetClips();
    synthIsInTuneAndClean(); wavetablesMorph(); operatorsBendEachOther(); grainsHoldAMoment(); synthEnvelopesKeepTime(); synthFilterAndModulation(); synthPlaysOneNoteAtATime(); anyPatchStaysSane(); synthFollowsAutomationAndCostsLittle(); samplerZonesPlayAsSet();
    samplesPlayFromNotes(); drumsPlayAsSet(); wheelsBendEveryInstrument(); songMovesTheWheelsUntilThePlayerDoes(); modWheelAndExpression(); automationTakesOver(); busesSendsAndMasterEffects(); sidechainDucks(); anotherTrackSpeaks();
    inputIsMonitoredAndRecorded(); severalInputsAtOnce(); wavFilesRoundTrip(); longFilesPlayFromStorage(); clipsFade(); clipsFollowTheirLine(); punchRecordsOnlyItsRange(); recordsWhilePlaying(); timeCanFollowAnotherDevice(); sendsCanLeaveBeforeTheFader(); clicksAreChosen(); stemsAddUpToTheMix(); tracksWaitForSlowPlugIns(); nothingWaitsForThePlayer(); clickAndExportKeepTimeWithSlowPlugIns(); allElseMovesAlongWithSlowPlugIns(); pitchToolsAreSoon(); songsDecodeAndRefuseNonsense(); exportMatchesPlayback();
    guestsPlayInTime(); guestsAreEffectsToo(); guestsComeAndGoWhilePlaying();
    clickHasNoDrift();
    tempoChangeKeepsPosition();
    sequencedNotesStartOnTheirExactFrame();
    loopRepeatsAndEditsApplyLive();
    sequencedNotesEndAndSurviveDeletion(); soundingNotesFollowTheNewArrangement();
    countInClicksButHoldsNotes();
    everyInstrumentSounds();
    pitchedInstrumentsAreInTune();
    articulationsDiffer();
    noteOffAndPanicSilence();
    muteSoloAndPan();
    effectsSurviveExtremes();
    silenceStaysSilentThroughEveryEffect();
    delayRepeatsInTimeAndTailsDie();
    ampAliasingIsLow();
    denseLoadStaysBoundedWithoutAllocating();
    invalidInputIsIgnored();
    prepareDropsStaleNotesButKeepsTransport();
    queueIsOrderedAcrossThreads();
    capturesAreLoudnessMatchedAndDistort();
    capturesSleepOnSilenceAndUnload();
    impulsesKeepTheirGainAcrossSampleRates();
    unusableFilesAreRefused();
    bendsAndDivesLandInTune();
    vibratoSwingsAboveTheNote();
    legatoContinuesTheString();
    oneNotePerString();
    pinchSquealsMuteDeepensStrokesDiffer();
    sequencedSlideIsContinuous();
    malformedTechniquesAreRefused();
    limiterHoldsItsCeiling(); bandsAreTamedApart(); movementFollowsTheSong(); colourAndWidth(); limiterOwnsTheOutput();
    knobsAndSwitchesDoNotClick(); equalisersHitTheirMarks(); pitchToolsAreInTune(); loudnessFollowsTheStandard(); roomsAreAsRecorded(); equalisersListen(); spectraFreezeAndClean(); momentsRepeatOnTheBeat(); voicesSpeakAndSing(); dynamicsDoAsAsked(); coloursAddOvertonesWithoutFoldingBack(); roomsRingEvenlyAndDie(); delaysAndRotors(); spectrumShowsWhatIsPlayed();
    arpeggiatorStepsExactly();
    controlThreadRacesRender();

    // Everything about notes must hold for the recordings as well.
    damagedPacksAreRefused();
    loadPacks();
    everyKeyHasARecording(); repeatsUseDifferentTakes(); harderIsLouder(); electricPianoLoopsAndDiesAway(); heldNotesHold();
    std::printf("with recordings\n");
    wheelsBendEveryInstrument();
    exportMatchesPlayback(); sequencedNotesStartOnTheirExactFrame(); loopRepeatsAndEditsApplyLive(); sequencedNotesEndAndSurviveDeletion();
    everyInstrumentSounds(); pitchedInstrumentsAreInTune(); articulationsDiffer(); noteOffAndPanicSilence(); muteSoloAndPan();
    denseLoadStaysBoundedWithoutAllocating(); bendsAndDivesLandInTune(); vibratoSwingsAboveTheNote(); legatoContinuesTheString();
    oneNotePerString(); pinchSquealsMuteDeepensStrokesDiffer(); sequencedSlideIsContinuous(); controlThreadRacesRender();
    std::printf(gFailures ? "%d check(s) failed\n" : "all engine tests passed\n", gFailures);
    return gFailures != 0;
}
