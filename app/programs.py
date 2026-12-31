"""The programs on this PC, for the rules about them: which run now, what each
calls itself, and its icon.

A rule knows a program by its file name alone (split.normalize_app), so it
still matches after an update moves it. The name in words and the icon are
inside the file, which has to be found first: among what is running, where the
person picked it, or in the lists Windows keeps for its Run box and of what is
installed. A program that is found in none of them is shown by its file name.

Nothing here is sent anywhere, and nothing is started.
"""

import base64
import ctypes
import ctypes.wintypes as w
import json
import os
import struct
import threading
import zlib

import paths

SIZE = 64                    # the icon's side, for a tile of 26 at 200%
KEPT = os.path.join(paths.STATE_DIR, 'programs.json')   # {exe: path}

# Windows' own, which nobody means to route.
NOT_OFFERED = frozenset((
    'system', 'registry', 'smss.exe', 'csrss.exe', 'wininit.exe',
    'services.exe', 'lsass.exe', 'svchost.exe', 'winlogon.exe',
    'fontdrvhost.exe', 'dwm.exe', 'conhost.exe', 'sihost.exe',
    'taskhostw.exe', 'ctfmon.exe', 'runtimebroker.exe', 'dllhost.exe',
    'tasklist.exe', 'searchindexer.exe', 'spoolsv.exe', 'lsaiso.exe',
    'wmiprvse.exe', 'audiodg.exe', 'applicationframehost.exe',
    'textinputhost.exe', 'shellexperiencehost.exe', 'searchhost.exe',
    'startmenuexperiencehost.exe', 'lockapp.exe', 'sing-box.exe', 'gost.exe',
    'first-hop.exe',
))

_lock = threading.Lock()
_about = {}                  # {path: {'title', 'icon'}}, read once


class _Entry(ctypes.Structure):
    _fields_ = [('size', w.DWORD), ('usage', w.DWORD), ('pid', w.DWORD),
                ('heap', ctypes.c_size_t), ('module', w.DWORD),
                ('threads', w.DWORD), ('parent', w.DWORD),
                ('priority', w.LONG), ('flags', w.DWORD),
                ('name', w.WCHAR * 260)]


class _IconInfo(ctypes.Structure):
    _fields_ = [('icon', w.BOOL), ('x', w.DWORD), ('y', w.DWORD),
                ('mask', w.HBITMAP), ('color', w.HBITMAP)]


_ON_WINDOW = ctypes.WINFUNCTYPE(w.BOOL, w.HWND, w.LPARAM)


def _dll(name, **calls):
    lib = ctypes.WinDLL(name, use_last_error=True)
    for call, (gives, takes) in calls.items():
        f = getattr(lib, call)
        f.restype, f.argtypes = gives, takes
    return lib


_k32 = _dll('kernel32',
            CreateToolhelp32Snapshot=(w.HANDLE, (w.DWORD, w.DWORD)),
            Process32FirstW=(w.BOOL, (w.HANDLE, ctypes.POINTER(_Entry))),
            Process32NextW=(w.BOOL, (w.HANDLE, ctypes.POINTER(_Entry))),
            OpenProcess=(w.HANDLE, (w.DWORD, w.BOOL, w.DWORD)),
            QueryFullProcessImageNameW=(w.BOOL, (
                w.HANDLE, w.DWORD, w.LPWSTR, ctypes.POINTER(w.DWORD))),
            CloseHandle=(w.BOOL, (w.HANDLE,)))
_u32 = _dll('user32',
            EnumWindows=(w.BOOL, (_ON_WINDOW, w.LPARAM)),
            IsWindowVisible=(w.BOOL, (w.HWND,)),
            GetWindowTextLengthW=(ctypes.c_int, (w.HWND,)),
            GetWindowThreadProcessId=(w.DWORD, (
                w.HWND, ctypes.POINTER(w.DWORD))),
            PrivateExtractIconsW=(w.UINT, (
                w.LPCWSTR, ctypes.c_int, ctypes.c_int, ctypes.c_int,
                ctypes.POINTER(w.HICON), ctypes.POINTER(w.UINT),
                w.UINT, w.UINT)),
            GetIconInfo=(w.BOOL, (w.HICON, ctypes.POINTER(_IconInfo))),
            DestroyIcon=(w.BOOL, (w.HICON,)),
            GetDC=(w.HDC, (w.HWND,)),
            ReleaseDC=(ctypes.c_int, (w.HWND, w.HDC)))
_g32 = _dll('gdi32',
            GetDIBits=(ctypes.c_int, (
                w.HDC, w.HBITMAP, w.UINT, w.UINT, ctypes.c_void_p,
                ctypes.c_void_p, w.UINT)),
            DeleteObject=(w.BOOL, (w.HANDLE,)))
