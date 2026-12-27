#pragma once
#include <algorithm>
#include <cmath>
#include <functional>
#include <memory>
#include <vector>

#include "Sample.h"
#include "Types.h"

namespace riff {

// All positions are quarter notes from the start of the song.
struct SeqNote {
    double start = 0, end = 0;
    uint8_t track = 0, note = 0;
    Articulation articulation = Articulation::Open;
    float velocity = 0;
    Technique technique{};
};
struct TempoChange { double at, bpm; };
struct MeterChange { double at; int num, den; };

// A clip getting louder or quieter, in seconds from where the clip starts. It may reach outside the clip,
// which can be one part of what fades. No length means no fade.
struct Fade {
    double at = 0, length = 0;
    float power = 1.f;  // 1 is a straight line; 0.5 keeps the loudness even across a crossfade
    double end() const { return at + length; }
    float rise(double t) const { return length > 0 ? shaped((t - at) / length) : 1.f; }
    float fall(double t) const { return length > 0 ? shaped((end() - t) / length) : 1.f; }
private:
    float shaped(double x) const { return std::pow(static_cast<float>(std::clamp(x, 0.0, 1.0)), power); }
};

// How much louder or softer a clip is made there: straight lines in dB between points, held at both ends.
// Times are in seconds from where the clip starts.
struct Level {
    double at;
    float db;
    static constexpr float kSilent = -60.f;  // and below
    static float gain(const std::vector<Level>& all, double t);
};

// Recorded or imported audio. It plays at its own speed whatever the tempo.
struct Clip {
    double start, end;
    int64_t id;         // lets playback carry on through edits elsewhere
    int track;
    double offset;      // seconds into the sample
    float gain;
    std::shared_ptr<const Sample> sample;
    Fade in{}, out{};
    std::vector<Level> levels{};  // empty: as it is
};

// A sample a track's notes can play. Drum tracks use it only for exactly `note`, unpitched and whole. The sampler
// plays it at its own pitch on `note`, for keys and velocities within the limits.
struct Zone {
    int track, note;
    std::shared_ptr<const Sample> sample;
    int low = -1, high = -1;  // -1: up to halfway to the next zone's note
    float softest = 0.f, hardest = 1.f;
    float gain = 1.f, pan = 0.f, tune = 0.f;  // tune in semitones
    double start = 0, end = 0;                // seconds; an end of 0 is the sample's own
    bool loop = false, reverse = false;
    double loopStart = 0, loopEnd = 0, fade = 0;
    bool plays(int key, float velocity) const { return key >= low && key <= high && velocity >= softest && velocity <= hardest; }
};

// Straight lines between points, held at both ends. Takes over from the matching control.
struct Lane {
    // Performance controls are what a keyboard's wheels send: Bend in semitones, Mod, Expression and Pressure 0 to 1.
    enum : int { Synth = -3, Mix = -1, Volume = 0, Pan = 1, Performance = -2, Bend = 0, Mod = 1, Expression = 2, Pressure = 3 };
    struct Point { double at; float value; };
    int channel, fx, param;  // fx is Mix for volume and pan, Performance, or Synth for a SynthParam
    std::vector<Point> points;
    float value(double at) const;
};

// Everything the transport plays, handed to the audio thread as one piece and never changed after.
struct Arrangement {
    std::vector<SeqNote> notes;
    std::vector<TempoChange> tempos;  // after the project's starting tempo
    std::vector<MeterChange> meters;
    std::vector<Clip> clips;
    std::vector<Zone> zones;
    std::vector<Lane> lanes;

    // Reads everything but the notes from the flat list Kotlin sends (EngineLink.kt):
    // for tempos, meters, clips, zones and lanes in turn, a count and then that many records.
    // Returns false if it is malformed; whatever came before the fault is kept.
    using Find = std::function<std::shared_ptr<const Sample>(int file, bool notes)>;
    bool decodeSong(const double* in, size_t size, const Find& find);
    void tidy();  // drops what cannot be played and sorts the rest

    double seconds(double from, double to, double startBpm) const;  // from <= to
};

}  // namespace riff
