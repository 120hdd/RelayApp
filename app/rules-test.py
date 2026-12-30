#!/usr/bin/env python3
"""The rules, asked of everything on the desktop that decides by them:
split.py's own Matcher, the worker, and a real sing-box with the config the
adapter would get.

    python app/rules-test.py

What each has to answer is in lists/rule-cases.json, which the phone's core
is held to as well (mobile/core/rules_test.go). sing-box runs on the loopback
with a proxy inbound where the adapter would be, and with both ways out ending
at a stand-in that says which one it was. No adapter, no network.
"""
import concurrent.futures as cf
import gzip
import importlib.util
import json
import os
import select
import shutil
import socket
import ssl
import struct
import subprocess
import sys
import tempfile
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import adlist                                                # noqa: E402
import paths                                                 # noqa: E402
import split                                                 # noqa: E402
import tun                                                   # noqa: E402

if os.name != 'nt':                     # what app/lin puts in place there
    from lin import host, tunnel                             # noqa: E402
    split.normalize_app = host.normalize_app
    tun.build_config = tunnel.build_config
    paths.singbox_exe = lambda: '/usr/lib/relay/sing-box'    # the package's

with open(os.path.join(HERE, '..', 'lists', 'rule-cases.json'), encoding='utf-8') as f:
    TABLE = json.load(f)
WORK = tempfile.mkdtemp(prefix='relay-rules-')
ADS = adlist.parse(open(adlist.CARRIED, 'rb').read())[1]
ELSEWHERE = '203.0.113.9'          # where a case with no address goes
ME = os.path.basename(os.path.realpath(sys.executable)).lower()


def program(word):
    """The program a word of the table stands for."""
    if word == 'torrent':
        return split.torrent_programs()[0]
    return split.normalize_app(word) if word else None


def plan_of(rules, name=program):
    return dict(rules, apps={name(a): act for a, act in
                             (rules.get('apps') or {}).items()})


def load_worker():
    spec = importlib.util.spec_from_file_location(
        'ovpn_proxy', os.path.join(HERE, '..', 'core', 'ovpn-proxy.py'))
    px = importlib.util.module_from_spec(spec)
    sys.modules['ovpn_proxy'] = px
    spec.loader.exec_module(px)
    return px


PX = load_worker()


def wrong(who, one, case, got):
    return f'{who}: {one["say"]}: {json.dumps(case)} got {got}'


def test_the_old_settings_answer_as_they_did():
    for one in TABLE['before']:
        got = split.load({'split': dict(
            one['split'], apps=[program(a) for a in one['split']['apps']])})
        want = split.clean(dict(plan_of(one['desktop']),
                                iranOff=one['split']['iranOff'],
                                iranAdd=one['split']['iranAdd']))[0]
        assert got == want, (one['say'], got, want)
        assert not got['ads'] and got['torrents'] == 'off'
        # What is saved next is read as it is, whatever `split` still says.
        assert split.load({'rules': got, 'split': {'mode': 'only'}}) == got


def test_matcher():
    bad, n = [], 0
    ads = frozenset(ADS)
    for one in TABLE['sets']:
        m = split.Matcher(split.rules(plan_of(one['rules'])), ads)
        for case in one['cases']:
            got = m.decide(case.get('name', ''), case.get('ip', ''),
                           program(case.get('app')))
            n += 1
            if got != case['want']:
                bad.append(wrong('split.py', one, case, got))
    assert not bad, '\n'.join(bad)
    assert n > 60, n


def test_worker():
    bad, asked = [], []
    real = socket.getaddrinfo
    PX.socket.getaddrinfo = lambda *a, **k: asked.append(a[0]) or []
    try:
        for i, one in enumerate(TABLE['sets']):
            path = os.path.join(WORK, f'worker-{i}.json')
            split.write_worker_file(plan_of(one['rules']), path, '192.0.2.1',
                                    leakproof=True, ads=adlist.CARRIED)
            rules = PX.SplitRules(path)
            rules._fresh()
            m = split.Matcher(split.rules(plan_of(one['rules'])), rules.ads)
            for case in one['cases']:
                # A proxy is told a name or an address, never both.
                host = case.get('name') or case['ip']
                want = (m.host(host, program(case.get('app')))
                        if case.get('name') and case.get('ip') else case['want'])
                got = rules.decide(host, program(case.get('app')))
                if got != want:
                    bad.append(wrong('worker', one, case, got))
    finally:
        PX.socket.getaddrinfo = real
    assert not bad, '\n'.join(bad)
    assert not asked, asked


