#include "Wire.h"

#include <cerrno>
#include <stdexcept>

#ifdef _WIN32
#include <windows.h>
#else
#include <fcntl.h>
#include <semaphore.h>
#include <sys/mman.h>
#include <unistd.h>
#endif

namespace riff {

std::unique_ptr<SharedWire> SharedWire::make(const std::string& name) { return map(name, true); }
std::unique_ptr<SharedWire> SharedWire::open(const std::string& name) { return map(name, false); }

#ifdef _WIN32

std::unique_ptr<SharedWire> SharedWire::map(const std::string& name, bool make) {
    std::unique_ptr<SharedWire> w(new SharedWire);
    w->mName = name; w->mMade = make;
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
void SharedWire::ring() noexcept { ReleaseSemaphore(mBell, 1, nullptr); }
bool SharedWire::wait() noexcept { return WaitForSingleObject(mBell, INFINITE) == WAIT_OBJECT_0; }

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
