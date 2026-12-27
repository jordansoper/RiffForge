#pragma once
#include <array>
#include <complex>
#include <filesystem>
#include <memory>
#include <vector>

#include "Sample.h"
#include "Types.h"

namespace riff {

// A room as it was recorded, put on a sound by convolution. Answers at once: its first moments are worked out sample by
// sample, what follows in small blocks, and the long tail in large ones whose work is spread out over time.
class Room {
public:
    static constexpr double kLongest = 10.0;  // seconds
    // Throws std::exception.
    static std::unique_ptr<Room> load(const std::filesystem::path& file, double sampleRate);
    Room(const Sample& impulse, double sampleRate);
    ~Room();
    void prepare(double sampleRate);  // allocates
    void clear() noexcept;
    // Adds nothing of the dry sound. `length` 1 is the room as recorded, less makes it die away sooner.
    void process(const float* inL, const float* inR, float* outL, float* outR, int n, float length) noexcept;
    double seconds() const { return mSeconds; }

private:
    struct Part;
    static constexpr int kSmall = 128, kLarge = 4096;
    void build(double sampleRate);
    std::shared_ptr<const Sample> mImpulse;
    double mRate = 0.0, mSeconds = 0.0;
    std::unique_ptr<Part> mNear, mFar;
    std::array<std::vector<float>, 2> mHead, mPast;
    int mAt = 0;
};

}  // namespace riff
