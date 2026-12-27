#include "AudioEngine.h"

#include <ctime>

#include <android/log.h>

#include <algorithm>
#include <chrono>

#include "../core/Denormals.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "RiffForge", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "RiffForge", __VA_ARGS__)

namespace riff {
namespace {
std::shared_ptr<oboe::AudioStream> openInput(int rate, int channels) {
    oboe::AudioStreamBuilder builder;
    std::shared_ptr<oboe::AudioStream> stream;
    const auto result = builder.setDirection(oboe::Direction::Input)
        ->setAudioApi(oboe::AudioApi::AAudio)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)  // falls back to Shared by itself
        ->setInputPreset(oboe::InputPreset::VoicePerformance)  // the preset meant for live monitoring
        ->setFormat(oboe::AudioFormat::Float)->setFormatConversionAllowed(true)
        ->setChannelCount(channels)->setChannelConversionAllowed(channels == 1)  // several have to be the real ones
        ->setSampleRate(rate)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->openStream(stream);
    if (result == oboe::Result::OK) return stream;
    LOGE("Input open failed with %d channels: %s", channels, oboe::convertToText(result));
    return channels > 1 ? openInput(rate, 1) : nullptr;
}
}  // namespace

AudioEngine& AudioEngine::instance() {
    // Process-lifetime: never destroyed, so late Oboe callbacks always have a valid target.
    static auto* engine = new std::shared_ptr<AudioEngine>(std::make_shared<AudioEngine>());
    return **engine;
}

bool AudioEngine::openLocked() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setAudioApi(oboe::AudioApi::AAudio)  // safe to force: minSdk is above Android 8.0
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setFormatConversionAllowed(true)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setChannelConversionAllowed(true)
        ->setSampleRate(static_cast<int32_t>(kSampleRate))
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(std::static_pointer_cast<oboe::AudioStreamDataCallback>(shared_from_this()))
        ->setErrorCallback(std::static_pointer_cast<oboe::AudioStreamErrorCallback>(shared_from_this()));

    oboe::Result result = builder.openStream(mStream);
    if (result != oboe::Result::OK) {
        LOGI("Exclusive open failed (%s), retrying Shared", oboe::convertToText(result));
        builder.setSharingMode(oboe::SharingMode::Shared);
        result = builder.openStream(mStream);
    }
    if (result != oboe::Result::OK) {
        LOGE("openStream failed: %s", oboe::convertToText(result));
        mStream.reset();
        return false;
    }

    // Double-buffer at the burst size; LatencyTuner grows it only if the device underruns.
    mStream->setBufferSizeInFrames(mStream->getFramesPerBurst() * 2);
    mTuner = std::make_unique<oboe::LatencyTuner>(*mStream);
    {
        std::lock_guard producer(mProducerLock);  // prepare() drains the queue
        mRate = mStream->getSampleRate();
        mCore.prepare(mRate);
    }

    if (mWantInput && (mInput = openInput(mStream->getSampleRate(), mWantChannels))) {
        if (mInput->requestStart() != oboe::Result::OK) { mInput->close(); mInput.reset(); }
    }
    mInputs = mInput ? std::max(1, mInput->getChannelCount()) : 1;
    mInputBlock.assign(static_cast<size_t>(std::max(8192, mStream->getBufferCapacityInFrames()) * mInputs), 0.f);
    mInputSettle = 20;
    mInputFailed = false;

    result = mStream->requestStart();
    if (result != oboe::Result::OK) {
        LOGE("requestStart failed: %s", oboe::convertToText(result));
        closeLocked();
        return false;
    }
    LOGI("Stream: %d Hz, burst %d, %s", mStream->getSampleRate(), mStream->getFramesPerBurst(),
         oboe::convertToText(mStream->getSharingMode()));
    return true;
}

void AudioEngine::closeLocked() {
    if (mStream) {
        mStream->stop();
        mStream->close();  // returns once the callback can no longer run
        mStream.reset();
    }
    mTuner.reset();
    closeInputLocked();
}

// Only once the output callback, which reads it, has ended.
void AudioEngine::closeInputLocked() {
    if (!mInput) return;
    mInput->stop();
    mInput->close();
    mInput.reset();
}

bool AudioEngine::setInput(bool on, int channels) {
    std::lock_guard lock(mStreamLock);
    channels = mCore.recording() ? mWantChannels : std::clamp(channels, 1, EngineCore::kMaxInputs);
    if (on != mWantInput || (on && (!mInput || channels != mWantChannels))) {
        mWantInput = on;
        mWantChannels = channels;
        closeLocked();
        if (mWantRunning) openLocked();
    }
    return mInput != nullptr;
}

