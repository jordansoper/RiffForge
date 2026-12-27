// Loads one VST3 effect without its window and finds out whether it could keep up with live audio.
// Built for x86-64 Windows, to be run on a phone under Wine and FEX. See README.md.
#define NOMINMAX
#include <windows.h>
#include <cpuid.h>
#include <immintrin.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <functional>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

#include "pluginterfaces/base/ipluginbase.h"
#include "pluginterfaces/vst/ivstaudioprocessor.h"
#include "pluginterfaces/vst/ivstcomponent.h"
#include "pluginterfaces/vst/ivsteditcontroller.h"
#include "pluginterfaces/vst/ivstmessage.h"
#include "pluginterfaces/vst/ivstprocesscontext.h"
#include "pluginterfaces/base/ibstream.h"
#include "public.sdk/source/vst/hosting/hostclasses.h"
#include "public.sdk/source/vst/hosting/parameterchanges.h"

using namespace Steinberg;
namespace fs = std::filesystem;

namespace {
constexpr double kRate = 48000.0;
constexpr int kSizes[] = {128, 256};
constexpr double kWarmUp = 2.0;            // seconds of sound that are reported apart from the rest
constexpr double kAccuracySeconds = 10.0;
constexpr double kAccuracyLimit = -80.0;   // dB, difference from the reference against the reference

struct Lengths { double flatOut, paced, knobs; };  // seconds of sound, for each block size
constexpr Lengths kQuick{20.0, 25.0, 15.0}, kFull{60.0, 600.0, 60.0};

fs::path gHome;     // where the exe is
HWND gWindow = nullptr, gText = nullptr, gQuick = nullptr, gLong = nullptr;
constexpr UINT kSay = WM_APP, kRun = WM_APP + 1, kDone = WM_APP + 2;
std::string gReport;  // written by whichever thread runs the test; there is only one
std::ofstream gFile;  // the same, kept up to date in case the plug-in crashes

std::string format(const char* f, ...) {
    char text[1024];
    va_list args;
    va_start(args, f);
    vsnprintf(text, sizeof text, f, args);
    va_end(args);
    return text;
}

void say(const std::string& line) {
    gReport += line + "\r\n";
    if (gFile.is_open()) (gFile << line << "\r\n").flush();
    printf("%s\n", line.c_str());
    fflush(stdout);
    if (gWindow) SendMessageW(gWindow, kSay, 0, 0);
}

// VST3 wants everything but process() on the thread that made the plug-in.
void onMain(const std::function<void()>& work) {
    if (!gWindow) { work(); return; }
    std::exception_ptr failed;
    std::function<void()> safe = [&] { try { work(); } catch (...) { failed = std::current_exception(); } };
    SendMessageW(gWindow, kRun, 0, reinterpret_cast<LPARAM>(&safe));
    if (failed) std::rethrow_exception(failed);
}

void need(bool ok, const char* what) { if (!ok) throw std::runtime_error(what); }

// ---- Time ----

int64_t ticks() { LARGE_INTEGER t; QueryPerformanceCounter(&t); return t.QuadPart; }
double usPerTick() { static const double us = [] { LARGE_INTEGER f; QueryPerformanceFrequency(&f); return 1e6 / static_cast<double>(f.QuadPart); }(); return us; }

// Sleeps, without spinning: an audio callback does not spin either. Finer than Sleep().
void sleepUntil(int64_t due) {
    using Delay = LONG(WINAPI*)(BOOLEAN, LARGE_INTEGER*);
    static const auto delay = reinterpret_cast<Delay>(reinterpret_cast<void*>(GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "NtDelayExecution")));
    for (int64_t left; (left = due - ticks()) > 0;) {
        LARGE_INTEGER t;
        t.QuadPart = -std::max<int64_t>(1, static_cast<int64_t>(static_cast<double>(left) * usPerTick() * 10.0));
        if (delay) delay(FALSE, &t); else Sleep(1);
    }
}

// ---- What this runs on ----

std::string cpuText(unsigned leaf, unsigned sub, bool vendorOrder = false) {
    unsigned r[4]{};
    __cpuid_count(leaf, sub, r[0], r[1], r[2], r[3]);
    char s[17]{};
    if (vendorOrder) memcpy(s, &r[1], 12); else memcpy(s, r, 16);
    return s;
}

