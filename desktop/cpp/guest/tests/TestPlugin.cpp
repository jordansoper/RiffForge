// Small plug-ins to test the host with, as CLAP and VST3 in one library. Each lets through what comes in, 64 frames
// late, times its gain. Those that play add a sine for the keys that are down.
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <string>

#include "clap/clap.h"
#include "pluginterfaces/base/ibstream.h"
#include "pluginterfaces/base/ipluginbase.h"
#include "pluginterfaces/vst/ivstaudioprocessor.h"
#include "pluginterfaces/vst/ivstcomponent.h"
#include "pluginterfaces/vst/ivsteditcontroller.h"
#include "pluginterfaces/vst/ivstevents.h"
#include "pluginterfaces/vst/ivstparameterchanges.h"

namespace {
constexpr int kLate = 64;
struct Sound {
    std::atomic<double> gain{1.0};
    bool plays = false;
    float line[2][kLate]{};
    int at = 0, key = -1;
    double phase = 0.0, rate = 48000.0, level = 0.0;
    void tick(float in0, float in1, float& l, float& r) {
        const float tone = key < 0 ? 0.f : static_cast<float>(level * std::sin(phase += 6.283185307179586 * 440.0 * std::pow(2.0, (key - 69) / 12.0) / rate));
        const auto g = static_cast<float>(gain.load());
        l = line[0][at] * g; r = line[1][at] * g;
        line[0][at] = in0 + tone; line[1][at] = in1 + tone;
        at = (at + 1) % kLate;
    }
    void on(int k, double v) { if (plays) key = k; level = v * 0.5; phase = 0.0; }
    void off(int k) { if (key == k || k < 0) key = -1; }
};

// --- CLAP ---
struct Test { clap_plugin_t plugin; const clap_host_t* host; Sound sound; };
Sound& of(const clap_plugin_t* p) { return static_cast<Test*>(p->plugin_data)->sound; }
void hear(Sound& s, const clap_event_header_t* e) {
    if (e->type == CLAP_EVENT_PARAM_VALUE) s.gain = reinterpret_cast<const clap_event_param_value_t*>(e)->value;
    else if (e->type == CLAP_EVENT_NOTE_ON) { const auto* n = reinterpret_cast<const clap_event_note_t*>(e); s.on(n->key, n->velocity); }
    else if (e->type == CLAP_EVENT_NOTE_OFF || e->type == CLAP_EVENT_NOTE_CHOKE) s.off(reinterpret_cast<const clap_event_note_t*>(e)->key);
}
const clap_plugin_params_t kParams{
    [](const clap_plugin_t*) -> uint32_t { return 1; },
    [](const clap_plugin_t*, uint32_t, clap_param_info_t* i) { *i = {}; i->id = 7; i->flags = CLAP_PARAM_IS_AUTOMATABLE; std::strcpy(i->name, "Gain"); std::strcpy(i->module, "Main"); i->min_value = 0; i->max_value = 2; i->default_value = 1; return true; },
    [](const clap_plugin_t* p, clap_id, double* v) { *v = of(p).gain; return true; },
    [](const clap_plugin_t*, clap_id, double v, char* s, uint32_t n) { std::snprintf(s, n, "x %.2f", v); return true; },
    [](const clap_plugin_t*, clap_id, const char*, double*) { return false; },
    [](const clap_plugin_t* p, const clap_input_events_t* in, const clap_output_events_t*) { for (uint32_t i = 0; i < in->size(in); ++i) hear(of(p), in->get(in, i)); }};
const clap_plugin_state_t kState{
    [](const clap_plugin_t* p, const clap_ostream_t* o) { const double g = of(p).gain; return o->write(o, &g, sizeof g) == sizeof g; },
    [](const clap_plugin_t* p, const clap_istream_t* i) { double g = 0; if (i->read(i, &g, sizeof g) != sizeof g) return false; of(p).gain = g; return true; }};
const clap_plugin_audio_ports_t kPorts{
    [](const clap_plugin_t*, bool) -> uint32_t { return 1; },
    [](const clap_plugin_t*, uint32_t, bool, clap_audio_port_info_t* i) { *i = {}; std::strcpy(i->name, "Main"); i->flags = CLAP_AUDIO_PORT_IS_MAIN; i->channel_count = 2; i->port_type = CLAP_PORT_STEREO; i->in_place_pair = CLAP_INVALID_ID; return true; }};
const clap_plugin_latency_t kLatency{[](const clap_plugin_t*) -> uint32_t { return kLate; }};
const char* const kEffect[] = {CLAP_PLUGIN_FEATURE_AUDIO_EFFECT, "utility", nullptr};
const char* const kPlays[] = {CLAP_PLUGIN_FEATURE_INSTRUMENT, nullptr};
const clap_plugin_descriptor_t kInfo[] = {{CLAP_VERSION, "com.riffforge.test.gain", "Test Gain", "RiffForge", "", "", "", "1.0", "", kEffect}, {CLAP_VERSION, "com.riffforge.test.tone", "Test Tone", "RiffForge", "", "", "", "1.0", "", kPlays}};
const clap_plugin_t* make(const clap_plugin_factory_t*, const clap_host_t* host, const char* id) {
    for (const auto& d : kInfo) if (!std::strcmp(d.id, id)) {
        auto* t = new Test{{}, host, {}};
        t->sound.plays = &d == &kInfo[1];
        t->plugin = {&d, t, [](const clap_plugin_t*) { return true; }, [](const clap_plugin_t* p) { delete static_cast<Test*>(p->plugin_data); },
            [](const clap_plugin_t* p, double rate, uint32_t, uint32_t) { of(p).rate = rate; return true; }, [](const clap_plugin_t*) {}, [](const clap_plugin_t*) { return true; }, [](const clap_plugin_t*) {}, [](const clap_plugin_t*) {},
            [](const clap_plugin_t* p, const clap_process_t* b) -> clap_process_status {
                auto& s = of(p);
                uint32_t e = 0;
                const uint32_t n = b->in_events->size(b->in_events);
                for (uint32_t i = 0; i < b->frames_count; ++i) {
                    for (; e < n && b->in_events->get(b->in_events, e)->time <= i; ++e) hear(s, b->in_events->get(b->in_events, e));
                    s.tick(b->audio_inputs[0].data32[0][i], b->audio_inputs[0].data32[1][i], b->audio_outputs[0].data32[0][i], b->audio_outputs[0].data32[1][i]);
                }
                return CLAP_PROCESS_CONTINUE;
            },
            [](const clap_plugin_t*, const char* id) -> const void* {
                if (!std::strcmp(id, CLAP_EXT_PARAMS)) return &kParams;
                if (!std::strcmp(id, CLAP_EXT_STATE)) return &kState;
                if (!std::strcmp(id, CLAP_EXT_AUDIO_PORTS)) return &kPorts;
                return !std::strcmp(id, CLAP_EXT_LATENCY) ? &kLatency : nullptr;
            }, [](const clap_plugin_t*) {}};
        return &t->plugin;
    }
    return nullptr;
}
const clap_plugin_factory_t kFactory{[](const clap_plugin_factory_t*) -> uint32_t { return 2; }, [](const clap_plugin_factory_t*, uint32_t i) { return &kInfo[i]; }, make};
}  // namespace
extern "C" CLAP_EXPORT const clap_plugin_entry_t clap_entry{CLAP_VERSION, [](const char*) { return true; }, [] {}, [](const char* id) -> const void* { return std::strcmp(id, CLAP_PLUGIN_FACTORY_ID) ? nullptr : &kFactory; }};

