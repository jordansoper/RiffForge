#!/bin/bash
# Builds what draws for Windows programs that use OpenGL, Direct3D or Direct2D: Mesa, as a library for Android that any app can take with it.
#   ANDROID_NDK_HOME=... fex/mesa.sh <folder to work in>       leaves <folder>/mesa
# It draws with the graphics chip by way of Android's Vulkan (zink), or else with the processor (llvmpipe, which needs LLVM).
# Needs: cmake ninja g++ flex bison python3 with venv
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); W=$(mkdir -p "$1/draw" && cd "$1/draw" && pwd); O=$(cd "$W/.." && pwd)/mesa; shift
mesa=26.3.3; llvm=21.1.8
export PATH="$W/py/bin:$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
get() { [ -d "$W/$1" ] && return; curl -fsSL --retry 3 "$2" -o "$W/$1.tar"; echo "$3  $W/$1.tar" | sha256sum -c --quiet; mkdir "$W/$1.part"; tar xf "$W/$1.tar" -C "$W/$1.part" --strip-components=1; rm "$W/$1.tar"; [ -z "${4:-}" ] || patch -d "$W/$1.part" -p1 < "$4"; mv "$W/$1.part" "$W/$1"; }

fetch() {
  local from=https://github.com/llvm/llvm-project/releases/download/llvmorg-$llvm
  get llvm $from/llvm-$llvm.src.tar.xz d9022ddadb40a15015f6b27e6549a7144704ded8828ba036ffe4b8165707de21
  get cmake $from/cmake-$llvm.src.tar.xz 85735f20fd8c81ecb0a09abb0c267018475420e93b65050cc5b7634eab744de9
  get third-party $from/third-party-$llvm.src.tar.xz 7fe99424384aea529ffaeec9cc9dfb8b451fd1852c03fc109e426fe208a1f1a7
  get src https://codeload.github.com/chaotic-cx/mesa-mirror/tar.gz/refs/tags/mesa-$mesa 4bc4d2e62dcc55101469e918231286edade16c242a2ade1cb8e8c88f0fe9bdac "$here/mesa.patch"
  cp -rn "$W/src/include/android_stub/." "$W/src/include/"  # names that Vulkan's headers want on Android
  [ -d "$W/py" ] || { python3 -m venv "$W/py"; "$W/py/bin/pip" install -q meson==1.13.1 Mako==1.4.3 PyYAML==6.0.5 packaging==26.4 setuptools==84.2.1; }
}
compiler() {  # LLVM, first its own tools for here
  local o=(-G Ninja -S "$W/llvm" -DCMAKE_BUILD_TYPE=Release -DLLVM_TARGETS_TO_BUILD=AArch64 -DLLVM_INCLUDE_{TESTS,BENCHMARKS,EXAMPLES,DOCS}=OFF -DLLVM_ENABLE_{ZLIB,ZSTD,LIBXML2,LIBEDIT,BINDINGS}=OFF)
  cmake "${o[@]}" -B "$W/b-tools" > "$W/tools.log" 2>&1; ninja -C "$W/b-tools" llvm-tblgen llvm-config >> "$W/tools.log" 2>&1
  cmake "${o[@]}" -B "$W/b-llvm" -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static \
    -DLLVM_TABLEGEN="$W/b-tools/bin/llvm-tblgen" -DLLVM_NATIVE_TOOL_DIR="$W/b-tools/bin" -DLLVM_HOST_TRIPLE=aarch64-linux-android29 -DLLVM_DEFAULT_TARGET_TRIPLE=aarch64-linux-android29 \
    -DLLVM_BUILD_{TOOLS,UTILS}=OFF -DLLVM_ENABLE_RTTI=ON -DLLVM_ENABLE_UNWIND_TABLES=OFF > "$W/llvm.log" 2>&1
  # Only what Mesa asks for. The tool names those that are missing, which are all of them.
  local all=$( ("$W/b-tools/bin/llvm-config" --link-static --libnames bitwriter engine mcdisassembler core executionengine scalaropts transformutils instcombine coroutines aarch64 lto mcjit 2>&1 || true) | sed -n 's/.*\(lib\/libLLVM[A-Za-z0-9]*\.a\).*/\1/p' | sort -u)
  ninja -C "$W/b-llvm" $all >> "$W/llvm.log" 2>&1
  # Mesa asks this program about LLVM. It has to run here, and to speak of the one for Android.
  mkdir -p "$W/b-llvm/bin"; cp "$W/b-tools/bin/llvm-config" "$W/b-llvm/bin/llvm-config-here"
  cat > "$W/b-llvm/bin/llvm-config" <<P
#!/bin/bash
case " \$* " in *" --cppflags "*|*" --cxxflags "*) echo "-I$W/llvm/include -I$W/b-llvm/include"; exit;; *" --has-rtti "*) echo YES; exit;; *" --shared-mode "*) echo static; exit;; esac
a=(); for x; do case \$x in native) a+=(aarch64);; --system-libs) echo "-lm -ldl";; *) a+=("\$x");; esac; done
exec "$W/b-llvm/bin/llvm-config-here" "\${a[@]}"
P
  chmod +x "$W/b-llvm/bin/llvm-config"
}
draw() {
  cat > "$W/android.cross" <<P
[binaries]
c = 'aarch64-linux-android29-clang'
cpp = 'aarch64-linux-android29-clang++'
ar = 'llvm-ar'
strip = 'llvm-strip'
pkg-config = '/bin/false'
llvm-config = '$W/b-llvm/bin/llvm-config'
[built-in options]
c_link_args = ['-llog', '-lsync']
cpp_link_args = ['-static-libstdc++', '-llog', '-lsync', '-Wl,--gc-sections']
[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'armv8'
endian = 'little'
P
  rm -rf "$W/b"
  meson setup "$W/b" "$W/src" --cross-file "$W/android.cross" --buildtype=release --prefix=/m -Dplatforms= -Degl-native-platform=surfaceless -Degl=enabled -Dgbm=disabled -Dglx=disabled -Dglvnd=disabled \
    -Dllvm=enabled -Dshared-llvm=disabled -Dgallium-drivers=llvmpipe,softpipe,zink -Dfreedreno-kmds=kgsl -Dvulkan-drivers="${vulkan:-}" -Dopengl=true -Dgles1=disabled -Dgles2=enabled -Dexpat=disabled -Dgallium-va=disabled \
    -Degl-lib-suffix=_mesa -Dvideo-codecs= -Dshader-cache=enabled > "$W/mesa.log" 2>&1
  ninja -C "$W/b" >> "$W/mesa.log" 2>&1
  rm -rf "$O"; mkdir "$O"; for f in egl/libEGL_mesa.so gallium/targets/dri/libgallium-$mesa.so; do llvm-strip -o "$O/$(basename $f)" "$W/b/src/$f"; done
  cp "$W/llvm/LICENSE.TXT" "$O/LLVM.txt"; { cat "$W/src/docs/license.rst"; for f in MIT Apache-2.0 BSL-1.0 SGI-B-2.0; do printf '\n\n'; cat "$W/src/licenses/$f"; done; } > "$O/Mesa.txt"
}
if [ $# = 0 ]; then fetch; compiler; draw; else for s; do $s; done; fi