bool AudioEngine::start() {
    std::lock_guard lock(mStreamLock);
    mWantRunning = true;
    return mStream ? true : openLocked();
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
                             : kind == NeuralUnit::Capture ? NeuralUnit::loadCapture(path, mRate) : NeuralUnit::loadImpulse(path, mRate);
    std::lock_guard lock(mProducerLock);
    mCore.setNeural(track, kind, std::move(unit));
}

oboe::DataCallbackResult AudioEngine::onAudioReady(oboe::AudioStream* stream, void* data, int32_t frames) {
    flushDenormals();
    mTuner->tune();
    const auto begin = std::chrono::steady_clock::now();
    mCore.render(static_cast<float*>(data), frames, stream->getChannelCount(), readInput(frames), mInputs);
    const std::chrono::duration<float> spent = std::chrono::steady_clock::now() - begin;
    const float load = spent.count() * static_cast<float>(stream->getSampleRate()) / static_cast<float>(std::max(frames, 1));
    const float before = mLoad.load(std::memory_order_relaxed);
    mLoad.store(std::max(load, before * 0.995f), std::memory_order_relaxed);  // peak with a slow fall
    return oboe::DataCallbackResult::Continue;
}

// Audio thread. Never waits: what has not arrived yet becomes silence.
const float* AudioEngine::readInput(int32_t frames) noexcept {
    if (!mInput || mInputFailed.load(std::memory_order_relaxed) || frames * mInputs > static_cast<int32_t>(mInputBlock.size())) return nullptr;
    float* in = mInputBlock.data();
    if (mInputSettle > 0) {  // empty the queue that built up while starting, or it stays as latency
        --mInputSettle;
        for (int i = 0; i < 64; ++i) { const auto r = mInput->read(in, frames, 0); if (!r || r.value() < frames) break; }
        std::fill_n(in, frames * mInputs, 0.f);
        return in;
    }
    const auto got = mInput->read(in, frames, 0);
    if (!got) { mInputFailed.store(true, std::memory_order_relaxed); return nullptr; }
    std::fill(in + got.value() * mInputs, in + frames * mInputs, 0.f);
    return in;
}

// Runs on an Oboe thread when the route changes, e.g. headphones or USB unplugged.
void AudioEngine::onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) {
    LOGI("Stream closed: %s", oboe::convertToText(error));
    std::lock_guard lock(mStreamLock);
    if (mStream.get() != stream) return;  // already replaced or stopped
    mTuner.reset();
    mStream.reset();
    closeInputLocked();
    if (mWantRunning) openLocked();
}

bool AudioEngine::clock(EngineCore::Clock& out, int64_t& heardAt) {
    std::lock_guard lock(mStreamLock);
    if (!mStream) return false;
    out = mCore.clock();
    const double nanos = 1e9 / mStream->getSampleRate();
    // The stream counts frames from when it was opened, as the engine does from prepare().
    if (const auto t = mStream->getTimestamp(CLOCK_MONOTONIC)) {
        heardAt = t.value().timestamp + static_cast<int64_t>(static_cast<double>(out.frame - t.value().position) * nanos);
        return true;
    }
    timespec now{};  // no timestamp in the first moments
    clock_gettime(CLOCK_MONOTONIC, &now);
    heardAt = now.tv_sec * 1'000'000'000LL + now.tv_nsec + static_cast<int64_t>(mStream->getBufferSizeInFrames() * nanos);
    return true;
}

StreamStats AudioEngine::stats() {
    std::lock_guard lock(mStreamLock);
    {
        std::lock_guard producer(mProducerLock);
        mCore.reclaim();
    }
    if (mInputFailed.exchange(false) && mStream) {  // the interface was unplugged: try again
        closeLocked();
        openLocked();
    }
    StreamStats s;
    if (!mStream) return s;
    s.sampleRate = mStream->getSampleRate();
    s.framesPerBurst = mStream->getFramesPerBurst();
    s.bufferFrames = mStream->getBufferSizeInFrames();
    if (auto x = mStream->getXRunCount()) s.xRuns = x.value();
    s.exclusive = mStream->getSharingMode() == oboe::SharingMode::Exclusive;
    s.lowLatency = mStream->getPerformanceMode() == oboe::PerformanceMode::LowLatency;
    s.mmap = oboe::OboeExtensions::isMMapUsed(mStream.get());
    s.load = mLoad.load(std::memory_order_relaxed);
    s.starved = mCore.starved();
    s.input = mInput != nullptr;
    s.inputs = mInput ? mInputs : 0;
    if (mInput) if (auto l = mInput->calculateLatencyMillis()) s.inputLatencyMs = l.value();
    if (auto l = mStream->calculateLatencyMillis()) s.latencyMs = l.value();
    return s;
}

}  // namespace riff
