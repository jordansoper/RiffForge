#include "Offline.h"

#include <algorithm>
#include <cmath>
#include <memory>
#include <stdexcept>
#include <vector>

#include "Denormals.h"

namespace riff {

void Offline::render(const std::filesystem::path& file, double start, double seconds, bool tail, WavWriter::Format format, std::vector<Stem>* stems) {
    constexpr int kBlock = kMaxBlock, kQuiet = kRate / 2, kLongestTail = kRate * 15;
    flushDenormals();
    std::vector<float> block(kBlock * 2);
    core.setMetronome(false);
    core.setLoop(false, 0, 0);
    for (int i = 0; i < kRate / 10; i += kBlock) core.render(block.data(), kBlock, 2);  // let levels settle
    Event play{Event::Type::Play};
    play.position = start;
    core.post(play);

    std::unique_ptr<WavWriter> mix;
    if (!file.empty()) mix = std::make_unique<WavWriter>(file, 2, kRate, format);
    std::vector<std::unique_ptr<WavWriter>> parts;
    std::vector<float> part(kBlock * 2);
    if (stems) for (const auto& s : *stems) parts.push_back(std::make_unique<WavWriter>(s.file, 2, kRate, format));
    const auto length = static_cast<int64_t>(std::llround(seconds * kRate));
    int quiet = 0;
    for (int64_t at = 0; at < length || (tail && quiet < kQuiet && at < length + kLongestTail);) {
        if (cancelled) throw std::runtime_error("Export cancelled.");
        const int n = at < length ? static_cast<int>(std::min<int64_t>(kBlock, length - at)) : kBlock;
        core.render(block.data(), n, 2);
        if (mix) mix->write(block.data(), n);
        for (size_t k = 0; k < parts.size(); ++k) {
            auto& s = (*stems)[k];
            const float *l = core.left(s.channel), *r = core.right(s.channel);
            for (int i = 0; i < n; ++i) {
                part[size_t(i) * 2] = l[i]; part[size_t(i) * 2 + 1] = r[i];
                s.peak = std::max({s.peak, std::fabs(l[i]), std::fabs(r[i])});
            }
            parts[k]->write(part.data(), n);
        }
        float peak = 0.f;
        for (int i = 0; i < n * 2; ++i) peak = std::max(peak, std::fabs(block[static_cast<size_t>(i)]));
        quiet = peak < 1e-4f ? quiet + n : 0;
        at += n;
        progress = std::min(1.f, static_cast<float>(at) / static_cast<float>(std::max<int64_t>(length, 1)));
    }
    if (mix) mix->finish();
    for (auto& p : parts) p->finish();
}

}  // namespace riff
