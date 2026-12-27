#include <jni.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <exception>
#include <filesystem>
#include <iterator>
#include <map>
#include <memory>
#include <mutex>
#include <new>
#include <stdexcept>
#include <string>
#include <vector>

#include "AudioEngine.h"  // the one of the platform
#include "../core/Flex.h"
#include "../core/Offline.h"
#include "../core/Wavetables.h"

// Kotlin counterpart: com.riffforge.audio.NativeEngine
namespace {
using riff::AudioEngine;
using riff::EngineCore;
using riff::Event;

AudioEngine& engine() { return AudioEngine::instance(); }
EngineCore& core() { return engine().core(); }

// Calls that describe a song take a target: 0 for the live engine, else an Offline.
riff::Offline* offline(jlong h) { return reinterpret_cast<riff::Offline*>(h); }
EngineCore& target(jlong h) { return h ? offline(h)->core : core(); }

std::string text(JNIEnv* env, jstring s) {
    const char* chars = env->GetStringUTFChars(s, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

// Windows would read a plain string in the language of the system.
std::filesystem::path filePath(const std::string& s) { return std::u8string(s.begin(), s.end()); }

// Runs something that may fail. Returns null on success, otherwise why, for the user to read.
template <typename F>
jstring attempt(JNIEnv* env, F&& f) {
    try {
        f();
        return nullptr;
    } catch (const std::bad_alloc&) {
        return env->NewStringUTF("There is not enough memory.");
    } catch (const std::exception& e) {
        // The text can quote a file, and NewStringUTF aborts on malformed UTF-8.
        std::string why = e.what();
        for (char& c : why) if (static_cast<unsigned char>(c) > 126 || c < 32) c = ' ';
        return env->NewStringUTF(why.c_str());
    }
}

// Audio files ready to play, by path, and those of the long ones that notes play, which need all of it in memory.
// Arrangements share ownership, so one can be dropped here while it is still playing.
using Samples = std::map<std::string, std::shared_ptr<const riff::Sample>>;
std::mutex gSampleLock;
Samples gSamples, gWhole;
std::pair<std::string, std::shared_ptr<const riff::Sample>> gStudied;  // the last one that was looked at closely
std::shared_ptr<const riff::Sample> sampleAt(const std::string& path, const Samples& in = gSamples) {
    std::lock_guard lock(gSampleLock);
    const auto it = in.find(path);
    return it == in.end() ? nullptr : it->second;
}
// All of a file, for working on it. Null if it has not loaded. Throws std::exception.
std::shared_ptr<const riff::Sample> study(const std::string& path) {
    auto s = sampleAt(path);
    if (!s || !s->stream) return s;
    if (auto w = sampleAt(path, gWhole)) return w;
    {
        std::lock_guard lock(gSampleLock);
        if (gStudied.first == path) return gStudied.second;
        gStudied = {};
    }
    if (static_cast<double>(s->frames()) > 20 * 60 * s->rate) throw std::runtime_error("It is longer than 20 minutes. Export the part you need first.");
    s = riff::Sample::load(filePath(path));
    std::lock_guard lock(gSampleLock);
    gStudied = {path, s};
    return s;
}
void endStudy(JNIEnv*, jobject) {
    std::shared_ptr<const riff::Sample> last;
    std::lock_guard lock(gSampleLock);
    last = std::move(gStudied.second);
    gStudied = {};
}

jboolean start(JNIEnv*, jobject) { return engine().start(); }
void stop(JNIEnv*, jobject) { engine().stop(); }

bool validNote(jint track, jint note) { return track >= 0 && track < riff::kMaxTracks && note >= 0 && note <= 127; }

jboolean noteOn(JNIEnv* env, jobject, jint track, jint note, jfloat velocity, jint articulation, jfloatArray technique) {
    if (!validNote(track, note) || articulation < 0 || articulation >= static_cast<jint>(riff::Articulation::Count)) return JNI_FALSE;
    Event e{Event::Type::NoteOn, static_cast<uint8_t>(track), static_cast<uint8_t>(note),
            static_cast<riff::Articulation>(articulation), std::clamp(velocity, 0.f, 1.f)};
    float raw[6 + 2 * riff::Technique::kMaxPoints];
    const jsize n = std::min(env->GetArrayLength(technique), static_cast<jsize>(std::size(raw)));
    env->GetFloatArrayRegion(technique, 0, n, raw);
    riff::Technique::decode(raw, static_cast<size_t>(n), e.technique);
    return engine().post(e);
}
jboolean noteOff(JNIEnv*, jobject, jint track, jint note) {
    if (!validNote(track, note)) return JNI_FALSE;
    return engine().post({Event::Type::NoteOff, static_cast<uint8_t>(track), static_cast<uint8_t>(note)});
}
void setWheel(JNIEnv*, jobject, jint track, jint wheel, jfloat value) { core().setWheel(track, wheel, value); }
void setArp(JNIEnv*, jobject, jint track, jint packed) { core().setArp(track, static_cast<uint32_t>(packed)); }
jfloat reduction(JNIEnv*, jobject, jint channel, jint fx) { return core().reduction(channel, fx); }
jfloat reading(JNIEnv*, jobject, jint channel, jint fx, jint i) { return core().reading(channel, fx, i); }
void watchSpectrum(JNIEnv*, jobject, jint channel) { core().watchSpectrum(channel); }
void spectrum(JNIEnv* env, jobject, jfloatArray out) {
    std::vector<jfloat> v(static_cast<size_t>(env->GetArrayLength(out)));
    core().spectrum(v.data(), static_cast<int>(v.size()));
    env->SetFloatArrayRegion(out, 0, static_cast<jsize>(v.size()), v.data());
}
void setSynth(JNIEnv* env, jobject, jlong h, jint track, jfloatArray values) {
    std::array<jfloat, riff::SynthParam::Count> v{};
    const auto n = std::min<jsize>(riff::SynthParam::Count, env->GetArrayLength(values));
    env->GetFloatArrayRegion(values, 0, n, v.data());
    for (jsize i = 0; i < n; ++i) target(h).setSynthParam(track, i, v[static_cast<size_t>(i)]);
}
void setDrum(JNIEnv* env, jobject, jlong h, jint track, jint note, jint kit, jint from, jboolean mute, jfloatArray values) {
    if (!values) { target(h).setDrum(track, note, nullptr); return; }
    riff::DrumSetting s;
    if (kit >= 0 && kit < static_cast<jint>(riff::Instrument::Count)) s.kit = static_cast<riff::Instrument>(kit);
    s.note = from;
    s.mute = mute;
    env->GetFloatArrayRegion(values, 0, std::min<jsize>(riff::DrumParam::Count, env->GetArrayLength(values)), s.v.data());
    target(h).setDrum(track, note, &s);
}
void synthRanges(JNIEnv* env, jobject, jfloatArray out) {
    std::vector<jfloat> v;
    for (const auto& r : riff::kSynthRanges) v.insert(v.end(), {r.min, r.max, r.def});
    env->SetFloatArrayRegion(out, 0, static_cast<jsize>(v.size()), v.data());
}
void wavetable(JNIEnv* env, jobject, jint table, jfloat position, jfloatArray out) {
    riff::Wavetable::prepare();
    const auto look = riff::Wavetable::get(table).look(position, 0.f);
    std::vector<jfloat> v(static_cast<size_t>(env->GetArrayLength(out)));
    for (size_t i = 0; i < v.size(); ++i) v[i] = look(static_cast<float>(i) / static_cast<float>(v.size()));
    env->SetFloatArrayRegion(out, 0, static_cast<jsize>(v.size()), v.data());
}
jboolean allNotesOff(JNIEnv*, jobject) { return engine().post({Event::Type::AllNotesOff}); }
jboolean play(JNIEnv*, jobject, jdouble position, jdouble countIn, jboolean record, jdouble recordFrom, jdouble recordTo) {
    Event e{Event::Type::Play};
    e.position = std::max(0.0, position);
    e.countIn = std::max(0.0, countIn);
    e.record = record;
    e.recordFrom = recordFrom;
    e.recordTo = recordTo;
    return engine().post(e);
}
jboolean record(JNIEnv*, jobject, jdouble from, jdouble to) {
    Event e{Event::Type::Record};
    e.recordFrom = from;
    e.recordTo = to;
    return engine().post(e);
}
void setRate(JNIEnv*, jobject, jdouble rate) { core().setRate(rate); }
jboolean stopTransport(JNIEnv*, jobject) { return engine().post({Event::Type::Stop}); }
jboolean seek(JNIEnv*, jobject, jdouble position) {
    Event e{Event::Type::Seek};
    e.position = std::max(0.0, position);
    return engine().post(e);
}

// times: start, end pairs. info: (track << 16 | note << 8 | articulation) per note.
// techniques: one variable-length record per note, see Technique::decode.
// song: everything else, see Arrangement::decodeSong, with its files listed in `files`.
void setArrangement(JNIEnv* env, jobject, jlong h, jdoubleArray times, jintArray info, jfloatArray velocities, jfloatArray techniques,
                    jdoubleArray song, jobjectArray files) {
    const jsize n = env->GetArrayLength(info);
    if (env->GetArrayLength(times) != 2 * n || env->GetArrayLength(velocities) != n) return;
    std::vector<jdouble> t(static_cast<size_t>(2 * n));
    std::vector<jint> i(static_cast<size_t>(n));
    std::vector<jfloat> v(static_cast<size_t>(n));
    env->GetDoubleArrayRegion(times, 0, 2 * n, t.data());
    env->GetIntArrayRegion(info, 0, n, i.data());
    env->GetFloatArrayRegion(velocities, 0, n, v.data());
    std::vector<jfloat> x(static_cast<size_t>(env->GetArrayLength(techniques)));
    env->GetFloatArrayRegion(techniques, 0, static_cast<jsize>(x.size()), x.data());
    size_t at = 0;
    riff::Arrangement next;
    auto& notes = next.notes;
    notes.reserve(static_cast<size_t>(n));
    for (size_t k = 0; k < i.size(); ++k) {
        const int art = std::min(i[k] & 0xFF, static_cast<int>(riff::Articulation::Count) - 1);
        notes.push_back({t[2 * k], t[2 * k + 1], static_cast<uint8_t>(i[k] >> 16), static_cast<uint8_t>(i[k] >> 8),
                         static_cast<riff::Articulation>(art), std::clamp(v[k], 0.f, 1.f)});
        const size_t used = riff::Technique::decode(x.data() + at, x.size() - at, notes.back().technique);
        at = used ? at + used : x.size();  // after a bad record the rest play plainly
    }
    std::vector<std::shared_ptr<const riff::Sample>> samples, whole;
    for (jsize f = 0; f < env->GetArrayLength(files); ++f) {
        const auto s = static_cast<jstring>(env->GetObjectArrayElement(files, f));
        const std::string path = text(env, s);
        samples.push_back(sampleAt(path));  // null if it has not loaded, which skips it
        whole.push_back(samples.back() && samples.back()->stream ? sampleAt(path, gWhole) : samples.back());
        // What is read ahead belongs to one engine, so an export opens long files anew.
        if (h && samples.back() && samples.back()->stream) try { samples.back() = riff::Sample::open(filePath(path)); } catch (const std::exception&) { samples.back() = nullptr; }
        env->DeleteLocalRef(s);
    }
    std::vector<jdouble> rest(static_cast<size_t>(env->GetArrayLength(song)));
    env->GetDoubleArrayRegion(song, 0, static_cast<jsize>(rest.size()), rest.data());
    next.decodeSong(rest.data(), rest.size(), [&](int f, bool notes) { return f >= 0 && f < static_cast<int>(samples.size()) ? (notes ? whole : samples)[static_cast<size_t>(f)] : nullptr; });
    if (h) offline(h)->setArrangement(std::move(next));
    else engine().setArrangement(std::move(next));
}

void setBpm(JNIEnv*, jobject, jlong h, jdouble bpm) { target(h).setBpm(bpm); }
void setTimeSignature(JNIEnv*, jobject, jlong h, jint n, jint d) { target(h).setTimeSignature(n, d); }
void setMetronome(JNIEnv*, jobject, jboolean on) { core().setMetronome(on); }
void setClick(JNIEnv*, jobject, jfloat level, jint sound, jint division, jboolean accent) { core().setClick(level, sound, division, accent); }
void setLoop(JNIEnv*, jobject, jboolean on, jdouble start, jdouble end) { core().setLoop(on, start, end); }
void setMasterGain(JNIEnv*, jobject, jlong h, jfloat g) { target(h).setMasterGain(g); }
void setInstrument(JNIEnv*, jobject, jlong h, jint t, jint i) { target(h).setInstrument(t, i); }
void setTrackMix(JNIEnv*, jobject, jlong h, jint t, jfloat gain, jfloat pan, jboolean mute, jboolean solo) {
    target(h).setTrackMix(t, gain, pan, mute, solo);
}
void setRouting(JNIEnv* env, jobject, jlong h, jint t, jint bus, jfloatArray sends) {
    std::array<float, riff::kBuses> v{};
    env->GetFloatArrayRegion(sends, 0, std::min<jsize>(riff::kBuses, env->GetArrayLength(sends)), v.data());
    target(h).setRouting(t, bus, v);
}
void setFxChain(JNIEnv*, jobject, jlong h, jint t, jlong chain) { target(h).setFxChain(t, static_cast<uint64_t>(chain)); }
void setFxParam(JNIEnv*, jobject, jlong h, jint t, jint fx, jint p, jfloat v) { target(h).setFxParam(t, fx, p, v); }

// Fills [min, max, default] for every parameter of every effect.
void fxRanges(JNIEnv* env, jobject, jfloatArray out) {
    std::vector<jfloat> v;
    for (const auto& fx : riff::kFxRanges)
        for (const auto& r : fx) v.insert(v.end(), {r.min, r.max, r.def});
    env->SetFloatArrayRegion(out, 0, static_cast<jsize>(v.size()), v.data());
}

jstring loadNeural(JNIEnv* env, jobject, jlong h, jint channel, jint kind, jstring path) {
    if (channel < 0 || channel >= riff::kChannels || kind < 0 || kind >= riff::NeuralUnit::KindCount) return nullptr;
    const std::string file = text(env, path);
    const auto k = static_cast<riff::NeuralUnit::Kind>(kind);
    return attempt(env, [&] {
        if (!h) { engine().loadNeural(channel, k, filePath(file)); return; }
        target(h).setNeural(channel, k, riff::NeuralUnit::load(k, filePath(file), riff::Offline::kRate));
    });
}

jstring loadInstrument(JNIEnv* env, jobject, jint instrument, jobject pack) {
    const auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(pack));
    const jlong size = env->GetDirectBufferCapacity(pack);
    return attempt(env, [&] {
        if (!data || size <= 0 || instrument < 0 || instrument >= static_cast<int>(riff::Instrument::Count)) throw std::invalid_argument("Not an instrument.");
        const auto type = static_cast<riff::Instrument>(instrument);
        if (!riff::InstrumentPack::get(type)) riff::InstrumentPack::publish(type, riff::InstrumentPack::load(data, static_cast<size_t>(size), type));
    });
}

// --- Audio files ----------------------------------------------------------------------

jstring loadSample(JNIEnv* env, jobject, jstring path, jboolean notes) {
    const std::string file = text(env, path);
    return attempt(env, [&] {
        auto s = sampleAt(file);
        if (!s) {
            s = riff::Sample::open(filePath(file));
            std::lock_guard lock(gSampleLock);
            gSamples[file] = s;
        }
        if (!notes || !s->stream || sampleAt(file, gWhole)) return;
        s = riff::Sample::load(filePath(file));
        std::lock_guard lock(gSampleLock);
        gWhole[file] = std::move(s);
    });
}
void dropSample(JNIEnv* env, jobject, jstring path) {
    const std::string file = text(env, path);
    std::array<std::shared_ptr<const riff::Sample>, 2> last;  // freed after the lock is let go
    std::lock_guard lock(gSampleLock);
    if (const auto it = gSamples.find(file); it != gSamples.end()) { last[0] = std::move(it->second); gSamples.erase(it); }
    if (const auto it = gWhole.find(file); it != gWhole.end()) { last[1] = std::move(it->second); gWhole.erase(it); }
}

std::atomic<bool> gStopFlex{false};
void cancelFlex(JNIEnv*, jobject) { gStopFlex = true; }
jstring renderFlex(JNIEnv* env, jobject, jstring path, jstring name, jdoubleArray plan) {
    const std::string file = text(env, path), key = text(env, name);
    std::vector<jdouble> data(static_cast<size_t>(env->GetArrayLength(plan)));
    env->GetDoubleArrayRegion(plan, 0, static_cast<jsize>(data.size()), data.data());
    gStopFlex = false;
    bool stopped = false;
    if (const auto error = attempt(env, [&] {
        if (sampleAt(key)) return;
        const auto s = study(file);
        riff::FlexPlan p;
        if (!s) throw std::runtime_error("The audio has not loaded.");
        if (!riff::FlexPlan::decode(data.data(), data.size(), p)) throw std::invalid_argument("The Flex edits make no sense.");
        auto out = riff::renderFlex(*s, p, gStopFlex);
        if (!out) { stopped = true; return; }
        std::lock_guard lock(gSampleLock);
        gSamples[key] = std::move(out);
    })) return error;
    return stopped ? env->NewStringUTF("") : nullptr;
}
std::shared_ptr<const riff::Sample> studied(JNIEnv* env, jstring path) {
    try { return study(text(env, path)); } catch (const std::exception&) { return nullptr; }
}
jdoubleArray transients(JNIEnv* env, jobject, jstring path) {
    const auto s = studied(env, path);
    if (!s) return nullptr;
    const auto at = riff::findTransients(*s);
    const auto out = env->NewDoubleArray(static_cast<jsize>(at.size()));
    if (out) env->SetDoubleArrayRegion(out, 0, static_cast<jsize>(at.size()), at.data());
    return out;
}
jfloatArray pitches(JNIEnv* env, jobject, jstring path) {
    const auto s = studied(env, path);
    if (!s) return nullptr;
    const auto frames = riff::trackPitch(*s, 0, static_cast<int>(static_cast<double>(s->frames()) / s->rate / riff::kPitchHop) + 1);
    std::vector<jfloat> all;
    for (const auto& f : frames) { all.push_back(f.hz); all.push_back(f.level); }
    const auto out = env->NewFloatArray(static_cast<jsize>(all.size()));
    if (out) env->SetFloatArrayRegion(out, 0, static_cast<jsize>(all.size()), all.data());
    return out;
}

// Length in seconds, then the peak of every hundredth of a second. Null if not loaded.
jfloatArray waveform(JNIEnv* env, jobject, jstring path) {
    const auto s = sampleAt(text(env, path));
    if (!s) return nullptr;
    const auto frames = static_cast<size_t>(s->frames()), step = static_cast<size_t>(s->rate / 100.0);
    std::vector<jfloat> out{static_cast<jfloat>(static_cast<double>(frames) / s->rate)};
    std::vector<float> l, r;  // a long file goes by a stretch at a time
    const size_t stretch = s->stream ? step * 200 : frames;
    for (size_t from = 0; from < frames; from += stretch) {
        const size_t n = std::min(stretch, frames - from);
        const float *a = s->channel(0).data(), *b = s->channel(1).data();
        if (s->stream) {
            l.resize(n); r.resize(n);
            try { s->stream->file.read(static_cast<int64_t>(from), static_cast<int64_t>(n), l.data(), r.data()); } catch (const std::exception&) { return nullptr; }
            a = l.data(); b = s->stream->file.channels() == 2 ? r.data() : a;
        }
        for (size_t at = 0; at < n; at += step) {
            float peak = 0.f;
            for (size_t i = at; i < std::min(n, at + step); ++i) peak = std::max({peak, std::fabs(a[i]), std::fabs(b[i])});
            out.push_back(peak);
        }
    }
    const auto array = env->NewFloatArray(static_cast<jsize>(out.size()));
    if (array) env->SetFloatArrayRegion(array, 0, static_cast<jsize>(out.size()), out.data());
    return array;
}

// --- Audio input ------------------------------------------------------------------------

jboolean setInput(JNIEnv*, jobject, jboolean on, jint channels) { return engine().setInput(on, channels); }
void setMonitor(JNIEnv*, jobject, jint track, jint input, jboolean pair) { core().setMonitor(track, input, pair); }
// Each input is its number, and 256 more for the pair from it on.
jstring startRecording(JNIEnv* env, jobject, jobjectArray paths, jintArray inputs) {
    return attempt(env, [&] {
        const auto s = engine().stats();
        if (!s.input) throw std::runtime_error("No audio input is available.");
        std::vector<riff::Recorder::Take> takes(static_cast<size_t>(env->GetArrayLength(paths)));
        for (size_t i = 0; i < takes.size(); ++i) {
            jint input = 0;
            env->GetIntArrayRegion(inputs, static_cast<jsize>(i), 1, &input);
            const auto path = static_cast<jstring>(env->GetObjectArrayElement(paths, static_cast<jsize>(i)));
            takes[i] = {filePath(text(env, path)), input & 255, (input & 256) != 0};
            env->DeleteLocalRef(path);
            if (const int last = takes[i].input + takes[i].pair; last >= s.inputs)
                throw std::runtime_error("Input " + std::to_string(last + 1) + " is not there: the device has " + std::to_string(s.inputs) + ".");
        }
        engine().recorder().start(takes, s.sampleRate);
    });
}
jstring finishRecording(JNIEnv* env, jobject) { return attempt(env, [&] { engine().recorder().finish(); }); }

// --- Export -------------------------------------------------------------------------------

jlong createOffline(JNIEnv*, jobject) { return reinterpret_cast<jlong>(new (std::nothrow) riff::Offline); }
void destroyOffline(JNIEnv*, jobject, jlong h) { delete offline(h); }
jstring renderOffline(JNIEnv* env, jobject, jlong h, jstring path, jdouble start, jdouble seconds, jboolean tail, jint bits, jintArray channels, jobjectArray files, jfloatArray peaks) {
    return attempt(env, [&] {
        const auto format = bits == 16 ? riff::WavWriter::Pcm16 : bits == 32 ? riff::WavWriter::Float32 : riff::WavWriter::Pcm24;
        std::vector<riff::Offline::Stem> stems(static_cast<size_t>(env->GetArrayLength(channels)));
        for (size_t i = 0; i < stems.size(); ++i) {
            const auto at = static_cast<jsize>(i);
            jint c = 0;
            env->GetIntArrayRegion(channels, at, 1, &c);
            if (c < 0 || c >= riff::kChannels) throw std::runtime_error("There is no such channel.");
            const auto name = static_cast<jstring>(env->GetObjectArrayElement(files, at));
            stems[i] = {c, filePath(text(env, name))};
            env->DeleteLocalRef(name);
        }
        offline(h)->render(filePath(text(env, path)), start, seconds, tail, format, &stems);
        for (size_t i = 0; i < stems.size(); ++i) env->SetFloatArrayRegion(peaks, static_cast<jsize>(i), 1, &stems[i].peak);
    });
}
jfloat offlineProgress(JNIEnv*, jobject, jlong h) { return offline(h)->progress; }
void cancelOffline(JNIEnv*, jobject, jlong h) { offline(h)->cancelled = true; }

jboolean isPlaying(JNIEnv*, jobject) { return core().playing(); }
jdouble position(JNIEnv*, jobject) { return core().position(); }
jdouble lateness(JNIEnv*, jobject) { return core().latenessMs(); }
void takePeaks(JNIEnv* env, jobject, jfloatArray out) {
    jfloat v[EngineCore::kMeters];
    for (int i = 0; i < EngineCore::kMeters; ++i) v[i] = core().takePeak(i);
    env->SetFloatArrayRegion(out, 0, EngineCore::kMeters, v);
}

// [playing, beat, first beat, jumps, laps, nanoseconds]. A double holds 104 days of nanoseconds exactly.
jboolean readClock(JNIEnv* env, jobject, jdoubleArray out) {
    EngineCore::Clock c;
    int64_t at = 0;
    if (!engine().clock(c, at)) return JNI_FALSE;
#ifndef __ANDROID__
    // There the engine's clock is Java's. Elsewhere the two count from different moments.
    const jclass system = env->FindClass("java/lang/System");
    const jlong java = env->CallStaticLongMethod(system, env->GetStaticMethodID(system, "nanoTime", "()J"));
    at += java - std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
#endif
    at += static_cast<int64_t>(core().latenessMs() * 1e6);  // what its plug-ins add
    const jdouble v[] = {double(c.playing), c.beat, c.from, double(c.jumps), double(c.laps), double(at)};
    env->SetDoubleArrayRegion(out, 0, static_cast<jsize>(std::size(v)), v);
    return JNI_TRUE;
}

// [sampleRate, burst, buffer, xruns, exclusive, lowLatency, mmap, latencyMs, load, input, inputLatencyMs, starved, inputs]
void readStats(JNIEnv* env, jobject, jdoubleArray out) {
    const auto s = engine().stats();
    const jdouble v[] = {double(s.sampleRate), double(s.framesPerBurst), double(s.bufferFrames), double(s.xRuns),
                         double(s.exclusive), double(s.lowLatency), double(s.mmap), s.latencyMs, s.load,
                         double(s.input), s.inputLatencyMs, double(s.starved), double(s.inputs)};
    env->SetDoubleArrayRegion(out, 0, static_cast<jsize>(std::size(v)), v);
}

#define METHOD(name, sig) {const_cast<char*>(#name), const_cast<char*>(sig), reinterpret_cast<void*>(name)}
const JNINativeMethod kMethods[] = {
    METHOD(start, "()Z"), METHOD(stop, "()V"),
    METHOD(noteOn, "(IIFI[F)Z"), METHOD(noteOff, "(II)Z"), METHOD(allNotesOff, "()Z"), METHOD(setWheel, "(IIF)V"),
    METHOD(setArp, "(II)V"), METHOD(setSynth, "(JI[F)V"), METHOD(setDrum, "(JIIIIZ[F)V"), METHOD(synthRanges, "([F)V"), METHOD(wavetable, "(IF[F)V"), METHOD(reduction, "(II)F"),
    METHOD(reading, "(III)F"), METHOD(watchSpectrum, "(I)V"), METHOD(spectrum, "([F)V"),
    METHOD(play, "(DDZDD)Z"), METHOD(record, "(DD)Z"), METHOD(setRate, "(D)V"), METHOD(stopTransport, "()Z"), METHOD(seek, "(D)Z"),
    METHOD(setArrangement, "(J[D[I[F[F[D[Ljava/lang/String;)V"),
    METHOD(setBpm, "(JD)V"), METHOD(setTimeSignature, "(JII)V"), METHOD(setMetronome, "(Z)V"), METHOD(setClick, "(FIIZ)V"),
    METHOD(setLoop, "(ZDD)V"), METHOD(setMasterGain, "(JF)V"), METHOD(setInstrument, "(JII)V"),
    METHOD(setTrackMix, "(JIFFZZ)V"), METHOD(setRouting, "(JII[F)V"),
    METHOD(setFxChain, "(JIJ)V"), METHOD(setFxParam, "(JIIIF)V"),
    METHOD(fxRanges, "([F)V"), METHOD(loadNeural, "(JIILjava/lang/String;)Ljava/lang/String;"),
    METHOD(loadInstrument, "(ILjava/nio/ByteBuffer;)Ljava/lang/String;"),
    METHOD(loadSample, "(Ljava/lang/String;Z)Ljava/lang/String;"), METHOD(endStudy, "()V"), METHOD(dropSample, "(Ljava/lang/String;)V"),
    METHOD(waveform, "(Ljava/lang/String;)[F"), METHOD(setInput, "(ZI)Z"),
    METHOD(renderFlex, "(Ljava/lang/String;Ljava/lang/String;[D)Ljava/lang/String;"), METHOD(cancelFlex, "()V"),
    METHOD(transients, "(Ljava/lang/String;)[D"), METHOD(pitches, "(Ljava/lang/String;)[F"),
    METHOD(setMonitor, "(IIZ)V"),
    METHOD(startRecording, "([Ljava/lang/String;[I)Ljava/lang/String;"), METHOD(finishRecording, "()Ljava/lang/String;"),
    METHOD(createOffline, "()J"), METHOD(destroyOffline, "(J)V"), METHOD(renderOffline, "(JLjava/lang/String;DDZI[I[Ljava/lang/String;[F)Ljava/lang/String;"),
    METHOD(offlineProgress, "(J)F"), METHOD(cancelOffline, "(J)V"),
    METHOD(isPlaying, "()Z"), METHOD(position, "()D"), METHOD(lateness, "()D"), METHOD(takePeaks, "([F)V"), METHOD(readStats, "([D)V"), METHOD(readClock, "([D)Z"),
};
}  // namespace

// Explicit registration turns a Kotlin/C++ signature mismatch into a load-time failure.
extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass cls = env->FindClass("com/riffforge/audio/NativeEngine");
    if (!cls || env->RegisterNatives(cls, kMethods, std::size(kMethods)) != JNI_OK) return JNI_ERR;
    return JNI_VERSION_1_6;
}
