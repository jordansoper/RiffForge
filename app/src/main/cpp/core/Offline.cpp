#include "Offline.h"

#include <cmath>
#include <stdexcept>
#include <vector>

#include "Denormals.h"

namespace riff {

void Offline::render(const std::filesystem::path& file, double start, double seconds, bool tail, WavWriter::Format format) {
    constexpr int kBlock = 256, kQuiet = kRate / 2, kLongestTail = kRate * 15;
    flushDenormals();
    std::vector<float> block(kBlock * 2);
    core.setMetronome(false);
    core.setLoop(false, 0, 0);
    for (int i = 0; i < kRate / 10; i += kBlock) core.render(block.data(), kBlock, 2);  // let levels settle
    Event play{Event::Type::Play};
    play.position = start;
    core.post(play);

    WavWriter out(file, 2, kRate, format);
    const auto length = static_cast<int64_t>(std::llround(seconds * kRate));
    int quiet = 0;
    for (int64_t at = 0; at < length || (tail && quiet < kQuiet && at < length + kLongestTail);) {
        if (cancelled) throw std::runtime_error("Export cancelled.");
        const int n = at < length ? static_cast<int>(std::min<int64_t>(kBlock, length - at)) : kBlock;
        core.render(block.data(), n, 2);
        out.write(block.data(), n);
        float peak = 0.f;
        for (int i = 0; i < n * 2; ++i) peak = std::max(peak, std::fabs(block[static_cast<size_t>(i)]));
        quiet = peak < 1e-4f ? quiet + n : 0;
        at += n;
        progress = std::min(1.f, static_cast<float>(at) / static_cast<float>(std::max<int64_t>(length, 1)));
    }
    out.finish();
}

}  // namespace riff
