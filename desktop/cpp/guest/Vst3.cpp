// VST3 plug-ins. VST is a trademark of Steinberg Media Technologies GmbH.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <map>
#include <memory>
#include <stdexcept>
#include <unordered_map>

#include "Plugin.h"
#include "pluginterfaces/base/ibstream.h"
#include "pluginterfaces/base/ipluginbase.h"
#include "pluginterfaces/gui/iplugview.h"
#include "pluginterfaces/vst/ivstaudioprocessor.h"
#include "pluginterfaces/vst/ivstcomponent.h"
#include "pluginterfaces/vst/ivsteditcontroller.h"
#include "pluginterfaces/vst/ivstevents.h"
#include "pluginterfaces/vst/ivsthostapplication.h"
#include "pluginterfaces/vst/ivstmessage.h"
#include "pluginterfaces/vst/ivstmidicontrollers.h"
#include "pluginterfaces/vst/ivstparameterchanges.h"
#include "pluginterfaces/vst/ivstprocesscontext.h"
#include "pluginterfaces/vst/ivstunits.h"
#include "pluginterfaces/vst/vstspeaker.h"

namespace riff {
namespace {
using namespace Steinberg;
using namespace Steinberg::Vst;

bool same(const TUID a, const TUID b) { return std::memcmp(a, b, sizeof(TUID)) == 0; }

std::string narrow(const TChar* s, size_t most = 128) {
    std::string out;
    for (size_t i = 0; i < most && s[i]; ++i) {
        uint32_t c = static_cast<uint16_t>(s[i]);
        if (c >= 0xD800 && c < 0xDC00 && i + 1 < most && s[i + 1]) c = 0x10000 + ((c - 0xD800) << 10) + (static_cast<uint16_t>(s[++i]) - 0xDC00);
        if (c < 0x80) out += static_cast<char>(c);
        else if (c < 0x800) { out += static_cast<char>(0xC0 | c >> 6); out += static_cast<char>(0x80 | (c & 63)); }
        else if (c < 0x10000) { out += static_cast<char>(0xE0 | c >> 12); out += static_cast<char>(0x80 | (c >> 6 & 63)); out += static_cast<char>(0x80 | (c & 63)); }
        else { out += static_cast<char>(0xF0 | c >> 18); out += static_cast<char>(0x80 | (c >> 12 & 63)); out += static_cast<char>(0x80 | (c >> 6 & 63)); out += static_cast<char>(0x80 | (c & 63)); }
    }
    return out;
}
std::string hex(const TUID id) {
    std::string out;
    for (int i = 0; i < 16; ++i) { char s[3]; std::snprintf(s, sizeof s, "%02X", static_cast<unsigned>(static_cast<uint8_t>(id[i]))); out += s; }
    return out;
}

// Counts who holds an object. `I` are the interfaces it answers for.
template <typename... I> class Counted : public I... {
public:
    virtual ~Counted() = default;
    uint32 PLUGIN_API addRef() override { return static_cast<uint32>(++mCount); }
    uint32 PLUGIN_API release() override { const int n = --mCount; if (n == 0) delete this; return static_cast<uint32>(n); }
protected:
    template <typename T> bool give(const TUID want, const TUID mine, T* me, void** to) { if (!same(want, mine)) return false; addRef(); *to = me; return true; }
private:
    std::atomic<int> mCount{1};
};
// A reference that is given back.
template <typename T> class Ref {
public:
    Ref() = default;
    explicit Ref(T* p) : mP(p) {}
    Ref(const Ref&) = delete;
    Ref& operator=(const Ref&) = delete;
    Ref(Ref&& o) noexcept : mP(std::exchange(o.mP, nullptr)) {}
    Ref& operator=(Ref&& o) noexcept { std::swap(mP, o.mP); return *this; }
    ~Ref() { reset(); }
    void reset() { if (mP) std::exchange(mP, nullptr)->release(); }
    T* get() const { return mP; }
    T* operator->() const { return mP; }
    explicit operator bool() const { return mP != nullptr; }
    template <typename From> static Ref ask(From* from, const TUID iid) { void* p = nullptr; return from && from->queryInterface(iid, &p) == kResultOk ? Ref(static_cast<T*>(p)) : Ref(); }
private:
    T* mP = nullptr;
};

class Stream final : public Counted<IBStream> {
public:
    std::string data;
    Stream() = default;
    explicit Stream(std::string d) : data(std::move(d)) {}
    tresult PLUGIN_API queryInterface(const TUID iid, void** to) override { return give(iid, IBStream_iid, this, to) || give(iid, FUnknown_iid, this, to) ? kResultOk : (*to = nullptr, kNoInterface); }
    tresult PLUGIN_API read(void* to, int32 n, int32* got) override {
        const auto k = std::min<size_t>(static_cast<size_t>(std::max(n, 0)), data.size() - std::min(mAt, data.size()));
        std::memcpy(to, data.data() + std::min(mAt, data.size()), k); mAt += k;
        if (got) *got = static_cast<int32>(k);
        return kResultOk;
    }
    tresult PLUGIN_API write(void* from, int32 n, int32* put) override {
        const auto k = static_cast<size_t>(std::max(n, 0));
        if (mAt + k > data.size()) data.resize(mAt + k);
        std::memcpy(data.data() + mAt, from, k); mAt += k;
        if (put) *put = n;
        return kResultOk;
    }
    tresult PLUGIN_API seek(int64 to, int32 mode, int64* now) override {
        const int64 at = to + (mode == kIBSeekCur ? static_cast<int64>(mAt) : mode == kIBSeekEnd ? static_cast<int64>(data.size()) : 0);
        if (at < 0) return kInvalidArgument;
        mAt = static_cast<size_t>(at);
        if (now) *now = at;
        return kResultOk;
    }
    tresult PLUGIN_API tell(int64* at) override { *at = static_cast<int64>(mAt); return kResultOk; }
private:
    size_t mAt = 0;
};

// What the two halves of a plug-in send each other.
class Attributes final : public Counted<IAttributeList> {
public:
    tresult PLUGIN_API queryInterface(const TUID iid, void** to) override { return give(iid, IAttributeList_iid, this, to) || give(iid, FUnknown_iid, this, to) ? kResultOk : (*to = nullptr, kNoInterface); }
    tresult PLUGIN_API setInt(AttrID id, int64 v) override { mInts[id] = v; return kResultOk; }
    tresult PLUGIN_API getInt(AttrID id, int64& v) override { const auto i = mInts.find(id); if (i == mInts.end()) return kResultFalse; v = i->second; return kResultOk; }
    tresult PLUGIN_API setFloat(AttrID id, double v) override { mFloats[id] = v; return kResultOk; }
    tresult PLUGIN_API getFloat(AttrID id, double& v) override { const auto i = mFloats.find(id); if (i == mFloats.end()) return kResultFalse; v = i->second; return kResultOk; }
    tresult PLUGIN_API setString(AttrID id, const TChar* s) override { size_t n = 0; while (s[n]) ++n; mStrings[id].assign(s, s + n + 1); return kResultOk; }
    tresult PLUGIN_API getString(AttrID id, TChar* s, uint32 bytes) override {
        const auto i = mStrings.find(id); if (i == mStrings.end() || bytes < sizeof(TChar)) return kResultFalse;
        const auto n = std::min(i->second.size(), bytes / sizeof(TChar)); std::copy_n(i->second.data(), n, s); s[n - 1] = 0; return kResultOk;
    }
    tresult PLUGIN_API setBinary(AttrID id, const void* d, uint32 n) override { mBlobs[id].assign(static_cast<const char*>(d), n); return kResultOk; }
    tresult PLUGIN_API getBinary(AttrID id, const void*& d, uint32& n) override { const auto i = mBlobs.find(id); if (i == mBlobs.end()) return kResultFalse; d = i->second.data(); n = static_cast<uint32>(i->second.size()); return kResultOk; }
private:
    std::map<std::string, int64> mInts;
    std::map<std::string, double> mFloats;
    std::map<std::string, std::vector<TChar>> mStrings;
    std::map<std::string, std::string> mBlobs;
};
class Message final : public Counted<IMessage> {
public:
    tresult PLUGIN_API queryInterface(const TUID iid, void** to) override { return give(iid, IMessage_iid, this, to) || give(iid, FUnknown_iid, this, to) ? kResultOk : (*to = nullptr, kNoInterface); }
    FIDString PLUGIN_API getMessageID() override { return mId.c_str(); }
    void PLUGIN_API setMessageID(FIDString id) override { mId = id ? id : ""; }
    IAttributeList* PLUGIN_API getAttributes() override { return mList.get(); }
private:
    std::string mId;
    Ref<Attributes> mList{new Attributes};
};

class App final : public Counted<IHostApplication> {
public:
    tresult PLUGIN_API queryInterface(const TUID iid, void** to) override { return give(iid, IHostApplication_iid, this, to) || give(iid, FUnknown_iid, this, to) ? kResultOk : (*to = nullptr, kNoInterface); }
    tresult PLUGIN_API getName(String128 name) override { const char* me = "RiffForge"; int i = 0; for (; me[i]; ++i) name[i] = static_cast<TChar>(me[i]); name[i] = 0; return kResultOk; }
    tresult PLUGIN_API createInstance(TUID cid, TUID, void** to) override {
        if (same(cid, IMessage_iid)) { *to = static_cast<IMessage*>(new Message); return kResultOk; }
        if (same(cid, IAttributeList_iid)) { *to = static_cast<IAttributeList*>(new Attributes); return kResultOk; }
        *to = nullptr;
        return kNoInterface;
    }
};

// Lists of what happens in a block. They live as long as the plug-in, and take no memory while it plays.
class Queue final : public IParamValueQueue {
public:
    static constexpr int kPoints = 64;
    void begin(ParamID id) { mId = id; mCount = 0; }
    tresult PLUGIN_API queryInterface(const TUID iid, void** to) override { if (same(iid, IParamValueQueue_iid) || same(iid, FUnknown_iid)) { *to = this; return kResultOk; } *to = nullptr; return kNoInterface; }
    uint32 PLUGIN_API addRef() override { return 1; }
    uint32 PLUGIN_API release() override { return 1; }
    ParamID PLUGIN_API getParameterId() override { return mId; }
    int32 PLUGIN_API getPointCount() override { return mCount; }
    tresult PLUGIN_API getPoint(int32 i, int32& at, ParamValue& v) override { if (i < 0 || i >= mCount) return kInvalidArgument; at = mAt[static_cast<size_t>(i)]; v = mV[static_cast<size_t>(i)]; return kResultOk; }
    tresult PLUGIN_API addPoint(int32 at, ParamValue v, int32& index) override {
        if (mCount && mAt[static_cast<size_t>(mCount - 1)] == at) --mCount;
        if (mCount == kPoints) --mCount;  // the latest matters most
        index = mCount; mAt[static_cast<size_t>(mCount)] = at; mV[static_cast<size_t>(mCount++)] = v; return kResultOk;
    }
private:
    ParamID mId = 0;
    int mCount = 0;
    std::array<int32, kPoints> mAt{};
    std::array<ParamValue, kPoints> mV{};
};
class Turns final : public IParameterChanges {
public:
    Turns() : mQueues(256) {}
    void clear() { mCount = 0; }
    void add(ParamID id, int32 at, ParamValue v) { int32 i; if (auto* q = addParameterData(id, i)) q->addPoint(at, v, i); }
    tresult PLUGIN_API queryInterface(const TUID iid, void** to) override { if (same(iid, IParameterChanges_iid) || same(iid, FUnknown_iid)) { *to = this; return kResultOk; } *to = nullptr; return kNoInterface; }
    uint32 PLUGIN_API addRef() override { return 1; }
    uint32 PLUGIN_API release() override { return 1; }
    int32 PLUGIN_API getParameterCount() override { return mCount; }
    IParamValueQueue* PLUGIN_API getParameterData(int32 i) override { return i >= 0 && i < mCount ? &mQueues[static_cast<size_t>(i)] : nullptr; }
    IParamValueQueue* PLUGIN_API addParameterData(const ParamID& id, int32& index) override {
        for (index = 0; index < mCount; ++index) if (mQueues[static_cast<size_t>(index)].getParameterId() == id) return &mQueues[static_cast<size_t>(index)];
        if (mCount == static_cast<int>(mQueues.size())) return nullptr;
        auto& q = mQueues[static_cast<size_t>(mCount++)];
        q.begin(id);
        return &q;
    }
private:
    std::vector<Queue> mQueues;
    int mCount = 0;
};
class Notes final : public IEventList {
public:
    Notes() { mAll.reserve(Wire::kNotes * 2); }
    void clear() { mAll.clear(); }
    tresult PLUGIN_API queryInterface(const TUID iid, void** to) override { if (same(iid, IEventList_iid) || same(iid, FUnknown_iid)) { *to = this; return kResultOk; } *to = nullptr; return kNoInterface; }
    uint32 PLUGIN_API addRef() override { return 1; }
    uint32 PLUGIN_API release() override { return 1; }
    int32 PLUGIN_API getEventCount() override { return static_cast<int32>(mAll.size()); }
    tresult PLUGIN_API getEvent(int32 i, Vst::Event& e) override { if (i < 0 || i >= getEventCount()) return kInvalidArgument; e = mAll[static_cast<size_t>(i)]; return kResultOk; }
    tresult PLUGIN_API addEvent(Vst::Event& e) override { if (mAll.size() == mAll.capacity()) return kOutOfMemory; mAll.push_back(e); return kResultOk; }
private:
    std::vector<Vst::Event> mAll;
};

struct Module {
    desk::Library library;
    Ref<IPluginFactory> factory;
    explicit Module(const std::string& path) : library(path) {
#if defined(_WIN32)
        if (auto* f = reinterpret_cast<bool(PLUGIN_API*)()>(library.find("InitDll")); f && !f()) throw std::runtime_error("The plug-in would not start.");
#elif defined(__APPLE__)
        auto* f = reinterpret_cast<bool (*)(void*)>(library.find("bundleEntry"));
        if (!f || !f(library.bundle)) throw std::runtime_error("It is not a VST3 plug-in.");
#else
        auto* f = reinterpret_cast<bool (*)(void*)>(library.find("ModuleEntry"));
        if (!f || !f(library.handle)) throw std::runtime_error("It is not a VST3 plug-in.");
#endif
        auto* get = reinterpret_cast<IPluginFactory*(PLUGIN_API*)()>(library.find("GetPluginFactory"));
        if (get) factory = Ref<IPluginFactory>(get());
        if (!factory) throw std::runtime_error("There are no plug-ins in it.");
    }
    ~Module() {
        factory.reset();
#if defined(_WIN32)
        if (auto* f = reinterpret_cast<bool(PLUGIN_API*)()>(library.find("ExitDll"))) f();
#elif defined(__APPLE__)
        if (auto* f = reinterpret_cast<bool (*)()>(library.find("bundleExit"))) f();
#else
        if (auto* f = reinterpret_cast<bool (*)()>(library.find("ModuleExit"))) f();
#endif
    }
};

class Vst3Plugin;
#ifdef __linux__
using Frame = Counted<IPlugFrame, Linux::IRunLoop>;
#else
using Frame = Counted<IPlugFrame>;
#endif

class Vst3Plugin final : public Plugin {
public:
    Vst3Plugin(const std::string& path, const std::string& id) : mModule(path) {
        TUID cid{};
        if (id.size() != 32) throw std::runtime_error("The plug-in has no such part.");
        for (size_t i = 0; i < 16; ++i) cid[i] = static_cast<char>(std::stoi(id.substr(i * 2, 2), nullptr, 16));
        if (auto f3 = Ref<IPluginFactory3>::ask(mModule.factory.get(), IPluginFactory3_iid)) f3->setHostContext(mApp.get());
        void* p = nullptr;
        if (mModule.factory->createInstance(cid, IComponent_iid, &p) != kResultOk || !p) throw std::runtime_error("The plug-in would not start.");
        mComponent = Ref<IComponent>(static_cast<IComponent*>(p));
        if (mComponent->initialize(mApp.get()) != kResultOk) throw std::runtime_error("The plug-in would not start.");
        mProcessor = Ref<IAudioProcessor>::ask(mComponent.get(), IAudioProcessor_iid);
        if (!mProcessor) throw std::runtime_error("The plug-in makes no sound.");
        mController = Ref<IEditController>::ask(mComponent.get(), IEditController_iid);
        if (!mController) {
            TUID other{};
            p = nullptr;
            if (mComponent->getControllerClassId(other) == kResultOk && mModule.factory->createInstance(other, IEditController_iid, &p) == kResultOk && p) {
                mController = Ref<IEditController>(static_cast<IEditController*>(p));
                mApart = mController->initialize(mApp.get()) == kResultOk;
                if (!mApart) mController.reset();
            }
        }
        if (mController) {
            mHandler->owner = this;
            mController->setComponentHandler(mHandler.get());
            if (mApart) {
                mNear = Ref<IConnectionPoint>::ask(mComponent.get(), IConnectionPoint_iid);
                mFar = Ref<IConnectionPoint>::ask(mController.get(), IConnectionPoint_iid);
                if (mNear && mFar) { mNear->connect(mFar.get()); mFar->connect(mNear.get()); }
                Ref<Stream> s(new Stream);
                if (mComponent->getState(s.get()) == kResultOk) { s->seek(0, IBStream::kIBSeekSet, nullptr); mController->setComponentState(s.get()); }
            }
            if (auto map = Ref<IMidiMapping>::ask(mController.get(), IMidiMapping_iid))
                for (const auto& [cc, to] : {std::pair<int, int*>{kPitchBend, &mBend}, {kCtrlModWheel, &mMod}, {kCtrlSustainOnOff, &mSustain}})
                    if (ParamID param = 0; map->getMidiControllerAssignment(0, 0, static_cast<CtrlNumber>(cc), param) == kResultOk) { *to = static_cast<int>(mMapped.size()); mMapped.push_back(param); }
        }
        readParams();
    }
    ~Vst3Plugin() override {
        close(); stop();
        *mAlive = false;
        mHandler->owner = nullptr;
        if (mNear && mFar) { mNear->disconnect(mFar.get()); mFar->disconnect(mNear.get()); }
        mNear.reset(); mFar.reset();
        if (mController) { mController->setComponentHandler(nullptr); if (mApart) mController->terminate(); mController.reset(); }
        mProcessor.reset();
        mComponent->terminate();
        mComponent.reset();
    }