bool describeMachine() {
    say(format("Date         %s", [] { SYSTEMTIME t; GetSystemTime(&t); return format("%04d-%02d-%02d %02d:%02d UTC", t.wYear, t.wMonth, t.wDay, t.wHour, t.wMinute); }().c_str()));
    using Version = const char*(__cdecl*)();
    const auto ntdll = GetModuleHandleW(L"ntdll.dll");
    const auto wine = reinterpret_cast<Version>(reinterpret_cast<void*>(GetProcAddress(ntdll, "wine_get_version")));
    const auto build = reinterpret_cast<Version>(reinterpret_cast<void*>(GetProcAddress(ntdll, "wine_get_build_id")));
    say(format("Wine         %s", wine ? (std::string(wine()) + (build ? std::string(" (") + build() + ")" : "")).c_str() : "none, this is Windows"));
    unsigned a = 0, b = 0, c = 0, d = 0;
    __cpuid(1, a, b, c, d);
    const std::string hypervisor = c >> 31 ? cpuText(0x40000000u, 0, true) : "";
    const bool fex = hypervisor.rfind("FEXIFEX", 0) == 0;
    if (fex) {
        __cpuid_count(0x40000001u, 0, a, b, c, d);
        say(format("Emulator     FEX %s%s", (cpuText(0x40000001u, 1) + cpuText(0x40000001u, 2)).c_str(), (a & 15) == 2 ? ", on ARM64" : ""));
    } else {
        say(format("Emulator     NOT FEX%s%s", hypervisor.empty() ? "" : ", says ", hypervisor.c_str()));
    }
    say(format("Processor    %s%s%s", cpuText(0x80000002u, 0).c_str(), cpuText(0x80000003u, 0).c_str(), cpuText(0x80000004u, 0).c_str()));
    say(format("Threads      %lu", GetActiveProcessorCount(ALL_PROCESSOR_GROUPS)));
    return fex;
}

// ---- The plug-in ----

// Holds the state while it goes from the processor to the controller.
class Memory : public IBStream {
public:
    tresult PLUGIN_API queryInterface(const TUID iid, void** obj) override {
        if (FUnknownPrivate::iidEqual(iid, IBStream::iid) || FUnknownPrivate::iidEqual(iid, FUnknown::iid)) { *obj = this; return kResultOk; }
        *obj = nullptr;
        return kNoInterface;
    }
    uint32 PLUGIN_API addRef() override { return 1; }
    uint32 PLUGIN_API release() override { return 1; }
    tresult PLUGIN_API read(void* to, int32 n, int32* done) override {
        const auto got = std::clamp<int64>(static_cast<int64>(mData.size()) - mAt, 0, std::max(n, 0));
        if (got > 0) memcpy(to, mData.data() + mAt, static_cast<size_t>(got));
        mAt += got;
        if (done) *done = static_cast<int32>(got);
        return kResultOk;
    }
    tresult PLUGIN_API write(void* from, int32 n, int32* done) override {
        if (n < 0) return kInvalidArgument;
        if (mData.size() < static_cast<size_t>(mAt + n)) mData.resize(static_cast<size_t>(mAt + n));
        if (n > 0) memcpy(mData.data() + mAt, from, static_cast<size_t>(n));
        mAt += n;
        if (done) *done = n;
        return kResultOk;
    }
    tresult PLUGIN_API seek(int64 by, int32 mode, int64* now) override {
        const int64 to = by + (mode == kIBSeekSet ? 0 : mode == kIBSeekCur ? mAt : static_cast<int64>(mData.size()));
        if (to < 0) return kInvalidArgument;
        mAt = to;
        if (now) *now = mAt;
        return kResultOk;
    }
    tresult PLUGIN_API tell(int64* now) override { if (!now) return kInvalidArgument; *now = mAt; return kResultOk; }
private:
    std::vector<char> mData;
    int64 mAt = 0;
};

class Plugin {
public:
    std::string name;
    std::vector<Vst::ParamID> knobs;

