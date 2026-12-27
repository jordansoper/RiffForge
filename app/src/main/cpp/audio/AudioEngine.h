#pragma once
#include <oboe/Oboe.h>
#include <oboe/OboeExtensions.h>

#include <atomic>
#include <memory>
#include <mutex>
#include <filesystem>
#include <vector>

#include "../core/EngineCore.h"
#include "../core/Recorder.h"
#include "../core/Streamer.h"

namespace riff {

struct StreamStats {
    int32_t sampleRate = 0, framesPerBurst = 0, bufferFrames = 0, xRuns = 0;
    bool exclusive = false, lowLatency = false, mmap = false;
    bool input = false;
    double latencyMs = -1.0, inputLatencyMs = -1.0;
    double load = 0.0;  // share of each callback spent rendering
    int starved = 0;    // see EngineCore
    int inputs = 0;
};

// Owns the Oboe stream. The mutexes below are only ever taken by control threads;
// onAudioReady touches neither.
class AudioEngine : public oboe::AudioStreamDataCallback,
                    public oboe::AudioStreamErrorCallback,
                    public std::enable_shared_from_this<AudioEngine> {
public:
    static AudioEngine& instance();

    bool start();
    void stop();
    bool post(const Event& e);
    void setArrangement(Arrangement next);
    // Opens or closes the microphone or interface. Restarts the stream, so there is a short gap.
    // `channels` is how many inputs to open; if that fails there is one. Not changed while recording.
    // Needs the RECORD_AUDIO permission. Returns whether input is available.
    bool setInput(bool on, int channels);
    Recorder& recorder() { return mRecorder; }
    // Loads a capture or impulse response; an empty path unloads. Slow: call from a worker.
    // Throws std::exception if the file cannot be used.
    void loadNeural(int channel, NeuralUnit::Kind kind, const std::filesystem::path& path);
    EngineCore& core() { return mCore; }
    StreamStats stats();
    // Fills in the song position and when it is heard, in nanoseconds of CLOCK_MONOTONIC. False while no stream runs.
    bool clock(EngineCore::Clock& out, int64_t& heardAt);

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* data, int32_t frames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    // Captures are trained at 48 kHz, which is also the native rate of current phones.
    static constexpr double kSampleRate = 48000.0;

    bool openLocked();
    void closeLocked();
    void closeInputLocked();
    const float* readInput(int32_t frames) noexcept;

    EngineCore mCore;
    Recorder mRecorder{mCore};
    Streamer mStreamer{mCore};
    std::mutex mStreamLock;    // stream lifecycle
    std::mutex mProducerLock;  // keeps events and sequences single-producer
    std::shared_ptr<oboe::AudioStream> mStream;
    std::unique_ptr<oboe::LatencyTuner> mTuner;
    std::shared_ptr<oboe::AudioStream> mInput;  // changes only while the output is closed
    std::vector<float> mInputBlock;
    int mInputSettle = 0, mWantChannels = 1, mInputs = 1;
    std::atomic<bool> mInputFailed{false};
    bool mWantInput = false;
    bool mWantRunning = false;
    std::atomic<float> mLoad{0.f};
    std::atomic<double> mRate{kSampleRate};
};

}  // namespace riff