    void start(double rate, int block, bool offline) override {
        mRate = rate; mBlock = block;
        // Two channels everywhere, if it will.
        const int ins = mComponent->getBusCount(kAudio, kInput), outs = mComponent->getBusCount(kAudio, kOutput);
        std::vector<SpeakerArrangement> in(static_cast<size_t>(ins), SpeakerArr::kStereo), out(static_cast<size_t>(outs), SpeakerArr::kStereo);
        for (size_t i = 1; i < in.size(); ++i) mProcessor->getBusArrangement(kInput, static_cast<int32>(i), in[i]);
        for (size_t i = 1; i < out.size(); ++i) mProcessor->getBusArrangement(kOutput, static_cast<int32>(i), out[i]);
        mProcessor->setBusArrangements(in.data(), ins, out.data(), outs);
        ProcessSetup setup{offline ? kOffline : kRealtime, kSample32, block, rate};
        if (mProcessor->canProcessSampleSize(kSample32) != kResultOk || mProcessor->setupProcessing(setup) != kResultOk) throw std::runtime_error("The plug-in would not start at this sample rate.");
        mLines.clear(); mPointers.clear(); mIn.clear(); mOut.clear();
        size_t lines = 0;
        for (const bool input : {true, false}) for (int i = 0; i < (input ? ins : outs); ++i) {
            BusInfo info{};
            mComponent->getBusInfo(kAudio, input ? kInput : kOutput, i, info);
            SpeakerArrangement a = 0;
            const int channels = mProcessor->getBusArrangement(input ? kInput : kOutput, i, a) == kResultOk ? SpeakerArr::getChannelCount(a) : info.channelCount;
            AudioBusBuffers b{};
            b.numChannels = channels;
            (input ? mIn : mOut).push_back(b);
            lines += static_cast<size_t>(channels);
            mComponent->activateBus(kAudio, input ? kInput : kOutput, i, i == 0 || (info.flags & BusInfo::kDefaultActive) != 0);
        }
        mLines.assign(lines, std::vector<float>(static_cast<size_t>(block)));
        for (auto& l : mLines) mPointers.push_back(l.data());
        float** at = mPointers.data();
        for (auto* list : {&mIn, &mOut}) for (auto& b : *list) { b.channelBuffers32 = at; at += b.numChannels; }
        if (mComponent->getBusCount(kEvent, kInput) > 0) mComponent->activateBus(kEvent, kInput, 0, true);
        if (mComponent->setActive(true) != kResultOk) throw std::runtime_error("The plug-in would not start.");
        mMode = setup.processMode;
        mActive = true; mGoing = false;
    }
    void stop() override {
        if (!mActive) return;
        if (mGoing) mProcessor->setProcessing(false);
        mComponent->setActive(false);
        mActive = mGoing = false;
    }