    explicit Plugin(const fs::path& module) {
        mModule = LoadLibraryExW(module.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
        if (!mModule) throw std::runtime_error(format("Windows error %lu while loading the plug-in", GetLastError()));
        if (auto init = symbol<bool(PLUGIN_API*)()>("InitDll")) need(init(), "InitDll failed");
        const auto get = symbol<IPluginFactory*(PLUGIN_API*)()>("GetPluginFactory");
        need(get != nullptr, "The file is not a VST3 plug-in");
        mFactory = owned(get());
        need(mFactory, "The plug-in gave no factory");
        if (FUnknownPtr<IPluginFactory3> f3(mFactory.get()); f3) f3->setHostContext(&mHost);

        PClassInfo info{};
        bool found = false;
        for (int32 i = 0; i < mFactory->countClasses() && !found; ++i)
            found = mFactory->getClassInfo(i, &info) == kResultOk && !strcmp(info.category, kVstAudioEffectClass);
        need(found, "The file holds no audio plug-in");
        name = info.name;
        Vst::IComponent* component = nullptr;
        need(mFactory->createInstance(info.cid, Vst::IComponent::iid, reinterpret_cast<void**>(&component)) == kResultOk && component, "The plug-in could not be made");
        mComponent = owned(component);
        need(mComponent->initialize(&mHost) == kResultOk, "The plug-in did not initialise");
        mProcessor = FUnknownPtr<Vst::IAudioProcessor>(mComponent.get());
        need(mProcessor, "The plug-in cannot process audio");

        mController = FUnknownPtr<Vst::IEditController>(mComponent.get());
        if (!mController) {
            TUID cid;
            Vst::IEditController* controller = nullptr;
            if (mComponent->getControllerClassId(cid) == kResultOk && mFactory->createInstance(cid, Vst::IEditController::iid, reinterpret_cast<void**>(&controller)) == kResultOk && controller) {
                mController = owned(controller);
                mOwnController = true;
                need(mController->initialize(&mHost) == kResultOk, "The controller did not initialise");
                FUnknownPtr<Vst::IConnectionPoint> one(mComponent.get()), two(mController.get());
                if (one && two) { one->connect(two); two->connect(one); }
            }
        }
        if (mController) {
            Memory state;
            if (mComponent->getState(&state) == kResultOk) { state.seek(0, IBStream::kIBSeekSet, nullptr); mController->setComponentState(&state); }
            for (int32 i = 0; i < mController->getParameterCount(); ++i) {
                Vst::ParameterInfo p{};
                constexpr int32 never = Vst::ParameterInfo::kIsReadOnly | Vst::ParameterInfo::kIsHidden | Vst::ParameterInfo::kIsBypass | Vst::ParameterInfo::kIsProgramChange;
                if (mController->getParameterInfo(i, p) == kResultOk && p.flags & Vst::ParameterInfo::kCanAutomate && !(p.flags & never)) knobs.push_back(p.id);
            }
        }

        need(mComponent->getBusCount(Vst::kAudio, Vst::kInput) > 0 && mComponent->getBusCount(Vst::kAudio, Vst::kOutput) > 0, "The plug-in is not an effect with an input and an output");
        Vst::SpeakerArrangement in = Vst::SpeakerArr::kStereo, out = Vst::SpeakerArr::kStereo;
        mProcessor->setBusArrangements(&in, 1, &out, 1);
        for (int dir : {Vst::kInput, Vst::kOutput}) {
            Vst::BusInfo bus{};
            need(mComponent->getBusInfo(Vst::kAudio, dir, 0, bus) == kResultOk && bus.channelCount == 2, "The plug-in is not stereo");
            mComponent->activateBus(Vst::kAudio, dir, 0, true);
        }
        mChanges.setMaxParameters(static_cast<int32>(knobs.size()));
    }
    ~Plugin() {
        sleep();
        if (mOwnController) {
            FUnknownPtr<Vst::IConnectionPoint> one(mComponent.get()), two(mController.get());
            if (one && two) { one->disconnect(two); two->disconnect(one); }
            mController->terminate();
        }
        mController = nullptr;
        mProcessor = nullptr;
        if (mComponent) mComponent->terminate();
        mComponent = nullptr;
        mFactory = nullptr;
        // The module stays: the process ends soon, and unloading is where plug-ins like to crash.
    }

    // Starts afresh, with nothing ringing.
    void wake(int block, bool offline) {
        sleep();
        Vst::ProcessSetup setup{offline ? Vst::kOffline : Vst::kRealtime, Vst::kSample32, block, kRate};
        need(mProcessor->setupProcessing(setup) == kResultOk, "The plug-in refused 48 kHz or the block size");
        need(mComponent->setActive(true) == kResultOk, "The plug-in could not be activated");
        mProcessor->setProcessing(true);
        mAwake = true;
        mContext = {};
        mContext.sampleRate = kRate;
        mContext.tempo = 120.0;
        mContext.timeSigNumerator = mContext.timeSigDenominator = 4;
    }
    void sleep() {
        if (!mAwake) return;
        mProcessor->setProcessing(false);
        mComponent->setActive(false);
        mAwake = false;
    }
    uint32 latency() const { return mProcessor->getLatencySamples(); }

    void turn(Vst::ParamID id, double to) {
        int32 at = 0;
        if (auto* queue = mChanges.addParameterData(id, at)) queue->addPoint(0, to, at);
    }
    bool process(float* const* in, float* const* out, int n) {
        Vst::AudioBusBuffers from{}, to{};
        from.numChannels = to.numChannels = 2;
        from.channelBuffers32 = const_cast<float**>(in);
        to.channelBuffers32 = const_cast<float**>(out);
        mContext.state = Vst::ProcessContext::kPlaying | Vst::ProcessContext::kTempoValid | Vst::ProcessContext::kTimeSigValid | Vst::ProcessContext::kProjectTimeMusicValid;
        mContext.projectTimeMusic = static_cast<double>(mContext.projectTimeSamples) / kRate * 2.0;
        Vst::ProcessData data;
        data.processMode = Vst::kRealtime;
        data.symbolicSampleSize = Vst::kSample32;
        data.numSamples = n;
        data.numInputs = data.numOutputs = 1;
        data.inputs = &from;
        data.outputs = &to;
        data.inputParameterChanges = &mChanges;
        data.outputParameterChanges = &mSaid;
        data.processContext = &mContext;
        const bool ok = mProcessor->process(data) == kResultOk;
        mContext.projectTimeSamples += n;
        mChanges.clearQueue();
        mSaid.clearQueue();
        return ok;
    }

private:
    template <class F> F symbol(const char* s) const { return reinterpret_cast<F>(reinterpret_cast<void*>(GetProcAddress(mModule, s))); }

    HMODULE mModule = nullptr;
    Vst::HostApplication mHost;
    IPtr<IPluginFactory> mFactory;
    IPtr<Vst::IComponent> mComponent;
    IPtr<Vst::IAudioProcessor> mProcessor;
    IPtr<Vst::IEditController> mController;
    bool mOwnController = false, mAwake = false;
    Vst::ProcessContext mContext{};
    Vst::ParameterChanges mChanges, mSaid;
};

// ---- The sound that goes in ----

// Plucks of noise that die away, the same to the last bit on every machine: only integers, products and sums.
class Source {
public:
    void next(float* l, float* r, int n) {
        for (int i = 0; i < n; ++i, ++mAt) {
            if (mAt % 24000 == 0) mLevel = 0.5f;
            l[i] = noise() * mLevel;
            r[i] = noise() * mLevel;
            mLevel *= 0.9997f;
        }
    }
private:
    float noise() { mSeed = mSeed * 1664525u + 1013904223u; return static_cast<float>(static_cast<int32_t>(mSeed) >> 8) * (1.f / 8388608.f); }
    uint32_t mSeed = 1;
    int64_t mAt = 0;
    float mLevel = 0.f;
};

struct Buffers {
    explicit Buffers(int n) : data(static_cast<size_t>(n) * 4), in{&data[0], &data[static_cast<size_t>(n)]}, out{in[1] + n, in[1] + 2 * n} {}
    std::vector<float> data;
    float *in[2], *out[2];
};

void prepareThread() {
    _mm_setcsr(_mm_getcsr() | 0x8040);  // denormals as zero, as every host has it
    SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_TIME_CRITICAL);
}

