# VST phone test

Finds out whether a phone can run one real Windows VST3 through Wine and FEX fast enough for live audio. It covers steps 1 and 2 of the test in [docs/FEX_VST_RESEARCH.md](../../docs/FEX_VST_RESEARCH.md), imitates step 3 with a timer, and does the knobs of step 4. It is a throwaway test and no part of the app.

The plug-in is [Dragonfly Hall Reverb](https://github.com/michaelwillis/dragonfly-reverb) 3.2.10, free under the GPL-3. Wine and FEX come from [Winlator-Ludashi](https://github.com/StevenMXZ/Winlator-Ludashi), a separate app that is not from us.

## On the phone

Needs a 64-bit ARM phone. The menu names come from the app's source, and may differ in your version.

1. Install an APK from Winlator-Ludashi's [releases](https://github.com/StevenMXZ/Winlator-Ludashi/releases) and open it. It asks for access to all files, and downloads about 110 MB for Proton.
2. Unzip `RiffForgeVstTest.zip` in the phone's **Download** folder.
3. In *Containers*, make a container with an **arm64ec** Proton and FEXCore, which are the defaults. Run it.
4. In its file manager open drive **D:**, which is the Download folder, then `RiffForgeVstTest`, then `RiffForgeVstTest.exe`.
5. Tap **Quick test**. Keep the app in front and the screen on. If it passes, run **Full test** with the charger unplugged, as heat and power saving matter.
6. Send back `results-….txt` from the same folder.

Check that the line *Emulator* says **FEX**. If it says *NOT FEX*, the result says nothing about FEX.

## Reading the result

| Check | Passes if |
|---|---|
| 1. The sound | It differs from a PC's by less than −80 dB |
| 2. Speed | 99.9% of blocks take less than half their time, flat out and in real time |
| 3. Real time | No block of 128 or 256 frames is missed after two seconds of warming up |
| 4. Knobs | At most 1 block in 1000 is missed while knobs jump 20 times a second |

*Work* is the time spent in the plug-in. *Woken late* is how long the system took to start the thread. If blocks are missed but none "by work alone", look at the scheduling and not at FEX's speed: RiffForge would be woken by Android's own audio callback.

- The window vanishes: the last line of the results file says where it crashed.
- **1 fails:** stop, or try another FEX version in the container's settings.
- **1 passes, 2 to 4 fail:** only freeze and bounce are realistic.
- **All pass:** go on to a real Oboe callback, which this does not test.

## What it does not tell

- This reverb is light: about 2% of one core of a cloud PC. A pass does not mean that an amp simulator or a large synth would run.
- There is no sound from the speaker, no plug-in window, no MIDI and no copy protection.
- The test program is x86-64 as well, so FEX runs it too. That adds next to nothing to the times, which are taken around the plug-in's own work.

To try another stereo VST3 effect, replace what is in `plugin`. Its sound is then not compared, unless you run `RiffForgeVstTest.exe --reference` on a PC and copy `reference.f32` over.

## Building

`./build.sh` on Ubuntu, with `git make zip g++-mingw-w64-x86-64 wine64`. It fetches fixed versions of the VST 3 SDK (MIT) and the plug-in, builds both, and runs the test once under Wine on the PC to make the reference. The kit is `build/RiffForgeVstTest.zip`.

`--seconds FLATOUT PACED KNOBS` runs it without a window for as long as you say.
