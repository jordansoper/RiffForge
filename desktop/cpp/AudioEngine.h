#pragma once
#include <atomic>
#include <filesystem>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "../../app/src/main/cpp/core/EngineCore.h"
#include "../../app/src/main/cpp/core/Recorder.h"
#include "../../app/src/main/cpp/core/Streamer.h"
#include "third_party/miniaudio.h"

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

// Plays the engine through WASAPI, Core Audio, PulseAudio, JACK or ALSA. The Android app has a class of the same
// name and shape on Oboe. The mutexes are only ever taken by control threads, never by the audio callback.
class AudioEngine {
public:
    static AudioEngine& instance();

    bool start();
    void stop();
    bool post(const Event& e);
    void setArrangement(Arrangement next);
    // Opens or closes the input, with all the channels it has whatever `channels` says. Restarts the stream, so there is a short gap. Returns whether input is available.
    bool setInput(bool on, int channels);
    Recorder& recorder() { return mRecorder; }
    // Loads a capture or impulse response; an empty path unloads. Slow. Throws std::exception.
    void loadNeural(int channel, NeuralUnit::Kind kind, const std::filesystem::path& path);
    EngineCore& core() { return mCore; }
    StreamStats stats();
    // Fills in the song position and when it is heard, in nanoseconds of steady_clock. False while no stream runs.
    bool clock(EngineCore::Clock& out, int64_t& heardAt);

    // --- Only here: a desktop has devices to choose from ---
    std::vector<std::string> devices(bool input);
    // How many inputs the chosen device has.
    int inputs();
    // By name; an empty one is whatever the system uses. `frames` is the size of each buffer, 0 for the usual.
    void choose(const std::string& output, const std::string& input, int frames);
    const char* system();

private:
    static constexpr double kSampleRate = 48000.0;  // captures are trained at this
    static constexpr int kUsualFrames = 256;

    static void onData(ma_device* device, void* out, const void* in, ma_uint32 frames);
    static void onNotice(const ma_device_notification* n);
    bool openLocked();
    void closeLocked();
    bool contextLocked();
    bool find(const std::string& name, bool input, ma_device_id& id);

    EngineCore mCore;
    Recorder mRecorder{mCore};
    Streamer mStreamer{mCore};
    std::mutex mStreamLock;    // stream lifecycle
    std::mutex mProducerLock;  // keeps events and sequences single-producer
    ma_context mContext{};
    bool mHasContext = false;
    std::unique_ptr<ma_device> mDevice;
    bool mInput = false;       // whether the open device has one
    int mInputs = 1;
    bool mWantInput = false, mWantRunning = false;
    std::string mOutputName, mInputName;
    int mFrames = kUsualFrames;
    std::atomic<bool> mClosing{false}, mLost{false};
    std::atomic<float> mLoad{0.f};
    std::atomic<int> mLate{0};
    // Frames rendered since the stream opened, and the moment, in nanoseconds, the first of them would have been
    // rendered had the callbacks come at a perfectly even pace.
    int64_t mRendered = 0;
    std::atomic<double> mBegan{0.0};
};

}  // namespace riff