// ---- Step 1: is it right? ----

uint64_t fingerprint(const fs::path& file) {
    std::ifstream in(file, std::ios::binary);
    uint64_t h = 14695981039346656037ull;
    std::vector<char> part(1 << 16);
    while (in.read(part.data(), static_cast<std::streamsize>(part.size())), in.gcount() > 0)
        for (std::streamsize i = 0; i < in.gcount(); ++i) h = (h ^ static_cast<uint8_t>(part[static_cast<size_t>(i)])) * 1099511628211ull;
    return h;
}

enum class Verdict { Pass, Fail, Unknown };
const char* text(Verdict v) { return v == Verdict::Pass ? "PASS" : v == Verdict::Fail ? "FAIL" : "NOT KNOWN"; }

Verdict accuracy(Plugin& plugin, const fs::path& module, bool writeReference) {
    constexpr int block = 128;
    onMain([&] { plugin.wake(block, false); });
    Buffers b(block);
    Source source;
    std::vector<float> heard;
    heard.reserve(static_cast<size_t>(kAccuracySeconds * kRate) * 2 + block * 2);
    for (int64_t at = 0; at < static_cast<int64_t>(kAccuracySeconds * kRate); at += block) {
        source.next(b.in[0], b.in[1], block);
        need(plugin.process(b.in, b.out, block), "process() reported an error");
        for (int i = 0; i < block; ++i) { heard.push_back(b.out[0][i]); heard.push_back(b.out[1][i]); }
    }
    double power = 0.0;
    for (float x : heard) { need(std::isfinite(x), "The output is not a number"); power += static_cast<double>(x) * x; }
    say(format("  Output level %.1f dBFS RMS", 10.0 * std::log10(power / static_cast<double>(heard.size()) + 1e-30)));
    need(power > 0.0, "The output is silent");

    const uint64_t id = fingerprint(module), count = heard.size();
    const auto file = gHome / "reference.f32";
    if (writeReference) {
        std::ofstream out(file, std::ios::binary);
        out.write(reinterpret_cast<const char*>(&id), 8).write(reinterpret_cast<const char*>(&count), 8);
        out.write(reinterpret_cast<const char*>(heard.data()), static_cast<std::streamsize>(count * sizeof(float)));
        need(out.good(), "The reference could not be written");
        say("  Reference written");
        return Verdict::Unknown;
    }
    std::ifstream in(file, std::ios::binary);
    uint64_t theirId = 0, theirCount = 0;
    in.read(reinterpret_cast<char*>(&theirId), 8).read(reinterpret_cast<char*>(&theirCount), 8);
    std::vector<float> ref(heard.size());
    if (!in || theirId != id || theirCount != count || !in.read(reinterpret_cast<char*>(ref.data()), static_cast<std::streamsize>(count * sizeof(float)))) {
        say("  No reference from a PC for this plug-in, so the sound was not compared");
        return Verdict::Unknown;
    }
    double off = 0.0, theirs = 0.0, worst = 0.0;
    size_t same = 0;
    for (size_t i = 0; i < ref.size(); ++i) {
        const double e = static_cast<double>(heard[i]) - ref[i];
        off += e * e; theirs += static_cast<double>(ref[i]) * ref[i]; worst = std::max(worst, std::fabs(e));
        same += heard[i] == ref[i];
    }
    const double db = 10.0 * std::log10((off + 1e-30) / (theirs + 1e-30));
    if (off == 0.0) say("  Identical to the PC, bit for bit");
    else say(format("  Difference from the PC %.1f dB, worst sample %.2g, %.1f%% of samples identical", db, worst, 100.0 * static_cast<double>(same) / static_cast<double>(count)));
    return db <= kAccuracyLimit ? Verdict::Pass : Verdict::Fail;
}

