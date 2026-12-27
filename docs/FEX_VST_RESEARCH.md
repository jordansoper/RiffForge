# Can FEX run Windows VSTs inside RiffForge on Android?

Research of 27 December 2026. Read from source: [FEX `7a1cbc1`](https://github.com/FEX-Emu/FEX/tree/7a1cbc1) (current release FEX-2612.1), [vstbridge `498dc60`](https://github.com/rations/vstbridge/tree/498dc60), [GameNative `bc02ebd`](https://github.com/utkarshdalal/GameNative/tree/bc02ebd), [vst-bridge-android `2397de5`](https://github.com/wowmancode/vst-bridge-android/tree/2397de5). Nothing was run on a phone.

## Verdict

**Technically plausible, but unproven, and FEX is only one part of it.** FEX translates x86 instructions. It does not load DLLs, provide Windows, host VSTs or draw their windows. The full stack is:

> RiffForge → IPC → our own VST host (ARM64EC) → Wine (ARM64) → FEX → the plug-in

Each half has been shown to work separately:

| Half | Evidence |
|---|---|
| Wine + FEX on Android, target API 36 | GameNative's `modern` build |
| Windows VSTs through Wine + FEX, on ARM64 Linux | vstbridge on a Raspberry Pi 5 |
| **Both together, with live audio on Android** | **Nobody found doing it** |

**Recommendation:** run a small, disposable test on a phone before committing. If it passes, build it as a separate, optional companion app and offer *Freeze through a VST* before live use. For plug-ins that suit phones, look at AAP first (see *Alternatives*).

## What works in our favour

**Only the plug-in is emulated.** With Wine's ARM64EC support, Wine and our host are native code. vstbridge: "`vstbridge-host.exe` is ARM64EC code, so it runs natively while the x86_64 plugin it loads runs under FEX in the same process." ([source](https://github.com/rations/vstbridge/blob/498dc60/aarch64/README.md))

**DSP code translates well.** From FEX's own [instruction-count tests](https://github.com/FEX-Emu/FEX/tree/7a1cbc1/unittests/InstructionCountCI):

| x86 | ARM instructions |
|---|---|
| `mulps`, `addps`, `divps`, `sqrtps` (4 floats) | 1 |
| `mulss`, `addss` (1 float) | 2, or 1 with the CPU feature AFP |
| `vmulps ymm` (8 floats, AVX) | 5 |
| `vfmadd231ps ymm` (8 floats, FMA) | 6 |
| `cvttss2si` (float to int) | 7, or 2 with FRINTTS |

The AVX rows are the slower path because FEX turns SVE off under Wine: "Force-disable SVE until wine/windows gain support for SVE context save/restore" (`Source/Windows/Common/CPUFeatures.cpp`). These are instruction counts, not speed.

**IPC is cheap enough.** vstbridge measured a 64-byte round trip on a Pi 5 at "about 123 µs" through Wine's sockets, "against 13.7 µs through the unixlib". A 128-frame block at 48 kHz lasts 2,667 µs.

**Android's rules can be met.** Android 10 stops apps from calling "`execve()` directly on files within the app's home directory" ([Android](https://developer.android.com/about/versions/10/behavior-changes-10)). Winlator forks avoid this by targeting API 28, which Play no longer accepts. GameNative's `modern` build targets 36 and starts programs through `/system/bin/linker64`, with a preloaded library that intercepts memory mapping. RiffForge targets 37 with minSdk 29; behaviour at 37 is untested.

## What works against us

1. **FEX does not support Android.** Its [FAQ](https://wiki.fex-emu.com/index.php/FAQ) says Android "is not a target and will never be a target" (†). It works because GameNative and Winlator forks maintain patched Wine and FEX builds. We would depend on those or keep our own.
2. **Real-time safety.** FEX compiles code the first time it runs, possibly on the audio thread. Its config describes multiblock compilation, which is on by default: "Can cause long JIT compilation times and stutter". Feeding silence through a new plug-in should warm it up, but new code paths (a preset, a knob) can still cause a dropout.
3. **No performance data.** I found no published CPU, latency or dropout figures for VSTs on FEX, on any device. I can't say how many plug-ins a phone would run.
4. **Copy protection.** iLok plug-ins "(PACE, such as Neural DSP's) set execute breakpoints on their own threads and fail with `c0000409` when they don't trap". vstbridge needed patches to both Wine and FEX. For a guitar app these are likely to be the plug-ins people want most.
5. **Plug-in windows.** They need an X server or similar inside the app, with desktop-sized controls on a touch screen. JUCE 8.0.0 to 8.0.12 editors are "black or only partly drawn under Wine" ([vstbridge 0.0.6](https://github.com/rations/vstbridge/releases/tag/v0.0.6)).
6. **16 KB page devices.** FEX is built around 4 KB pages, and vstbridge notes "FEX expects 4096". GameNative's [Wine releases](https://github.com/GameNative/proton-wine/releases) advertise 16 KB support, but I found no confirmation that FEX works there. Test it separately.
7. **Size.** vstbridge's Wine is "1 GB" installed after stripping, on Linux. For Android, Winlator-Ludashi's ARM64EC Proton is a 108 MB download (compressed).

## Google Play and licences

- **Play:** apps may not download executable code (dex, JAR, .so) from outside Play, with an exception for code in a virtual machine or interpreter ([policy](https://support.google.com/googleplay/android-developer/answer/9888379), †). Whether users importing `.vst3` files into an emulator qualifies is **unclear**. A [setup guide](https://heldgames.com/guides/gamenative-setup-guide) says GameNative is on Play with some features removed, including custom games from your own folders (†). That is a warning sign for importing plug-ins.
- **Compatible with our MIT licence:** FEX (MIT) and the [VST 3 SDK](https://steinbergmedia.github.io/vst3_dev_portal/pages/VST+3+Licensing/VST3+License) (MIT since 3.8, †).
- **Wine is LGPL:** we can ship it, with its source and notices.
- **GameNative, Winlator-Ludashi and vstbridge are GPL-3.** Learn from them, but copying their code into RiffForge would put the combined app under the GPL. A separate companion app keeps this contained.
- **VST2:** start with VST3 only. I didn't verify the current VST2 terms.
- **FEX's `AGENTS.md`:** "AI must not be used to generate code for contributions to this project." Fixes written with Claude can't go upstream.

This is not legal advice.

## FEX or Box64?

**FEX.** Paired with ARM64EC Wine, it emulates only the plug-in. The usual Box64 setup runs an x86-64 Wine, so our host and Wine's Windows code are emulated too. FEX is also what vstbridge has shown working with plug-ins. I found no trustworthy current benchmark between them.

[vst-bridge-android](https://github.com/wowmancode/vst-bridge-android) is the closest existing project, and uses Box64. It opens VST2 editors, but "Real-time audio/MIDI processing through the Windows VST is not implemented yet", and it targets API 28.

## How it would fit RiffForge

- **Keep it out of our process.** A plug-in crash must not stop the audio.
- **Never wait in `EngineCore::render`.** It "must not lock, allocate, log or do I/O". Send block *n* through shared memory and collect block *n−1*; if it is late, output silence or dry sound and count a miss.
- **Cost:** at least one block, so 2.7 ms at 128 frames or 5.3 ms at 256, plus the plug-in's own latency. The existing delay compensation (`core/Late.h`, 100 ms or more) can absorb this in playback. Live playing would feel it in full.
- **New work in the engine:** `FxRack` allows one effect of each type, with 16 float parameters. A VST needs several instances, its own parameter list and saved state.
- **Thread priority is a risk.** Android gives its own audio callback special scheduling. I expect Wine's audio thread won't get it, but have not verified this.
- **Freeze and bounce fit best.** Nothing there has a deadline, so stutter and latency stop mattering.

## Suggested test, before any product work

The kit for steps 1 and 2, with a first look at 3 and 4, is in [tools/vst-phone-test](../tools/vst-phone-test/README.md).

Use an existing Wine + FEX build on a real ARM64 phone, with a small VST3 host of our own. Limits are my suggestions.

| Step | Pass if |
|---|---|
| 1. Load a free, unprotected x64 VST3 without its window and process a file | Output matches the same plug-in on a PC, within rounding |
| 2. Time every block at 128 and 256 frames for 10 minutes | 99.9% finish in under half the block; note the worst |
| 3. Connect to an Oboe callback, one block behind | No missed blocks in 10 minutes after warm-up |
| 4. Change presets, move knobs, let the phone get hot | Few, brief misses |
| 5. Open its window and use it by touch | Usable |
| 6. Repeat from an app targeting API 37, and on a 16 KB device | Still works |

- **Fails 1:** stop.
- **Passes 1, fails 2 to 4:** offer freeze and bounce only.
- **Passes all:** build the companion app. Treat iLok as a later, separate decision.

## Alternatives

- **[AAP, Audio Plugins for Android](https://github.com/atsushieno/aap-core/)** (†): MIT-licensed, native plug-ins, with ports from JUCE and LV2. No emulation, so far less risk, but only plug-ins ported to it, not people's existing Windows ones. Our README says Android has "no settled plug-in format", which is still fair, but this is the nearest thing.
- **VST3 and CLAP on the desktop versions first**, as `ROADMAP.md` plans. The multi-instance, parameter and state work is needed either way, so it isn't wasted.
- **More built-in effects and NAM captures**, which already cover much of what guitarists want from amp plug-ins.

## Suggested order

1. Steps 1 and 2 of the test: cheap, and they settle the biggest unknown.
2. Desktop VST3/CLAP hosting, building the engine parts both need.
3. AAP hosting on Android.
4. The FEX companion app, only if the test passed.

---

† Read through search results, not the page itself, because this environment blocks the site or I did not open it. Check the wording before relying on it, above all Google's policy.
