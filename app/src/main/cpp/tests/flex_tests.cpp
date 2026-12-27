// Flex Time and Pitch, on sounds whose timing and pitch are known.
#include <cmath>
#include <cstdio>
#include <functional>
#include <numbers>
#include <random>

#include "../core/Flex.h"

using namespace riff;
static int gFailures = 0;
#define CHECK(c) do { if (!(c)) { std::printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); ++gFailures; } } while (0)
#define NEAR(a, b, tol) do { const double x_ = (a), y_ = (b); if (!(std::fabs(x_ - y_) <= (tol))) { std::printf("FAIL %s:%d  %s = %.5g, not %.5g\n", __FILE__, __LINE__, #a, x_, y_); ++gFailures; } } while (0)
constexpr double kRate = 48000, kPi = std::numbers::pi;
static std::atomic<bool> gNever{false};

static Sample make(double seconds, const std::function<double(double)>& f) {
    Sample s;
    for (int i = 0; i < int(seconds * kRate); ++i) s.left.push_back(float(f(i / kRate)));
    return s;
}
// A voice: pulses through three resonances. `hz` may change with time.
static Sample voice(double seconds, const std::function<double(double)>& hz) {
    Sample s;
    double phase = 0, y1[3]{}, y2[3]{};
    const double f[3] = {700, 1220, 2600}, bw[3] = {80, 90, 120}, g[3] = {1, 0.6, 0.3};
    for (int i = 0; i < int(seconds * kRate); ++i) {
        const double now = hz(i / kRate);
        double x = 0;
        // Band-limited pulses, so that nothing here depends on where samples fall.
        for (int h = 1; now > 0 && h * now < 8000; ++h) x += std::cos(2 * kPi * h * phase) / 40;
        phase += now / kRate;
        double sum = 0;
        for (int k = 0; k < 3; ++k) {
            const double r = std::exp(-kPi * bw[k] / kRate), y = x + 2 * r * std::cos(2 * kPi * f[k] / kRate) * y1[k] - r * r * y2[k];
            y2[k] = y1[k]; y1[k] = y; sum += g[k] * y * (1 - r);
        }
        s.left.push_back(float(0.5 * sum));
    }
    return s;
}
static FlexPlan plan(FlexPlan::Mode m, double length, std::vector<FlexPlan::Point> map) { FlexPlan p; p.mode = m; p.length = length; p.map = std::move(map); return p; }
static double cents(double a, double b) { return 1200 * std::log2(a / b); }
static double medianHz(const Sample& s, double from, double to) {
    std::vector<float> v;
    for (const auto& f : trackPitch(s, int(from / kPitchHop), int((to - from) / kPitchHop))) if (f.hz > 0) v.push_back(f.hz);
    if (v.empty()) return 0;
    std::nth_element(v.begin(), v.begin() + long(v.size() / 2), v.end());
    return v[v.size() / 2];
}
static double rms(const std::vector<float>& x, double from, double to) {
    double e = 0; const auto a = size_t(from * kRate), b = std::min(x.size(), size_t(to * kRate));
    for (size_t i = a; i < b; ++i) e += double(x[i]) * x[i];
    return std::sqrt(e / double(b - a));
}
static double level(const std::vector<float>& x, double hz, double from, double to) {  // of one partial
    double re = 0, im = 0, w = 0; const auto a = size_t(from * kRate), b = size_t(to * kRate);
    for (size_t i = a; i < b; ++i) { const double h = 0.5 - 0.5 * std::cos(2 * kPi * double(i - a) / double(b - a)); re += h * x[i] * std::cos(2 * kPi * hz * double(i) / kRate); im += h * x[i] * std::sin(2 * kPi * hz * double(i) / kRate); w += h; }
    return 2 * std::hypot(re, im) / w;
}
static double difference(const Sample& a, const Sample& b, double from, double to) {
    double e = 0, r = 0;
    for (auto i = size_t(from * kRate); i < size_t(to * kRate); ++i) { e += std::pow(double(a.left[i]) - b.left[i], 2); r += std::pow(double(b.left[i]), 2); }
    return 10 * std::log10(e / r + 1e-12);
}
// How far the spectrum is, in dB on average, from that of the same voice singing `hz`: its resonances must not have moved.
static double unlike(const Sample& s, double hz) {
    const auto real = voice(2, [=](double) { return hz; });
    double sum = 0; int n = 0;
    for (int h = 1; h * hz < 4000; ++h, ++n) sum += std::fabs(20 * std::log10(level(s.left, h * hz, 0.5, 1.5) / level(real.left, h * hz, 0.5, 1.5)));
    return sum / n;
}