    std::vector<Param> params() override {
        std::vector<Param> out;
        for (const auto& i : mInfo) out.push_back({i.id, narrow(i.title), group(i.unitId), static_cast<float>(mController->getParamNormalized(i.id)), static_cast<float>(i.defaultNormalizedValue), i.stepCount});
        return out;
    }
    std::string text(uint64_t id, double value) override {
        String128 s{};
        if (!mController || mController->getParamStringByValue(static_cast<ParamID>(id), value, s) != kResultOk) return std::to_string(value);
        std::string out = narrow(s);
        for (const auto& i : mInfo) if (i.id == id) if (const auto units = narrow(i.units); !units.empty() && out.find(units) == std::string::npos) out += " " + units;
        return out;
    }
    void set(uint64_t id, double value) override {
        if (mController) mController->setParamNormalized(static_cast<ParamID>(id), value);
        mChanges.push(id, value);
    }

    // Two halves, each with settings of its own: how long the first is, then both.
    std::string save() override {
        Ref<Stream> a(new Stream), b(new Stream);
        if (mComponent->getState(a.get()) != kResultOk) a->data.clear();
        if (mController && mApart && mController->getState(b.get()) != kResultOk) b->data.clear();
        const auto n = static_cast<uint32_t>(a->data.size());
        std::string out(4, '\0');
        for (int i = 0; i < 4; ++i) out[static_cast<size_t>(i)] = static_cast<char>(n >> (8 * i));
        return out + a->data + b->data;
    }
    void restore(const std::string& s) override {
        uint32_t n = 0;
        if (s.size() >= 4) for (int i = 0; i < 4; ++i) n |= static_cast<uint32_t>(static_cast<uint8_t>(s[static_cast<size_t>(i)])) << (8 * i);
        if (s.size() < 4 || n > s.size() - 4) throw std::runtime_error("The settings of the plug-in are damaged.");
        Ref<Stream> a(new Stream(s.substr(4, n))), b(new Stream(s.substr(4 + n)));
        if (n && mComponent->setState(a.get()) != kResultOk) throw std::runtime_error("The plug-in did not take its settings back.");
        if (mController) {
            if (n) { a->seek(0, IBStream::kIBSeekSet, nullptr); mController->setComponentState(a.get()); }
            if (!b->data.empty()) mController->setState(b.get());
        }
    }
    int latency() override { return static_cast<int>(std::min<uint32>(mProcessor->getLatencySamples(), 1u << 20)); }

