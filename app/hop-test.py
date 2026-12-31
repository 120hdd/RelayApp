#!/usr/bin/env python3
"""The first hop: the process hop.py runs, against a stand-in for the program,
and what main.Api makes of it. Nothing here leaves this machine.

The stand-in is this file, run with `--fake`: it takes the same command line,
registers or refuses to, and is a SOCKS5 port that answers nobody until it is
"up", the way the real one is.
"""

import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import types


# -- the stand-in ------------------------------------------------------------

def fake(argv):
    plan = json.loads(os.environ['FAKE_HOP'])
    at = {a: argv[i + 1] if i + 1 < len(argv) else ''
          for i, a in enumerate(argv)}
    # A file for each start: several come up at once, and on Windows two that
    # add to one file write over each other.
    os.makedirs(plan['log'], exist_ok=True)
    mine = os.path.join(plan['log'], f'{time.time_ns()}-{os.getpid()}')
    with open(mine, 'w', encoding='utf-8') as f:
        json.dump({'argv': argv, 'pid': os.getpid(),
                   'stdin': sys.stdin.read() if sys.stdin else '',
                   'env': [k for k in os.environ if k.startswith('AETHER_')
                           or k.lower().endswith('_proxy')]}, f)
    os.replace(mine, mine + '.json')
    root = os.path.splitext(at['--config'])[0]

    def key(kind):
        return root + ('.toml' if kind == 'wg' else '-masque.toml')

    if '--register' in argv:
        how = next((a for a in ('--upstream', '--fragment', '--ech')
                    if a in argv), 'plain')
        if how not in plan.get('registers', ['plain']):
            print('[x] api.example answered nothing')
            return 1
        open(key(at['--register']), 'w').write('private = 1\n')
        return 0

    kind = 'wg' if '--wg' in argv else 'masque'
    carrier = 'wg' if '--wg' in argv else 'h2' if '--h2' in argv else 'h3'
    does = plan.get(carrier, 'silent')
    last = key(kind).replace('.toml', '-lastconn.toml')
    if does == 'dies':
        print('[x] no such thing')
        return 1
    host, port = at['--bind'].split(':')
    listener = socket.create_server((host, int(port)))
    # Up, and with no way out but to Cloudflare, for so many starts.
    starts = sum('--wg' in r['argv'] for r in started(plan['log']))
    if does == 'up' and starts <= plan.get('stuck', 0):
        does = 'stuck'
    slow = 0 if os.path.exists(last) else plan.get('search', 0)
    up = time.monotonic() + slow
    if does != 'silent':
        open(last, 'w').write(plan.get('gate', 'gate-1'))
    while True:
        client, _ = listener.accept()
        threading.Thread(target=serve, args=(client, does, up),
                         daemon=True).start()


def started(folder):
    """Every start of the stand-in so far, the first one first."""
    out = []
    for name in sorted(os.listdir(folder)) if os.path.isdir(folder) else []:
        if name.endswith('.json'):
            with open(os.path.join(folder, name), encoding='utf-8') as f:
                out.append(json.load(f))
    return out


def serve(c, does, up):
    c.settimeout(20)
    if does == 'silent' or time.monotonic() < up:
        time.sleep(20)
        return
    c.recv(3)
    c.sendall(b'\x05\x00')
    head = c.recv(5)
    if head[3] == 1:                      # an address: somewhere outside
        c.recv(5)
        if does == 'stuck':
            time.sleep(20)
            return
    else:
        c.recv(head[4] + 2)
    c.sendall(b'\x05\x00\x00\x01' + b'\0' * 6)
    got = b''
    while b'\r\n\r\n' not in got:
        more = c.recv(4096)
        if not more:
            return
        got += more
    head, _, body = got.partition(b'\r\n\r\n')
    size = int(head.split(b'Content-Length: ')[1].split(b'\r\n')[0])
    if does == 'swallows' and size:
        time.sleep(20)
        return
    while len(body) < size:
        body += c.recv(65536)
    c.sendall(b'HTTP/1.1 204 No Content\r\n\r\n')
    c.close()


