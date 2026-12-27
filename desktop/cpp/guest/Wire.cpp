#include "Wire.h"

#include <cerrno>
#include <stdexcept>

#ifdef _WIN32
#include <windows.h>
#else
#include <fcntl.h>
#include <semaphore.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

namespace riff {

std::unique_ptr<SharedWire> SharedWire::make(const std::string& name) { return map(name, true); }
std::unique_ptr<SharedWire> SharedWire::open(const std::string& name) { return map(name, false); }

#ifdef _WIN32

std::unique_ptr<SharedWire> SharedWire::map(const std::string& name, bool make) {
    std::unique_ptr<SharedWire> w(new SharedWire);
    w->mName = name; w->mMade = make;
    // A path is that of a file and a pipe which an app on Android made, when this runs there in Wine.
    if (!make && name.find('\\') != std::string::npos) {
        const auto open = [](const std::string& path) { const HANDLE h = CreateFileA(path.c_str(), GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_EXISTING, 0, nullptr); return h == INVALID_HANDLE_VALUE ? nullptr : h; };
        if (const HANDLE f = open(name)) { w->mFile = CreateFileMappingA(f, nullptr, PAGE_READWRITE, 0, sizeof(Wire), nullptr); CloseHandle(f); }
        if (w->mFile) w->mWire = static_cast<Wire*>(MapViewOfFile(w->mFile, FILE_MAP_ALL_ACCESS, 0, 0, sizeof(Wire)));
        w->mBell = open(name + "b"); w->mPipe = true;
        if (!w->mWire || !w->mBell) throw std::runtime_error("There is no shared memory for the plug-in.");
        if (w->mWire->magic != Wire::kMagic) throw std::runtime_error("The plug-in host is of another version.");
        return w;
    }
    const std::string file = "Local\\" + name, bell = file + "b";
    w->mFile = make ? CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0, sizeof(Wire), file.c_str()) : OpenFileMappingA(FILE_MAP_ALL_ACCESS, FALSE, file.c_str());
    if (w->mFile) w->mWire = static_cast<Wire*>(MapViewOfFile(w->mFile, FILE_MAP_ALL_ACCESS, 0, 0, sizeof(Wire)));
    w->mBell = make ? CreateSemaphoreA(nullptr, 0, 1 << 20, bell.c_str()) : OpenSemaphoreA(SEMAPHORE_ALL_ACCESS, FALSE, bell.c_str());
    if (!w->mWire || !w->mBell) throw std::runtime_error("There is no shared memory for the plug-in.");
    if (make) w->mWire->magic = Wire::kMagic;
    else if (w->mWire->magic != Wire::kMagic) throw std::runtime_error("The plug-in host is of another version.");
    return w;
}
SharedWire::~SharedWire() {
    if (mWire) UnmapViewOfFile(mWire);
    if (mFile) CloseHandle(mFile);
    if (mBell) CloseHandle(mBell);
}
void SharedWire::ring() noexcept {
    DWORD n;
    const char c = 1;
    if (mPipe) WriteFile(mBell, &c, 1, &n, nullptr); else ReleaseSemaphore(mBell, 1, nullptr);
}
bool SharedWire::wait() noexcept {
    DWORD n = 0;
    char c;
    return mPipe ? ReadFile(mBell, &c, 1, &n, nullptr) && n == 1 : WaitForSingleObject(mBell, INFINITE) == WAIT_OBJECT_0;
}

#elif defined(__ANDROID__)

// Both ends are of this app, one of them in Wine, which knows files and pipes but not Android's shared memory. The name is a path.
std::unique_ptr<SharedWire> SharedWire::map(const std::string& name, bool make) {
    std::unique_ptr<SharedWire> w(new SharedWire);
    w->mName = name; w->mMade = make;
    const std::string bell = name + "b";
    const int file = ::open(name.c_str(), make ? O_CREAT | O_EXCL | O_RDWR | O_CLOEXEC : O_RDWR | O_CLOEXEC, 0600);
    if (file < 0) { w->mMade = false; throw std::runtime_error("There is no shared memory for the plug-in."); }
    void* at = make && ftruncate(file, sizeof(Wire)) != 0 ? MAP_FAILED : mmap(nullptr, sizeof(Wire), PROT_READ | PROT_WRITE, MAP_SHARED, file, 0);
    close(file);
    if (at != MAP_FAILED) w->mWire = static_cast<Wire*>(at);
    if (make) mkfifo(bell.c_str(), 0600);
    w->mPipe = ::open(bell.c_str(), O_RDWR | O_CLOEXEC | (make ? O_NONBLOCK : 0));  // the end that rings never waits
    if (!w->mWire || w->mPipe < 0) throw std::runtime_error("There is no shared memory for the plug-in.");
    if (make) w->mWire->magic = Wire::kMagic;
    else if (w->mWire->magic != Wire::kMagic) throw std::runtime_error("The plug-in host is of another version.");
    return w;
}
SharedWire::~SharedWire() {
    if (mWire) munmap(mWire, sizeof(Wire));
    if (mPipe >= 0) close(mPipe);
    if (mMade) { unlink(mName.c_str()); unlink((mName + "b").c_str()); }
}
void SharedWire::ring() noexcept { const char c = 1; [[maybe_unused]] const auto n = write(mPipe, &c, 1); }  // full is as good as rung
bool SharedWire::wait() noexcept {
    char c;
    for (;;) { const auto n = read(mPipe, &c, 1); if (n == 1) return true; if (n == 0 || errno != EINTR) return false; }
}

#else

std::unique_ptr<SharedWire> SharedWire::map(const std::string& name, bool make) {
    std::unique_ptr<SharedWire> w(new SharedWire);
    w->mName = "/" + name; w->mMade = make;  // short: macOS allows 31 letters
    const std::string bell = w->mName + "b";
    const int file = shm_open(w->mName.c_str(), make ? O_CREAT | O_EXCL | O_RDWR : O_RDWR, 0600);
    if (file < 0) { w->mMade = false; throw std::runtime_error("There is no shared memory for the plug-in."); }
    void* at = make && ftruncate(file, sizeof(Wire)) != 0 ? MAP_FAILED : mmap(nullptr, sizeof(Wire), PROT_READ | PROT_WRITE, MAP_SHARED, file, 0);
    close(file);
    if (at != MAP_FAILED) w->mWire = static_cast<Wire*>(at);
    auto* s = sem_open(bell.c_str(), make ? O_CREAT | O_EXCL : 0, 0600, 0);
    if (s != SEM_FAILED) w->mBell = s;
    if (!w->mWire || !w->mBell) throw std::runtime_error("There is no shared memory for the plug-in.");
    if (make) w->mWire->magic = Wire::kMagic;
    else if (w->mWire->magic != Wire::kMagic) throw std::runtime_error("The plug-in host is of another version.");
    return w;
}
SharedWire::~SharedWire() {
    if (mWire) munmap(mWire, sizeof(Wire));
    if (mBell) sem_close(static_cast<sem_t*>(mBell));
    if (mMade) { shm_unlink(mName.c_str()); sem_unlink((mName + "b").c_str()); }
}
void SharedWire::ring() noexcept { sem_post(static_cast<sem_t*>(mBell)); }
bool SharedWire::wait() noexcept {
    while (sem_wait(static_cast<sem_t*>(mBell)) != 0) if (errno != EINTR) return false;
    return true;
}

#endif

}  // namespace riff