// ---- Steps 2 to 4: is it in time? ----

struct Timing { std::vector<float> spent, woke; std::vector<uint8_t> missed; double block = 0.0; };

double at(const std::vector<float>& sorted, double share) {
    return sorted.empty() ? 0.0 : sorted[std::min(sorted.size() - 1, static_cast<size_t>(std::ceil(share * static_cast<double>(sorted.size()))) - (share > 0.0 ? 1 : 0))];
}

// `paced`: a block becomes available every `block` samples of real time, and has to be done before the next one,
// as it would between two audio callbacks one block apart. Else as fast as possible.
Timing run(Plugin& plugin, int block, double seconds, bool paced, bool turning) {
    onMain([&] { plugin.wake(block, false); });
    const auto blocks = static_cast<size_t>((seconds + kWarmUp) * kRate / block);
    Timing t;
    t.block = 1e6 * block / kRate;
    t.spent.assign(blocks, 0.f); t.woke.assign(blocks, 0.f); t.missed.assign(blocks, 0);
    std::exception_ptr failed;
    std::thread([&] {
        try {
            prepareThread();
            Buffers b(block);
            Source source;
            const double period = t.block / usPerTick();
            int64_t start = ticks() + static_cast<int64_t>(20000.0 / usPerTick());
            size_t first = 0, turned = 0;  // `first`: the block that `start` belongs to
            const size_t every = std::max<size_t>(1, static_cast<size_t>(0.05 * kRate / block));
            uint32_t seed = 7;
            for (size_t i = 0; i < blocks; ++i) {
                source.next(b.in[0], b.in[1], block);
                if (turning && !plugin.knobs.empty() && i % every == 0) {
                    seed = seed * 1664525u + 1013904223u;
                    plugin.turn(plugin.knobs[turned++ % plugin.knobs.size()], (seed >> 8) / 16777215.0);
                }
                int64_t due = 0;
                if (paced) { due = start + static_cast<int64_t>(period * static_cast<double>(i - first)); sleepUntil(due); }
                const int64_t from = ticks();
                need(plugin.process(b.in, b.out, block), "process() reported an error");
                const int64_t to = ticks();
                t.spent[i] = static_cast<float>(static_cast<double>(to - from) * usPerTick());
                if (paced) {
                    t.woke[i] = static_cast<float>(static_cast<double>(from - due) * usPerTick());
                    t.missed[i] = static_cast<double>(to - due) > period;
                    // Far behind, a real stream has dropped out and goes on from now.
                    if (static_cast<double>(to - due) > 4.0 * period) { start = to; first = i + 1; }
                }
            }
        } catch (...) { failed = std::current_exception(); }
    }).join();
    if (failed) std::rethrow_exception(failed);
    return t;
}

