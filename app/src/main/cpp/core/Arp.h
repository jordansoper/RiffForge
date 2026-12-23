#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>

#include "Types.h"

namespace riff {

// How an arpeggiator plays held keys. The same rules turn written chords into notes in Kotlin
// (model/Arpeggiator.kt), so what is heard live is what a recording of the keys plays back.
struct ArpSetting {
    enum Order : uint8_t { Up, Down, UpDown, Random, AsPlayed, Chord, OrderCount };
    static constexpr std::array<double, 7> kSteps = {1.0, 2.0 / 3, 0.5, 1.0 / 3, 0.25, 1.0 / 6, 0.125};

    bool on = false;
    Order order = Up;
    int octaves = 1;
    double step = 0.25, gate = 0.8, swing = 0.5;

    // Bits: 0 on, 1-3 order, 4-6 step, 7-8 octaves - 1, 9-15 gate %, 16-22 swing %.
    static ArpSetting decode(uint32_t v) {
        ArpSetting a;
        a.on = v & 1;
        a.order = static_cast<Order>(std::min<uint32_t>((v >> 1) & 7, OrderCount - 1));
        a.step = kSteps[std::min<size_t>((v >> 4) & 7, kSteps.size() - 1)];
        a.octaves = 1 + static_cast<int>((v >> 7) & 3);
        a.gate = std::clamp(static_cast<double>((v >> 9) & 127), 5.0, 100.0) * 0.01;
        a.swing = std::clamp(static_cast<double>((v >> 16) & 127), 50.0, 75.0) * 0.01;
        return a;
    }

    // Steps are counted from the start of the song. Every other one is late by the swing.
    double at(int64_t k) const { return static_cast<double>(k) * step + ((k & 1) ? step * (2.0 * swing - 1.0) : 0.0); }
    // The first step at or after `beat`.
    int64_t next(double beat) const {
        auto k = static_cast<int64_t>(std::floor(beat / step)) - 1;
        while (at(k) < beat - 1e-9) ++k;
        return k;
    }
    // Which of `n` notes, counted through the octaves, is played `i` steps after the keys went down, on step `k` of the song.
    int pick(int n, int64_t i, int64_t k) const {
        if (n <= 1) return 0;
        const auto m = static_cast<int>(i % n);
        switch (order) {
            case Down: return n - 1 - m;
            case UpDown: { const auto j = static_cast<int>(i % (2 * n - 2)); return j < n ? j : 2 * n - 2 - j; }
            case Random: {
                uint32_t h = static_cast<uint32_t>(k) * 0x9E3779B1u;
                h ^= h >> 15; h *= 0x85EBCA77u; h ^= h >> 13;
                return static_cast<int>(h % static_cast<uint32_t>(n));
            }
            default: return m;
        }
    }
};

}  // namespace riff