if '--fake' in sys.argv:
    sys.exit(fake(sys.argv[sys.argv.index('--fake') + 1:]))

import hop                                                     # noqa: E402

HERE = os.path.abspath(__file__)


class Fake(hop.Hop):
    """hop.Hop, with the stand-in for the program."""

    def __init__(self, folder, plan, on='net-1'):
        super().__init__(folder, exe=sys.executable)
        self.plan = dict(plan, log=folder + '.log')
        self.on = on

    def _env(self):
        return dict(super()._env(), FAKE_HOP=json.dumps(self.plan))

    def _run(self, argv, log):
        return super()._run([argv[0], HERE, '--fake', *argv[1:]], log)

    def ran(self, tunnels=True):
        return [r for r in started(self.plan['log']) if ('--register' in r['argv']) != tunnels]


def rig(plan, on='net-1'):
    h = Fake(os.path.join(tempfile.mkdtemp(prefix='hop-test-'), 'hop'), plan)
    h.on = on
    hop.line = lambda: h.on
    return h


def done(*hops):
    for h in hops:
        h.stop()
        for pid in list(h.children):
            h._end(pid)
        shutil.rmtree(os.path.dirname(h.dir), ignore_errors=True)


def alive(pid):
    return hop.px.alive(pid)


def quicker(**kw):
    """The waits, shortened for one test."""
    was = {k: getattr(hop, k) for k in kw}
    for k, v in kw.items():
        setattr(hop, k, v)
    return lambda: [setattr(hop, k, v) for k, v in was.items()]


def fails(fn, kind):
    try:
        fn()
    except hop.HopError as e:
        assert e.kind == kind, (e.kind, str(e))
        return str(e)
    raise AssertionError(f'expected {kind}')


# -- hop.py ------------------------------------------------------------------

def test_comes_up_registers_once_and_is_found_again():
    h = rig({'wg': 'up'})
    said = []
    try:
        port = h.ensure(say=lambda p: said.append(p['phase']))
        assert hop.answers(port) and hop.carries(port)
        assert said == ['hop', 'hopRegister', 'hop'], said
        assert h.record()['carrier'] == 'wg'
        assert len(h.ran(tunnels=False)) == 1
        # Asked again, and by another window over the same folder: the same.
        assert h.ensure() == port and Fake(h.dir, h.plan).ensure() == port
        assert len(h.ran()) == 1, 'a second process on one key'
        # The other window can stop it, and it is really gone.
        pid = h.record()['pid']
        Fake(h.dir, h.plan).stop()
        time.sleep(0.3)
        assert not h.record() and not alive(pid)
        # Up again: no second key, and the same port, which a worker that is
        # still up is dialling.
        assert h.ensure() == port and len(h.ran(tunnels=False)) == 1
    finally:
        done(h)


def test_command_line_leaves_nothing_to_ask():
    os.environ['AETHER_PROTOCOL'] = 'gool'
    os.environ['HTTPS_PROXY'] = 'http://127.0.0.1:1'
    h = rig({'wg': 'up'})
    try:
        h.ensure()
        for r in h.ran() + h.ran(tunnels=False):
            assert r['env'] == [] and r['stdin'] == '', r
        argv = h.ran()[0]['argv']
        for flag in ('--wg', '--noize', '-4', '--scan', '--quick-reconnect',
                     '--bind', '--config'):
            assert flag in argv, (flag, argv)
        assert argv[argv.index('--bind') + 1].startswith('127.0.0.1:')
        for carrier in ('h3', 'h2'):
            assert '--tls-verify' in h._argv(carrier, 1)
    finally:
        del os.environ['AETHER_PROTOCOL'], os.environ['HTTPS_PROXY']
        done(h)


