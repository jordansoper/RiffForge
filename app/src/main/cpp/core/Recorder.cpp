#include "Recorder.h"

#include <array>
#include <chrono>
#include <stdexcept>

namespace riff {
using namespace std::chrono_literals;

Recorder::~Recorder() {
    mStop = true;
    if (mThread.joinable()) mThread.join();
}

void Recorder::drain() {
    std::array<float, 4096> block;
    while (const size_t n = mCore.recorded().pop(block.data(), block.size())) mFile->write(block.data(), static_cast<int>(n));
}

void Recorder::start(const std::filesystem::path& file, int sampleRate) {
    if (mFile) throw std::runtime_error("A recording is already running.");
    mFile = std::make_unique<WavWriter>(file, 1, sampleRate, WavWriter::Float32);
    mCore.recorded().clear();
    mError.clear();
    mStop = false;
    mThread = std::thread([this] {
        try {
            while (!mStop) { drain(); std::this_thread::sleep_for(10ms); }
            drain();
        } catch (const std::exception& e) { mError = e.what(); }
    });
}

int64_t Recorder::finish() {
    if (!mFile) return 0;
    for (int i = 0; i < 100 && mCore.recording(); ++i) std::this_thread::sleep_for(5ms);  // no stream, no reply
    mStop = true;
    mThread.join();
    const auto file = std::move(mFile);
    const int64_t frames = file->frames();
    file->finish();
    if (!mError.empty()) throw std::runtime_error(mError);
    if (mCore.recorded().lost()) throw std::runtime_error("Storage was too slow, so part of the recording is missing.");
    return frames;
}

}  // namespace riff
