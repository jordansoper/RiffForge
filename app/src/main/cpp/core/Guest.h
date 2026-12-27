#pragma once
#include <array>
#include <cstdint>

#include "Types.h"

namespace riff {

// Something that happens to a plug-in from another maker while it plays. `key` is the note, or which knob.
// `value` is how hard, from 0 to 1, or for a bend how far, from -1 to 1.
struct GuestNote {
    enum Kind : int32_t { On, Off, Bend, Mod, Sustain, Knob, Hush };
    int32_t frame, kind, key;
    float value;
};

// What a track's plug-ins from others hear of its notes in a block, in order.
struct GuestNotes {
    static constexpr int kMost = 512;
    int count = 0;
    std::array<GuestNote, kMost> all;
    void add(int frame, GuestNote::Kind kind, int key, float value) noexcept { if (count < kMost) all[static_cast<size_t>(count++)] = {frame, kind, key, value}; }
};

struct GuestTime { double bpm = 120.0, beat = 0.0, bar = 0.0; int numerator = 4, denominator = 4; bool playing = false; };

// A plug-in from another maker, which runs elsewhere. Android has none. Everything but the destructor is called on the
// audio thread, and must not wait for long.
class Guest {
public:
    static constexpr int kSlots = 8;   // as many as there are kinds of FxType for them
    static constexpr int kKnobs = 16;  // that the song can move, each from 0 to 1. Below 0 it is left as it is
    static constexpr int kLatest = 7000;  // as many frames as the others can wait for it
    virtual ~Guest() = default;
    virtual void ask(const GuestTime& time, const GuestNotes* notes, const std::array<float, kKnobs>& knobs, const float* l, const float* r, int frames) noexcept = 0;
    // What came of that. False if nothing did, and then `l` and `r` are as they were.
    virtual bool answer(float* l, float* r, int frames) noexcept = 0;
    // It misses a block, so it cannot know which keys are still down.
    virtual void rest() noexcept = 0;
    virtual int latency() const noexcept = 0;  // any thread
    // Makes sound of its own, and is silent rather than let through what comes in when it cannot.
    virtual bool plays() const noexcept = 0;   // any thread
};

}  // namespace riff