static void pitchIsTracked() {
    for (double hz : {55.0, 82.41, 146.8, 220.0, 440.0, 987.8}) NEAR(cents(medianHz(voice(1, [=](double) { return hz; }), 0.2, 0.8), hz), 0, 4);
    for (double hz : {60.0, 330.0, 1300.0}) NEAR(cents(medianHz(make(1, [=](double t) { return 0.4 * std::sin(2 * kPi * hz * t); }), 0.2, 0.8), hz), 0, 4);
    // Vibrato is followed, and never by an octave too far.
    const auto wave = [](double t) { return 300 * std::exp2(0.5 / 12 * std::sin(2 * kPi * 5.5 * t)); };
    const auto f = trackPitch(voice(2, wave), 0, 200);
    for (int k = 20; k < 180; ++k) NEAR(cents(f[size_t(k)].hz, wave(k * kPitchHop)), 0, 15);
    std::mt19937 r(1); std::normal_distribution<double> n(0, 0.1);
    int voiced = 0;
    for (const auto& p : trackPitch(make(2, [&](double) { return n(r); }), 0, 200)) voiced += p.hz > 0;
    CHECK(voiced < 10);
    for (const auto& p : trackPitch(make(1, [](double) { return 0; }), -5, 120)) CHECK(p.hz == 0 && p.level == 0);
}

static Sample hits(const std::vector<double>& at, double seconds) {
    std::mt19937 r(7); std::uniform_real_distribution<double> n(-1, 1);
    return make(seconds, [&](double t) { double v = 0; for (double a : at) if (t >= a) v += std::exp(-(t - a) * 30) * (0.5 * n(r) + 0.3 * std::sin(2 * kPi * 180 * (t - a))); return 0.6 * v; });
}
static const std::vector<double> kHits = {0.2, 0.5, 0.93, 1.2, 1.31, 1.8};

static void hitsAreFound() {
    const auto t = findTransients(hits(kHits, 2.2));
    CHECK(t.size() == kHits.size());
    for (size_t i = 0; i < std::min(t.size(), kHits.size()); ++i) NEAR(t[i], kHits[i], 0.003);
    CHECK(findTransients(make(1, [](double) { return 0; })).empty());
    CHECK(findTransients(voice(2, [](double) { return 200; })).size() <= 1);  // a held note begins once
}

// Turning Flex on must not change the sound before anything is moved.
static void nothingMovedChangesNothing() {
    std::mt19937 r(3); std::normal_distribution<double> n(0, 0.03);
    auto sung = voice(2, [](double t) { return t < 0.8 ? 180 + 20 * t : t < 1.1 ? 0 : 260.0; });
    for (auto& v : sung.left) v += float(n(r));  // breath
    const std::vector<FlexPlan::Point> straight = {{0, 0}, {2, 2}};
    for (auto m : {FlexPlan::Slicing, FlexPlan::Monophonic, FlexPlan::Speed}) CHECK(difference(*renderFlex(sung, plan(m, 2, straight), gNever), sung, 0.05, 1.95) < -50);
    auto p = plan(FlexPlan::Pitch, 2, straight);
    p.notes = {{0, 0.8, 54, 54, 1, 1, 1, 0}, {1.1, 2, 60, 60, 1, 1, 1, 0}};
    CHECK(difference(*renderFlex(sung, p, gNever), sung, 0.05, 1.95) < -50);
    CHECK(difference(*renderFlex(sung, plan(FlexPlan::Polyphonic, 2, straight), gNever), sung, 0.1, 1.9) < -25);
}

