#pragma once
#include <array>
#include <cstdint>

namespace riff {

constexpr int kMaxTracks = 64;
constexpr int kBuses = 16;
// Mixer channels: the tracks, then the buses, then the stereo output.
constexpr int kFirstBus = kMaxTracks, kMasterChannel = kFirstBus + kBuses, kChannels = kMasterChannel + 1;
constexpr int kVoicesPerTrack = 16;
constexpr int kWheels = 4;  // pitch bend, mod wheel, expression, pressure; see Lane
constexpr int kMaxBlock = 256;  // internal processing block, callbacks are split to fit

// Ordinals are shared with Kotlin (model/Project.kt). Append only.
enum class Instrument : uint8_t {
    Guitar, Bass, Drums, Piano, ElectricPiano, Lead, Pad, Sampler, Audio, Bus, Master,
    NylonGuitar, UprightBass, UprightPiano, PipeOrgan, Harp, Marimba, Glockenspiel, Strings, Pizzicato, Violin,
    Trumpet, Trombone, FrenchHorn, Tuba, Flute, Clarinet, Oboe, Bassoon, JazzKit, DrumMachine,
    SynthBass, Pluck, DrawbarOrgan, ExternalMidi, Synth, StudioKit,
    SteelGuitar, Ukulele, Banjo, Cello, Erhu, SopranoSax, AltoSax, TenorSax, BaritoneSax, Recorder, Harmonica, Accordion, ChoirAah, ChoirOoh,
    Harpsichord, DanTranh, Kalimba, SteelDrum, Handpan,
    Plugin,  // one from another maker, among the track's effects, plays the notes
    Count
};
constexpr bool isBass(Instrument i) { return i == Instrument::Bass || i == Instrument::UprightBass; }
constexpr bool isStringed(Instrument i) { return i == Instrument::Guitar || i == Instrument::NylonGuitar || i == Instrument::SteelGuitar || isBass(i); }
constexpr bool isKit(Instrument i) { return i == Instrument::Drums || i == Instrument::JazzKit || i == Instrument::DrumMachine || i == Instrument::StudioKit; }
constexpr bool isPiano(Instrument i) { return i == Instrument::Piano || i == Instrument::UprightPiano; }
// Sounds only for as long as a bow, breath or key keeps it going.
constexpr bool isHeld(Instrument i) { return i == Instrument::Strings || i == Instrument::Violin || (i >= Instrument::Trumpet && i <= Instrument::Bassoon) || (i >= Instrument::Cello && i <= Instrument::ChoirOoh) || i == Instrument::PipeOrgan || i == Instrument::DrawbarOrgan; }
constexpr bool hasVoices(Instrument i) { return i < Instrument::Sampler || (i > Instrument::Master && i < Instrument::ExternalMidi) || (i >= Instrument::Synth && i < Instrument::Plugin); }
// Made by a patch: oscillators, or the player's own samples.
constexpr bool isPatched(Instrument i) { return i == Instrument::Synth || i == Instrument::Sampler; }
enum class Articulation : uint8_t { Open, PalmMute, Harmonic, Dead, Pinch, Legato, Slide, Tap, Scrape, Count };

constexpr uint8_t kAnyString = 255;

// How a guitar or bass note is played, beyond how it is struck. Kotlin (model/Performance.kt)
// turns bends, slides, dives and so on into one pitch curve, so the engine needs only this.
struct Technique {
    static constexpr int kMaxPoints = 12;
    enum Stroke : uint8_t { Neutral, Down, Up };

    float muteDepth = 0.5f;             // palm mute: 0 barely touching, 1 choked
    uint8_t stroke = Neutral;
    uint8_t string = kAnyString;        // a string sounds one note at a time
    uint8_t points = 0;                 // curve: straight lines between (seconds, semitones)
    float vibratoDepth = 0.f, vibratoHz = 0.f;  // semitones above the note, as fingers push it
    std::array<float, kMaxPoints> time{}, pitch{};

    bool moves() const { return points > 0 || vibratoDepth > 0.f; }

    // Reads the flat layout Kotlin sends: mute, stroke, string (-1 any), vibrato depth, vibrato
    // Hz, point count, then time/pitch pairs. Returns the floats used, or 0 if malformed.
    static size_t decode(const float* in, size_t available, Technique& out);
};

// Discrete, ordered events. Continuous parameters use atomics in EngineCore
// instead, so dragging a slider can never crowd out a note-off.
struct Event {
    enum class Type : uint8_t { NoteOn, NoteOff, Play, Stop, Seek, AllNotesOff, Record };
    Type type = Type::NoteOn;
    uint8_t track = 0;
    uint8_t note = 0;
    Articulation articulation = Articulation::Open;
    float velocity = 0.f;
    double position = 0.0;  // Play, Seek: quarter notes from the start
    double countIn = 0.0;   // Play: quarter notes of click before `position`
    bool record = false;    // Play: capture audio input until Stop
    double recordFrom = -1.0, recordTo = 1e18;  // or from and to these beats; before 0 is from `position`
    // Record: does that without touching playback, or if capture is on its way changes only where it ends.
    Technique technique{};
};

}  // namespace riff
