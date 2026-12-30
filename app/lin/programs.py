"""programs.py on Linux: what runs now, its name in words, and its icon.

Both come from the application's own entry in the menu (a .desktop file): the
entry says which program it starts, what it is called and which picture it
has. A program without an entry is shown by its file name.
"""

import base64
import configparser
import os
import re

from lin import host

SIZES = ('64x64', '96x96', '128x128', '72x72', '48x48', '256x256', '512x512',
         'scalable', '32x32')
KINDS = {'.png': 'image/png', '.svg': 'image/svg+xml'}
MOST = 400_000               # bytes: a picture, not a poster

_entries = None              # {exe: (title, icon name or path)}


def _data_dirs():
    home = os.environ.get('XDG_DATA_HOME') or os.path.expanduser('~/.local/share')
    shared = (os.environ.get('XDG_DATA_DIRS')
              or '/usr/local/share:/usr/share').split(':')
    more = ['/var/lib/snapd/desktop', '/var/lib/flatpak/exports/share',
            os.path.join(home, 'flatpak/exports/share')]
    out = []
    for folder in [home, *shared, *more]:
        if folder and folder not in out:
            out.append(folder.rstrip('/'))
    return out


def _read(path):
    """(the program it starts, title, icon) of one entry, or None."""
    entry = configparser.RawConfigParser(strict=False, delimiters=('=',),
                                         comment_prefixes=('#',))
    try:
        entry.read(path, encoding='utf-8')
        said = entry['Desktop Entry']
    except (OSError, KeyError, UnicodeDecodeError, configparser.Error):
        return None
    if said.get('type', 'Application') != 'Application' or not said.get('exec'):
        return None
    exe = host.program_in(path)
    if not exe:
        return None
    return (os.path.basename(exe).lower(), said.get('name', '').strip(),
            said.get('icon', '').strip(), said.get('nodisplay', '') == 'true')


def entries():
    global _entries
    if _entries is None:
        found = {}
        for folder in _data_dirs():
            folder = os.path.join(folder, 'applications')
            try:
                names = sorted(os.listdir(folder))
            except OSError:
                continue
            for name in names:
                got = (_read(os.path.join(folder, name))
                       if name.endswith('.desktop') else None)
                # A program with several entries: the one shown in the menu,
                # and of those the first.
                if got and (got[0] not in found or
                            (found[got[0]][2] and not got[3])):
                    found[got[0]] = got[1:]
        _entries = found
    return _entries


def _picture(name):
    """The file an entry's Icon= means, or None."""
    if not name:
        return None
    if name.startswith('/'):
        return name if os.path.splitext(name)[1] in KINDS else None
    if not re.fullmatch(r'[\w.+ -]+', name):
        return None
    for folder in _data_dirs():
        for theme in ('hicolor', 'Yaru', 'Adwaita'):
            for size in SIZES:
                for kind in KINDS:
                    path = f'{folder}/icons/{theme}/{size}/apps/{name}{kind}'
                    if os.path.isfile(path):
                        return path
        for kind in KINDS:
            path = f'{folder}/pixmaps/{name}{kind}'
            if os.path.isfile(path):
                return path
    return None


def _icon(name):
    path = _picture(name)
    try:
        if not path or os.path.getsize(path) > MOST:
            return ''
        with open(path, 'rb') as f:
            data = base64.b64encode(f.read()).decode()
    except OSError:
        return ''
    return f'data:{KINDS[os.path.splitext(path)[1]]};base64,{data}'


def running():
    """[{'exe', 'open'}]: what the menu has first, for there is no asking
    another program's windows under Wayland."""
    has = entries()
    return [{'exe': n, 'open': n in has}
            for n in sorted(host.running_apps(), key=lambda n: (n not in has, n))]


def remember(found):
    """Nothing to keep: an entry in the menu is there whether it runs or not."""


def where(names):
    """The same: nothing has to be looked for."""
    return {}


def about(names):
    has = entries()
    out = {}
    for name in {str(n).lower() for n in names}:
        title, icon = has.get(name, ('', '', False))[:2]
        out[name] = {'title': title[:80], 'icon': _icon(icon)}
    return out