    void process(Wire& w, const std::vector<uint64_t>& knobs) override {
        if (!mGoing) { mProcessor->setProcessing(true); mGoing = true; }
        mTurns.clear(); mNotes.clear(); mOutTurns.clear(); mOutNotes.clear();
        gather();
        for (int i = 0; i < w.notes; ++i) {
            const auto& n = w.note[i];
            const int32 at = std::clamp(n.frame, 0, w.frames - 1);
            Vst::Event e{};
            e.sampleOffset = at; e.ppqPosition = w.beat + at * w.bpm / (60.0 * mRate); e.flags = Vst::Event::kIsLive;
            switch (n.kind) {
                case WireNote::On: e.type = Vst::Event::kNoteOnEvent; e.noteOn = {0, static_cast<int16>(n.key), 0.f, n.value, 0, -1}; mNotes.addEvent(e); break;
                case WireNote::Off: e.type = Vst::Event::kNoteOffEvent; e.noteOff = {0, static_cast<int16>(n.key), n.value, -1, 0.f}; mNotes.addEvent(e); break;
                case WireNote::Bend: mapped(mBend, at, 0.5 + 0.5 * n.value); break;
                case WireNote::Mod: mapped(mMod, at, n.value); break;
                case WireNote::Sustain: mapped(mSustain, at, n.value); break;
                case WireNote::Hush: mapped(mSustain, at, 0.0); break;
                case WireNote::Knob: if (static_cast<size_t>(n.key) < knobs.size()) mTurns.add(static_cast<ParamID>(knobs[static_cast<size_t>(n.key)]), at, n.value); break;
                default: break;
            }
        }
        for (size_t k = 0; k < mIn.size(); ++k) {
            auto& b = mIn[k];
            b.silenceFlags = 0;
            for (int c = 0; c < b.numChannels; ++c) for (int i = 0; i < w.frames; ++i)
                b.channelBuffers32[c][i] = k ? 0.f : b.numChannels == 1 ? 0.5f * (w.sound[0][i] + w.sound[1][i]) : c < 2 ? w.sound[c][i] : 0.f;
        }
        run(w.frames, &w);
        if (mOut.empty() || mOut[0].numChannels == 0) { std::memset(w.sound, 0, sizeof w.sound); return; }
        for (int c = 0; c < 2; ++c) {
            const int from = std::min(c, mOut[0].numChannels - 1);
            if (mOut[0].silenceFlags >> from & 1) std::fill_n(w.sound[c], w.frames, 0.f);
            else std::copy_n(mOut[0].channelBuffers32[from], w.frames, w.sound[c]);
        }
    }
    void flush() override {
        if (!mGoing) { mProcessor->setProcessing(true); mGoing = true; }
        mTurns.clear(); mNotes.clear(); mOutTurns.clear(); mOutNotes.clear();
        gather();
        if (mTurns.getParameterCount()) run(0, nullptr);
    }

