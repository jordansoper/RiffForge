#pragma once
#include <array>
#include <atomic>
#include <bitset>
#include <cstdlib>
#include <memory>
#include <mutex>
#include <vector>

#include "Arp.h"
#include "Arrangement.h"
#include "Fx.h"
#include "Late.h"
#include "SampleRing.h"
#include "Spectrum.h"
#include "SpscQueue.h"
#include "Transport.h"
#include "Types.h"
#include "Voice.h"

namespace riff {

// Platform-independent engine: no Oboe, no Android, so it is unit-tested on the host.
//
// Threading: render() belongs to the audio thread. post(), setArrangement(), setNeural() and
// reclaim() have one producer at a time (AudioEngine serialises callers). Other setters and getters are
// lock-free from any thread.
class EngineCore {
public:
    EngineCore();
    ~EngineCore();
    EngineCore(const EngineCore&) = delete;
    EngineCore& operator=(const EngineCore&) = delete;

    // Call only while no stream is running. Silences voices, drops stale notes.
    void prepare(double sampleRate);

    // Audio thread. Interleaved float output; no locks, allocation or I/O. `input` is live
    // audio of the same length, or null, with a sample for each of `inputs` in every frame.
    void render(float* out, int frames, int channels, const float* input = nullptr, int inputs = 1) noexcept;

    bool post(const Event& e) noexcept { return mEvents.push(e); }

    // Hands a new arrangement to the audio thread, which swaps it in without a glitch and
    // returns the old one to be freed here.
    void setArrangement(Arrangement next);
    void setSequence(std::vector<SeqNote> notes) { Arrangement a; a.notes = std::move(notes); setArrangement(std::move(a)); }

    // Same handover for a channel's amp capture or cabinet. An empty unit unloads the slot.
    void setNeural(int channel, NeuralUnit::Kind kind, std::unique_ptr<NeuralUnit> unit);
    // Waits until a render() that may be under way is over: what was out of its reach before is then safe to free.
    void afterRender() const;
    // How often audio was not there when it was to be played, because storage was slow or a file is gone.
    int starved() const noexcept { return mStarved.load(std::memory_order_relaxed); }
    void lostAudio() noexcept { mStarved.fetch_add(1, std::memory_order_relaxed); }
    // Frees whatever the audio thread has finished with. Producer thread.
    void reclaim();

    static constexpr int kMaxInputs = 32;
    // Plays an input through a track, or the pair from it on. A negative one ends that. Inputs that are not there are silent.
    void setMonitor(int track, int input = 0, bool pair = false) noexcept {
        if (track >= 0 && track < kMaxTracks) mMonitors[static_cast<size_t>(track)].store(input < 0 || input >= kMaxInputs ? 0 : pair ? -1 - input : 1 + input, std::memory_order_relaxed);
    }
    // Which inputs are captured, up to kMaxInputs of them. Call while nothing is recorded.
    void capture(const std::vector<int>& inputs) noexcept;
    // Input captured since a Play event that asked for it, a sample for each of those in every frame. One reader at a time.
    SampleRing& recorded() noexcept { return mRecorded; }
    bool recording() const noexcept { return mRecordingOut.load(std::memory_order_acquire); }

    // Tempo and time signature at the start of the song.
    void setBpm(double bpm) noexcept;
    // How fast time goes in the song, to follow another device. Audio keeps its own speed.
    void setRate(double rate) noexcept;
    void setTimeSignature(int num, int den) noexcept;
    double startBpm() const noexcept { return mBpm.load(std::memory_order_relaxed); }
    // Whether playback goes round a cycle, and which.
    bool loop(double& start, double& end) const noexcept { start = mLoopStart.load(std::memory_order_relaxed); end = mLoopEnd.load(std::memory_order_relaxed); return mLoop.load(std::memory_order_relaxed); }
    void setMetronome(bool on) noexcept { mMetronome.store(on, std::memory_order_relaxed); }
    // How the metronome and count-in sound: `division` clicks to a beat, and whether the first beat of a bar stands out.
    enum class ClickSound : uint8_t { Beep, Wood, Tick, Bell, Count };
    void setClick(float level, int sound, int division, bool accent) noexcept;
    void setLoop(bool on, double start, double end) noexcept;
    void setMasterGain(float g) noexcept;

