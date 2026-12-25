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

// Plays a signal back at another speed from a moving point just behind it. When that point runs out of room it
// jumps to the place that looks most like where it was, and fades across.
class Shifter {
public:
    struct Head { double delay = 0.0, next = 0.0; int fading = 0; };

    void prepare(float sr, float shortestMs, float longestMs) {  // the jumps: at least a period of the lowest note
        mFade = static_cast<int>(sr * 0.005f);
        mLeast = static_cast<int>(sr * shortestMs * 0.001f); mMost = static_cast<int>(sr * longestMs * 0.001f);
        mLow = 1.5 * mFade + 8; mHigh = mLow + mMost + mLeast;
        mStride = std::max(1, static_cast<int>(sr / 12000.f));
        int size = 64;
        while (size < static_cast<int>(mHigh) + mMost + 4 * mFade + 16) size *= 2;
        mMask = size - 1;
        for (auto& b : mBuf) b.assign(static_cast<size_t>(size), 0.f);
        mNow = 0;
    }
    void reset() { for (auto& b : mBuf) std::fill(b.begin(), b.end(), 0.f); mNow = 0; }
    Head start() const { return {0.5 * (mLow + mHigh), 0.0, 0}; }
    void push(float l, float r) { ++mNow; mBuf[0][at(0)] = l; mBuf[1][at(0)] = r; }
    void read(Head& h, float ratio, float& l, float& r) const {
        if (h.fading == 0 && (h.delay < mLow || h.delay > mHigh)) { h.next = h.delay + jump(h.delay < mLow, static_cast<int>(h.delay)); h.fading = mFade; }
        l = tap(0, h.delay); r = tap(1, h.delay);
        if (h.fading > 0) {
            const float in = 1.f - static_cast<float>(h.fading) / static_cast<float>(mFade);
            l += in * (tap(0, h.next) - l); r += in * (tap(1, h.next) - r);
            h.next += 1.0 - ratio;
            if (--h.fading == 0) { h.delay = h.next; return; }
        }
        h.delay += 1.0 - ratio;
    }

private:
    size_t at(int delay) const { return static_cast<size_t>((mNow - delay) & mMask); }
    float tap(int c, double delay) const {
        const int d = static_cast<int>(delay); const auto f = static_cast<float>(delay - d);
        const auto& b = mBuf[c];
        return dsp::cubic(b[at(d - 1)], b[at(d)], b[at(d + 1)], b[at(d + 2)], f);
    }
    int jump(bool back, int from) const {
        const auto mono = [&](int d) { return mBuf[0][at(d)] + mBuf[1][at(d)]; };
        const int half = mFade;
        const auto alike = [&](int by, int stride) {
            float same = 0.f, size = 1e-9f;
            for (int k = -half; k <= half; k += stride) { const float a = mono(from + k), b = mono(from + by + k); same += a * b; size += b * b; }
            return same / std::sqrt(size);
        };
        const int way = back ? 1 : -1;
        int best = mLeast; float most = -1e9f;
        for (int j = mLeast; j <= mMost; j += mStride) if (const float s = alike(way * j, mStride); s > most) { most = s; best = j; }
        const int middle = best; most = -1e9f;
        for (int j = std::max(mLeast, middle - mStride); j <= std::min(mMost, middle + mStride); ++j) if (const float s = alike(way * j, 1); s > most) { most = s; best = j; }
        return way * best;
    }
    std::vector<float> mBuf[2];
    int64_t mNow = 0;
    int mMask = 0, mFade = 1, mLeast = 1, mMost = 1, mStride = 1;
    double mLow = 0.0, mHigh = 0.0;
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