    bool hasPage() override {
        if (!mController) return false;
        if (!mPage) mPage = Ref<IPlugView>(mController->createView(ViewType::kEditor));
        return mPage && mPage->isPlatformTypeSupported(kPlatform) == kResultTrue;
    }
    bool open(Window& w, int& width, int& height, bool& resizes) override {
        if (!hasPage()) return false;
        mFrame = Ref<Page>(new Page);
        mFrame->owner = this;
        mPage->setFrame(mFrame.get());
        if (mPage->attached(w.view(), kPlatform) != kResultOk) { mPage->setFrame(nullptr); mPage.reset(); return false; }
        mOpen = true;
        if (ViewRect r; mPage->getSize(&r) == kResultOk && r.getWidth() > 0) { width = r.getWidth(); height = r.getHeight(); }
        resizes = mPage->canResize() == kResultTrue;
        if (resizes) w.dragged = [this](int& x, int& y) { ViewRect r(0, 0, x, y); if (mPage->checkSizeConstraint(&r) == kResultTrue) { x = r.getWidth(); y = r.getHeight(); } r = ViewRect(0, 0, x, y); mPage->onSize(&r); };
        return true;
    }
    void close() override {
        if (mOpen) { mPage->setFrame(nullptr); mPage->removed(); }
        mOpen = false;
        mPage.reset();
        if (mFrame) { mFrame->owner = nullptr; mFrame->clear(); }
        mFrame.reset();
    }

private:
#ifdef _WIN32
    static constexpr FIDString kPlatform = "HWND";
#elif defined(__APPLE__)
    static constexpr FIDString kPlatform = "NSView";
#else
    static constexpr FIDString kPlatform = "X11EmbedWindowID";
#endif