    void setInstrument(int track, int instrument) noexcept;
    // The rest take any mixer channel (Types.h). The master's level is setMasterGain.
    void setTrackMix(int channel, float gain, float pan, bool mute, bool solo) noexcept;
    void setFxChain(int channel, uint64_t chain) noexcept;
    void setFxParam(int channel, int fx, int param, float value) noexcept;
    // What a synthesizer or sampler track is set to; `param` is a SynthParam.
    void setSynthParam(int track, int param, float value) noexcept;
    // How one piece of a kit sounds, from its next hit. Null for as it comes.
    void setDrum(int track, int note, const DrumSetting* setting) noexcept;
    // A keyboard's wheel or pedal (Lane::Bend and so on). It takes over from what the song has for it, until
    // playback next starts or goes round the cycle.
    void setWheel(int track, int wheel, float value) noexcept;
    // Plays the keys held on a track one after another; `packed` is as ArpSetting reads it. The song's notes come arpeggiated.
    void setArp(int track, uint32_t packed) noexcept;
    // Where a track goes: a bus, or -1 for the stereo output, plus a post-fader level to each bus.
    void setRouting(int track, int bus, const std::array<float, kBuses>& sends) noexcept;

    bool playing() const noexcept { return mPlayingOut.load(std::memory_order_relaxed); }
    double position() const noexcept { return mPositionOut.load(std::memory_order_relaxed); }
    // Where playback is and which frame of the stream that was, for keeping other devices in time.
    struct Clock {
        bool playing = false;
        double beat = 0.0;    // at `frame`
        double from = 0.0;    // notes before this are skipped, as in a count-in
        int64_t frame = 0;    // rendered since prepare()
        uint32_t jumps = 0;   // plays, stops and seeks so far
        uint32_t laps = 0;    // times round the cycle so far
    };
    Clock clock() const noexcept;
    // Peak since the last call. Indexed by channel; the master has two, left and right.
    float takePeak(int channel) noexcept { return mPeaks[static_cast<size_t>(channel)].exchange(0.f, std::memory_order_relaxed); }
    // Where one of a channel's effects from another maker is played, Guest1 being 0. Null takes it away. Gives back what was
    // there, which nothing uses any more.
    Guest* setGuest(int channel, int slot, Guest* guest);
    // How far a compressor, limiter or the like turns a channel down, in dB.
    float reduction(int channel, int fx) const noexcept;
    float reading(int channel, int fx, int i) const noexcept;  // see FxRack::reading
    // A look at what comes out of a channel's effects. One channel at a time, -1 for none.
    void watchSpectrum(int channel) noexcept { mSpectrum.watch(channel); }
    void spectrum(float* out, int count) const { mSpectrum.read(static_cast<float>(mSampleRate), out, count); }
    // How long after the song's position its sound comes out, in frames: as long as the slowest plug-ins take, which
    // everything else waits for. The channels alone, as left() and right() give them, are `false`. Any thread.
    int lateness(bool master = true) const noexcept;
    double latenessMs() const noexcept { return 1000.0 * lateness() / mSampleRate; }
    static constexpr int kMeters = kChannels + 1;
    // What a channel gave in the last block, after its fader and in step with the others. Only for whoever calls render().
    const float* left(int channel) const noexcept { return mChannels[static_cast<size_t>(channel)].left.data(); }
    const float* right(int channel) const noexcept { return mChannels[static_cast<size_t>(channel)].right.data(); }

private:
    static constexpr int kPlayers = 256;

