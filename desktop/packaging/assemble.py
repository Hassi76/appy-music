"""Puts the built app inside Electron's official Linux and macOS builds, on any system.
usage: assemble.py <app.asar> <icon.png> <licence dir> <version> <out dir> <name=zip>..."""
import gzip, io, os, plistlib, stat, sys, tarfile, time, zipfile
from PIL import Image

asar, icon, licences, version, out = sys.argv[1:6]
zips = dict(a.split('=', 1) for a in sys.argv[6:])
app = open(asar, 'rb').read()
notes = {n: open(os.path.join(licences, n), 'rb').read() for n in ('LICENSE', 'NOTICE.md')}
picture = Image.open(icon).convert('RGBA')
now = int(time.time())

def png(size):
    b = io.BytesIO(); picture.resize((size, size), Image.LANCZOS).save(b, 'PNG'); return b.getvalue()

class Tar:
    """A tar whose modes and owners are stated rather than read off a Windows disk."""
    def __init__(self): self.raw = io.BytesIO(); self.t = tarfile.open(fileobj=self.raw, mode='w', format=tarfile.GNU_FORMAT); self.dirs = set()
    def folder(self, path):
        parts = path.strip('/').split('/')
        for i in range(1, len(parts) + 1):
            d = '/'.join(parts[:i])
            if d and d != '.' and d not in self.dirs:
                self.dirs.add(d); x = tarfile.TarInfo(d + '/'); x.type = tarfile.DIRTYPE; x.mode = 0o755; x.mtime = now; x.uname = x.gname = 'root'; self.t.addfile(x)
    def file(self, path, data, mode=0o644):
        self.folder(os.path.dirname(path)); x = tarfile.TarInfo(path); x.size = len(data); x.mode = mode; x.mtime = now; x.uname = x.gname = 'root'; self.t.addfile(x, io.BytesIO(data))
    def link(self, path, to):
        self.folder(os.path.dirname(path)); x = tarfile.TarInfo(path); x.type = tarfile.SYMTYPE; x.linkname = to; x.mtime = now; self.t.addfile(x)
    def gz(self): self.t.close(); return gzip.compress(self.raw.getvalue(), 6, mtime=now)

def linux(source):
    files = []
    with zipfile.ZipFile(source) as z:
        for i in z.infolist():
            if i.is_dir() or i.filename == 'resources/default_app.asar': continue
            mode = (i.external_attr >> 16) & 0o777 or 0o644
            files.append(('appy-music' if i.filename == 'electron' else i.filename, z.read(i), mode))
    files += [('resources/app.asar', app, 0o644)] + [(f'APPY-{n}', d, 0o644) for n, d in notes.items()]
    entry = lambda run, img: f'[Desktop Entry]\nType=Application\nName=Appy Music\nComment=Music player with Automix\nExec={run} %U\nIcon={img}\nTerminal=false\nCategories=AudioVideo;Audio;Player;\nStartupWMClass=Appy Music\n'.encode()

    t = Tar(); top = f'AppyMusic-{version}-linux-x64'
    for n, d, m in files: t.file(f'{top}/{n}', d, m)
    t.file(f'{top}/icon.png', png(512))
    t.file(f'{top}/install.sh', b'''#!/bin/sh
# Adds Appy Music to your applications menu, from the folder this file is in. Run it again if you move the folder.
set -e
here=$(cd "$(dirname "$0")" && pwd)
menu="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
mkdir -p "$menu"
cat > "$menu/appy-music.desktop" <<END
[Desktop Entry]
Type=Application
Name=Appy Music
Exec="$here/appy-music" %U
Icon=$here/icon.png
Terminal=false
Categories=AudioVideo;Audio;Player;
StartupWMClass=Appy Music
END
echo "Appy Music is in your applications menu."
echo "If it does not open, let its sandbox work with these two commands:"
echo "  sudo chown root:root \\"$here/chrome-sandbox\\""
echo "  sudo chmod 4755 \\"$here/chrome-sandbox\\""
''', 0o755)
    open(os.path.join(out, f'AppyMusic-{version}-Linux.tar.gz'), 'wb').write(t.gz())

    t = Tar(); t.folder('.'); base = './opt/Appy Music'
    for n, d, m in files: t.file(f'{base}/{n}', d, 0o4755 if n == 'chrome-sandbox' else m)
    t.link('./usr/bin/appy-music', '/opt/Appy Music/appy-music')
    t.file('./usr/share/applications/appy-music.desktop', entry('"/opt/Appy Music/appy-music"', 'appy-music'))
    for s in (48, 128, 256, 512): t.file(f'./usr/share/icons/hicolor/{s}x{s}/apps/appy-music.png', png(s))
    size = sum(len(d) for _, d, _ in files) // 1024
    c = Tar(); c.folder('.')
    c.file('./control', f'''Package: appy-music
Version: {version}
Section: sound
Priority: optional
Architecture: amd64
Depends: libgtk-3-0 | libgtk-3-0t64, libnotify4, libnss3, libxss1, libxtst6, xdg-utils, libatspi2.0-0 | libatspi2.0-0t64, libuuid1, libsecret-1-0
Installed-Size: {size}
Maintainer: Appy Music <noreply@example.com>
Description: Music player with Automix
 A modified version of BitChord for PC, under the GNU GPL v3.
'''.encode())
    data, control = t.gz(), c.gz()
    with open(os.path.join(out, f'AppyMusic-{version}-Linux.deb'), 'wb') as f:
        f.write(b'!<arch>\n')
        for n, d in (('debian-binary', b'2.0\n'), ('control.tar.gz', control), ('data.tar.gz', data)):
            f.write(f'{n:<16}{now:<12}{0:<6}{0:<6}{"100644":<8}{len(d):<10}`\n'.encode() + d + (b'\n' if len(d) % 2 else b''))

