// CLAP plug-ins.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <thread>
#include <unordered_map>

#include "Plugin.h"
#include "clap/clap.h"

namespace riff {
namespace {

struct Entry {
    desk::Library library;
    const clap_plugin_entry_t* entry;
    const clap_plugin_factory_t* factory = nullptr;
    explicit Entry(const std::string& path) : library(path), entry(static_cast<const clap_plugin_entry_t*>(library.find("clap_entry"))) {
        if (!entry || !clap_version_is_compatible(entry->clap_version) || !entry->init(path.c_str())) { entry = nullptr; throw std::runtime_error("It is not a CLAP plug-in, or one for another version."); }
        factory = static_cast<const clap_plugin_factory_t*>(entry->get_factory(CLAP_PLUGIN_FACTORY_ID));
        if (!factory) throw std::runtime_error("There are no plug-ins in it.");
    }
    ~Entry() { if (entry) entry->deinit(); }
};
std::string str(const char* s) { return s ? s : ""; }

class ClapPlugin final : public Plugin {
public:
    ClapPlugin(const std::string& path, const std::string& id) : mEntry(path) {
        mHost = {CLAP_VERSION, this, "RiffForge", "RiffForge", "", "1", extension, [](const clap_host_t* h) { self(h).ask([](ClapPlugin& p) { p.restart(); }); },
                 [](const clap_host_t*) {}, [](const clap_host_t* h) { self(h).ask([](ClapPlugin& p) { p.mPlugin->on_main_thread(p.mPlugin); }); }};
        mPlugin = mEntry.factory->create_plugin(mEntry.factory, &mHost, id.c_str());
        if (!mPlugin || !mPlugin->init(mPlugin)) { if (mPlugin) mPlugin->destroy(mPlugin); throw std::runtime_error("The plug-in would not start."); }
        ext(mParams, CLAP_EXT_PARAMS); ext(mState, CLAP_EXT_STATE); ext(mPorts, CLAP_EXT_AUDIO_PORTS); ext(mNotes, CLAP_EXT_NOTE_PORTS);
        ext(mLatency, CLAP_EXT_LATENCY); ext(mGui, CLAP_EXT_GUI); ext(mTimers, CLAP_EXT_TIMER_SUPPORT); ext(mFds, CLAP_EXT_POSIX_FD_SUPPORT); ext(mRender, CLAP_EXT_RENDER);
        readParams();
    }
    ~ClapPlugin() override { *mAlive = false; close(); stop(); mPlugin->destroy(mPlugin); for (const auto& [id, h] : mTimed) desk::drop(h); for (const auto& [fd, h] : mWatched) desk::drop(h); }

    void start(double rate, int block, bool offline) override {
        mRate = rate; mBlock = block; mOffline = offline;
        for (const bool in : {true, false}) {
            auto& ports = in ? mIn : mOut;
            ports.clear();
            const uint32_t n = mPorts ? mPorts->count(mPlugin, in) : 0;
            for (uint32_t i = 0; i < n; ++i) { clap_audio_port_info_t info{}; if (mPorts->get(mPlugin, i, in, &info)) ports.emplace_back(info.channel_count, block); }
        }
        mDialect = CLAP_NOTE_DIALECT_CLAP;
        if (clap_note_port_info_t info{}; mNotes && mNotes->count(mPlugin, true) && mNotes->get(mPlugin, 0, true, &info) && !(info.supported_dialects & CLAP_NOTE_DIALECT_CLAP)) mDialect = CLAP_NOTE_DIALECT_MIDI;
        mMidi = mNotes && [&] { clap_note_port_info_t info{}; return mNotes->count(mPlugin, true) && mNotes->get(mPlugin, 0, true, &info) && (info.supported_dialects & CLAP_NOTE_DIALECT_MIDI); }();
        if (mRender) mRender->set(mPlugin, offline ? CLAP_RENDER_OFFLINE : CLAP_RENDER_REALTIME);
        if (!mPlugin->activate(mPlugin, rate, 1, static_cast<uint32_t>(block))) throw std::runtime_error("The plug-in would not start at this sample rate.");
        mActive = true; mGoing = false;
    }
    void stop() override { if (mActive) mPlugin->deactivate(mPlugin); mActive = false; }