    // A channel's plug-ins take more than a megabyte, so they come into being when it first has any. Then they stay.
    struct Rack {
        std::atomic<FxRack*> made{nullptr};
        ~Rack() { delete made.load(); }
        FxRack* get() const noexcept { return made.load(std::memory_order_acquire); }
        int latency(uint64_t chain, FxType until = FxType::Count) const noexcept { const auto* r = chain ? get() : nullptr; return r ? r->latency(chain, until) : 0; }
    };
    struct Channel {  // audio-thread state
        Rack fx;
        uint64_t chain = 0;  // as of this block, so that values and plug-ins always belong together
        std::array<FxValues, kNumFx> values{};
        std::array<NeuralUnit*, NeuralUnit::KindCount> neural{};
        float gainL = 0.f, gainR = 0.f;  // smoothed
        std::array<float, kBuses> send{}, early{};  // after the fader, and before it
        float heard = 0.f;  // 1 unless muted, smoothed: for sends before the fader
        std::atomic<Late*> dry{nullptr};  // as `late`, before the fader. Made with the first send that needs it.
        ~Channel() { delete dry.load(); }
        int idleFrames = 1 << 30;
        bool asleep = true, live = true;
        // Tracks wait for each other at the buses, then all wait for the buses.
        Late late;
        Late::Tap near, far, first;
        int arrival = 0, toBus = 0, toMaster = 0;  // how late what comes in is; how long to hold what goes out
        int touched = 0;  // frames for which it still counts as being played by hand
        alignas(16) std::array<float, kMaxBlock> left{}, right{};
    };
    // A sample being played, by a clip or in place of a drum.
    struct Player {
        const Sample* sample = nullptr;  // null when free
        int64_t clip = -1;               // -1 for notes
        int track = 0, note = 0;
        double pos = 0, step = 1;
        float gain = 0, env = 0, slope = 0;  // slope < 0 while fading out
        double start = 0;  // where in the sample the clip begins
        double end = 0;    // beat at which the clip ends
        Fade in{}, out{};
        const std::vector<Level>* levels = nullptr;  // the clip's, or null if it has none
        bool dry = false;  // waiting for storage
        DrumTone tone;
        void fade(float frames) { slope = -1.f / frames; }
    };
    struct Drum {  // a DrumSetting, written by control threads
        std::atomic<bool> set{false}, mute{false};
        std::atomic<int16_t> kit{0}, note{-1};
        std::array<std::atomic<float>, DrumParam::Count> v{};
        DrumSetting load() const noexcept;
    };
    struct Params {  // written by control threads
        std::array<Drum, 128> drums{};
        std::atomic<uint8_t> instrument{0};
        std::atomic<int> bus{-1};
        std::array<std::atomic<float>, kBuses> sends{};  // below 0 it is taken before the fader
        std::atomic<float> gain{0.7f}, pan{0.f};
        std::atomic<bool> mute{false}, solo{false};
        std::atomic<uint64_t> chain{0};
        Guests guests{};
        std::atomic<uint32_t> arp{0};
        std::array<std::atomic<float>, SynthParam::Count> synth{};
        std::array<std::atomic<float>, kWheels> wheels{0.f, 0.f, 1.f, 0.f};
        std::array<std::atomic<uint32_t>, kWheels> wheelMoves{};
        std::array<std::atomic<NeuralUnit*>, NeuralUnit::KindCount> neural{};
        std::array<std::array<std::atomic<float>, kFxParams>, kNumFx> fx;
    };
    struct Held { double end; uint8_t track, note, string; };

