// Windows, timers and libraries on Windows.
#include <windows.h>
#include <avrt.h>
#include <objbase.h>

#include <deque>
#include <filesystem>
#include <map>
#include <stdexcept>

#include "Plugin.h"

namespace riff::desk {
namespace {
constexpr UINT kPosted = WM_APP + 1;
constexpr wchar_t kClass[] = L"RiffForgePlugin";
HWND gHidden = nullptr;
std::mutex gLock;
std::deque<std::function<void()>> gPosted;
std::map<int, std::function<void()>> gTimers;
int gNext = 0;

std::wstring wide(const std::string& s) {
    std::wstring out(static_cast<size_t>(MultiByteToWideChar(CP_UTF8, 0, s.c_str(), static_cast<int>(s.size()), nullptr, 0)), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.c_str(), static_cast<int>(s.size()), out.data(), static_cast<int>(out.size()));
    return out;
}

class WinWindow final : public Window {
public:
    WinWindow(int width, int height) {
        mWindow = CreateWindowExW(WS_EX_TOPMOST, kClass, L"", kFixed, CW_USEDEFAULT, CW_USEDEFAULT, width, height, nullptr, nullptr, GetModuleHandleW(nullptr), nullptr);
        if (!mWindow) throw std::runtime_error("There is no screen for the plug-in's window.");
        SetWindowLongPtrW(mWindow, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(this));
    }
    ~WinWindow() override { SetWindowLongPtrW(mWindow, GWLP_USERDATA, 0); DestroyWindow(mWindow); }
    void* view() override { return mWindow; }
    void resize(int w, int h) override {
        const DWORD style = dragged ? kFixed | WS_THICKFRAME | WS_MAXIMIZEBOX : kFixed;
        SetWindowLongPtrW(mWindow, GWL_STYLE, static_cast<LONG_PTR>(style | (IsWindowVisible(mWindow) ? WS_VISIBLE : 0)));
        RECT r{0, 0, w, h};
        AdjustWindowRectExForDpi(&r, style, FALSE, WS_EX_TOPMOST, GetDpiForWindow(mWindow));
        mOwn = true;
        SetWindowPos(mWindow, nullptr, 0, 0, r.right - r.left, r.bottom - r.top, SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
        mOwn = false;
    }
    void show(const std::string& title) override { SetWindowTextW(mWindow, wide(title).c_str()); ShowWindow(mWindow, SW_SHOWNORMAL); SetForegroundWindow(mWindow); }
    void sized(int w, int h) { if (!mOwn && dragged && w > 0 && h > 0) dragged(w, h); }
private:
    static constexpr DWORD kFixed = WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX | WS_CLIPCHILDREN | WS_CLIPSIBLINGS;
    HWND mWindow = nullptr;
    bool mOwn = false;
};

LRESULT CALLBACK handle(HWND h, UINT m, WPARAM w, LPARAM l) {
    if (h == gHidden) {
        if (m == kPosted) {
            std::deque<std::function<void()>> now;
            { std::lock_guard lock(gLock); now.swap(gPosted); }
            for (auto& f : now) f();
            return 0;
        }
        if (m == WM_TIMER) { if (const auto t = gTimers.find(static_cast<int>(w)); t != gTimers.end()) { const auto call = t->second; call(); } return 0; }
    } else if (auto* me = reinterpret_cast<WinWindow*>(GetWindowLongPtrW(h, GWLP_USERDATA))) {
        if (m == WM_CLOSE) { if (me->closed) me->closed(); return 0; }
        if (m == WM_SIZE) { me->sized(LOWORD(l), HIWORD(l)); return 0; }
    }
    return DefWindowProcW(h, m, w, l);
}
}  // namespace

void begin() {
    SetErrorMode(SEM_FAILCRITICALERRORS | SEM_NOGPFAULTERRORBOX | SEM_NOOPENFILEERRORBOX);  // no boxes for a file that is missing
    OleInitialize(nullptr);
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    WNDCLASSEXW c{};
    c.cbSize = sizeof c; c.lpfnWndProc = handle; c.hInstance = GetModuleHandleW(nullptr); c.lpszClassName = kClass; c.hCursor = LoadCursorW(nullptr, reinterpret_cast<LPCWSTR>(IDC_ARROW));
    RegisterClassExW(&c);
    gHidden = CreateWindowExW(0, kClass, L"", 0, 0, 0, 0, 0, HWND_MESSAGE, nullptr, c.hInstance, nullptr);
}
void post(std::function<void()> f) { { std::lock_guard lock(gLock); gPosted.push_back(std::move(f)); } PostMessageW(gHidden, kPosted, 0, 0); }
void quit(int code) { post([code] { PostQuitMessage(code); }); }
int run() {
    MSG m;
    while (GetMessageW(&m, nullptr, 0, 0) > 0) { TranslateMessage(&m); DispatchMessageW(&m); }
    return static_cast<int>(m.wParam);
}
int every(int ms, std::function<void()> f) { gTimers[++gNext] = std::move(f); SetTimer(gHidden, static_cast<UINT_PTR>(gNext), static_cast<UINT>(ms), nullptr); return gNext; }
int watch(int, std::function<void()>) { return ++gNext; }
void drop(int id) { if (gTimers.erase(id)) KillTimer(gHidden, static_cast<UINT_PTR>(id)); }
void urgent() {
    DWORD task = 0;
    // Wine says yes to the first and does nothing.
    const bool wine = GetProcAddress(GetModuleHandleW(L"ntdll.dll"), "wine_get_version") != nullptr;
    if (wine || !AvSetMmThreadCharacteristicsW(L"Pro Audio", &task)) SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_TIME_CRITICAL);
}
std::unique_ptr<Window> window(int width, int height, bool) { return std::make_unique<WinWindow>(width, height); }

Library::Library(const std::string& path) {
    namespace fs = std::filesystem;
    fs::path file = wide(path);
    if (fs::is_directory(file)) file = file / L"Contents" / L"x86_64-win" / file.filename();
    if (!fs::exists(file)) throw std::runtime_error("The plug-in is not one for this computer.");
    handle = LoadLibraryExW(file.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
    if (!handle) throw std::runtime_error("Windows could not load the plug-in (" + std::to_string(GetLastError()) + ").");
}
Library::~Library() = default;  // plug-ins leave threads and handlers behind, so their code stays
void* Library::find(const char* name) const { return reinterpret_cast<void*>(GetProcAddress(static_cast<HMODULE>(handle), name)); }

}  // namespace riff::desk
