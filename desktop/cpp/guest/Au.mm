// Audio Units, of both kinds: the system plays version 3 ones through the same functions. Compiled with ARC.
#import <AudioToolbox/AudioToolbox.h>
#import <AudioUnit/AUCocoaUIView.h>
#import <Cocoa/Cocoa.h>
#import <CoreAudioKit/AUGenericView.h>

#include <algorithm>
#include <cmath>
#include <map>
#include <stdexcept>
#include <thread>

#include "Plugin.h"

namespace riff {
namespace {

std::string code(OSType t) { char s[9]; std::snprintf(s, sizeof s, "%08x", static_cast<unsigned>(t)); return s; }
std::string str(CFStringRef s) { return s ? std::string(((__bridge NSString*)s).UTF8String ?: "") : std::string(); }
void need(OSStatus s, const char* what) { if (s != noErr) throw std::runtime_error(std::string(what) + " (" + std::to_string(s) + ")"); }

class AuPlugin final : public Plugin {
public:
    explicit AuPlugin(const std::string& id) {
        if (id.size() != 24) throw std::runtime_error("The plug-in has no such part.");
        const auto part = [&](size_t i) { return static_cast<OSType>(std::stoul(id.substr(i * 8, 8), nullptr, 16)); };
        const AudioComponentDescription d{part(0), part(1), part(2), 0, 0};
        AudioComponent c = AudioComponentFindNext(nullptr, &d);
        if (!c) throw std::runtime_error("The plug-in is not on this Mac.");
        need(AudioComponentInstanceNew(c, &mUnit), "The plug-in would not start.");
        mPlays = d.componentType == kAudioUnitType_MusicDevice;
        mHears = !mPlays || inputs() > 0;
        mNotes = mPlays || d.componentType == kAudioUnitType_MusicEffect;
        HostCallbackInfo host{this, beat, bar, state, nullptr};
        AudioUnitSetProperty(mUnit, kAudioUnitProperty_HostCallbacks, kAudioUnitScope_Global, 0, &host, sizeof host);
        AudioUnitAddPropertyListener(mUnit, kAudioUnitProperty_Latency, heard, this);
        AudioUnitAddPropertyListener(mUnit, kAudioUnitProperty_ParameterList, heard, this);
        AUEventListenerCreate(turned, this, CFRunLoopGetMain(), kCFRunLoopCommonModes, 0.02f, 0.02f, &mListener);
        readParams();
    }
    ~AuPlugin() override {
        *mAlive = false;
        close(); stop();
        if (mListener) AUListenerDispose(mListener);
        AudioUnitRemovePropertyListenerWithUserData(mUnit, kAudioUnitProperty_Latency, heard, this);
        AudioUnitRemovePropertyListenerWithUserData(mUnit, kAudioUnitProperty_ParameterList, heard, this);
        AudioComponentInstanceDispose(mUnit);
    }

    void start(double rate, int block, bool offline) override {
        AudioStreamBasicDescription f{};
        f.mSampleRate = rate; f.mFormatID = kAudioFormatLinearPCM;
        f.mFormatFlags = static_cast<AudioFormatFlags>(kAudioFormatFlagsNativeFloatPacked) | static_cast<AudioFormatFlags>(kAudioFormatFlagIsNonInterleaved);
        f.mBytesPerPacket = f.mBytesPerFrame = 4; f.mFramesPerPacket = 1; f.mBitsPerChannel = 32; f.mChannelsPerFrame = 2;
        mRate = rate;
        mIn = mOut = 2;
        if (AudioUnitSetProperty(mUnit, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Output, 0, &f, sizeof f) != noErr) {
            f.mChannelsPerFrame = 1; mOut = 1;
            need(AudioUnitSetProperty(mUnit, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Output, 0, &f, sizeof f), "The plug-in would not start at this sample rate.");
        }
        if (mHears) {
            f.mChannelsPerFrame = static_cast<UInt32>(mIn = mOut);
            need(AudioUnitSetProperty(mUnit, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Input, 0, &f, sizeof f), "The plug-in would not start at this sample rate.");
            const AURenderCallbackStruct from{input, this};
            need(AudioUnitSetProperty(mUnit, kAudioUnitProperty_SetRenderCallback, kAudioUnitScope_Input, 0, &from, sizeof from), "The plug-in would not listen.");
        }
        const auto most = static_cast<UInt32>(block);
        AudioUnitSetProperty(mUnit, kAudioUnitProperty_MaximumFramesPerSlice, kAudioUnitScope_Global, 0, &most, sizeof most);
        const UInt32 slow = offline;
        AudioUnitSetProperty(mUnit, kAudioUnitProperty_OfflineRender, kAudioUnitScope_Global, 0, &slow, sizeof slow);
        need(AudioUnitInitialize(mUnit), "The plug-in would not start.");
        mActive = true;
    }
    void stop() override { if (mActive) AudioUnitUninitialize(mUnit); mActive = false; }

