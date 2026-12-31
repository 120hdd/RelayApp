#!/usr/bin/env python3
"""Whether an exit is called by its name, on lines that do different things
to a name (NAMED_EXITS in ovpn-proxy.py; mobile/core/sayname_test.go asks the
same of the phone).

    python core/windscribe-name-test.py

A real TLS server on this machine stands in for Windscribe's. Nothing goes on
the wire. The keys below belong to nobody and open nothing: they are for that
server only, and its root is trusted by this file only.
"""

import importlib.util
import os
import socket
import ssl
import struct
import sys
import tempfile
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location(
    'ovpn_proxy', os.path.join(HERE, 'ovpn-proxy.py'))
px = importlib.util.module_from_spec(spec)
spec.loader.exec_module(px)

ROOT_PEM = """\
-----BEGIN CERTIFICATE-----
MIIBXTCCAQOgAwIBAgIBATAKBggqhkjOPQQDAjAVMRMwEQYDVQQDDApSZWxheSB0
ZXN0MCAXDTI2MDEwMTAwMDAwMFoYDzIxMjYwMTAxMDAwMDAwWjAVMRMwEQYDVQQD
DApSZWxheSB0ZXN0MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEVAAVMgbINx2q
PUYLK9rIhtUfSybpFxXweN71wN5+dQVfOgesUY08bLaG67Z5SP1SlrqDScD8BO+v
0UWUjDK0f6NCMEAwDwYDVR0TAQH/BAUwAwEB/zAOBgNVHQ8BAf8EBAMCAQYwHQYD
VR0OBBYEFDrCPhV8F5ia3a4lqahJdOkRTTXUMAoGCCqGSM49BAMCA0gAMEUCIFpS
A3b5KWAdJNLZgfAoMVu7oS7c28pqMfpERf634IQRAiEApcv0pK9RCXBqv7nBZ9+g
KcOTMlJem1Qe79sLfEcCSiU=
-----END CERTIFICATE-----
"""
THEIRS = """\
-----BEGIN PRIVATE KEY-----
MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgWABgS0eUB6rzyqwm
pA9zfuKilPYd6cVTD1GI89CLxGChRANCAASI1/EIhX9AGAVfTLXThiCxvDP0E1L6
Tvrid9Nd6Ctw8W3+iCg4rj/OlaoreuLiD6+1c2luoXaWaROx7YgnvTmK
-----END PRIVATE KEY-----
-----BEGIN CERTIFICATE-----
MIIBYzCCAQmgAwIBAgIBAjAKBggqhkjOPQQDAjAVMRMwEQYDVQQDDApSZWxheSB0
ZXN0MCAXDTI2MDEwMTAwMDAwMFoYDzIxMjYwMTAxMDAwMDAwWjAcMRowGAYDVQQD
DBEqLnRvdGFsbHlhY2RuLmNvbTBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABIjX
8QiFf0AYBV9MtdOGILG8M/QTUvpO+uJ3013oK3Dxbf6IKDiuP86Vqit64uIPr7Vz
aW6hdpZpE7HtiCe9OYqjQTA/MBwGA1UdEQQVMBOCESoudG90YWxseWFjZG4uY29t
MB8GA1UdIwQYMBaAFDrCPhV8F5ia3a4lqahJdOkRTTXUMAoGCCqGSM49BAMCA0gA
MEUCIBnAodilCSwRjWLHdXrhAKsLr2YhJhu7KvoxERYo60orAiEAg4h6ihxW+Brs
oiq8dJY78n4IhuG0TFL/vUy2ubAkh5Y=
-----END CERTIFICATE-----
"""
ANOTHERS = """\
-----BEGIN PRIVATE KEY-----
MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgvq9ltsv9LMPjOGAH
2KMXhVoJOzvjlr0JGUGmLJHLLs+hRANCAAT65blQUjar2ZVdgMiA8A1ODrJU14rQ
gdOMzFdz5hTCQ8LyQLAFAQlSTp/SI/D+ZzCNHOwZqd2QexsR/9Zm9CnR
-----END PRIVATE KEY-----
-----BEGIN CERTIFICATE-----
MIIBajCCARGgAwIBAgIBAzAKBggqhkjOPQQDAjAVMRMwEQYDVQQDDApSZWxheSB0
ZXN0MCAXDTI2MDEwMTAwMDAwMFoYDzIxMjYwMTAxMDAwMDAwWjAgMR4wHAYDVQQD
DBVzb21lYm9keS5lbHNlLmV4YW1wbGUwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNC
AAT65blQUjar2ZVdgMiA8A1ODrJU14rQgdOMzFdz5hTCQ8LyQLAFAQlSTp/SI/D+
ZzCNHOwZqd2QexsR/9Zm9CnRo0UwQzAgBgNVHREEGTAXghVzb21lYm9keS5lbHNl
LmV4YW1wbGUwHwYDVR0jBBgwFoAUOsI+FXwXmJrdriWpqEl06RFNNdQwCgYIKoZI
zj0EAwIDRwAwRAIgXheqR4IVAx2ISuy9nLLirpwsyTrF5+R9f8jBn2ufSEsCIBle
X0+mDvxtQKGa8ozoXSk8qEp065cVMtkw+m9KJQ/M
-----END CERTIFICATE-----
"""