    // Hears what the page of the plug-in does.
    class Handler final : public Counted<IComponentHandler, IComponentHandler2> {
    public:
        Vst3Plugin* owner = nullptr;
        tresult PLUGIN_API queryInterface(const TUID iid, void** to) override {
            return give(iid, IComponentHandler_iid, static_cast<IComponentHandler*>(this), to) || give(iid, FUnknown_iid, static_cast<IComponentHandler*>(this), to) || give(iid, IComponentHandler2_iid, static_cast<IComponentHandler2*>(this), to) ? kResultOk : (*to = nullptr, kNoInterface);
        }
        tresult PLUGIN_API beginEdit(ParamID) override { return kResultOk; }
        tresult PLUGIN_API performEdit(ParamID id, ParamValue v) override { if (owner) { owner->mChanges.push(id, v); if (owner->flushWanted) owner->flushWanted(); if (owner->changed) owner->changed(id, v); } return kResultOk; }
        tresult PLUGIN_API endEdit(ParamID) override { if (owner && owner->dirty) owner->dirty(); return kResultOk; }
        tresult PLUGIN_API restartComponent(int32 flags) override {
            if (!owner) return kResultOk;
            owner->ask([flags](Vst3Plugin& p) {
                if (flags & (kReloadComponent | kIoChanged | kLatencyChanged) && p.restarting) p.restarting();
                if (flags & (kParamTitlesChanged | kReloadComponent)) p.readParams();
                if (flags & (kParamValuesChanged | kParamTitlesChanged | kReloadComponent) && p.paramsChanged) p.paramsChanged();
            });
            return kResultOk;
        }
        tresult PLUGIN_API setDirty(TBool on) override { if (on && owner && owner->dirty) owner->dirty(); return kResultOk; }
        tresult PLUGIN_API requestOpenEditor(FIDString) override { return kNotImplemented; }
        tresult PLUGIN_API startGroupEdit() override { return kResultOk; }
        tresult PLUGIN_API finishGroupEdit() override { return kResultOk; }
    };
    class Page final : public Frame {
    public:
        Vst3Plugin* owner = nullptr;
        tresult PLUGIN_API queryInterface(const TUID iid, void** to) override {
            if (give(iid, IPlugFrame_iid, static_cast<IPlugFrame*>(this), to) || give(iid, FUnknown_iid, static_cast<IPlugFrame*>(this), to)) return kResultOk;
#ifdef __linux__
            if (give(iid, Linux::IRunLoop_iid, static_cast<Linux::IRunLoop*>(this), to)) return kResultOk;
#endif
            *to = nullptr;
            return kNoInterface;
        }
        tresult PLUGIN_API resizeView(IPlugView* view, ViewRect* r) override {
            if (!owner || !r) return kResultFalse;
            if (owner->wantsSize) owner->wantsSize(r->getWidth(), r->getHeight());
            view->onSize(r);
            return kResultOk;
        }
#ifdef __linux__
        tresult PLUGIN_API registerEventHandler(Linux::IEventHandler* h, Linux::FileDescriptor fd) override { mAll.emplace_back(h, desk::watch(fd, [h, fd] { h->onFDIsSet(fd); })); return kResultOk; }
        tresult PLUGIN_API unregisterEventHandler(Linux::IEventHandler* h) override { return forget(h); }
        tresult PLUGIN_API registerTimer(Linux::ITimerHandler* h, Linux::TimerInterval ms) override { mAll.emplace_back(h, desk::every(std::max<int>(5, static_cast<int>(ms)), [h] { h->onTimer(); })); return kResultOk; }
        tresult PLUGIN_API unregisterTimer(Linux::ITimerHandler* h) override { return forget(h); }
        void clear() { for (const auto& [h, id] : mAll) desk::drop(id); mAll.clear(); }
    private:
        tresult forget(void* h) { bool any = false; std::erase_if(mAll, [&](const auto& x) { if (x.first != h) return false; desk::drop(x.second); return any = true; }); return any ? kResultOk : kInvalidArgument; }
        std::vector<std::pair<void*, int>> mAll;
#else
        void clear() {}
#endif
    };

