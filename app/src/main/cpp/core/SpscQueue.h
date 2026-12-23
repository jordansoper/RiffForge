#pragma once
#include <array>
#include <atomic>
#include <cstddef>
#include <type_traits>

namespace riff {

// Wait-free single-producer / single-consumer ring buffer.
template <typename T, size_t Capacity>
class SpscQueue {
    static_assert((Capacity & (Capacity - 1)) == 0, "Capacity must be a power of two");
    static_assert(std::is_trivially_copyable_v<T>);
    static_assert(std::atomic<size_t>::is_always_lock_free);

public:
    bool push(const T& item) noexcept {
        const size_t w = mWrite.load(std::memory_order_relaxed);
        if (w - mRead.load(std::memory_order_acquire) == Capacity) return false;
        mItems[w & (Capacity - 1)] = item;
        mWrite.store(w + 1, std::memory_order_release);
        return true;
    }

    bool pop(T& out) noexcept {
        const size_t r = mRead.load(std::memory_order_relaxed);
        if (r == mWrite.load(std::memory_order_acquire)) return false;
        out = mItems[r & (Capacity - 1)];
        mRead.store(r + 1, std::memory_order_release);
        return true;
    }

private:
    alignas(64) std::atomic<size_t> mWrite{0};
    alignas(64) std::atomic<size_t> mRead{0};
    alignas(64) std::array<T, Capacity> mItems{};
};

}  // namespace riff
