#!/bin/bash
# Runs what build.sh made with Android's own C library, and only the system calls that an app may make.
#   sudo fex/test.sh <build.sh's folder> <android.sh's folder> [seconds]
# On ARM it is as on a device, but for the audio system and SELinux. Elsewhere qemu-aarch64-static has to be registered, and JAIL= given, as it cannot limit system calls.
set -uo pipefail
W=$(cd "$1" && pwd); R=$(cd "$2" && pwd); seconds=${3:-20}
D=/data/data/com.riffforge.fex; N=$D/wine; F=$D/files; L=/data/app/lib  # programs are apart from the rest, as Android has it
mkdir -p "$R$N" "$R$F/x64"
mount --bind "$W/tree" "$R$N"; mount -o remount,bind,ro "$R$N"; mount -t proc proc "$R/proc"; mount --rbind /dev "$R/dev"; mount --bind /sys "$R/sys"
trap 'umount "$R$N" "$R/proc" "$R/sys"; umount -l "$R/dev"' EXIT
cp "$W"/x64/* "$R$F/x64/"; cp "$W/bench" "$W/jail" "$R$F/"
mkdir -p "$R$L"; cp "$W/tree/bin/wine" "$R$L/libwine.so"; cp "$W/tree/bin/wineserver" "$R$L/libwineserver.so"; cp "$W/draws" "$R$L/libdraws.so"
rm -rf "$R$F/screen"; mkdir "$R$F/screen"; python3 -c 'import struct, sys; sys.stdout.buffer.write(struct.pack("5i", 0x31534652, 1280, 800, 0, 0) + bytes(56 * 64))' > "$R$F/screen/table"  # as the app does: see driver/screen.h
chown -R 10123:10123 "$R$F"; chmod 755 "$R" "$R/data" "$R/data/data" "$R$D" "$R/data/app"  # an app is an ordinary user, who may hurry
quiet() { grep -av 'tzdata\|SetHeapTagging\|dnsapi\|err:ole\|err:wgl\|err:vulkan\|winebth\|wineusb\|kerberos'; }
in_android() { env -i PATH=/usr/sbin:/usr/bin:/sbin:/bin LD_LIBRARY_PATH=/apex/com.android.runtime/lib64/bionic:/apex/com.android.runtime/lib64:/system/lib64:$N/lib/wine/aarch64-unix HOME=$F USER=player TMPDIR=$F WINEPREFIX=$F/prefix \
  WINESERVER=$L/libwineserver.so WINEANDROIDNLS=$N/share/wine/nls WINENTDLL=$N/lib/wine/aarch64-unix/ntdll.so WINEANDROIDLOADER=$L/libwine.so WINEDEBUG=err+all,fixme-all RIFFSCREEN=$F/screen ${EXTRA:-} timeout -k 2 "${T:-60}" $hurry chroot --userspec=10123:10123 "$R" ${JAIL-$F/jail} "$@"; }
win() { in_android $L/libwine.so "$@"; }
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
hands() { sleep 3; for l in "down 150 192" "up 150 192" "text Hello 1" "down 170 235" "up 170 235"; do echo "$l"; sleep 0.5; done; sleep 1; echo quit; }
window() {
  win "$X\\window$1.exe" & local w=$!; sleep 4
  python3 - "$R$F/screen" <<'P'
import struct, sys
b = open(sys.argv[1] + '/table', 'rb').read(); w = [struct.unpack_from('14i', b, 20 + 56 * i) for i in range(64)]
for x in w:
    if x[0] and x[6] and x[8]: print('shown', x[2:6], 'with', len({c for c, in struct.iter_unpack('I', open(f'{sys.argv[1]}/s{x[8]}', 'rb').read())}), 'colours')
P
  hands | win "$X\\riffforge-screen.exe"; wait $w
}
for bits in 64 32; do check "window, $bits bits" "clicked with 'Hello 1'" window $bits; done
check "drawing by the processor" "llvmpipe" in_android $L/libdraws.so
check "a window with OpenGL" ", drawn" win "$X\\gl.exe"
bench() { in_android $F/bench $F "$seconds" "$2" "$F/x64/$1" com.riffforge.load.synth com.riffforge.load.reverb $L/libwine.so "$X\\riffforge-plugin.exe"; }
T=$((seconds + 25))
check "192 frames"      "gaps 0," bench riffforge-load.clap 192
check "96 frames"       "gaps 0," bench riffforge-load.clap 96
check "192 frames, x87" "gaps 0," bench riffforge-load-x87.clap 192  # what crashed until FEX was built as in build.sh
in_android $L/libwineserver.so -k; exit $bad
