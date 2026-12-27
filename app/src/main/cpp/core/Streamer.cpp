#include "Streamer.h"

#include <algorithm>
#include <chrono>
#include <cmath>

namespace riff {
using namespace std::chrono_literals;

Streamer::~Streamer() {
    { std::lock_guard lock(mLock); mStop = true; }
    mWake.notify_all();
    if (mThread.joinable()) mThread.join();
}

void Streamer::follow(const Arrangement& song, bool background) {
    auto next = std::make_shared<Song>();
    for (const auto& c : song.clips) if (c.sample && c.sample->stream && c.end > c.start) next->parts.clips.push_back(c);
    if (!next->parts.clips.empty()) next->parts.tempos = song.tempos;
    std::lock_guard lock(mLock);
    if (next->parts.clips.empty() && !mSong) return;  // nothing to do, now as before
    mSong = std::move(next);
    ++mAsked;
    if (background && !mThread.joinable()) mThread = std::thread([this] { run(); });
    mWake.notify_all();
}

void Streamer::settle(double beat) {
    std::unique_lock lock(mLock);
    if (!mSong || mSong->parts.clips.empty() || !mThread.joinable()) return;
    mAskBeat = beat;
    mAskedAt = std::chrono::steady_clock::now();
    const uint32_t ask = ++mAsked;
    mWake.notify_all();
    mDone.wait_for(lock, 150ms, [&] { return static_cast<int32_t>(mAnswered - ask) >= 0; });
}

void Streamer::fill(double beat) {
    if (mSong && !mSong->parts.clips.empty()) pass(*mSong, {beat}, nullptr);
}

// Lists the blocks needed for playing `length` seconds from a beat that is reached `delay` seconds from now.
void Streamer::look(const Song& song, double from, double delay, double length, std::vector<Want>& out) const {
    const double furthest = from + length * 400.0 / 60.0;  // at the highest tempo there is
    const double bpm = mCore.startBpm();
    for (const auto& c : song.parts.clips) {
        if (c.end <= from || c.start >= furthest) continue;
        const double wait = c.start > from ? song.parts.seconds(from, c.start, bpm) : 0.0;
        if (wait >= length) continue;
        const double rate = c.sample->rate, begin = c.offset + (c.start < from ? song.parts.seconds(c.start, from, bpm) : 0.0);
        const double seconds = std::min(length - wait, song.parts.seconds(std::max(from, c.start), c.end, bpm));
        const auto& stream = *c.sample->stream;
        const int64_t first = std::max<int64_t>(0, static_cast<int64_t>(begin * rate) - 64) >> Stream::kShift;
        const int64_t last = std::min(stream.blocks() - 1, (static_cast<int64_t>((begin + seconds) * rate) + 64) >> Stream::kShift);
        for (int64_t b = first; b <= last; ++b)
            out.push_back({delay + wait + std::max(0.0, static_cast<double>(b << Stream::kShift) / rate - begin), &c, b});
    }
}

// Reads what is missing, the most urgent first. False if `ask` changed meanwhile, so that there is more urgent work.
bool Streamer::pass(const Song& song, const std::vector<double>& places, const uint32_t* ask) {
    std::vector<Want> wants;
    double loopStart = 0, loopEnd = 0;
    const bool loop = mCore.loop(loopStart, loopEnd);
    for (const double at : places) {
        look(song, at, 0.0, kAhead, wants);
        if (!loop || at >= loopEnd) continue;
        const double left = song.parts.seconds(at, loopEnd, mCore.startBpm()), lap = song.parts.seconds(loopStart, loopEnd, mCore.startBpm());
        look(song, loopStart, left, std::min(lap, std::max(1.0, kAhead - left)), wants);
    }
    std::stable_sort(wants.begin(), wants.end(), [](const Want& a, const Want& b) { return a.due < b.due; });
    ++mTurn;
    bool whole = true;
    for (const auto& w : wants) {
        const auto& stream = *w.clip->sample->stream;
        const auto [it, fresh] = mLoaded.try_emplace(Key{&stream, w.block}, Loaded{w.clip->sample, mTurn});
        it->second.used = mTurn;
        if (!fresh || !whole) { if (fresh) mLoaded.erase(it); continue; }
        auto data = std::make_unique<float[]>(stream.bytes() / sizeof(float));  // silence, should the file have gone
        const int64_t from = w.block << Stream::kShift;
        try { stream.file.read(from, std::min(Stream::kBlock, stream.file.frames() - from), data.get(), data.get() + (stream.file.channels() == 2 ? Stream::kBlock : 0)); }
        catch (const std::exception&) { mCore.lostAudio(); }
        stream.swap(w.block, data.release());
        mHeld += stream.bytes();
        if (ask && mAsked.load() != *ask) whole = false;
    }
    if (whole) release();
    return whole;
}

// Lets go of what has not been needed for longest.
void Streamer::release() {
    if (mHeld.load() <= kSpare) return;
    std::vector<std::map<Key, Loaded>::iterator> idle;
    for (auto it = mLoaded.begin(); it != mLoaded.end(); ++it) if (it->second.used != mTurn) idle.push_back(it);
    std::sort(idle.begin(), idle.end(), [](const auto& a, const auto& b) { return a->second.used < b->second.used; });
    std::vector<std::unique_ptr<float[]>> gone;
    std::vector<std::shared_ptr<const Sample>> samples;  // outlive their blocks
    for (const auto& it : idle) {
        if (mHeld.load() <= kSpare) break;
        gone.emplace_back(it->first.first->swap(it->first.second, nullptr));
        mHeld -= it->first.first->bytes();
        samples.push_back(it->second.sample);
        mLoaded.erase(it);
    }
    if (!gone.empty()) mCore.afterRender();  // it may be reading one of them this very moment
}

void Streamer::run() {
    std::unique_lock lock(mLock);
    while (!mStop) {
        const auto song = mSong;
        const uint32_t ask = mAsked.load();
        std::vector<double> places;
        // First where playing is about to start, until it has.
        const bool asked = mAskBeat >= 0.0 && std::chrono::steady_clock::now() - mAskedAt < 1s;
        if (asked) places.push_back(mAskBeat);
        lock.unlock();
        places.push_back(mCore.position());
        const bool whole = !song || song->parts.clips.empty() || pass(*song, places, &ask);
        lock.lock();
        if (!whole) continue;
        mAnswered = ask;
        mDone.notify_all();
        const auto news = [&] { return mStop || mAsked.load() != ask; };
        if (!song || song->parts.clips.empty()) mWake.wait(lock, news);
        else mWake.wait_for(lock, mCore.playing() ? 50ms : 100ms, news);
    }
}

}  // namespace riff
