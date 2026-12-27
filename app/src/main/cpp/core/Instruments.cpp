#include "Instruments.h"

#include <algorithm>
#include <cmath>
#include <map>
#include <sstream>
#include <stdexcept>
#include <string>
#include <thread>

#define DR_FLAC_IMPLEMENTATION
#define DR_FLAC_NO_STDIO
#define DR_FLAC_NO_OGG
#if defined(__clang__) || defined(__GNUC__)
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wunused-function"
#endif
#include "../third_party/dr_flac.h"
#if defined(__clang__) || defined(__GNUC__)
#pragma GCC diagnostic pop
#endif

namespace riff {
namespace {
constexpr int kGuard = 4;  // frames of silence past the end

void decode(const uint8_t* data, size_t size, Recording& out) {
    std::unique_ptr<drflac, decltype(&drflac_close)> flac(drflac_open_memory(data, size, nullptr), &drflac_close);
    if (!flac || flac->channels < 1 || flac->channels > 2 || flac->totalPCMFrameCount == 0 || flac->totalPCMFrameCount > (1u << 24))
        throw std::runtime_error("An instrument recording is damaged.");
    out.channels = flac->channels;
    out.frames = static_cast<int64_t>(flac->totalPCMFrameCount);
    out.rate = flac->sampleRate;
    out.pcm.assign(static_cast<size_t>((out.frames + kGuard) * out.channels), 0);
    if (drflac_read_pcm_frames_s16(flac.get(), flac->totalPCMFrameCount, out.pcm.data()) != flac->totalPCMFrameCount)
        throw std::runtime_error("An instrument recording is cut short.");
    if (out.loopEnd >= out.frames || out.loopStart >= out.loopEnd) out.loopStart = out.loopEnd = 0;

    const auto from = std::min(out.frames, static_cast<int64_t>(Recording::kSettled * out.rate));
    const auto to = std::min(out.frames, from + static_cast<int64_t>(0.05 * out.rate));
    double sum = 0.0;
    for (int64_t i = from * out.channels; i < to * out.channels; ++i) sum += static_cast<double>(out.pcm[i]) * out.pcm[i];
    out.settled = to > from ? static_cast<float>(std::sqrt(sum / static_cast<double>((to - from) * out.channels))) * out.gain : 0.f;
}
}  // namespace

std::unique_ptr<const InstrumentPack> InstrumentPack::load(const uint8_t* data, size_t size, Instrument type) {
    static constexpr char kEnd[] = "\n\n";
    const auto* end = std::search(data, data + size, kEnd, kEnd + 2);
    if (end == data + size) throw std::runtime_error("The instrument has no index.");
    const uint8_t* blobs = end + 2;
    const auto available = static_cast<size_t>(data + size - blobs);

    auto pack = std::make_unique<InstrumentPack>();
    std::vector<std::pair<size_t, size_t>> spans;
    std::map<size_t, int> byOffset;  // several notes may share a recording
    std::istringstream index(std::string(data, end));
    int kind, note, top;
    float cents, gain;
    int64_t loopStart, loopEnd;
    size_t offset, length;
    while (index >> kind >> note >> cents >> top >> gain >> loopStart >> loopEnd >> offset >> length) {
        if (kind < 0 || kind >= KindCount || note < 0 || note > 127 || top < 0 || top > 127 || loopStart < 0 || offset > available || length > available - offset)
            throw std::runtime_error("The instrument index is damaged.");
        const auto [at, added] = byOffset.try_emplace(offset, static_cast<int>(spans.size()));
        if (added) {
            spans.emplace_back(offset, length);
            auto& r = pack->mRecordings.emplace_back();
            r.gain = gain / 32768.f; r.loopStart = loopStart; r.loopEnd = loopEnd;
        }
        pack->mEntries[kind].push_back({static_cast<uint8_t>(note), static_cast<uint8_t>(top), static_cast<float>(note) + cents * 0.01f, at->second});
    }
    if (!index.eof() || spans.empty()) throw std::runtime_error("The instrument index is damaged.");

    // Which takes serve each note, worked out here so the audio thread only looks them up.
    const bool drums = isKit(type);
    for (int k = 0; k < KindCount; ++k) {
        auto& entries = pack->mEntries[k];
        std::stable_sort(entries.begin(), entries.end(), [](const Entry& a, const Entry& b) { return a.root != b.root ? a.root < b.root : a.top < b.top; });
        for (int n = 0; n < 128 && !entries.empty(); ++n) {
            // Layers come from the nearest roots that have them. A drum is only ever itself.
            int nearest = 128;
            for (const auto& e : entries) nearest = std::min(nearest, std::abs(e.root - n));
            if (drums && nearest > 0) continue;
            std::map<uint8_t, int> root;
            for (const auto& e : entries) {
                const int d = std::abs(e.root - n);
                if (d > (drums ? 0 : std::max(nearest, 3))) continue;
                const auto [r, added] = root.try_emplace(e.top, e.root);
                if (!added && d < std::abs(r->second - n)) r->second = e.root;
            }
            size_t layer = 0;
            for (const auto& [t, r] : root) {
                if (layer == kLayers) break;
                auto& range = pack->mLayers[k][n][layer++];
                range.top = t;
                for (int i = 0; i < static_cast<int>(entries.size()); ++i)
                    if (entries[i].root == r && entries[i].top == t && range.count++ == 0) range.first = i;
            }
        }
    }

    std::atomic<size_t> next{0};
    std::array<std::exception_ptr, 4> failed;
    std::vector<std::thread> workers;
    if (auto* none = drflac_open_memory("", 0, nullptr)) drflac_close(none);  // sets the decoder up, once, for all threads
    for (size_t w = 0; w < failed.size(); ++w) workers.emplace_back([&, w] {
        try {
            for (size_t i; (i = next++) < spans.size();) decode(blobs + spans[i].first, spans[i].second, pack->mRecordings[i]);
        } catch (...) { failed[w] = std::current_exception(); }
    });
    for (auto& w : workers) w.join();
    for (auto& f : failed) if (f) std::rethrow_exception(f);
    return pack;
}

InstrumentPack::Pick InstrumentPack::pick(Kind kind, int note, float velocity, unsigned take) const noexcept {
    const Range* use = nullptr;
    for (const auto& r : mLayers[kind][static_cast<size_t>(std::clamp(note, 0, 127))]) {
        if (r.count == 0) break;
        use = &r;
        if (static_cast<float>(r.top) >= velocity * 127.f - 0.5f) break;
    }
    if (!use) return {};
    const auto& e = mEntries[kind][static_cast<size_t>(use->first) + take % static_cast<unsigned>(use->count)];
    return {&mRecordings[static_cast<size_t>(e.recording)], e.pitch};
}

void InstrumentPack::publish(Instrument type, std::unique_ptr<const InstrumentPack> pack) noexcept {
    const InstrumentPack* none = nullptr;
    if (sLoaded[static_cast<size_t>(type)].compare_exchange_strong(none, pack.get(), std::memory_order_acq_rel)) pack.release();
}

}  // namespace riff