def test_open_port_is_not_up():
    """The port listens from the first moment; only an answer counts."""
    h = rig({'wg': 'up', 'search': 1.5})
    try:
        t = time.monotonic()
        h.ensure()
        assert time.monotonic() - t >= 1.4
    finally:
        done(h)


def test_next_way_when_the_first_is_blocked():
    back = quicker(HEAD_START=0.6, TURN=1.5, LIMIT=20)
    h = rig({'wg': 'silent', 'h3': 'silent', 'h2': 'up'})
    try:
        port = h.ensure()
        assert h.record()['carrier'] == 'h2'
        # What lost is not left running: two on one key put each other out.
        time.sleep(0.3)
        for r in h.ran():
            assert alive(r['pid']) == (r['pid'] == h.record()['pid']), r['argv']
        # Remembered here, so it goes first next time and alone.
        h.stop()
        before = len(h.ran())
        hop.HEAD_START = 10
        h.ensure()
        assert len(h.ran()) == before + 1 and '--h2' in h.ran()[-1]['argv']
        # And not on another network, which starts from the top.
        h.stop()
        h.on = 'net-2'
        h.plan['wg'] = 'up'
        h.ensure()
        assert h.record()['carrier'] == 'wg'
        assert port
    finally:
        back()
        done(h)


def test_one_that_carries_no_upload_is_passed_over():
    """Up, answering, and swallowing what is sent: the thing it is for."""
    back = quicker(HEAD_START=0.3, TURN=30, LIMIT=30)
    carries = hop.carries
    hop.carries = lambda port, timeout=8: carries(port, 0.8)
    h = rig({'wg': 'swallows', 'h3': 'up'})
    try:
        h.ensure()
        assert h.record()['carrier'] == 'h3', h.record()
    finally:
        hop.carries = carries
        back()
        done(h)


def test_one_whose_way_out_is_stuck_is_replaced():
    """It has happened: Cloudflare's own addresses answer through it, and
    nothing else does. The last one is taken as it is."""
    real = hop.answers
    hop.answers = lambda port, timeout=5: real(port, min(timeout, 0.8))
    try:
        for stuck, starts in ((2, 3), (9, 3)):
            h = rig({'wg': 'up', 'stuck': stuck})
            try:
                h.ensure('udp')
                assert h.record()['carrier'] == 'wg'
                assert sum('--wg' in r['argv'] for r in h.ran()) == starts
                assert h.answering() == (stuck < starts)
            finally:
                done(h)
    finally:
        hop.answers = real


def test_mode_keeps_to_its_ways():
    back = quicker(HEAD_START=0.2, TURN=1, LIMIT=1.5)
    h = rig({'wg': 'up', 'h2': 'silent'})
    try:
        fails(lambda: h.ensure('tcp'), 'first-hop')
        assert all('--h2' in r['argv'] for r in h.ran())
        h.ensure('auto')
        assert h.record()['carrier'] == 'wg'
        # Up by a way the new choice does not allow: not kept.
        h.plan['h2'] = 'up'
        h.ensure('tcp')
        assert h.record()['carrier'] == 'h2'
    finally:
        back()
        done(h)


def test_registering_tries_every_way_and_says_which_failed():
    h = rig({'wg': 'up', 'registers': ['--fragment']})
    try:
        h.ensure(ways=['http://127.0.0.1:9'])
        how = [r['argv'] for r in h.ran(tunnels=False)]
        assert '--upstream' in how[0] and '--fragment' in how[2], how
        assert '--upstream' not in how[1] and len(how) == 3, how
    finally:
        done(h)
    h = rig({'wg': 'up', 'registers': []})
    back = quicker(HEAD_START=0.1)
    try:
        said = fails(h.ensure, 'first-hop-register')
        assert 'answered nothing' in said, said
        assert not h.ran(), 'started without a key'
    finally:
        back()
        done(h)


