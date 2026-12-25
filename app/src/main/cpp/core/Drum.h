#pragma once
#include <array>

#include "Dsp.h"
#include "Types.h"

namespace riff {

// What each piece of a kit can be set to. The order is shared with DrumParam in model/Drums.kt.
struct DrumParam { enum : int { Volume, Pan, Tune, Length, Attack, Drive, Low, MidFreq, Mid, High, Count }; };
struct DrumRange { float min, max, def; };
inline constexpr std::array<DrumRange, DrumParam::Count> kDrumRanges = {{
    {-40, 12, 0}, {-100, 100, 0}, {-24, 24, 0}, {20, 5000, 5000}, {-12, 12, 0}, {0, 100, 0},
    {-18, 18, 0}, {150, 8000, 700}, {-18, 18, 0}, {-18, 18, 0},
}};

// One piece as set by the player. Which recording it plays may come from any kit.
struct DrumSetting {
    Instrument kit = Instrument::Count;  // Count: the track's own
    int note = -1;                       // -1: the one that was struck
    bool mute = false;
    std::array<float, DrumParam::Count> v;
    DrumSetting() { for (size_t i = 0; i < v.size(); ++i) v[i] = kDrumRanges[i].def; }
};

// Shapes one hit: attack, equaliser, drive, length, volume and pan.
class DrumTone {
public:
    DrumTone() = default;
    DrumTone(const DrumSetting& s, float sr) {
        using P = DrumParam;
        const float volume = dsp::dbToGain(s.v[P::Volume]), pan = s.v[P::Pan] * 0.01f;
        // Balance: the middle is as recorded, and turning takes one side away.
        mGain[0] = volume * std::min(1.f, 1.f - pan);
        mGain[1] = volume * std::min(1.f, 1.f + pan);
        mStep = std::exp2(s.v[P::Tune] / 12.f);
        mFall = s.v[P::Length] >= kDrumRanges[P::Length].max ? 1.f : dsp::decayCoef(s.v[P::Length] * 0.001f, sr);
        mPunch = dsp::dbToGain(s.v[P::Attack]) - 1.f;
        mPunchFall = dsp::decayCoef(0.06f, sr);
        const float d = s.v[P::Drive] * 0.01f;
        mDrive = d > 0.f ? 1.f + 11.f * d * d : 0.f;
        mMake = mDrive > 0.f ? std::pow(mDrive, -0.6f) : 1.f;
        const auto band = [this](float db, auto&& design) { if (std::fabs(db) >= 0.05f) design(mEq[mBands++]); };
        band(s.v[P::Low], [&](auto& f) { f.shelf(false, 110.f, s.v[P::Low], sr); });
        band(s.v[P::Mid], [&](auto& f) { f.peak(s.v[P::MidFreq], 0.9f, s.v[P::Mid], sr); });
        band(s.v[P::High], [&](auto& f) { f.shelf(true, 6000.f, s.v[P::High], sr); });
        mOn = true;
    }
    explicit operator bool() const { return mOn; }
    float step() const { return mStep; }
    // Takes what was played and adds it, shaped, to the output. False once nothing more will be heard.
    bool mix(const float* l, const float* r, float* outL, float* outR, int n) {
        for (int i = 0; i < n; ++i) {
            const float in[2] = {l[i], r[i]};
            float* const out[2] = {outL, outR};
            const float env = mLevel * (1.f + mPunch);
            for (int c = 0; c < 2; ++c) {
                float x = in[c] * env;
                for (int b = 0; b < mBands; ++b) x = mEq[b].tick(x, c);
                if (mDrive > 0.f) x = dsp::softSat(x * mDrive) * mMake;
                out[c][i] += x * mGain[c];
            }
            mLevel *= mFall;
            mPunch *= mPunchFall;
        }
        return mLevel > 1e-4f;
    }

private:
    bool mOn = false;
    int mBands = 0;
    float mGain[2] = {1.f, 1.f}, mStep = 1.f, mLevel = 1.f, mFall = 1.f, mPunch = 0.f, mPunchFall = 1.f, mDrive = 0.f, mMake = 1.f;
    dsp::Biquad mEq[3];
};

}  // namespace riff
