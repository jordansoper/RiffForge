// riffforge-screen.exe: does in Windows what the player does on RiffForge's picture of it. It is told a line at a time:
//   move x y | down x y | up x y | right x y | wheel x y notches | key code | text <UTF-8> | quit
// and says "typing 1" when there is a place for text that has the caret, or "typing 0".
#include <windows.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iostream>
#include <mutex>
#include <string>
#include <thread>

namespace {
void mouse(DWORD what, int x, int y, int data = 0) {
    const int w = GetSystemMetrics(SM_CXSCREEN), h = GetSystemMetrics(SM_CYSCREEN);
    INPUT i{};
    i.type = INPUT_MOUSE;
    // The middle of the pixel, as the scale is another.
    i.mi.dx = static_cast<LONG>((x * 65536LL + 32768) / w); i.mi.dy = static_cast<LONG>((y * 65536LL + 32768) / h);
    i.mi.mouseData = static_cast<DWORD>(data);
    i.mi.dwFlags = MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_MOVE | what;
    SendInput(1, &i, sizeof i);
}
void key(WORD code, WORD sign, DWORD flags) {
    INPUT i[2]{};
    for (auto& k : i) { k.type = INPUT_KEYBOARD; k.ki.wVk = code; k.ki.wScan = sign ? sign : static_cast<WORD>(MapVirtualKeyW(code, MAPVK_VK_TO_VSC)); k.ki.dwFlags = flags; }
    i[1].ki.dwFlags |= KEYEVENTF_KEYUP;
    SendInput(2, i, sizeof i[0]);
}
bool typing() {
    GUITHREADINFO g{};
    g.cbSize = sizeof g;
    if (!GetGUIThreadInfo(0, &g)) return false;
    if (g.hwndCaret) return true;
    wchar_t name[64]{};
    return g.hwndFocus && GetClassNameW(g.hwndFocus, name, 64) && (!lstrcmpiW(name, L"Edit") || wcsstr(name, L"RichEdit") || wcsstr(name, L"RICHEDIT"));
}
}  // namespace

int main() {
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    GetDesktopWindow();
    std::printf("ready %d %d\n", GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN)); std::fflush(stdout);
    std::thread([] {
        for (bool was = false;; Sleep(250)) if (const bool now = typing(); now != was) { was = now; std::printf("typing %d\n", now); std::fflush(stdout); }
    }).detach();
    for (std::string line; std::getline(std::cin, line);) {
        const auto cut = line.find(' ');
        const std::string what = line.substr(0, cut), rest = cut == std::string::npos ? "" : line.substr(cut + 1);
        int x = 0, y = 0, n = 0;
        std::sscanf(rest.c_str(), "%d %d %d", &x, &y, &n);
        if (what == "move") mouse(0, x, y);
        else if (what == "down") { mouse(0, x, y); mouse(MOUSEEVENTF_LEFTDOWN, x, y); }
        else if (what == "up") mouse(MOUSEEVENTF_LEFTUP, x, y);
        else if (what == "right") { mouse(0, x, y); mouse(MOUSEEVENTF_RIGHTDOWN, x, y); mouse(MOUSEEVENTF_RIGHTUP, x, y); }
        else if (what == "wheel") mouse(MOUSEEVENTF_WHEEL, x, y, n * WHEEL_DELTA);
        else if (what == "key") key(static_cast<WORD>(x), 0, 0);
        else if (what == "text") {
            wchar_t w[512];
            const int all = MultiByteToWideChar(CP_UTF8, 0, rest.c_str(), static_cast<int>(rest.size()), w, 512);
            for (int i = 0; i < all; ++i) key(0, static_cast<WORD>(w[i]), KEYEVENTF_UNICODE);
        }
        else if (what == "quit") break;
    }
    std::_Exit(0);
}