    std::vector<Param> params() override {
        std::vector<Param> out;
        for (const auto& i : mInfo) {
            double v = i.default_value;
            mParams->get_value(mPlugin, i.id, &v);
            if (const auto p = mPending.find(i.id); p != mPending.end()) v = p->second;
            out.push_back({i.id, i.name, i.module, norm(i, v), norm(i, i.default_value), i.flags & CLAP_PARAM_IS_STEPPED ? static_cast<int>(std::lround(i.max_value - i.min_value)) : 0});
        }
        return out;
    }
    std::string text(uint64_t id, double value) override {
        char s[256] = "";
        const auto* i = info(id);
        if (i && mParams->value_to_text(mPlugin, i->id, plain(*i, value), s, sizeof s)) return s;
        return std::to_string(value);
    }
    void set(uint64_t id, double value) override { if (const auto* i = info(id)) { mPending[id] = plain(*i, value); mChanges.push(id, plain(*i, value)); } }

    std::string save() override {
        std::string out;
        if (!mState) return out;
        const clap_ostream_t to{&out, [](const clap_ostream_t* s, const void* data, uint64_t size) { static_cast<std::string*>(s->ctx)->append(static_cast<const char*>(data), size); return static_cast<int64_t>(size); }};
        if (!mState->save(mPlugin, &to)) out.clear();
        return out;
    }
    void restore(const std::string& state) override {
        struct At { const std::string& s; size_t at; } at{state, 0};
        const clap_istream_t from{&at, [](const clap_istream_t* s, void* to, uint64_t size) {
            auto& a = *static_cast<At*>(s->ctx); const auto n = std::min<uint64_t>(size, a.s.size() - a.at);
            std::memcpy(to, a.s.data() + a.at, n); a.at += n; return static_cast<int64_t>(n); }};
        if (!mState || !mState->load(mPlugin, &from)) throw std::runtime_error("The plug-in did not take its settings back.");
        mPending.clear();
    }
    int latency() override { return mLatency && mActive ? static_cast<int>(mLatency->get(mPlugin)) : 0; }

