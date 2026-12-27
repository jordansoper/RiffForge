#pragma once
#include <atomic>
#include <memory>
#include <vector>

#include "Sample.h"

namespace riff {

// Audio with its timing and tuning changed. Worked out ahead of playback, which then treats the result like any
// other sample. All times are in seconds: `out` from the start of the result, `in` from the start of the file.
struct FlexPlan {
    // The order is shared with model/Flex.kt.
    enum Mode { Slicing, Monophonic, Polyphonic, Speed, Pitch, ModeCount };
    struct Point { double out, in; };
    // A sung or played note. Pitches are MIDI numbers with fractions; `centre` is what was performed and `to` what is
    // wanted. Vibrato and drift scale the quick and slow movement around it: 1 leaves them alone and 0 removes them.
    struct Note { double start, end; float centre, to, vibrato, drift, gain, formant; };

    Mode mode = Polyphonic;
    double length = 0;
    float transpose = 0;     // semitones, of everything
    std::vector<Point> map;  // straight lines between at least two points, carrying on at both ends
    std::vector<Note> notes;

    // Reads what FlexPlan.encode in Kotlin writes. False if it makes no sense.
    static bool decode(const double* in, size_t size, FlexPlan& plan);
    double source(double out) const;
    double output(double in) const;
};

struct PitchFrame { float hz = 0, level = 0; };  // hz is 0 where nothing has a pitch
constexpr double kPitchHop = 0.01;               // frame k is centred on k * kPitchHop

// The pitch of one voice or instrument playing single notes, between 41 and 1400 Hz.
std::vector<PitchFrame> trackPitch(const Sample& s, int first, int count);
// Where notes and hits begin.
std::vector<double> findTransients(const Sample& s);

// Slow. Returns null if cancelled.
std::shared_ptr<const Sample> renderFlex(const Sample& s, const FlexPlan& plan, const std::atomic<bool>& cancelled);

}  // namespace riff
