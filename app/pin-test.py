#!/usr/bin/env python3
"""Feed the reader the lines Resolve-OvpnRemote.ps1 really prints.

    python app/pin-test.py

Same bargain as sweep-test.py. The window follows a pinning run by reading
the resolver's output, so the two are joined by nothing but the exact wording
of eight lines. Every line below is one of the script's own messages, filled
in - captured from a real run, not invented here. If somebody rewrites one of
them this stops matching and says which, rather than a window that shows an
empty list while the folder quietly fills up.
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import pin                                                   # noqa: E402


OUT = r"""
  Resolve-OvpnRemote
  pins the remote line of an OpenVPN config to a real IP, over DoH

  Resolver
  --------
         using the proxy you named: http://127.0.0.1:10808
         provider: cloudflare (https://cloudflare-dns.com/dns-query)

  Configs (5)
  -----------
  [ ok ] ad-leu.prod.surfshark.com_tcp_62.197.152.133.ovpn  62.197.152.133:1443  reachable
  [ ok ] ad-leu.prod.surfshark.com_tcp_62.197.152.67.ovpn  62.197.152.67:1443  reachable
  [warn] ae-dub.prod.surfshark.com_tcp_146.70.102.205.ovpn  146.70.102.205:1443  NOT reachable
  [ ok ] al-tia.prod.surfshark.com_udp_31.171.154.67.ovpn  31.171.154.67:1194  (udp - not testable)
  [warn] de-fra.prod.surfshark.com: threw away 10.10.34.35 - not a public address
  [fail] de-fra.prod.surfshark.com_tcp.ovpn: could not resolve de-fra.prod.surfshark.com
  [warn] notes.ovpn: no remote line, skipped

  Done
  ----
  [ ok ] 4 file(s) written, 2 skipped
         in: C:\Users\ehsan\ovpn-pin\pinned
         The originals were not touched.
"""

seen = []
p = pin.Pin()
p.state = 'running'
p.out = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'nowhere')
for line in OUT.splitlines():
    p._saw(line, lambda x: seen.append(x))

failed = []


def check(name, got, want):
    if got == want:
        print(f'  ok    {name}')
    else:
        print(f'  FAIL  {name}\n          got  {got!r}\n          want {want!r}')
        failed.append(name)


print('reading what the resolver says')

check('the proxy it used came through',
      [x['via'] for x in seen if x['phase'] == 'route'],
      ['http://127.0.0.1:10808'])
check('the folder count came through',
      [x['total'] for x in seen if x['phase'] == 'resolving'], [5])

rows = p.results
check('one row per file written, plus one per file skipped', len(rows), 6)
check('outcomes', [r['outcome'] for r in rows],
      ['reachable', 'reachable', 'unreachable', 'udp', 'skipped', 'skipped'])
check('addresses', [r['ip'] for r in rows],
      ['62.197.152.133', '62.197.152.67', '146.70.102.205', '31.171.154.67',
       None, None])
check('ports', [r['port'] for r in rows],
      [1443, 1443, 1443, 1194, None, None])

# Two addresses for one hostname is two files and one config's worth of
# progress. A bar that counted files would run past its own total.
check('two files from one config count once',
      [x['done'] for x in seen if x['phase'] == 'result'],
      [1, 1, 2, 3, 4, 5])
check('each file remembers what it was made from',
      [r['source'] for r in rows],
      ['ad-leu.prod.surfshark.com_tcp.ovpn',
       'ad-leu.prod.surfshark.com_tcp.ovpn',
       'ae-dub.prod.surfshark.com_tcp.ovpn',
       'al-tia.prod.surfshark.com_udp.ovpn',
       'de-fra.prod.surfshark.com_tcp.ovpn',
       'notes.ovpn'])
check('why the skipped ones were skipped',
      [r['detail'] for r in rows[4:]],
      ['could not resolve de-fra.prod.surfshark.com',
       'no remote line, skipped'])

# The censor being caught in the act. It is not a file and not a result, so
# it must not land in either.
check('the forged answer was reported and not counted',
      [(x['host'], x['addresses']) for x in seen if x['phase'] == 'forged'],
      [('de-fra.prod.surfshark.com', '10.10.34.35')])

p._finish(lambda x: seen.append(x))
done = seen[-1]
# read counts configs, not files: five went in, six rows came out, and the
# folder was finished either way.
check('the tally at the end',
      (done['written'], done['reachable'], done['unreachable'],
       done['skipped'], done['read'], done['total']),
      (4, 2, 1, 2, 5, 5))


#--------------------------------------------------- and when it will not run

print()
print('the one it refuses to resolve directly')

DIRECT_FAILED = r"""
  Resolve-OvpnRemote
  Resolver
  --------
  [fail] DoH did not answer directly, and -NoProxy says not to look for a proxy. Nothing was resolved. Start your proxy and name it with -Proxy http://127.0.0.1:PORT.
"""

q = pin.Pin()
q.state = 'running'
last = None
for line in DIRECT_FAILED.splitlines():
    said = q._saw(line, lambda x: None)
    if said:
        last = said
check('the reason survives as the error',
      last and last.startswith('DoH did not answer directly'), True)
check('nothing was counted as done', len(q.results), 0)


#------------------------------------------------------ the two answers, said

print()
print('the window always says which route, never lets the script choose')

for route, port, want in [('proxy', 10808, ['-Proxy', 'http://127.0.0.1:10808']),
                          ('proxy', 2080, ['-Proxy', 'http://127.0.0.1:2080']),
                          ('direct', 10808, ['-NoProxy'])]:
    argv = pin.Pin()._argv(r'C:\in', r'C:\out', route, port, 4, True)
    check(f'{route} {port}', [a for a in argv if a in ('-Proxy', '-NoProxy')
                              or a.startswith('http://')],
          want)

check('the reachability check can be turned off',
      '-NoTest' in pin.Pin()._argv(r'C:\in', r'C:\out', 'direct', 0, 4, False),
      True)
check('and is on by default',
      '-NoTest' in pin.Pin()._argv(r'C:\in', r'C:\out', 'direct', 0, 4, True),
      False)

# A path with a space in it goes to Popen as one element of a list, which is
# the whole reason this does not go through Start-Process the way the sweep
# has to. Worth pinning down anyway: it is the failure that is silent.
argv = pin.Pin()._argv(r'C:\Program Files\my configs', r'C:\out', 'direct',
                       0, 4, True)
check('a folder with a space in it stays one argument',
      argv[argv.index('-Path') + 1], r'C:\Program Files\my configs')
check('the resolver writes its cache under the user data folder',
      argv[argv.index('-StateDir') + 1], pin.paths.STATE_DIR)


#------------------------------------------------------------- what is refused

print()
print('what it will not start')

box = os.path.dirname(os.path.abspath(__file__))
kinds = [b['kind'] for b in pin.Pin().blockers(box, box, 'direct', 0, quick=True)]
check('pinning a folder on top of itself', 'same-folder' in kinds, True)
kinds = [b['kind'] for b in pin.Pin().blockers(box, box + 'x', 'direct', 0,
                                               quick=True)]
check('a folder with no configs in it', 'no-configs' in kinds, True)


#------------------------------------------------------------------ the knobs

print()
print('the numbers are cleaned before they are used')

for typed, want in [('10808', 10808), (10808, 10808), ('', 10808),
                    ('0', 10808), ('70000', 10808), ('2080', 2080),
                    (' 7890 ', 7890), (None, 10808), ('abc', 10808)]:
    check(f'port {typed!r}', pin.clean_port(typed), want)
for typed, want in [(4, 4), ('2', 2), (0, 1), (99, 32), (None, 4), ('x', 4)]:
    check(f'addresses per config {typed!r}', pin.clean_max_ips(typed), want)


#------------------------------------------------- Windows' proxy, as written

print()
print("Windows' ProxyServer value, read")

for typed, want in [('127.0.0.1:10809', ('127.0.0.1', 10809)),
                    ('http://127.0.0.1:7890', ('127.0.0.1', 7890)),
                    ('http=1.2.3.4:80;https=127.0.0.1:2080',
                     ('127.0.0.1', 2080)),
                    (':8080', ('127.0.0.1', 8080)),
                    ('nonsense', None), ('', None), (None, None)]:
    check(f'ProxyServer {typed!r}', pin.parse_proxy_server(typed), want)


#-------------------------------------------- which way the app's fetches go

print()
print("the app's own requests: the route chosen goes first")

import urllib.request  # noqa: E402
import upstream  # noqa: E402

real = urllib.request.getproxies
try:
    urllib.request.getproxies = lambda: {'https': 'http://127.0.0.1:10809'}
    upstream.choose('system')
    check('System: the system proxy, then direct',
          [l for l, _ in upstream.openers()],
          ['via the system proxy', 'direct'])
    upstream.choose('proxy', 2080)
    check('Proxy: that port, then the others',
          [l for l, _ in upstream.openers()],
          ['via 127.0.0.1:2080', 'via the system proxy', 'direct'])
    upstream.choose('proxy', 10809)
    check('Proxy on the same port as Windows: asked once',
          [l for l, _ in upstream.openers()],
          ['via 127.0.0.1:10809', 'direct'])
    upstream.choose('direct')
    check('Direct: direct first',
          [l for l, _ in upstream.openers()],
          ['direct', 'via the system proxy'])
    urllib.request.getproxies = lambda: {}
    upstream.choose('system')
    check('System with no proxy set: direct alone',
          [l for l, _ in upstream.openers()], ['direct'])
finally:
    urllib.request.getproxies = real
    upstream.choose('system')


#------------------------------------------ a SOCKS5 proxy of the person's own

print()
print('a proxy that speaks SOCKS5')

import socket  # noqa: E402
import threading  # noqa: E402


def proxy(*speaks, no=False):
    """A proxy that answers in the kinds given, and echoes."""
    srv = socket.create_server(('127.0.0.1', 0))
    asked = []

    def one(conn):
        with conn:
            first = conn.recv(1)
            if first == b'\x05' and 'socks5' in speaks:
                conn.recv(2)
                conn.sendall(b'\x05\0')
                want = conn.recv(300)
                if not want:
                    return
                asked.append(want[5:-2].decode())
                conn.sendall((b'\x05\x04' if no else b'\x05\0')
                             + b'\0\x01' + bytes(6))
            elif first == b'C' and 'http' in speaks:
                asked.append(conn.recv(4096).split(b' ')[1].decode())
                conn.sendall(b'HTTP/1.1 502 no\r\n\r\n' if no
                             else b'HTTP/1.1 200 OK\r\n\r\n')
            elif first == b'\x05' and 'http' in speaks:
                conn.recv(4096)       # an HTTP one waits for the rest
                conn.settimeout(1)
                try:
                    conn.recv(1)
                except OSError:
                    pass
                return
            else:
                return
            if not no:
                conn.sendall(b'echo:' + conn.recv(100))

    def run():
        while True:
            try:
                conn, _ = srv.accept()
            except OSError:
                return
            threading.Thread(target=one, args=(conn,), daemon=True).start()
    threading.Thread(target=run, daemon=True).start()
    return srv.getsockname()[1], asked


socks, socks_asked = proxy('socks5')
http, _ = proxy('http')
mixed, _ = proxy('http', 'socks5')
shut, _ = proxy('http', 'socks5', no=True)
for name, port, kind, want in [
        ('SOCKS5 asked as itself', socks, 'socks5', 'ok'),
        ('HTTP asked as itself', http, 'http', 'ok'),
        ('SOCKS5 taken for HTTP', socks, 'http', 'is-socks5'),
        ('HTTP taken for SOCKS5', http, 'socks5', 'is-http'),
        ('both on one port, as HTTP', mixed, 'http', 'ok'),
        ('both on one port, as SOCKS5', mixed, 'socks5', 'ok'),
        ('one that reaches nothing, as HTTP', shut, 'http', 'refused'),
        ('one that reaches nothing, as SOCKS5', shut, 'socks5', 'refused')]:
    check(name, pin.proxy_answer(port, kind=kind, timeout=2), want)

check('the plan says which kind it is, and what to change',
      [(b['answer'], b['say'].endswith('Change the proxy type to SOCKS5.'))
       for b in pin.Pin().blockers(box, box + 'x', 'proxy', socks)
       if b['kind'] == 'no-proxy'], [('is-socks5', True)])

import socksbridge  # noqa: E402

bridge = socksbridge.port_for(socks)
check('one bridge a proxy', socksbridge.port_for(socks), bridge)
with socket.create_connection(('127.0.0.1', bridge)) as sock:
    sock.sendall(b'CONNECT api.example.com:443 HTTP/1.1\r\n\r\nhello')
    got = b''
    while b'echo:hello' not in got:
        more = sock.recv(100)
        if not more:
            break
        got += more
check('CONNECT through the bridge, and what came with it', got,
      b'HTTP/1.1 200 OK\r\n\r\necho:hello')
check('the proxy was asked for the name', socks_asked[-1], 'api.example.com')
check('a proxy that will not is said over HTTP',
      pin.proxy_answer(socksbridge.port_for(shut), timeout=3), 'refused')

try:
    upstream.choose('proxy', socks, 'socks5')
    check('the fetchers are told the real port, and given the bridge',
          upstream.ways()[0][0::2],
          (f'via 127.0.0.1:{socks}', ('127.0.0.1', bridge)))
finally:
    upstream.choose('system')


print()
print(', '.join(failed) + ' failed' if failed else 'all pass')
raise SystemExit(1 if failed else 0)
