#!/usr/bin/env python3
"""The program app/hop.py and the phone app run as the first hop.

    python tunnel/first_hop.py windows            into tunnel/
    python tunnel/first_hop.py android            into android/app/first-hop/
    python tunnel/first_hop.py source --dest FOLDER

It is Aether (github.com/CluvexStudio/Aether), under AGPL-3.0: the release
binary exactly as published, checked against the digests below, under a name
of ours because theirs is not ours to use. Nothing of it is linked into
Relay. Only that one binary is taken out of the archive; the rest there is
for Tor and Psiphon.

Its licence and the notices of what it is built from go wherever it goes, and
`source` is the code it was built from, for the release page: the licence
asks for that, and the page must not depend on their repository staying up.
"""

import argparse
import hashlib
import io
import os
import tarfile
import urllib.request
import zipfile

VERSION = '2.5.0'
REPO = 'https://github.com/CluvexStudio/Aether'
ARCHIVES = {
    'windows': ('aether-windows-x86_64.zip',
                '5e1200abf0c4ad0ed26677d4af8622b08aa4adb8005abd9bd28ed1e03102ed0e'),
    'linux': ('aether-linux-x86_64-musl.tar.gz',
              '83e4461c42ce063cfa89e0c3ba4bebfbd9509fae539ca9b234c32bc3a574d465'),
    'android-arm64': ('aether-android-arm64.tar.gz',
                      '24e5ada7cab528da4c876c6686c3b67f3500a70e4a146139f18a620800c12c5f'),
    'android-armv7': ('aether-android-armv7.tar.gz',
                      '15b30531c8357da2181f693cd4d5cc99f17db03b1b8c0f1f3493b41e73ea4581'),
    'android-x86_64': ('aether-android-x86_64.tar.gz',
                       '5e821701ff77fb083f36101e3a7ed8417a38c407e204e5ff4b270c08221652df'),
    'source': (f'v{VERSION}.tar.gz',
               '35cb9ca955a15db6dddaae31840f6120c7fb14599b2162c2b384719d78c48b2d'),
}
# Android runs a program only from where an app's libraries are unpacked, so it
# goes in as one. There is none for an x86 phone of 32 bits.
ANDROID = {'arm64-v8a': 'android-arm64', 'armeabi-v7a': 'android-armv7',
           'x86_64': 'android-x86_64'}
LICENCE, NOTICES = 'first-hop-LICENSE.txt', 'first-hop-NOTICES.txt'
SOURCE_NAME = f'first-hop-source-{VERSION}.tar.gz'
HEAD = f"""first-hop is Aether {VERSION}, unmodified, by its own authors:
{REPO}
It is a program of its own that Relay starts, under the licence below.
Its source: {REPO}/tree/v{VERSION}
and {SOURCE_NAME} on the page of the Relay release this came with:
https://github.com/120hdd/RelayApp/releases

"""


def fetch(platform, cache=None):
    """The archive's bytes, from the cache or the network, only ever with
    its digest."""
    name, digest = ARCHIVES[platform]
    kept = os.path.join(cache, f'first-hop-{VERSION}-{name}') if cache else None
    if kept and os.path.isfile(kept):
        with open(kept, 'rb') as f:
            data = f.read()
    else:
        url = (f'{REPO}/archive/refs/tags/{name}' if platform == 'source'
               else f'{REPO}/releases/download/v{VERSION}/{name}')
        with urllib.request.urlopen(url, timeout=300) as r:
            data = r.read()
        if kept:
            os.makedirs(cache, exist_ok=True)
            with open(kept, 'wb') as f:
                f.write(data)
    actual = hashlib.sha256(data).hexdigest()
    if actual != digest:
        raise RuntimeError(f'{name} is not the file this build expects: {actual}')
    return data


def members(data):
    """{path: bytes} for the three files wanted out of an archive."""
    want = {'aether': 'program', 'aether.exe': 'program',
            'aether-LICENSE.txt': 'licence', 'THIRD-PARTY-NOTICES.txt': 'notices'}
    out = {}
    if data[:2] == b'PK':
        z = zipfile.ZipFile(io.BytesIO(data))
        files = ((i.filename, lambda i=i: z.read(i)) for i in z.infolist()
                 if not i.is_dir())
    else:
        t = tarfile.open(fileobj=io.BytesIO(data))
        files = ((m.name, lambda m=m: t.extractfile(m).read())
                 for m in t.getmembers() if m.isfile())
    for name, read in files:
        role = want.get(name.rsplit('/', 1)[-1])
        if role:
            if role in out:
                raise RuntimeError(f'two of {name} in the archive')
            out[role] = read()
    missing = {'program', 'licence', 'notices'} - set(out)
    if missing:
        raise RuntimeError(f'not in the archive: {", ".join(sorted(missing))}')
    return out


def parts(platform, cache=None):
    """(program, licence text, notices), as bytes."""
    got = members(fetch(platform, cache))
    return got['program'], HEAD.encode() + got['licence'], got['notices']


def put(path, data, mode=0o644):
    os.makedirs(os.path.dirname(path) or '.', exist_ok=True)
    with open(path + '.new', 'wb') as f:
        f.write(data)
    os.chmod(path + '.new', mode)
    os.replace(path + '.new', path)
    print(f'{path}  {len(data) / 1e6:.1f} MB')


def put_android(dest, cache=None):
    """Where android/app/build.gradle.kts takes them from."""
    for abi, platform in ANDROID.items():
        program, licence, notices = parts(platform, cache)
        put(os.path.join(dest, 'lib', abi, 'libfirsthop.so'), program, 0o755)
    put(os.path.join(dest, 'assets', 'licences', LICENCE), licence)
    put(os.path.join(dest, 'assets', 'licences', NOTICES), notices)


def main():
    p = argparse.ArgumentParser(description=__doc__.split('\n', 1)[0])
    p.add_argument('platform', choices=sorted([*ARCHIVES, 'android']))
    p.add_argument('--dest')
    p.add_argument('--name', help='the program\'s file name there')
    p.add_argument('--cache')
    a = p.parse_args()
    here = os.path.dirname(os.path.abspath(__file__))
    if a.platform == 'android':
        put_android(a.dest or os.path.join(here, '..', 'android', 'app',
                                           'first-hop'), a.cache)
        return
    a.dest = a.dest or here
    if a.platform == 'source':
        put(os.path.join(a.dest, SOURCE_NAME), fetch('source', a.cache))
        return
    program, licence, notices = parts(a.platform, a.cache)
    name = a.name or ('first-hop.exe' if a.platform == 'windows' else 'first-hop')
    put(os.path.join(a.dest, name), program, 0o755)
    if not a.name:
        put(os.path.join(a.dest, LICENCE), licence)
        put(os.path.join(a.dest, NOTICES), notices)


if __name__ == '__main__':
    main()