def test_worker_beside_the_adapter():
    """This machine's connections were decided by sing-box. Another device's
    never went by it, so what is blocked is blocked here - and nothing else
    about them changes."""
    plan = {'rest': 'relay', 'ads': True, 'iran': 'line',
            'sites': {'example.com': 'block', 'example.org': 'line'}}
    path = os.path.join(WORK, 'shared.json')
    split.write_worker_file(plan, path, shared=True, ads=adlist.CARRIED)
    rules = PX.SplitRules(path)
    hosts = ('example.com', 'cdn.yektanet.com', 'example.org', 'digikala.com')
    assert [rules.decide(h) for h in hosts] == ['relay'] * 4
    PX._CALLER.lan = True
    try:
        assert [rules.decide(h) for h in hosts] == ['block', 'block', 'relay', 'relay']
    finally:
        PX._CALLER.lan = False
    # Nothing blocked: nothing for the worker to do.
    assert split.write_worker_file({'sites': {'example.org': 'line'}}, path,
                                   shared=True) == {}


# ------------------------------------------------------------- a real sing-box

def serve(fn, kind=socket.SOCK_STREAM):
    s = socket.socket(socket.AF_INET, kind)
    s.bind(('127.0.0.1', 0))
    if kind == socket.SOCK_STREAM:
        s.listen(64)
    threading.Thread(target=fn, args=(s,), daemon=True).start()
    return s.getsockname()[1]


def way_out(word):
    """A SOCKS5 proxy that carries nothing and says who it is."""
    def one(c):
        try:
            c.settimeout(10)
            c.recv(262)
            c.sendall(b'\x05\x00')
            c.recv(512)
            c.sendall(b'\x05\x00\x00\x01' + bytes(6) + word)
            c.recv(4096)
        except OSError:
            pass
        finally:
            c.close()

    def run(s):
        while True:
            c, _ = s.accept()
            threading.Thread(target=one, args=(c,), daemon=True).start()
    return serve(run)


def resolver(answer):
    """A DNS server that gives every name the address answer(name)."""
    def run(s):
        while True:
            try:
                q, who = s.recvfrom(2048)
            except OSError:
                continue
            name, _ = PX.BlockedNames.answer(q)
            end = q.index(b'\0', 12) + 5
            s.sendto(q[:2] + b'\x81\x80\0\1\0\1\0\0\0\0' + q[12:end]
                     + b'\xc0\x0c\0\1\0\1\0\0\0\x3c\0\4'
                     + socket.inet_aton(answer(name)), who)
    return serve(run, socket.SOCK_DGRAM)


THROUGH, STRAIGHT = way_out(b'relay'), way_out(b'line!')
FAR, NEAR = '198.51.100.1', '198.51.100.2'
ASK_FAR = resolver(lambda name: FAR)
# An Iranian site on a foreign CDN: only this line's own answer is Iranian.
IRANIAN = split.iran_lists()[1][-1].partition('/')[0]
assert split.in_iran([IRANIAN])
ASK_NEAR = resolver(lambda name: IRANIAN if name == 'hidden.example' else NEAR)


def free_port(kind=socket.SOCK_STREAM):
    with socket.socket(socket.AF_INET, kind) as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