def test_connect_does_not_wait_for_keys_in_the_background():
    h = rig({'wg': 'up', 'registers': ['--ech']})
    began, real = threading.Event(), h._run

    def run(argv, log):
        if '--register' in argv and not began.is_set():
            began.set()
            return subprocess.Popen(
                [sys.executable, '-c', 'import time; time.sleep(30)'])
        return real(argv, log)
    h._run = run
    out = []

    def keys():
        try:
            h.register()
        except hop.HopError as e:
            out.append(e.kind)
    t = threading.Thread(target=keys)
    try:
        t.start()
        began.wait(5)
        start = time.monotonic()
        h.ensure()
        t.join(5)
        assert out == ['cancelled'] and time.monotonic() - start < 8
    finally:
        done(h)


def test_gateway_is_kept_for_each_network():
    h = rig({'wg': 'up', 'gate': 'gate-home'})
    last = h._last_file('wg')
    try:
        h.ensure()
        h.stop()
        h.on, h.plan['gate'] = 'net-2', 'gate-work'
        h.ensure()
        h.stop()
        h.on = 'net-1'
        h._recall('wg', 'net-1')
        assert open(last).read() == 'gate-home'
        # A network never seen has none, rather than the last one's.
        h._recall('wg', 'net-3')
        assert not os.path.exists(last)
    finally:
        done(h)


def test_cancel_is_quick_and_leaves_nothing():
    h = rig({'wg': 'silent', 'h3': 'silent', 'h2': 'silent'})
    stop = threading.Event()
    threading.Timer(1.0, stop.set).start()
    try:
        t = time.monotonic()
        try:
            h.ensure(cancelled=stop)
            raise AssertionError('came up')
        except RuntimeError as e:
            assert str(e) == 'cancelled', e
        assert time.monotonic() - t < 5
        time.sleep(0.3)
        assert not any(alive(r['pid']) for r in h.ran())
    finally:
        done(h)


def test_missing_and_blocked_are_their_own_words():
    h = rig({})
    h._exe = None
    real = hop.paths.first_hop_exe
    hop.paths.first_hop_exe = lambda: None
    try:
        fails(h.ensure, 'first-hop-missing')
    finally:
        hop.paths.first_hop_exe = real
        done(h)

    def refuse(*a, **k):
        e = OSError('virus')
        e.winerror = 225
        raise e
    h, popen = rig({}), subprocess.Popen
    subprocess.Popen = refuse
    try:
        fails(h.ensure, 'first-hop-blocked')
    finally:
        subprocess.Popen = popen
        done(h)


def test_a_record_is_not_believed_over_the_port():
    """The pid of a hop long gone may be anybody's by now."""
    h = rig({'wg': 'up'})
    try:
        os.makedirs(h.dir, exist_ok=True)
        h._write('running.json', {'pid': os.getpid(), 'port': 9, 'carrier': 'wg'})
        assert h.record() == {}
        h.stop()                          # and does not end this process
        assert h.state()['up'] is False
    finally:
        done(h)


def test_line_is_the_same_word_and_no_address():
    import importlib.util
    spec = importlib.util.spec_from_file_location('hop_fresh', hop.__file__)
    fresh = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(fresh)
    a, b = fresh.line(), fresh.line()
    assert a == b and '.' not in a and len(a) in (0, 12), (a, b)


# -- main.Api ----------------------------------------------------------------

import main                                                    # noqa: E402

main.save_settings = lambda settings: None


class Stub:
    """hop.Hop as main.Api sees it."""
    exe = 'first-hop'

    def __init__(self, port=4001):
        self.at, self.up, self.calls, self.fail = port, False, [], None

    def ensure(self, mode='auto', ways=(), say=None, cancelled=None):
        self.calls.append(('ensure', mode))
        if self.fail:
            raise self.fail
        self.up = True
        return self.at

    def port(self):
        return self.at if self.up else None

    def record(self):
        return {'pid': 1, 'port': self.at, 'carrier': 'wg'} if self.up else {}

    def answering(self, timeout=5):
        return self.up

    def stop(self):
        self.calls.append(('stop',))
        self.up = False

    def state(self):
        return {'has': True, 'up': self.up, 'carrier': 'wg', 'registered': True}

    def register(self, ways=()):
        self.calls.append(('register', list(ways)))