HOST = 'nl-024.totallyacdn.com'
CARRIES, CUTS = px.LineNames.CARRIES, px.LineNames.CUTS
failed = []


def check(name, ok, got=''):
    print(f"  {'ok  ' if ok else 'FAIL'}  {name}" + ('' if ok else f': {got!r}'))
    if not ok:
        failed.append(name)


class Server:
    """An exit, and the line in front of it: `does` is what happens to a
    handshake with the name in it."""

    def __init__(self, folder, does='lets', pem=THEIRS, slow=0.0):
        self.does, self.slow = does, slow
        self.said, self.spoke = [], 0
        path = os.path.join(folder, 'exit.pem')
        with open(path, 'w', encoding='ascii') as f:
            f.write(pem)
        self.ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self.ctx.load_cert_chain(path)
        self.sock = socket.socket()
        self.sock.bind(('127.0.0.1', 0))
        self.sock.listen(16)
        self.port = self.sock.getsockname()[1]
        threading.Thread(target=self.accept, daemon=True).start()
        px.line_names = px.LineNames()

    def accept(self):
        while True:
            try:
                conn, _ = self.sock.accept()
            except OSError:
                return
            threading.Thread(target=self.serve, args=(conn,), daemon=True).start()

    def serve(self, conn):
        try:
            hello = conn.recv(5, socket.MSG_PEEK)
            whole = 5 + int.from_bytes(hello[3:5], 'big')
            while len(hello) < whole:
                hello = conn.recv(whole, socket.MSG_PEEK)
            named = HOST.split('.', 1)[1].encode() in hello
            self.said.append('named' if named else 'bare')
            if named or self.does == 'down':
                if self.does == 'hangs up':
                    conn.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER,
                                    struct.pack('hh' if os.name == 'nt' else 'ii', 1, 0))
                    return conn.close()
                if self.does == 'a page':
                    conn.recv(whole)
                    conn.sendall(b'HTTP/1.1 302 found\r\nLocation: '
                                 b'http://10.10.34.35:80\r\n\r\n')
                    return conn.close()
                if self.does in ('silence', 'down'):
                    while conn.recv(4096):
                        pass
                    return conn.close()
                time.sleep(self.slow)
            tls = self.ctx.wrap_socket(conn, server_side=True)
            if tls.recv(100):
                self.spoke += 1
        except (OSError, ValueError):
            pass

    def exit(self, bind=None):
        e = px.Exit('127.0.0.1', self.port, HOST, 'u', 'p', bind=bind)
        e.ctx.load_verify_locations(cadata=ROOT_PEM)
        return e

    def dial(self, timeout=4, bind=None):
        began = time.monotonic()
        tls = self.exit(bind).connect(timeout)
        kept = tls.gettimeout()
        tls.close()
        return time.monotonic() - began, kept

    def says(self, at='127.0.0.1'):
        return px.line_names.ask((at, None))[0]


