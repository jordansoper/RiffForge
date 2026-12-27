#pragma once
// A plug-in of any format, as the host program sees it. Everything is called on the main thread but process() and flush().
#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "Wire.h"

namespace riff {

struct Found { std::string id, name, maker, version, kind; bool instrument = false; };  // one that is in a file

struct Param {
    uint64_t id = 0;
    std::string name, group;
    float value = 0.f, def = 0.f;  // 0 to 1, whatever the plug-in counts in
    int steps = 0;                 // how many it goes in, or 0 for smoothly
};

// Settings on their way to the audio thread, from the main thread alone.
class Changes {
public:
    void push(uint64_t id, double value) { std::lock_guard lock(mLock); mNew.push_back({id, value}); }
    struct Change { uint64_t id; double value; };
    // Never waits: what cannot be had now comes with the next block.
    void take(std::vector<Change>& out) {
        out.clear();
        if (std::unique_lock lock(mLock, std::try_to_lock); lock.owns_lock()) out.swap(mNew);
    }
private:
    std::mutex mLock;
    std::vector<Change> mNew;
};

// A window to put a plug-in's own page in.
class Window {
public:
    virtual ~Window() = default;
    virtual void* view() = 0;  // an X11 window, an HWND or an NSView
    virtual void resize(int width, int height) = 0;
    virtual void show(const std::string& title) = 0;
    std::function<void()> closed;
    std::function<void(int&, int&)> dragged;  // to a size, which it may change
};

class Plugin {
public:
    virtual ~Plugin() = default;
    virtual void start(double rate, int block, bool offline) = 0;  // throws std::exception
    virtual void stop() = 0;
    virtual std::vector<Param> params() = 0;
    virtual std::string text(uint64_t id, double value) = 0;
    virtual void set(uint64_t id, double value) = 0;
    virtual std::string save() = 0;
    virtual void restore(const std::string& state) = 0;  // throws std::exception
    virtual int latency() = 0;
    virtual void process(Wire& w, const std::vector<uint64_t>& knobs) = 0;  // audio thread
    virtual void flush() = 0;                                              // audio thread, while there is nothing to play
    virtual bool hasPage() { return false; }
    // Whether it could, and how large it is.
    virtual bool open(Window&, int& width, int& height, bool& resizes) { (void)width; (void)height; (void)resizes; return false; }
    virtual void close() {}
    virtual void idle() {}  // now and then

    // Told on the main thread.
    std::function<void(uint64_t id, double value)> changed;  // by its own page
    std::function<void()> dirty;                              // something that is saved is not as it was
    std::function<void(int, int)> wantsSize;
    std::function<void()> latencyChanged, paramsChanged;
    std::function<void()> restarting;                         // it wants to be stopped and started again
    std::function<void()> flushWanted;                        // any thread
};

using List = std::vector<Found> (*)(const std::string& path);
using Load = std::unique_ptr<Plugin> (*)(const std::string& path, const std::string& id);
std::vector<Found> listClap(const std::string& path);
std::unique_ptr<Plugin> loadClap(const std::string& path, const std::string& id);
std::vector<Found> listVst3(const std::string& path);
std::unique_ptr<Plugin> loadVst3(const std::string& path, const std::string& id);
#ifdef __APPLE__
std::vector<Found> listAu(const std::string& path);
std::unique_ptr<Plugin> loadAu(const std::string& path, const std::string& id);
#endif

// --- What each system has its own of (Desk*.cpp) ---

namespace desk {
void begin();
int run();                                  // until quit()
void quit(int code);
void post(std::function<void()> f);         // runs it on the main thread. Any thread
void urgent();                              // makes this thread one for sound
std::unique_ptr<Window> window(int width, int height, bool resizes);
// For plug-ins on Linux, which have no main loop of their own to use.
int every(int ms, std::function<void()> f);
int watch(int fd, std::function<void()> f);
void drop(int handle);
// The shared library of a plug-in: the file itself, or what is in its bundle.
struct Library {
    explicit Library(const std::string& path);  // throws std::exception
    ~Library();
    void* find(const char* name) const;
    void* handle = nullptr;
    void* bundle = nullptr;  // on a Mac
};
}  // namespace desk

}  // namespace riff
