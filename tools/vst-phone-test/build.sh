#!/usr/bin/env bash
# Builds the kit that goes on the phone: the test, a free plug-in and what it sounds like on a PC.
# Needs: git make zip g++-mingw-w64-x86-64 wine64
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work=${1:-$here/build}
mkdir -p "$work"; cd "$work"
sdk=v3.8.1_build_84                                  # MIT
dragonfly=772cb2a7e6244aef7cd68188392ef6924a479dcc   # 3.2.10, GPL-3
export CC=x86_64-w64-mingw32-gcc-posix CXX=x86_64-w64-mingw32-g++-posix AR=x86_64-w64-mingw32-ar

mkdir -p sdk
for part in base pluginterfaces public.sdk; do
  [ -d "sdk/$part" ] || git -c advice.detachedHead=false clone -q --depth 1 --branch $sdk "https://github.com/steinbergmedia/vst3_${part/./_}" "sdk/$part"
done
if [ ! -d dragonfly ]; then
  git -c advice.detachedHead=false clone -q --depth 1 --branch 3.2.10 --recurse-submodules --shallow-submodules https://github.com/michaelwillis/dragonfly-reverb dragonfly
fi
[ "$(git -C dragonfly rev-parse HEAD)" = $dragonfly ] || { echo "Dragonfly is not the expected commit"; exit 1; }

# PKG_CONFIG=false: this computer's own cairo must not be found.
(export CROSS_COMPILING=true WINDOWS=true PKG_CONFIG=false
 make -s -j"$(nproc)" -C dragonfly/dpf/dgl FILE_BROWSER_DISABLED=true
 make -s -j"$(nproc)" -C dragonfly/plugins/dragonfly-hall-reverb vst3)

kit=$work/RiffForgeVstTest
rm -rf "$kit"; mkdir -p "$kit/plugin" "$kit/licences"
$CXX -std=c++20 -O2 -Wall -Wextra -Wno-format -DRELEASE=1 -DNDEBUG -isystem sdk -static -municode -s \
  "$here/host.cpp" \
  sdk/pluginterfaces/base/{coreiids,funknown,ustring}.cpp \
  sdk/public.sdk/source/common/commoniids.cpp \
  sdk/public.sdk/source/vst/vstinitiids.cpp \
  sdk/public.sdk/source/vst/hosting/{hostclasses,parameterchanges,pluginterfacesupport}.cpp \
  sdk/public.sdk/source/vst/utility/stringconvert.cpp \
  sdk/public.sdk/source/common/commonstringconvert.cpp \
  -lole32 -luuid -lgdi32 -luser32 -o "$kit/RiffForgeVstTest.exe"
cp -r dragonfly/bin/DragonflyHallReverb.vst3 "$kit/plugin/"
cp dragonfly/LICENSE "$kit/licences/Dragonfly Reverb (GPL-3).txt"
cp dragonfly/dpf/LICENSE "$kit/licences/DPF.txt"
cp sdk/pluginterfaces/LICENSE.txt "$kit/licences/VST 3 SDK (MIT).txt"
cp "$here/../../LICENSE" "$kit/licences/RiffForge (MIT).txt"
cat > "$kit/licences/Source code.txt" <<T
RiffForgeVstTest.exe: tools/vst-phone-test in https://github.com/jordansoper/RiffForge
Dragonfly Hall Reverb: unchanged, commit $dragonfly of
https://github.com/michaelwillis/dragonfly-reverb, built by build.sh in the folder above.
T

# What an ordinary x86-64 processor makes of it, for the phone to be compared with.
export WINEPREFIX=${WINEPREFIX:-$work/wine} WINEDEBUG=-all WINEDLLOVERRIDES="mscoree,mshtml="
# If this aborts with "free(): invalid pointer", make /run/user/$(id -u): Ubuntu's Wine 9 needs it.
wine "$kit/RiffForgeVstTest.exe" --reference
[ -s "$kit/reference.f32" ]
rm -f "$kit"/results-*.txt RiffForgeVstTest.zip
zip -qr RiffForgeVstTest.zip RiffForgeVstTest
ls -l "$work/RiffForgeVstTest.zip"
