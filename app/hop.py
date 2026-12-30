"""The first hop: a tunnel to Cloudflare that the exits are reached through.

    programs -> Relay's worker -> [this] -> the exit -> the site

For a line that blocks the exits' own addresses, or lets a connection to
them open and then swallows what is sent up it. The line sees one Cloudflare
address; the TLS to the exit, its certificate and the account's password
travel inside, end to end, exactly as they do without it. Cloudflare sees
which exit is dialled and nothing past that.

Relay does not speak WARP itself. It runs `first-hop` - the unmodified
release of Aether, a program of its own under the AGPL, the way it runs
sing-box - and the worker dials through the SOCKS5 port that comes up, as it
does through a proxy of the person's own (VIA in core/ovpn-proxy.py).

What was measured, on a home line in Iran on 2026-12-30, and is why this is
written the way it is:

  - WireGuard came up in 11 s the first time and in 1 s when it went back to
    the gateway it had. Without a disguise it never did; "balanced" always.
  - MASQUE, over UDP and TCP alike, never came up: the addresses it uses
    (162.159.198.x, .199.x) take a connection and answer nothing said on it.
    On another line it may well be the other way round, so all three are
    here and the line decides.
  - Two copies running on one key put each other out within a minute:
    Cloudflare keeps one address per key. One process per key, always.
  - The port listens from the first moment and answers nobody until the
    tunnel is up. An open port says nothing; an answer does.
  - By Prague over TCP, 5 sessions of 8 went bad within seconds: a new
    connection to anywhere but Cloudflare waited 15 to 20 s. By Frankfurt
    over WireGuard, 7 of 7 were well. A new session cures it.
"""

import hashlib
import json
import os
import queue
import shutil
import socket
import subprocess
import threading
import time

import engine
import paths

px = engine.px

# How each way is asked for. Everything is spelled out: a choice left open
# is a question on a stdin nobody is at.
CARRIERS = {
    'wg': ('--wg', '--noize', 'balanced'),
    'h3': ('--masque', '--h3', '--noize', 'firewall', '--tls-verify'),
    'h2': ('--masque', '--h2', '--fragment', '--tls-verify'),
}
# Which key each one runs on. The two that share one never run together.
KEY_OF = {'wg': 'wg', 'h3': 'masque', 'h2': 'masque'}
MODES = {'auto': ('wg', 'h3', 'h2'), 'udp': ('wg', 'h3'), 'tcp': ('h2',)}

# The way that worked here before, or WireGuard, is given this long alone
# before the ones on the other key are started beside it.
HEAD_START = 20
# One way's turn while another on the same key waits behind it, and the most
# all of it together may take.
TURN = 18
LIMIT = 75
# One already up that has stopped answering is looking for another gateway by
# itself. This long, and it is started again instead.
GRACE = 5
REGISTER_WAIT = 14

# Asked through the hop. By name: it is looked up at the far end.
CHECK_HOST = 'cp.cloudflare.com'
# Asked for a connection and nothing else, both at once. Not on Cloudflare, and
# that is the point: now and then a session's way out stalls (measured
# 2026-12-30, Prague: 5 of 8), and every new connection then waits 15 to 20 s
# while Cloudflare's own addresses go on answering in 0.1 s.
OUTSIDE = (('8.8.8.8', 443), ('9.9.9.9', 443))
SESSIONS = 3                   # one that is stuck like that is replaced
CHECK_SIZE = 128 << 10

# ERROR_VIRUS_INFECTED, ERROR_VIRUS_DELETED, and a policy (Smart App Control).
BLOCKED = (225, 226, 4551)


class HopError(RuntimeError):
    """What went wrong, with the page's word for it in front."""

    def __init__(self, kind, text):
        self.kind = kind
        super().__init__(f'{kind}: {text}')


def clean_mode(mode):
    return mode if mode in MODES else 'auto'


# -- which network this is ---------------------------------------------------