def api(**settings):
    a = main.Api()
    a._stop.set()
    a._settings = dict(settings)
    a._hop = Stub()
    a.said = []
    a._emit = lambda name, payload=None: a.said.append((name, payload or {}))
    a._note_health = lambda e: None
    a._look_up_self = lambda: None
    a._ws_watch = lambda result: None
    a._mark_active = lambda *x: None
    a._sync_vantage()
    a._apply_upstream()
    main.accounts.active = lambda provider: None
    return a


def wait(a):
    for _ in range(100):
        if not a._busy:
            return
        time.sleep(0.05)
    raise AssertionError('still busy')


def test_off_changes_nothing():
    a = api()
    assert a._upstream_via() is None and a._engine.vantage is None
    assert a._hop_for_fetch() is None and not a._hop.calls


def test_connect_brings_it_up_and_dials_through_it():
    a = api(firstHop=True)
    seen = {}

    def connect(where, progress, provider=None, only=None, city=None):
        seen['via'] = a._engine.via
        a._engine.exit_info = {'provider': 'surfshark', 'file': 'x.ovpn'}
        return {}
    a._engine.connect = connect
    a._confirm = lambda: None
    a.connect('de')
    wait(a)
    assert seen['via'] == ('127.0.0.1', 4001, 'socks5'), seen
    assert a._engine.exit_info['hop'] == 'wg'
    assert a._engine.exit_info['hopPort'] == 4001
    assert 'Connected' in [n for n, _ in a.said]
    # Straight to the exit for once, when the page asks for that.
    a._hop.calls.clear()
    a.connect('de', 'direct')
    wait(a)
    assert not a._hop.calls


def test_a_hop_that_fails_is_named_and_no_exit_is_asked():
    a = api(firstHop=True)
    a._hop.fail = hop.HopError('first-hop-register', 'nobody answered')
    a._engine.connect = lambda *x, **k: (_ for _ in ()).throw(
        AssertionError('dialled an exit'))
    a._engine.disconnect = lambda quiet=False, hold=False: None
    a.connect('de')
    wait(a)
    name, said = a.said[-1]
    assert name == 'Failed' and said['kind'] == 'first-hop-register', said
    assert not said['hopOffer'], 'offered what is already on'


def test_a_way_out_that_stalled_is_looked_at_once_more():
    """Every server unreachable, and the hop is why: a new one, once."""
    for quiet, says, times in ((True, 'all-refused: 3 timed out', 2),
                               (False, 'all-refused: 3 timed out', 1),
                               (True, 'credentials-refused: 1 of 1', 1)):
        a = api(firstHop=True)
        a._hop.answering = lambda timeout=5: not quiet
        asked = []

        def connect(*x, **k):
            asked.append(a._engine.via)
            raise RuntimeError(says)
        a._engine.connect = connect
        a.connect('il')
        wait(a)
        assert len(asked) == times, (says, quiet, asked)
        assert a.said[-1][0] == 'Failed'


def test_one_thing_in_front_of_the_exits():
    a = api(firstHop=True, relayOn=True, relayHost='192.0.2.1')
    assert not a._hop_on() and a._engine.vantage == 'relay-192.0.2.1'
    a = api(proxyUse='all')
    a.setFirstHop(True)
    assert a._settings['proxyUse'] == 'lookups' and a._hop_on()
    assert a._engine.vantage == main.engine.FIRST_HOP
    a.setPinRoute(use='all')
    assert not a._hop_on() and a._engine.vantage is None