def mac(source, arch):
    b = io.BytesIO(); picture.save(b, 'ICNS'); icns = b.getvalue()
    top, root = f'AppyMusic-{version}-mac-{arch}', 'Appy Music.app'
    with zipfile.ZipFile(source) as z, zipfile.ZipFile(os.path.join(out, f'AppyMusic-{version}-macOS-{arch}.zip'), 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as o:
        def put(name, data, mode, kind=stat.S_IFREG):
            i = zipfile.ZipInfo(name, time.localtime(now)[:6]); i.create_system = 3; i.external_attr = (kind | mode) << 16; i.compress_type = zipfile.ZIP_DEFLATED; o.writestr(i, data)
        for i in z.infolist():
            if not i.filename.startswith('Electron.app/') or i.filename.endswith('/default_app.asar'): continue
            name = f'{top}/{root}/' + i.filename[len('Electron.app/'):]
            data = z.read(i)
            if i.filename == 'Electron.app/Contents/Info.plist':
                p = plistlib.loads(data)
                p.update(CFBundleName='Appy Music', CFBundleDisplayName='Appy Music', CFBundleIdentifier='com.appy.music.desktop', CFBundleShortVersionString=version, CFBundleVersion=version,
                         LSApplicationCategoryType='public.app-category.music', NSHumanReadableCopyright='(c) Kushagra Singh and contributors, and Appy Music. GPL-3.0', NSLocalNetworkUsageDescription='To reach music servers and players on your network.')
                data = plistlib.dumps(p)
            if i.filename == 'Electron.app/Contents/Resources/electron.icns': data = icns
            n = zipfile.ZipInfo(name, i.date_time); n.create_system = 3; n.external_attr = i.external_attr; n.compress_type = zipfile.ZIP_DEFLATED
            o.writestr(n, data)
        put(f'{top}/{root}/Contents/Resources/app.asar', app, 0o644)
        for n, d in notes.items(): put(f'{top}/{n}', d, 0o644)
        put(f'{top}/Install Appy Music.command', b'''#!/bin/bash
# Signs the app for this Mac, which Apple requires of anything not bought from a registered developer, and moves it to Applications.
set -e
cd "$(dirname "$0")"
if [ -e "/Applications/Appy Music.app" ]; then
  read -r -p "Replace the Appy Music that is in Applications? [y/N] " yes
  [ "$yes" = y ] || exit 0
  rm -rf "/Applications/Appy Music.app"
fi
xattr -cr "Appy Music.app"
codesign --force --deep --sign - "Appy Music.app"
mv "Appy Music.app" /Applications/
open "/Applications/Appy Music.app"
''', 0o755)
        put(f'{top}/READ ME FIRST.txt', b'''Open Terminal, type  bash  and a space, drag "Install Appy Music.command" into the window, and press Return.
It signs the app for your Mac, moves it to Applications and opens it.

The app is not signed by a registered Apple developer, so opening it straight away makes macOS say it is damaged.
''', 0o644)

# Linux packages come from electron-builder on Linux (.github/workflows/linux.yml), where they are also tested.
mac(zips['darwin-arm64'], 'AppleSilicon'); mac(zips['darwin-x64'], 'Intel')
