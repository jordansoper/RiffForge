#include "Neural.h"

#include <algorithm>
#include <cmath>
#include <stdexcept>
#include <vector>

#include "Dsp.h"
#include "NAM/activations.h"
#include "NAM/get_dsp.h"
#include "NAM/wav.h"
#include "Room.h"

namespace riff {
namespace {
constexpr float kTargetRms = 0.125f;  // -18 dBFS, the level NAM players normalise to
constexpr size_t kMaxImpulse = 8192;  // 170 ms at 48 kHz: longer files are rooms, not cabinets

std::unique_ptr<nam::DSP> checked(std::unique_ptr<nam::DSP> dsp) {
    if (!dsp) throw std::runtime_error("The file does not contain a model.");
    if (dsp->NumInputChannels() != 1 || dsp->NumOutputChannels() != 1) throw std::runtime_error("Only mono captures are supported.");
    return dsp;
}

// Loudness metadata is optional and often missing, so measure instead: low picked notes at
// the level our strings arrive at.
float measureRms(nam::DSP& dsp, double sampleRate) {
    std::array<float, kMaxBlock> in{}, out{};
    float *pi = in.data(), *po = out.data();
    const int total = static_cast<int>(sampleRate * 0.6), note = static_cast<int>(sampleRate * 0.15);
    double sum = 0.0, mean = 0.0;
    int done = 0;
    while (done < total) {
        for (int i = 0; i < kMaxBlock; ++i) {
            const int t = done + i;
            const double phase = 82.4 * t / sampleRate, env = 0.35 * std::exp(-6.0 * (t % note) / sampleRate);
            double x = 0.0;
            for (int h = 1; h <= 8; ++h) x += std::sin(6.283185307 * phase * h) / h;
            in[static_cast<size_t>(i)] = static_cast<float>(x * env);
        }
        dsp.process(&pi, &po, kMaxBlock);
        for (float y : out) { sum += static_cast<double>(y) * y; mean += y; }
        done += kMaxBlock;
    }
    mean /= done;
    return static_cast<float>(std::sqrt(std::max(0.0, sum / done - mean * mean)));
}
}  // namespace

NeuralUnit::NeuralUnit() = default;
NeuralUnit::~NeuralUnit() = default;

std::unique_ptr<NeuralUnit> NeuralUnit::load(Kind kind, const std::filesystem::path& file, double sampleRate) {
    if (kind == Space || file.empty()) {
        auto unit = std::make_unique<NeuralUnit>();
        if (!file.empty()) unit->mRoom = Room::load(file, sampleRate);
        return unit;
    }
    return kind == Capture ? loadCapture(file, sampleRate) : loadImpulse(file, sampleRate);
}

std::unique_ptr<NeuralUnit> NeuralUnit::loadCapture(const std::filesystem::path& file, double sampleRate) {
    nam::activations::Activation::enable_fast_tanh();  // what the reference plug-in uses
    auto unit = std::make_unique<NeuralUnit>();
    nam::dspData data;
    unit->mDsp[0] = checked(nam::get_dsp(file, data, {.prewarm = false}));
    unit->mDsp[1] = checked(nam::get_dsp(data, {.prewarm = false}));
    unit->prepare(sampleRate);
    const float rms = measureRms(*unit->mDsp[0], sampleRate);
    if (!std::isfinite(rms) || rms < 1e-6f) throw std::runtime_error("The capture produces no usable sound.");
    unit->mMakeup = std::clamp(kTargetRms / rms, 0.01f, 100.f);
    unit->mDsp[0]->Reset(sampleRate, kMaxBlock);
    return unit;
}

std::unique_ptr<NeuralUnit> NeuralUnit::loadImpulse(const std::filesystem::path& file, double sampleRate) {
    double rate = 0.0;
    int channels = 0;
    const std::vector<float> all = nam::detail::load_wav_ir(file, rate, channels);
    const size_t length = all.size() / static_cast<size_t>(channels);
    const size_t taps = std::min(length, kMaxImpulse);
    auto unit = std::make_unique<NeuralUnit>();
    double energy = 0.0;
    for (int c = 0; c < 2; ++c) {
        const auto* first = all.data() + (channels == 2 ? static_cast<size_t>(c) * length : 0);
        nam::dspData data;
        data.version = nam::LATEST_FULLY_SUPPORTED_NAM_FILE_VERSION;
        data.architecture = "Linear";
        data.weights.assign(first, first + taps);
        if (taps < length)  // fade the cut end instead of clicking
            for (size_t i = 0; i < taps / 8; ++i) data.weights[taps - 1 - i] *= static_cast<float>(i) / static_cast<float>(taps / 8);
        if (c == 0) for (float w : data.weights) energy += static_cast<double>(w) * w;
        data.config = {{"receptive_field", taps}, {"bias", false}, {"in_channels", 1}, {"out_channels", 1}};
        data.metadata = nullptr;
        data.expected_sample_rate = rate;
        unit->mDsp[static_cast<size_t>(c)] = checked(nam::get_dsp(data, {.prewarm = false}));
    }
    if (energy < 1e-12) throw std::runtime_error("The impulse response is silent.");
    // Files come at any level. Equal energy keeps cabinets comparable when switching.
    unit->mMakeup = static_cast<float>(0.7 / std::sqrt(energy * rate / sampleRate));
    unit->prepare(sampleRate);
    return unit;
}

void NeuralUnit::prepare(double sampleRate) {
    if (mSampleRate == sampleRate) return;
    mSampleRate = sampleRate;
    for (auto& d : mDsp)
        if (d) d->Reset(sampleRate, kMaxBlock);
}

void NeuralUnit::process(float* l, float* r, int n, bool stereo) noexcept {
    if (!mDsp[0]) return;
    float* ch[2] = {l, r};
    for (int c = 0; c < (stereo ? 2 : 1); ++c) {
        float* out = mOut.data();
        mDsp[static_cast<size_t>(c)]->process(&ch[c], &out, n);
        for (int i = 0; i < n; ++i) ch[c][i] = out[i] * mMakeup;
    }
    if (!stereo) std::copy_n(l, n, r);
}

}  // namespace riff
