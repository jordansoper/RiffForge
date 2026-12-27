// Says whether this device's graphics chip can draw for Windows programs, and how fast: draws with OpenGL as Wine's Direct3D does, and looks at the result.
//   draws      prints: <renderer>|<version>|<milliseconds for a picture of 1024 x 640>
// The Mesa beside it chooses: the chip by way of Vulkan, or else the processor. LIBGL_ALWAYS_SOFTWARE=1 is the processor. It is a program of its own, as a driver may crash.
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl32.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>

enum { W = 1024, H = 640, Times = 30 };
static int fail(const char* what) { fprintf(stderr, "%s\n", what); return 1; }
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1e3 + t.tv_nsec / 1e6; }

int main(void) {
    void* egl = dlopen("libEGL_mesa.so", RTLD_NOW);
    if (!egl) return fail(dlerror());
    __typeof__(&eglGetProcAddress) get = dlsym(egl, "eglGetProcAddress");
#define GET(type, name) __typeof__(&type##name) p##name = (void*)get(#type #name); if (!p##name) return fail(#name)
    GET(egl, GetPlatformDisplay); GET(egl, Initialize); GET(egl, BindAPI); GET(egl, CreateContext); GET(egl, MakeCurrent);
    GET(gl, GetString); GET(gl, GetIntegerv); GET(gl, GenTextures); GET(gl, BindTexture); GET(gl, TexImage2D); GET(gl, TexParameteri); GET(gl, GenFramebuffers); GET(gl, BindFramebuffer);
    GET(gl, FramebufferTexture2D); GET(gl, CheckFramebufferStatus); GET(gl, CreateShader); GET(gl, ShaderSource); GET(gl, CompileShader); GET(gl, CreateProgram); GET(gl, AttachShader);
    GET(gl, LinkProgram); GET(gl, GetProgramiv); GET(gl, UseProgram); GET(gl, GenVertexArrays); GET(gl, BindVertexArray); GET(gl, Viewport); GET(gl, DrawArrays); GET(gl, Enable); GET(gl, BlendFunc);
    GET(gl, ReadPixels); GET(gl, GetError); GET(gl, ClearColor); GET(gl, Clear);
    EGLDisplay d = pGetPlatformDisplay(EGL_PLATFORM_SURFACELESS_MESA, NULL, NULL);
    if (!pInitialize(d, NULL, NULL) || !pBindAPI(EGL_OPENGL_API)) return fail("no display");
    EGLContext c = pCreateContext(d, EGL_NO_CONFIG_KHR, EGL_NO_CONTEXT, (const EGLint[]){EGL_CONTEXT_OPENGL_PROFILE_MASK, EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT, EGL_CONTEXT_MAJOR_VERSION, 3, EGL_CONTEXT_MINOR_VERSION, 2, EGL_NONE});
    if (!c || !pMakeCurrent(d, EGL_NO_SURFACE, EGL_NO_SURFACE, c)) return fail("no OpenGL 3.2");

    GLuint t[2], f, v, s[2], p = pCreateProgram();
    static unsigned grey[64 * 64], out[W * H];
    for (int i = 0; i < 64 * 64; i++) grey[i] = 0xff808080;
    pGenTextures(2, t);
    for (int i = 0; i < 2; i++) {
        pBindTexture(GL_TEXTURE_2D, t[i]);
        pTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        if (i) pTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 64, 64, 0, 0x80E1 /* BGRA */, GL_UNSIGNED_BYTE, grey);
        else pTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, W, H, 0, 0x80E1, GL_UNSIGNED_BYTE, NULL);
    }
    pGenFramebuffers(1, &f); pBindFramebuffer(GL_FRAMEBUFFER, f); pFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t[0], 0);
    if (pCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return fail("no framebuffer");
    const char* source[2] = {
        "#version 150\nout vec2 at; void main() { at = vec2(gl_VertexID & 1, gl_VertexID >> 1); gl_Position = vec4(at * 2.0 - 1.0, 0.0, 1.0); }",
        "#version 150\nuniform sampler2D from; in vec2 at; out vec4 c; void main() { c = vec4(texture(from, at).rg, at.x, 0.5); }"};
    for (int i = 0; i < 2; i++) { s[i] = pCreateShader(i ? GL_FRAGMENT_SHADER : GL_VERTEX_SHADER); pShaderSource(s[i], 1, &source[i], NULL); pCompileShader(s[i]); pAttachShader(p, s[i]); }
    GLint good = 0;
    pLinkProgram(p); pGetProgramiv(p, GL_LINK_STATUS, &good);
    if (!good) return fail("no shaders");
    pUseProgram(p); pGenVertexArrays(1, &v); pBindVertexArray(v); pViewport(0, 0, W, H); pEnable(GL_BLEND); pBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    double begun = 0; int done = 0;
    for (int i = 0; i <= Times; i++) {  // the first has shaders to make
        if (i == 1) begun = now();
        pClearColor(0, 0, 0, 1); pClear(GL_COLOR_BUFFER_BIT);
        for (int k = 0; k < 4; k++) pDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        pReadPixels(0, 0, W, H, 0x80E1, GL_UNSIGNED_BYTE, out);
        done = i;
        if (i && now() - begun > 3000) break;
    }
    const double each = (now() - begun) / done;
    // Grey four times at half over black: 0.5 * 15 / 16. Blue grows from left to right.
    const unsigned left = out[W * (H / 2) + 8], right = out[W * (H / 2) + W - 8];
    const int red = left >> 16 & 255, green = left >> 8 & 255, blue = (int)(right & 255) - (int)(left & 255);
    if (pGetError() || abs(red - 120) > 4 || abs(green - 120) > 4 || abs(blue - 235) > 8) { fprintf(stderr, "drawn wrongly: %08x %08x\n", left, right); return 2; }
    printf("%s|%s|%.1f\n", (const char*)pGetString(GL_RENDERER), (const char*)pGetString(GL_VERSION), each);
    fflush(stdout); _Exit(0);
}
