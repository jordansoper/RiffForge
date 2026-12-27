#include "Sample.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <fstream>
#include <stdexcept>

namespace riff {
namespace {
uint32_t u32(const unsigned char* p) { return p[0] | p[1] << 8 | p[2] << 16 | static_cast<uint32_t>(p[3]) << 24; }
uint16_t u16(const unsigned char* p) { return static_cast<uint16_t>(p[0] | p[1] << 8); }
[[noreturn]] void fail(const char* why) { throw std::runtime_error(why); }
}  // namespace

WavReader::WavReader(const std::filesystem::path& file) : mFile(file) {
    std::ifstream in(file, std::ios::binary);
    if (!in) fail("The audio file could not be opened.");
    const auto size = static_cast<uint64_t>(std::filesystem::file_size(file));
    unsigned char h[40];
    if (!in.read(reinterpret_cast<char*>(h), 12) || std::memcmp(h, "RIFF", 4) || std::memcmp(h + 8, "WAVE", 4)) fail("This is not a WAV file.");
    int format = 0;
    while (in.read(reinterpret_cast<char*>(h), 8)) {
        const uint32_t length = u32(h + 4);
        const auto body = static_cast<uint64_t>(in.tellg());
        if (!std::memcmp(h, "fmt ", 4)) {
            const auto n = std::min<uint32_t>(length, sizeof h);
            if (n < 16 || !in.read(reinterpret_cast<char*>(h), n)) fail("The WAV header is damaged.");
            format = u16(h); mChannels = u16(h + 2); mRate = u32(h + 4); mBits = u16(h + 14);
            if (format == 0xFFFE && n >= 26) format = u16(h + 24);  // extensible
        } else if (!std::memcmp(h, "data", 4)) {
            const bool pcm = format == 1 && (mBits == 16 || mBits == 24 || mBits == 32);
            mFloat = format == 3 && mBits == 32;
            if (!(pcm || mFloat) || mChannels < 1 || mChannels > 2 || mRate < 8000 || mRate > 384000) fail("This kind of WAV file is not supported.");
            mFrames = static_cast<int64_t>(std::min<uint64_t>(length, size - body) / static_cast<uint64_t>(mBits / 8 * mChannels));
            if (!mFrames) fail("The audio file is empty.");
            mData = body;
            return;
        }
        in.seekg(static_cast<std::streamoff>(body + length + (length & 1)));
    }
    fail("The WAV file has no audio.");
}

void WavReader::read(int64_t from, int64_t count, float* left, float* right) const {
    std::ifstream in(mFile, std::ios::binary);
    if (!in) fail("The audio file could not be opened.");
    const size_t width = static_cast<size_t>(mBits / 8), channels = static_cast<size_t>(mChannels), step = width * channels;
    in.seekg(static_cast<std::streamoff>(mData + static_cast<uint64_t>(from) * step));
    std::vector<unsigned char> block(4096 * step);
    for (size_t at = 0; at < static_cast<size_t>(count);) {
        const size_t n = std::min<size_t>(4096, static_cast<size_t>(count) - at);
        if (!in.read(reinterpret_cast<char*>(block.data()), static_cast<std::streamsize>(n * step))) fail("The audio file ends early.");
        for (size_t i = 0; i < n * channels; ++i) {
            const unsigned char* p = &block[i * width];
            float v;
            if (mFloat) { std::memcpy(&v, p, 4); if (!std::isfinite(v)) v = 0.f; }
            else if (mBits == 16) v = static_cast<float>(static_cast<int16_t>(u16(p))) / 32768.f;
            else if (mBits == 24) v = static_cast<float>(static_cast<int32_t>(static_cast<uint32_t>(p[0]) << 8 | static_cast<uint32_t>(p[1]) << 16 | static_cast<uint32_t>(p[2]) << 24)) / 2147483648.f;
            else v = static_cast<float>(static_cast<int32_t>(u32(p))) / 2147483648.f;
            float* const to = channels == 2 && (i & 1) ? right : left;
            to[at + i / channels] = v;
        }
        at += n;
    }
}

std::shared_ptr<const Sample> Sample::load(const std::filesystem::path& file) {
    const WavReader in(file);
    auto s = std::make_shared<Sample>();
    s->rate = in.rate();
    s->left.resize(static_cast<size_t>(in.frames()));
    if (in.channels() == 2) s->right.resize(s->left.size());
    in.read(0, in.frames(), s->left.data(), s->right.data());
    return s;
}

std::shared_ptr<const Sample> Sample::open(const std::filesystem::path& file) {
    WavReader in(file);
    if (static_cast<double>(in.frames()) <= kShort * in.rate()) return load(file);
    auto s = std::make_shared<Sample>();
    s->rate = in.rate();
    s->stream = std::make_shared<const Stream>(std::move(in));
    return s;
}

WavWriter::WavWriter(const std::filesystem::path& file, int channels, int rate, Format format)
#ifdef _WIN32
    : mFile(_wfopen(file.c_str(), L"wb"))
#else
    : mFile(std::fopen(file.c_str(), "wb"))
#endif
    , mChannels(channels), mRate(rate), mFormat(format) {
    if (!mFile) fail("The audio file could not be created.");
    header();
}
WavWriter::~WavWriter() { if (mFile) std::fclose(mFile); }

void WavWriter::header() {
    const uint32_t step = static_cast<uint32_t>(mChannels) * static_cast<uint32_t>(mFormat) / 8;
    const auto data = static_cast<uint32_t>(static_cast<uint64_t>(mFrames) * step);
    unsigned char h[44];
    const auto put = [&](int at, uint32_t v, int bytes) { for (int i = 0; i < bytes; ++i) h[at + i] = static_cast<unsigned char>(v >> (8 * i)); };
    std::memcpy(h, "RIFF", 4); put(4, 36 + data, 4); std::memcpy(h + 8, "WAVEfmt ", 8); put(16, 16, 4);
    put(20, mFormat == Float32 ? 3 : 1, 2); put(22, static_cast<uint32_t>(mChannels), 2); put(24, static_cast<uint32_t>(mRate), 4);
    put(28, static_cast<uint32_t>(mRate) * step, 4); put(32, step, 2); put(34, mFormat, 2);
    std::memcpy(h + 36, "data", 4); put(40, data, 4);
    if (std::fwrite(h, 1, sizeof h, mFile) != sizeof h) fail("Storage is full.");
}

void WavWriter::write(const float* x, int frames) {
    const size_t n = static_cast<size_t>(frames) * static_cast<size_t>(mChannels), width = static_cast<size_t>(mFormat) / 8;
    mBytes.resize(n * width);
    if (mFormat == Float32) std::memcpy(mBytes.data(), x, n * 4);
    else {
        const double scale = mFormat == Pcm16 ? 32767.0 : 8388607.0;
        for (size_t i = 0; i < n; ++i) {
            const auto v = static_cast<uint32_t>(static_cast<int32_t>(std::lrint(std::clamp(static_cast<double>(x[i]), -1.0, 1.0) * scale)));
            for (size_t b = 0; b < width; ++b) mBytes[i * width + b] = static_cast<unsigned char>(v >> (8 * b));
        }
    }
    if (std::fwrite(mBytes.data(), 1, mBytes.size(), mFile) != mBytes.size()) fail("Storage is full.");
    mFrames += frames;
}

void WavWriter::finish() {
    if (std::fseek(mFile, 0, SEEK_SET)) fail("The audio file could not be finished.");
    header();
    const bool ok = std::fclose(mFile) == 0;
    mFile = nullptr;
    if (!ok) fail("Storage is full.");
}

}  // namespace riff
