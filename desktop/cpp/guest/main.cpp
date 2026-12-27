// Runs one plug-in, by itself, so that what goes wrong in it does not take the song with it. The app starts it:
//   riffforge-plugin scan <format> <path>              lists what is in a file
//   riffforge-plugin run <format> <path> <id> <wire>   loads it, and plays through shared memory of that name (Wire.h)
// While it runs it takes a command a line and answers the same way, with tabs between words. Text from a plug-in has
// its tabs and line ends made into spaces; its settings go as base64.
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <mutex>
#include <sstream>
#include <thread>
#include <unordered_map>

#include "../../../app/src/main/cpp/core/Denormals.h"
#include "Plugin.h"
#ifdef _WIN32
#include <fcntl.h>
#include <io.h>
#include <windows.h>
#include <shellapi.h>
#define dup _dup
#define dup2 _dup2
#define fdopen _fdopen
#else
#include <unistd.h>
#endif

namespace {
using namespace riff;

FILE* gOut = nullptr;
std::mutex gOutLock;
void say(const std::vector<std::string>& words) {
    std::string line;
    for (const auto& w : words) { if (&w != words.data()) line += '\t'; for (const char c : w) line += static_cast<unsigned char>(c) < 32 ? ' ' : c; }
    line += '\n';
    std::lock_guard lock(gOutLock);
    std::fwrite(line.data(), 1, line.size(), gOut);
    std::fflush(gOut);
}
// Plug-ins print whatever they like. What this program says goes out by a way they do not know.
void ownVoice() {
#ifdef _WIN32
    _setmode(0, _O_BINARY); _setmode(1, _O_BINARY);
#endif
    gOut = fdopen(dup(1), "wb");
    dup2(2, 1);
}

constexpr char kLetters[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
std::string encode(const std::string& s) {
    std::string out;
    out.reserve(s.size() * 4 / 3 + 4);
    for (size_t i = 0; i < s.size(); i += 3) {
        const size_t n = std::min<size_t>(3, s.size() - i);
        uint32_t v = 0;
        for (size_t k = 0; k < 3; ++k) v = v << 8 | (k < n ? static_cast<uint8_t>(s[i + k]) : 0u);
        for (size_t k = 0; k < 4; ++k) out += k <= n ? kLetters[v >> (18 - 6 * k) & 63] : '=';
    }
    return out;
}
std::string decode(const std::string& s) {
    std::string out;
    uint32_t v = 0;
    int bits = 0;
    for (const char c : s) {
        const char* at = c ? std::strchr(kLetters, c) : nullptr;
        if (!at) continue;
        v = v << 6 | static_cast<uint32_t>(at - kLetters);
        if ((bits += 6) >= 8) out += static_cast<char>(v >> (bits -= 8) & 255);
    }
    return out;
}
std::string number(double v) { char s[32]; std::snprintf(s, sizeof s, "%.9g", v); std::replace(s, s + 32, ',', '.'); return s; }
std::vector<std::string> split(const std::string& line) {
    std::vector<std::string> out;
    std::stringstream in(line);
    for (std::string w; std::getline(in, w, '\t');) out.push_back(w);
    return out;
}

struct Format { const char* name; List list; Load load; };
const Format kFormats[] = {
    {"clap", listClap, loadClap}, {"vst3", listVst3, loadVst3},
#ifdef __APPLE__
    {"au", listAu, loadAu},
#endif
};
const Format& format(const std::string& name) {
    for (const auto& f : kFormats) if (name == f.name) return f;
    throw std::runtime_error("This kind of plug-in does not run on this computer.");
}

class Host {
public:
    Host(std::unique_ptr<Plugin> plugin, std::unique_ptr<SharedWire> wire, std::string title) : mPlugin(std::move(plugin)), mWire(std::move(wire)), mTitle(std::move(title)) {
        mPlugin->changed = [this](uint64_t id, double v) { say({"changed", std::to_string(id), number(v), mPlugin->text(id, v)}); };
        mPlugin->dirty = [] { say({"dirty"}); };
        mPlugin->paramsChanged = [this] { list(); };
        mPlugin->latencyChanged = [this] { restart(); };
        mPlugin->restarting = [this] { restart(); };
        mPlugin->flushWanted = [this] { mWire->ring(); };
        mPlugin->wantsSize = [this](int w, int h) { if (mWindow) mWindow->resize(w, h); };
        desk::every(25, [this] { mPlugin->idle(); });
    }
    ~Host() { closePage(); halt(); mPlugin.reset(); }

    void command(const std::vector<std::string>& w) {
        const auto& what = w[0];
        const auto at = [&](size_t i) { return i < w.size() ? w[i] : std::string(); };
        if (what == "start") { mRate = std::stod(at(1)); mOffline = at(2) == "1"; halt(); go(); say({"ready", std::to_string((*mWire)->latency.load()), mPlugin->hasPage() ? "1" : "0"}); }
        else if (what == "set") { const auto id = std::stoull(at(1)); const double v = std::stod(at(2)); mPlugin->set(id, v); mWire->ring(); say({"text", at(1), at(2), mPlugin->text(id, v)}); }
        else if (what == "knobs") {
            std::vector<uint64_t> ids;
            for (size_t i = 1; i < w.size(); ++i) ids.push_back(std::stoull(w[i]));
            const bool was = mGoing;  // the audio thread reads them
            park(); mKnobs = ids; if (was) unpark();
        }
        else if (what == "params") list();
        else if (what == "save") say({"state", at(1), encode(mPlugin->save())});
        else if (what == "restore") { mPlugin->restore(decode(at(1))); mWire->ring(); list(); }
        else if (what == "open") openPage();
        else if (what == "close") closePage();
        else if (what == "quit") desk::quit(0);
    }

private:
    void list() {
        say({"params"});
        for (const auto& p : mPlugin->params()) say({"param", std::to_string(p.id), p.name, p.group, number(p.value), number(p.def), std::to_string(p.steps), mPlugin->text(p.id, p.value)});
        say({"end"});
    }
    void go() {
        mPlugin->start(mRate, kWireBlock, mOffline);
        (*mWire)->latency = std::max(0, mPlugin->latency());
        unpark();
        (*mWire)->ready = 1;
    }
    void halt() { (*mWire)->ready = 0; park(); mPlugin->stop(); }
    void restart() { if (!mGoing) return; halt(); go(); say({"latency", std::to_string((*mWire)->latency.load())}); }
    void park() { if (!mThread.joinable()) return; mGoing = false; mWire->ring(); mThread.join(); }
    void unpark() { mGoing = true; mThread = std::thread([this] { play(); }); mWire->ring(); }  // it may have been asked meanwhile
    void play() {
        desk::urgent();
        flushDenormals();
        auto& w = **mWire;
        while (mWire->wait() && mGoing) {
            const uint32_t asked = w.asked.load(std::memory_order_acquire);
            if (asked == w.answered.load(std::memory_order_relaxed)) { mPlugin->flush(); continue; }
            w.frames = std::clamp(w.frames, 1, kWireBlock);
            w.notes = std::clamp(w.notes, 0, Wire::kNotes);
            mPlugin->process(w, mKnobs);
            w.answered.store(asked, std::memory_order_release);
        }
    }

    void openPage() {
        if (mWindow) { mWindow->show(mTitle); return; }
        auto window = desk::window(640, 400, true);
        int width = 640, height = 400;
        bool resizes = false;
        if (!mPlugin->open(*window, width, height, resizes)) { say({"nopage"}); return; }
        mWindow = std::move(window);
        if (!resizes) mWindow->dragged = nullptr;
        mWindow->resize(width, height);
        mWindow->closed = [this] { desk::post([this] { closePage(); }); };
        mWindow->show(mTitle);
        say({"opened"});
    }
    void closePage() {
        if (!mWindow) return;
        mPlugin->close();
        mWindow.reset();
        say({"closed"});
    }

    std::unique_ptr<Plugin> mPlugin;
    std::unique_ptr<SharedWire> mWire;
    std::string mTitle;
    std::unique_ptr<Window> mWindow;
    std::vector<uint64_t> mKnobs;
    double mRate = 48000;
    bool mOffline = false;
    std::atomic<bool> mGoing{false};
    std::thread mThread;
};

int go(const std::vector<std::string>& args) {
    ownVoice();
    try {
        if (args.size() >= 3 && args[0] == "scan") {
            desk::begin();
            for (const auto& f : format(args[1]).list(args[2])) say({"found", f.id, f.name, f.maker, f.version, f.kind, f.instrument ? "1" : "0"});
            say({"done"});
            std::_Exit(0);  // without waiting for what a plug-in does on its way out
        }
        if (args.size() >= 5 && args[0] == "run") {
            desk::begin();
            auto wire = SharedWire::open(args[4]);
            auto host = std::make_unique<Host>(format(args[1]).load(args[2], args[3]), std::move(wire), args.size() > 5 ? args[5] : "Plug-in");
            say({"loaded"});
            auto* h = host.get();
            // When the app is gone, so is the other end of this.
            std::thread([h] {
                for (std::string line; std::getline(std::cin, line);) {
                    if (!line.empty() && line.back() == '\r') line.pop_back();
                    const auto words = split(line);
                    if (words.empty()) continue;
                    if (words[0] == "die") std::abort();  // for testing what happens then
                    desk::post([h, words] { try { h->command(words); } catch (const std::exception& e) { say({"error", e.what()}); } });
                }
                desk::quit(0);
                std::this_thread::sleep_for(std::chrono::seconds(3));
                std::_Exit(0);
            }).detach();
            const int code = desk::run();
            host.reset();
            std::_Exit(code);
        }
    } catch (const std::exception& e) {
        say({"error", e.what()});
        std::_Exit(1);
    }
    say({"error", "usage: riffforge-plugin scan <format> <path>"});
    return 2;
}
}  // namespace

#ifdef _WIN32
int main() {
    int n = 0;
    std::vector<std::string> args;
    LPWSTR* all = CommandLineToArgvW(GetCommandLineW(), &n);
    for (int i = 1; i < n; ++i) {
        std::string s(static_cast<size_t>(WideCharToMultiByte(CP_UTF8, 0, all[i], -1, nullptr, 0, nullptr, nullptr)), '\0');
        WideCharToMultiByte(CP_UTF8, 0, all[i], -1, s.data(), static_cast<int>(s.size()), nullptr, nullptr);
        s.pop_back();
        args.push_back(s);
    }
    return go(args);
}
#else
int main(int n, char** all) { return go({all + 1, all + n}); }
#endif
