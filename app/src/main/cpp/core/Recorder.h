#pragma once
#include <atomic>
#include <filesystem>
#include <memory>
#include <string>
#include <thread>

#include "EngineCore.h"

namespace riff {

// Writes what the engine captures to disk from a thread of its own. Control threads only,
// one call at a time.
class Recorder {
public:
    explicit Recorder(EngineCore& core) : mCore(core) {}
    ~Recorder();

    // Call before the Play event that starts the take. Throws std::exception.
    void start(const std::filesystem::path& file, int sampleRate);
    // Call after the Stop event. Returns the frames written. Throws if any audio was lost.
    int64_t finish();

private:
    void drain();
    EngineCore& mCore;
    std::unique_ptr<WavWriter> mFile;
    std::thread mThread;
    std::atomic<bool> mStop{false};
    std::string mError;  // written by the thread, read after it ends
};

}  // namespace riff
