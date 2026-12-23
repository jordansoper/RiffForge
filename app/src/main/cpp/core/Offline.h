#pragma once
#include <atomic>
#include <filesystem>

#include "EngineCore.h"

namespace riff {

// An engine with no audio device, for exporting faster than real time.
struct Offline {
    static constexpr int kRate = 48000;
    EngineCore core;
    std::atomic<float> progress{0.f};
    std::atomic<bool> cancelled{false};

    // Renders `seconds` of the song from `start` (quarter notes) as a stereo file. With `tail`, goes on until
    // the last notes and echoes have died away. Slow. Throws std::exception; also when cancelled.
    void render(const std::filesystem::path& file, double start, double seconds, bool tail, WavWriter::Format format);
};

}  // namespace riff