    std::vector<Param> params() override {
        std::vector<Param> out;
        for (const auto& [id, p] : mInfo) {
            AudioUnitParameterValue v = p.info.defaultValue;
            AudioUnitGetParameter(mUnit, id, kAudioUnitScope_Global, 0, &v);
            const bool steps = p.info.unit == kAudioUnitParameterUnit_Indexed || p.info.unit == kAudioUnitParameterUnit_Boolean;
            out.push_back({id, p.name, p.group, norm(p, v), norm(p, p.info.defaultValue), steps ? static_cast<int>(std::lround(p.info.maxValue - p.info.minValue)) : 0});
        }
        return out;
    }
    std::string text(uint64_t id, double value) override {
        const auto it = mInfo.find(static_cast<AudioUnitParameterID>(id));
        if (it == mInfo.end()) return "";
        const auto& p = it->second;
        const Float32 v = plain(p, value);
        if (p.info.flags & kAudioUnitParameterFlag_ValuesHaveStrings) {
            AudioUnitParameterStringFromValue s{it->first, &v, nullptr};
            UInt32 size = sizeof s;
            if (AudioUnitGetProperty(mUnit, kAudioUnitProperty_ParameterStringFromValue, kAudioUnitScope_Global, 0, &s, &size) == noErr && s.outString) { const auto out = str(s.outString); CFRelease(s.outString); return out; }
        }
        if (p.info.unit == kAudioUnitParameterUnit_Boolean) return v >= 0.5f ? "On" : "Off";
        const char* unit = p.info.unit == kAudioUnitParameterUnit_Percent ? " %" : p.info.unit == kAudioUnitParameterUnit_Hertz ? " Hz" : p.info.unit == kAudioUnitParameterUnit_Decibels ? " dB"
                         : p.info.unit == kAudioUnitParameterUnit_Seconds ? " s" : p.info.unit == kAudioUnitParameterUnit_Milliseconds ? " ms" : p.info.unit == kAudioUnitParameterUnit_Cents ? " cents" : "";
        char s[64];
        std::snprintf(s, sizeof s, std::fabs(v) >= 100.f || v == std::floor(v) ? "%.0f%s" : "%.2f%s", static_cast<double>(v), unit);
        return s;
    }
    void set(uint64_t id, double value) override {
        const auto it = mInfo.find(static_cast<AudioUnitParameterID>(id));
        if (it == mInfo.end()) return;
        const AudioUnitParameter p{mUnit, it->first, kAudioUnitScope_Global, 0};
        AUParameterSet(mListener, this, &p, plain(it->second, value), 0);  // tells the page, but not this one
    }

    std::string save() override {
        CFPropertyListRef all = nullptr;
        UInt32 size = sizeof all;
        if (AudioUnitGetProperty(mUnit, kAudioUnitProperty_ClassInfo, kAudioUnitScope_Global, 0, &all, &size) != noErr || !all) return "";
        NSData* d = CFBridgingRelease(CFPropertyListCreateData(nullptr, all, kCFPropertyListBinaryFormat_v1_0, 0, nullptr));
        CFRelease(all);
        return d ? std::string(static_cast<const char*>(d.bytes), d.length) : "";
    }
    void restore(const std::string& s) override {
        NSData* d = [NSData dataWithBytes:s.data() length:s.size()];
        CFPropertyListRef all = CFPropertyListCreateWithData(nullptr, (__bridge CFDataRef)d, kCFPropertyListImmutable, nullptr, nullptr);
        if (!all) throw std::runtime_error("The settings of the plug-in are damaged.");
        const OSStatus r = AudioUnitSetProperty(mUnit, kAudioUnitProperty_ClassInfo, kAudioUnitScope_Global, 0, &all, sizeof all);
        CFRelease(all);
        need(r, "The plug-in did not take its settings back.");
        const AudioUnitParameter any{mUnit, kAUParameterListener_AnyParameter, kAudioUnitScope_Global, 0};
        AUParameterListenerNotify(mListener, this, &any);
    }
    int latency() override {
        Float64 s = 0;
        UInt32 size = sizeof s;
        return AudioUnitGetProperty(mUnit, kAudioUnitProperty_Latency, kAudioUnitScope_Global, 0, &s, &size) == noErr ? static_cast<int>(std::lround(std::clamp(s, 0.0, 10.0) * mRate)) : 0;
    }

