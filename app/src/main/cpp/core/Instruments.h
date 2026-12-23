#pragma once
#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <vector>

#include "Types.h"

namespace riff {

// One recorded note, hit or noise. Kept as 16-bit: a loaded kit is tens of megabytes.
struct Recording {
    std::vector<int16_t> pcm;  // interleaved, with silence past the end for the interpolator
    int channels = 1;
    int64_t frames = 0, loopStart = 0, loopEnd = 0;  // loopEnd 0: plays once
    double rate = 44100.0;
    float gain = 0.f;     // 16-bit value to level at full velocity
    float settled = 0.f;  // loudness just after the attack, where a slurred note joins

    static constexpr double kSettled = 0.05;  // seconds
};

// The recordings of one instrument, laid out by note, velocity and take. Built by
// tools/build_instruments.py, which documents the format. Immutable once loaded.
class InstrumentPack {
public:
    enum Kind : uint8_t { Note, Dead, Scrape, KindCount };
    struct Pick {
        const Recording* recording = nullptr;
        float pitch = 0.f;  // the MIDI note it sounds at its own speed
    };

    // Decodes on several threads. Throws std::exception.
    static std::unique_ptr<const InstrumentPack> load(const uint8_t* data, size_t size, Instrument type);

    // Consecutive takes sound different, so repeated notes do not turn into a machine gun.
    Pick pick(Kind kind, int note, float velocity, unsigned take) const noexcept;

    // Loaded packs live as long as the process, so audio threads may use them without care.
    static const InstrumentPack* get(Instrument type) noexcept { return sLoaded[static_cast<size_t>(type)].load(std::memory_order_acquire); }
    static void publish(Instrument type, std::unique_ptr<const InstrumentPack> pack) noexcept;

private:
    struct Entry { uint8_t root, top; float pitch; int recording; };
    struct Range { int first = 0, count = 0; uint8_t top = 0; };  // of mEntries
    static constexpr int kLayers = 5;

    std::vector<Recording> mRecordings;
    std::array<std::vector<Entry>, KindCount> mEntries;
    std::array<std::array<std::array<Range, kLayers>, 128>, KindCount> mLayers{};

    static inline std::array<std::atomic<const InstrumentPack*>, static_cast<size_t>(Instrument::Count)> sLoaded{};
};

}  // namespace riff
