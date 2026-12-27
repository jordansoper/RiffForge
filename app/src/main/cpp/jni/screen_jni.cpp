// The screen that Windows programs draw on: fex/driver/screen.h says how it is shared. Only in RiffForge-fex.
// Kotlin counterpart: com.riffforge.platform.NativeScreen
#include <android/bitmap.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cstring>
#include <map>
#include <string>
#include <vector>

#include "../../../../../fex/driver/screen.h"

#define SCREEN(type, name) extern "C" JNIEXPORT type JNICALL Java_com_riffforge_platform_NativeScreen_##name

namespace {
struct Picture { const uint32_t* pixels; size_t size; };
struct Screen {
    std::string folder;
    riff_screen* table = nullptr;
    std::map<int, Picture> pictures;  // by the number of the file
    const uint32_t* picture(int number, size_t size) {
        if (const auto p = pictures.find(number); p != pictures.end()) return p->second.size >= size ? p->second.pixels : nullptr;
        const int fd = open((folder + "/s" + std::to_string(number)).c_str(), O_RDONLY | O_CLOEXEC);
        if (fd < 0) return nullptr;
        struct stat st{};
        void* at = fstat(fd, &st) || static_cast<size_t>(st.st_size) < size ? MAP_FAILED : mmap(nullptr, size, PROT_READ, MAP_SHARED, fd, 0);
        close(fd);
        if (at == MAP_FAILED) return nullptr;
        pictures[number] = {static_cast<const uint32_t*>(at), size};
        return static_cast<const uint32_t*>(at);
    }
};
Screen* screen(jlong h) { return reinterpret_cast<Screen*>(h); }
}  // namespace

// Makes a new one, with nothing on it. The folder is empty. 0 if it is not possible.
SCREEN(jlong, open)(JNIEnv* env, jobject, jstring folder, jint width, jint height) {
    const char* s = env->GetStringUTFChars(folder, nullptr);
    auto* me = new Screen{s, nullptr, {}};
    env->ReleaseStringUTFChars(folder, s);
    const int fd = open((me->folder + "/table").c_str(), O_RDWR | O_CREAT | O_CLOEXEC, 0600);
    void* at = fd < 0 || ftruncate(fd, sizeof(riff_screen)) ? MAP_FAILED : mmap(nullptr, sizeof(riff_screen), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (fd >= 0) close(fd);
    if (at == MAP_FAILED) { delete me; return 0; }
    me->table = static_cast<riff_screen*>(at);
    me->table->width = width; me->table->height = height; me->table->magic = RIFF_SCREEN_MAGIC;
    return reinterpret_cast<jlong>(me);
}
SCREEN(jint, changes)(JNIEnv*, jobject, jlong h) { return __atomic_load_n(&screen(h)->table->changes, __ATOMIC_ACQUIRE); }

// Puts what is shown into `out`, the farthest first, 8 numbers for each: its place in the table, hwnd, left, top, width, height, surface, drawn. Says how many there are.
SCREEN(jint, read)(JNIEnv* env, jobject, jlong h, jintArray out) {
    auto& s = *screen(h);
    std::vector<std::pair<int, int>> order;
    std::vector<int> used;
    for (int i = 0; i < RIFF_SCREEN_WINDOWS; ++i) {
        auto& w = s.table->windows[i];
        if (!__atomic_load_n(&w.hwnd, __ATOMIC_ACQUIRE)) continue;
        if (w.pid > 0 && kill(w.pid, 0) && errno == ESRCH) {  // it was stopped, and took nothing along
            if (w.surface) unlink((s.folder + "/s" + std::to_string(w.surface)).c_str());
            w.shown = 0; w.surface = 0; __atomic_store_n(&w.hwnd, 0, __ATOMIC_RELEASE);
            continue;
        }
        if (w.surface) used.push_back(w.surface);
        if (w.shown && w.surface && w.right > w.left && w.bottom > w.top) order.emplace_back(w.z, i);
    }
    for (auto p = s.pictures.begin(); p != s.pictures.end();) {
        if (std::find(used.begin(), used.end(), p->first) != used.end()) { ++p; continue; }
        munmap(const_cast<uint32_t*>(p->second.pixels), p->second.size); p = s.pictures.erase(p);
    }
    std::sort(order.begin(), order.end());
    std::vector<jint> all;
    for (const auto& [z, i] : order) { const auto& w = s.table->windows[i]; for (const int v : {i, w.hwnd, w.left, w.top, w.right - w.left, w.bottom - w.top, w.surface, w.drawn}) all.push_back(v); }
    const auto n = std::min<jsize>(static_cast<jsize>(all.size()), env->GetArrayLength(out));
    env->SetIntArrayRegion(out, 0, n, all.data());
    return n / 8;
}

// What is in window `i`, into a bitmap of its size. False if it is gone.
SCREEN(jboolean, copy)(JNIEnv* env, jobject, jlong h, jint i, jobject bitmap) {
    auto& s = *screen(h);
    const riff_window w = s.table->windows[i];
    if (w.surface <= 0 || w.width <= 0 || w.height <= 0 || w.width > 16384 || w.height > 16384) return false;
    const auto* from = s.picture(w.surface, static_cast<size_t>(w.width) * static_cast<size_t>(w.height) * 4);
    AndroidBitmapInfo info;
    void* to = nullptr;
    if (!from || AndroidBitmap_getInfo(env, bitmap, &info) || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || AndroidBitmap_lockPixels(env, bitmap, &to)) return false;
    const int wide = static_cast<int>(info.width), left = std::clamp(w.x, 0, wide), right = std::clamp(w.x + w.width, left, wide);
    for (int y = 0; y < static_cast<int>(info.height); ++y) {
        auto* row = reinterpret_cast<uint32_t*>(static_cast<char*>(to) + static_cast<size_t>(y) * info.stride);
        if (y < w.y || y >= w.y + w.height) { std::fill_n(row, wide, 0u); continue; }
        std::fill(row, row + left, 0u); std::fill(row + right, row + wide, 0u);
        std::memcpy(row + left, from + static_cast<ptrdiff_t>(y - w.y) * w.width + (left - w.x), static_cast<size_t>(right - left) * 4);
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return true;
}