    void handle(const Event& e) noexcept;
    void makeRack(int channel);
    // Whether a track may have something to play. One that sleeps costs next to nothing.
    bool awake(int channel) const noexcept { return mChannels[static_cast<size_t>(channel)].idleFrames <= static_cast<int>(mSampleRate * 3.f); }
    void noteOn(int track, int note, float velocity, Articulation art, const Technique& technique) noexcept;
    void noteOff(int track, int note, int string = kAnyString) noexcept;
    // Passes on to the track's plug-ins from others what happens at this frame.
    void tell(int track, GuestNote::Kind kind, int key, float value) noexcept;
    void askGuests(int frames) noexcept;
    struct Arp {
        struct Key { uint8_t note = 0; float velocity = 0.f; Articulation articulation{}; Technique technique{}; };
        struct Ring { uint8_t note; double end; };
        uint32_t packed = 0;
        ArpSetting set{};
        std::array<Key, kVoicesPerTrack> keys{};  // in the order they went down
        int count = 0, ringing = 0;
        std::array<Ring, kVoicesPerTrack> ring{};
        int64_t step = 0, tick = 0;  // since the keys went down; the next one of the song
        double clock = 0.0;          // beats since then, for when the song stands still
        double fired = -1e18, end = 0.0;
        int octave = 0;
    };
    void arpOn(int t, const Event& e) noexcept;
    bool arpOff(int t, int note) noexcept;
    void arpPlay(int t, const Arp::Key& key, int octave, double end) noexcept;
    void hushArp(int t) noexcept;
    void realignArps() noexcept;
    int runArps(int maxFrames) noexcept;
    double arpBeat(int t) const noexcept { return mTransport.playing() ? mTransport.position() : mArps[t].clock; }
    void chokeAll() noexcept;
    void locate(double position, double firstNote) noexcept;
    bool playSample(int track, int note, float velocity, const DrumTone& tone) noexcept;
    void playPatch(Instrument type, int track, int note, float velocity) noexcept;
    Voice& freeVoice(int track) noexcept;
    Player& freePlayer() noexcept;
    void startClip(const Clip& c, double at) noexcept;
    void renderPlayers(int from, int n) noexcept;
    void turnWheels(double position) noexcept;
    void releaseWheels() noexcept;
    double tempo() const noexcept;
    void refreshMeter(bool exactly = false) noexcept;
    void adoptArrangement() noexcept;
    void adoptNeural() noexcept;
    int runDueEvents(int maxFrames) noexcept;
    void renderBlock(float* out, int frames, int channels, const float* input, int inputs) noexcept;
    void loadControls(double position) noexcept;
    void align(int frames, bool input) noexcept;
    FxKeys keysFor(int channel, int frames) noexcept;
    const float* keyFor(int channel, FxType fx, std::array<float, kMaxBlock>& to, int frames) noexcept;
    void processChannel(int c, int frames, float* mixL, float* mixR) noexcept;
    void strikeClick(float level, int pitch) noexcept;
    void renderClick(int from, int to) noexcept;

    SpscQueue<Event, 1024> mEvents;
    std::atomic<Arrangement*> mIncoming{nullptr};
    SpscQueue<Arrangement*, 16> mRetired;
    SampleRing mRecorded{1 << 20};  // 22 s of one input or 0.7 s of 32, far longer than the reader sleeps
    SpscQueue<NeuralUnit*, 128> mRetiredNeural;
    std::array<Params, kChannels> mParams;
    std::atomic<double> mBpm{120.0}, mRate{1.0}, mLoopStart{0.0}, mLoopEnd{0.0};
    std::atomic<uint32_t> mTimeSig{(4u << 8) | 4u};
    std::atomic<bool> mMetronome{true}, mLoop{false}, mClickAccent{true};
    std::atomic<float> mClickLevel{1.f};
    std::atomic<int> mClickSound{0}, mClickDivision{1};
    std::atomic<float> mMasterGain{1.f};

    std::array<std::atomic<int>, kMaxTracks> mMonitors{};  // 0 for none, 1 and up for an input, -1 and down for a pair
    std::array<std::atomic<int>, kMaxInputs> mCapture{};
    std::atomic<int> mCaptures{1};
    std::array<float, kMaxBlock * kMaxInputs> mCaptured{};

    std::atomic<uint32_t> mRenders{0};  // odd while one is under way
    std::atomic<int> mStarved{0};
    std::atomic<bool> mPlayingOut{false}, mRecordingOut{false};
    std::atomic<double> mPositionOut{0.0};
    // The clock's fields change together: the version is odd while they do.
    std::atomic<uint32_t> mClockVersion{0}, mJumpsOut{0}, mLapsOut{0};
    std::atomic<double> mClockBeat{0.0}, mClockFrom{0.0};
    std::atomic<int64_t> mClockFrame{0};
    std::atomic<bool> mClockPlaying{false};
    std::array<std::atomic<float>, kMeters> mPeaks{};