struct Summary { double p999 = 0.0; size_t missed = 0, tooMuchWork = 0, blocks = 0; };

Summary report(const char* title, const Timing& t, int block, bool paced) {
    const auto warm = std::min(t.spent.size(), static_cast<size_t>(kWarmUp * kRate / block));
    std::vector<float> spent(t.spent.begin() + static_cast<std::ptrdiff_t>(warm), t.spent.end()), woke(t.woke.begin() + static_cast<std::ptrdiff_t>(warm), t.woke.end());
    const auto early = std::count(t.missed.begin(), t.missed.begin() + static_cast<std::ptrdiff_t>(warm), 1);
    Summary s;
    s.missed = static_cast<size_t>(std::count(t.missed.begin() + static_cast<std::ptrdiff_t>(warm), t.missed.end(), 1));
    s.blocks = spent.size();
    s.tooMuchWork = static_cast<size_t>(std::count_if(spent.begin(), spent.end(), [&](float x) { return x > t.block; }));
    double sum = 0.0;
    for (float x : spent) sum += x;
    std::sort(spent.begin(), spent.end());
    std::sort(woke.begin(), woke.end());
    s.p999 = at(spent, 0.999);
    say(format("  %s, %d frames (%.0f us each), %zu blocks", title, block, t.block, s.blocks));
    say(format("    Work, us    mean %.0f  median %.0f  99%% %.0f  99.9%% %.0f  worst %.0f", sum / static_cast<double>(std::max<size_t>(1, s.blocks)), at(spent, 0.5), at(spent, 0.99), s.p999, at(spent, 1.0)));
    say(format("    Load        mean %.1f%%  99.9%% %.1f%%  worst %.1f%%", 100.0 * sum / static_cast<double>(std::max<size_t>(1, s.blocks)) / t.block, 100.0 * s.p999 / t.block, 100.0 * at(spent, 1.0) / t.block));
    if (paced) {
        say(format("    Woken late  median %.0f  99.9%% %.0f  worst %.0f us", at(woke, 0.5), at(woke, 0.999), at(woke, 1.0)));
        // The rest were woken late or held up by the block before, which says more about the system than the plug-in.
        say(format("    Missed      %zu of %zu, %zu of them by work alone; %d more while warming up", s.missed, s.blocks, s.tooMuchWork, static_cast<int>(early)));
    }
    say(format("    First block %.0f us, worst of the first %.0f s %.0f us", t.spent.empty() ? 0.f : t.spent[0], kWarmUp, warm ? *std::max_element(t.spent.begin(), t.spent.begin() + static_cast<std::ptrdiff_t>(warm)) : 0.f));
    return s;
}

// ---- All of it ----

fs::path findModule(const fs::path& given) {
    const auto isPlugin = [](const fs::path& p) { auto e = p.extension().wstring(); for (auto& c : e) c = static_cast<wchar_t>(towlower(c)); return e == L".vst3"; };
    const auto inside = [&](const fs::path& p) -> fs::path {
        if (!fs::is_directory(p)) return p;
        const auto dir = p / "Contents" / "x86_64-win";
        if (fs::is_directory(dir)) for (const auto& e : fs::directory_iterator(dir)) if (isPlugin(e.path())) return e.path();
        throw std::runtime_error("The plug-in has no 64-bit Windows part (Contents\\x86_64-win)");
    };
    if (!given.empty()) return inside(given);
    std::vector<fs::path> found;
    if (fs::is_directory(gHome / "plugin")) for (const auto& e : fs::directory_iterator(gHome / "plugin")) if (isPlugin(e.path())) found.push_back(e.path());
    need(!found.empty(), "There is no .vst3 in the folder \"plugin\" beside this program");
    std::sort(found.begin(), found.end());
    return inside(found[0]);
}

