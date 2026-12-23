#pragma once
#include <cmath>
#include <cstdint>

namespace riff {

// Musical clock in quarter notes, matching MIDI tempo semantics. Position is always
// anchor + frames * increment rather than a running sum, so it cannot drift.
class Transport {
public:
    void setSampleRate(double sr) { reanchor(position()); mSampleRate = sr; }
    void setBpm(double bpm) {
        if (bpm == mBpm) return;
        reanchor(position());
        mBpm = bpm;
    }
    void play(double from) { reanchor(from); mPlaying = true; }
    void stop() { reanchor(position()); mPlaying = false; }
    void seek(double to) { reanchor(to); }
    void advance(int frames) { if (mPlaying) mFrames += frames; }

    bool playing() const { return mPlaying; }
    double increment() const { return mBpm / (60.0 * mSampleRate); }
    double position() const { return mAnchor + static_cast<double>(mFrames) * increment(); }

    // Frames until `beat`; zero or less means due now. The epsilon stops float noise
    // from pushing an exact hit to the following frame.
    double framesUntil(double beat) const { return std::ceil((beat - position()) / increment() - 1e-4); }

private:
    void reanchor(double at) { mAnchor = at; mFrames = 0; }

    double mSampleRate = 48000.0, mBpm = 120.0, mAnchor = 0.0;
    int64_t mFrames = 0;
    bool mPlaying = false;
};

}  // namespace riff
