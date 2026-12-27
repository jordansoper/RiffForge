#!/bin/bash
# Builds what runs Windows plug-ins (64-bit, for Intel) on an ARM Android device: Wine, with FEX as its emulator of the
# processor, RiffForge's plug-in host for Windows, and the programs that test them. For Linux on Intel.
#   ANDROID_NDK_HOME=... fex/build.sh <empty folder to work in>
# First fex/mesa.sh with the same folder. It leaves <folder>/tree, which goes to <app's data>/wine, <folder>/x64 and <folder>/bench.
# Needs: autoconf bison flex gettext cmake ninja g++ g++-mingw-w64-x86-64-posix gcc-mingw-w64-i686 python3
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
  get freetype.tar.gz https://codeload.github.com/freetype/freetype/tar.gz/refs/tags/VER-2-14-1 44bd69d1f0750603410cfd4f26f1c5523c5a3a087a2dfa8639b757dc7c6677be
  [ -d "$W/freetype" ] || { mkdir "$W/freetype.part"; tar xzf "$W/freetype.tar.gz" -C "$W/freetype.part" --strip-components=1; mv "$W/freetype.part" "$W/freetype"; }
  mkdir -p "$W/wine/dlls/wineriff.drv"; cp "$here"/driver/* "$W/wine/dlls/wineriff.drv/"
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
  # One for 64-bit programs, one for 32-bit ones. Not with clang's preserve_all: for Windows it loses registers, which crashed programs that use the old
  # floating point instructions (f2xm1, fyl2x, fsin).
  one() {
    cmake -S . -B "$W/$1" -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE=Data/CMake/toolchain_mingw.cmake -DMINGW_TRIPLE=$2 -DENABLE_LTO=False -DBUILD_TESTING=False -DENABLE_JEMALLOC_GLIBC_ALLOC=False -DHAS_CLANG_PRESERVE_ALL=FALSE > "$W/$1.log" 2>&1
    ninja -C "$W/$1" $3 >> "$W/$1.log" 2>&1
  }
  one b-fex arm64ec-w64-mingw32 arm64ecfex; one b-fex32 aarch64-w64-mingw32 wow64fex
}
fonts() {  # what Wine draws text with
  step fonts
  cmake -S "$W/freetype" -B "$W/b-freetype" -G Ninja -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=29 -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_SHARED_LIBS=ON -DFT_DISABLE_{ZLIB,BZIP2,PNG,HARFBUZZ,BROTLI}=ON -DCMAKE_INSTALL_PREFIX="$W/deps" > "$W/b-freetype.log" 2>&1
  ninja -C "$W/b-freetype" install >> "$W/b-freetype.log" 2>&1
}
windows() {
  step wine; paths; mkdir -p "$W/b-wine"; cd "$W/b-wine"
  # Its own Android build would want Gradle, for a screen that this does without.
  [ -f Makefile ] || GRADLE=/bin/true CC=aarch64-linux-android29-clang AR=llvm-ar RANLIB=llvm-ranlib STRIP=llvm-strip CFLAGS=-O2 CROSSCFLAGS=-O2 ac_cv_lib_soname_EGL=libEGL_mesa.so FREETYPE_CFLAGS="-I$W/deps/include/freetype2" FREETYPE_LIBS="-L$W/deps/lib -lfreetype" ../wine/configure --host=aarch64-linux-android \
    --with-wine-tools="$W/b-tools" --enable-archs=arm64ec,aarch64,i386 --disable-tests --disable-wineandroid.drv --prefix=/wine --exec-prefix=/wine \
    --without-x --without-vulkan --without-gnutls --without-gstreamer --without-unwind --without-ffmpeg --without-cups --without-dbus > configure.log 2>&1
  local all=(loader/wine server/wineserver loader/wine.inf nls/all)
  for d in $(parts); do all+=("$d/all"); done
  make -j$jobs "${all[@]}" > make.log 2>&1 || { grep -n 'error:\|\*\*\*' make.log | head -20; return 1; }
}
parts() {
  sed '/^#/d' "$here/parts.txt" | xargs printf 'dlls/%s\n'
  printf 'programs/%s\n' wineboot services winedevice explorer rundll32 svchost conhost cmd start msiexec net sc icacls cacls attrib find findstr xcopy taskkill tasklist timeout cscript wscript uninstaller dllhost powershell runas where plugplay rpcss reg regsvr32 control
}
own() {  # RiffForge's host, and plug-ins to test with
  step own; paths; cd "$repo"; mkdir -p "$W/x64"
  local cxx="x86_64-w64-mingw32-g++-posix -std=c++20 -fvisibility=hidden -isystem desktop/cpp/third_party -static -s"
  $cxx -O2 -mwindows desktop/cpp/guest/{main,Wire,Clap,Vst3,DeskWin}.cpp -o "$W/x64/riffforge-plugin.exe" -lole32 -lavrt -luser32 -lshell32 &
  $cxx -O2 -mwindows fex/screen.cpp -o "$W/x64/riffforge-screen.exe" &
  $cxx -O2 -shared desktop/cpp/guest/tests/TestPlugin.cpp -o "$W/x64/riffforge-test.clap" &
  $cxx -O3 -ffast-math -msse4.2 -shared fex/plugins/Load.cpp -o "$W/x64/riffforge-load-x87.clap" &
  $cxx -O3 -msse4.2 -shared fex/plugins/Load.cpp -o "$W/x64/riffforge-load.clap" &  # without the old instructions that fast maths brings
  aarch64-linux-android29-clang++ -std=c++20 -O2 -static-libstdc++ fex/bench.cpp desktop/cpp/GuestClient.cpp desktop/cpp/guest/Wire.cpp -o "$W/bench" &
  aarch64-linux-android29-clang -O2 fex/draws.c -o "$W/draws" -ldl &
  aarch64-linux-android29-clang -O2 fex/jail.c -o "$W/jail" &
  x86_64-w64-mingw32-gcc -O2 -s fex/hello.c -o "$W/x64/hello.exe" &
  x86_64-w64-mingw32-gcc -O2 -s fex/gl.c -o "$W/x64/gl.exe" -lopengl32 -lgdi32 &
  i686-w64-mingw32-gcc -O2 -s -static fex/window.c -o "$W/x64/window32.exe" -lgdi32 &
  x86_64-w64-mingw32-gcc -O2 -s -static fex/window.c -o "$W/x64/window64.exe" -lgdi32 &
  local p; for p in $(jobs -p); do wait "$p"; done
  cp "$W/x64/riffforge-test.clap" "$W/x64/riffforge-test.vst3"
}
collect() {
  step collect; paths; local T="$W/tree"; rm -rf "$T"; mkdir -p "$T"/bin "$T"/lib/wine/{aarch64-unix,aarch64-windows,i386-windows} "$T"/share/wine/{nls,fonts}; cd "$W/b-wine"
  local d f a
  for d in $(parts); do
    for a in aarch64 i386; do for f in "$d/$a"-windows/*.{dll,exe,drv,sys,ocx,tlb,cpl}; do
      [ -f "$f" ] || continue
      if [[ $f = *.tlb ]]; then cp "$f" "$T/lib/wine/$a-windows/"; else ${a/i386/i686}-w64-mingw32-strip -o "$T/lib/wine/$a-windows/$(basename "$f")" "$f"; fi
    done; done
    for f in "$d"/*.so; do [ ! -f "$f" ] || llvm-strip -o "$T/lib/wine/aarch64-unix/$(basename "$f")" "$f"; done
  done
  llvm-strip -o "$T/bin/wine" loader/wine; llvm-strip -o "$T/bin/wineserver" server/wineserver
  llvm-strip -o "$T/lib/wine/aarch64-unix/libfreetype.so" "$W/deps/lib/libfreetype.so"
  cp "$W"/mesa/*.so "$T/lib/wine/aarch64-unix/"
  cp loader/wine.inf "$T/share/wine/"; cp "$W"/wine/nls/*.nls "$T/share/wine/nls/"; cp "$W"/wine/fonts/*.ttf "$T/share/wine/fonts/"
  # Wine looks for the emulators under the names they have on Windows.
  aarch64-w64-mingw32-strip -o "$T/lib/wine/aarch64-windows/xtajit64.dll" "$W/b-fex/Bin/libarm64ecfex.dll"
  aarch64-w64-mingw32-strip -o "$T/lib/wine/aarch64-windows/xtajit.dll" "$W/b-fex32/Bin/libwow64fex.dll"
}
if [ $# = 0 ]; then fetch; own; tools; emulator; fonts; windows; collect; else for s; do $s; done; fi
