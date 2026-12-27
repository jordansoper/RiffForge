/* A small window like an installer's, to test the screen with: it says what is typed and clicked. Built for 32 and for 64 bits. */
#include <math.h>
#include <stdio.h>
#include <windows.h>

static LRESULT CALLBACK handle(HWND h, UINT m, WPARAM w, LPARAM l) {
    if (m == WM_CREATE) {
        CreateWindowW(L"EDIT", L"", WS_CHILD | WS_VISIBLE | WS_BORDER, 20, 80, 200, 24, h, (HMENU)8, 0, 0);
        CreateWindowW(L"BUTTON", L"Next >", WS_CHILD | WS_VISIBLE, 20, 120, 100, 30, h, (HMENU)7, 0, 0);
    }
    if (m == WM_COMMAND && LOWORD(w) == 7) { char t[64]; GetDlgItemTextA(h, 8, t, 64); printf("clicked with '%s'\n", t); fflush(stdout); PostQuitMessage(0); }
    return DefWindowProcW(h, m, w, l);
}
int main(void) {
    volatile double x = 0.3;
    WNDCLASSW c = {0};
    RECT r = {0, 0, 400, 200};
    HWND h;
    MSG m;
    c.lpfnWndProc = handle; c.lpszClassName = L"RiffForgeTest"; c.hbrBackground = (HBRUSH)(COLOR_BTNFACE + 1);
    RegisterClassW(&c);
    printf("%d bits, %.6f %.6f\n", (int)sizeof(void*) * 8, exp2(x) - 1, sin(x));  /* old floating point instructions */
    AdjustWindowRect(&r, WS_OVERLAPPEDWINDOW, FALSE);
    /* so that what is inside begins at 100, 100 */
    h = CreateWindowW(L"RiffForgeTest", L"Set-up", WS_OVERLAPPEDWINDOW | WS_VISIBLE, 100 + r.left, 100 + r.top, r.right - r.left, r.bottom - r.top, 0, 0, 0, 0);
    printf("window %d\n", h != 0); fflush(stdout);
    while (GetMessageW(&m, 0, 0, 0) > 0) { TranslateMessage(&m); DispatchMessageW(&m); }
    return 0;
}