def test_what_fails_behind_it_is_not_the_servers_doing():
    """The verdicts of this line are not asked for through the hop, and no
    server is swapped for one the hop lost."""
    a, asked, given = api(), [], []
    a._engine.running = lambda: None
    a.testReach = lambda code=None: asked.append(code) or {'ok': True}
    a._engine.failures = [('x.ovpn', 'timed out')]
    was = main.proton.known
    main.proton.known = lambda reach, stay, lost, *_: given.append(lost)
    try:
        assert a.testDead()['ok'] and asked == ['dead']
        a._exits_known(main.proton)
        a._settings['firstHop'] = True
        assert a._hop_on()
        assert not a.testDead()['ok'] and asked == ['dead']
        a._exits_known(main.proton)
    finally:
        main.proton.known = was
    assert given == [['x.ovpn'], []], given


def test_turned_on_while_connected_fetches_the_keys():
    a = api()
    a._engine.running = lambda: {'pid': 1}
    got = a.setFirstHop(True, 'tcp')
    time.sleep(0.2)
    assert got['reconnect'] and got['mode'] == 'tcp'
    assert ('register', [f'http://127.0.0.1:{a._engine.port}']) in a._hop.calls
    # The connection that is up is not cut from under anybody.
    assert ('stop',) not in a._hop.calls
    assert not a.setFirstHop(True, 'tcp')['reconnect']


def test_offer_is_for_a_line_that_blocks():
    a = api()
    hop.line = lambda: 'net-1'
    yes = ('all-refused: 6 timed out, 2 filtered', 'all-refused: 1 filtered',
           'all-refused: 4 hung up')
    no = ('all-refused: 6 no internet', 'all-refused: 1 timed out',
          'all-refused: 5 answered 403, 1 filtered', 'all-refused',
          'all-refused: 4 blocked on this PC')
    for said in yes:
        assert a._hop_offer('all-refused', said), said
    for said in no:
        assert not a._hop_offer('all-refused', said), said
    assert not a._hop_offer('credentials-refused', yes[0])
    a.hopNotNow()
    assert not a._hop_offer('all-refused', yes[0])
    hop.line = lambda: 'net-2'
    assert a._hop_offer('all-refused', yes[0]), 'a no is for one network'
    a._settings['relayOn'], a._settings['relayHost'] = True, 'h'
    assert not a._hop_offer('all-refused', yes[0])


def test_upload_that_goes_nowhere_is_offered_the_hop():
    a = api()
    hop.line = lambda: 'net-1'
    a._engine.exit_info = info = {'host': 'x'}
    a._engine.carries_upload = lambda: False
    a._look_at_upload(info)
    assert a.said == [('HopOffer', {'why': 'upload'})]
    a.said.clear()
    a._engine.carries_upload = lambda: True
    a._look_at_upload(info)
    a._engine.carries_upload = lambda: False
    a._look_at_upload(dict(info, hop='wg'))
    assert a.said == []


def up_through_it(a):
    a._engine.expected_up = True
    a._engine.running = lambda: {'pid': 1, 'ip': '192.0.2.1', 'name': 'x',
                                 'since': ''}
    a._engine.exit_info = {'file': 'x.ovpn', 'host': 'x', 'country': 'de',
                           'hop': 'wg', 'hopPort': 4001}
    a._hop.up = True


def test_killed_process_comes_back_under_the_connection():
    a = api(firstHop=True)
    up_through_it(a)
    a._tend_hop()
    assert a._hop.calls == []
    a._hop.up = False
    a._tend_hop()
    assert a._hop.calls == [('ensure', 'auto')] and not a._busy
    assert [n for n, _ in a.said] == ['Progress', 'Connected'], a.said
    # On another port the worker is dialling nobody: the same exit, again.
    a._hop.up, a._hop.at, again = False, 4002, []
    a.connect = lambda code, route=None: again.append(code) or {'ok': True}
    a._tend_hop()
    assert again == ['file:x.ovpn']


