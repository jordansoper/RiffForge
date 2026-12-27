#include "AudioEngine.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>

#include "../../app/src/main/cpp/core/Denormals.h"

namespace riff {
namespace {
double nanoseconds() { return std::chrono::duration<double, std::nano>(std::chrono::steady_clock::now().time_since_epoch()).count(); }
double milliseconds(ma_uint32 frames, ma_uint32 periods, ma_uint32 rate) { return rate ? 1000.0 * frames * periods / rate : -1.0; }
}  // namespace

AudioEngine& AudioEngine::instance() {
    static auto* engine = new AudioEngine;  // process-lifetime, so that late callbacks have a valid target
    return *engine;
}

bool AudioEngine::contextLocked() {
    if (mHasContext) return true;
    auto config = ma_context_config_init();
    config.threadPriority = ma_thread_priority_realtime;
    config.pulse.pApplicationName = "RiffForge";
    config.jack.pClientName = "RiffForge";
    return mHasContext = ma_context_init(nullptr, 0, &config, &mContext) == MA_SUCCESS;
}

std::vector<std::string> AudioEngine::devices(bool input) {
    std::lock_guard lock(mStreamLock);
    std::vector<std::string> names;
    ma_device_info *out = nullptr, *in = nullptr;
    ma_uint32 outs = 0, ins = 0;
    if (!contextLocked() || ma_context_get_devices(&mContext, &out, &outs, &in, &ins) != MA_SUCCESS) return names;
    for (ma_uint32 i = 0; i < (input ? ins : outs); ++i) names.emplace_back((input ? in : out)[i].name);
    return names;
}

bool AudioEngine::find(const std::string& name, bool input, ma_device_id& id) {
    ma_device_info *out = nullptr, *in = nullptr;
    ma_uint32 outs = 0, ins = 0;
    if (name.empty() || ma_context_get_devices(&mContext, &out, &outs, &in, &ins) != MA_SUCCESS) return false;
    for (ma_uint32 i = 0; i < (input ? ins : outs); ++i)
        if (name == (input ? in : out)[i].name) { id = (input ? in : out)[i].id; return true; }
    return false;  // unplugged: the usual one is used until it is back
}

int AudioEngine::inputs() {
    std::lock_guard lock(mStreamLock);
    if (mInput) return mInputs;
    ma_device_id id{};
    ma_device_info info{};
    if (!contextLocked()) return 1;
    const bool chosen = find(mInputName, true, id);
    if (ma_context_get_device_info(&mContext, ma_device_type_capture, chosen ? &id : nullptr, &info) != MA_SUCCESS) return 1;
    ma_uint32 most = 0;
    for (ma_uint32 i = 0; i < info.nativeDataFormatCount; ++i) most = std::max(most, info.nativeDataFormats[i].channels);
    // Some systems say "any", which means that they will mix.
    return most == 0 || most > EngineCore::kMaxInputs ? 2 : static_cast<int>(most);
}

const char* AudioEngine::system() {
    std::lock_guard lock(mStreamLock);
    return contextLocked() ? ma_get_backend_name(mContext.backend) : "None";
}

void AudioEngine::choose(const std::string& output, const std::string& input, int frames) {
    std::lock_guard lock(mStreamLock);
    const int size = frames > 0 ? std::clamp(frames, 32, 4096) : kUsualFrames;
    if (output == mOutputName && input == mInputName && size == mFrames) return;
    mOutputName = output;
    mInputName = input;
    mFrames = size;
    if (mDevice) { closeLocked(); openLocked(); }
}

bool AudioEngine::openLocked() {
    if (!contextLocked()) return false;
    ma_device_id out{}, in{};
    const bool chosenOut = find(mOutputName, false, out), chosenIn = find(mInputName, true, in);
    const auto attempt = [&](bool input, ma_uint32 inputs) {
        auto config = ma_device_config_init(input ? ma_device_type_duplex : ma_device_type_playback);
        config.sampleRate = static_cast<ma_uint32>(kSampleRate);
        config.periodSizeInFrames = static_cast<ma_uint32>(mFrames);
        config.performanceProfile = ma_performance_profile_low_latency;
        config.playback.pDeviceID = chosenOut ? &out : nullptr;
        config.playback.format = ma_format_f32;
        config.playback.channels = 2;
        config.capture.pDeviceID = chosenIn ? &in : nullptr;
        config.capture.format = ma_format_f32;
        config.capture.channels = inputs;  // 0 is as many as there are
        config.noClip = MA_TRUE;  // the master has a limiter of its own
        config.dataCallback = onData;
        config.notificationCallback = onNotice;
        config.pUserData = this;
        config.wasapi.usage = ma_wasapi_usage_pro_audio;
        config.pulse.pStreamNamePlayback = "RiffForge";
        config.pulse.pStreamNameCapture = "RiffForge input";
        auto device = std::make_unique<ma_device>();
        if (ma_device_init(&mContext, &config, device.get()) != MA_SUCCESS) return false;
        if (input && device->capture.channels > EngineCore::kMaxInputs) { ma_device_uninit(device.get()); return false; }
        mDevice = std::move(device);
        mInput = input;
        mInputs = input ? static_cast<int>(mDevice->capture.channels) : 1;
        return true;
    };
    // Without a microphone, or permission to use it, there is still something to hear.
    if (!(mWantInput && (attempt(true, 0) || attempt(true, 2) || attempt(true, 1))) && !attempt(false, 1)) {
        // There may be another audio system by the next time this is tried.
        ma_context_uninit(&mContext);
        mHasContext = false;
        return false;
    }
    {
        std::lock_guard producer(mProducerLock);  // prepare() drains the queue
        mCore.prepare(kSampleRate);
    }
    mRendered = 0;
    mBegan = 0.0;
    mLost = false;
    mClosing = false;
    if (ma_device_start(mDevice.get()) != MA_SUCCESS) { closeLocked(); return false; }
    return true;
}

void AudioEngine::closeLocked() {
    if (!mDevice) return;
    mClosing = true;
    ma_device_uninit(mDevice.get());  // returns once the callback can no longer run
    mDevice.reset();
    mInput = false;
}

bool AudioEngine::setInput(bool on, int) {
    std::lock_guard lock(mStreamLock);
    if (on != mWantInput || (on && !mInput)) {
        mWantInput = on;
        closeLocked();
        if (mWantRunning) openLocked();
    }
    return mInput;
}

bool AudioEngine::start() {
    std::lock_guard lock(mStreamLock);
    mWantRunning = true;
    return mDevice ? true : openLocked();
}

void AudioEngine::stop() {
    std::lock_guard lock(mStreamLock);
    mWantRunning = false;
    closeLocked();
}

bool AudioEngine::post(const Event& e) {
    if (e.type == Event::Type::Play || e.type == Event::Type::Seek) mStreamer.settle(e.position);
    std::lock_guard lock(mProducerLock);
    return mCore.post(e);
}

void AudioEngine::setArrangement(Arrangement next) {
    std::lock_guard lock(mProducerLock);
    mStreamer.follow(next);
    mCore.setArrangement(std::move(next));
}

void AudioEngine::loadNeural(int track, NeuralUnit::Kind kind, const std::filesystem::path& path) {
    auto unit = path.empty() ? std::make_unique<NeuralUnit>()
                             : kind == NeuralUnit::Capture ? NeuralUnit::loadCapture(path, kSampleRate) : NeuralUnit::loadImpulse(path, kSampleRate);
    std::lock_guard lock(mProducerLock);
    mCore.setNeural(track, kind, std::move(unit));
}

// Audio thread.
void AudioEngine::onData(ma_device* device, void* out, const void* in, ma_uint32 frames) {
    auto& me = *static_cast<AudioEngine*>(device->pUserData);
    flushDenormals();
    const double now = nanoseconds(), frame = 1e9 / kSampleRate;
    // The callbacks come in fits and starts, so follow their average.
    const double began = now - static_cast<double>(me.mRendered) * frame, known = me.mBegan.load(std::memory_order_relaxed);
    const bool lost = me.mRendered == 0 || std::fabs(began - known) > 50e6;
    if (lost && me.mRendered > 0) me.mLate.fetch_add(1, std::memory_order_relaxed);
    me.mBegan.store(lost ? began : known + 0.02 * (began - known), std::memory_order_relaxed);
    me.mCore.render(static_cast<float*>(out), static_cast<int32_t>(frames), 2, static_cast<const float*>(in), me.mInputs);
    me.mRendered += frames;
    const float load = static_cast<float>((nanoseconds() - now) / (frame * std::max(frames, 1u)));
    if (load > 1.f) me.mLate.fetch_add(1, std::memory_order_relaxed);
    me.mLoad.store(std::max(load, me.mLoad.load(std::memory_order_relaxed) * 0.995f), std::memory_order_relaxed);  // peak with a slow fall
}

// On a thread of miniaudio's. Unplugging a device ends in "stopped"; stats() then opens another.
void AudioEngine::onNotice(const ma_device_notification* n) {
    auto& me = *static_cast<AudioEngine*>(n->pDevice->pUserData);
    if (n->type == ma_device_notification_type_stopped && !me.mClosing) me.mLost = true;
}

bool AudioEngine::clock(EngineCore::Clock& out, int64_t& heardAt) {
    std::lock_guard lock(mStreamLock);
    const double began = mBegan.load(std::memory_order_relaxed);
    if (!mDevice || began == 0.0) return false;  // nothing has been rendered yet
    out = mCore.clock();
    const auto& p = mDevice->playback;
    const double delay = 1e6 * milliseconds(p.internalPeriodSizeInFrames, p.internalPeriods, p.internalSampleRate);
    heardAt = static_cast<int64_t>(began + static_cast<double>(out.frame) * 1e9 / kSampleRate + delay);
    return true;
}

StreamStats AudioEngine::stats() {
    std::lock_guard lock(mStreamLock);
    {
        std::lock_guard producer(mProducerLock);
        mCore.reclaim();
    }
    if (mLost.exchange(false)) closeLocked();
    if (mWantRunning && !mDevice) openLocked();
    StreamStats s;
    if (!mDevice) return s;
    const auto& p = mDevice->playback;
    s.sampleRate = static_cast<int32_t>(kSampleRate);
    s.framesPerBurst = static_cast<int32_t>(p.internalPeriodSizeInFrames);
    s.bufferFrames = static_cast<int32_t>(p.internalPeriodSizeInFrames * p.internalPeriods);
    s.xRuns = mLate.load(std::memory_order_relaxed);
    s.lowLatency = true;
    s.load = mLoad.load(std::memory_order_relaxed);
    s.starved = mCore.starved();
    s.input = mInput;
    s.inputs = mInput ? mInputs : 0;
    s.latencyMs = milliseconds(p.internalPeriodSizeInFrames, p.internalPeriods, p.internalSampleRate);
    if (mInput) {
        const auto& c = mDevice->capture;
        s.inputLatencyMs = milliseconds(c.internalPeriodSizeInFrames, c.internalPeriods, c.internalSampleRate);
    }
    return s;
}

}  // namespace riff