static void voicesStretchWithoutChangingPitch() {
    const auto s = voice(2, [](double) { return 196; });
    for (double by : {0.6, 0.8, 1.3, 2.0}) for (auto m : {FlexPlan::Monophonic, FlexPlan::Polyphonic}) {
        const auto out = renderFlex(s, plan(m, 2 * by, {{0, 0}, {2 * by, 2}}), gNever);
        CHECK(out->frames() == std::llround(2 * by * kRate));
        NEAR(cents(medianHz(*out, 0.3, 2 * by - 0.3), 196), 0, 5);
        NEAR(20 * std::log10(rms(out->left, 0.3, 2 * by - 0.3) / rms(s.left, 0.3, 1.7)), 0, 1.5);
    }
}

static void pitchMovesAndTheVoiceStays() {
    const auto s = voice(2, [](double) { return 200; });
    const double from = 69 + 12 * std::log2(200 / 440.0);
    for (float by : {-7.f, -3.f, 0.4f, 4.f, 7.f}) {
        auto p = plan(FlexPlan::Pitch, 2, {{0, 0}, {2, 2}});
        p.notes = {{0, 2, float(from), float(from) + by, 1, 1, 1, 0}};
        const auto out = renderFlex(s, p, gNever);
        NEAR(cents(medianHz(*out, 0.4, 1.6), 200 * std::exp2(by / 12)), 0, 6);
        CHECK(unlike(*out, 200 * std::exp2(by / 12)) < 3);
        NEAR(20 * std::log10(rms(out->left, 0.4, 1.6) / rms(s.left, 0.4, 1.6)), 0, 2);
    }
    auto p = plan(FlexPlan::Pitch, 2, {{0, 0}, {2, 2}});
    p.notes = {{0, 2, float(from), float(from), 1, 1, 0.5f, 5}};  // half as loud, and a smaller head
    const auto out = renderFlex(s, p, gNever);
    NEAR(cents(medianHz(*out, 0.4, 1.6), 200), 0, 5);
    // The top resonance has gone from 2600 Hz to 3470.
    CHECK(level(out->left, 3400, 0.5, 1.5) > 2 * level(out->left, 2600, 0.5, 1.5) && level(s.left, 2600, 0.5, 1.5) > 2 * level(s.left, 3400, 0.5, 1.5));
    NEAR(rms(out->left, 0.4, 1.6) / rms(s.left, 0.4, 1.6), 0.5, 0.12);
}

static void vibratoAndDriftAreSeparate() {
    // Half a semitone of vibrato on a note that sinks by a whole one.
    const auto s = voice(3, [](double t) { return 220 * std::exp2((0.5 * std::sin(2 * kPi * 5.5 * t) + 0.5 - t / 3) / 12); });
    const auto spread = [](const Sample& x, double& slope) {
        const auto f = trackPitch(x, 40, 220);
        double early = 0, late = 0, quick = 0; int n = 0;
        for (int k = 0; k < 220; ++k) { const double m = 12 * std::log2(f[size_t(k)].hz / 220); if (k < 73) early += m / 73; if (k >= 147) late += m / 73; }
        slope = late - early;
        for (int k = 9; k < 211; ++k) { double mean = 0; for (int j = -9; j <= 9; ++j) mean += 12 * std::log2(f[size_t(k + j)].hz / 220) / 19; quick += std::pow(12 * std::log2(f[size_t(k)].hz / 220) - mean, 2); ++n; }
        return std::sqrt(quick / n);
    };
    double slope0, slope1, slope2;
    const double wave0 = spread(s, slope0);
    auto p = plan(FlexPlan::Pitch, 3, {{0, 0}, {3, 3}});
    p.notes = {{0, 3, 57, 57, 0, 1, 1, 0}};
    CHECK(spread(*renderFlex(s, p, gNever), slope1) < 0.2 * wave0); NEAR(slope1, slope0, 0.1);
    p.notes = {{0, 3, 57, 57, 1, 0, 1, 0}};
    NEAR(spread(*renderFlex(s, p, gNever), slope2) / wave0, 1, 0.15); NEAR(slope2, 0, 0.1);
}

