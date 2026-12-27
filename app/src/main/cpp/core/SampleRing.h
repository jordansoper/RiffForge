#pragma once
#include <algorithm>
#include <atomic>
#include <cstdlib>
#include <memory>
#include <new>

namespace riff {

// Lock-free audio pipe from the audio thread to one reader. Allocates only on construction.
class SampleRing {
public:
    // Memory that is never written to costs nothing.
    explicit SampleRing(size_t size) : mData(static_cast<float*>(std::calloc(size, sizeof(float)))), mSize(size) { if (!mData) throw std::bad_alloc(); }

    // Audio thread. What does not fit is dropped and counted.
    void push(const float* x, size_t n) noexcept {
        const size_t w = mWrite.load(std::memory_order_relaxed), room = mSize - (w - mRead.load(std::memory_order_acquire));
        if (n > room) { mLost.fetch_add(n - room, std::memory_order_relaxed); n = room; }
        for (size_t i = 0; i < n; ++i) mData[(w + i) % mSize] = x[i];
        mWrite.store(w + n, std::memory_order_release);
    }
    // Reader thread.
    size_t pop(float* out, size_t n) noexcept {
        const size_t r = mRead.load(std::memory_order_relaxed);
        n = std::min(n, mWrite.load(std::memory_order_acquire) - r);
        for (size_t i = 0; i < n; ++i) out[i] = mData[(r + i) % mSize];
        mRead.store(r + n, std::memory_order_release);
        return n;
    }
    void clear() noexcept { mRead.store(mWrite.load(std::memory_order_acquire), std::memory_order_release); mLost.store(0, std::memory_order_relaxed); }
    size_t lost() const noexcept { return mLost.load(std::memory_order_relaxed); }

private:
    struct Free { void operator()(float* p) const { std::free(p); } };
    std::unique_ptr<float[], Free> mData;
    const size_t mSize;
    std::atomic<size_t> mWrite{0}, mRead{0}, mLost{0};
};

}  // namespace riff
