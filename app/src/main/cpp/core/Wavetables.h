#pragma once
#include <array>
#include <vector>

namespace riff {

// One cycle of a wave that changes shape as one moves through it. Every shape is kept several times over, each copy
// with half the overtones of the one before, so that high notes have none beyond hearing. Worked out once, when first
// asked for: do that before the audio starts.
class Wavetable {
public:
    static constexpr int kTables = 10, kFrames = 16;
    static const Wavetable& get(int table) noexcept;
    static void prepare();

    // The two shapes nearest to `position` (0 to 1) for a wave of `step` cycles a sample.
    struct Look {
        const float *a, *b;
        float mix, size;
        int mask;
        float operator()(float phase) const {
            const float at = phase * size; const int k = static_cast<int>(at); const float f = at - static_cast<float>(k);
            const int i0 = (k - 1) & mask, i1 = k & mask, i2 = (k + 1) & mask, i3 = (k + 2) & mask;
            const auto cubic = [f, i0, i1, i2, i3](const float* x) {
                const float c = 0.5f * (x[i2] - x[i0]), v = x[i1] - x[i2], w = c + v, z = w + v + 0.5f * (x[i3] - x[i1]);
                return ((z * f - (w + z)) * f + c) * f + x[i1];
            };
            const float p = cubic(a);
            return p + mix * (cubic(b) - p);
        }
    };
    Look look(float position, float step) const noexcept;

private:
    static constexpr int kLevels = 10, kLongest = 2048, kShortest = 256;  // the first has 512 overtones, the last 1
    static int length(int level) { const int n = kLongest >> level; return n < kShortest ? kShortest : n; }
    static std::array<Wavetable, kTables> make();
    std::array<std::array<std::vector<float>, kFrames>, kLevels> mWaves;
};

}  // namespace riff