    void process(Wire& w, const std::vector<uint64_t>& knobs) override {
        mWire = &w;
        for (int i = 0; i < w.notes; ++i) {
            const auto& n = w.note[i];
            const auto at = static_cast<UInt32>(std::clamp(n.frame, 0, w.frames - 1));
            const auto level = static_cast<UInt32>(std::clamp(std::lround(n.value * 127.f), 0l, 127l));
            if (n.kind == WireNote::Knob) {
                if (static_cast<size_t>(n.key) < knobs.size()) if (const auto it = mInfo.find(static_cast<AudioUnitParameterID>(knobs[static_cast<size_t>(n.key)])); it != mInfo.end())
                    AudioUnitSetParameter(mUnit, it->first, kAudioUnitScope_Global, 0, plain(it->second, n.value), at);
                continue;
            }
            if (!mNotes) continue;
            const auto key = static_cast<UInt32>(n.key & 127);
            switch (n.kind) {
                case WireNote::On: MusicDeviceMIDIEvent(mUnit, 0x90, key, std::max<UInt32>(level, 1), at); break;
                case WireNote::Off: MusicDeviceMIDIEvent(mUnit, 0x80, key, level, at); break;
                case WireNote::Bend: { const auto v = static_cast<UInt32>(std::clamp(std::lround(8192.f + n.value * 8192.f), 0l, 16383l)); MusicDeviceMIDIEvent(mUnit, 0xE0, v & 127, v >> 7, at); break; }
                case WireNote::Mod: MusicDeviceMIDIEvent(mUnit, 0xB0, 1, level, at); break;
                case WireNote::Sustain: MusicDeviceMIDIEvent(mUnit, 0xB0, 64, n.value >= 0.5f ? 127 : 0, at); break;
                case WireNote::Hush: MusicDeviceMIDIEvent(mUnit, 0xB0, 64, 0, at); MusicDeviceMIDIEvent(mUnit, 0xB0, 123, 0, at); break;
                default: break;
            }
        }
        for (int c = 0; c < 2; ++c) std::copy_n(w.sound[c], w.frames, mDry[c]);
        if (mIn == 1) for (int i = 0; i < w.frames; ++i) mDry[0][i] = 0.5f * (mDry[0][i] + mDry[1][i]);
        AudioUnitRenderActionFlags flags = 0;
        AudioTimeStamp now{};
        now.mSampleTime = mSteady; now.mFlags = kAudioTimeStampSampleTimeValid;
        struct { AudioBufferList list; AudioBuffer more; } b{};
        b.list.mNumberBuffers = static_cast<UInt32>(mOut);
        for (int c = 0; c < mOut; ++c) b.list.mBuffers[c] = {1, static_cast<UInt32>(w.frames * 4), mWet[c]};
        const OSStatus r = AudioUnitRender(mUnit, &flags, &now, 0, static_cast<UInt32>(w.frames), &b.list);
        mSteady += w.frames;
        for (int c = 0; c < 2; ++c) {  // it may answer with memory of its own
            const auto* from = static_cast<const float*>(b.list.mBuffers[std::min(c, mOut - 1)].mData);
            if (r != noErr || !from) std::fill_n(w.sound[c], w.frames, 0.f); else std::copy_n(from, w.frames, w.sound[c]);
        }
    }
    void flush() override {}

