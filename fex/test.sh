#!/bin/bash
# Runs what build.sh made with Android's own C library, and only the system calls that an app may make.
#   sudo fex/test.sh <build.sh's folder> <android.sh's folder> [seconds]
# On ARM it is as on a device, but for the audio system and SELinux. Elsewhere qemu-aarch64-static has to be registered, and JAIL= given, as it cannot limit system calls.
set -uo pipefail
W=$(cd "$1" && pwd); R=$(cd "$2" && pwd); seconds=${3:-20}
D=/data/data/com.riffforge.fex; N=$D/wine; F=$D/files
mkdir -p "$R$N" "$R$F/x64"
mount --bind "$W/tree" "$R$N"; mount -t proc proc "$R/proc"; mount --rbind /dev "$R/dev"; mount --bind /sys "$R/sys"
trap 'umount "$R$N" "$R/proc" "$R/sys"; umount -l "$R/dev"' EXIT
cp "$W"/x64/* "$R$F/x64/"; cp "$W/bench" "$W/jail" "$R$F/"
chown -R 10123:10123 "$R$F"; chmod 755 "$R" "$R/data" "$R/data/data" "$R$D"  # an app is an ordinary user, who may hurry
quiet() { grep -av 'tzdata\|SetHeapTagging\|dnsapi\|err:ole\|err:wgl\|err:vulkan\|winebth\|wineusb\|kerberos'; }
in_android() { env -i PATH=/usr/sbin:/usr/bin:/sbin:/bin LD_LIBRARY_PATH=/apex/com.android.runtime/lib64/bionic:/apex/com.android.runtime/lib64:$N/lib/wine/aarch64-unix HOME=$F USER=player TMPDIR=$F WINEPREFIX=$F/prefix \
  WINESERVER=$N/bin/wineserver WINENTDLL=$N/lib/wine/aarch64-unix/ntdll.so WINEANDROIDLOADER=$N/bin/wine WINEDEBUG=err+all,fixme-all ${EXTRA:-} timeout -k 2 "${T:-60}" $hurry chroot --userspec=10123:10123 "$R" ${JAIL-$F/jail} "$@"; }
win() { in_android $N/bin/wine "$@"; }
X='Z:\data\data\com.riffforge.fex\files\x64'; bad=0
log=$(mktemp); hurry='prlimit --nice=40:40 --rtprio=2:2'; $hurry true 2>/dev/null || hurry=
check() {  # to a file, as Wine's services hold on to a pipe for longer than the program runs
  local what=$1 want=$2; shift 2; echo "== $what"; local begun=$(date +%s%N) took; "$@" < /dev/null > "$log" 2>&1; took=$((($(date +%s%N) - begun) / 1000000))
  quiet < "$log" | tail -25; echo "   $took ms"; quiet < "$log" | grep -aq -- "$want" || { echo "   FAILED"; bad=1; }
}
check "set up"     "created the configuration" win wineboot -i
check "hello"      "hello 8"     win "$X\\hello.exe"
check "scan clap"  "done"        win "$X\\riffforge-plugin.exe" scan clap "$X\\riffforge-test.clap"
check "scan vst3"  "done"        win "$X\\riffforge-plugin.exe" scan vst3 "$X\\riffforge-test.vst3"
bench() { in_android $F/bench $F "$seconds" "$2" "$F/x64/$1" com.riffforge.load.synth com.riffforge.load.reverb $N/bin/wine "$X\\riffforge-plugin.exe"; }
T=$((seconds + 25))
check "192 frames"            "gaps 0," bench riffforge-load.clap 192
check "192 frames, no x87"    "gaps 0," bench riffforge-load-plain.clap 192
check "96 frames, no x87"     "gaps 0," bench riffforge-load-plain.clap 96
in_android $N/bin/wineserver -k; exit $bad