def _gateway_nt():
    """(address, hardware address) of the router, Relay's own adapter aside."""
    import ctypes
    from ctypes import wintypes

    class Row(ctypes.Structure):
        _fields_ = [(n, wintypes.DWORD) for n in (
            'dest', 'mask', 'policy', 'hop', 'index', 'type', 'proto', 'age',
            'as_', 'metric', 'm2', 'm3', 'm4', 'm5')]

    api = ctypes.windll.iphlpapi
    size = wintypes.ULONG(0)
    api.GetIpForwardTable(None, ctypes.byref(size), False)
    buf = ctypes.create_string_buffer(size.value + 1024)
    size.value = len(buf)
    if api.GetIpForwardTable(buf, ctypes.byref(size), False):
        return None
    count = ctypes.cast(buf, ctypes.POINTER(wintypes.DWORD))[0]
    rows = ctypes.cast(ctypes.byref(buf, 4), ctypes.POINTER(Row))
    best = None
    for i in range(count):
        r = rows[i]
        ip = socket.inet_ntoa(int(r.hop).to_bytes(4, 'little'))
        if r.dest or r.mask or not r.hop or ip.startswith(('198.18.', '198.19.')):
            continue
        if best is None or r.metric < best[0]:
            best = (r.metric, ip, r.hop)
    if not best:
        return None
    mac, n = ctypes.create_string_buffer(8), wintypes.ULONG(6)
    if api.SendARP(best[2], 0, mac, ctypes.byref(n)):
        return best[1], ''
    return best[1], mac.raw[:n.value].hex()


def _gateway_proc():
    with open('/proc/net/route', encoding='ascii') as f:
        rows = [l.split() for l in f.readlines()[1:]]
    found = sorted((int(r[6]), r[2]) for r in rows
                   if len(r) > 7 and r[1] == '00000000' and r[7] == '00000000'
                   and r[2] != '00000000')
    if not found:
        return None
    ip = socket.inet_ntoa(bytes.fromhex(found[0][1])[::-1])
    with open('/proc/net/arp', encoding='ascii') as f:
        for l in f.readlines()[1:]:
            p = l.split()
            if len(p) > 3 and p[0] == ip:
                return ip, p[3].replace(':', '')
    return ip, ''


def line():
    """A short word for the network this machine is on, the same each time it
    is on it. A digest: it is written to disk, and names no router."""
    try:
        got = _gateway_nt() if os.name == 'nt' else _gateway_proc()
    except Exception:
        got = None
    return hashlib.sha256('|'.join(got).encode()).hexdigest()[:12] if got else ''


# -- asking through it -------------------------------------------------------

def _through(port, timeout):
    """A connection to CHECK_HOST:80, by way of the hop."""
    s = socket.create_connection(('127.0.0.1', port), timeout=1)
    try:
        s.settimeout(timeout)
        px.socks5_open(s, CHECK_HOST, 80, f'127.0.0.1:{port}')
        return s
    except OSError:
        s.close()
        raise


def greets(port, timeout=1.5):
    """Whether it answers a SOCKS5 greeting, which it does once the tunnel
    behind it is up and not before."""
    try:
        with socket.create_connection(('127.0.0.1', port), timeout=0.5) as s:
            s.settimeout(timeout)
            s.sendall(b'\x05\x01\x00')
            return px._exactly(s, 2) == b'\x05\x00'
    except OSError:
        return False


def _asked(port, body, timeout):
    try:
        with _through(port, timeout) as s:
            s.sendall((f'{"POST" if body else "GET"} /generate_204 HTTP/1.1\r\n'
                       f'Host: {CHECK_HOST}\r\nConnection: close\r\n'
                       f'Content-Length: {len(body)}\r\n\r\n').encode() + body)
            return px._exactly(s, 9)[:7] == b'HTTP/1.'
    except OSError:
        return False


def answers(port, timeout=5):
    """Whether a new connection through it gets anywhere: out of the other
    side of Cloudflare, where the exits are."""
    got = queue.Queue()

    def ask(host, to):
        try:
            with socket.create_connection(('127.0.0.1', port), 3) as s:
                s.settimeout(timeout)
                px.socks5_open(s, host, to, f'127.0.0.1:{port}')
            got.put(True)
        except OSError:
            got.put(False)
    for at in OUTSIDE:
        threading.Thread(target=ask, args=at, daemon=True).start()
    return any(got.get() for _ in OUTSIDE)


def carries(port, timeout=8):
    """Whether an upload gets through it: answered only once every byte has
    arrived. Twice, for a line that loses one now and then."""
    return any(_asked(port, os.urandom(CHECK_SIZE), timeout) for _ in range(2))


