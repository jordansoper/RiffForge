#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <vector>

#include "Types.h"

namespace riff {

// Holds a sound back for a while, so that it arrives together with others that took longer.
class Late {
public:
    // A place to read from. Moves to another at once if all is quiet, else by fading across.
    struct Tap { int now = 0, next = 0; float in = 0.f; };

    void prepare(float sr) {
        int size = 64;
        while (size < static_cast<int>(sr * 0.1f) + kMaxBlock) size *= 2;
        mMask = size - 1;
        for (auto& b : mBuf) b.assign(static_cast<size_t>(size), 0.f);
        mStep = 1.f / (0.005f * sr);
        mAt = 0; mQuiet = size;
    }
    void push(const float* l, const float* r, int n) noexcept {
        float peak = 0.f;
        for (int i = 0; i < n; ++i) {
            mBuf[0][index(mAt + i)] = l[i]; mBuf[1][index(mAt + i)] = r[i];
            peak = std::max(peak, std::max(std::fabs(l[i]), std::fabs(r[i])));
        }
        mAt = (mAt + n) & mMask;
        mWasQuiet = mQuiet > mMask;
        mQuiet = peak > 1e-5f ? 0 : std::min(mQuiet + n, mMask + 1);
    }
    // The `n` samples last pushed, as they were `delay` before.
    void read(Tap& t, int delay, float* l, float* r, int n) const noexcept {
        delay = std::clamp(delay, 0, mMask - kMaxBlock);
        if (t.in == 0.f && delay != t.now) { if (mWasQuiet) t.now = delay; else { t.next = delay; t.in = mStep; } }
        for (int i = 0; i < n; ++i) {
            const int at = mAt - n + i;
            l[i] = mBuf[0][index(at - t.now)]; r[i] = mBuf[1][index(at - t.now)];
            if (t.in > 0.f) {
                l[i] += t.in * (mBuf[0][index(at - t.next)] - l[i]); r[i] += t.in * (mBuf[1][index(at - t.next)] - r[i]);
                if ((t.in += mStep) >= 1.f) { t.now = t.next; t.in = 0.f; }
            }
        }
    }

private:
    size_t index(int i) const { return static_cast<size_t>(i & mMask); }
    std::array<std::vector<float>, 2> mBuf;
    int mMask = 0, mAt = 0, mQuiet = 0;
    bool mWasQuiet = true;
    float mStep = 1.f;
};

}  // namespace riff
