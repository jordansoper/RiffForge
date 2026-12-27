#!/bin/bash
# Makes of what build.sh left, and of the Windows folder that test.sh had Wine set up, what the app needs:
#   fex/pack.sh <build.sh's folder> <prefix> <folder to make>   and then   ./gradlew :app:assembleRelease -Priffforge.fex=<folder to make>
set -euo pipefail
W=$(cd "$1" && pwd); P=$(cd "$2" && pwd); here=$(cd "$(dirname "$0")" && pwd); rm -rf "$3"; O=$(mkdir -p "$3" && cd "$3" && pwd)
mkdir -p "$O/jniLibs/arm64-v8a" "$O/assets"
cp "$W/tree/bin/wine" "$O/jniLibs/arm64-v8a/libwine.so"; cp "$W/tree/bin/wineserver" "$O/jniLibs/arm64-v8a/libwineserver.so"
python3 -I - "$W" "$P" "$O/assets/wine.zip" "$here" <<'E2'
import filecmp, os, sys, zipfile
work, prefix, out, here = sys.argv[1:]
z = zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=9); links = []
def add(path, name):  # the same bytes make the same zip
    i = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0)); i.compress_type = zipfile.ZIP_DEFLATED; z.writestr(i, open(path, 'rb').read())
def folder(name): z.writestr(zipfile.ZipInfo(name + '/', (2026, 1, 1, 0, 0, 0)), b'')
def walk(top):
    for d, ds, fs in os.walk(top): ds.sort(); yield d, sorted(fs), ds
for part in ('lib', 'share'):
    for d, fs, _ in walk(f'{work}/tree/{part}'):
        for f in fs: add(f'{d}/{f}', os.path.relpath(f'{d}/{f}', f'{work}/tree'))
for f in ('riffforge-plugin.exe', 'riffforge-load.clap', 'riffforge-test.vst3'): add(f'{work}/x64/{f}', 'x64/' + f)
own = f'{work}/tree/lib/wine/aarch64-windows'
for d, fs, ds in walk(prefix):
    at = os.path.relpath(d, prefix); at = '' if at == '.' else at + '/'
    if at.startswith(('.wineserver', 'dosdevices')): continue
    folder('prefix/' + at.rstrip('/')) if at else None
    for f in fs + [x for x in ds if os.path.islink(f'{d}/{x}')]:
        p = f'{d}/{f}'
        if at == '' and f == '.update-timestamp': continue
        if os.path.islink(p): continue  # to the player's own folders
        # Windows' folder holds copies of Wine's own libraries. One of each is enough.
        if os.path.exists(f'{own}/{f}') and filecmp.cmp(p, f'{own}/{f}', False): links.append(f'prefix/{at}{f}\t' + os.path.relpath(f'/lib/wine/aarch64-windows/{f}', f'/prefix/{at}'))
        else: add(p, f'prefix/{at}{f}')
z.writestr('prefix/.update-timestamp', 'disable')  # it is set up already
links += ['prefix/dosdevices/c:\t../drive_c', 'prefix/dosdevices/z:\t/']
z.writestr('links', '\n'.join(links))
print(f'{len(z.namelist())} files, {len(links)} links, {os.path.getsize(out) >> 20} MB')
E2
