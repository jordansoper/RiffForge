// A window that draws a triangle with OpenGL, as newer plug-ins do in one way or another, for test.sh: gl.exe [seconds]
#include <windows.h>
#include <GL/gl.h>
#include <stdio.h>
#include <stdlib.h>
static LRESULT CALLBACK proc(HWND h, UINT m, WPARAM w, LPARAM l) { return DefWindowProcW(h, m, w, l); }
int main(int argc, char** argv) {
    WNDCLASSW c = {.lpfnWndProc = proc, .lpszClassName = L"gl"};
    RegisterClassW(&c);
    HWND h = CreateWindowW(L"gl", L"OpenGL", WS_OVERLAPPEDWINDOW | WS_VISIBLE, 100, 100, 420, 340, 0, 0, 0, 0);
    HDC dc = GetDC(h);
    PIXELFORMATDESCRIPTOR f = {sizeof f, 1, PFD_DRAW_TO_WINDOW | PFD_SUPPORT_OPENGL | PFD_DOUBLEBUFFER, PFD_TYPE_RGBA, 32};
    if (!SetPixelFormat(dc, ChoosePixelFormat(dc, &f), &f)) { puts("no format"); return 1; }
    HGLRC gl = wglCreateContext(dc);
    if (!wglMakeCurrent(dc, gl)) { puts("no context"); return 1; }
    const char *name = (const char*)glGetString(GL_RENDERER), *version = (const char*)glGetString(GL_VERSION);
    const DWORD begun = GetTickCount(), time = (argc > 1 ? atoi(argv[1]) : 5) * 1000;
    int n = 0;
    MSG m;
    do {
        while (PeekMessageW(&m, 0, 0, 0, PM_REMOVE)) DispatchMessageW(&m);
        glClearColor(.1f, .3f, .5f, 1); glClear(GL_COLOR_BUFFER_BIT); glBegin(GL_TRIANGLES);
        glColor3f(1, 0, 0); glVertex2f(-.8f, -.8f); glColor3f(0, 1, 0); glVertex2f(.8f, -.8f); glColor3f(0, 0, 1); glVertex2f(0, .8f);
        glEnd(); SwapBuffers(dc); n++;
    } while (GetTickCount() - begun < time);
    // What the window has, and not only what OpenGL thinks it has.
    const COLORREF at = GetPixel(dc, 200, 200);
    printf("%s, %s: %d pictures a second, %s\n", name, version, n * 1000 / (int)time, GetRValue(at) + GetGValue(at) + GetBValue(at) > 200 && GetBValue(at) != 128 ? "drawn" : "not in the window");
    return 0;
}