    void process(Wire& w, const std::vector<uint64_t>& knobs) override {
        mAudio = std::this_thread::get_id();
        if (!mGoing) { mGoing = mPlugin->start_processing(mPlugin); if (!mGoing) return; }
        mEvents.clear();
        gather(false);
        for (int i = 0; i < w.notes; ++i) {
            const auto& n = w.note[i];
            const auto at = static_cast<uint32_t>(std::clamp(n.frame, 0, w.frames - 1));
            switch (n.kind) {
                case WireNote::On: note(at, CLAP_EVENT_NOTE_ON, static_cast<int16_t>(n.key), n.value); break;
                case WireNote::Off: note(at, CLAP_EVENT_NOTE_OFF, static_cast<int16_t>(n.key), n.value); break;
                case WireNote::Hush: if (mMidi) { midi(at, 0xB0, 123, 0); midi(at, 0xB0, 64, 0); } else note(at, CLAP_EVENT_NOTE_CHOKE, -1, 0); break;
                case WireNote::Bend: if (mMidi) { const int v = std::clamp(static_cast<int>(std::lround(8192 + n.value * 8192)), 0, 16383); midi(at, 0xE0, v & 127, v >> 7); }
                    else { clap_event_note_expression_t e{head<clap_event_note_expression_t>(at, CLAP_EVENT_NOTE_EXPRESSION), CLAP_NOTE_EXPRESSION_TUNING, -1, 0, 0, -1, 2.0 * n.value}; mEvents.add(e); } break;
                case WireNote::Mod: if (mMidi) midi(at, 0xB0, 1, static_cast<int>(std::lround(n.value * 127))); break;
                case WireNote::Sustain: if (mMidi) midi(at, 0xB0, 64, n.value >= 0.5f ? 127 : 0); break;
                case WireNote::Knob: if (static_cast<size_t>(n.key) < knobs.size()) if (const auto* p = info(knobs[static_cast<size_t>(n.key)])) param(at, p->id, plain(*p, n.value)); break;
                default: break;
            }
        }
        mEvents.sort();
        for (size_t k = 0; k < mIn.size(); ++k) for (size_t c = 0; c < mIn[k].lines.size(); ++c) {
            if (k == 0) for (int i = 0; i < w.frames; ++i) mIn[0].lines[c][static_cast<size_t>(i)] = mIn[0].lines.size() == 1 ? 0.5f * (w.sound[0][i] + w.sound[1][i]) : c < 2 ? w.sound[c][i] : 0.f;
            else std::fill(mIn[k].lines[c].begin(), mIn[k].lines[c].end(), 0.f);
        }
        clap_event_transport_t time{head<clap_event_transport_t>(0, CLAP_EVENT_TRANSPORT)};
        time.flags = CLAP_TRANSPORT_HAS_TEMPO | CLAP_TRANSPORT_HAS_BEATS_TIMELINE | CLAP_TRANSPORT_HAS_TIME_SIGNATURE | (w.playing ? CLAP_TRANSPORT_IS_PLAYING : 0);
        time.song_pos_beats = std::llround(w.beat * CLAP_BEATTIME_FACTOR);
        time.tempo = w.bpm;
        time.bar_start = std::llround(w.bar * CLAP_BEATTIME_FACTOR);
        time.bar_number = static_cast<int32_t>(std::lround(w.bar * w.denominator / (4.0 * w.numerator)));
        time.tsig_num = static_cast<uint16_t>(w.numerator); time.tsig_denom = static_cast<uint16_t>(w.denominator);
        std::vector<clap_audio_buffer_t>&in = mInBuffers, &out = mOutBuffers;
        in.clear(); out.clear();
        for (auto& p : mIn) in.push_back(p.buffer());
        for (auto& p : mOut) out.push_back(p.buffer());
        const auto from = mEvents.list(); const auto to = answers();
        const clap_process_t block{mSteady, static_cast<uint32_t>(w.frames), &time, in.data(), out.data(), static_cast<uint32_t>(in.size()), static_cast<uint32_t>(out.size()), &from, &to};
        mSteady += w.frames;
        if (mPlugin->process(mPlugin, &block) == CLAP_PROCESS_ERROR || mOut.empty()) { std::memset(w.sound, 0, sizeof w.sound); return; }
        for (int c = 0; c < 2; ++c) std::copy_n(mOut[0].lines[std::min(static_cast<size_t>(c), mOut[0].lines.size() - 1)].begin(), w.frames, w.sound[c]);
    }
    void flush() override {
        mAudio = std::this_thread::get_id();
        mEvents.clear();
        gather(true);
        if (mEvents.empty() || !mParams) return;
        const auto from = mEvents.list(); const auto to = answers();
        mParams->flush(mPlugin, &from, &to);
    }

