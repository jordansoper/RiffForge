#pragma once
#include <array>
#include <filesystem>
#include <memory>

#include "Types.h"

namespace nam { class DSP; }

namespace riff {

// A loaded Neural Amp Modeler capture or cabinet impulse response, ready to run on two
// channels. Built on a worker thread, then handed to the audio thread whole.
class NeuralUnit {
public:
    enum Kind { Capture, Impulse, KindCount };

    NeuralUnit();  // empty: passes audio through
    ~NeuralUnit();
    // Both throw std::exception with a readable message if the file cannot be used.
    static std::unique_ptr<NeuralUnit> loadCapture(const std::filesystem::path& file, double sampleRate);
    static std::unique_ptr<NeuralUnit> loadImpulse(const std::filesystem::path& file, double sampleRate);

    // Allocates; never call from the audio thread.
    void prepare(double sampleRate);
    // In place, n <= kMaxBlock. In mono the left channel is processed and copied to the right.
    void process(float* l, float* r, int n, bool stereo) noexcept;
    bool loaded() const noexcept { return mDsp[0] != nullptr; }

private:
    std::array<std::unique_ptr<nam::DSP>, 2> mDsp;
    float mMakeup = 1.f;
    double mSampleRate = 0.0;
    alignas(16) std::array<float, kMaxBlock> mOut{};
};

}  // namespace riff
