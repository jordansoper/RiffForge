#pragma once
#include <atomic>
#include <filesystem>
#include <memory>
#include <string>
#include <thread>
#include <vector>

#include "EngineCore.h"

namespace riff {

// Writes what the engine captures to disk from a thread of its own. Control threads only,
// one call at a time.
class Recorder {
public:
    explicit Recorder(EngineCore& core) : mCore(core) {}
    ~Recorder();

    // One input, or the pair from it on, and the file it goes to.
    struct Take { std::filesystem::path file; int input = 0; bool pair = false; };
    // Call before the Play event that starts the takes. Throws std::exception.
    void start(const std::vector<Take>& takes, int sampleRate);
    // Call after the Stop event. Returns the frames written to each. Throws if any audio was lost.
    int64_t finish();

private:
    struct Part { std::unique_ptr<WavWriter> file; int left, right; };  // places in each frame; right is -1 in mono
    void drain();
    EngineCore& mCore;
    std::vector<Part> mParts;
    size_t mInputs = 1;  // in each frame
    std::vector<float> mBlock, mOne;
    std::thread mThread;
    std::atomic<bool> mStop{false};
    std::string mError;  // written by the thread, read after it ends
};

}  // namespace riff