    bool hasPage() override { return mGui && mGui->is_api_supported(mPlugin, kApi, false); }
    bool open(Window& w, int& width, int& height, bool& resizes) override {
        if (!hasPage() || !mGui->create(mPlugin, kApi, false)) return false;
        mOpen = true;
        clap_window_t at{kApi, {}};
#ifdef __linux__
        at.x11 = static_cast<clap_xwnd>(reinterpret_cast<uintptr_t>(w.view()));
#else
        at.ptr = w.view();
#endif
        if (!mGui->set_parent(mPlugin, &at)) { close(); return false; }
        uint32_t x = 0, y = 0;
        if (mGui->get_size(mPlugin, &x, &y) && x && y) { width = static_cast<int>(x); height = static_cast<int>(y); }
        resizes = mGui->can_resize(mPlugin);
        if (resizes) w.dragged = [this](int& a, int& b) { auto p = static_cast<uint32_t>(a), q = static_cast<uint32_t>(b); if (mGui->adjust_size(mPlugin, &p, &q)) { a = static_cast<int>(p); b = static_cast<int>(q); } mGui->set_size(mPlugin, p, q); };
        mGui->show(mPlugin);
        return true;
    }
    void close() override { if (mOpen) { mGui->hide(mPlugin); mGui->destroy(mPlugin); } mOpen = false; }

private:
#ifdef _WIN32
    static constexpr const char* kApi = CLAP_WINDOW_API_WIN32;
#elif defined(__APPLE__)
    static constexpr const char* kApi = CLAP_WINDOW_API_COCOA;
#else
    static constexpr const char* kApi = CLAP_WINDOW_API_X11;
#endif
    struct Port {
        std::vector<std::vector<float>> lines;
        std::vector<float*> at;
        Port(uint32_t channels, int block) : lines(std::max(1u, channels), std::vector<float>(static_cast<size_t>(block))) { for (auto& l : lines) at.push_back(l.data()); }
        clap_audio_buffer_t buffer() { return {at.data(), nullptr, static_cast<uint32_t>(at.size()), 0, 0}; }
    };
    // Room for a block's worth of events of different sizes.
    struct Events {
        union Any { clap_event_header_t head; clap_event_note_t note; clap_event_param_value_t param; clap_event_midi_t midi; clap_event_note_expression_t expression; };
        std::vector<Any> all;
        Events() { all.reserve(4096); }
        void clear() { all.clear(); }
        bool empty() const { return all.empty(); }
        template <typename T> void add(const T& e) { if (all.size() < all.capacity()) { Any a; std::memcpy(&a, &e, sizeof e); all.push_back(a); } }
        void sort() { std::stable_sort(all.begin(), all.end(), [](const Any& a, const Any& b) { return a.head.time < b.head.time; }); }
        clap_input_events_t list() { return {this, [](const clap_input_events_t* l) { return static_cast<uint32_t>(static_cast<Events*>(l->ctx)->all.size()); }, [](const clap_input_events_t* l, uint32_t i) { return static_cast<const clap_event_header_t*>(&static_cast<Events*>(l->ctx)->all[i].head); }}; }
    };
    template <typename T> static clap_event_header_t head(uint32_t at, uint16_t type) { return {sizeof(T), at, CLAP_CORE_EVENT_SPACE_ID, type, 0}; }
    void note(uint32_t at, uint16_t type, int16_t key, double v) {
        if (mDialect == CLAP_NOTE_DIALECT_MIDI) { if (type != CLAP_EVENT_NOTE_CHOKE) midi(at, type == CLAP_EVENT_NOTE_ON ? 0x90 : 0x80, key, std::max(1, static_cast<int>(std::lround(v * 127)))); return; }
        mEvents.add(clap_event_note_t{head<clap_event_note_t>(at, type), -1, 0, 0, key, v});
    }
    void midi(uint32_t at, int status, int a, int b) { mEvents.add(clap_event_midi_t{head<clap_event_midi_t>(at, CLAP_EVENT_MIDI), 0, {static_cast<uint8_t>(status), static_cast<uint8_t>(a), static_cast<uint8_t>(b)}}); }
    void param(uint32_t at, clap_id id, double v) { mEvents.add(clap_event_param_value_t{head<clap_event_param_value_t>(at, CLAP_EVENT_PARAM_VALUE), id, cookie(id), -1, -1, -1, -1, v}); }
    void* cookie(clap_id id) const { const auto* i = info(id); return i ? i->cookie : nullptr; }
    void gather(bool) { mChanges.take(mTaken); for (const auto& c : mTaken) param(0, static_cast<clap_id>(c.id), c.value); }
    // What the plug-in says while it plays. Only a page of its own turns knobs that matter here.
    clap_output_events_t answers() {
        return {this, [](const clap_output_events_t* l, const clap_event_header_t* e) {
            if (e->space_id == CLAP_CORE_EVENT_SPACE_ID && e->type == CLAP_EVENT_PARAM_VALUE) {
                const auto* v = reinterpret_cast<const clap_event_param_value_t*>(e);
                static_cast<ClapPlugin*>(l->ctx)->ask([id = v->param_id, value = v->value](ClapPlugin& p) { p.mPending[id] = value; if (const auto* i = p.info(id); i && p.changed) p.changed(id, norm(*i, value)); });
            }
            return true;
        }};
    }

