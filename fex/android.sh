#!/bin/bash
# Gets Android's own C library and linker, to test with and without a device.  fex/android.sh <folder that becomes its root>
set -euo pipefail
R=$(mkdir -p "$1" && cd "$1" && pwd); T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
curl -fsSL --retry 3 https://dl.google.com/android/repository/sys-img/android/arm64-v8a-36_r02.zip -o "$T/image.zip"
unzip -q "$T/image.zip" arm64-v8a/system.img -d "$T"; rm "$T/image.zip"
python3 -I - "$T/arm64-v8a/system.img" "$T/system" <<'P'
import struct, sys
# The disk holds a partition of partitions, and that a list of what `system` is made of.
f = open(sys.argv[1], 'rb'); base = 4096 * 512
f.seek(base + 4096 * 3); h = f.read(4096 * 64); size = struct.unpack('<I', h[8:12])[0]
table = lambda at: struct.unpack('<III', h[at:at + 12])
parts, extents = table(80), table(92)
for i in range(parts[1]):
    e = h[size + parts[0] + i * parts[2]:][:parts[2]]
    if e[:36].rstrip(b'\0') != b'system': continue
    first, count = struct.unpack('<II', e[40:48])
    with open(sys.argv[2], 'wb') as out:
        for k in range(first, first + count):
            n, kind, data, _ = struct.unpack('<QIQI', h[size + extents[0] + k * extents[2]:][:24])
            f.seek(base + data * 512); left = n * 512
            while left: c = f.read(min(left, 1 << 24)); out.write(c); left -= len(c)
P
rm "$T/arm64-v8a/system.img"
debugfs -R "dump /system/apex/com.android.runtime.apex $T/runtime.apex" "$T/system" 2>/dev/null
unzip -q "$T/runtime.apex" apex_payload.img -d "$T"
mkdir -p "$R"/{system/bin,apex/com.android.runtime,linkerconfig,data/data/com.riffforge.fex/files,dev,proc,sys,tmp}
debugfs -R "rdump / $R/apex/com.android.runtime" "$T/apex_payload.img" 2>/dev/null
debugfs -R "dump /system/bin/toybox $R/system/bin/toybox" "$T/system" 2>/dev/null
mkdir -p "$R/system/lib64"; for l in log z sync cutils base c++; do debugfs -R "dump /system/lib64/lib$l.so $R/system/lib64/lib$l.so" "$T/system" 2>/dev/null; done  # what OpenGL needs
chmod +x "$R"/system/bin/toybox "$R"/apex/com.android.runtime/bin/*
ln -sf /apex/com.android.runtime/bin/linker64 "$R/system/bin/linker64"
echo > "$R/linkerconfig/ld.config.txt"
ls "$R/apex/com.android.runtime/lib64/bionic/libc.so"
