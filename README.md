# RiffForge

Metal-focused MIDI sketchpad for Android foldables. Kotlin/Compose UI, C++20 engine on Oboe/AAudio.

**Status: 0.5 beta 1.** Multiple projects, regions, piano roll, guitar and bass tab, playable keyboard, fretboard and drum pads, MIDI keyboards, note and audio recording, tempo and time signature changes, sections, automation, swing and humanize, mixer with four buses, sends and sidechain, up to eight plug-ins per channel, a sampler, Neural Amp Modeler captures and cabinet IRs, MIDI import and export, and WAV export. The built-in sounds are all synthesised. The app has no network access; it asks for the microphone only when you record or listen to an input.

Not built:

- **Third-party plug-ins.** Android has no settled plug-in format to host.
- **Time-stretching.** Audio keeps its own speed when the tempo changes.
- **Streaming from storage.** Audio is held in memory: about 11.5 MB a minute in mono, 23 MB in stereo. Imports are limited to 15 minutes.
- **Pitch bend on MIDI import.** Notes come in; bends and controllers do not.

## Build

Needs JDK 17+, Android SDK platform 37.2, NDK 29.0.14206865 and CMake 3.31.6. Android Studio offers to install any that are missing.

```
./gradlew :app:installDebug
```

Engine tests run on a desktop, with no device. They cover tuning, timing, looping, effects and thread safety, and run three times: plain, ASan/UBSan and TSan (use GCC, or a Clang with sanitizer runtimes).

```
./gradlew :app:testDebugUnitTest   # model, MIDI and storage
cmake -S app/src/main/cpp/tests -B build-host && cmake --build build-host && ctest --test-dir build-host --output-on-failure
```

## Layout

```
app/src/main/
├── cpp/
│   ├── core/                 Portable engine: no Android or Oboe includes
│   │   ├── Types.h           Events, instruments, techniques
│   │   ├── SpscQueue.h       Wait-free ring buffer
│   │   ├── Transport.h       Drift-free musical clock
│   │   ├── Dsp.h             Filters, saturation, oversampling
│   │   ├── Voice.*           String model, drum kit, piano, synths
│   │   ├── Fx.*              The nine plug-ins and their parameter ranges
│   │   ├── Neural.*          Loads .nam captures and .wav impulse responses
│   │   ├── Sample.*          WAV reading and writing
│   │   ├── Arrangement.*     Everything the sequencer plays, as one immutable object
│   │   ├── Recorder.*        Input to disk through a ring buffer and a writer thread
│   │   ├── Offline.*         Export, using a second engine
│   │   └── EngineCore.*      Sequencer, cycle, automation, buses, metering
│   ├── audio/AudioEngine.*   Oboe stream, latency tuning, route-change recovery
│   ├── jni/jni_bridge.cpp
│   ├── third_party/          NAM core, Eigen, JSON (versions and licences in its README)
│   └── tests/
└── java/com/riffforge/
    ├── audio/                NativeEngine (JNI), EngineLink and AudioController (project to engine sync), MIDI keyboards
    ├── model/                Project, editing and tab operations, playing techniques, tempo and bar maps, MIDI import and export, effects and presets, demo song
    ├── storage/              Projects, audio library, capture library
    └── ui/                   ArrangeView, SongLane, AutomationView, PianoRoll, TabEditor, PlaySurfaces, MixerView, PluginView, ControlBar
```

## How edits reach the audio thread

`Project` is immutable. Each edit makes a new one; undo keeps the old. `AudioController.sync` compares the two and sends only what changed. Notes, clips, samples, tempos and automation go over as a complete new arrangement, swapped in with one atomic exchange. The audio thread hands the old one back through a queue so that it is freed elsewhere.

Export runs the same `EngineLink` against a second engine, so a mix is saved by the code that plays it.

## Recording

Takes are recorded dry, so plug-ins can change afterwards. A clip starts late by the output latency plus the input latency that Android reports, which lines it up with what the player heard. If a device reports these wrongly, takes will sit early or late.

## Playing techniques

Each guitar or bass note has an `Articulation` (how it is struck: picked, muted, hammered, slid into, tapped, pinched, scraped) and an `Expression` (what happens next: bend, vibrato, slides in and out, whammy, trill, tremolo picking, stroke, mute depth, rake, strum, let ring).

`model/Performance.kt` works out what the hands do. It joins slurred notes on a string, splits trills and tremolo into single notes, and adds up every pitch movement into one curve of at most 12 points. The engine and MIDI export both play that result. The engine knows only about strings, strokes, mute depth, a pitch curve and vibrato, so most new techniques need no C++.

Curves are timed in seconds, so a tempo change resends the sequence.

## Neural amps

A Neural Amp loads any `.nam` file its bundled NAM core supports, plus an optional `.wav` cabinet IR. Files are copied into app storage. Loading and level-matching happen on a background thread; the finished model is swapped in atomically. The stream is fixed at 48 kHz because captures normally run at that rate.

The bundled captures are the NAM core project's MIT-licensed examples. Others found online carry their own terms: check before redistributing them.

## Threading rules

- `EngineCore::render` runs on the audio thread. It must not lock, allocate, log or do I/O. A host test fails if it allocates.
- Ordered events (notes, play, stop) go through the ring buffer.
- Continuous values (gain, plug-in knobs, tempo, mute) are atomics, so a slider drag cannot fill the queue and drop a note-off.
- `AudioEngine`'s mutexes are only for control threads.

## Adding an effect

1. Add the type and its ranges in `cpp/core/Fx.h` and `Fx.cpp`.
2. Append the same type and parameter order to `EffectType` in `model/Effects.kt`. Never reorder: saved projects and the engine rely on it.
3. A chain holds at most eight plug-ins, because it packs into 64 bits.

## Licence

[MIT](LICENSE). Bundled third-party code in `app/src/main/cpp/third_party` keeps its own licences: NAM core and JSON for Modern C++ are MIT, and Eigen is mainly MPL-2.0.