    template <typename T> void ext(const T*& to, const char* id) { to = static_cast<const T*>(mPlugin->get_extension(mPlugin, id)); }
    static ClapPlugin& self(const clap_host_t* h) { return *static_cast<ClapPlugin*>(h->host_data); }
    void ask(std::function<void(ClapPlugin&)> f) { desk::post([this, alive = mAlive, f = std::move(f)] { if (*alive) f(*this); }); }
    void restart() { if (restarting) restarting(); }
    void readParams() {
        mInfo.clear(); mAt.clear();
        for (uint32_t i = 0, n = mParams ? mParams->count(mPlugin) : 0; i < n; ++i) {
            clap_param_info_t p{};
            if (!mParams->get_info(mPlugin, i, &p) || p.flags & (CLAP_PARAM_IS_HIDDEN | CLAP_PARAM_IS_READONLY)) continue;
            mAt[p.id] = mInfo.size(); mInfo.push_back(p);
        }
    }
    const clap_param_info_t* info(uint64_t id) const { const auto it = mAt.find(id); return it == mAt.end() ? nullptr : &mInfo[it->second]; }
    static float norm(const clap_param_info_t& i, double v) { return i.max_value > i.min_value ? static_cast<float>(std::clamp((v - i.min_value) / (i.max_value - i.min_value), 0.0, 1.0)) : 0.f; }
    static double plain(const clap_param_info_t& i, double v) { const double p = i.min_value + std::clamp(v, 0.0, 1.0) * (i.max_value - i.min_value); return i.flags & CLAP_PARAM_IS_STEPPED ? std::round(p) : p; }

    static const void* extension(const clap_host_t*, const char* id) {
        static const clap_host_params_t params{
            [](const clap_host_t* h, clap_param_rescan_flags flags) { auto& p = self(h); if (flags & (CLAP_PARAM_RESCAN_ALL | CLAP_PARAM_RESCAN_INFO)) p.readParams(); p.mPending.clear(); if (p.paramsChanged) p.paramsChanged(); },
            [](const clap_host_t*, clap_id, clap_param_clear_flags) {}, [](const clap_host_t* h) { if (self(h).flushWanted) self(h).flushWanted(); }};
        static const clap_host_state_t state{[](const clap_host_t* h) { if (self(h).dirty) self(h).dirty(); }};
        static const clap_host_latency_t latency{[](const clap_host_t* h) { if (self(h).latencyChanged) self(h).latencyChanged(); }};
        static const clap_host_thread_check_t threads{[](const clap_host_t* h) { return std::this_thread::get_id() == self(h).mMain; }, [](const clap_host_t* h) { return std::this_thread::get_id() == self(h).mAudio.load(); }};
        static const clap_host_gui_t gui{[](const clap_host_t*) {},
            [](const clap_host_t* h, uint32_t x, uint32_t y) { self(h).ask([x, y](ClapPlugin& p) { if (p.wantsSize) p.wantsSize(static_cast<int>(x), static_cast<int>(y)); }); return true; },
            [](const clap_host_t*) { return false; }, [](const clap_host_t*) { return false; }, [](const clap_host_t*, bool) {}};
        static const clap_host_log_t log{[](const clap_host_t*, clap_log_severity, const char* s) { std::fprintf(stderr, "%s\n", s); }};
        static const clap_host_audio_ports_t ports{[](const clap_host_t*, uint32_t) { return false; }, [](const clap_host_t* h, uint32_t) { self(h).ask([](ClapPlugin& p) { p.restart(); }); }};
        static const clap_host_note_ports_t notes{[](const clap_host_t*) -> uint32_t { return CLAP_NOTE_DIALECT_CLAP | CLAP_NOTE_DIALECT_MIDI; }, [](const clap_host_t*, uint32_t) {}};
        static const clap_host_timer_support_t timers{
            [](const clap_host_t* h, uint32_t ms, clap_id* id) { auto& p = self(h); const clap_id mine = *id = ++p.mNextTimer; p.mTimed[mine] = desk::every(std::max(10, static_cast<int>(ms)), [&p, mine] { if (p.mTimers) p.mTimers->on_timer(p.mPlugin, mine); }); return true; },
            [](const clap_host_t* h, clap_id id) { auto& t = self(h).mTimed; const auto it = t.find(id); if (it == t.end()) return false; desk::drop(it->second); t.erase(it); return true; }};
#ifndef _WIN32
        static const clap_host_posix_fd_support_t fds{
            [](const clap_host_t* h, int fd, clap_posix_fd_flags_t) { auto& p = self(h); p.mWatched[fd] = desk::watch(fd, [&p, fd] { if (p.mFds) p.mFds->on_fd(p.mPlugin, fd, CLAP_POSIX_FD_READ); }); return true; },
            [](const clap_host_t*, int, clap_posix_fd_flags_t) { return true; },
            [](const clap_host_t* h, int fd) { auto& t = self(h).mWatched; const auto it = t.find(fd); if (it == t.end()) return false; desk::drop(it->second); t.erase(it); return true; }};
        if (!std::strcmp(id, CLAP_EXT_POSIX_FD_SUPPORT)) return &fds;
#endif
        const std::pair<const char*, const void*> all[] = {{CLAP_EXT_PARAMS, &params}, {CLAP_EXT_STATE, &state}, {CLAP_EXT_LATENCY, &latency}, {CLAP_EXT_THREAD_CHECK, &threads}, {CLAP_EXT_GUI, &gui}, {CLAP_EXT_LOG, &log},
                                                          {CLAP_EXT_AUDIO_PORTS, &ports}, {CLAP_EXT_NOTE_PORTS, &notes}, {CLAP_EXT_TIMER_SUPPORT, &timers}};
        for (const auto& [name, e] : all) if (!std::strcmp(id, name)) return e;
        return nullptr;
    }

