# RiffForge

A music studio that works the way Logic Pro does, for Android foldables, Windows, macOS and Linux. Kotlin/Compose UI, and a C++20 engine on Oboe on Android and miniaudio elsewhere.

**Status: 0.12.0.** Beta. For Android, Windows, macOS and Linux. Multiple projects, regions, Live Loops, track stacks, external MIDI tracks, take folders with swipe comping, fades and crossfades, punch recording, Flex Time and Flex Pitch, session players, step sequencer, chord track, a chords page with patterns to play them, a beats page with drum beats and fills in 12 time signatures, piano roll, guitar and bass tab, playable keyboard, fretboard and drum pads, MIDI keyboards, note and audio recording, tempo and time signature changes, sections, pitch bend and mod wheels, automation that can be recorded by moving the faders, swing and humanize, mixer with four buses, sends and sidechain, 37 plug-ins with up to eight per channel, CLAP, VST3 and Audio Unit plug-ins on computers, a library of loops, an arpeggiator, an editable synthesizer, a sampler with zones, loops and slicing, Neural Amp Modeler captures and cabinet IRs, MIDI import and export, and WAV export of the mix or its stems. There are 51 instruments and a browser of ready-made sounds. 43 of them play recordings of real instruments (see [Instruments](#instruments)); the synths, drum machine and drawbar organ are synthesised, and the sampler plays your own files. The app uses the network only to share projects with devices nearby, once you turn that on; it asks for the microphone only when you record or listen to an input.

Not built (see also [ROADMAP.md](ROADMAP.md), what other DAWs have):

- **Plug-ins from other makers on Android.** They run on computers only, see below.
- **Flex by itself.** Audio keeps its own speed when the tempo changes until Flex is turned on for its region. Logic's Rhythmic and Automatic modes are missing.
- **Flex on long recordings.** Clips longer than 4 seconds are read from storage while they play (`cpp/core/Streamer.h`), but what Flex has worked out for a region is held in memory: about 11.5 MB a minute in mono, 23 MB in stereo. Flex takes files of up to 20 minutes; imports may last 2 hours.
- **Ableton Link.** It is not planned. MIDI clock keeps time with other devices.
- **Everything about a group's fader:** it cannot be automated. A controller's knobs and lights are not moved back when something changes on the screen.
- **Arpeggiating keys** played by hand on external MIDI tracks. Their regions are arpeggiated.
- **Punching in by hand.** The range has to be set before recording starts.
- **Crossfades between takes.** Inside a take folder, parts are joined with a fixed fade of 4 ms.
- **All of Live Loops.** Cells all share one start setting, and pad controllers are not lit. An instrument is recorded into a cell of a set length, not until you tap.
- **Notes on a stack's main track.** They have to be on the tracks inside.
- **All controllers on MIDI import.** Pitch bend, mod wheel, expression and channel pressure come in; the others do not.
- **Per-note bends (MPE) and polyphonic aftertouch** from a keyboard.
- **A Write mode for automation,** which would erase everything it passes. Use Latch.

## Options, undo and redo

- **Hold a finger** on a region, a track, a stack, a mixer strip, a scene or a cell to see everything that can be done with it, including *Delete*. Hold an empty lane to add a region there, or paste one.
- **Pinch** the track list, or the empty space below it: sideways zooms in and out, up and down makes the tracks taller or shorter. The height is remembered.
- **Splitting and merging**: *Split at playhead* cuts every selected region that the playhead is in. The scissors cut a region where you touch it; slide to aim, or choose *Equal parts* (or hold Alt) to cut all of it into pieces as long as the first. *Merge* makes one region of those selected on each track. Notes stay notes, a cut recording is put back together, and other recordings are mixed into a new file without the track's fader, pan or plug-ins, which go on working on it. On a computer the keys are Ctrl or ⌘ with T and J, and I for the scissors.
- **Notes** have the same menu in the piano roll and tab: hold one, or any of several that are selected, to cut, copy, repeat, transpose, mute, split, join, quantize, stretch or reverse them. Hold an empty place to paste there.
- **Regions** can be cut, copied, repeated (so many times, or to the end of the song), transposed, muted, renamed, coloured, quantized, humanized, made louder or softer, played at half or double speed, and reversed. Audio keeps its pitch at another speed, and goes backwards in a new file. *Set cycle to region* loops it.
- **Grooves:** *Take its groove…* in the menu of a region, under *Change notes and audio*, keeps how early, late and hard each step is played, for up to 8 bars. *Give it a groove…* gives it, or a plain swing, to the selected regions, as much as you like. Recordings are moved with Flex, hit by hit, and keep their loudness. A step on which the groove has nothing stays as it is.
- **Strip silence and split at hits**, in the same place, cut the selected recordings into regions, with a picture of the cuts before they are made. The files stay whole, so an edge can be drawn out again.
- **Select several regions** with the pointer in the bar at the top: tap them, or drag a box around them, then drag them or use the menu on them all. Everything is one step to undo.
- **Freeze**, in the menu of a track or stack, plays the track from a file with its instrument and plug-ins at rest, which saves processing and memory. Fader, pan, sends, name and Live Loops cells stay free to change; a change to anything else unfreezes the track, and undo freezes it again. To play or record on it, unfreeze it first.
- **Bounce in place** turns regions into recordings on new tracks, with their plug-ins or without. *Export…* saves them as a WAV or MIDI file.
- **Settings**, in the project menu, shows the version and other details of the app.
- **Undo and Redo** are at the top right, and in most of those menus. They go back through the last 100 changes. After deleting something, *UNDO* also appears at the bottom for a few seconds.

## Key and sections of the song

- **Key:** tap *KEY* beside the time signature. It can be worked out from the notes that are there. The piano roll then dims the rows outside the key; *Only* leaves them out, except those that have notes. *Fit to* the key, in the menus of notes and regions, moves notes to the nearest one in it. Nothing changes by itself.
- **Ghosts**, in the piano roll, shows the notes of all other tracks, or of one, faintly behind those you edit. Drum kits only show other kits.
- **Sections:** hold a section in the song lane to copy, move or delete it, or to insert empty bars. It takes every track along, with tempo, time signatures, chords and automation. The cycle or a single bar can be used instead. Regions that go across an edge are cut there; Live Loops cells stay as they are.

## Tracks, sounds and templates

- **Moving tracks:** drag a track or stack by its icon in the track list; a line shows where it goes. Dropped among the tracks of an open stack, a track joins it. *Move up* and *Move down* in its menu do the same a step at a time.
- **Colours:** *Colour…* in the menu of a track, bus or stack. Regions without a colour of their own follow it.
- **Sounds:** the browser searches names, instruments and plug-ins in all families. ☆ keeps a sound under *Favourites*. *Save this sound…* keeps the instrument and plug-ins of the track under *My sounds*. A sampler's cannot be saved, as its recordings belong to the project.
- **Plug-ins:** *Settings > Save these settings…* keeps those of one plug-in, and *Presets > Save this chain…* all of a channel, for every project. A compressor's sidechain is not saved with them.
- **Templates:** *Projects > New from > Template…* has five to start from, and your own. *Save as template…*, in the ⋯ menu of the open project there, keeps tracks, sounds, mixer and tempo, and if you like what is in the tracks too.
- **One file:** *Save as a file…* in the project menu puts the project and everything it uses in a `.riffforge` file, to keep or send. *Projects > Open file* opens it on any device, beside the projects there. It is a zip file; see `share/ProjectFile.kt`.
- **From Logic Pro:** *Projects > New from > Logic Pro project…* makes a new project of a `.logicx` project; see [Logic Pro projects](#logic-pro-projects).

- **On Android, copies outside the app.** Android deletes an app's own files when it is uninstalled, so every project is also kept as such a file in `Documents/RiffForge`. That is done when you leave the app, every five minutes while nothing plays, and when you open *Projects*, which says if a copy could not be made. After installing the app again, *Projects > Restore…* brings them back from that folder. Deleting a project deletes its copy. Versions, templates, *My sounds* and settings are not copied, and the copies take up as much space as the projects.

## Logic Pro projects

*Projects > New from > Logic Pro project…* takes a `.logicx` project, the folder it is in, or a zip file of either. A `.logicx` project is a folder that macOS shows as one file: on Android, Windows and Linux choose it as a folder. If it was saved as a folder, with *Audio Files* beside it, choose the outer folder on Android. The Logic project is only read.

- **Comes in:** track names and order, MIDI notes, audio regions with their trims, loops (written out), muted regions, tempo and time signature changes, markers, key, volume, pan, mute, solo, and the buses that tracks play into. A take folder comes in as what it plays.
- **Does not:** Logic's instruments and plug-ins, sends, automation, fades, Flex, other takes, controllers such as pitch bend, and region settings such as transpose and gain. Drummer and pattern regions have to be converted to MIDI regions in Logic first. Tracks without regions are left out.
- **Differs:** instruments are chosen by the names of the tracks. Tempos are rounded to whole numbers, so at 97.5 BPM a long recording drifts from the bars unless Flex is turned on.
- After opening, a list says what was changed or missing in this project.

Apple does not document the format. RiffForge reads it as [logic2ableton](https://github.com/Evilander/logic2ableton) (MIT licence) worked it out, from saves of Logic 10.6 and 11; other versions may open in part or not at all. The tests use files that were made for them, not by Logic. The code is in `model/LogicData.kt`, `model/LogicImport.kt` and `storage/LogicFiles.kt`.

## Sharing projects between devices

*Share with a device…* in the project menu sends the open project, with its recordings, samples, amp captures and cabinets, straight to another phone, tablet or computer on the same network.

- **Turn on** *Share with nearby devices* on both. It stays on, and devices then see each other whenever RiffForge is open on both. Android 17 asks for permission first; Windows and macOS may ask too.
- **Choose the device.** Both show a code of six digits. If it is the same, agree on both, and the project is sent. If a device is not in the list, type the address it shows.
- **Sending it back:** a project keeps its identity, so the other device asks whether to replace the one there or keep both, and says when each was changed. Replacing cannot be undone. Changes made on both sides are not merged.
- Files that are there already are not sent again. A device with an older version of the app does not accept projects from a newer one.
- Your own library of chords, beats, patches and tunings stays on each device; what the project uses is in the project.

Everything is encrypted between the two devices and goes through no server. The code is in `share/`: `Finder.kt` finds devices (UDP port 47823, multicast and broadcast), `Channel.kt` is the encrypted connection, `Nearby.kt` the exchange (TCP, the same port if it is free) and `Bundle.kt` the files.

## Arpeggiator and plug-ins

- **Arpeggiator:** add it with *+* on the plug-ins page, or turn on *Arp* beside the keys. It has seven rates, six orders, one to four octaves, note length and swing. *Latch* keeps a chord going when you let go. Regions keep the chords, and *Write notes into regions* turns what you hear into ordinary notes. MIDI export has it as heard.
- **Settings:** every plug-in's page has a *Settings* menu to start from. *+* lists plug-ins by what they are for. Knobs glide and bypassing fades, so neither clicks. There can be one of each kind per channel. Hold one, there or in the mixer, to copy or move it to another track, bus or the master; moved, it takes its automation and MIDI assignments along.
- **Dynamics:** noise gate (hold, floor, key filter), compressor (clean, opto and FET styles, knee, peak or RMS, sidechain, automatic make-up), multiband compressor, limiter, de-esser and transient shaper. They show how far they turn the level down.
- **Amps and drive:** amp (five channels, four cabinets, sag, microphone position), Neural Amp, overdrive (five pedals), saturator (tape, tube, transformer, clipper) and bitcrusher.
- **EQ and filters:** Channel EQ shows the sound of the channel behind its curve; drag the points to move the bands. Its cuts fall at 12, 24 or 48 dB an octave. Also a ten-band graphic EQ, an auto filter and an exciter.
- **Modulation:** chorus, phaser, flanger, tremolo and auto-pan, and a rotary speaker. Phaser, flanger, tremolo and auto filter can run in time with the song.
- **Delay and reverb:** ping-pong, stereo or mono delay, in time or in milliseconds, with tape wow, drive and ducking. Reverb is classic, room, hall, plate, spring or shimmer, and can be frozen.
- **Convolution reverb:** plays the sound in a room from its impulse response. Six rooms come with it, from a vocal booth to a stone church; they are calculated by `tools/build_rooms.py`, not recorded. Import WAV recordings of real ones, up to 10 s.
- **EQs that listen:** *Dynamic EQ* has three bands that move only when there is too much there, or too little to lift. *Match EQ* hears your sound and one you like, and works out the difference, which *Amount* scales.
- **Voices:** the *Vocoder* makes a synthesizer, a chord or the track itself speak with the voice of this or another track. The *Harmonizer* adds up to three voices, in steps of a key, to one that sings one note at a time.
- **Effects of time and spectrum:** *Beat Repeat* catches a moment and repeats it in time, on a schedule, by chance or by hand. *Spectral* freezes, blurs, cleans or whispers a sound; it adds 43 ms, which is compensated for.
- **Pitch:** pitch shifter with two voices, octaver, pitch correction to a key and scale, ring modulator and frequency shifter. A single note comes out of the shifter 3 to 8 ms late and out of the correction 1 to 6 ms, lower notes later than higher ones; chords through the shifter take up to about 20 ms. Correction works on one note at a time and moves the tone of a voice along with its pitch.
- **Metering and tools:** tuner, loudness meter (LUFS and true peak, as in ITU-R BS.1770), stereo image, and gain with balance, mono, channel swap and polarity.
- **Limiter:** nothing gets past its ceiling, not even peaks between samples. It delays its channel by about 1.6 ms.
- **Delay compensation:** during playback, every other track, the buses, sends, sidechains, automation and the click wait for the slowest plug-ins, and exports and recordings allow for it. Pitch tools vary with the note, so they are counted at a typical 7 ms (shifter) and 3 ms (correction) and can be a few milliseconds off. A track being played by hand or heard through the input never waits, so for as long as it is played (and two seconds after its last key) its clips are not held back either.

## Plug-ins from other makers

On computers RiffForge runs CLAP and VST3 plug-ins, and Audio Units (AUv2) on a Mac, as effects and as instruments. Only plug-ins made for the computer's own processor run: on an Apple silicon Mac those that say Universal or Apple silicon.

- **Finding them:** choose *From other makers…* in the *+* menu of the plug-ins page, or *Plug-in instruments…* among the sounds. The first time, RiffForge looks where installers put them; *Look again* repeats that, and *Folders…* adds places of your own.
- **Their settings:** *Open its window* shows the plug-in's own window. Any of its parameters can also be put on one of 16 knobs in RiffForge, and those can be automated, moved by a MIDI controller and undone. What you change in the plug-in's window is saved with the project, but Undo does not reach it.
- **When one crashes** it does not take RiffForge or your song along: each runs in a program of its own, `riffforge-plugin`. *Start it again* brings it back as it was last saved.
- **Time:** a plug-in that sounds late is made up for, like RiffForge's own.
- **On another device** without the plug-in, the project opens and keeps its settings. An effect is passed by, and an instrument is silent. Freeze or bounce the track first to hear it there.

VST is a trademark of Steinberg Media Technologies GmbH.

## Synthesizer and sampler

- **Synthesizer:** a new instrument under *Synths*, edited on the plug-ins page. Two oscillators (sine, triangle, saw, square with pulse width), sub, noise, FM, up to seven unison voices, a filter of four types with drive and its own envelope, a volume envelope, two LFOs that can run in time with the song, mono and legato with glide. There are 30 patches, and you can save your own. The older synths sound as they did.
- **Wavetable and FM:** *Sound* on the synthesizer's page chooses how it makes its sound. *Wavetable* has ten tables of sixteen shapes, moved by a knob, an envelope or an LFO, and three warps. *FM* has four operators with an envelope each, in eight orders. Filter, envelopes, LFOs, unison and automation are the same for all.
- **Drum pads:** 12 or 16 pads in the Play pane. *Edit pads* (or a right click on a pad) shows what the chosen one plays: which drum it is, and its sound, which can be any piece of any kit or your own recording. Each has volume, pan, tune, length, attack and drive, and an equaliser with low, sweepable mid and high. It can be muted, reset, or given another pad's settings. All of it applies to the drum wherever it plays, in regions, patterns and exports too.
- **Sampler:** add any number of files at once. *Spread by pitch* puts each on the key it was recorded on, from its sound and its name; *One key each* suits drums and effects. Each sample has a key and velocity range, start and end, loop with a crossfade, reverse, level, pan and tuning. All of them go through the same filter, envelopes and LFOs as the synthesizer. *Grains* plays short pieces of a recording instead of all of it: held at one place, or faster or slower than it was, at any pitch.
- **Slice to keys** cuts a sample at its hits, a key for each piece from C2 up, at most 64.
- **Every knob of both** can be automated. The knobs of a single sample cannot.
- A sampler plays up to four samples for one key at a time, and up to 16 notes sound on a track.

## Wheels and recorded automation

- **Fretboard:** each string sounds one note, that of the highest finger on it, so a second finger hammers on and lifting it pulls off. *Pitch > Trill* trills between two fingers on a string, or a set number of frets above one, at 2 to 30 notes a second or in time with the song.
- **Techniques:** your favourites have a button each, and the rest are in the *Attack*, *Pitch*, *Slides* and *Strum* menus beside them. *Edit favourites* in any of these menus chooses which get a button. They are the same in every project, and in the editor.
- **Wheels:** pitch bend and mod wheel are beside the keyboard and the fretboard (*Wheels* turns them on when folded). Bend springs back; its range is set per track, from 1 to 24 semitones. A MIDI keyboard's bend, mod wheel, expression pedal and channel pressure do the same. Mod wheel and pressure add vibrato, expression is volume before the plug-ins. Drum kits ignore bend.
- **Recording:** moves are recorded into the region with the notes, and each take keeps its own. A pass with no notes adds its moves to the regions already there. External MIDI tracks also record and send other controllers.
- **Editing:** tap *Velocity* under the piano roll to choose another lane. Draw a curve, tap to add or remove a point, or drag one.
- **Automation modes,** per channel, in the mixer, the plug-ins page and *Auto* in the track list: *Off* ignores automation, *Read* follows it, *Touch* records while you hold a control and then goes back, *Latch* goes on recording until playback stops. One move is one step to undo. A control that follows automation moves by itself, and can't be moved by hand in *Read*.
- **Channel groups:** *Channel groups…* in the menu of a track or mixer strip links the volume, pan, mute and solo of several tracks and buses. Move one and the others go along by as much. With *Fader for the group (VCA)* the group gets a strip in the mixer that turns them all up or down while their own faders stay put.
- **Sends before the fader:** *Pre* beside a send, under *Sends* in the mixer. The track's volume and pan then make no difference to the bus, as for a headphone mix. Mute and solo still do.

## Fades, punch recording and stems

- **Fades:** select an audio region and drag the white handles in its top corners, or choose *Region > Fades and crossfade…* for exact lengths and shapes.
- **Crossfades:** in the same dialog, for a region with another right after it or over its end. Both are drawn out over each other, as far as their files go.
- **Punch recording:** turn it on beside Cycle, or in the project menu when folded, and drag across the Punch lane. Playback starts ahead of the range, and only the range is recorded, as a new take over what was there. With Cycle on, every pass is a take.
- **Stems:** *Export audio* can write every track to a file of its own, or the tracks and buses that make up the mix. All files start together and are equally long.

## Metronome, and keeping what you played

- **Metronome:** hold its button, or choose *Metronome…* in the project menu, for its level, one of four sounds, up to four clicks to a beat, whether the first beat stands out, silence unless you record, and a count-in of 1, 2 or 4 bars. This is the same in every project.
- **Keep what was just played:** the button beside Record (above the keys when folded, Shift+R on a computer) puts what you last played on an instrument on its track, though you were not recording. Played along with the song, it is where you heard it, and each of the last eight passes of the cycle becomes a take. With the song stopped, it starts at the playhead's bar and goes back to the last rest of five seconds; it is taken at the song's tempo, which is not worked out from your playing. In Live Loops it goes into a new cell. Audio inputs are not kept.

## Versions

*Versions…* in the project menu lists what the project was like before. *Save this version…* keeps it under a name. One is also kept every ten minutes while you work: the last 20 of those stay, and before that one a day for 30 days. Going back keeps what you have now as a version first; an old one can also be opened as a project of its own. When a project from another device replaces yours, yours becomes a version. Versions stay on the device, and are deleted with the project. They are no backup against losing the device.

## Build

Needs JDK 17+, Android SDK platform 37.2, NDK 29.0.14206865 and CMake 3.31.6. Android Studio offers to install any that are missing.

```
./gradlew :app:installDebug
```

Engine tests run on a desktop, with no device. They cover tuning, timing, looping, effects, Flex and thread safety, and run plain, with ASan/UBSan and with TSan (use GCC, or a Clang with sanitizer runtimes).

```
./gradlew :app:testDebugUnitTest   # model, MIDI, storage and screens; pictures go to app/build/screens
cmake -S app/src/main/cpp/tests -B build-host && cmake --build build-host && ctest --test-dir build-host --output-on-failure
```

## Windows, macOS and Linux

The desktop app is the same app: same screens, sounds and project format, and the same engine playing through WASAPI, Core Audio, or PulseAudio, JACK or ALSA. Its projects are in `%APPDATA%\RiffForge`, `~/Library/Application Support/RiffForge` or `~/.local/share/riffforge`.

What a computer adds: a right click for whatever holding a finger does, the wheel to scroll (sideways with Shift, zoom with Ctrl or ⌘, track height with Alt), boxes drawn with the mouse to select regions, Logic's keys for the common commands, a piano along the bottom of the window that the letters play (Ctrl+K or ⌘K), and a choice of audio devices and buffer size. Help > Keyboard Shortcuts lists every command and lets you change its keys.

The packages are not signed, so Windows and macOS warn about them. On Windows choose *More info*, then *Run anyway*. On macOS try to open it once, then allow it in System Settings, Privacy & Security. It needs a Mac with Apple silicon and macOS 12 or later, or a 64-bit Windows 10 or Linux.

The `Desktop` workflow tests and packages it on each system. To build it yourself you need JDK 21, CMake, Ninja and a compiler (on Windows, MinGW-w64):

```
./gradlew :desktop:test :desktop:run        # test it, start it
./gradlew :desktop:packageMsi               # or packageDmg, packageDeb; each on its own system
```

The module `desktop` compiles the sources of `app` as they are, apart from `com/riffforge/android`. That folder and `desktop/src/main/kotlin` each implement what the app needs of its system, under the same names, so nothing else may use Android's own classes. `desktop/cpp` has the counterpart of the Oboe stream, on miniaudio.

`desktop/cpp/guest` is `riffforge-plugin`, the program that runs one plug-in from another maker. Commands go to it line by line on its standard input (`audio/Guests.kt`), and sound through shared memory (`Wire.h`, `GuestClient.cpp`): the engine writes a block, rings, and waits for the answer, at most 10 ms while playing. `guest/tests/TestPlugin.cpp` is a plug-in for the tests, in CLAP and VST3.

## Layout

```
app/src/main/
├── cpp/
│   ├── core/                 Portable engine: no Android or Oboe includes
│   │   ├── Types.h           Events, instruments, techniques
│   │   ├── SpscQueue.h       Wait-free ring buffer
│   │   ├── Transport.h       Drift-free musical clock
│   │   ├── Dsp.h             Filters, saturation, oversampling
│   │   ├── Voice.*           Plays recordings with bends, slides and mutes; simple synths; synthesised fallbacks
│   │   ├── Synth.*           The synthesizer's and sampler's voice, and the ranges of its settings
│   │   ├── Instruments.*     Decodes the bundled recordings, picks layer and take
│   │   ├── Fx.*              The plug-ins and their parameter ranges
│   │   ├── Guest.h           What the engine needs of a plug-in from another maker
│   │   ├── Pitch.h           Hearing and moving pitch as it plays, and loudness
│   │   ├── Spectrum.h        What the equaliser draws behind its curve
│   │   ├── Neural.*          Loads .nam captures and .wav impulse responses
│   │   ├── Sample.*          WAV reading and writing
│   │   ├── Arrangement.*     Everything the sequencer plays, as one immutable object
│   │   ├── Flex.*            Time-stretching, retuning, pitch and hit detection
│   │   ├── Recorder.*        Input to disk through a ring buffer and a writer thread
│   │   ├── Offline.*         Export, using a second engine
│   │   └── EngineCore.*      Sequencer, cycle, automation, buses, metering
│   ├── audio/AudioEngine.*   Oboe stream, latency tuning, route-change recovery
│   ├── jni/jni_bridge.cpp
│   ├── third_party/          NAM core, Eigen, JSON, dr_flac, Signalsmith Stretch (versions and licences in its README)
│   └── tests/
└── java/com/riffforge/
    ├── audio/                NativeEngine (JNI), EngineLink and AudioController (project to engine sync), MIDI keyboards, clock (ClockFollower), external MIDI (MidiPlayer times it, MidiOutputs connects)
    ├── model/                Project, editing and tab operations, playing techniques, tempo and bar maps, MIDI import and export, Logic Pro import, effects and presets, demo song
    ├── share/                Sending projects to devices on the same network
    ├── storage/              Projects, audio library, capture library
    └── ui/                   ArrangeView, SongLane, AutomationView, PianoRoll, TakeEditor, FlexEditor, LoopGrid, SoundBrowser, TabEditor, PlaySurfaces, MixerView, PluginView, PatchPanel, SamplerZones, ControlBar
```

## New tracks

New projects are empty and open the New Track dialog: choose MIDI, Pattern, Session Player or Audio, then what plays or records it, then the instrument, and its tuning if it has one. A new track has no plug-ins, so an electric guitar sounds direct until it gets an amp on the Plug-ins page. *New from > Demo song* in Projects opens a finished song.

## Take folders

Recording audio round the cycle, or over a region, makes a take folder: a region that holds each pass whole, and a comp that says which is heard when. Swipe across a take in the editor to use that part, drag a join to move it, or tap a name for the whole take.

- One audio recording runs on through every pass, and takes are stretches of that file. They play as separate clips with a 4 ms fade at each join.
- MIDI recorded over a region is added to it, and so is every pass of the cycle: record the kick and snare, then the hi-hat on top. Turn on "Record MIDI as takes" in the project menu to make takes of MIDI too.
- A track's regions are silent while it is being recorded over.
- Editing the notes of a comp edits the takes they came from.
- "Flatten" replaces a folder with its comp. "Unpack" puts each take on a muted track of its own.

A folder keeps one comp. The logic is in `model/Takes.kt`.

## Live Loops

The grid button beside + swaps the Tracks area for a grid with a row for each track and a column for each scene.

- Tap an empty cell to make a MIDI, pattern or session player cell, add an audio file, or copy the selected region there. "Copy to Live Loops" in the Region menu, under *Repeat, join and cycle*, does the last from the Tracks area.
- Tap a cell to launch it, and again to stop it. It starts on the next line of the start setting (1 bar unless changed). Tapping something that is still waiting takes it back.
- Launching a scene launches its whole column. Tracks without a cell there fall silent.
- A track that has played a cell leaves its regions out until playback stops, or until you tap the yellow arrow beside it.
- "Record performance" writes what you launch into the Tracks area, in place of what those tracks had there. Undo takes it back in one step. Launch during the count-in to start on the first bar.
- With a MIDI cell selected, the ordinary Record button records into it, round and round.
- **Record here,** in the menu of an empty cell, records 1, 2, 4 or 8 bars into it while the other cells play on. On an audio track you can also record until you tap the cell. It starts with the next bar, and the moment it is full it plays round and round. *Record over it* in the menu of an audio cell does it again.
- **What plays next…** in a cell's menu lets another follow by itself after a number of times round: the next, the one before, the first, the last, any at random, nothing or the song, with a chance and an alternative. Neighbouring cells make a chain up to the first empty place.
- ⋮ on a cell sets its length and whether it loops, and opens it in the editor.

The cycle is ignored while cells play. Session players in cells follow the chords of the first bars of the song. Audio cells follow the tempo only with Flex on; launched at another tempo than the start of the song, a stretched cell needs a moment to be worked out.

The engine knows nothing of cells. `model/Grid.kt` writes them out as regions ahead of the playhead, so they start on the exact frame, and recording a performance keeps those regions.

## Flex Time and Flex Pitch

Select an audio region, open the editor and choose a Flex mode. From then on the region follows the tempo. Tap the wave to pin a moment (it takes hold of the hit under your finger), then drag the marker; what lies between markers stretches. Quantize puts every hit on the grid, or part of the way there.

| Mode | For | How |
|---|---|---|
| Slicing | Drums | Cuts at each hit and moves the slices, which keep their speed. Slowed down a lot, there are gaps. |
| Monophonic | Voice, bass | Repeats or skips single periods of the wave (TD-PSOLA) |
| Polyphonic | Chords, mixes | Phase vocoder, by [Signalsmith Stretch](https://github.com/Signalsmith-Audio/signalsmith-stretch). Softens hits when stretched far |
| Speed | Effects | Resampling: pitch changes with speed |
| Flex Pitch | Voice, single notes | As Monophonic, with a pitch for each note |

Flex Pitch finds the notes that were sung or played. Each has a pitch, fine pitch, vibrato, drift, gain and formant shift. Tune moves them all to a key, and "Create MIDI track from notes" copies them to an instrument. It cannot separate chords.

*Level* draws the level over the recording, from silence to +12 dB, with or without Flex: tap to add a point, drag it, tap it again to remove it. The line belongs to the recording, so it goes along when the region is cut, moved or stretched, and comes before the plug-ins, unlike volume automation.

The file is never changed. `AudioClip.flex` maps seconds of the file to beats, `AudioClip.plan` turns that into seconds, and `core/Flex.cpp` works the audio out in the background; playback treats the result like any other sample. Until it is ready, the previous version is heard. A region where nothing has moved plays the file itself. Takes in a folder keep their Flex edits, but flatten or unpack the folder to change them.

## Track stacks

A stack groups tracks under one row that can be closed. *New folder…* is in the project menu, and in the menu of every track along with *New summing stack…*. The stack's own menu adds a new track to it or changes which tracks it has. A stack always has at least one track, and cannot hold another stack. The logic is in `model/Stacks.kt`.

- **Folder stack:** one fader, mute and solo. Nothing changes in the engine: `Project.mixed` works them into the tracks' own settings before they are sent.
- **Summing stack:** the tracks play into a bus that belongs to the stack, with its own plug-ins and automation. There are sixteen buses in all.

A stack can be changed from one kind to the other. Removing a stack (*Remove folder, keep tracks*) keeps the tracks at the level they were heard at.

## Controllers and clock

- **MIDI learn,** in the project menu: touch a fader, knob, mute, cell, scene or transport button on the screen, then move or press something on your controller. *All* lists what is assigned, with the range of each knob, *Invert*, and the kinds of endless knob. Transport buttons are assigned for every project, the rest in the project.
- **Pick up** makes a knob wait until it reaches what is set, so that nothing jumps. A knob on a channel in *Touch* or *Latch* records automation, and counts as let go after half a second at rest.
- **MIDI clock…** sends the clock, start, stop and song position to the devices you choose, or follows the clock of another device. The song then starts and stops with it, takes on its tempo and is kept in line by going slightly faster or slower. A start is caught up with in the first beats, by the time the sound takes to come out.

## External MIDI

An external MIDI track plays a synth, interface port or other app on one MIDI channel. It has no sound in RiffForge, so audio export leaves it out.

`EngineCore::clock` says which beat each output frame holds, and `AAudioStream_getTimestamp` says when that frame is heard. `MidiPlayer` uses both to send notes about 50 ms ahead, each stamped with its exact time, so it stays in time through tempo changes and cycles. Stopping flushes what is still waiting and releases every sounding note.

## Chords and patterns

The Chords page makes a progression and has the selected instrument play it. *Play* at the top repeats it until stopped, and whatever is changed meanwhile is heard at once:

1. **Choose chords.** Pads show the chords of a key in ten scales, as triads, 7ths or 9ths, what often comes next, and colours from outside the scale. Tap to hear, + to add. *Any chord* has 30 types on any root and bass note, and *Make your own* builds one from up to eight notes.
2. **Your progression.** Set how long each chord lasts, move, change or repeat it, or load one of 23 progressions. Save your own to use in any key.
3. **Choose a pattern.** There are 46: held chords, strums, arpeggios, rhythms, bass lines and phrases. *Edit the steps* opens any of them, with a row for each note of the chord, the whole chord and the bass, and *Save as your own* keeps it for every project. Voicing, octave, strum, swing and strength are set beside it. Guitars get shapes that a hand can hold, in the track's own tuning.
4. **Put in song.** This writes the chord track and gives the selected track a chord region. For another instrument, select it and do the same. Any pitched instrument can have one, External MIDI too; drum kits have beats instead.

A chord region follows the chord track, so changing a chord changes every part. Each region has its own copy of its pattern, edited in the Editor. The rules are in `model/Motion.kt`, and scales and suggestions in `model/Chords.kt`. Suggestions follow common root movement; nothing is generated by AI.

## Beats and fills

With a drum track selected, the Chords page becomes the Beats page. It has the same *Put in song* and *Play* at the top:

1. **Choose a beat.** There are 118, in twelve styles and twelve time signatures: 2/4, 3/4, 4/4, 5/4, 6/4, 5/8, 6/8, 7/8, 9/8, 11/8, 12/8 and 13/8. Any other meter gets a plain one. Tap to hear. Time can move to another cymbal, the feel can be half or double time, and strength and human feel are set for all of it.
2. **Choose a fill.** There are 53, from one beat to a whole bar, and only those that fit the time signature are offered. Choose how often they come, and whether a crash follows.
3. **Where it goes.** The part goes at the playhead, bar 1 or the end. A beat in another time signature changes the song's there, and back after it if there is more to come. A fill can also go in on its own.

*Edit the steps* changes any beat or fill, and *Save as your own* keeps it for every project. In the song each is a pattern region. Acoustic kits play the snare for a clap and the ride bell for a cowbell. The beats are written as text in `model/Grooves.kt`.

## Loop library

*Project menu → Loop library…* (`O` on a computer) has about 115 melodic loops in 24 sets, and every beat for drums. Tap one to hear it with the song, or alone while there is none, and + to put it at the playhead, on a track of its own or on the selected one. Loops whose names begin alike were written to go together. *From the loop library…* on an empty Live Loops cell puts one there.

- **Tempo and key:** a loop takes on both, and moves along when you change the key of the song. *Follow the key of the song* in the menu of its region ends that. Notes go to the nearest way there in the new scale; audio is transposed as a whole and keeps its scale, so a major loop stays major.
- **Your own:** *Save to loop library…* in the menu of a region keeps it with the sound and plug-ins of its track, for every project. *Add audio…* makes a loop of a recording and reads tempo and key from its name where they are given.
- **Transpose** in the menu of a region now works on audio too, up to two octaves either way.

The loops are written as text in `model/LoopBook.kt`, for the instruments that come with the app; none is a recording.

## Session players and patterns

A region can hold a `Session` (what a player is asked for), a `StepPattern` or a `Motion` (a chord pattern) instead of hand-written notes. `Project.refreshed` turns them into ordinary notes after each edit, so the engine, tab, MIDI export and audio export treat them like any others.

- The drummer, bass player and keyboard player share eight styles. The same settings always give the same notes; "New take" gives others. Bass and keys follow the chord track, and any player can follow another track's rhythm.
- Patterns have up to 128 steps with velocity, length, repeat and chance, and repeat to fill their region.
- Editing the notes by hand, in tab or by recording over them, makes the region a plain MIDI region.

The rhythms are in `model/Session.kt`, written as text.

## Tips

Rest the mouse on a control for half a second to see what it does and its shortcut, or hold a finger on it: it is not pressed. What already opens options when held, such as a track, has its tip for the mouse only.

## Tunings

Besides the presets, guitars and basses can have 3 to 10 strings at any pitch from E0 to C6. A track's tuning and number of strings can be changed at any time: hold or right-click the track and choose *Tuning and strings…*, or use the tuning button on the Tab page, or the menu with the track's name on the Play page. If it has notes you are asked whether to **transpose** them (same frets, so the part moves with the strings) or **keep** them (same sound, new frets), and told how many would no longer fit. Tunings you make are offered in every project, and each track keeps its own copy.

## Instruments

| Instrument | Recordings | Licence |
|---|---|---|
| Electric Guitar | [FreePats FSBS](https://github.com/freepats/electric-guitar-FSBS-direct), a Fender recorded direct, down to a real low C | CC0 |
| Bass Guitar | [Karoryfer Growlybass](https://github.com/sfzinstruments/karoryfer.growlybass) | CC0 |
| Drum Kit | [MuldjordKit](https://github.com/sfzinstruments/DrumGizmo.MuldjordKit) by Lars Muldjord, mixed from its microphones | CC BY 4.0 |
| Studio Kit | [DRSKit](https://github.com/sfzinstruments/DrumGizmo.DRSKit) by the DrumGizmo team and Jes Eiler, mixed from its microphones | CC BY 4.0 |
| Grand Piano | [Salamander](https://github.com/sfzinstruments/SalamanderGrandPiano) by Alexander Holm | CC BY 3.0 |
| Classical Guitar | [FreePats Spanish Classical Guitar](https://github.com/freepats/spanish-classical-guitar) | CC0 |
| Jazz Kit | [Virtuosity Drums](https://github.com/sfzinstruments/virtuosity_drums) | CC0 |
| Upright Bass, Upright Piano, Pipe Organ, Harp, Marimba, Glockenspiel, String Section, Pizzicato Strings, Solo Violin, Trumpet, Trombone, French Horn, Tuba, Flute, Clarinet, Oboe, Bassoon | [VSCO 2 Community Edition](https://github.com/sgossner/VSCO-2-CE) | CC0 |
| Soprano, Alto, Tenor and Baritone Saxophone | [MTG Solo Saxophones](https://github.com/sfzinstruments/MTG.SoloSax) by kinwie, from recordings by the Music Technology Group | CC BY 4.0 |
| Choir Aah, Choir Ooh | Layered by the build script from the takes of one singer in [XSXB-Band-Samples](https://github.com/sparklecatta-lang/XSXB-Band-Samples). No openly licensed recording of a real choir was found | CC0 |
| Acoustic Guitar, Solo Cello | Karoryfer [Shinyguitar](https://github.com/sfzinstruments/karoryfer.shinyguitar) and [Bigcat Cello](https://github.com/sfzinstruments/karoryfer-bigcat.cello) | CC0 |
| Ukulele, Accordion, Handpan | FreePats [Ukulele](https://github.com/freepats/ukulele1), [Button Accordion](https://github.com/freepats/button-accordion-HN) and [Hang](https://github.com/freepats/hang-D-minor) | CC0 |
| Recorder, Harmonica, Harpsichord, Dan Tranh, Kalimba | [Versilian Community Sample Library](https://github.com/sgossner/VCSL) | CC0 |
| Banjo, Erhu | [Ganjo](https://github.com/sfzinstruments/ganjo), [AliExpress Erhu](https://github.com/sfzinstruments/aliexpress-erhu) | CC0 |
| Steel Drum | [jSteelDrum](https://github.com/sfzinstruments/jlearman.SteelDrum) by Jeffrey Learman | Unlicense |
| Drum Machine | Made by `tools/build_instruments.py`, not recorded | MIT |
| Electric Piano | [jRhodes3](https://github.com/sfzinstruments/jlearman.jRhodes3c) by Jeffrey Learman | CC BY 4.0 |

Held instruments (strings, winds, brass, organ, accordion, voices) loop a stretch of the recording found by the build script, so notes last as long as they are held. They have one way of playing each: no legato, tremolo or mutes. `model/Sounds.kt` lists the sounds in the browser, each an instrument and a plug-in chain.

Muted strings come from Karoryfer Emilyguitar and pick scrapes from Growlybass. Palm mutes, harmonics and pinch harmonics are made from open notes, because no openly licensed set of them was found.

Notes choose between velocity layers, and between takes so repeats never sound alike. `tools/build_instruments.py` builds the packs in `assets/instruments`; its header lists what it needs. The amp's cabinet curve was fitted to the same guitar takes as reamped by FreePats.

## How edits reach the audio thread

`Project` is immutable. Each edit makes a new one; undo keeps the old. `AudioController.sync` compares the two and sends only what changed. Notes, clips, samples, tempos and automation go over as a complete new arrangement, swapped in with one atomic exchange. The audio thread hands the old one back through a queue so that it is freed elsewhere.

Export runs the same `EngineLink` against a second engine, so a mix is saved by the code that plays it.

## Recording

- **Several inputs at once:** *R* on an audio track arms it. *Record* takes every armed track, or the selected one if none is armed. A selected instrument is recorded together with the armed tracks. Each track has its own input, or a pair of them in stereo, chosen on its *Editor* page, and can be listened to by itself.
- On Android a USB interface is opened with the inputs it reports, up to 32. The microphones of the device are opened as one unless a second is asked for.

Takes are recorded dry, so plug-ins can change afterwards. A clip starts late by the output latency plus the input latency that Android reports, plus what plug-ins hold the song back, which lines it up with what the player heard. If a device reports these wrongly, takes will sit early or late.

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
2. Append the same type and parameter order to `EffectType` in `model/Effects.kt`. Never reorder: saved projects and the engine rely on it. A parameter added to an existing effect goes last, with a default that changes nothing.
3. A chain holds at most eight plug-ins, because it packs into 64 bits.

## Licence

[MIT](LICENSE). Bundled third-party code in `app/src/main/cpp/third_party` keeps its own licences: NAM core and JSON for Modern C++ are MIT, and Eigen is mainly MPL-2.0. So does that in `desktop/cpp/third_party`: the CLAP and VST3 interfaces are MIT.
