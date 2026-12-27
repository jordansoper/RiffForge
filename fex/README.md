# Windows plug-ins on Android

**RiffForge-fex** is a second app, installed beside RiffForge, that tries one thing: whether 64-bit Windows plug-ins (VST3 and CLAP, for Intel processors) keep up on an ARM tablet. RiffForge itself has none of this.

## How it works
- **Wine** 11.23 gives plug-ins the parts of Windows that they call. It is built for Android's own C library, as ARM code (`arm64ec`).
- **FEX** 2612.1 is Wine's emulator of the processor (`xtajit64.dll`). Only the plug-in's own code is emulated.
- **`riffforge-plugin.exe`** is the same host for plug-ins as in RiffForge for Windows. Each plug-in has a process of its own, so one that crashes does not take the app with it.
- Sound goes both ways through a file that the app and the host have both mapped, with a named pipe as a bell (`desktop/cpp/guest/Wire.cpp`).
- Android runs programs only from the folder of the app's libraries. Wine's two, `libwine.so` and `libwineserver.so`, are there. The rest is unpacked once from the app's assets (`Wine.kt`) and is only mapped, which Android allows.

`wine.patch` holds the changes to Wine: it finds its parts in those places, does not map private files as writable code, and does without what Android leaves out.

## What does not work
- The windows of plug-ins that draw with Direct2D, Direct3D or OpenGL, which are most of the newer ones (Surge XT, Dexed): there is no OpenGL yet, and the plug-in's host ends when such a window is opened.
- 32-bit plug-ins (their installers work), VST2, and most plug-ins that need to be activated.

## Windows
`driver/` is Wine's display driver for RiffForge. It puts each window into a file that the app shares and shows over its own screen (`WineScreen.kt`, `screen_jni.cpp`). `riffforge-screen.exe` (`screen.cpp`) does in Windows what the player does there.

## Build
On Linux for Intel, with the Android NDK (29) and what `build.sh` lists at its top:
```
ANDROID_NDK_HOME=... fex/build.sh work fetch own tools emulator fonts windows collect
sudo fex/android.sh root         # Android's own C library, out of Google's system image
sudo fex/test.sh work root       # on ARM; elsewhere see its top
sudo fex/pack.sh work root/data/data/com.riffforge.fex/files/prefix out
./gradlew :app:assembleRelease -Priffforge.fex=$PWD/out
```
`.github/workflows/fex.yml` does all but the last two, and tests on a real ARM processor with the system calls of an Android app only.

## Licences
Wine is under the LGPL 2.1 or later: its source is at the version and address in `build.sh`, and the changes are in `wine.patch`. FEX is under the MIT licence. Project menu › Settings shows these with the rest.
