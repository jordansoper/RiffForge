#pragma once
#include <cstdint>
#include <cstdio>
#include <filesystem>
#include <memory>
#include <vector>

namespace riff {

// Decoded audio held in memory, so playing it never touches storage. Immutable once loaded.
struct Sample {
    std::vector<float> left, right;  // right is empty for mono
    double rate = 48000.0;
    int64_t frames() const { return static_cast<int64_t>(left.size()); }
    const std::vector<float>& channel(int c) const { return c && !right.empty() ? right : left; }

    // Reads PCM 16/24/32-bit or 32-bit float WAV, mono or stereo. Throws std::exception.
    static std::shared_ptr<const Sample> load(const std::filesystem::path& file);
};

// Streams interleaved float audio to a WAV file. Throws std::exception on failure.
class WavWriter {
public:
    enum Format { Pcm16 = 16, Pcm24 = 24, Float32 = 32 };
    WavWriter(const std::filesystem::path& file, int channels, int rate, Format format);
    ~WavWriter();
    WavWriter(const WavWriter&) = delete;
    WavWriter& operator=(const WavWriter&) = delete;
    void write(const float* interleaved, int frames);
    void finish();  // fills in the header; without it the file is not valid
    int64_t frames() const { return mFrames; }

private:
    void header();
    std::FILE* mFile;
    int mChannels, mRate;
    Format mFormat;
    int64_t mFrames = 0;
    std::vector<unsigned char> mBytes;
};

}  // namespace riff
