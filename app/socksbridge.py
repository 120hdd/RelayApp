"""A SOCKS5 proxy of the person's own, for the parts that only speak HTTP.

urllib and the pinning scripts take an HTTP proxy and nothing else. This is
one, on the loopback, that opens every CONNECT through the SOCKS5 proxy named
in Settings. The connection to the VPN server does not come this way: the
worker speaks SOCKS5 itself (dial in core/ovpn-proxy.py), so closing the
window does not take a connection down with it.
"""

import socket
import threading

_lock = threading.Lock()
_open = {}           # (host, port) of the SOCKS5 proxy -> our port


def port_for(port, host='127.0.0.1'):
    """The local HTTP port that leads to this SOCKS5 proxy. Started the first
    time it is asked for, and there for as long as the app runs."""
    key = (host, int(port))
    with _lock:
        if key not in _open:
            listener = socket.create_server(('127.0.0.1', 0), backlog=64)
            _open[key] = listener.getsockname()[1]
            threading.Thread(target=_serve, args=(listener, key),
                             daemon=True).start()
        return _open[key]


def _serve(listener, proxy):
    while True:
        try:
            client, _ = listener.accept()
        except OSError:
            return
        threading.Thread(target=_one, args=(client, proxy),
                         daemon=True).start()


def _one(client, proxy):
    from engine import px
    far = None
    try:
        client.settimeout(20)
        head = b''
        while b'\r\n\r\n' not in head:
            chunk = client.recv(4096)
            if not chunk or len(head) > 16384:
                return
            head += chunk
        head, _, early = head.partition(b'\r\n\r\n')
        verb, target = (head.split(b'\r\n', 1)[0].decode('latin-1')
                        .split(' ') + [''])[:2]
        host, _, port = target.rpartition(':')
        if verb != 'CONNECT' or not port.isdigit():
            client.sendall(b'HTTP/1.1 501 Only CONNECT\r\n\r\n')
            return
        try:
            far = socket.create_connection(proxy, timeout=20)
            px.socks5_open(far, host.strip('[]'), int(port),
                           f'{proxy[0]}:{proxy[1]}')
        except OSError:
            client.sendall(b'HTTP/1.1 502 The proxy would not\r\n\r\n')
            return
        client.sendall(b'HTTP/1.1 200 OK\r\n\r\n')
        if early:
            far.sendall(early)
        client.settimeout(None)
        far.settimeout(None)
        back = threading.Thread(target=_pipe, args=(far, client), daemon=True)
        back.start()
        _pipe(client, far)
        back.join()
    except OSError:
        pass
    finally:
        client.close()
        if far:
            far.close()


def _pipe(a, b):
    try:
        while True:
            data = a.recv(65536)
            if not data:
                break
            b.sendall(data)
    except OSError:
        pass
    for s in (a, b):
        try:
            s.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