def free_port(prefer=None):
    for port in ([prefer] if prefer else []) + [0]:
        s = socket.socket()
        try:
            if os.name != 'nt':
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            s.bind(('127.0.0.1', int(port)))
            return s.getsockname()[1]
        except OSError:
            continue
        finally:
            s.close()
    raise HopError('first-hop', 'no free port on this PC')


class _Race:
    def __init__(self):
        self.lock = threading.Lock()
        self.over = threading.Event()     # somebody won, or it was called off
        self.go = threading.Event()       # the second lane need not wait more
        self.won = None
        self.said = []
        self.pids = set()

    def call_off(self):
        self.over.set()
        self.go.set()


class Hop:
    """The one process, whichever window started it."""

    def __init__(self, folder=None, exe=None):
        self.dir = folder or os.path.join(paths.STATE_DIR, 'first-hop')
        self._exe = exe
        self.lock = threading.RLock()
        self.fetching = None              # calls off a register() under way
        self.children = {}               # pid -> Popen, the ones started here

    # -- its files --------------------------------------------------------

    @property
    def exe(self):
        return self._exe or paths.first_hop_exe()

    def _path(self, name):
        return os.path.join(self.dir, name)

    def key_file(self, kind):
        """Where the program keeps that key: it takes one name and puts
        `-masque` in the other's itself."""
        return self._path('key.toml' if kind == 'wg' else 'key-masque.toml')

    def _last_file(self, kind):
        root, ext = os.path.splitext(self.key_file(kind))
        return f'{root}-lastconn{ext}'

    def _read(self, name):
        try:
            with open(self._path(name), encoding='utf-8') as f:
                got = json.load(f)
            return got if isinstance(got, dict) else {}
        except (OSError, ValueError):
            return {}

    def _write(self, name, value):
        tmp = self._path(name + '.tmp')
        with open(tmp, 'w', encoding='utf-8') as f:
            json.dump(value, f, indent=1)
        os.replace(tmp, self._path(name))

    # -- the process ------------------------------------------------------

    def record(self):
        """{pid, port, carrier, line} of the one that is up, or {}. Up is the
        process that was started still holding the port it was given: a pid
        alone may be anybody's by now."""
        rec = self._read('running.json')
        try:
            if rec.get('pid') and (px._read_tcp_table().get(int(rec['port']))
                                   == rec['pid']):
                return rec
        except Exception:
            pass
        return {}

    def port(self):
        return self.record().get('port')

    def answering(self, timeout=5):
        port = self.port()
        return bool(port and answers(port, timeout))

    def _argv(self, carrier, port):
        return [self.exe, *CARRIERS[carrier], '-4', '--scan', 'turbo',
                '--quick-reconnect', '--bind', f'127.0.0.1:{port}',
                '--config', self.key_file('wg'), '--log-level', 'info']

    @staticmethod
    def _env():
        # Its settings can all be given in the environment too, and a proxy
        # named there would have it dial through Relay itself.
        return {k: v for k, v in os.environ.items()
                if not k.upper().startswith('AETHER_')
                and k.lower() not in ('http_proxy', 'https_proxy', 'all_proxy')}

    def _run(self, argv, log):
        """Started apart from this window, which may close and leave the
        connection up."""
        flags = 0x08 | 0x200 if os.name == 'nt' else 0   # DETACHED, NEW_GROUP
        if not self.exe:
            raise HopError('first-hop-missing', 'the program for it is not here')
        try:
            with open(self._path(log), 'w', encoding='utf-8') as out:
                child = subprocess.Popen(
                    argv, cwd=self.dir, stdin=subprocess.DEVNULL, stdout=out,
                    stderr=subprocess.STDOUT, creationflags=flags,
                    env=self._env(), start_new_session=os.name != 'nt')
        except OSError as e:
            if getattr(e, 'winerror', None) in BLOCKED:
                raise HopError('first-hop-blocked',
                               f'security software on this PC blocked '
                               f'{os.path.basename(self.exe)}') from e
            raise HopError('first-hop', f'it could not be started ({e})') from e
        self.children[child.pid] = child
        return child

    def _end(self, pid):
        child = self.children.pop(pid, None)
        try:
            if child is not None:
                child.kill()
                child.wait(timeout=5)
            else:
                px.kill(pid)
        except Exception:
            pass

    def _tail(self, log):
        try:
            with open(self._path(log), encoding='utf-8', errors='replace') as f:
                lines = [l.strip() for l in f if l.strip()]
        except OSError:
            return ''
        return lines[-1].split('] ', 1)[-1][:160] if lines else ''

    # -- the key ----------------------------------------------------------

    def registered(self, kind='wg'):
        try:
            return os.path.getsize(self.key_file(kind)) > 0
        except OSError:
            return False

    def _register(self, kind, ways, over):
        """A key of this device's own from Cloudflare, once. Some lines block
        the asking and not the tunnel, so it is asked several ways: through
        whatever already gets out (`ways`), then straight, then straight with
        the name in it cut up or hidden."""
        if self.registered(kind):
            return
        tries = [('--upstream', w) for w in ways] + [
            (), ('--fragment',), ('--ech', 'auto')]
        log, said = f'register-{kind}.out', ''
        for extra in tries:
            if over.is_set():
                raise HopError('cancelled', '')
            child = self._run([self.exe, '--register', kind, '--config',
                               self.key_file('wg'), *extra], log)
            end = time.monotonic() + REGISTER_WAIT
            while child.poll() is None and time.monotonic() < end:
                if over.wait(0.1):
                    break
            self._end(child.pid)
            if self.registered(kind):
                self._keep_private(self.key_file(kind))
                return
            said = self._tail(log) or said
        raise HopError('first-hop-register', said or 'nobody answered')

    @staticmethod
    def _keep_private(path):
        if os.name != 'nt':
            try:
                os.chmod(path, 0o600)
            except OSError:
                pass

    def register(self, ways=()):
        """Both keys, while there is a way out that can fetch them: a line
        that blocks the asking may still carry the tunnel. Called off by an
        ensure(), which fetches the one it needs itself. Raises HopError."""
        with self.lock:
            os.makedirs(self.dir, exist_ok=True)
            over = self.fetching = threading.Event()
            for kind in ('wg', 'masque'):
                self._register(kind, ways, over)

    # -- bringing it up ---------------------------------------------------

    def _lane(self, carriers, ways, here, port, race, first, say):
        """The ways on one key, one after the other, until one carries."""
        try:
            if not first:
                race.go.wait(HEAD_START)
            for i, carrier in enumerate(carriers):
                if race.over.is_set():
                    return
                kind = KEY_OF[carrier]
                if not self.registered(kind):
                    say({'phase': 'hopRegister'})
                    self._register(kind, ways, race.over)
                    say({'phase': 'hop'})
                for session in range(SESSIONS):
                    self._recall(kind, here)
                    at = free_port(port if first and not i else None)
                    child = self._run(self._argv(carrier, at),
                                      f'{carrier}.out')
                    race.pids.add(child.pid)
                    up = self._settles(child, at, race, i + 1 < len(carriers))
                    if up and not race.over.is_set() and not answers(at, 4):
                        # Its way out is stuck, which another session's may
                        # not be. The last one is taken as it is: whatever
                        # OUTSIDE is, it is not everything.
                        race.go.set()
                        if session + 1 < SESSIONS:
                            self._end(child.pid)
                            continue
                    if up:
                        with race.lock:
                            if race.won is None and not race.over.is_set():
                                race.won = (carrier, child.pid, at)
                                race.over.set()
                                return
                    else:
                        race.said.append(
                            f'{carrier}: {self._tail(carrier + ".out")}')
                    self._end(child.pid)
                    break
        except HopError as e:
            race.said.append(e)
        finally:
            if first:
                race.go.set()

    def _settles(self, child, port, race, more):
        end = time.monotonic() + (TURN if more else LIMIT)
        while time.monotonic() < end and child.poll() is None:
            if greets(port):
                return carries(port)
            if race.over.wait(0.2):
                return False
        return False

    def _recall(self, kind, here):
        """The gateway that answered on this network, put where the program
        looks for the last one: 1 s instead of the 11 of a search."""
        try:
            shutil.copyfile(self._path(f'gate-{here}-{kind}.toml'),
                            self._last_file(kind))
        except OSError:
            try:
                os.remove(self._last_file(kind))
            except OSError:
                pass

    def _remember(self, carrier, here):
        if not here:
            return
        kind = KEY_OF[carrier]
        try:
            shutil.copyfile(self._last_file(kind),
                            self._path(f'gate-{here}-{kind}.toml'))
        except OSError:
            pass
        lines = self._read('lines.json')
        lines[here] = {'carrier': carrier, 'at': int(time.time())}
        for old in sorted(lines, key=lambda k: lines[k].get('at', 0))[:-20]:
            lines.pop(old)
            for k in ('wg', 'masque'):
                try:
                    os.remove(self._path(f'gate-{old}-{k}.toml'))
                except OSError:
                    pass
        self._write('lines.json', lines)

    def ensure(self, mode='auto', ways=(), say=None, cancelled=None):
        """Up and carrying: its port. The one that is up when it answers,
        otherwise the first way that does. Raises HopError."""
        say = say or (lambda p: None)
        cancelled = cancelled or threading.Event()
        order = list(MODES[clean_mode(mode)])
        if self.fetching:
            self.fetching.set()
        with self.lock:
            os.makedirs(self.dir, exist_ok=True)
            up = self.record()
            if up and up.get('carrier') in order:
                end = time.monotonic() + GRACE
                while not cancelled.is_set():
                    if answers(up['port'], 3):
                        return up['port']
                    if time.monotonic() > end:
                        break
                    say({'phase': 'hop'})
                    cancelled.wait(0.3)
            port = self._read('running.json').get('port')
            self.stop()
            here = line()
            known = self._read('lines.json').get(here, {}).get('carrier')
            if known in order:
                order.remove(known)
                order.insert(0, known)
            lanes = {}
            for c in order:
                lanes.setdefault(KEY_OF[c], []).append(c)
            say({'phase': 'hop'})
            race = _Race()
            threads = [threading.Thread(
                target=self._lane, daemon=True,
                args=(todo, list(ways), here, port, race, not i, say))
                for i, todo in enumerate(lanes.values())]
            for t in threads:
                t.start()
            end = time.monotonic() + LIMIT
            while any(t.is_alive() for t in threads):
                if (race.over.wait(0.1) or cancelled.is_set()
                        or time.monotonic() > end):
                    break
            race.call_off()
            # Ended here as well as by their own threads: one of those may be
            # waiting on an answer from the process it is about to end.
            for pid in race.pids - {race.won and race.won[1]}:
                self._end(pid)
            for t in threads:
                t.join(timeout=20)
            if race.won and not cancelled.is_set():
                carrier, pid, at = race.won
                self._write('running.json', {
                    'pid': pid, 'port': at, 'carrier': carrier, 'line': here,
                    'since': int(time.time())})
                self._remember(carrier, here)
                return at
            if race.won:
                self._end(race.won[1])
            if cancelled.is_set():
                raise RuntimeError('cancelled')
            self._why(race.said)

    @staticmethod
    def _why(said):
        """The one thing to say about several that failed. A key that could
        not be had is only the reason when no way got past it."""
        said = [s for s in said if getattr(s, 'kind', '') != 'cancelled']
        errors = [s for s in said if isinstance(s, HopError)]
        for kind in ('first-hop-missing', 'first-hop-blocked'):
            for e in errors:
                if e.kind == kind:
                    raise e
        if errors and len(errors) == len(said):
            raise errors[0]
        raise HopError('first-hop', 'nothing answered; '
                       + '; '.join(str(s) for s in said if s not in errors)
                       [:300])

    def stop(self):
        """Down, whoever started it. The port is kept on file: a worker that
        is still up dials that one."""
        with self.lock:
            rec = self.record()
            if rec:
                self._end(rec['pid'])
            kept = self._read('running.json')
            if kept.pop('pid', None):
                self._write('running.json', kept)

    def forget(self):
        """Everything on file, the keys included."""
        with self.lock:
            self.stop()
            shutil.rmtree(self.dir, ignore_errors=True)

    def state(self):
        """What the page draws."""
        rec = self.record()
        return {'has': bool(self.exe), 'up': bool(rec),
                'carrier': rec.get('carrier') or '',
                'registered': self.registered('wg') or self.registered('masque')}