static void hitsLandOnTheirMarkers() {
    const auto s = hits(kHits, 2.2);
    // Each hit goes to an even grid. The phase vocoder smears hits moved so far, so it is asked for less.
    const auto to = [](int m, size_t i) { return m == FlexPlan::Polyphonic ? 1.2 * kHits[i] + (i % 2 ? 0.02 : -0.02) : 0.25 + 0.4 * double(i); };
    const auto mapFor = [&](int m) {
        std::vector<FlexPlan::Point> map{{0, 0}};
        for (size_t i = 0; i < kHits.size(); ++i) map.push_back({to(m, i), kHits[i]});
        map.push_back({2.8, 2.2});
        return map;
    };
    for (auto m : {FlexPlan::Slicing, FlexPlan::Speed, FlexPlan::Polyphonic, FlexPlan::Monophonic}) {
        const auto t = findTransients(*renderFlex(s, plan(m, 2.8, mapFor(m)), gNever));
        for (size_t i = 0; i < kHits.size(); ++i) {
            double nearest = 9; for (double x : t) nearest = std::min(nearest, std::fabs(x - to(m, i)));
            if (nearest > (m == FlexPlan::Slicing || m == FlexPlan::Speed ? 0.003 : 0.015)) { std::printf("mode %d: hit %zu is %.1f ms out\n", m, i, nearest * 1000); ++gFailures; }
        }
    }
    // Slices are untouched, so each hit is still exactly itself.
    const auto out = renderFlex(s, plan(FlexPlan::Slicing, 2.8, mapFor(FlexPlan::Slicing)), gNever);
    double e = 0, r = 0;
    for (int i = 240; i < 3000; ++i) { const double a = out->left[size_t(0.25 * kRate) + size_t(i)], b = s.left[size_t(0.2 * kRate) + size_t(i)]; e += (a - b) * (a - b); r += b * b; }
    CHECK(e < 1e-3 * r);
}

static void chordsKeepTheirNotes() {
    const std::vector<double> notes = {220, 277.18, 329.63, 440};
    const auto s = make(2, [&](double t) { double v = 0; for (double f : notes) v += 0.15 * std::sin(2 * kPi * f * t); return v; });
    const auto out = renderFlex(s, plan(FlexPlan::Polyphonic, 2.8, {{0, 0}, {2.8, 2}}), gNever);
    for (double f : notes) NEAR(20 * std::log10(level(out->left, f, 0.5, 2.3) / 0.15), 0, 1);
    // As far as a region's speed can be changed: a quarter and four times.
    const auto slow = renderFlex(s, plan(FlexPlan::Polyphonic, 8, {{0, 0}, {8, 2}}), gNever);
    // Past half speed the stretcher blurs phases on purpose, so a note is itself for a moment at a time, not over seconds.
    NEAR(20 * std::log10(rms(slow->left, 1, 7) / rms(s.left, 0.2, 1.8)), 0, 1.5);
    for (double f : notes) {
        double power = 0; for (int k = 0; k < 20; ++k) power += std::pow(level(slow->left, f, 1 + k * 0.3, 1.1 + k * 0.3), 2) / 20;
        NEAR(10 * std::log10(power) - 20 * std::log10(0.15), 0, 2.5);
    }
    const auto quick = renderFlex(s, plan(FlexPlan::Polyphonic, 0.5, {{0, 0}, {0.5, 2}}), gNever);
    for (double f : notes) NEAR(20 * std::log10(level(quick->left, f, 0.1, 0.4) / 0.15), 0, 2);
    const auto fast = renderFlex(make(2, [](double t) { return 0.4 * std::sin(2 * kPi * 200 * t) + 0.4 * std::sin(2 * kPi * 15000 * t); }), plan(FlexPlan::Speed, 1, {{0, 0}, {1, 2}}), gNever);
    NEAR(level(fast->left, 400, 0.2, 0.8), 0.4, 0.01);        // an octave up
    CHECK(level(fast->left, 18000, 0.2, 0.8) < 0.004);        // and nothing folded back
}

