#!/bin/bash
# Builds what runs Windows plug-ins (64-bit, for Intel) on an ARM Android device: Wine, with FEX as its emulator of the
# processor, RiffForge's plug-in host for Windows, and the programs that test them. For Linux on Intel.
#   ANDROID_NDK_HOME=... fex/build.sh <empty folder to work in>
# It leaves <folder>/tree, which goes to <app's data>/wine, <folder>/x64 and <folder>/bench.
# Needs: autoconf bison flex gettext cmake ninja g++ g++-mingw-w64-x86-64-posix
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); repo=$(dirname "$here")
W=$(mkdir -p "$1" && cd "$1" && pwd); shift
jobs=$(nproc)
wine=11.23; fex=FEX-2612.1; mingw=20261215

get() { [ -f "$W/$1" ] || curl -fsSL --retry 3 "$2" -o "$W/$1"; echo "$3  $W/$1" | sha256sum -c --quiet; }
step() { echo "== $1"; }

fetch() {
  step fetch
  get wine.tar.gz https://codeload.github.com/wine-mirror/wine/tar.gz/refs/tags/wine-$wine 8e44c3759cf8eaf123f18b447c42afa198ffa674033408717f65f54e2ad177a6
  get mingw.tar.xz https://github.com/mstorsjo/llvm-mingw/releases/download/$mingw/llvm-mingw-$mingw-ucrt-ubuntu-22.04-x86_64.tar.xz 7f4e94c4c3a22644d55d161c15c3c0cb4aae2373a83af87e460bb8c0af7058be
  [ -d "$W/mingw" ] || { mkdir "$W/mingw.part"; tar xJf "$W/mingw.tar.xz" -C "$W/mingw.part" --strip-components=1; mv "$W/mingw.part" "$W/mingw"; }
  [ -d "$W/wine" ] || { mkdir "$W/wine.part"; tar xzf "$W/wine.tar.gz" -C "$W/wine.part" --strip-components=1; patch -d "$W/wine.part" -p1 < "$here/wine.patch"; mv "$W/wine.part" "$W/wine"; }
  [ -d "$W/FEX" ] || { git clone -q --depth 1 --branch $fex --recurse-submodules --shallow-submodules -j8 https://github.com/FEX-Emu/FEX "$W/FEX.part"; mv "$W/FEX.part" "$W/FEX"; }
}
paths() { export PATH="$W/mingw/bin:$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"; }

tools() {  # Wine builds with tools of its own, which run here
  step tools; mkdir -p "$W/b-tools"; cd "$W/b-tools"
  [ -f Makefile ] || ../wine/configure --enable-win64 --without-x --without-freetype --disable-tests > configure.log 2>&1
  make -j$jobs __tooldeps__ nls/all > make.log 2>&1
}
emulator() {
  step emulator; paths; cd "$W/FEX"
  cmake -S . -B "$W/b-fex" -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE=Data/CMake/toolchain_mingw.cmake -DMINGW_TRIPLE=arm64ec-w64-mingw32 -DENABLE_LTO=False -DBUILD_TESTING=False -DENABLE_JEMALLOC_GLIBC_ALLOC=False > "$W/fex.log" 2>&1
  ninja -C "$W/b-fex" arm64ecfex >> "$W/fex.log" 2>&1
}
windows() {
  step wine; paths; mkdir -p "$W/b-wine"; cd "$W/b-wine"
  # Its own Android build would want Gradle, for a screen that this does without.
  [ -f Makefile ] || GRADLE=/bin/true CC=aarch64-linux-android29-clang AR=llvm-ar RANLIB=llvm-ranlib STRIP=llvm-strip CFLAGS=-O2 CROSSCFLAGS=-O2 ../wine/configure --host=aarch64-linux-android \
    --with-wine-tools="$W/b-tools" --enable-archs=arm64ec,aarch64 --disable-tests --disable-wineandroid.drv --prefix=/wine --exec-prefix=/wine \
    --without-x --without-freetype --without-opengl --without-vulkan --without-gnutls --without-gstreamer --without-unwind --without-ffmpeg --without-cups --without-dbus > configure.log 2>&1
  local all=(loader/wine server/wineserver loader/wine.inf nls/all)
  for d in $(parts); do all+=("$d/all"); done
  make -j$jobs "${all[@]}" > make.log 2>&1 || { grep -n 'error:\|\*\*\*' make.log | head -20; return 1; }
}
parts() {
  sed '/^#/d' "$here/parts.txt" | xargs printf 'dlls/%s\n'
  printf 'programs/%s\n' wineboot services winedevice explorer rundll32 svchost conhost cmd start plugplay rpcss reg regsvr32 control
}
own() {  # RiffForge's host, and plug-ins to test with
  step own; paths; cd "$repo"; mkdir -p "$W/x64"
  local cxx="x86_64-w64-mingw32-g++-posix -std=c++20 -fvisibility=hidden -isystem desktop/cpp/third_party -static -s"
  $cxx -O2 -mwindows desktop/cpp/guest/{main,Wire,Clap,Vst3,DeskWin}.cpp -o "$W/x64/riffforge-plugin.exe" -lole32 -lavrt -luser32 -lshell32 &
  $cxx -O2 -shared desktop/cpp/guest/tests/TestPlugin.cpp -o "$W/x64/riffforge-test.clap" &
  $cxx -O3 -ffast-math -msse4.2 -shared fex/plugins/Load.cpp -o "$W/x64/riffforge-load.clap" &
  $cxx -O3 -msse4.2 -shared fex/plugins/Load.cpp -o "$W/x64/riffforge-load-plain.clap" &  # without the old instructions that fast maths brings
  aarch64-linux-android29-clang++ -std=c++20 -O2 -static-libstdc++ fex/bench.cpp desktop/cpp/GuestClient.cpp desktop/cpp/guest/Wire.cpp -o "$W/bench" &
  aarch64-linux-android29-clang -O2 fex/jail.c -o "$W/jail" &
  x86_64-w64-mingw32-gcc -O2 -s fex/hello.c -o "$W/x64/hello.exe" &
  local p; for p in $(jobs -p); do wait "$p"; done
  cp "$W/x64/riffforge-test.clap" "$W/x64/riffforge-test.vst3"
}
collect() {
  step collect; paths; local T="$W/tree"; rm -rf "$T"; mkdir -p "$T"/bin "$T"/lib/wine/aarch64-{unix,windows} "$T"/share/wine/{nls,fonts}; cd "$W/b-wine"
  local f
for f in $(parts); do for f in "$f"/aarch64-windows/*.{dll,exe,drv,sys,ocx}; do [ -f "$f" ] && aarch64-w64-mingw32-strip -o "$T/lib/wine/aarch64-windows/$(basename "$f")" "$f"; done; done
  for f in $(parts); do for f in "$f"/*.so; do [ -f "$f" ] && llvm-strip -o "$T/lib/wine/aarch64-unix/$(basename "$f")" "$f"; done; done
  llvm-strip -o "$T/bin/wine" loader/wine; llvm-strip -o "$T/bin/wineserver" server/wineserver
  cp loader/wine.inf "$T/share/wine/"; cp "$W"/wine/nls/*.nls "$T/share/wine/nls/"
  # Wine looks for the emulator under the name it has on Windows.
  aarch64-w64-mingw32-strip -o "$T/lib/wine/aarch64-windows/xtajit64.dll" "$W/b-fex/Bin/libarm64ecfex.dll"
}
if [ $# = 0 ]; then fetch; own; tools; emulator; windows; collect; else for s; do $s; done; fi
