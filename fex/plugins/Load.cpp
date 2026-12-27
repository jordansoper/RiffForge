// Two plug-ins that work about as hard as ones people use, to measure what running them on Android costs: a synth of
// sixteen voices with three saws and a filter each, and a reverb of sixteen delay lines behind an equaliser and a drive.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <vector>

#include "clap/clap.h"

namespace {
constexpr float kPi = 3.14159265f;

struct Dsp {
    virtual ~Dsp() = default;
    virtual void rate(float r) = 0;
    virtual void on(int key, float level) = 0;
    virtual void off(int key) = 0;
    virtual void run(const float* inL, const float* inR, float* l, float* r, uint32_t n) = 0;
};

class Synth final : public Dsp {
    struct Voice { int key = -1; bool down = false; float level = 0, env = 0, cut = 0; std::array<float, 3> phase{}, step{}; float a = 0, b = 0, c = 0, d = 0; };
    std::array<Voice, 16> mVoices;
    float mRate = 48000;
    size_t mNext = 0;
    static float saw(float& p, float s) {
        p += s; if (p >= 1.f) p -= 1.f;
        float v = 2.f * p - 1.f;
        if (p < s) { const float t = p / s; v -= t + t - t * t - 1.f; } else if (p > 1.f - s) { const float t = (p - 1.f) / s; v -= t * t + t + t + 1.f; }
        return v;
    }
public:
    void rate(float r) override { mRate = r; }
    void on(int key, float level) override {
        auto& v = mVoices[mNext++ % mVoices.size()];
        v.key = key; v.down = true; v.level = level; v.cut = 1.f;
        const float f = 440.f * std::pow(2.f, static_cast<float>(key - 69) / 12.f) / mRate;
        v.step = {f, f * 1.006f, f * 0.994f};
    }
    void off(int key) override { for (auto& v : mVoices) if (v.key == key || key < 0) v.down = false; }
    void run(const float*, const float*, float* l, float* r, uint32_t n) override {
        std::fill_n(l, n, 0.f); std::fill_n(r, n, 0.f);
        // All sixteen run whether they sound or not, so that the load does not depend on the notes.
        for (size_t k = 0; k < mVoices.size(); ++k) {
            auto& v = mVoices[k];
            const float pan = static_cast<float>(k) / 15.f, up = v.down ? 0.002f : 0.0001f, to = v.down ? v.level : 0.f;
            for (uint32_t i = 0; i < n; ++i) {
                v.env += (to - v.env) * up; v.cut *= 0.99995f;
                const float x = (saw(v.phase[0], v.step[0]) + saw(v.phase[1], v.step[1]) + saw(v.phase[2], v.step[2])) * 0.33f;
                const float g = std::tan(kPi * (300.f + 6000.f * v.cut) / mRate), q = 1.f / (1.f + g * (g + 1.2f));
                const auto low = [&](float in, float& i1, float& i2) { const float y = q * (i1 + g * (in - i2)), o = i2 + g * y; i1 = 2.f * y - i1; i2 = 2.f * o - i2; return o; };
                const float twice = low(low(x, v.a, v.b), v.c, v.d);
                const float out = std::tanh(twice * 1.5f) * v.env * 0.3f;
                l[i] += out * (1.f - pan * 0.6f); r[i] += out * (0.4f + pan * 0.6f);
            }
        }
    }
};

class Reverb final : public Dsp {
    static constexpr size_t kLines = 16;
    std::array<std::vector<float>, kLines> mLine;
    std::array<size_t, kLines> mAt{};
    std::array<float, kLines> mDamp{};
    std::array<std::array<float, 4>, 16> mEq{};
public:
    void rate(float r) override { for (size_t i = 0; i < kLines; ++i) mLine[i].assign(static_cast<size_t>(r * (0.023f + 0.0047f * static_cast<float>(i))) | 1, 0.f); }
    void on(int, float) override {}
    void off(int) override {}
    void run(const float* inL, const float* inR, float* l, float* r, uint32_t n) override {
        for (uint32_t i = 0; i < n; ++i) {
            float in[2] = {inL[i], inR[i]};
            for (size_t c = 0; c < 2; ++c) for (size_t k = 0; k < 8; ++k) {
                auto& s = mEq[c * 8 + k];
                const float y = 1.02f * in[c] - 1.7f * s[0] + 0.75f * s[1] + 1.7f * s[2] - 0.76f * s[3];
                s = {in[c], s[0], y, s[2]}; in[c] = y;
            }
            in[0] = std::tanh(in[0]); in[1] = std::tanh(in[1]);
            float x[kLines], sum = 0;
            for (size_t k = 0; k < kLines; ++k) { x[k] = mDamp[k] += (mLine[k][mAt[k]] - mDamp[k]) * 0.6f; sum += x[k]; }
            sum *= 2.f / kLines;
            float wet[2]{};
            for (size_t k = 0; k < kLines; ++k) { mLine[k][mAt[k]] = in[k & 1] * 0.3f + (x[k] - sum) * 0.82f; if (++mAt[k] >= mLine[k].size()) mAt[k] = 0; wet[k & 1] += x[k]; }
            l[i] = in[0] * 0.7f + wet[0] * 0.3f; r[i] = in[1] * 0.7f + wet[1] * 0.3f;
        }
    }
};

struct Load { clap_plugin_t plugin; Dsp* dsp; };
Dsp& of(const clap_plugin_t* p) { return *static_cast<Load*>(p->plugin_data)->dsp; }
void hear(Dsp& d, const clap_event_header_t* e) {
    const auto* n = reinterpret_cast<const clap_event_note_t*>(e);
    if (e->type == CLAP_EVENT_NOTE_ON) d.on(n->key, static_cast<float>(n->velocity));
    else if (e->type == CLAP_EVENT_NOTE_OFF || e->type == CLAP_EVENT_NOTE_CHOKE) d.off(n->key);
}
const clap_plugin_audio_ports_t kPorts{
    [](const clap_plugin_t*, bool) -> uint32_t { return 1; },
    [](const clap_plugin_t*, uint32_t, bool, clap_audio_port_info_t* i) { *i = {}; std::strcpy(i->name, "Main"); i->flags = CLAP_AUDIO_PORT_IS_MAIN; i->channel_count = 2; i->port_type = CLAP_PORT_STEREO; i->in_place_pair = CLAP_INVALID_ID; return true; }};
const char* const kEffect[] = {CLAP_PLUGIN_FEATURE_AUDIO_EFFECT, "reverb", nullptr};
const char* const kPlays[] = {CLAP_PLUGIN_FEATURE_INSTRUMENT, "synthesizer", nullptr};
const clap_plugin_descriptor_t kInfo[] = {{CLAP_VERSION, "com.riffforge.load.reverb", "Load Reverb", "RiffForge", "", "", "", "1.0", "", kEffect}, {CLAP_VERSION, "com.riffforge.load.synth", "Load Synth", "RiffForge", "", "", "", "1.0", "", kPlays}};
const clap_plugin_t* make(const clap_plugin_factory_t*, const clap_host_t*, const char* id) {
    for (const auto& d : kInfo) if (!std::strcmp(d.id, id)) {
        auto* t = new Load{};
        t->dsp = &d == &kInfo[1] ? static_cast<Dsp*>(new Synth) : new Reverb;
        t->plugin = {&d, t, [](const clap_plugin_t*) { return true; }, [](const clap_plugin_t* p) { auto* me = static_cast<Load*>(p->plugin_data); delete me->dsp; delete me; },
            [](const clap_plugin_t* p, double rate, uint32_t, uint32_t) { of(p).rate(static_cast<float>(rate)); return true; }, [](const clap_plugin_t*) {}, [](const clap_plugin_t*) { return true; }, [](const clap_plugin_t*) {}, [](const clap_plugin_t*) {},
            [](const clap_plugin_t* p, const clap_process_t* b) -> clap_process_status {
                for (uint32_t e = 0, n = b->in_events->size(b->in_events); e < n; ++e) hear(of(p), b->in_events->get(b->in_events, e));
                of(p).run(b->audio_inputs[0].data32[0], b->audio_inputs[0].data32[1], b->audio_outputs[0].data32[0], b->audio_outputs[0].data32[1], b->frames_count);
                return CLAP_PROCESS_CONTINUE;
            },
            [](const clap_plugin_t*, const char* what) -> const void* { return std::strcmp(what, CLAP_EXT_AUDIO_PORTS) ? nullptr : &kPorts; }, [](const clap_plugin_t*) {}};
        return &t->plugin;
    }
    return nullptr;
}
const clap_plugin_factory_t kFactory{[](const clap_plugin_factory_t*) -> uint32_t { return 2; }, [](const clap_plugin_factory_t*, uint32_t i) { return &kInfo[i]; }, make};
}  // namespace
extern "C" CLAP_EXPORT const clap_plugin_entry_t clap_entry{CLAP_VERSION, [](const char*) { return true; }, [] {}, [](const char* id) -> const void* { return std::strcmp(id, CLAP_PLUGIN_FACTORY_ID) ? nullptr : &kFactory; }};
