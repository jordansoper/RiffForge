#pragma once
// What the engine and the program that runs a plug-in share: a block of sound at a time, and a bell to say that there is one.
#include <atomic>
#include <cstdint>
#include <memory>
#include <string>

#include "../../../app/src/main/cpp/core/Guest.h"

namespace riff {

constexpr int kWireBlock = kMaxBlock;

using WireNote = GuestNote;

struct Wire {
    static constexpr uint32_t kMagic = 0x52464731;
    static constexpr int kNotes = 1024;
    std::atomic<uint32_t> magic;
    std::atomic<uint32_t> asked, answered;  // blocks so far. The engine writes the rest while they are equal, the host while they are not.
    std::atomic<int32_t> latency;           // in frames
    std::atomic<uint32_t> ready;            // the plug-in is there and has been started
    int32_t frames, playing, offline, numerator, denominator, notes;
    double bpm, beat, bar;                  // at the start of the block, and where its bar began, in quarter notes
    WireNote note[kNotes];
    float sound[2][kWireBlock];
};
static_assert(std::atomic<uint32_t>::is_always_lock_free);

// Memory that two programs see, by name. The one that makes it takes the name away again when it closes.
class SharedWire {
public:
    static std::unique_ptr<SharedWire> make(const std::string& name);  // throws std::exception
    static std::unique_ptr<SharedWire> open(const std::string& name);
    ~SharedWire();
    Wire& operator*() const { return *mWire; }
    Wire* operator->() const { return mWire; }
    void ring() noexcept;  // safe on an audio thread
    bool wait() noexcept;  // until it rings. False if that is no longer possible

private:
    SharedWire() = default;
    static std::unique_ptr<SharedWire> map(const std::string& name, bool make);
    std::string mName;
    bool mMade = false;
    Wire* mWire = nullptr;
    [[maybe_unused]] void* mBell = nullptr;
#ifdef _WIN32
    void* mFile = nullptr;
    bool mPipe = false;  // the bell is one
#elif defined(__ANDROID__)
    int mPipe = -1;
#endif
};

}  // namespace riff
