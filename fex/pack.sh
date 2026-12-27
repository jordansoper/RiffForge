#!/bin/bash
# Makes of what build.sh left, and of the Windows folder that test.sh had Wine set up, what the app needs:
#   fex/pack.sh <build.sh's folder> <prefix> <folder to make>   and then   ./gradlew :app:assembleRelease -Priffforge.fex=<folder to make>
set -euo pipefail
W=$(cd "$1" && pwd); P=$(cd "$2" && pwd); here=$(cd "$(dirname "$0")" && pwd); rm -rf "$3"; O=$(mkdir -p "$3" && cd "$3" && pwd)
mkdir -p "$O/jniLibs/arm64-v8a" "$O/assets"
cp "$W/tree/bin/wine" "$O/jniLibs/arm64-v8a/libwine.so"; cp "$W/tree/bin/wineserver" "$O/jniLibs/arm64-v8a/libwineserver.so"; cp "$W/draws" "$O/jniLibs/arm64-v8a/libdraws.so"
python3 -I - "$W" "$P" "$O/assets/wine.zip" "$here" <<'E2'
import filecmp, os, sys, zipfile
work, prefix, out, here = sys.argv[1:]
z = zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=9); links = []
def add(path, name):  # the same bytes make the same zip
    i = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0)); i.compress_type = zipfile.ZIP_DEFLATED; z.writestr(i, open(path, 'rb').read())
def folder(name): z.writestr(zipfile.ZipInfo(name + '/', (2026, 1, 1, 0, 0, 0)), b'')
def walk(top):
    for d, ds, fs in os.walk(top): ds.sort(); yield d, sorted(fs), ds
# The licences that go with it, which the app shows after its own.
libs = 'compiler-rt ffmpeg jpeg lcms2 mpg123 musl png symcrypt tiff vkd3d xml2 xslt zlib'.split()
texts = [('WINE 11.23, which runs Windows programs. Changed for RiffForge-fex by fex/wine.patch.\nIts source: https://github.com/wine-mirror/wine/tree/wine-11.23\nThe changes, and how to build it: https://github.com/jordansoper/RiffForge/tree/claude/fex/fex\nGNU Lesser General Public License, version 2.1 or later:', ['wine/LICENSE', 'wine/COPYING.LIB']),
    ('FEX 2612.1, which runs programs for Intel processors on ARM ones: https://github.com/FEX-Emu/FEX', ['FEX/LICENSE'] + ['FEX/External/' + f for f in ('cephes/LICENSE', 'fmt/LICENSE', 'range-v3/LICENSE.txt', 'rpmalloc/LICENSE', 'tiny-json/LICENSE', 'unordered_dense/LICENSE', 'xxhash/LICENSE')]),
    ('FREETYPE 2.14.1, which draws text for Windows programs: https://github.com/freetype/freetype\nPortions of this software are copyright © The FreeType Project (www.freetype.org). All rights reserved.', ['freetype/LICENSE.TXT', 'freetype/docs/FTL.TXT']),
    ('MESA 26.3.3, which draws for Windows programs. Changed for RiffForge-fex by fex/mesa.patch: https://www.mesa3d.org', ['mesa/Mesa.txt']),
    ('LLVM 21.1.8, which is in Mesa: https://llvm.org', ['mesa/LLVM.txt']),
    ('LLVM-MINGW, parts of which are in both: https://github.com/mstorsjo/llvm-mingw', ['mingw/LICENSE.TXT'])]
for l in libs:
    f = [f for f in sorted(os.listdir(f'{work}/wine/libs/{l}')) if f.upper().startswith(('LICEN', 'COPYING', 'COPYRIGHT'))]
    texts.append((f'{l.upper()}, in Wine', [f'wine/libs/{l}/{x}' for x in f]))
with open(os.path.dirname(out) + '/licences-fex.txt', 'w') as o:
    for head, files in texts:
        o.write('\n\n' + head)
        for f in files: o.write('\n\n' + open(f'{work}/{f}', errors='replace').read().replace('\r', '').replace('\f', '').strip())
for part in ('lib', 'share'):
    for d, fs, _ in walk(f'{work}/tree/{part}'):
        for f in fs: add(f'{d}/{f}', os.path.relpath(f'{d}/{f}', f'{work}/tree'))
for f in ('riffforge-plugin.exe', 'riffforge-screen.exe', 'riffforge-load.clap', 'riffforge-test.vst3'): add(f'{work}/x64/{f}', 'x64/' + f)
own = f'{work}/tree/lib/wine'
for d, fs, ds in walk(prefix):
    at = os.path.relpath(d, prefix); at = '' if at == '.' else at + '/'
    if at.startswith(('.wineserver', 'dosdevices')): continue
    folder('prefix/' + at.rstrip('/')) if at else None
    for f in fs + [x for x in ds if os.path.islink(f'{d}/{x}')]:
        p = f'{d}/{f}'
        if at == '' and f == '.update-timestamp': continue
        if os.path.islink(p): continue  # to the player's own folders
        # Windows' folder holds copies of Wine's own libraries. One of each is enough.
        kind = next((k for k in ('aarch64-windows', 'i386-windows') if os.path.exists(f'{own}/{k}/{f}') and filecmp.cmp(p, f'{own}/{k}/{f}', False)), None)
        if kind: links.append(f'prefix/{at}{f}\t' + os.path.relpath(f'/lib/wine/{kind}/{f}', f'/prefix/{at}'))
        else: add(p, f'prefix/{at}{f}')
z.writestr('prefix/.update-timestamp', 'disable')  # it is set up already
links += ['prefix/dosdevices/c:\t../drive_c', 'prefix/dosdevices/z:\t/']
z.writestr('links', '\n'.join(links))
print(f'{len(z.namelist())} files, {len(links)} links, {os.path.getsize(out) >> 20} MB')
E2