// Everything a loop's key asks for: other notes, at the same moments, in every mode.
static void wholeRecordingsAreTransposed() {
    const std::vector<double> notes = {220, 277.18, 329.63};
    const auto chord = make(2, [&](double t) { double v = 0; for (double f : notes) v += 0.15 * std::sin(2 * kPi * f * t); return v; });
    const auto up = [](FlexPlan p, float by) { p.transpose = by; return p; };
    for (auto m : {FlexPlan::Polyphonic, FlexPlan::Speed}) for (float by : {-5.f, 6.f}) {
        const auto out = renderFlex(chord, up(plan(m, 2, {{0, 0}, {2, 2}}), by), gNever);
        for (double f : notes) NEAR(20 * std::log10(level(out->left, f * std::exp2(by / 12), 0.4, 1.6) / 0.15), 0, 1.5);
    }
    const auto sung = voice(2, [](double) { return 180.0; });
    const auto high = renderFlex(sung, up(plan(FlexPlan::Monophonic, 2.5, {{0, 0}, {2.5, 2}}), 4), gNever);
    NEAR(cents(medianHz(*high, 0.4, 2.1), 180 * std::exp2(4 / 12.0)), 0, 8);
    CHECK(unlike(*high, 180 * std::exp2(4 / 12.0)) < 4);  // still the same singer
    const auto drums = hits(kHits, 2.2);
    for (float by : {-4.f, 5.f}) {
        const auto out = renderFlex(drums, up(plan(FlexPlan::Slicing, 2.75, {{0, 0}, {2.75, 2.2}}), by), gNever);
        const auto found = findTransients(*out);
        CHECK(found.size() == std::size(kHits));
        for (size_t i = 0; i < std::min(found.size(), std::size(kHits)); ++i) NEAR(found[i], kHits[i] * 1.25, 0.008);
    }
}

static void oddPlansAreRefused() {
    FlexPlan p;
    const std::vector<double> ok = {4, 2, 2, 0, 0, 0, 2, 1, 0, 1, 60, 62, 1, 1, 1, 0};
    CHECK(FlexPlan::decode(ok.data(), ok.size(), p) && p.notes.size() == 1 && p.mode == FlexPlan::Pitch);
    for (size_t n = 0; n < ok.size(); ++n) CHECK(FlexPlan::decode(ok.data(), n, p) == (n == 8));
    const auto with = [&](size_t i, double v) { auto b = ok; b[i] = v; return FlexPlan::decode(b.data(), b.size(), p); };
    CHECK(!with(0, 5) && !with(0, -1) && !with(1, 0) && !with(1, 1e9) && !with(2, 1) && !with(2, 1e9) && !with(3, 25) && !with(6, 0) && !with(7, -1) && !with(9, 0) && !with(10, NAN));
    // Whatever is asked, the result is as long as it should be and finite, also past both ends of the file and in stereo.
    auto s = voice(0.7, [](double t) { return t < 0.3 ? 150 : 0.0; });
    s.right = s.left;
    for (int m = 0; m < FlexPlan::ModeCount; ++m) for (const auto& map : std::vector<std::vector<FlexPlan::Point>>{{{0, -1}, {1, 2}}, {{0, 0.1}, {0.01, 0.6}, {1, 0.61}}, {{0, 5}, {1, 6}}, {{0, 0}, {1, 1e-4}}}) {
        auto q = plan(FlexPlan::Mode(m), 1, map);
        q.notes = {{0, 0.2, 50, 74, 4, 4, 8, 12}, {0.1, 0.3, 50, 26, 0, 0, 0, -12}};
        const auto out = renderFlex(s, q, gNever);
        CHECK(out->frames() == 48000 && out->right.size() == 48000);
        for (float v : out->left) if (!std::isfinite(v) || std::fabs(v) > 20) { std::printf("mode %d gives %g\n", m, v); ++gFailures; break; }
    }
    const std::atomic<bool> stop{true};
    for (int m = 0; m < FlexPlan::ModeCount; ++m) CHECK(!renderFlex(hits(kHits, 2.2), plan(FlexPlan::Mode(m), 2, {{0, 0}, {2, 2}}), stop));
}

int main() {
    pitchIsTracked(); hitsAreFound(); nothingMovedChangesNothing(); voicesStretchWithoutChangingPitch(); pitchMovesAndTheVoiceStays();
    vibratoAndDriftAreSeparate(); hitsLandOnTheirMarkers(); chordsKeepTheirNotes(); wholeRecordingsAreTransposed(); oddPlansAreRefused();
    std::printf(gFailures ? "%d check(s) failed\n" : "all flex tests passed\n", gFailures);
    return gFailures != 0;
}