def until(what, is_so, patience=6):
    end = time.monotonic() + patience
    while time.monotonic() < end:
        if is_so():
            return check(what, True)
        time.sleep(0.02)
    check(what, False, 'never happened')


def main():
    folder = tempfile.TemporaryDirectory()
    tmp = folder.name
    px.STATE_PATH = os.path.join(tmp, 'proxy.state')
    px.log = lambda *a: None
    px.NAMED_WAIT = 1.6

    print('a line that lets the name by')
    check('nothing is known before the first', px.last_name_sent() is None)
    s = Server(tmp)
    took, kept = s.dial()
    s.dial()
    check('the name is said, each time', s.said == ['named', 'named'], s.said)
    check('the connection keeps the timeout it was asked for', kept == 4, kept)
    check('it still takes plain requests', s.exit().connect_only is False)
    check('the phone file starts on it', px.last_name_sent() is True)

    for how in ('hangs up', 'a page'):
        print(f'a line that cuts the name: {how}')
        s = Server(tmp, how)
        took, kept = s.dial()
        check('nobody waits for it', took < px.SECOND_ASK[0], took)
        check('the timeout is kept here too', kept == 4, kept)
        s.dial()
        check('without it, and remembered', s.said == ['named', 'bare', 'bare'], s.said)
        check('the phone file starts on that', px.last_name_sent() is False)
        s.said.clear()
        if os.name == 'nt' or sys.platform.startswith('linux'):
            s.dial(bind='127.0.0.2')
            check('another line finds out for itself', s.said == ['named', 'bare'], s.said)

    print('a line that swallows the name')
    s = Server(tmp, 'silence')
    took, _ = s.dial()
    check('the second handshake is the connection', took < 1.2, took)
    check('and it is not called cut before its time', s.says() is None, s.says())
    until('then it is', lambda: s.says() == CUTS)
    s.said.clear()
    took, _ = s.dial()
    check('the next goes straight in', took < 0.3 and s.said == ['bare'], (took, s.said))

    print('a slow line is not one that cuts')
    s = Server(tmp, 'slow', slow=1.1)
    s.dial()
    until('the late answer counts', lambda: s.says() == CARRIES)
    s = Server(tmp, 'slow', slow=0.9)
    tls = s.exit().connect(4)
    tls.sendall(b'CONNECT')
    time.sleep(0.8)
    check('the loser of the two says nothing', s.spoke == 1 and s.said == ['named', 'bare'],
          (s.spoke, s.said))
    tls.close()

    print('the name is tried again')
    px.NAME_AGAIN = (0.05, 3600)
    s = Server(tmp, 'hangs up')
    s.dial()
    time.sleep(0.1)
    s.does, s.slow = 'slow', 0.7
    took, _ = s.dial()
    check('behind the connection, not in front of it', took < 0.4, took)
    until('and is used again once it gets by', lambda: s.says() == CARRIES)
    check('that try signs in to nothing', s.spoke == 0, s.spoke)
    px.NAME_AGAIN = (300, 900, 3600)

    print('what says nothing about the line')
    s = Server(tmp)
    s.dial()
    s.does = 'hangs up'
    s.dial()
    check('one failure where names carried', s.says() == CARRIES)
    s.dial()
    check('...but two in a row do', s.says() == CUTS)
    s = Server(tmp, 'down')
    began = time.monotonic()
    try:
        s.dial(1.2)
        why = ''
    except OSError as e:
        why = str(e)
    took = time.monotonic() - began
    check('a server that is down is given up on in time',
          why.startswith('filtered here') and took < 2.4, (why, took))
    time.sleep(1.5)
    check('and is not taken for a cut name', s.says() is None, s.says())
    s = Server(tmp, pem=ANOTHERS)
    try:
        s.dial()
        refused = False
    except ssl.SSLCertVerificationError:
        refused = True
    check('a wrong certificate is refused, not asked around',
          refused and s.said == ['named'] and s.says() is None, s.said)

    print()
    print(f'{len(failed)} failed' if failed else 'all of it')
    return 1 if failed else 0


if __name__ == '__main__':
    sys.exit(main())
