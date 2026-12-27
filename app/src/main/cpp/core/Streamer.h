#pragma once
#include <condition_variable>
#include <map>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

#include "EngineCore.h"

namespace riff {

// Reads long audio files a few seconds ahead of the playhead, so that the audio thread never waits for storage and a
// song may be longer than memory. Looks at where the engine is, what it is about to play and whether it goes round a
// cycle. follow() and settle() are for control threads, one at a time.
class Streamer {
public:
    explicit Streamer(EngineCore& core) : mCore(core) {}
    ~Streamer();

    // Tells it what the engine is about to be given. With `background` a thread does the reading from here on.
    void follow(const Arrangement& song, bool background = true);
    // Waits, but not for long, until playing from `beat` can start.
    void settle(double beat);
    // Reads what is needed around `beat` here and now. Not together with a background thread.
    void fill(double beat);

    static constexpr double kAhead = 3.0;           // seconds
    static constexpr size_t kSpare = 64u << 20;     // bytes that may stay for later when nothing needs them now
    size_t held() const noexcept { return mHeld.load(); }

private:
    struct Want { double due; const Clip* clip; int64_t block; };
    struct Loaded { std::shared_ptr<const Sample> sample; uint64_t used; };
    struct Song { Arrangement parts; double bpm = 120.0; };
    using Key = std::pair<const Stream*, int64_t>;

    void look(const Song& song, double from, double delay, double length, std::vector<Want>& out) const;
    bool pass(const Song& song, const std::vector<double>& places, const uint32_t* ask);
    void release();
    void run();

    EngineCore& mCore;
    std::map<Key, Loaded> mLoaded;  // only for whoever does the reading
    std::atomic<size_t> mHeld{0};
    uint64_t mTurn = 0;

    std::mutex mLock;  // the rest
    std::condition_variable mWake, mDone;
    std::shared_ptr<const Song> mSong;
    double mAskBeat = -1.0;
    std::atomic<uint32_t> mAsked{0};
    uint32_t mAnswered = 0;
    std::chrono::steady_clock::time_point mAskedAt{};
    bool mStop = false;
    std::thread mThread;
};

}  // namespace riff
