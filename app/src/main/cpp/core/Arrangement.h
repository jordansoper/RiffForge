#pragma once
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

// Recorded or imported audio. It plays at its own speed whatever the tempo.
struct Clip {
    double start, end;
    int64_t id;         // lets playback carry on through edits elsewhere
    int track;
    double offset;      // seconds into the sample
    float gain;
    std::shared_ptr<const Sample> sample;
};

// A sample a track's notes can play. Drum tracks use it only for exactly `note`, unpitched.
struct Zone { int track, note; std::shared_ptr<const Sample> sample; };

// Straight lines between points, held at both ends. Takes over from the matching control.
struct Lane {
    enum : int { Mix = -1, Volume = 0, Pan = 1 };
    struct Point { double at; float value; };
    int channel, fx, param;  // fx is Mix for volume and pan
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
    using Find = std::function<std::shared_ptr<const Sample>(int file)>;
    bool decodeSong(const double* in, size_t size, const Find& find);
    void tidy();  // drops what cannot be played and sorts the rest

    double seconds(double from, double to, double startBpm) const;  // from <= to
};

}  // namespace riff