class Box:
    """sing-box with the adapter's own config, less the adapter."""

    def __init__(self, plan):
        self.port, self.dns = free_port(), free_port(socket.SOCK_DGRAM)
        worker = free_port(socket.SOCK_DGRAM)
        PX.BlockedNames(worker).start()
        r = split.with_ads(split.rules(plan), SET)
        cfg = tun.build_config(worker, split_rules=r, line_resolver='192.0.2.1')
        cfg['log'] = {'level': 'warn'}
        cfg.pop('experimental', None)
        cfg['inbounds'] = [
            {'type': 'mixed', 'listen': '127.0.0.1', 'listen_port': self.port},
            {'type': 'direct', 'tag': 'asked', 'network': 'udp',
             'listen': '127.0.0.1', 'listen_port': self.dns}]
        for rule in cfg['route']['rules']:
            if rule.get('action') == 'hijack-dns':
                rule.clear()
                rule.update(inbound=['asked'], action='hijack-dns')
            # It waits 0.3 s for a name, and a busy PC can take longer to
            # say one here.
            if rule.get('action') == 'sniff':
                rule['timeout'] = '5s'
        cfg['outbounds'] = [
            {'type': 'socks', 'tag': tag, 'server': '127.0.0.1',
             'server_port': port}
            for tag, port in (('proxy', THROUGH), ('direct', STRAIGHT))]
        cfg['dns']['servers'] = [
            s if s['tag'] == 'dns-blocked' else
            {'type': 'udp', 'tag': s['tag'], 'server': '127.0.0.1',
             'server_port': ASK_NEAR if s['tag'] == 'dns-line' else ASK_FAR}
            for s in cfg['dns']['servers']]
        self.dir = tempfile.mkdtemp(dir=WORK)
        path = os.path.join(self.dir, 'config.json')
        with open(path, 'w', encoding='utf-8') as f:
            json.dump(cfg, f)
        self.log = open(os.path.join(self.dir, 'log'), 'w+', encoding='utf-8')
        self.proc = subprocess.Popen(
            [paths.singbox_exe(), 'run', '-c', path, '-D', self.dir],
            stdout=self.log, stderr=self.log,
            creationflags=0x08000000 if os.name == 'nt' else 0)
        for _ in range(200):
            if self.proc.poll() is not None:
                break
            try:
                socket.create_connection(('127.0.0.1', self.port), 1).close()
                return
            except OSError:
                time.sleep(0.05)
        self.log.seek(0)
        raise AssertionError('sing-box did not start: ' + self.log.read()[-2000:])

    def close(self):
        self.proc.kill()
        self.proc.wait()
        self.log.close()

    def decide(self, name, ip):
        """Open a connection the way a browser does and see who answers."""
        hello = ssl.create_default_context()
        hello.check_hostname, hello.verify_mode = False, ssl.CERT_NONE
        out = ssl.MemoryBIO()
        try:
            hello.wrap_bio(ssl.MemoryBIO(), out,
                           server_hostname=name or None).do_handshake()
        except ssl.SSLWantReadError:
            pass
        with socket.create_connection(('127.0.0.1', self.port), 10) as c:
            c.settimeout(10)
            c.sendall(b'\x05\x01\x00')
            c.recv(2)
            c.sendall(b'\x05\x01\x00\x01' + socket.inet_aton(ip or ELSEWHERE)
                      + struct.pack('!H', 443))
            try:
                c.recv(10)
                c.sendall(out.read())
                said = c.recv(5)
            except ConnectionError:
                said = b''
        return {b'relay': 'relay', b'line!': 'line', b'': 'block'}[said]

    def ask(self, name):
        """Who a name is asked of: 'relay', 'line', or 'block' for no such
        name."""
        q = b'\x12\x34\x01\0\0\1\0\0\0\0\0\0' + b''.join(
            bytes([len(p)]) + p.encode() for p in name.split('.')) + b'\0\0\1\0\1'
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.settimeout(10)
            s.sendto(q, ('127.0.0.1', self.dns))
            got = s.recv(2048)
        if got[3] & 15 == 3:
            return 'block'
        assert got[3] & 15 == 0, (name, got)
        return 'relay' if got[-4:] == socket.inet_aton(FAR) else 'line'


SET = os.path.join(WORK, 'ads.json')