    void ask(std::function<void(Vst3Plugin&)> f) { desk::post([this, alive = mAlive, f = std::move(f)] { if (*alive) f(*this); }); }
    void readParams() {
        mInfo.clear(); mUnits.clear();
        if (!mController) return;
        for (int32 i = 0, n = mController->getParameterCount(); i < n; ++i) {
            ParameterInfo p{};
            if (mController->getParameterInfo(i, p) != kResultOk || p.flags & (ParameterInfo::kIsReadOnly | ParameterInfo::kIsHidden)) continue;
            if (std::find(mMapped.begin(), mMapped.end(), p.id) != mMapped.end()) continue;  // stand-ins for the wheels
            mInfo.push_back(p);
        }
        if (auto u = Ref<IUnitInfo>::ask(mController.get(), IUnitInfo_iid))
            for (int32 i = 0, n = u->getUnitCount(); i < n; ++i) if (UnitInfo info{}; u->getUnitInfo(i, info) == kResultOk && info.id != kRootUnitId) mUnits[info.id] = narrow(info.name);
    }
    std::string group(UnitID id) const { const auto i = mUnits.find(id); return i == mUnits.end() ? "" : i->second; }
    void gather() { mChanges.take(mTaken); for (const auto& c : mTaken) mTurns.add(static_cast<ParamID>(c.id), 0, c.value); }
    void mapped(int which, int32 at, double v) { if (which >= 0) mTurns.add(mMapped[static_cast<size_t>(which)], at, v); }
    void run(int frames, const Wire* w) {
        ProcessContext time{};
        time.sampleRate = mRate;
        time.projectTimeSamples = w ? std::llround(w->beat * 60.0 / w->bpm * mRate) : 0;
        if (w) {
            time.state = ProcessContext::kProjectTimeMusicValid | ProcessContext::kTempoValid | ProcessContext::kTimeSigValid | ProcessContext::kBarPositionValid | ProcessContext::kContTimeValid | (w->playing ? ProcessContext::kPlaying : 0);
            time.projectTimeMusic = w->beat; time.barPositionMusic = w->bar; time.tempo = w->bpm;
            time.timeSigNumerator = w->numerator; time.timeSigDenominator = w->denominator;
            time.continousTimeSamples = mSteady;
        }
        mSteady += frames;
        ProcessData d{};
        d.processMode = mMode; d.symbolicSampleSize = kSample32; d.numSamples = frames;
        d.numInputs = frames ? static_cast<int32>(mIn.size()) : 0; d.numOutputs = frames ? static_cast<int32>(mOut.size()) : 0;
        d.inputs = frames ? mIn.data() : nullptr; d.outputs = frames ? mOut.data() : nullptr;
        d.inputParameterChanges = &mTurns; d.outputParameterChanges = &mOutTurns;
        d.inputEvents = &mNotes; d.outputEvents = &mOutNotes;
        d.processContext = &time;
        for (auto& b : mOut) b.silenceFlags = 0;
        mProcessor->process(d);
    }