int test(const Lengths& lengths, const char* kind, const fs::path& given, bool writeReference) {
    gReport.clear();
    int code = 1;
    SYSTEMTIME t;
    GetSystemTime(&t);
    const auto file = gHome / format("results-%04d%02d%02d-%02d%02d%02d.txt", t.wYear, t.wMonth, t.wDay, t.wHour, t.wMinute, t.wSecond);
    if (!writeReference) gFile.open(file, std::ios::binary);
    try {
        say(format("RiffForge VST phone test 1, %s", kind));
        say("");
        const bool fex = describeMachine();
        const auto module = findModule(given);
        Plugin* plugin = nullptr;
        const int64_t before = ticks();
        onMain([&] { plugin = new Plugin(module); });
        struct Free { Plugin*& p; ~Free() { try { onMain([&] { delete p; }); } catch (...) {} } } free{plugin};
        say(format("Plug-in      %s, loaded in %.0f ms, %zu knobs", plugin->name.c_str(), static_cast<double>(ticks() - before) * usPerTick() / 1000.0, plugin->knobs.size()));
        say("");

        say("1. The sound");
        Verdict sound = Verdict::Unknown;
        std::exception_ptr failed;
        std::thread([&] { try { prepareThread(); sound = accuracy(*plugin, module, writeReference); } catch (...) { failed = std::current_exception(); } }).join();
        if (failed) std::rethrow_exception(failed);
        if (writeReference) return 0;

        bool fast = true, steady = true, turned = true;
        size_t lost = 0, lostToWork = 0;
        say(""); say("2. Speed, as fast as it goes");
        for (int n : kSizes) { const auto t = run(*plugin, n, lengths.flatOut, false, false); fast &= report("Flat out", t, n, false).p999 < 0.5 * t.block; }
        say(""); say("3. In real time, one block ahead of when it is needed");
        for (int n : kSizes) {
            say(format("  Running for %.0f s...", lengths.paced));
            const auto t = run(*plugin, n, lengths.paced, true, false);
            const auto s = report("Real time", t, n, true);
            fast &= s.p999 < 0.5 * t.block;
            steady &= s.missed == 0;
            lost += s.missed; lostToWork += s.tooMuchWork;
        }
        say(""); say("4. In real time, while knobs jump 20 times a second");
        for (int n : kSizes) { const auto s = report("Knobs", run(*plugin, n, lengths.knobs, true, true), n, true); turned &= static_cast<double>(s.missed) <= 0.001 * static_cast<double>(s.blocks); }
        say("");
        say("RESULT");
        say(format("  %s  1. Sounds as on a PC (difference under %.0f dB)", text(sound), kAccuracyLimit));
        say(format("  %s  2. 99.9%% of blocks need less than half their time", fast ? "PASS" : "FAIL"));
        say(format("  %s  3. No missed blocks in real time", steady ? "PASS" : "FAIL"));
        if (!steady) say(format("        %zu missed, %zu of them because the plug-in alone took too long", lost, lostToWork));
        say(format("  %s  4. At most 1 in 1000 missed with knobs moving", plugin->knobs.empty() ? "NOT KNOWN" : turned ? "PASS" : "FAIL"));
        if (!fex) say("  This did NOT run under FEX, so it says nothing about FEX.");
        code = sound != Verdict::Fail && fast && steady && turned ? 0 : 2;
    } catch (const std::exception& e) {
        say(""); say(std::string("STOPPED: ") + e.what());
    }
    const bool saved = gFile.is_open() && gFile.good();
    if (gFile.is_open()) gFile.close();
    say("");
    if (!writeReference) say(saved ? "Saved as " + file.filename().string() + ", beside this program" : "The results could NOT be saved. Take a screenshot.");
    return code;
}

LONG WINAPI onCrash(EXCEPTION_POINTERS* e) {
    const auto where = e->ExceptionRecord->ExceptionAddress;
    HMODULE module = nullptr;
    wchar_t path[1024]{};
    if (GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT, static_cast<LPCWSTR>(where), &module)) GetModuleFileNameW(module, path, 1024);
    if (gFile.is_open()) (gFile << format("CRASHED: %08lx in %s at +%llx\r\n", e->ExceptionRecord->ExceptionCode, fs::path(path).filename().string().c_str(),
                                         static_cast<unsigned long long>(static_cast<char*>(where) - reinterpret_cast<char*>(module)))).flush();
    return EXCEPTION_CONTINUE_SEARCH;
}

// ---- The window ----

void start(const Lengths& lengths, const char* kind) {
    EnableWindow(gQuick, FALSE);
    EnableWindow(gLong, FALSE);
    std::thread([&lengths, kind] { test(lengths, kind, {}, false); PostMessageW(gWindow, kDone, 0, 0); }).detach();
}

