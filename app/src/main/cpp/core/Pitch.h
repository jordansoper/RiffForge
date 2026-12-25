#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <vector>

#include "Dsp.h"

// Hearing the pitch of one voice, and moving it, as it plays.
namespace riff {

// Follows the pitch of a single note (YIN: the shortest shift at which the wave repeats itself).
class PitchTracker {
public:
    // Allocates. Costs grow with the square of the longest period.
    void prepare(float sr, float lowestHz) {
        mStep = std::max(1, static_cast<int>(sr / 12000.f + 0.5f));
        mRate = sr / static_cast<float>(mStep);
        mLongest = static_cast<int>(mRate / lowestHz) + 2;
        mSize = 2 * mLongest + 2;
        mHop = std::max(1, static_cast<int>(mRate * 0.01f));
        mRing.assign(static_cast<size_t>(2 * mSize), 0.f);
        mDiff.assign(static_cast<size_t>(mLongest + 1), 1.f);
        for (auto& f : mSmooth) f.lowPass(2200.f, 0.707f, sr);
        reset();
    }
    void reset() {
        std::fill(mRing.begin(), mRing.end(), 0.f);
        for (auto& f : mSmooth) f.clear();
        mAt = mWait = mCount = 0; mHz = 0.f;
    }
    // True when there is news, every hundredth of a second.
    bool push(float x) {
        x = mSmooth[1].tick(mSmooth[0].tick(x, 0), 0);
        if (++mCount < mStep) return false;
        mCount = 0;
        const auto at = static_cast<size_t>(mAt), size = static_cast<size_t>(mSize);
        mRing[at] = mRing[at + size] = x;  // twice, so that the latest always lie in one piece
        if (++mAt == mSize) mAt = 0;
        if (++mWait < mHop) return false;
        mWait = 0;
        analyse();
        return true;
    }
    float hz() const { return mHz; }  // 0 if there is no clear pitch

private:
    void analyse() {
        const float* x = &mRing[static_cast<size_t>(mAt)];
        const int window = mLongest;
        float energy = 0.f;
        for (int i = 0; i < mSize; ++i) energy += x[i] * x[i];
        mHz = 0.f;
        if (energy < 1e-6f * static_cast<float>(mSize)) return;
        float sum = 0.f;
        const int shortest = std::max(4, static_cast<int>(mRate / 1500.f));
        for (int lag = 1; lag <= mLongest; ++lag) {
            float d = 0.f;
            for (int i = 0; i < window; ++i) { const float e = x[i] - x[i + lag]; d += e * e; }
            sum += d;
            mDiff[static_cast<size_t>(lag)] = sum > 0.f ? d * static_cast<float>(lag) / sum : 1.f;
        }
        const auto diff = [&](int lag) { return mDiff[static_cast<size_t>(lag)]; };
        for (int lag = shortest; lag < mLongest; ++lag) {
            if (diff(lag) > 0.15f) continue;
            while (lag + 1 < mLongest && diff(lag + 1) < diff(lag)) ++lag;
            const auto exactly = [&](int at) {
                const float a = diff(at - 1), b = diff(at), c = diff(at + 1), bend = a - 2.f * b + c;
                return static_cast<float>(at) + (bend > 1e-9f ? std::clamp(0.5f * (a - c) / bend, -1.f, 1.f) : 0.f);
            };
            float period = exactly(lag);
            // Several periods together tell more exactly how long one is.
            for (int times = 2; static_cast<float>(times) * period + 2.f < static_cast<float>(mLongest); times *= 2) {
                int at = static_cast<int>(static_cast<float>(times) * period + 0.5f);
                if (diff(at - 1) < diff(at)) --at; else if (diff(at + 1) < diff(at)) ++at;
                if (diff(at) > 0.15f || at + 1 >= mLongest) break;
                period = exactly(at) / static_cast<float>(times);
            }
            mHz = mRate / period;
            return;
        }
    }
    dsp::Biquad mSmooth[2];
    std::vector<float> mRing, mDiff;
    float mRate = 12000.f, mHz = 0.f;
    int mStep = 4, mLongest = 0, mSize = 0, mHop = 1, mAt = 0, mWait = 0, mCount = 0;
};

// Plays a signal back at another speed from a moving point as little behind it as can be. When that point would
// overtake the signal it jumps back, and when it has fallen behind far enough it jumps ahead, each time to a place
// that looks like where it was, and fades across.
class Shifter {
public:
    struct Head { double delay = 0.0, next = 0.0; int fading = 0, wait = 0; };

