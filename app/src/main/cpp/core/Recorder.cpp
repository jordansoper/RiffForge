#include "Recorder.h"

#include <algorithm>
#include <chrono>
#include <stdexcept>

namespace riff {
using namespace std::chrono_literals;

Recorder::~Recorder() {
    mStop = true;
    if (mThread.joinable()) mThread.join();
}

void Recorder::drain() {
    while (const size_t n = mCore.recorded().pop(mBlock.data(), mBlock.size()) / mInputs) {
        for (auto& p : mParts) {
            size_t at = 0;
            for (size_t i = 0; i < n; ++i) {
                mOne[at++] = mBlock[i * mInputs + static_cast<size_t>(p.left)];
                if (p.right >= 0) mOne[at++] = mBlock[i * mInputs + static_cast<size_t>(p.right)];
            }
            p.file->write(mOne.data(), static_cast<int>(n));
        }
    }
}

void Recorder::start(const std::vector<Take>& takes, int sampleRate) {
    if (!mParts.empty()) throw std::runtime_error("A recording is already running.");
    if (takes.empty()) throw std::runtime_error("There is nothing to record.");
    std::vector<int> inputs;  // each only once, however many tracks record it
    const auto place = [&](int input) {
        const auto at = std::find(inputs.begin(), inputs.end(), input);
        if (at != inputs.end()) return static_cast<int>(at - inputs.begin());
        inputs.push_back(input);
        return static_cast<int>(inputs.size()) - 1;
    };
    std::vector<Part> parts;
    for (const auto& t : takes) {
        if (t.input < 0 || t.input + t.pair >= EngineCore::kMaxInputs) throw std::runtime_error("There is no such input.");
        const int left = place(t.input), right = t.pair ? place(t.input + 1) : -1;
        parts.push_back({std::make_unique<WavWriter>(t.file, t.pair ? 2 : 1, sampleRate, WavWriter::Float32), left, right});
    }
    mParts = std::move(parts);
    mInputs = inputs.size();
    mBlock.assign(4096 * mInputs, 0.f);
    mOne.assign(4096 * 2, 0.f);
    mCore.capture(inputs);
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
    if (mParts.empty()) return 0;
    for (int i = 0; i < 100 && mCore.recording(); ++i) std::this_thread::sleep_for(5ms);  // no stream, no reply
    mStop = true;
    mThread.join();
    const auto parts = std::move(mParts);
    mParts.clear();
    const int64_t frames = parts[0].file->frames();
    for (const auto& p : parts) p.file->finish();
    if (!mError.empty()) throw std::runtime_error(mError);
    if (mCore.recorded().lost()) throw std::runtime_error("Storage was too slow, so part of the recording is missing.");
    return frames;
}

}  // namespace riff