    Module mModule;
    Ref<App> mApp{new App};
    Ref<Handler> mHandler{new Handler};
    Ref<IComponent> mComponent;
    Ref<IAudioProcessor> mProcessor;
    Ref<IEditController> mController;
    Ref<IConnectionPoint> mNear, mFar;
    Ref<IPlugView> mPage;
    Ref<Page> mFrame;
    bool mApart = false, mActive = false, mGoing = false, mOpen = false;
    std::shared_ptr<bool> mAlive = std::make_shared<bool>(true);
    std::vector<ParameterInfo> mInfo;
    std::unordered_map<UnitID, std::string> mUnits;
    std::vector<ParamID> mMapped;
    int mBend = -1, mMod = -1, mSustain = -1;
    double mRate = 48000;
    int mBlock = 256;
    int32 mMode = kRealtime;
    int64 mSteady = 0;
    Changes mChanges;
    std::vector<Changes::Change> mTaken;
    Turns mTurns, mOutTurns;
    Notes mNotes, mOutNotes;
    std::vector<std::vector<float>> mLines;
    std::vector<float*> mPointers;
    std::vector<AudioBusBuffers> mIn, mOut;
};

}  // namespace

std::vector<Found> listVst3(const std::string& path) {
    const Module m(path);
    PFactoryInfo who{};
    m.factory->getFactoryInfo(&who);
    const auto f2 = Ref<IPluginFactory2>::ask(m.factory.get(), IPluginFactory2_iid);
    std::vector<Found> out;
    for (int32 i = 0, n = m.factory->countClasses(); i < n; ++i) {
        PClassInfo info{};
        if (m.factory->getClassInfo(i, &info) != kResultOk || std::strcmp(info.category, kVstAudioEffectClass) != 0) continue;
        Found f{hex(info.cid), info.name, who.vendor, "", ""};
        if (PClassInfo2 more{}; f2 && f2->getClassInfo2(i, &more) == kResultOk) {
            if (more.vendor[0]) f.maker = more.vendor;
            f.version = more.version;
            std::string kinds = more.subCategories;
            f.instrument = kinds.find("Instrument") != std::string::npos;
            for (size_t at = 0; at < kinds.size() && f.kind.empty();) {
                const size_t end = std::min(kinds.find('|', at), kinds.size());
                const std::string k = kinds.substr(at, end - at);
                if (k != "Fx" && k != "Instrument") f.kind = k;
                at = end + 1;
            }
        }
        out.push_back(std::move(f));
    }
    return out;
}
std::unique_ptr<Plugin> loadVst3(const std::string& path, const std::string& id) { return std::make_unique<Vst3Plugin>(path, id); }

}  // namespace riff
