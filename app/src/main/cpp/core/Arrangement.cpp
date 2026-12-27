#include "Arrangement.h"

#include <algorithm>
#include <cmath>

#include "Fx.h"
#include "Synth.h"

namespace riff {

float Lane::value(double at) const {
    const auto next = std::upper_bound(points.begin(), points.end(), at, [](double b, const Point& p) { return b < p.at; });
    if (next == points.begin()) return next->value;
    const auto last = next - 1;
    if (next == points.end()) return last->value;
    return last->value + (next->value - last->value) * static_cast<float>((at - last->at) / (next->at - last->at));
}

float Level::gain(const std::vector<Level>& all, double t) {
    if (all.empty()) return 1.f;
    const auto next = std::upper_bound(all.begin(), all.end(), t, [](double at, const Level& l) { return at < l.at; });
    float db = next == all.begin() ? next->db : (next - 1)->db;
    if (next != all.begin() && next != all.end()) db += (next->db - db) * static_cast<float>((t - (next - 1)->at) / (next->at - (next - 1)->at));
    return db <= kSilent ? 0.f : std::pow(10.f, db / 20.f);
}

bool Arrangement::decodeSong(const double* in, size_t size, const Find& find) {
    size_t at = 0;
    const auto records = [&](size_t width, const auto& each) {
        if (at >= size || !(in[at] >= 0 && in[at] <= 1e6)) return false;
        const auto count = static_cast<size_t>(in[at++]);
        for (size_t i = 0; i < count; ++i) {
            if (size - at < width) return false;
            for (size_t k = 0; k < width; ++k) if (!(std::fabs(in[at + k]) < 1e15)) return false;  // NaN too
            const double* r = in + at;
            at += width;
            if (!each(r)) return false;
        }
        return true;
    };
    return records(2, [&](const double* r) { tempos.push_back({r[0], r[1]}); return true; })
        && records(3, [&](const double* r) { meters.push_back({r[0], int(r[1]), int(r[2])}); return true; })
        && records(13, [&](const double* r) {
               clips.push_back({r[0], r[1], int64_t(r[2]), int(r[3]), r[4], float(r[5]), find(int(r[6]), false),
                                {r[7], r[8], float(r[9])}, {r[10], r[11], float(r[12])}});
               return true;
           })
        && records(17, [&](const double* r) {
               zones.push_back({int(r[0]), int(r[1]), find(int(r[2]), true), int(r[3]), int(r[4]), float(r[5]), float(r[6]), float(r[7]), float(r[8]), float(r[9]),
                                r[10], r[11], r[12] != 0, r[13] != 0, r[14], r[15], r[16]});
               return true;
           })
        && records(4, [&](const double* r) {
               Lane lane{int(r[0]), int(r[1]), int(r[2]), {}};
               if (!(r[3] >= 0) || r[3] * 2 > double(size - at)) return false;
               for (auto n = static_cast<size_t>(r[3]); n > 0; --n, at += 2) {
                   if (!(std::fabs(in[at]) < 1e15) || !std::isfinite(in[at + 1])) return false;
                   lane.points.push_back({in[at], float(in[at + 1])});
               }
               lanes.push_back(std::move(lane));
               return true;
           })
        && records(2, [&](const double* r) {
               if (!(r[0] >= 0) || r[0] >= double(clips.size()) || !(r[1] >= 0) || r[1] * 2 > double(size - at)) return false;
               auto& levels = clips[static_cast<size_t>(r[0])].levels;
               for (auto n = static_cast<size_t>(r[1]); n > 0; --n, at += 2) {
                   if (!(std::fabs(in[at]) < 1e15) || !std::isfinite(in[at + 1])) return false;
                   levels.push_back({in[at], std::clamp(float(in[at + 1]), -100.f, 24.f)});
               }
               return true;
           });
}

void Arrangement::tidy() {
    const auto byStart = [](const auto& a, const auto& b) { return a.start < b.start; };
    const auto byAt = [](const auto& a, const auto& b) { return a.at < b.at; };
    std::erase_if(notes, [](const SeqNote& n) { return n.track >= kMaxTracks || n.note > 127 || !std::isfinite(n.start) || !(n.end > n.start); });
    std::erase_if(tempos, [](const TempoChange& t) { return !(t.at >= 0) || !(t.bpm >= 20 && t.bpm <= 400); });
    std::erase_if(meters, [](const MeterChange& m) { return !(m.at >= 0) || m.num < 1 || m.num > 32 || m.den < 1 || m.den > 32 || (m.den & (m.den - 1)); });
    std::erase_if(clips, [](const Clip& c) { return !c.sample || c.track < 0 || c.track >= kMaxTracks || !(c.end > c.start) || !(c.offset >= 0) || !std::isfinite(c.gain); });
    for (auto& c : clips)
        for (Fade* f : {&c.in, &c.out})
            if (!std::isfinite(f->at) || !std::isfinite(f->length) || !(f->power >= 0.1f && f->power <= 10.f)) *f = {};
    for (auto& c : clips) std::stable_sort(c.levels.begin(), c.levels.end(), byAt);
    std::erase_if(zones, [](const Zone& z) { return !z.sample || z.track < 0 || z.track >= kMaxTracks || z.note < 0 || z.note > 127; });
    for (auto& z : zones) {
        z.gain = std::clamp(z.gain, 0.f, 8.f); z.pan = std::clamp(z.pan, -1.f, 1.f); z.tune = std::clamp(z.tune, -48.f, 48.f);
        if (z.low >= 0 && z.high >= 0) continue;
        z.low = 0; z.high = 127;
        for (const auto& other : zones) if (other.track == z.track) {
            if (other.note < z.note) z.low = std::max(z.low, (other.note + z.note) / 2 + 1);
            if (other.note > z.note) z.high = std::min(z.high, (other.note + z.note) / 2);
        }
    }
    std::erase_if(lanes, [](const Lane& l) {
        const bool known = l.fx == Lane::Synth ? l.param >= 0 && l.param < SynthParam::Count && l.channel < kMaxTracks : l.fx == Lane::Performance ? l.param >= 0 && l.param < kWheels && l.channel < kMaxTracks : l.fx == Lane::Mix ? l.param == Lane::Volume || l.param == Lane::Pan : l.fx >= 0 && l.fx < kNumFx && l.param >= 0 && l.param < kFxParams;
        return l.points.empty() || !known || l.channel < 0 || l.channel >= kChannels;
    });
    std::stable_sort(notes.begin(), notes.end(), byStart);
    std::stable_sort(tempos.begin(), tempos.end(), byAt);
    std::stable_sort(meters.begin(), meters.end(), byAt);
    std::stable_sort(clips.begin(), clips.end(), byStart);
    for (auto& l : lanes) std::stable_sort(l.points.begin(), l.points.end(), byAt);
}

double Arrangement::seconds(double from, double to, double startBpm) const {
    double total = 0, at = from, bpm = startBpm;
    for (const auto& t : tempos) {
        if (t.at >= to) break;
        if (t.at > at) { total += (t.at - at) * 60.0 / bpm; at = t.at; }
        bpm = t.bpm;
    }
    return total + (to - at) * 60.0 / bpm;
}

}  // namespace riff