    // Audio-thread state.
    struct Free { void operator()(float* p) const { std::free(p); } };
    std::unique_ptr<float[], Free> mStringMemory;  // for every voice there can be; the system provides what gets used
    std::mutex mRackLock;  // between control threads
    std::array<std::array<Voice, kVoicesPerTrack>, kMaxTracks> mVoices;
    std::array<std::array<uint8_t, 128>, kMaxTracks> mTakes{};  // times each note was played
    std::array<Player, kPlayers> mPlayers{};
    std::array<Channel, kChannels> mChannels;
    Spectrum mSpectrum;
    std::array<float, kChannels> mGain{}, mPan{};  // after automation
    std::array<std::array<float, kMaxBlock>, kMaxTracks> mKeys{};  // what sidechains hear
    std::array<Late, kMaxTracks> mKeysLate;
    alignas(16) std::array<float, kMaxBlock> mKey{}, mVoice{}, mDry[2]{}, mNear[2]{}, mFar[2]{}, mSpare{};
    Late mClickLate;
    Late::Tap mClickTap;
    bool mAnySolo = false;
    struct Wheels {
        std::array<float, kWheels> now{0.f, 0.f, 1.f, 0.f};
        std::array<uint32_t, kWheels> moves{};  // as of when the song last took over
        float level = 1.f;    // what expression comes to, smoothed
    };
    std::array<Wheels, kMaxTracks> mWheels{};
    std::array<Arp, kMaxTracks> mArps{};
    std::array<SynthPatch, kMaxTracks> mPatches{};
    struct Pressed {  // keys that are down, the latest last
        std::array<uint8_t, kVoicesPerTrack> notes{};
        int count = 0;
        void lift(int note) noexcept { count = static_cast<int>(std::remove(notes.begin(), notes.begin() + count, static_cast<uint8_t>(note)) - notes.begin()); }
        void press(int note) noexcept { if (count < kVoicesPerTrack) notes[static_cast<size_t>(count++)] = static_cast<uint8_t>(note); }
    };
    std::array<Pressed, kMaxTracks> mPressed{};
    struct Hosting {  // of a track, for its plug-ins from others
        bool any = false;   // as of this block
        std::array<float, 2> wheels{};  // bend and mod, as they were told
        std::bitset<128> keys{};        // that are down
        GuestNotes notes;
    };
    std::array<Hosting, kMaxTracks> mHosting{};
    int mFrame = 0;  // of the block, where things now happen
    std::array<std::bitset<128>, kMaxTracks> mByHand{};  // keys the player holds, not the song
    std::array<int, kMaxTracks> mLastKey{};  // for glide; -1 before any
    Transport mTransport;
    Arrangement* mSong;
    size_t mCursor = 0, mClipCursor = 0, mTempoCursor = 0, mMeterCursor = 0;
    double mResumeAt = 0.0;   // where clips already under way pick up after a jump
    bool mResume = false, mRecording = false, mCapturing = false;
    double mRecordFrom = 0.0, mRecordTo = 1e18;
    std::array<Held, kMaxTracks * kVoicesPerTrack> mHeld{};
    int mNumHeld = 0;
    bool mLoopArmed = false;
    int64_t mRendered = 0;
    double mClockStart = 0.0;
    uint32_t mJumps = 0, mLaps = 0;
    double mClickBeat = 1.0;       // quarter notes per click
    int mClicksPerBar = 4, mClicksPerBeat = 1;
    double mMeterStart = 0.0;
    int64_t mNextClick = 0;
    double mCountInEnd = -1e18;
    FxTime mFxTime{};
    float mSampleRate = 48000.f, mGainSmooth = 0.f, mMaster = 0.f;
    ClickSound mClicking = ClickSound::Beep;
    float mClickPhase = 0.f, mClickInc = 0.f, mClickPhase2 = 0.f, mClickInc2 = 0.f, mClickEnv = 0.f, mClickDecay = 1.f, mClickLast = 0.f;
    uint32_t mClickNoise = 1;
    uint32_t mAge = 0;
    alignas(16) std::array<float, kMaxBlock> mClick{};

    static_assert(std::atomic<double>::is_always_lock_free);
    static_assert(std::atomic<uint64_t>::is_always_lock_free);
    static_assert(std::atomic<Arrangement*>::is_always_lock_free);
};

}  // namespace riff
