#include "Flex.h"

#include <algorithm>
#include <cmath>
#include <complex>
#include <numbers>

#include "signalsmith-stretch/signalsmith-stretch.h"

namespace riff {
namespace {

constexpr double kPi = std::numbers::pi;
constexpr double kMaxSeconds = 3600.0;
constexpr double kLowest = 40.0, kHighest = 1400.0;

using Fft = signalsmith::linear::Pow2RealFFT<float>;
using Bin = std::complex<float>;

std::vector<float> mono(const Sample& s, int64_t from, int64_t count) {
    std::vector<float> out(static_cast<size_t>(std::max<int64_t>(0, count)), 0.f);
    const auto &l = s.channel(0), &r = s.channel(1);
    for (int64_t i = std::max<int64_t>(0, -from); i < count && from + i < s.frames(); ++i) out[static_cast<size_t>(i)] = 0.5f * (l[static_cast<size_t>(from + i)] + r[static_cast<size_t>(from + i)]);
    return out;
}

// Between samples, by a cubic through the four around.
float read(const std::vector<float>& x, double at) {
    const double whole = std::floor(at);
    const auto i = static_cast<int64_t>(whole);
    const auto f = static_cast<float>(at - whole);
    const auto n = static_cast<int64_t>(x.size());
    const auto v = [&](int64_t k) { return k >= 0 && k < n ? x[static_cast<size_t>(k)] : 0.f; };
    if (f == 0.f) return v(i);
    const float a = v(i - 1), b = v(i), c = v(i + 1), d = v(i + 2);
    return b + 0.5f * f * (c - a + f * (2.f * a - 5.f * b + 4.f * c - d + f * (3.f * (b - c) + d - a)));
}

double midi(double hz) { return 69.0 + 12.0 * std::log2(hz / 440.0); }

struct Out {
    std::shared_ptr<Sample> sample = std::make_shared<Sample>();
    int channels;
    int64_t frames;
    Out(const Sample& s, double seconds) : channels(s.right.empty() ? 1 : 2), frames(static_cast<int64_t>(std::llround(seconds * s.rate))) {
        sample->rate = s.rate;
        sample->left.assign(static_cast<size_t>(frames), 0.f);
        if (channels == 2) sample->right.assign(static_cast<size_t>(frames), 0.f);
    }
    std::vector<float>& channel(int c) { return c ? sample->right : sample->left; }
};

// --- Slicing: every hit keeps its own speed, and the gaps between them change -----------------------

bool renderSlices(const Sample& s, const FlexPlan& plan, Out& out, const std::atomic<bool>& cancelled) {
    struct Cut { double in, out; };
    std::vector<Cut> cuts{{plan.source(0), 0}};
    const double last = plan.source(plan.length);
    for (double t : findTransients(s)) if (t > cuts[0].in + 0.01 && t < last) cuts.push_back({t, plan.output(t)});
    // A marker is a cut as well: it was put there to move something. One beside a hit moves that hit.
    for (const auto& p : plan.map) {
        if (p.in <= cuts[0].in + 0.01 || p.in >= last) continue;
        const auto near = std::find_if(cuts.begin() + 1, cuts.end(), [&](const Cut& c) { return std::fabs(c.in - p.in) < 0.01; });
        if (near == cuts.end()) cuts.push_back({p.in, p.out}); else near->out = p.out + near->in - p.in;
    }
    std::sort(cuts.begin(), cuts.end(), [](const Cut& a, const Cut& b) { return a.in < b.in; });
    const double fade = 0.001;
    for (size_t i = 0; i < cuts.size(); ++i) {
        if (cancelled) return false;
        const bool end = i + 1 == cuts.size();
        const double start = cuts[i].out, next = end ? plan.length + 1 : cuts[i + 1].out;
        const double slice = end ? 1e9 : cuts[i + 1].in - cuts[i].in;
        // With room to spare a slice dies away before its source reaches the next hit.
        const bool gap = next - start > slice + 0.002;
        const double stop = gap ? start + slice : next, release = gap ? std::min(0.03, 0.3 * slice) : fade;
        const auto from = std::max<int64_t>(0, static_cast<int64_t>(std::floor((start - fade) * s.rate)));
        const auto to = std::min(out.frames, static_cast<int64_t>(std::ceil(stop * s.rate)));
        // Whole samples, so nothing is lost to interpolation.
        const auto shift = static_cast<int64_t>(std::llround((cuts[i].in - start) * s.rate));
        for (int64_t k = from; k < to; ++k) {
            const double t = static_cast<double>(k) / s.rate;
            const double in = i == 0 ? 1.0 : std::clamp((t - (start - fade)) / fade, 0.0, 1.0);
            const double off = end ? 1.0 : std::clamp((stop - t) / release, 0.0, 1.0);
            const int64_t at = k + shift;
            if (at < 0 || at >= s.frames()) continue;
            for (int c = 0; c < out.channels; ++c) out.channel(c)[static_cast<size_t>(k)] += static_cast<float>(in * off) * s.channel(c)[static_cast<size_t>(at)];
        }
    }
    return true;
}

// --- Speed: like a tape ------------------------------------------------------------------------------

bool renderSpeed(const Sample& s, const FlexPlan& plan, Out& out, const std::atomic<bool>& cancelled) {
    double at = plan.source(0) * s.rate;
    for (int64_t k = 0; k < out.frames; ++k) {
        if ((k & 4095) == 0 && cancelled) return false;
        const double next = plan.source(static_cast<double>(k + 1) / s.rate) * s.rate;
        // Played faster, the top of the spectrum would fold back: leave it out.
        const double cutoff = std::clamp(1.0 / std::max(next - at, 1e-6), 0.125, 1.0);
        const double reach = 16.0 / cutoff;
        const auto a = static_cast<int64_t>(std::ceil(at - reach)), b = static_cast<int64_t>(std::floor(at + reach));
        double sum[2] = {0, 0};
        for (int64_t i = std::max<int64_t>(0, a); i <= std::min(b, s.frames() - 1); ++i) {
            const double d = static_cast<double>(i) - at, x = kPi * d * cutoff;
            const double w = cutoff * (std::fabs(x) < 1e-9 ? 1.0 : std::sin(x) / x) * (0.5 + 0.5 * std::cos(kPi * d / reach));
            for (int c = 0; c < out.channels; ++c) sum[c] += w * s.channel(c)[static_cast<size_t>(i)];
        }
        for (int c = 0; c < out.channels; ++c) out.channel(c)[static_cast<size_t>(k)] = static_cast<float>(sum[c]);
        at = next;
    }
    return true;
}

// --- Polyphonic: phase vocoder ---------------------------------------------------------------------------

bool renderPolyphonic(const Sample& s, const FlexPlan& plan, Out& out, const std::atomic<bool>& cancelled) {
    signalsmith::stretch::SignalsmithStretch<float> stretch(1);  // seeded, so a project always sounds the same
    stretch.presetDefault(out.channels, static_cast<float>(s.rate));
    const int ahead = stretch.inputLatency(), late = stretch.outputLatency();
    const auto source = [&](int64_t frame) { return static_cast<int64_t>(std::llround(plan.source(static_cast<double>(frame) / s.rate) * s.rate)) + ahead; };
    std::vector<float> in[2], block[2];
    const auto load = [&](int64_t from, int64_t count) {
        for (int c = 0; c < out.channels; ++c) {
            in[c].assign(static_cast<size_t>(count), 0.f);
            const auto& x = s.channel(c);
            for (int64_t i = std::max<int64_t>(0, -from); i < count && from + i < s.frames(); ++i) in[c][static_cast<size_t>(i)] = x[static_cast<size_t>(from + i)];
        }
    };
    constexpr int kBlock = 480;
    int64_t done = source(0);
    const int seek = stretch.seekLength();
    load(done - seek, seek);
    stretch.seek(in, seek, 1.0);
    for (int64_t k = -late; k < out.frames; k += kBlock) {
        if (cancelled) return false;
        // What is made now is heard `late` frames from now.
        const int64_t to = std::max(done, source(k + kBlock + late));
        load(done, to - done);
        for (int c = 0; c < out.channels; ++c) block[c].assign(kBlock, 0.f);
        stretch.process(in, static_cast<int>(to - done), block, kBlock);
        done = to;
        for (int c = 0; c < out.channels; ++c)
            for (int i = 0; i < kBlock; ++i) if (k + i >= 0 && k + i < out.frames) out.channel(c)[static_cast<size_t>(k + i)] = block[c][static_cast<size_t>(i)];
    }
    return true;
}

// --- Monophonic and pitch: pitch-synchronous overlap and add ------------------------------------------------
//
// The sound is cut into grains one period either side of each pulse of the voice. Repeating or skipping grains
// changes the length, and setting them closer or further apart changes the pitch. The grains themselves stay as they
// were, and with them the resonances that make a voice that voice.

struct Run { std::vector<double> marks; };  // the pulses of one voiced stretch, in frames of the file

struct Pulses {
    std::vector<Run> runs;
    int first = 0;                       // of `frames`
    std::vector<PitchFrame> frames;
};

Pulses findPulses(const Sample& s, double from, double to) {
    Pulses p;
    p.first = std::max(0, static_cast<int>(from / kPitchHop) - 20);
    const int last = std::min(static_cast<int>(static_cast<double>(s.frames()) / s.rate / kPitchHop), static_cast<int>(to / kPitchHop) + 20);
    if (last <= p.first) return p;
    p.frames = trackPitch(s, p.first, last - p.first);
    const double hop = kPitchHop * s.rate;
    const auto base = static_cast<int64_t>((p.first - 2) * hop);
    const auto x = mono(s, base, static_cast<int64_t>((last - p.first + 4) * hop));
    const auto n = static_cast<int64_t>(x.size());
    const auto period = [&](double at) {  // at is a frame of the file
        const double k = at / hop - p.first;
        const int i = std::clamp(static_cast<int>(k), 0, static_cast<int>(p.frames.size()) - 1), j = std::min(i + 1, static_cast<int>(p.frames.size()) - 1);
        const float a = p.frames[static_cast<size_t>(i)].hz, b = p.frames[static_cast<size_t>(j)].hz;
        const double hz = a > 0 && b > 0 ? a + (b - a) * std::clamp(k - i, 0.0, 1.0) : std::max(a, b);
        return hz > 0 ? s.rate / hz : 0.0;
    };
    for (size_t k = 0; k < p.frames.size();) {
        if (p.frames[k].hz <= 0) { ++k; continue; }
        size_t e = k;
        while (e < p.frames.size() && p.frames[e].hz > 0) ++e;
        const double start = (p.first + static_cast<double>(k) - 0.5) * hop, end = (p.first + static_cast<double>(e) - 0.5) * hop;
        k = e;
        Run run;
        double P = period(start + hop / 2);
        // Begin at the strongest peak of the first period.
        int64_t best = std::clamp<int64_t>(static_cast<int64_t>(start) - base, 0, n - 1);
        for (int64_t i = best; i < std::min(n, static_cast<int64_t>(start + P) - base); ++i) if (std::fabs(x[static_cast<size_t>(i)]) > std::fabs(x[static_cast<size_t>(best)])) best = i;
        double at = static_cast<double>(best + base);
        while (at < end) {
            run.marks.push_back(at);
            P = period(at);
            if (P <= 0) break;
            // The next pulse is where the wave looks most like it does here.
            const auto here = static_cast<int64_t>(std::llround(at)) - base, half = static_cast<int64_t>(P / 2);
            const auto low = static_cast<int64_t>(std::floor(P * 0.85)), high = static_cast<int64_t>(std::ceil(P * 1.15));
            const auto like = [&](int64_t lag) {
                double r = 0, e2 = 1e-9;
                for (int64_t i = -half; i <= half; ++i) {
                    const int64_t a = here + i, b = a + lag;
                    if (a < 0 || b < 0 || a >= n || b >= n) continue;
                    r += x[static_cast<size_t>(a)] * x[static_cast<size_t>(b)]; e2 += x[static_cast<size_t>(b)] * x[static_cast<size_t>(b)];
                }
                return r / std::sqrt(e2);
            };
            int64_t lag = low; double most = -1e18;
            for (int64_t l = low; l <= high; ++l) if (const double v = like(l); v > most) { most = v; lag = l; }
            const double a = like(lag - 1), c = like(lag + 1), bend = a - 2 * most + c;
            const double part = bend < 0 ? std::clamp(0.5 * (a - c) / bend, -0.5, 0.5) : 0.0;
            // From the rounded place, or the rounding would add up.
            at = static_cast<double>(here + base) + static_cast<double>(lag) + part;
        }
        if (run.marks.size() > 3) p.runs.push_back(std::move(run));
    }
    return p;
}

struct Change { float shift = 0, gain = 1, formant = 0; };

// What the notes ask for, by pitch frame.
std::vector<Change> changes(const Pulses& p, const std::vector<FlexPlan::Note>& notes) {
    std::vector<Change> out(p.frames.size());
    for (const auto& n : notes) {
        const int a = std::max(0, static_cast<int>(std::ceil(n.start / kPitchHop)) - p.first), b = std::min(static_cast<int>(p.frames.size()), static_cast<int>(std::ceil(n.end / kPitchHop)) - p.first);
        for (int k = a; k < b; ++k) {
            const float hz = p.frames[static_cast<size_t>(k)].hz;
            double shift = n.to - n.centre;
            if (hz > 0 && (n.vibrato != 1.f || n.drift != 1.f)) {
                // Vibrato is around 5 to 7 Hz, so a fifth of a second either way evens it out and leaves the drift.
                double sum = 0, weight = 0;
                for (int j = std::max(a, k - 18); j < std::min(b, k + 19); ++j) if (const float f = p.frames[static_cast<size_t>(j)].hz; f > 0) {
                    const double w = 1 + std::cos(kPi * (j - k) / 19.0);
                    sum += w * midi(f); weight += w;
                }
                const double slow = sum / weight, now = midi(hz);
                shift += (n.drift - 1.0) * (slow - n.centre) + (n.vibrato - 1.0) * (now - slow);
            }
            out[static_cast<size_t>(k)] = {static_cast<float>(std::clamp(shift, -24.0, 24.0)), n.gain, n.formant};
        }
    }
    return out;
}

bool renderVoice(const Sample& s, const FlexPlan& plan, Out& out, const std::atomic<bool>& cancelled) {
    const Pulses pulses = findPulses(s, plan.source(0), plan.source(plan.length));
    if (cancelled) return false;
    const auto wanted = plan.mode == FlexPlan::Pitch ? changes(pulses, plan.notes) : std::vector<Change>{};
    const auto change = [&](double in) {
        if (wanted.empty()) return Change{plan.transpose};
        const double k = std::clamp(in / s.rate / kPitchHop - pulses.first, 0.0, static_cast<double>(wanted.size() - 1));
        const auto i = static_cast<size_t>(k); const size_t j = std::min(i + 1, wanted.size() - 1); const auto f = static_cast<float>(k - static_cast<double>(i));
        const Change &a = wanted[i], &b = wanted[j];
        return Change{plan.transpose + a.shift + f * (b.shift - a.shift), a.gain + f * (b.gain - a.gain), a.formant + f * (b.formant - a.formant)};
    };

    struct Grain { double at, centre, left, right; bool voiced; double period; Change change; };  // in frames
    const auto add = [&](const Grain& g, double gap) {
        const auto from = std::max<int64_t>(0, static_cast<int64_t>(std::ceil(g.at - g.left))), to = std::min(out.frames, static_cast<int64_t>(std::ceil(g.at + g.right)));
        const double speed = std::exp2(g.change.formant / 12.0);
        // Closer pulses would be louder and wider ones softer.
        const double level = g.change.gain * (g.voiced && g.change.shift != 0.f ? std::sqrt(std::min(gap / g.period, 2.0)) : 1.0);
        for (int64_t k = from; k < to; ++k) {
            const double d = static_cast<double>(k) - g.at;
            const auto w = static_cast<float>(level * (0.5 + 0.5 * std::cos(kPi * d / (d < 0 ? g.left : g.right))));
            for (int c = 0; c < out.channels; ++c) out.channel(c)[static_cast<size_t>(k)] += w * read(s.channel(c), g.centre + d * speed);
        }
    };

    const double loose = 0.008 * s.rate;  // between grains where there is no pitch
    const auto source = [&](double t) { return plan.source(t / s.rate) * s.rate; };
    const auto place = [&](double in) { return plan.output(in / s.rate) * s.rate; };
    size_t run = 0;
    double t = -loose, gapBefore = loose;
    Grain before{}; bool any = false;
    int64_t count = 0;
    while (t < static_cast<double>(out.frames) + 2 * s.rate / kLowest) {
        if ((++count & 255) == 0 && cancelled) return false;
        const double in = source(t);
        const auto past = [&](const Run& r) { return in > r.marks.back() + 0.5 * (r.marks.back() - r.marks[r.marks.size() - 2]); };
        while (run < pulses.runs.size() && past(pulses.runs[run])) ++run;
        Grain g{t, in, 0, 0, false, loose, change(in)};
        double gap = loose;
        if (run < pulses.runs.size()) {
            const auto& m = pulses.runs[run].marks;
            if (in >= m[0] - 0.5) {
                auto k = static_cast<size_t>(std::lower_bound(m.begin(), m.end(), in) - m.begin());
                if (k == m.size() || (k > 0 && in - m[k - 1] < m[k] - in)) --k;
                const double back = k > 0 ? m[k] - m[k - 1] : m[1] - m[0], on = k + 1 < m.size() ? m[k + 1] - m[k] : back;
                g = {t, m[k], back, on, true, on, change(m[k])};
                gap = on / std::exp2(g.change.shift / 12.0);
            } else if (const double first = place(m[0]); first < t + 1.5 * loose) gap = std::max(first - t, 1.0);  // meet the first pulse exactly
        }
        // Where either side has no pitch, neighbours share the time between them evenly.
        if (any) {
            if (!g.voiced || !before.voiced) before.right = g.left = gapBefore;
            add(before, gapBefore);
        } else g.left = gapBefore;
        before = g; any = true;
        gapBefore = gap;
        t += gap;
    }
    return true;
}

}  // namespace

bool FlexPlan::decode(const double* in, size_t size, FlexPlan& plan) {
    if (size < 4 || !std::all_of(in, in + size, [](double v) { return std::isfinite(v); })) return false;
    const double mode = in[0], points = in[2];
    if (mode < 0 || mode >= static_cast<int>(ModeCount) || in[1] <= 0 || in[1] > kMaxSeconds || points < 2 || points > 1e6 || std::fabs(in[3]) > 24) return false;
    plan = {};
    plan.mode = static_cast<Mode>(static_cast<int>(mode));
    plan.length = in[1];
    plan.transpose = static_cast<float>(in[3]);
    size_t at = 4;
    const auto n = static_cast<size_t>(points);
    if (size < at + 2 * n) return false;
    for (size_t i = 0; i < n; ++i, at += 2) {
        plan.map.push_back({in[at], in[at + 1]});
        if (i && (plan.map[i].out <= plan.map[i - 1].out || plan.map[i].in <= plan.map[i - 1].in)) return false;
    }
    if ((size - at) % 8) return false;
    for (; at < size; at += 8) {
        const double* v = in + at;
        if (v[1] <= v[0]) return false;
        plan.notes.push_back({v[0], v[1], static_cast<float>(v[2]), static_cast<float>(v[3]), static_cast<float>(std::clamp(v[4], 0.0, 4.0)), static_cast<float>(std::clamp(v[5], 0.0, 4.0)),
                              static_cast<float>(std::clamp(v[6], 0.0, 8.0)), static_cast<float>(std::clamp(v[7], -12.0, 12.0))});
    }
    return true;
}

double FlexPlan::source(double t) const {
    auto i = static_cast<size_t>(std::upper_bound(map.begin(), map.end(), t, [](double v, const Point& p) { return v < p.out; }) - map.begin());
    i = std::clamp<size_t>(i, 1, map.size() - 1);
    const Point &a = map[i - 1], &b = map[i];
    return a.in + (t - a.out) * (b.in - a.in) / (b.out - a.out);
}

double FlexPlan::output(double t) const {
    auto i = static_cast<size_t>(std::upper_bound(map.begin(), map.end(), t, [](double v, const Point& p) { return v < p.in; }) - map.begin());
    i = std::clamp<size_t>(i, 1, map.size() - 1);
    const Point &a = map[i - 1], &b = map[i];
    return a.out + (t - a.in) * (b.out - a.out) / (b.in - a.in);
}

// The YIN method (de Cheveigné and Kawahara, 2002), with its sums worked out by FFT.
std::vector<PitchFrame> trackPitch(const Sample& s, int first, int count) {
    const int longest = static_cast<int>(s.rate / kLowest), shortest = std::max(2, static_cast<int>(s.rate / kHighest));
    const int window = static_cast<int>(s.rate / 30.0), span = window + longest + 1;
    int size = 1024;
    while (size < span) size *= 2;
    Fft fft(static_cast<size_t>(size));
    const auto bins = static_cast<size_t>(size / 2);
    std::vector<float> a(static_cast<size_t>(size)), b(a), r(a);
    std::vector<Bin> fa(bins + 1), fb(bins + 1);
    std::vector<double> d(static_cast<size_t>(longest) + 2);
    std::vector<PitchFrame> out(static_cast<size_t>(std::max(0, count) + 2));
    for (int k = 0; k < count + 2; ++k) {
        const auto x = mono(s, static_cast<int64_t>((first + k) * kPitchHop * s.rate) - span / 2, span);
        double energy = 0;
        for (int i = 0; i < window; ++i) energy += x[static_cast<size_t>(i)] * x[static_cast<size_t>(i)];
        double middle = 0;
        const int m0 = span / 2 - window / 4;
        for (int i = 0; i < window / 2; ++i) middle += x[static_cast<size_t>(m0 + i)] * x[static_cast<size_t>(m0 + i)];
        auto& frame = out[static_cast<size_t>(k)];
        frame.level = static_cast<float>(std::sqrt(middle / (window / 2)));
        if (frame.level < 1e-3f) continue;
        std::fill(a.begin(), a.end(), 0.f); std::fill(b.begin(), b.end(), 0.f);
        std::copy_n(x.begin(), window, a.begin()); std::copy_n(x.begin(), span, b.begin());
        fft.fft(a.data(), fa.data()); fft.fft(b.data(), fb.data());
        // The first bin holds both ends of the spectrum, which are real.
        const Bin ends{fa[0].real() * fb[0].real(), fa[0].imag() * fb[0].imag()};
        for (size_t i = 0; i < bins; ++i) fb[i] = std::conj(fa[i]) * fb[i];
        fb[0] = ends;
        fft.ifft(fb.data(), r.data());
        double moving = energy, sum = 0;
        d[0] = 1;
        for (int lag = 1; lag <= longest; ++lag) {
            const double in = x[static_cast<size_t>(lag + window - 1)], gone = x[static_cast<size_t>(lag - 1)];
            moving += in * in - gone * gone;
            const double diff = std::max(0.0, energy + moving - 2.0 * r[static_cast<size_t>(lag)] / size);
            sum += diff;
            d[static_cast<size_t>(lag)] = sum > 0 ? diff * lag / sum : 1;
        }
        const auto D = [&](int i) { return d[static_cast<size_t>(i)]; };
        int best = 0;
        for (int lag = shortest; lag < longest && !best; ++lag) if (D(lag) < 0.15) { while (lag + 1 < longest && D(lag + 1) < D(lag)) ++lag; best = lag; }
        if (!best) {
            best = shortest;
            for (int lag = shortest; lag < longest; ++lag) if (D(lag) < D(best)) best = lag;
            if (D(best) > 0.3 || best == shortest) continue;
        }
        const double l = D(best - 1), c = D(best), h = D(best + 1), bend = l - 2 * c + h;
        frame.hz = static_cast<float>(s.rate / (best + (bend > 0 ? std::clamp(0.5 * (l - h) / bend, -0.5, 0.5) : 0.0)));
    }
    // What was compared is one window and another a period later, so the middle of it is this much before the frame's.
    for (int k = 0; k < count; ++k) {
        auto& f = out[static_cast<size_t>(k)];
        if (f.hz <= 0) continue;
        const double late = std::clamp((longest - s.rate / f.hz) / 2 / (kPitchHop * s.rate), 0.0, 1.99);
        const auto i = static_cast<size_t>(k) + static_cast<size_t>(late);
        const float a = out[i].hz, b = out[i + 1].hz;
        // Not across a leap to another note.
        if (a > 0 && b > 0 && std::fabs(std::log2(a / f.hz)) < 0.06f && std::fabs(std::log2(b / a)) < 0.06f) f.hz = a + (b - a) * static_cast<float>(late - std::floor(late));
    }
    out.resize(static_cast<size_t>(std::max(0, count)));
    // A frame or few that leap away and back are mistakes, usually by an octave.
    const auto far = [](float x, float y) { return x > 0 && y > 0 && std::fabs(std::log2(x / y)) > 0.4f; };
    for (int i = 1; i < count; ++i) {
        const float ref = out[static_cast<size_t>(i - 1)].hz;
        if (!far(out[static_cast<size_t>(i)].hz, ref)) continue;
        for (int j = i + 1; j < std::min(count, i + 6); ++j) if (const float back = out[static_cast<size_t>(j)].hz; back > 0 && !far(back, ref)) {
            for (int q = i; q < j; ++q) out[static_cast<size_t>(q)].hz = ref + (back - ref) * static_cast<float>(q - i + 1) / static_cast<float>(j - i + 1);
            break;
        }
    }
    for (int i = 0; i < count;) {  // too short to be a note
        int e = i;
        while (e < count && out[static_cast<size_t>(e)].hz > 0) ++e;
        if (e - i < 4) for (int q = i; q < e; ++q) out[static_cast<size_t>(q)].hz = 0;
        i = e + 1;
    }
    return out;
}

std::vector<double> findTransients(const Sample& s) {
    const int size = 1024, hop = std::max(64, static_cast<int>(s.rate * 0.005));
    const auto frames = static_cast<int>(s.frames() / hop) + 1;
    Fft fft(size);
    std::vector<float> x(size);
    std::vector<Bin> f(size / 2 + 1);
    std::vector<float> old(size / 2, 0.f), flux(static_cast<size_t>(frames), 0.f);
    for (int k = 0; k < frames; ++k) {
        x = mono(s, static_cast<int64_t>(k) * hop - size / 2, size);
        for (int i = 0; i < size; ++i) x[static_cast<size_t>(i)] *= static_cast<float>(0.5 - 0.5 * std::cos(2 * kPi * i / size));
        fft.fft(x.data(), f.data());
        float rise = 0;
        for (size_t i = 1; i < old.size(); ++i) {
            const float now = std::log1p(20.f * std::abs(f[i]));
            rise += std::max(0.f, now - old[i]);
            old[i] = now;
        }
        flux[static_cast<size_t>(k)] = rise / static_cast<float>(old.size());
    }
    std::vector<double> out;
    std::vector<float> near;
    for (int k = 0; k < frames; ++k) {
        const float v = flux[static_cast<size_t>(k)];
        const int a = std::max(0, k - 20), b = std::min(frames, k + 21);
        if (std::any_of(flux.begin() + std::max(0, k - 5), flux.begin() + std::min(frames, k + 6), [&](float o) { return o > v; })) continue;
        near.assign(flux.begin() + a, flux.begin() + b);
        std::nth_element(near.begin(), near.begin() + static_cast<int64_t>(near.size() / 2), near.end());
        if (v < 0.08f + 1.8f * near[near.size() / 2]) continue;
        // The spectrum only says roughly when. The start is where the level first climbs towards its new height.
        const int64_t from = static_cast<int64_t>(k) * hop - size / 2, unit = std::max(16, static_cast<int>(s.rate * 0.0007));
        const auto y = mono(s, from, size + size / 2);
        std::vector<float> level;
        for (size_t i = 0; i + static_cast<size_t>(unit) <= y.size(); i += static_cast<size_t>(unit)) { float p = 0; for (size_t j = i; j < i + static_cast<size_t>(unit); ++j) p = std::max(p, std::fabs(y[j])); level.push_back(p); }
        size_t steep = 1; float most = 0;
        for (size_t i = 1; i < level.size(); ++i) if (const float rise = level[i] - *std::max_element(level.begin() + static_cast<int64_t>(i > 4 ? i - 4 : 0), level.begin() + static_cast<int64_t>(i)); rise > most) { most = rise; steep = i; }
        const double at = std::max(0.0, static_cast<double>(from + static_cast<int64_t>(steep) * unit) / s.rate);
        // Sound cut off by the end of the file is not a hit.
        if (at < static_cast<double>(s.frames()) / s.rate - 0.03 && (out.empty() || at - out.back() > 0.05)) out.push_back(at);
    }
    return out;
}

std::shared_ptr<const Sample> renderFlex(const Sample& s, const FlexPlan& plan, const std::atomic<bool>& cancelled) {
    if (plan.transpose != 0.f && (plan.mode == FlexPlan::Slicing || plan.mode == FlexPlan::Polyphonic)) {
        // Made longer or shorter first, then played faster or slower like a tape. The stretcher can transpose by itself, but ends up to 18 cents out of tune.
        const double by = std::exp2(plan.transpose / 12.0);
        FlexPlan wide = plan;
        wide.transpose = 0.f; wide.length = plan.length * by;
        for (auto& p : wide.map) p.out *= by;
        const auto cut = renderFlex(s, wide, cancelled);
        FlexPlan tape;
        tape.mode = FlexPlan::Speed; tape.length = plan.length; tape.map = {{0, 0}, {plan.length, wide.length}};
        return cut ? renderFlex(*cut, tape, cancelled) : nullptr;
    }
    if (plan.transpose != 0.f && plan.mode == FlexPlan::Speed) {
        FlexPlan tape = plan, shift = plan;
        tape.transpose = 0.f;
        shift.mode = FlexPlan::Polyphonic; shift.map = {{0, 0}, {plan.length, plan.length}};
        const auto played = renderFlex(s, tape, cancelled);
        return played ? renderFlex(*played, shift, cancelled) : nullptr;
    }
    Out out(s, plan.length);
    bool done = false;
    switch (plan.mode) {
        case FlexPlan::Slicing: done = renderSlices(s, plan, out, cancelled); break;
        case FlexPlan::Speed: done = renderSpeed(s, plan, out, cancelled); break;
        case FlexPlan::Monophonic: case FlexPlan::Pitch: done = renderVoice(s, plan, out, cancelled); break;
        default: done = renderPolyphonic(s, plan, out, cancelled); break;
    }
    return done ? out.sample : nullptr;
}

}  // namespace riff
