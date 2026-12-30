"""The names of ads and trackers, for the rule that blocks them.

lists/ads.py says whose list it is and how it is made. The app comes with
one, so blocking works from the first connection on a line that lets nothing
be fetched, and a newer one is read from this project's own repository while
it is in use. The phone's half is mobile/core/adlist.go.

Two things read it. The worker (core/ovpn-proxy.py) takes the gzipped file
itself, by the path in its rules; sing-box takes a rule-set of its own, which
is made here from the same file.
"""

import gzip
import json
import os
import threading
import time
import urllib.request

import paths

NAME = 'ads.txt.gz'
CARRIED = os.path.join(paths.LISTS_DIR, NAME)
KEPT = os.path.join(paths.STATE_DIR, NAME)
RULE_SET = os.path.join(paths.STATE_DIR, 'ads.json')

# Fewer than this is a download cut short. lists/ads.py writes no less.
AT_LEAST = 50_000
FRESH = 3 * 24 * 3600.0       # older than this is worth asking for again
REST = 3600.0                 # and one asked for in vain is left as long
MOST = 32 << 20

PLACES = ('https://raw.githubusercontent.com/120hdd/RelayApp/fleet/' + NAME,
          'https://cdn.jsdelivr.net/gh/120hdd/RelayApp@fleet/' + NAME)

_lock = threading.Lock()
_asked = 0.0
_held = {}                    # path -> (stamp, (at, names))


class Bad(ValueError):
    pass


def parse(data):
    """(when it was made, its names) out of the gzipped file."""
    try:
        text = gzip.decompress(data).decode('ascii')
    except (OSError, EOFError, UnicodeDecodeError) as e:
        raise Bad(f'not the ad list: {e}')
    if len(text) > MOST:
        raise Bad('not the ad list: too long')
    at, names = 0, []
    for line in text.splitlines():
        if line.startswith('# at: '):
            at = int(line[6:]) if line[6:].isdigit() else 0
        elif line and line[0] != '#' and '.' in line:
            names.append(line)
    if len(names) < AT_LEAST:
        raise Bad('the ad list is cut short')
    return at, names


def _read(path):
    """parse() of a file, remembered until the file changes. None when it is
    not there or is no list."""
    try:
        st = os.stat(path)
        stamp = (st.st_mtime_ns, st.st_size)
        with _lock:
            held = _held.get(path)
        if held and held[0] == stamp:
            return held[1]
        with open(path, 'rb') as f:
            got = parse(f.read())
    except (OSError, Bad):
        return None
    with _lock:
        _held[path] = (stamp, got)
    return got


def current():
    """The path of the newest list on this machine, None without any."""
    carried, kept = _read(CARRIED), _read(KEPT)
    if kept and (not carried or kept[0] > carried[0]):
        return KEPT
    return CARRIED if carried else None


def count():
    path = current()
    return len(_read(path)[1]) if path else 0


def rule_set():
    """The path of the list as sing-box reads it, written when it is not the
    one in use. sing-box reads it again by itself when it changes. None when
    there is no list or nowhere to write."""
    path = current()
    if not path:
        return None
    at, names = _read(path)
    mark = f'{RULE_SET}.at'
    try:
        with open(mark, encoding='ascii') as f:
            if f.read() == f'{at} {len(names)}' and os.path.exists(RULE_SET):
                return RULE_SET
    except (OSError, ValueError):
        pass
    try:
        os.makedirs(os.path.dirname(RULE_SET), exist_ok=True)
        for where, text in (
                (RULE_SET, json.dumps({'version': 3, 'rules': [
                    {'domain_suffix': names}]}, separators=(',', ':'))),
                (mark, f'{at} {len(names)}')):
            with open(where + '.tmp', 'w', encoding='ascii') as f:
                f.write(text)
            os.replace(where + '.tmp', where)
    except OSError:
        return None
    return RULE_SET


def _get(url, proxy=None, timeout=30):
    """The file, through Relay's own port when there is one, then however
    Windows is set, then straight."""
    ways = []
    if proxy:
        ways.append({'https': proxy, 'http': proxy})
    ways += [None, {}]
    trouble = None
    for way in ways:
        opener = (urllib.request.build_opener() if way is None else
                  urllib.request.build_opener(urllib.request.ProxyHandler(way)))
        try:
            with opener.open(urllib.request.Request(
                    url, headers={'User-Agent': 'Relay'}), timeout=timeout) as r:
                return r.read(MOST)
        except OSError as e:
            trouble = e
    raise OSError(f'could not fetch the ad list: {trouble}')


def refresh(proxy=None, get=_get):
    """Look for a newer list if this one is old. True when one was put in
    use, for the caller to hand on. Takes as long as the line does."""
    global _asked
    path = current()
    at = _read(path)[0] if path else 0
    now = time.time()
    with _lock:
        if now - at < FRESH or (_asked and time.monotonic() - _asked < REST):
            return False
        _asked = time.monotonic()
    for url in PLACES:
        try:
            data = get(url, proxy)
            if parse(data)[0] <= at:
                continue
            os.makedirs(os.path.dirname(KEPT), exist_ok=True)
            with open(KEPT + '.tmp', 'wb') as f:
                f.write(data)
            os.replace(KEPT + '.tmp', KEPT)
        except (OSError, Bad):
            continue
        rule_set()
        return True
    return False
