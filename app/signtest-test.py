#!/usr/bin/env python3
"""Timing by signing in (signtest.py), against exits made up here.

    python app/signtest-test.py

No network: the ping, the sign-in and the sites are stand-ins. What is held is
what somebody relies on: which servers are asked, what is written down about
them, that Stop keeps what was found, and that an account being refused stops
the run rather than being locked by it.
"""
import os
import sys
import tempfile
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import engine as eng                                         # noqa: E402
import signtest                                              # noqa: E402
import sweep                                                 # noqa: E402

NAMES = ['de-fra.prod.surfshark.com_tcp_192.0.2.1.ovpn',
         'de-fra.prod.surfshark.com_tcp_192.0.2.2.ovpn',
         'nl-ams.prod.surfshark.com_tcp_192.0.2.3.ovpn',
         'fr-par.prod.surfshark.com_tcp_192.0.2.4.ovpn']


class Bare:
    """What signtest asks of an engine, without the rest of one."""
    def __init__(self, folder, names=NAMES):
        self.folder = folder
        self.files = [eng.Server(os.path.join(folder, n), n, None, n[:2],
                                 n[3:6]) for n in names]
        self.cancelled = threading.Event()
        self.signins = eng.SignInBudget(burst=1000, every=0.01)
        self.turned_away, self.saved, self.up = {}, {}, False
        self.vantage, self.asked, self.refuse, self.slow = '', [], False, 0
        self.dead = set()

    servers = lambda self: self.files
    places = lambda self, folder: {s.file: {'country': s.country, 'place': s.city}
                                   for s in self.files}
    running = lambda self: self.up
    # A file that is there: with none, there is no account to sign in with.
    auth_file_for = lambda self, s: self.auth
    auth = __file__
    with_credentials = lambda self, pool: (pool, {self.auth: ('u', 'p')})
    _still = lambda self, kept, path: bool(kept.get(path))
    answered_here = staticmethod(lambda: False)
    reach = lambda self: dict(self.saved)

    def _save_reach(self, found):
        self.saved = dict(found)

    def _ping(self, s, timeout, here):
        if s.file in self.dead:
            raise OSError('timed out')
        return 0.08, s.file.rsplit('_', 1)[1][:-5]

    def ask_exit(self, s, creds, timeout):
        self.asked.append(s.file)
        time.sleep(self.slow)
        if self.refuse:
            raise RuntimeError(eng.REFUSED)
        return 0.4, '192.0.2.9', s.file.split('_')[0]

    said = staticmethod(lambda e: str(e))


def run(names=NAMES, sites=(), scope='all', chosen=(), before=None, stop=None):
    """One whole run: (engine, everything the page was told)."""
    folder = tempfile.mkdtemp()
    for n in NAMES:
        open(os.path.join(folder, n), 'w').write(
            f'client\nremote {n.rsplit("_", 1)[1][:-5]} 1443\n')
    e = Bare(folder, names)
    if before:
        before(e)
    told, over = [], threading.Event()

    def emit(p):
        told.append(p)
        if stop and p['phase'] == 'result':
            t.cancel()
        if p['phase'] == 'finished':
            over.set()
    t = signtest.SignTest()
    t._stop_path = lambda: os.path.join(folder, 'stop')
    started = t.start(e, folder, emit, sites=list(sites), scope=scope,
                      chosen=list(chosen))
    assert started['ok'], started
    assert over.wait(20), 'the run never ended'
    return e, told, t


def results(told):
    return [p for p in told if p['phase'] == 'result']


def test_every_server_is_asked_once_and_written_down():
    e, told, _ = run(before=lambda e: e.dead.add(NAMES[3]))
    assert sorted(e.asked) == sorted(NAMES[:3]), 'the dead one was signed in to'
    rows = {p['name']: p for p in results(told)}
    assert len(rows) == 4 and rows[NAMES[3]]['outcome'] == 'unreachable'
    assert rows[NAMES[0]]['seconds'] == 0.4 and rows[NAMES[0]]['place'] == 'fra'
    assert [p['done'] for p in results(told)] == [1, 2, 3, 4]
    good, bad = e.saved[NAMES[0]], e.saved[NAMES[3]]
    assert good['ok'] and good['ms'] == 80 and good['opened'] == 0.4
    assert good['check'] == 'login'
    assert bad['ok'] is False and bad['ms'] is None
    end = told[-1]
    assert end['worked'] == 3 and end['tested'] == 4 and not end['error']


def test_one_per_location_and_only_what_is_on_offer():
    e, told, t = run(scope='location')
    assert sorted(e.asked) == [NAMES[0], NAMES[3], NAMES[2]]
    plan = t.plan(Bare(e.folder, NAMES[2:]), e.folder, scope='all')
    assert plan['count'] == plan['total'] == 2, 'counted one it cannot open'
    assert plan['drops'] is False
    out = Bare(e.folder)
    out.auth = 'nothing-here'
    assert t.plan(out, e.folder)['count'] == 0
    assert t.blockers(out)[0]['kind'] == 'no-account'