_ver = _dll('version',
            GetFileVersionInfoSizeW=(w.DWORD, (w.LPCWSTR, ctypes.c_void_p)),
            GetFileVersionInfoW=(w.BOOL, (
                w.LPCWSTR, w.DWORD, w.DWORD, ctypes.c_void_p)),
            VerQueryValueW=(w.BOOL, (
                ctypes.c_void_p, w.LPCWSTR, ctypes.POINTER(ctypes.c_void_p),
                ctypes.POINTER(w.UINT))))


# -- what runs ----------------------------------------------------------------

def _processes():
    """{pid: exe name}, everybody's."""
    out = {}
    snap = _k32.CreateToolhelp32Snapshot(2, 0)
    if not snap or snap == w.HANDLE(-1).value:
        return out
    try:
        entry = _Entry(size=ctypes.sizeof(_Entry))
        more = _k32.Process32FirstW(snap, ctypes.byref(entry))
        while more:
            out[entry.pid] = entry.name.lower()
            more = _k32.Process32NextW(snap, ctypes.byref(entry))
    finally:
        _k32.CloseHandle(snap)
    return out


def _path_of(pid):
    handle = _k32.OpenProcess(0x1000, False, pid)    # limited query
    if not handle:
        return None
    try:
        text = ctypes.create_unicode_buffer(1024)
        n = w.DWORD(len(text))
        ok = _k32.QueryFullProcessImageNameW(handle, 0, text, ctypes.byref(n))
        return text.value if ok else None
    finally:
        _k32.CloseHandle(handle)


def _with_windows():
    """The processes with a window somebody can see."""
    pids = set()

    @_ON_WINDOW
    def one(hwnd, _):
        if _u32.IsWindowVisible(hwnd) and _u32.GetWindowTextLengthW(hwnd):
            pid = w.DWORD()
            _u32.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
            pids.add(pid.value)
        return True

    _u32.EnumWindows(one, 0)
    return pids


def running():
    """[{'exe', 'open'}]: those with a window open first, each by name."""
    import sys
    skip = NOT_OFFERED | {os.path.basename(sys.executable).lower()}
    seen, front = {}, _with_windows()
    for pid, name in _processes().items():
        if name.endswith('.exe') and name not in skip:
            seen[name] = seen.get(name, False) or pid in front
    return [{'exe': n, 'open': seen[n]}
            for n in sorted(seen, key=lambda n: (not seen[n], n))]


# -- where it is --------------------------------------------------------------

def _kept():
    try:
        with open(KEPT, encoding='utf-8') as f:
            got = json.load(f)
        return {str(k): str(v) for k, v in got.items()}
    except (OSError, ValueError, AttributeError):
        return {}


def remember(found):
    """{exe: path} of programs that have a rule, for when they do not run."""
    with _lock:
        was = _kept()
        now = {**was, **{k.lower(): v for k, v in found.items()}}
        if now == was:
            return
        try:
            with open(KEPT + '.new', 'w', encoding='utf-8') as f:
                json.dump(now, f, ensure_ascii=False, indent=1)
            os.replace(KEPT + '.new', KEPT)
        except OSError:
            pass


def _registered(exe):
    """Where the Run box finds it (App Paths)."""
    import winreg
    key = 'Software\\Microsoft\\Windows\\CurrentVersion\\App Paths\\' + exe
    for root in (winreg.HKEY_CURRENT_USER, winreg.HKEY_LOCAL_MACHINE):
        try:
            path = os.path.expandvars(winreg.QueryValue(root, key)).strip('"')
        except OSError:
            continue
        if os.path.isfile(path):
            return path
    return None


def _installed(names):
    """{exe: path} for those that Windows' list of installed programs shows
    with their own file as the picture."""
    import winreg
    out = {}
    base = 'Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall'
    for root, view in ((winreg.HKEY_CURRENT_USER, 0),
                       (winreg.HKEY_LOCAL_MACHINE, winreg.KEY_WOW64_64KEY),
                       (winreg.HKEY_LOCAL_MACHINE, winreg.KEY_WOW64_32KEY)):
        try:
            top = winreg.OpenKey(root, base, 0, winreg.KEY_READ | view)
        except OSError:
            continue
        with top:
            for i in range(winreg.QueryInfoKey(top)[0]):
                try:
                    with winreg.OpenKey(top, winreg.EnumKey(top, i)) as one:
                        path = str(winreg.QueryValueEx(one, 'DisplayIcon')[0])
                except OSError:
                    continue
                path = os.path.expandvars(path.rsplit(',', 1)[0]).strip(' "')
                name = os.path.basename(path).lower()
                if name in names and name not in out and os.path.isfile(path):
                    out[name] = path
    return out


