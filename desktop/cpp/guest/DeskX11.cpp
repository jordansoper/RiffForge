// Windows, timers and libraries on Linux.
#include <X11/Xatom.h>
#include <X11/Xlib.h>
#include <X11/Xutil.h>
#include <dlfcn.h>
#include <poll.h>
#include <pthread.h>
#include <sched.h>
#include <sys/eventfd.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <deque>
#include <filesystem>
#include <map>
#include <stdexcept>

#include "Plugin.h"

namespace riff::desk {
namespace {
using Clock = std::chrono::steady_clock;
struct Timer { std::chrono::milliseconds every; Clock::time_point next; std::function<void()> f; };
struct Fd { int fd; std::function<void()> f; };
std::map<int, Timer> gTimers;
std::map<int, Fd> gFds;
int gNext = 0, gWake = -1, gCode = -1;
std::mutex gLock;
std::deque<std::function<void()>> gPosted;
Display* gDisplay = nullptr;
class X11Window;
std::map<::Window, X11Window*> gWindows;

class X11Window final : public Window {
public:
    X11Window(int width, int height) {
        mWindow = XCreateSimpleWindow(gDisplay, DefaultRootWindow(gDisplay), 0, 0, static_cast<unsigned>(width), static_cast<unsigned>(height), 0, 0, 0);
        XSelectInput(gDisplay, mWindow, StructureNotifyMask | SubstructureNotifyMask | PropertyChangeMask);
        Atom gone = XInternAtom(gDisplay, "WM_DELETE_WINDOW", False);
        XSetWMProtocols(gDisplay, mWindow, &gone, 1);
        gWindows[mWindow] = this;
        XSync(gDisplay, False);
    }
    ~X11Window() override { gWindows.erase(mWindow); XDestroyWindow(gDisplay, mWindow); XSync(gDisplay, False); }
    void* view() override { return reinterpret_cast<void*>(static_cast<uintptr_t>(mWindow)); }
    void resize(int w, int h) override {
        mWidth = w; mHeight = h;
        XSizeHints hints{};
        if (!dragged) { hints.flags = PMinSize | PMaxSize; hints.min_width = hints.max_width = w; hints.min_height = hints.max_height = h; }
        XSetWMNormalHints(gDisplay, mWindow, &hints);
        XResizeWindow(gDisplay, mWindow, static_cast<unsigned>(w), static_cast<unsigned>(h));
        XFlush(gDisplay);
    }
    void show(const std::string& title) override {
        XChangeProperty(gDisplay, mWindow, XInternAtom(gDisplay, "_NET_WM_NAME", False), XInternAtom(gDisplay, "UTF8_STRING", False), 8, PropModeReplace, reinterpret_cast<const unsigned char*>(title.data()), static_cast<int>(title.size()));
        XStoreName(gDisplay, mWindow, title.c_str());
        // Over the app, whose window is another program's.
        Atom above = XInternAtom(gDisplay, "_NET_WM_STATE_ABOVE", False);
        XChangeProperty(gDisplay, mWindow, XInternAtom(gDisplay, "_NET_WM_STATE", False), XA_ATOM, 32, PropModeReplace, reinterpret_cast<unsigned char*>(&above), 1);
        XMapRaised(gDisplay, mWindow);
        XFlush(gDisplay);
    }
    void event(const XEvent& e) {
        if (e.type == ClientMessage && static_cast<Atom>(e.xclient.data.l[0]) == XInternAtom(gDisplay, "WM_DELETE_WINDOW", False)) { if (closed) closed(); }
        else if (e.type == ConfigureNotify && e.xconfigure.window == mWindow && dragged && (e.xconfigure.width != mWidth || e.xconfigure.height != mHeight)) {
            mWidth = e.xconfigure.width; mHeight = e.xconfigure.height;
            int w = mWidth, h = mHeight;
            dragged(w, h);
        }
    }
private:
    ::Window mWindow = 0;
    int mWidth = 0, mHeight = 0;
};

void events() {
    while (gDisplay && XPending(gDisplay)) {
        XEvent e;
        XNextEvent(gDisplay, &e);
        if (const auto i = gWindows.find(e.xany.window); i != gWindows.end()) i->second->event(e);
    }
}
}  // namespace

void begin() {
    XInitThreads();
    XSetErrorHandler([](Display*, XErrorEvent*) { return 0; });  // the usual one ends the program
    gWake = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
}
void post(std::function<void()> f) {
    { std::lock_guard lock(gLock); gPosted.push_back(std::move(f)); }
    const uint64_t one = 1;
    [[maybe_unused]] const auto n = ::write(gWake, &one, sizeof one);
}
void quit(int code) { post([code] { gCode = code; }); }
int run() {
    while (gCode < 0) {
        events();
        std::vector<pollfd> fds{{gWake, POLLIN, 0}};
        std::vector<int> ids{0};
        if (gDisplay) { fds.push_back({ConnectionNumber(gDisplay), POLLIN, 0}); ids.push_back(0); }
        for (const auto& [id, f] : gFds) { fds.push_back({f.fd, POLLIN, 0}); ids.push_back(id); }
        auto until = Clock::now() + std::chrono::seconds(1);
        for (const auto& [id, t] : gTimers) until = std::min(until, t.next);
        const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(until - Clock::now()).count() + 1;
        ::poll(fds.data(), fds.size(), static_cast<int>(std::clamp<long long>(ms, 0, 1000)));
        if (fds[0].revents) { uint64_t n; [[maybe_unused]] const auto got = ::read(gWake, &n, sizeof n); }
        std::deque<std::function<void()>> now;
        { std::lock_guard lock(gLock); now.swap(gPosted); }
        for (auto& f : now) f();
        // Any of them may take away others.
        for (size_t i = 1; i < fds.size(); ++i) if (fds[i].revents && ids[i]) if (const auto f = gFds.find(ids[i]); f != gFds.end()) { const auto call = f->second.f; call(); }
        std::vector<int> due;
        for (const auto& [id, t] : gTimers) if (t.next <= Clock::now()) due.push_back(id);
        for (const int id : due) if (const auto t = gTimers.find(id); t != gTimers.end()) { t->second.next = Clock::now() + t->second.every; const auto call = t->second.f; call(); }
    }
    return gCode;
}
int every(int ms, std::function<void()> f) { gTimers[++gNext] = {std::chrono::milliseconds(ms), Clock::now() + std::chrono::milliseconds(ms), std::move(f)}; return gNext; }
int watch(int fd, std::function<void()> f) { gFds[++gNext] = {fd, std::move(f)}; return gNext; }
void drop(int id) { gTimers.erase(id); gFds.erase(id); }

void urgent() {
    sched_param p{};
    p.sched_priority = 60;
    if (pthread_setschedparam(pthread_self(), SCHED_FIFO, &p) != 0) { p.sched_priority = 5; pthread_setschedparam(pthread_self(), SCHED_RR, &p); }  // where the user may
}

std::unique_ptr<Window> window(int width, int height, bool) {
    if (!gDisplay && !(gDisplay = XOpenDisplay(nullptr))) throw std::runtime_error("There is no screen for the plug-in's window.");
    return std::make_unique<X11Window>(width, height);
}

Library::Library(const std::string& path) {
    namespace fs = std::filesystem;
    fs::path file = path;
    if (fs::is_directory(file)) {
#ifdef __aarch64__
        const char* kind = "aarch64-linux";
#else
        const char* kind = "x86_64-linux";
#endif
        file = file / "Contents" / kind / (fs::path(path).stem().string() + ".so");
        if (!fs::exists(file)) throw std::runtime_error("The plug-in is not one for this computer.");
    }
    handle = dlopen(file.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!handle) throw std::runtime_error(dlerror());
}
Library::~Library() = default;  // plug-ins leave threads and handlers behind, so their code stays
void* Library::find(const char* name) const { return dlsym(handle, name); }

}  // namespace riff::desk