def test_quiet_hop_is_not_the_exits_fault():
    a = api(firstHop=True)
    up_through_it(a)
    a._hop.answering = lambda timeout=5: False
    a._engine.exit_health = lambda: {'quiet': 99, 'misses': 99, 'targets': 99}
    a._engine.verify = lambda timeout=10: (_ for _ in ()).throw(OSError())
    a._switch_exit = lambda info: (_ for _ in ()).throw(
        AssertionError('blamed the exit'))
    main.time.sleep, sleep = (lambda s: None), main.time.sleep
    try:
        for _ in range(main.HOP_PATIENCE):
            assert a._check_exit() == 'hop' and not a._hop.calls
            a._exit_wait = 0
        assert a._check_exit() == 'hop'
        assert a._hop.calls == [('ensure', 'auto')]
        # Answering, and the exit still quiet: then it is the exit.
        a._hop.answering = lambda timeout=5: True
        a._switch_exit, a._exit_wait = (lambda info: True), 0
        assert a._check_exit() == 'switched'
    finally:
        main.time.sleep = sleep


def test_stopped_with_disconnect_and_when_nobody_uses_it():
    a = api(firstHop=True)
    up_through_it(a)

    def gone(quiet=False, hold=False):
        a._engine.expected_up, a._engine.exit_info = False, None
        a._engine.running = lambda: None
    a._engine.disconnect = gone
    a._still_held = lambda: ''
    a.disconnect()
    assert a._hop.calls == [('stop',)]
    # Left up by a test: not at once, and not for ever.
    a._hop.up = True
    a._hop.calls.clear()
    a._tend_hop()
    a._tend_hop()
    assert a._hop.calls == []
    a._hop_free -= main.HOP_IDLE + 1
    a._tend_hop()
    assert a._hop.calls == [('stop',)]


def test_sign_ins_go_by_it():
    a = api(firstHop=True)
    port = main.upstream.socksbridge.port_for(4001)
    labels = [w[0] for w in main.upstream.openers()]
    assert labels[0] == f'through Cloudflare (127.0.0.1:{port})', labels
    assert main.upstream.ways()[0][2] == ('127.0.0.1', port)
    # One that will not come up is not waited for by every request.
    a._hop.up, a._hop.fail = False, hop.HopError('first-hop', 'no')
    a._hop.calls.clear()
    main.upstream.openers(), main.upstream.openers()
    assert len(a._hop.calls) == 1
    main.upstream.first_hop(None)


def test_adapter_lets_it_out_in_use_or_not():
    real = main.paths.first_hop_exe
    exe = os.path.abspath('first-hop.exe')
    main.paths.first_hop_exe = lambda: exe
    started = []
    a = api()
    eng = a._engine
    eng.set_system_proxy, eng.route_with = True, 'tun'
    eng.hand_split = lambda adapter=None: None
    eng.tun = types.SimpleNamespace(
        engaged_for=lambda p: False, start=lambda port, **kw: started.append(kw))
    was, main.engine.program_on = main.engine.program_on, lambda port: exe
    try:
        for via in (None, ('127.0.0.1', 4001, 'socks5')):
            eng.via = via
            eng._engage(keep='192.0.2.1')
        assert started[0]['carriers'] == started[1]['carriers'] == [exe]
        # Never Cloudflare's addresses: ordinary sites are behind them too.
        assert started[1]['keep'] == ['192.0.2.1']
        assert exe in main.tun.carriers_of_a_reconnect()
    finally:
        main.engine.program_on = was
        main.paths.first_hop_exe = real


if __name__ == '__main__':
    pick = sys.argv[1:]
    for name, fn in list(globals().items()):
        if name.startswith('test_') and callable(fn) \
                and (not pick or any(p in name for p in pick)):
            t = time.monotonic()
            fn()
            print(f'ok  {name}  {time.monotonic() - t:.1f}s', flush=True)
    print('all passed', flush=True)
    os._exit(0)