    Entry mEntry;
    clap_host_t mHost{};
    const clap_plugin_t* mPlugin = nullptr;
    const clap_plugin_params_t* mParams = nullptr;
    const clap_plugin_state_t* mState = nullptr;
    const clap_plugin_audio_ports_t* mPorts = nullptr;
    const clap_plugin_note_ports_t* mNotes = nullptr;
    const clap_plugin_latency_t* mLatency = nullptr;
    const clap_plugin_gui_t* mGui = nullptr;
    const clap_plugin_timer_support_t* mTimers = nullptr;
    const clap_plugin_posix_fd_support_t* mFds = nullptr;
    const clap_plugin_render_t* mRender = nullptr;
    std::vector<clap_param_info_t> mInfo;
    std::unordered_map<uint64_t, size_t> mAt;
    std::unordered_map<uint64_t, double> mPending;  // set, but perhaps not yet heard of by the plug-in
    std::unordered_map<clap_id, int> mTimed;
    std::unordered_map<int, int> mWatched;
    clap_id mNextTimer = 0;
    std::shared_ptr<bool> mAlive = std::make_shared<bool>(true);
    std::thread::id mMain = std::this_thread::get_id();
    std::atomic<std::thread::id> mAudio{};
    double mRate = 48000;
    int mBlock = 256;
    bool mOffline = false, mActive = false, mGoing = false, mOpen = false, mMidi = false;
    uint32_t mDialect = CLAP_NOTE_DIALECT_CLAP;
    Changes mChanges;
    std::vector<Changes::Change> mTaken;
    Events mEvents;
    std::vector<Port> mIn, mOut;
    std::vector<clap_audio_buffer_t> mInBuffers, mOutBuffers;
    int64_t mSteady = 0;
};

}  // namespace

std::vector<Found> listClap(const std::string& path) {
    const Entry e(path);
    std::vector<Found> out;
    for (uint32_t i = 0, n = e.factory->get_plugin_count(e.factory); i < n; ++i) {
        const auto* d = e.factory->get_plugin_descriptor(e.factory, i);
        if (!d) continue;
        Found f{str(d->id), str(d->name), str(d->vendor), str(d->version), ""};
        for (const auto* k = d->features; k && *k; ++k) {
            if (!std::strcmp(*k, CLAP_PLUGIN_FEATURE_INSTRUMENT)) f.instrument = true;
            else if (f.kind.empty() && std::strcmp(*k, CLAP_PLUGIN_FEATURE_AUDIO_EFFECT) && std::strcmp(*k, CLAP_PLUGIN_FEATURE_STEREO)) f.kind = *k;
        }
        out.push_back(std::move(f));
    }
    return out;
}
std::unique_ptr<Plugin> loadClap(const std::string& path, const std::string& id) { return std::make_unique<ClapPlugin>(path, id); }

}  // namespace riff
