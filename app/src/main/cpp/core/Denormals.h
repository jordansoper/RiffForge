#pragma once
#include <cstdint>

namespace riff {
// Decaying filters end up in denormal range, which can be far slower to compute. Per thread.
inline void flushDenormals() {
#if defined(__aarch64__)
    uint64_t fpcr;
    __asm__ __volatile__("mrs %0, fpcr" : "=r"(fpcr));
    __asm__ __volatile__("msr fpcr, %0" : : "r"(fpcr | (1ULL << 24)));
#endif
}
}  // namespace riff
