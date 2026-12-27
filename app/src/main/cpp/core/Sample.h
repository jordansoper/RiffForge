#pragma once
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <filesystem>
#include <memory>
#include <vector>

namespace riff {

// Reads PCM 16/24/32-bit or 32-bit float WAV, mono or stereo. Throws std::exception. The file is open only while it is
// read, so it can be renamed or deleted meanwhile, and any number can be in use.
class WavReader {
public:
    explicit WavReader(const std::filesystem::path& file);
    double rate() const { return mRate; }
    int channels() const { return mChannels; }
    int64_t frames() const { return mFrames; }
    // `right` is left alone for mono.
    void read(int64_t from, int64_t count, float* left, float* right) const;

private:
    std::filesystem::path mFile;
    double mRate = 0;
    int mChannels = 0, mBits = 0;
    bool mFloat = false;
    int64_t mFrames = 0;
    uint64_t mData = 0;  // where the audio begins
};

// A long file, of which only the blocks about to be played are in memory. A Streamer puts them there and takes them
// away; the audio thread of one engine reads them.
class Stream {
public:
    static constexpr int kShift = 15;
    static constexpr int64_t kBlock = int64_t{1} << kShift;  // 0.7 s
    explicit Stream(WavReader file) : file(std::move(file)), mBlocks(static_cast<size_t>((this->file.frames() + kBlock - 1) >> kShift)) {}
    ~Stream() { for (auto& b : mBlocks) delete[] b.load(); }
    // A block of the left channel and then, in stereo, one of the right. Null if it is not there.
    const float* block(int64_t i) const noexcept { return mBlocks[static_cast<size_t>(i)].load(); }
    int64_t blocks() const { return static_cast<int64_t>(mBlocks.size()); }
    float* swap(int64_t i, float* next) const { return mBlocks[static_cast<size_t>(i)].exchange(next); }
    size_t bytes() const { return static_cast<size_t>(kBlock * file.channels()) * sizeof(float); }
    const WavReader file;

private:
    mutable std::vector<std::atomic<float*>> mBlocks;
};

// Decoded audio, held in memory unless it has a stream. What it says never changes.
struct Sample {
    std::vector<float> left, right;  // right is empty for mono; both are empty with a stream
    double rate = 48000.0;
    std::shared_ptr<const Stream> stream;
    int64_t frames() const { return stream ? stream->file.frames() : static_cast<int64_t>(left.size()); }
    const std::vector<float>& channel(int c) const { return c && !right.empty() ? right : left; }

    static constexpr double kShort = 4.0;  // seconds; what is shorter is held in memory
    // Holds all of it. Throws std::exception.
    static std::shared_ptr<const Sample> load(const std::filesystem::path& file);
    // Only opens it if it is long. For clips; notes need it whole.
    static std::shared_ptr<const Sample> open(const std::filesystem::path& file);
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