// --- VST3 ---
namespace {
using namespace Steinberg;
using namespace Steinberg::Vst;
const TUID kCid = INLINE_UID(0x52494646, 0x464F5247, 0x45544553, 0x54564933);
bool same(const TUID a, const TUID b) { return std::memcmp(a, b, sizeof(TUID)) == 0; }
void widen(const char* s, TChar* to) { while ((*to++ = static_cast<TChar>(*s++))) {} }

class TestVst final : public IComponent, public IAudioProcessor, public IEditController {
public:
    explicit TestVst(bool plays) { mSound.plays = plays; }
    tresult PLUGIN_API queryInterface(const TUID iid, void** to) override {
        *to = same(iid, IComponent_iid) || same(iid, FUnknown_iid) || same(iid, IPluginBase_iid) ? static_cast<void*>(static_cast<IComponent*>(this)) : same(iid, IAudioProcessor_iid) ? static_cast<void*>(static_cast<IAudioProcessor*>(this)) : same(iid, IEditController_iid) ? static_cast<void*>(static_cast<IEditController*>(this)) : nullptr;
        if (*to) ++mCount;
        return *to ? kResultOk : kNoInterface;
    }
    uint32 PLUGIN_API addRef() override { return static_cast<uint32>(++mCount); }
    uint32 PLUGIN_API release() override { const int n = --mCount; if (!n) delete this; return static_cast<uint32>(n); }
    tresult PLUGIN_API initialize(FUnknown*) override { return kResultOk; }
    tresult PLUGIN_API terminate() override { return kResultOk; }
    tresult PLUGIN_API getControllerClassId(TUID) override { return kNotImplemented; }
    tresult PLUGIN_API setIoMode(IoMode) override { return kNotImplemented; }
    int32 PLUGIN_API getBusCount(MediaType t, BusDirection d) override { return t == kAudio || d == kInput; }
    tresult PLUGIN_API getBusInfo(MediaType t, BusDirection d, int32, BusInfo& i) override { i.mediaType = t; i.direction = d; i.channelCount = t == kAudio ? 2 : 16; widen("Main", i.name); i.busType = kMain; i.flags = BusInfo::kDefaultActive; return kResultOk; }
    tresult PLUGIN_API getRoutingInfo(RoutingInfo&, RoutingInfo&) override { return kNotImplemented; }
    tresult PLUGIN_API activateBus(MediaType, BusDirection, int32, TBool) override { return kResultOk; }
    tresult PLUGIN_API setActive(TBool) override { return kResultOk; }
    tresult PLUGIN_API setState(IBStream* s) override { double g = 0; int32 n = 0; if (s->read(&g, sizeof g, &n) != kResultOk || n != sizeof g) return kResultFalse; mSound.gain = g; return kResultOk; }
    tresult PLUGIN_API getState(IBStream* s) override { double g = mSound.gain; return s->write(&g, sizeof g, nullptr); }
    tresult PLUGIN_API setBusArrangements(SpeakerArrangement*, int32, SpeakerArrangement*, int32) override { return kResultOk; }
    tresult PLUGIN_API getBusArrangement(BusDirection, int32, SpeakerArrangement& a) override { a = 3; return kResultOk; }
    tresult PLUGIN_API canProcessSampleSize(int32 s) override { return s == kSample32 ? kResultOk : kResultFalse; }
    uint32 PLUGIN_API getLatencySamples() override { return kLate; }
    tresult PLUGIN_API setupProcessing(ProcessSetup& s) override { mSound.rate = s.sampleRate; return kResultOk; }
    tresult PLUGIN_API setProcessing(TBool) override { return kResultOk; }
    tresult PLUGIN_API process(ProcessData& d) override {
        for (int32 i = 0; d.inputParameterChanges && i < d.inputParameterChanges->getParameterCount(); ++i) {
            auto* q = d.inputParameterChanges->getParameterData(i);
            int32 at; ParamValue v;
            if (q->getPoint(q->getPointCount() - 1, at, v) == kResultOk) mSound.gain = v * 2;
        }
        int32 e = 0;
        const int32 n = d.inputEvents ? d.inputEvents->getEventCount() : 0;
        for (int32 i = 0; i < d.numSamples; ++i) {
            for (Event x{}; e < n && d.inputEvents->getEvent(e, x) == kResultOk && x.sampleOffset <= i; ++e) { if (x.type == Event::kNoteOnEvent) mSound.on(x.noteOn.pitch, x.noteOn.velocity); else if (x.type == Event::kNoteOffEvent) mSound.off(x.noteOff.pitch); }
            mSound.tick(d.inputs[0].channelBuffers32[0][i], d.inputs[0].channelBuffers32[1][i], d.outputs[0].channelBuffers32[0][i], d.outputs[0].channelBuffers32[1][i]);
        }
        return kResultOk;
    }
    uint32 PLUGIN_API getTailSamples() override { return 0; }
    tresult PLUGIN_API setComponentState(IBStream*) override { return kResultOk; }
    int32 PLUGIN_API getParameterCount() override { return 1; }
    tresult PLUGIN_API getParameterInfo(int32, ParameterInfo& i) override { i = {}; i.id = 7; widen("Gain", i.title); i.defaultNormalizedValue = 0.5; i.flags = ParameterInfo::kCanAutomate; return kResultOk; }
    tresult PLUGIN_API getParamStringByValue(ParamID, ParamValue v, String128 s) override { char t[32]; std::snprintf(t, sizeof t, "x %.2f", v * 2); widen(t, s); return kResultOk; }
    tresult PLUGIN_API getParamValueByString(ParamID, TChar*, ParamValue&) override { return kNotImplemented; }
    ParamValue PLUGIN_API normalizedParamToPlain(ParamID, ParamValue v) override { return v * 2; }
    ParamValue PLUGIN_API plainParamToNormalized(ParamID, ParamValue v) override { return v / 2; }
    ParamValue PLUGIN_API getParamNormalized(ParamID) override { return mSound.gain / 2; }
    tresult PLUGIN_API setParamNormalized(ParamID, ParamValue v) override { mSound.gain = v * 2; return kResultOk; }
    tresult PLUGIN_API setComponentHandler(IComponentHandler*) override { return kResultOk; }
    IPlugView* PLUGIN_API createView(FIDString) override { return nullptr; }
private:
    std::atomic<int> mCount{1};
    Sound mSound;
};
class Factory final : public IPluginFactory2 {
public:
    tresult PLUGIN_API queryInterface(const TUID iid, void** to) override { const bool ok = same(iid, IPluginFactory_iid) || same(iid, IPluginFactory2_iid) || same(iid, FUnknown_iid); *to = ok ? this : nullptr; return ok ? kResultOk : kNoInterface; }
    uint32 PLUGIN_API addRef() override { return 1; }
    uint32 PLUGIN_API release() override { return 1; }
    tresult PLUGIN_API getFactoryInfo(PFactoryInfo* i) override { *i = {}; std::strcpy(i->vendor, "RiffForge"); return kResultOk; }
    int32 PLUGIN_API countClasses() override { return 2; }
    tresult PLUGIN_API getClassInfo(int32 n, PClassInfo* i) override { *i = {}; name(n, i->cid); i->cardinality = PClassInfo::kManyInstances; std::strcpy(i->category, kVstAudioEffectClass); std::strcpy(i->name, kNames[n]); return kResultOk; }
    tresult PLUGIN_API createInstance(FIDString cid, FIDString iid, void** to) override { TUID tone; name(1, tone); const bool plays = std::memcmp(cid, tone, sizeof(TUID)) == 0; if (!plays && std::memcmp(cid, kCid, sizeof(TUID)) != 0) return kNoInterface; auto* p = new TestVst(plays); const auto r = p->queryInterface(iid, to); p->release(); return r; }
    tresult PLUGIN_API getClassInfo2(int32 n, PClassInfo2* i) override { *i = {}; name(n, i->cid); std::strcpy(i->category, kVstAudioEffectClass); std::strcpy(i->name, kNames[n]); std::strcpy(i->subCategories, n ? "Instrument|Synth" : "Fx|Tools"); std::strcpy(i->version, "1.0"); return kResultOk; }
private:
    static constexpr const char* kNames[] = {"Test VST3 Gain", "Test VST3 Tone"};
    static void name(int32 n, TUID to) { std::memcpy(to, kCid, sizeof(TUID)); to[15] = static_cast<char>(to[15] + n); }
};
}  // namespace
extern "C" {
SMTG_EXPORT_SYMBOL IPluginFactory* PLUGIN_API GetPluginFactory() { static Factory f; return &f; }
SMTG_EXPORT_SYMBOL bool ModuleEntry(void*) { return true; }
SMTG_EXPORT_SYMBOL bool ModuleExit() { return true; }
SMTG_EXPORT_SYMBOL bool bundleEntry(void*) { return true; }
SMTG_EXPORT_SYMBOL bool bundleExit() { return true; }
}
