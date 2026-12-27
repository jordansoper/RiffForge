#!/bin/bash
# Runs what build.sh made with Android's own C library, and only the system calls that an app may make.
#   sudo fex/test.sh <build.sh's folder> <android.sh's folder> [seconds]
# On ARM it is as on a device, but for the audio system and SELinux. Elsewhere qemu-aarch64-static has to be registered.
set -uo pipefail
W=$(cd "$1" && pwd); R=$(cd "$2" && pwd); seconds=${3:-20}
D=/data/data/com.riffforge.fex; N=$D/wine; F=$D/files
mkdir -p "$R$N" "$R$F/x64"
mount --bind "$W/tree" "$R$N"; mount -t proc proc "$R/proc"; mount --rbind /dev "$R/dev"; mount --bind /sys "$R/sys"
trap 'umount "$R$N" "$R/proc" "$R/sys"; umount -l "$R/dev"' EXIT
cp "$W"/x64/* "$R$F/x64/"; cp "$W/bench" "$W/jail" "$R$F/"
quiet() { grep -v 'tzdata\|SetHeapTagging\|dnsapi\|err:ole\|err:wgl\|err:vulkan\|winebth\|wineusb\|kerberos'; }
in_android() { env -i PATH=/usr/sbin:/usr/bin:/sbin:/bin LD_LIBRARY_PATH=/apex/com.android.runtime/lib64/bionic:/apex/com.android.runtime/lib64:$N/lib/wine/aarch64-unix HOME=$F TMPDIR=$F WINEPREFIX=$F/prefix \
  WINESERVER=$N/bin/wineserver WINENTDLL=$N/lib/wine/aarch64-unix/ntdll.so WINEANDROIDLOADER=$N/bin/wine WINEDEBUG=err+all,fixme-all ${EXTRA:-} timeout "${T:-60}" chroot "$R" $F/jail "$@"; }
win() { in_android $N/bin/wine "$@" < /dev/null 2>&1 | quiet; }
X='Z:\data\data\com.riffforge.fex\files\x64'; bad=0
check() { local what=$1 want=$2; shift 2; echo "== $what"; local begun=$(date +%s%N) out; out=$("$@"); echo "$out" | tail -25; echo "   $(( ($(date +%s%N) - begun) / 1000000 )) ms"; [[ $out == *"$want"* ]] || { echo "   FAILED"; bad=1; }; }
check "set up"     ""            win wineboot -i
check "hello"      "hello 8"     win "$X\\hello.exe"
check "scan clap"  "done"        win "$X\\riffforge-plugin.exe" scan clap "$X\\riffforge-test.clap"
check "scan vst3"  "done"        win "$X\\riffforge-plugin.exe" scan vst3 "$X\\riffforge-test.vst3"
bench() { in_android $F/bench $F "$seconds" "$1" $F/x64/riffforge-load.clap com.riffforge.load.synth com.riffforge.load.reverb $N/bin/wine "$X\\riffforge-plugin.exe" 2>&1 < /dev/null | quiet; }
T=$((seconds + 50))
check "192 frames" "gaps 0,"     bench 192
check "96 frames"  "gaps 0,"     bench 96
exit $bad