    // The jumps, which should span at least a period of the lowest note, and how long one takes.
    void prepare(float sr, float shortestMs, float longestMs, float fadeMs) {
        mFade = static_cast<int>(sr * fadeMs * 0.001f);
        mWindow = static_cast<int>(sr * 0.01f);
        mLeast = static_cast<int>(sr * shortestMs * 0.001f); mMost = static_cast<int>(sr * longestMs * 0.001f);
        mStride = std::max(1, static_cast<int>(sr / 12000.f));
        mTry = static_cast<int>(sr * 0.003f);
        int size = 64;
        while (size < 2 * mMost + mWindow + 4 * mFade + 64) size *= 2;
        mMask = size - 1;
        for (auto& b : mBuf) b.assign(static_cast<size_t>(size), 0.f);
        mAlike.assign(static_cast<size_t>(mMost / mStride + 2), 0.f);
        mNow = 0;
    }
    void reset() { for (auto& b : mBuf) std::fill(b.begin(), b.end(), 0.f); mNow = 0; }
    Head start(double delay = 4.0) const { return {delay, 0.0, 0, 0}; }
    // The signal as it was, `delay` samples ago.
    float past(int channel, int delay) const { return mBuf[channel][at(delay)]; }
    void push(float l, float r) { ++mNow; mBuf[0][at(0)] = l; mBuf[1][at(0)] = r; }
    // `period`: of the note, in samples, if it is known. Then each jump is just that long.
    void read(Head& h, float ratio, float& l, float& r, float period = 0.f) {
        const double near = nearest(ratio);
        if (h.fading == 0) {
            const bool known = period >= 16.f && period * 1.2f < static_cast<float>(mMost);
            const int least = known ? static_cast<int>(period * 0.85f) : mLeast, most = known ? static_cast<int>(period * 1.15f) : mMost;
            if (h.delay < near) jump(h, least, most, 1, -1.f);
            else if (ratio < 1.f && h.delay >= near + most) jump(h, least, most, -1, -1.f);
            else if (ratio < 1.f && h.delay >= near + least && --h.wait <= 0) { h.wait = mTry; jump(h, least, std::min(most, static_cast<int>(h.delay - near)), -1, 0.97f); }
        }
        l = tap(0, h.delay); r = tap(1, h.delay);
        if (h.fading > 0) {
            const float in = 1.f - static_cast<float>(h.fading) / static_cast<float>(mFade);
            l += in * (tap(0, h.next) - l); r += in * (tap(1, h.next) - r);
            h.next += 1.0 - ratio;
            if (--h.fading == 0) { h.delay = std::max(2.0, h.next); return; }
        }
        h.delay = std::clamp(h.delay + 1.0 - ratio, 2.0, static_cast<double>(2 * mMost));
    }

private:
    size_t at(int delay) const { return static_cast<size_t>((mNow - delay) & mMask); }
    float tap(int c, double delay) const {
        const int d = static_cast<int>(delay); const auto f = static_cast<float>(delay - d);
        const auto& b = mBuf[c];
        return dsp::cubic(b[at(d - 1)], b[at(d)], b[at(d + 1)], b[at(d + 2)], f);
    }
    // As close as a point may come that still has a fade to get through.
    double nearest(float ratio) const { return 3.0 + std::max(0.f, ratio - 1.f) * static_cast<float>(mFade); }
    // `way`: 1 back, -1 ahead. Of places that are about as good, the one that leaves the shorter delay. Stays if none is `enough` alike.
    void jump(Head& h, int least, int most, int way, float enough) {
        const int from = static_cast<int>(h.delay);
        const auto mono = [&](int d) { return mBuf[0][at(d)] + mBuf[1][at(d)]; };
        const auto alike = [&](int by, int stride) {
            float same = 0.f, a2 = 1e-9f, b2 = 1e-9f;
            for (int k = 0; k <= mWindow; k += stride) { const float a = mono(from + k), b = mono(from + by + k); same += a * b; a2 += a * a; b2 += b * b; }
            return same / std::sqrt(a2 * b2);
        };
        float top = -2.f; int count = 0;
        for (int j = least; j <= most; j += mStride) { const float s = alike(way * j, mStride); mAlike[static_cast<size_t>(count++)] = s; top = std::max(top, s); }
        if (count == 0 || top < enough) return;
        int middle = 0;
        const float good = top - 0.02f;
        if (way > 0) { while (mAlike[static_cast<size_t>(middle)] < good) ++middle; while (middle + 1 < count && mAlike[static_cast<size_t>(middle + 1)] > mAlike[static_cast<size_t>(middle)]) ++middle; }
        else { middle = count - 1; while (mAlike[static_cast<size_t>(middle)] < good) --middle; while (middle > 0 && mAlike[static_cast<size_t>(middle - 1)] > mAlike[static_cast<size_t>(middle)]) --middle; }
        // At the edge of what can be reached yet, it may still be getting better.
        if (enough > 0.f && middle == count - 1) return;
        middle = least + middle * mStride;
        int best = middle; top = -2.f;
        for (int j = std::max(least, middle - mStride); j <= std::min(most, middle + mStride); ++j) if (const float s = alike(way * j, 1); s > top) { top = s; best = j; }
        h.next = h.delay + way * best; h.fading = mFade;
    }
    std::vector<float> mBuf[2], mAlike;
    int64_t mNow = 0;
    int mMask = 0, mFade = 1, mWindow = 1, mLeast = 1, mMost = 1, mStride = 1, mTry = 1;
};

// Loudness after ITU-R BS.1770-4 and EBU R 128.
class LoudnessMeter {
public:
    void prepare(float sr) {
        // The filters of the standard, for any sample rate.
        const auto design = [&](dsp::Biquad& f, double hz, double q, double db, bool shelf) {
            const double k = std::tan(3.14159265358979 * hz / sr), a0 = 1 + k / q + k * k;
            const double vh = std::pow(10.0, db / 20), vb = std::pow(vh, 0.4996667741545416);
            const auto s = [](double v) { return static_cast<float>(v); };
            if (shelf) f.set(s(vh + vb * k / q + k * k), s(2 * (k * k - vh)), s(vh - vb * k / q + k * k), s(a0), s(2 * (k * k - 1)), s(1 - k / q + k * k));
            else f.set(s(a0), s(-2 * a0), s(a0), s(a0), s(2 * (k * k - 1)), s(1 - k / q + k * k));
        };
        design(mShelf, 1681.974450955533, 0.7071752369554196, 3.999843853973347, true);
        design(mCut, 38.13547087602444, 0.5003270373238773, 0.0, false);
        mBlock = static_cast<int>(sr * 0.1f);
        for (int i = 0; i < kBins; ++i) mPower[static_cast<size_t>(i)] = std::pow(10.0, (-70.0 + 0.1 * i + 0.05 + 0.691) / 10.0);
        reset();
    }
    void reset() { mShelf.clear(); mCut.clear(); mTenths.fill(0.0); mCount = mTenth = 0; mSum = 0.0; mMomentary = mShort = kSilent; restart(); }
    void restart() { mBins.fill(0); mIntegrated = kSilent; mSince = 0; }
    // True every tenth of a second.
    bool push(float l, float r) {
        const float a = mCut.tick(mShelf.tick(l, 0), 0), b = mCut.tick(mShelf.tick(r, 1), 1);
        mSum += static_cast<double>(a) * a + static_cast<double>(b) * b;
        if (++mCount < mBlock) return false;
        mTenths[static_cast<size_t>(mTenth)] = mSum / mBlock;
        mTenth = (mTenth + 1) % 30; mSum = 0.0; mCount = 0;
        mMomentary = over(4); mShort = over(30);
        if (mSince < 4) ++mSince;
        if (mSince == 4 && mMomentary > -70.f) {  // only blocks that lie wholly after the restart
            ++mBins[static_cast<size_t>(std::clamp(static_cast<int>((mMomentary + 70.f) * 10.f), 0, kBins - 1))];
            integrate();
        }
        return true;
    }
    float momentary() const { return mMomentary; }
    float shortTerm() const { return mShort; }
    float integrated() const { return mIntegrated; }
    static constexpr float kSilent = -100.f;

private:
    static constexpr int kBins = 800;  // tenths of a LU from -70
    static float lufs(double power) { return power > 1e-10 ? static_cast<float>(-0.691 + 10.0 * std::log10(power)) : kSilent; }
    float over(int tenths) const { double s = 0.0; for (int i = 1; i <= tenths; ++i) s += mTenths[static_cast<size_t>((mTenth + 30 - i) % 30)]; return lufs(s / tenths); }
    void integrate() {
        const auto mean = [&](int from) {
            double s = 0.0, n = 0.0;
            for (int i = from; i < kBins; ++i) if (const auto c = mBins[static_cast<size_t>(i)]) { s += c * mPower[static_cast<size_t>(i)]; n += c; }
            return n > 0.0 ? s / n : 0.0;
        };
        const float gate = lufs(mean(0)) - 10.f;
        mIntegrated = lufs(mean(std::clamp(static_cast<int>(std::ceil((gate + 70.f) * 10.f)), 0, kBins - 1)));
    }
    dsp::Biquad mShelf, mCut;
    std::array<double, 30> mTenths{};
    std::array<double, kBins> mPower{};
    std::array<uint32_t, kBins> mBins{};
    double mSum = 0.0;
    int mBlock = 4800, mCount = 0, mTenth = 0, mSince = 0;
    float mMomentary = kSilent, mShort = kSilent, mIntegrated = kSilent;
};

}  // namespace riff
