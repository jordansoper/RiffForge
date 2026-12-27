// What only the desktop app has. Kotlin counterpart: com.riffforge.platform.NativeDesktop
#include <jni.h>

#include <algorithm>
#include <memory>
#include <string>
#include <vector>

#include "../../app/src/main/cpp/core/Offline.h"
#include "AudioEngine.h"
#include "GuestClient.h"

namespace {
// Real UTF-8, unlike what GetStringUTFChars gives, by way of Java's own conversion.
std::string text(JNIEnv* env, jstring s) {
    const jclass type = env->FindClass("java/lang/String");
    const auto bytes = static_cast<jbyteArray>(env->CallObjectMethod(s, env->GetMethodID(type, "getBytes", "(Ljava/lang/String;)[B"), env->NewStringUTF("UTF-8")));
    std::string out(static_cast<size_t>(env->GetArrayLength(bytes)), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(out.size()), reinterpret_cast<jbyte*>(out.data()));
    return out;
}
jstring string(JNIEnv* env, const std::string& s) {
    const jclass type = env->FindClass("java/lang/String");
    const auto bytes = env->NewByteArray(static_cast<jsize>(s.size()));
    env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte*>(s.data()));
    return static_cast<jstring>(env->NewObject(type, env->GetMethodID(type, "<init>", "([BLjava/lang/String;)V"), bytes, env->NewStringUTF("UTF-8")));
}
ma_decoder* decoder(jlong h) { return reinterpret_cast<ma_decoder*>(h); }
}  // namespace

#define DESKTOP(type, name) extern "C" JNIEXPORT type JNICALL Java_com_riffforge_platform_NativeDesktop_##name

DESKTOP(jobjectArray, devices)(JNIEnv* env, jobject, jboolean input) {
    const auto names = riff::AudioEngine::instance().devices(input);
    const auto out = env->NewObjectArray(static_cast<jsize>(names.size()), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < names.size(); ++i) env->SetObjectArrayElement(out, static_cast<jsize>(i), string(env, names[i]));
    return out;
}
DESKTOP(jint, inputs)(JNIEnv*, jobject) { return riff::AudioEngine::instance().inputs(); }
DESKTOP(void, choose)(JNIEnv* env, jobject, jstring output, jstring input, jint frames) {
    riff::AudioEngine::instance().choose(text(env, output), text(env, input), frames);
}
DESKTOP(jstring, system)(JNIEnv* env, jobject) { return env->NewStringUTF(riff::AudioEngine::instance().system()); }

// WAV, FLAC, MP3 and Ogg Vorbis, at the rate they have. Gives a handle, or 0 if it is none of these.
DESKTOP(jlong, openSound)(JNIEnv* env, jobject, jstring path, jintArray shape) {
    auto config = ma_decoder_config_init(ma_format_f32, 0, 0);
    auto d = std::make_unique<ma_decoder>();
    const std::string file = text(env, path);
#ifdef _WIN32
    const auto result = ma_decoder_init_file_w(std::filesystem::path(std::u8string(file.begin(), file.end())).c_str(), &config, d.get());
#else
    const auto result = ma_decoder_init_file(file.c_str(), &config, d.get());
#endif
    if (result != MA_SUCCESS) return 0;
    const jint v[] = {static_cast<jint>(d->outputChannels), static_cast<jint>(d->outputSampleRate)};
    env->SetIntArrayRegion(shape, 0, 2, v);
    return reinterpret_cast<jlong>(d.release());
}
// Fills `out` with whole interleaved frames and returns how many: 0 at the end.
DESKTOP(jint, readSound)(JNIEnv* env, jobject, jlong h, jfloatArray out) {
    std::vector<float> block(static_cast<size_t>(env->GetArrayLength(out)));
    ma_uint64 got = 0;
    ma_decoder_read_pcm_frames(decoder(h), block.data(), block.size() / decoder(h)->outputChannels, &got);
    env->SetFloatArrayRegion(out, 0, static_cast<jsize>(got * decoder(h)->outputChannels), block.data());
    return static_cast<jint>(got);
}
DESKTOP(void, closeSound)(JNIEnv*, jobject, jlong h) {
    ma_decoder_uninit(decoder(h));
    delete decoder(h);
}

// --- Plug-ins from others: see GuestClient.h ---

// `name` is that of the memory it shares with the program that runs the plug-in. 0 if there is none to be had.
DESKTOP(jlong, guestOpen)(JNIEnv* env, jobject, jstring name, jboolean plays, jboolean offline) {
    try { return reinterpret_cast<jlong>(new riff::GuestClient(text(env, name), plays, offline)); } catch (const std::exception&) { return 0; }
}
// Has a channel of the live engine (0) or of an export use it, or with 0 for `guest` none.
DESKTOP(void, guestPut)(JNIEnv*, jobject, jlong target, jint channel, jint slot, jlong guest) {
    auto& core = target ? reinterpret_cast<riff::Offline*>(target)->core : riff::AudioEngine::instance().core();
    core.setGuest(channel, slot, reinterpret_cast<riff::GuestClient*>(guest));
}
DESKTOP(void, guestOwn)(JNIEnv*, jobject, jlong guest, jint knob, jfloat value) { reinterpret_cast<riff::GuestClient*>(guest)->own(knob, value); }
DESKTOP(jint, guestLate)(JNIEnv*, jobject, jlong guest) { return reinterpret_cast<riff::GuestClient*>(guest)->late(); }
// Once no engine uses it.
DESKTOP(void, guestClose)(JNIEnv*, jobject, jlong guest) { delete reinterpret_cast<riff::GuestClient*>(guest); }
