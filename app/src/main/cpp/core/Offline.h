#pragma once
#include <atomic>
#include <filesystem>
#include <vector>

#include "Streamer.h"

namespace riff {

// An engine with no audio device, for exporting faster than real time.
struct Offline {
    static constexpr int kRate = 48000;
    EngineCore core;
    Streamer streamer{core};
    void setArrangement(Arrangement next) { streamer.follow(next, false); core.setArrangement(std::move(next)); }
    std::atomic<float> progress{0.f};
    std::atomic<bool> cancelled{false};

    // One channel by itself, after its plug-ins and fader.
    struct Stem { int channel; std::filesystem::path file; float peak = 0.f; };

    // Renders `seconds` of the song from `start` (quarter notes) as a stereo file. With `tail`, goes on until
    // the last notes and echoes have died away. Given `stems`, writes those as well, all in step and equally long,
    // and fills in their peaks. An empty `file` leaves out the mix. Slow. Throws std::exception; also when cancelled.
    void render(const std::filesystem::path& file, double start, double seconds, bool tail, WavWriter::Format format, std::vector<Stem>* stems = nullptr);
};

}  // namespace riff