    bool hasPage() override { return true; }
    bool open(Window& w, int& width, int& height, bool& resizes) override {
        NSView* view = nil;
        UInt32 size = 0;
        if (AudioUnitGetPropertyInfo(mUnit, kAudioUnitProperty_CocoaUI, kAudioUnitScope_Global, 0, &size, nullptr) == noErr && size >= sizeof(AudioUnitCocoaViewInfo)) {
            std::vector<char> room(size);
            auto* info = reinterpret_cast<AudioUnitCocoaViewInfo*>(room.data());
            if (AudioUnitGetProperty(mUnit, kAudioUnitProperty_CocoaUI, kAudioUnitScope_Global, 0, info, &size) == noErr) {
                NSURL* url = CFBridgingRelease(info->mCocoaAUViewBundleLocation);
                NSString* name = CFBridgingRelease(info->mCocoaAUViewClass[0]);
                Class type = [[NSBundle bundleWithURL:url] classNamed:name];
                id<AUCocoaUIBase> maker = [[type alloc] init];
                if ([(NSObject*)maker respondsToSelector:@selector(uiViewForAudioUnit:withSize:)]) view = [maker uiViewForAudioUnit:mUnit withSize:NSMakeSize(width, height)];
            }
        }
        if (!view) view = [[AUGenericView alloc] initWithAudioUnit:mUnit displayFlags:AUViewParametersDisplayFlag | AUViewTitleDisplayFlag];
        if (!view) return false;
        NSView* parent = (__bridge NSView*)w.view();
        width = static_cast<int>(view.frame.size.width); height = static_cast<int>(view.frame.size.height);
        [parent addSubview:view];
        [view setFrameOrigin:NSZeroPoint];
        mPage = view;
        resizes = (view.autoresizingMask & (NSViewWidthSizable | NSViewHeightSizable)) != 0;
        if (resizes) w.dragged = [this](int& x, int& y) { [mPage setFrameSize:NSMakeSize(x, y)]; };
        view.postsFrameChangedNotifications = YES;
        mWatch = [NSNotificationCenter.defaultCenter addObserverForName:NSViewFrameDidChangeNotification object:view queue:nil usingBlock:^(NSNotification* n) {
            const NSSize s = [(NSView*)n.object frame].size;
            if (this->wantsSize) this->wantsSize(static_cast<int>(s.width), static_cast<int>(s.height));
        }];
        return true;
    }
    void close() override { if (mWatch) [NSNotificationCenter.defaultCenter removeObserver:mWatch]; mWatch = nil; [mPage removeFromSuperview]; mPage = nil; }

private:
    struct Info { AudioUnitParameterInfo info; std::string name, group; };
    static float norm(const Info& p, float v) { return p.info.maxValue > p.info.minValue ? std::clamp((v - p.info.minValue) / (p.info.maxValue - p.info.minValue), 0.f, 1.f) : 0.f; }
    static float plain(const Info& p, double v) {
        const float x = p.info.minValue + static_cast<float>(std::clamp(v, 0.0, 1.0)) * (p.info.maxValue - p.info.minValue);
        return p.info.unit == kAudioUnitParameterUnit_Indexed || p.info.unit == kAudioUnitParameterUnit_Boolean ? std::round(x) : x;
    }
    UInt32 inputs() const { UInt32 n = 0, size = sizeof n; return AudioUnitGetProperty(mUnit, kAudioUnitProperty_ElementCount, kAudioUnitScope_Input, 0, &n, &size) == noErr ? n : 0; }
    void readParams() {
        mInfo.clear();
        UInt32 size = 0;
        if (AudioUnitGetPropertyInfo(mUnit, kAudioUnitProperty_ParameterList, kAudioUnitScope_Global, 0, &size, nullptr) != noErr) return;
        std::vector<AudioUnitParameterID> ids(size / sizeof(AudioUnitParameterID));
        if (ids.empty() || AudioUnitGetProperty(mUnit, kAudioUnitProperty_ParameterList, kAudioUnitScope_Global, 0, ids.data(), &size) != noErr) return;
        for (const auto id : ids) {
            Info p{};
            UInt32 n = sizeof p.info;
            if (AudioUnitGetProperty(mUnit, kAudioUnitProperty_ParameterInfo, kAudioUnitScope_Global, id, &p.info, &n) != noErr || !(p.info.flags & kAudioUnitParameterFlag_IsWritable)) continue;
            p.name = p.info.flags & kAudioUnitParameterFlag_HasCFNameString ? str(p.info.cfNameString) : std::string(p.info.name, strnlen(p.info.name, sizeof p.info.name));
            if (p.info.flags & kAudioUnitParameterFlag_HasCFNameString && p.info.flags & kAudioUnitParameterFlag_CFNameRelease && p.info.cfNameString) CFRelease(p.info.cfNameString);
            mInfo[id] = p;
            AudioUnitEvent e{};
            e.mEventType = kAudioUnitEvent_ParameterValueChange;
            e.mArgument.mParameter = {mUnit, id, kAudioUnitScope_Global, 0};
            AUEventListenerAddEventType(mListener, this, &e);
        }
    }