def test_stop_keeps_what_was_found():
    e, told, _ = run(before=lambda e: setattr(e, 'slow', 0.05), stop=True)
    assert told[-1]['cancelled'] and not told[-1]['error']
    assert 1 <= len(e.saved) < 5 and len(e.saved) == len(results(told))


def test_a_refused_account_is_not_asked_for_ever():
    many = [f'de-fra.prod.surfshark.com_tcp_192.0.2.{i}.ovpn' for i in range(60)]
    global NAMES
    keep, NAMES = NAMES, many
    try:
        e, told, _ = run(many, before=lambda e: setattr(e, 'refuse', True))
    finally:
        NAMES = keep
    assert len(e.asked) <= signtest.REFUSALS + signtest.AT_ONCE, len(e.asked)
    assert 'turned away' in told[-1]['error']


def test_a_login_of_minutes_is_renewed_on_the_way():
    s = eng.Server('x', NAMES[0], None, 'de', 'fra')
    t, bought = signtest.SignTest(), []
    t.engine = Bare(tempfile.mkdtemp())
    t.engine.credentials_for = lambda s: bought.append(1) or ('new', 'one')
    s.provider = 'proton'
    creds = {__file__: ('old', 'one')}
    for _ in range(3):
        t._renew(s, creds)
    assert creds[__file__] == ('new', 'one') and len(bought) == 1
    t.renewed['proton'] -= 61
    t._renew(s, creds)
    assert len(bought) == 2


def test_a_connection_is_never_timed_through():
    e, told, t = run()
    e.up = True
    assert t.blockers(e)[0]['kind'] == 'connected'
    e.vantage = 'relay'          # the exits are asked from the server
    assert t.blockers(e) == []

    def connects(e):
        real = e.ask_exit

        def ask(*a):
            e.up = True
            return real(*a)
        e.ask_exit = ask
    e, told, _ = run(before=connects)
    assert 'Relay connected' in told[-1]['error']
    assert results(told), 'lost what was timed before it'


def test_a_site_gets_the_servers_that_opened_it():
    px = signtest.sweep_px()
    seen, where = [], tempfile.mkdtemp()
    fetch, tested = px.fetch, sweep.sitetest_dir

    def fake(way, host, path, timeout):
        seen.append(host)
        good = way.host.startswith(('de', 'nl'))
        return ('200' if good else '403'), {}, b'<html>' + b'x' * 4000, 0.1
    px.fetch, sweep.sitetest_dir = fake, lambda: where
    try:
        e, told, _ = run(sites=['example.com'])
        folder = os.path.join(where, 'example-com')
        kept = sorted(os.listdir(folder))
        assert len(kept) == 3 and all(sweep.base_name(n) in NAMES for n in kept), kept
        assert not any('fr-par' in n for n in kept)
        fr = [p for p in results(told) if p['name'] == NAMES[3]][0]
        assert fr['sites'] == [{'host': 'example.com', 'served': False}]
        # One that stops opening it goes out of the folder.
        signtest.keep_for_site(e.files[0], 'example.com', None)
        assert len(os.listdir(folder)) == 2
    finally:
        px.fetch, sweep.sitetest_dir = fetch, tested
    assert len(seen) == 4


def test_the_owners_table_is_the_one_the_script_writes():
    folder, state = tempfile.mkdtemp(), tempfile.mkdtemp()
    for n in NAMES:
        open(os.path.join(folder, n), 'w').write(
            f'client\nremote {n.rsplit("_", 1)[1][:-5]} 1443\n')
    path, post = sweep.owners_path, signtest._post
    sweep.owners_path = lambda: os.path.join(state, 'owners.tsv')
    signtest._post = lambda url, data=None, wait=20: [
        {'status': 'success', 'query': '192.0.2.1', 'as': 'AS9009 M247 Ltd',
         'asname': 'M247', 'country': 'Germany', 'city': 'Frankfurt\tam Main'},
        {'status': 'success', 'query': '192.0.2.2', 'as': 'AS9009 M247 Ltd',
         'asname': 'M247', 'country': 'Germany', 'city': 'Frankfurt'}]
    try:
        assert sweep.landlords(folder) == ([], 4)
        got = signtest.look_up_owners(folder, pause=0)
        assert got['ok'] and got['asked'] == 4, got
        firms, unknown = sweep.landlords(folder)
        assert [(f['owner'], f['asn'], f['count']) for f in firms] == [
            ('M247', 'AS9009', 2)], firms
        assert unknown == 2 == got['unknown'], (unknown, got)
        signtest._post = lambda *a, **k: 1 / 0
        assert signtest.look_up_owners(folder)['asked'] == 0, 'asked again'
    finally:
        sweep.owners_path, signtest._post = path, post


for name, test in sorted(globals().items()):
    if name.startswith('test_'):
        test()
        print('ok', name[5:].replace('_', ' '))