LRESULT CALLBACK onMessage(HWND window, UINT message, WPARAM w, LPARAM l) {
    switch (message) {
        case WM_SIZE: {
            const int width = LOWORD(l), height = HIWORD(l), bar = 56;
            MoveWindow(gQuick, 0, 0, width / 2, bar, TRUE);
            MoveWindow(gLong, width / 2, 0, width - width / 2, bar, TRUE);
            MoveWindow(gText, 0, bar, width, std::max(0, height - bar), TRUE);
            return 0;
        }
        case WM_COMMAND:
            if (reinterpret_cast<HWND>(l) == gQuick) start(kQuick, "quick");
            if (reinterpret_cast<HWND>(l) == gLong) start(kFull, "full");
            return 0;
        case kSay:
            SetWindowTextA(gText, gReport.c_str());
            SendMessageW(gText, EM_SETSEL, static_cast<WPARAM>(gReport.size()), static_cast<LPARAM>(gReport.size()));
            SendMessageW(gText, EM_SCROLLCARET, 0, 0);
            return 0;
        case kRun: (*reinterpret_cast<std::function<void()>*>(l))(); return 0;
        case kDone: EnableWindow(gQuick, TRUE); EnableWindow(gLong, TRUE); return 0;
        case WM_CLOSE: ExitProcess(0);
        default: return DefWindowProcW(window, message, w, l);
    }
}

int window() {
    WNDCLASSW c{};
    c.lpfnWndProc = onMessage;
    c.hInstance = GetModuleHandleW(nullptr);
    c.lpszClassName = L"RiffForgeVstTest";
    c.hCursor = LoadCursorW(nullptr, reinterpret_cast<LPCWSTR>(IDC_ARROW));
    RegisterClassW(&c);
    const HWND w = CreateWindowW(c.lpszClassName, L"RiffForge VST phone test", WS_OVERLAPPEDWINDOW, 0, 0, 900, 640, nullptr, nullptr, c.hInstance, nullptr);
    gQuick = CreateWindowW(L"BUTTON", L"Quick test (about 2 min)", WS_CHILD | WS_VISIBLE, 0, 0, 0, 0, w, nullptr, c.hInstance, nullptr);
    gLong = CreateWindowW(L"BUTTON", L"Full test (about 23 min)", WS_CHILD | WS_VISIBLE, 0, 0, 0, 0, w, nullptr, c.hInstance, nullptr);
    gText = CreateWindowW(L"EDIT", L"Tap a test. Keep this app in front and the screen on until RESULT appears.",
                          WS_CHILD | WS_VISIBLE | WS_VSCROLL | ES_MULTILINE | ES_READONLY, 0, 0, 0, 0, w, nullptr, c.hInstance, nullptr);
    const auto font = CreateFontW(-16, 0, 0, 0, FW_NORMAL, 0, 0, 0, DEFAULT_CHARSET, 0, 0, 0, FIXED_PITCH | FF_MODERN, L"Courier New");
    for (HWND h : {gQuick, gLong, gText}) SendMessageW(h, WM_SETFONT, reinterpret_cast<WPARAM>(font), TRUE);
    gWindow = w;
    ShowWindow(w, SW_SHOWMAXIMIZED);
    for (MSG m; GetMessageW(&m, nullptr, 0, 0) > 0;) { TranslateMessage(&m); DispatchMessageW(&m); }
    return 0;
}
}  // namespace

// Without arguments: a window. With: --reference, or --seconds FLATOUT PACED KNOBS, and --plugin PATH.
int wmain(int argc, wchar_t** argv) {
    wchar_t self[4096];
    GetModuleFileNameW(nullptr, self, 4096);
    gHome = fs::path(self).parent_path();
    SetUnhandledExceptionFilter(onCrash);
    if (argc < 2) { if (const HWND console = GetConsoleWindow()) ShowWindow(console, SW_HIDE); return window(); }
    bool reference = false;
    Lengths lengths = kQuick;
    fs::path plugin;
    for (int i = 1; i < argc; ++i) {
        const std::wstring a = argv[i];
        if (a == L"--reference") reference = true;
        else if (a == L"--plugin" && i + 1 < argc) plugin = argv[++i];
        else if (a == L"--seconds" && i + 3 < argc) { lengths = {wcstod(argv[i + 1], nullptr), wcstod(argv[i + 2], nullptr), wcstod(argv[i + 3], nullptr)}; i += 3; }
        else { printf("--reference | --seconds FLATOUT PACED KNOBS | --plugin PATH\n"); return 1; }
    }
    return test(lengths, "from the command line", plugin, reference);
}