def where(names):
    """{exe: path} for those that are found."""
    want = {str(n).lower() for n in names}
    out = {}
    for pid, name in _processes().items():
        if name in want and name not in out:
            path = _path_of(pid)
            if path:
                out[name] = path
    kept = _kept()
    for name in want - set(out):
        path = kept.get(name)
        path = path if path and os.path.isfile(path) else _registered(name)
        if path:
            out[name] = path
    left = want - set(out)
    if left:
        out.update(_installed(left))
    return out


# -- what it says of itself ---------------------------------------------------

def _title(path):
    """Its own name for itself, "Google Chrome", or ''."""
    n = _ver.GetFileVersionInfoSizeW(path, None)
    if not n:
        return ''
    data = ctypes.create_string_buffer(n)
    if not _ver.GetFileVersionInfoW(path, 0, n, data):
        return ''
    at, size = ctypes.c_void_p(), w.UINT()

    def ask(what):
        return (_ver.VerQueryValueW(data, what, ctypes.byref(at),
                                    ctypes.byref(size)) and size.value)

    langs = []
    if ask('\\VarFileInfo\\Translation'):
        raw = ctypes.string_at(at, size.value // 4 * 4)
        langs = ['%04x%04x' % pair for pair in struct.iter_unpack('<HH', raw)]
    for lang in langs + ['040904b0', '040904e4']:
        if ask(f'\\StringFileInfo\\{lang}\\FileDescription'):
            text = ctypes.wstring_at(at, size.value).split('\0')[0].strip()
            if text:
                return text[:80]
    return ''


def _png(side, bgra):
    """Rows of BGRA, top one first, as a PNG file."""
    rows = bytearray()
    for y in range(side):
        row = bytearray(bgra[y * side * 4:(y + 1) * side * 4])
        row[0::4], row[2::4] = row[2::4], row[0::4]
        rows += b'\0' + row

    def chunk(kind, body):
        return (struct.pack('>I', len(body)) + kind + body
                + struct.pack('>I', zlib.crc32(kind + body)))

    return (b'\x89PNG\r\n\x1a\n'
            + chunk(b'IHDR', struct.pack('>IIBBBBB', side, side, 8, 6, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress(bytes(rows), 6))
            + chunk(b'IEND', b''))


def _bits(dc, bitmap):
    head = struct.pack('<IiiHHIIiiII', 40, SIZE, -SIZE, 1, 32, 0, 0, 0, 0, 0, 0)
    info = ctypes.create_string_buffer(head, 40 + 12)
    out = ctypes.create_string_buffer(SIZE * SIZE * 4)
    ok = _g32.GetDIBits(dc, bitmap, 0, SIZE, out, info, 0)
    return bytearray(out.raw) if ok else None


def _icon(path):
    """Its icon as a PNG, or None where it has none."""
    got, which = w.HICON(), w.UINT()
    n = _u32.PrivateExtractIconsW(path, 0, SIZE, SIZE, ctypes.byref(got),
                                  ctypes.byref(which), 1, 0)
    if n in (0, 0xFFFFFFFF) or not got.value:
        return None
    parts, dc = _IconInfo(), _u32.GetDC(None)
    try:
        if not _u32.GetIconInfo(got, ctypes.byref(parts)) or not parts.color:
            return None
        color = _bits(dc, parts.color)
        if color is None:
            return None
        if not any(color[3::4]):
            # An icon from before there was an alpha: the mask says what shows.
            mask = _bits(dc, parts.mask)
            if mask is None:
                return None
            color[3::4] = bytes(0 if m else 255 for m in mask[0::4])
        return _png(SIZE, color)
    finally:
        for bitmap in (parts.color, parts.mask):
            if bitmap:
                _g32.DeleteObject(bitmap)
        _u32.ReleaseDC(None, dc)
        _u32.DestroyIcon(got)


def about(names):
    """{exe: {'title', 'icon'}}: '' where the file does not say, or is not
    found. The icon is a data: address the page can show as it is."""
    out = {}
    found = where(names)
    for name in {str(n).lower() for n in names}:
        path = found.get(name)
        if not path:
            out[name] = {'title': '', 'icon': ''}
            continue
        if path not in _about:
            try:
                title = _title(path)
            except Exception:
                title = ''
            try:
                png = _icon(path)
            except Exception:
                png = None
            _about[path] = {
                'title': title,
                'icon': 'data:image/png;base64,'
                        + base64.b64encode(png).decode() if png else ''}
        out[name] = _about[path]
    return out