    static OSStatus input(void* me, AudioUnitRenderActionFlags*, const AudioTimeStamp*, UInt32, UInt32 n, AudioBufferList* to) {
        auto& p = *static_cast<AuPlugin*>(me);
        for (UInt32 c = 0; c < to->mNumberBuffers; ++c) {
            auto& b = to->mBuffers[c];
            float* from = p.mDry[std::min<UInt32>(c, 1)];
            if (!b.mData) b.mData = from; else std::copy_n(from, std::min<UInt32>(n, kWireBlock), static_cast<float*>(b.mData));
            b.mDataByteSize = n * 4;
        }
        return noErr;
    }
    static OSStatus beat(void* me, Float64* at, Float64* tempo) {
        const auto* w = static_cast<AuPlugin*>(me)->mWire;
        if (!w) return -1;
        if (at) *at = w->beat;
        if (tempo) *tempo = w->bpm;
        return noErr;
    }
    static OSStatus bar(void* me, UInt32* next, Float32* over, UInt32* under, Float64* start) {
        const auto* w = static_cast<AuPlugin*>(me)->mWire;
        if (!w) return -1;
        if (next) *next = static_cast<UInt32>((std::ceil(w->beat) - w->beat) * 60.0 / w->bpm * static_cast<AuPlugin*>(me)->mRate);
        if (over) *over = static_cast<Float32>(w->numerator);
        if (under) *under = static_cast<UInt32>(w->denominator);
        if (start) *start = w->bar;
        return noErr;
    }
    static OSStatus state(void* me, Boolean* playing, Boolean* changed, Float64* sample, Boolean* cycling, Float64* from, Float64* to) {
        const auto* w = static_cast<AuPlugin*>(me)->mWire;
        if (!w) return -1;
        if (playing) *playing = w->playing != 0;
        if (changed) *changed = false;
        if (sample) *sample = w->beat * 60.0 / w->bpm * static_cast<AuPlugin*>(me)->mRate;
        if (cycling) *cycling = false;
        if (from) *from = 0;
        if (to) *to = 0;
        return noErr;
    }
    static void heard(void* me, AudioUnit, AudioUnitPropertyID what, AudioUnitScope, AudioUnitElement) {
        auto* p = static_cast<AuPlugin*>(me);
        desk::post([p, what, alive = p->mAlive] {
            if (!*alive) return;
            if (what == kAudioUnitProperty_Latency) { if (p->latencyChanged) p->latencyChanged(); }
            else { p->readParams(); if (p->paramsChanged) p->paramsChanged(); }
        });
    }
    static void turned(void* me, void*, const AudioUnitEvent* e, UInt64, Float32 v) {
        auto& p = *static_cast<AuPlugin*>(me);
        if (e->mEventType != kAudioUnitEvent_ParameterValueChange) return;
        const auto it = p.mInfo.find(e->mArgument.mParameter.mParameterID);
        if (it != p.mInfo.end() && p.changed) p.changed(it->first, norm(it->second, v));
    }

    AudioUnit mUnit = nullptr;
    AUEventListenerRef mListener = nullptr;
    std::shared_ptr<bool> mAlive = std::make_shared<bool>(true);
    std::map<AudioUnitParameterID, Info> mInfo;
    bool mPlays = false, mHears = true, mNotes = false, mActive = false;
    int mIn = 2, mOut = 2;
    double mRate = 48000, mSteady = 0;
    const Wire* mWire = nullptr;
    float mDry[2][kWireBlock]{}, mWet[2][kWireBlock]{};
    NSView* mPage = nil;
    id mWatch = nil;
};

}  // namespace

// There are no files: the system knows them all.
std::vector<Found> listAu(const std::string&) {
    std::vector<Found> out;
    for (const OSType type : {kAudioUnitType_MusicDevice, kAudioUnitType_Effect, kAudioUnitType_MusicEffect}) {
        const AudioComponentDescription want{type, 0, 0, 0, 0};
        for (AudioComponent c = nullptr; (c = AudioComponentFindNext(c, &want));) {
            AudioComponentDescription d{};
            CFStringRef name = nullptr;
            UInt32 version = 0;
            if (AudioComponentGetDescription(c, &d) != noErr || AudioComponentCopyName(c, &name) != noErr) continue;
            const std::string full = str(name);  // "Maker: Name"
            if (name) CFRelease(name);
            AudioComponentGetVersion(c, &version);
            const size_t colon = full.find(": ");
            out.push_back({code(d.componentType) + code(d.componentSubType) + code(d.componentManufacturer), colon == std::string::npos ? full : full.substr(colon + 2), colon == std::string::npos ? "" : full.substr(0, colon),
                           std::to_string(version >> 16) + "." + std::to_string(version >> 8 & 255) + "." + std::to_string(version & 255), "", type == kAudioUnitType_MusicDevice});
        }
    }
    return out;
}
std::unique_ptr<Plugin> loadAu(const std::string&, const std::string& id) { return std::make_unique<AuPlugin>(id); }

}  // namespace riff
