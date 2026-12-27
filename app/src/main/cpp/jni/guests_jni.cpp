// Windows plug-ins in Wine, and the test of whether they keep up. Only in RiffForge-fex: see fex/README.md.
// Kotlin counterpart: com.riffforge.platform.NativeGuests
#include <jni.h>
#include <oboe/Oboe.h>

#include <memory>
#include <string>

#include "../../../../../fex/Bench.h"
#include "../audio/AudioEngine.h"
#include "../core/Denormals.h"
#include "../core/Offline.h"

#define GUESTS(type, name) extern "C" JNIEXPORT type JNICALL Java_com_riffforge_platform_NativeGuests_##name

namespace {
riff::GuestClient* client(jlong h) { return reinterpret_cast<riff::GuestClient*>(h); }

// The test plays by a stream of its own, opened just as the engine opens its.
class Run final : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    Run(riff::GuestClient* plays, riff::GuestClient* effect) : mPlays(plays), mEffect(effect) {}
    bool open() {
        oboe::AudioStreamBuilder b;
        b.setDirection(oboe::Direction::Output)->setAudioApi(oboe::AudioApi::AAudio)->setPerformanceMode(oboe::PerformanceMode::LowLatency)->setSharingMode(oboe::SharingMode::Exclusive)
            ->setFormat(oboe::AudioFormat::Float)->setFormatConversionAllowed(true)->setChannelCount(2)->setChannelConversionAllowed(true)->setSampleRate(48000)
            ->setUsage(oboe::Usage::Media)->setContentType(oboe::ContentType::Music)->setDataCallback(this)->setErrorCallback(this);
        if (b.openStream(stream) != oboe::Result::OK) return false;
        bench = std::make_unique<riff::Bench>(mPlays, mEffect, stream->getSampleRate());
        stream->setBufferSizeInFrames(stream->getFramesPerBurst() * 2);
        mTuner = std::make_unique<oboe::LatencyTuner>(*stream);
        return stream->requestStart() == oboe::Result::OK;
    }
    void close() { if (stream) { stream->stop(); stream->close(); } }
    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* s, void* data, int32_t frames) override {
        riff::flushDenormals();
        mTuner->tune();
        bench->render(static_cast<float*>(data), frames, s->getChannelCount());
        return oboe::DataCallbackResult::Continue;
    }
    void onErrorAfterClose(oboe::AudioStream*, oboe::Result) override { lost = true; }
    std::shared_ptr<oboe::AudioStream> stream;
    std::unique_ptr<riff::Bench> bench;
    std::atomic<bool> lost{false};  // the headphones were pulled out, or the like
private:
    riff::GuestClient* mPlays;
    riff::GuestClient* mEffect;
    std::unique_ptr<oboe::LatencyTuner> mTuner;
};
}  // namespace

// `path` is where to put the memory that they share. 0 if that is not possible.
GUESTS(jlong, open)(JNIEnv* env, jobject, jstring path, jboolean plays, jboolean offline) {
    const char* s = env->GetStringUTFChars(path, nullptr);  // the app's own folder: plain letters
    const std::string at = s;
    env->ReleaseStringUTFChars(path, s);
    try { return reinterpret_cast<jlong>(new riff::GuestClient(at, plays, offline)); } catch (const std::exception&) { return 0; }
}
GUESTS(void, put)(JNIEnv*, jobject, jlong target, jint channel, jint slot, jlong guest) {
    (target ? reinterpret_cast<riff::Offline*>(target)->core : riff::AudioEngine::instance().core()).setGuest(channel, slot, client(guest));
}
GUESTS(void, own)(JNIEnv*, jobject, jlong guest, jint knob, jfloat value) { client(guest)->own(knob, value); }
GUESTS(jint, late)(JNIEnv*, jobject, jlong guest) { return client(guest)->late(); }
GUESTS(jint, latency)(JNIEnv*, jobject, jlong guest) { return client(guest)->latency(); }
GUESTS(jboolean, ready)(JNIEnv*, jobject, jlong guest) { return client(guest)->ready(); }
GUESTS(void, close)(JNIEnv*, jobject, jlong guest) { delete client(guest); }

GUESTS(jlong, benchStart)(JNIEnv*, jobject, jlong plays, jlong effect) {
    auto run = std::make_unique<Run>(client(plays), client(effect));
    if (run->open()) return reinterpret_cast<jlong>(run.release());
    run->close();
    return 0;
}
// In the order of BenchReading in FexTest.kt.
GUESTS(jdoubleArray, benchRead)(JNIEnv* env, jobject, jlong h) {
    auto& r = *reinterpret_cast<Run*>(h);
    const auto x = r.stream->getXRunCount();
    const auto late = r.stream->calculateLatencyMillis();
    double v[21] = {r.bench->seconds, static_cast<double>(r.bench->blocks), static_cast<double>(r.bench->gaps), x ? static_cast<double>(x.value()) : -1.0, r.lost ? 1.0 : 0.0,
        static_cast<double>(r.stream->getSampleRate()), static_cast<double>(r.stream->getFramesPerBurst()), static_cast<double>(r.stream->getBufferSizeInFrames()),
        r.stream->getSharingMode() == oboe::SharingMode::Exclusive ? 1.0 : 0.0, late ? late.value() : -1.0};
    int at = 9;
    for (const auto* p : {&r.bench->plays, &r.bench->effect, &r.bench->both}) { v[++at] = p->below(0.5); v[++at] = p->below(0.999); v[++at] = static_cast<double>(p->worst) * 100.0; }
    v[++at] = oboe::OboeExtensions::isMMapUsed(r.stream.get()) ? 1.0 : 0.0;
    const auto out = env->NewDoubleArray(at + 1);
    env->SetDoubleArrayRegion(out, 0, at + 1, v);
    return out;
}
GUESTS(void, benchStop)(JNIEnv*, jobject, jlong h) { auto* r = reinterpret_cast<Run*>(h); r->close(); delete r; }