def through_a_box(one, word):
    """One set of the table, as the program `word` of it. sing-box finds the
    program by itself, and it is always this one: so this one takes that
    word's place in the rules."""
    name = lambda w: ME if w == word else program(w)
    plan = plan_of(one['rules'], name)
    if word == 'torrent' and word not in (one['rules'].get('apps') or {}):
        plan['apps'][ME] = one['rules']['torrents']
    bad = []
    box = Box(plan)
    try:
        r = split.rules(plan)
        m = split.Matcher(r, frozenset(ADS) if (r or {}).get('ads') else ())
        for case in one['cases']:
            if case.get('app', '') != word:
                continue
            got = box.decide(case.get('name'), case.get('ip'))
            if got != case['want']:
                bad.append(wrong('sing-box', one, case, got))
            if case.get('name') and not word:
                # A lookup is refused, or asked where the connection will go;
                # with the rest going straight, always of the exit.
                want = m.decide(case['name'])
                want = 'relay' if want == 'line' and (
                    not r or r['rest'] == 'line') else want
                got = box.ask(case['name'])
                if got != want:
                    bad.append(wrong('sing-box, lookup', one, case, got))
        if (r or {}).get('smart') and not word:
            if box.ask('hidden.example') != 'line':
                bad.append(f'{one["say"]}: an Iranian answer was not kept')
    finally:
        box.close()
    return bad


def test_sing_box():
    if not paths.singbox_exe():
        print('  (no sing-box here: left out)')
        return
    with open(SET, 'w', encoding='ascii') as f:
        json.dump({'version': 3, 'rules': [{'domain_suffix': ADS}]}, f)
    jobs = [(one, word) for one in TABLE['sets']
            for word in sorted({c.get('app', '') for c in one['cases']})]
    with cf.ThreadPoolExecutor(6) as pool:
        bad = [b for got in pool.map(lambda j: through_a_box(*j), jobs) for b in got]
    assert not bad, '\n'.join(bad)


# ------------------------------------------------------------ the list of ads

def test_the_list_of_ads():
    at, names = adlist.parse(open(adlist.CARRIED, 'rb').read())
    assert at and len(names) >= adlist.AT_LEAST
    keep = {k: getattr(adlist, k) for k in ('KEPT', 'RULE_SET', '_asked')}
    adlist.KEPT = os.path.join(WORK, 'kept', adlist.NAME)
    adlist.RULE_SET = os.path.join(WORK, 'kept', 'ads.json')
    adlist._asked = 0.0
    try:
        assert adlist.current() == adlist.CARRIED
        assert adlist.count() == len(names)
        made = adlist.rule_set()
        with open(made, encoding='ascii') as f:
            assert json.load(f)['rules'][0]['domain_suffix'] == names

        def packed(when, some):
            return gzip.compress(f'# at: {when}\n'.encode() + '\n'.join(some).encode())
        now = int(time.time())
        real, adlist.time.time = adlist.time.time, lambda: at + adlist.FRESH + 60
        try:
            # Cut short, a page in its place, an older one: none is taken.
            for data in (packed(now, names[:500]), b'<html>', packed(at - 1, names)):
                adlist._asked = 0.0
                assert adlist.refresh(get=lambda *a: data) is False
                assert adlist.current() == adlist.CARRIED
            newer = ['new-ad.example'] + names
            assert adlist.refresh(get=lambda *a: packed(at + 9, newer)) is False, \
                'asked again at once'
            adlist._asked = 0.0
            assert adlist.refresh(get=lambda *a: packed(at + 9, newer)) is True
        finally:
            adlist.time.time = real
        assert adlist.current() == adlist.KEPT and adlist.count() == len(newer)
        with open(adlist.RULE_SET, encoding='ascii') as f:
            assert 'new-ad.example' in f.read(200)
    finally:
        for k, v in keep.items():
            setattr(adlist, k, v)


if __name__ == '__main__':
    failed = 0
    try:
        for name, fn in list(globals().items()):
            if name.startswith('test_') and callable(fn):
                began = time.monotonic()
                try:
                    fn()
                    print(f'  ok    {name}  {time.monotonic() - began:.1f}s')
                except AssertionError as e:
                    failed += 1
                    print(f'  FAIL  {name}\n{e}')
    finally:
        shutil.rmtree(WORK, ignore_errors=True)
    raise SystemExit(1 if failed else 0)
