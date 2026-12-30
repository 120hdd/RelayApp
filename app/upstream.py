"""Which way this app's own requests leave the machine.

Not the traffic it carries for others - that is the worker's - but the
requests it makes for itself: signing in to a provider, fetching a server
list. Settings has one answer to "go out through what" (System, Proxy,
Direct), the same one pinning uses, and this is where the fetchers ask it.

The chosen route is tried first and the others after it. That is the order
both fetchers already had - the system proxy, then around it - with the
person's choice put in front: neither route has measured as the good one
(see windscribe._routes), so a choice that cannot answer must not be the end
of it.
"""

import re
import urllib.parse
import urllib.request

import socksbridge

ROUTES = ('system', 'proxy', 'direct')

# Around whatever proxy this machine is set to. An opener with an empty
# ProxyHandler is how urllib is told "not through that".
_DIRECT = urllib.request.build_opener(urllib.request.ProxyHandler({}))

_choice = {'route': 'system', 'port': None, 'kind': 'http'}

# This app's own proxy, while it is connected: a callable that answers the
# local port the worker listens on, or None. Set by main.py.
_relay = {'port_of': None}


def relay_through(port_of):
    """While Relay is connected, its own requests go through itself first.

    Not left to the system proxy. That one points at Relay only in proxy
    mode; connected as a tunnel it is not set, and a sign-in went straight
    out onto the line - which answered api.nordvpn.com with
    WRONG_VERSION_NUMBER, something in the middle speaking for it. The
    worker listens on its port in every mode, and lets the loopback in
    without the share password, so asking it directly works whichever way
    Relay is connected."""
    _relay['port_of'] = port_of


# The first hop's SOCKS5 port (hop.py), while Settings has it on: a callable
# like the one above, set by main.py. It may take the seconds the hop needs
# to come up.
_hop = {'port_of': None}


def first_hop(port_of):
    _hop['port_of'] = port_of


def _hop_port():
    try:
        return _hop['port_of']() if _hop['port_of'] else None
    except Exception:
        return None


def _relay_port():
    try:
        return _relay['port_of']() if _relay['port_of'] else None
    except Exception:
        return None


def choose(route, port=None, kind='http'):
    """What Settings says, kept for the next request."""
    _choice['route'] = route if route in ROUTES else 'system'
    _choice['port'] = int(port) if port else None
    _choice['kind'] = kind


def _http_port(port):
    """Where to ask for that proxy over HTTP: itself, or for a SOCKS5 one
    the bridge in front of it."""
    if _choice['kind'] == 'socks5' and port == _choice['port'] \
            and port != _relay_port():
        return socksbridge.port_for(port)
    return port


def _through(port):
    proxy = f'http://127.0.0.1:{port}'
    return urllib.request.build_opener(
        urllib.request.ProxyHandler({'http': proxy, 'https': proxy})).open


def openers():
    """[(label, open)] best first, without repeats.

    `open` takes what urllib.request.urlopen takes. The label is for the
    message when every one of them failed, so it can say which way failed how.
    """
    found = urllib.request.getproxies()
    system = [('via the system proxy', urllib.request.urlopen)] \
        if found else []
    direct = [('direct', _DIRECT.open)]

    def same_as(port):
        return any(str(v).rstrip('/').endswith(f':{port}')
                   for v in found.values())

    # Relay itself, first, whenever it is connected - see relay_through.
    relay = []
    port = _relay_port()
    if port:
        relay = [(f'through Relay (127.0.0.1:{port})', _through(port))]
        # The same proxy twice is the same failure twice.
        if same_as(port):
            system = []

    # Then the first hop: a line it is on for is a line that blocks the
    # providers, their sign-ins as much as their servers.
    hop = _hop_port()
    if hop:
        relay.append(('through Cloudflare (127.0.0.1:'
                      f'{socksbridge.port_for(hop)})',
                      _through(socksbridge.port_for(hop))))

    chosen = []
    if _choice['route'] == 'proxy' and _choice['port'] \
            and _choice['port'] != port:
        chosen = [(f"via 127.0.0.1:{_choice['port']}",
                   _through(_http_port(_choice['port'])))]
        if same_as(_choice['port']):
            system = []
    elif _choice['route'] == 'direct':
        return relay + direct + system
    return relay + chosen + system + direct


def ways():
    """[(label, open, at)]: openers(), each with where a connection of one's
    own goes to take that way - (host, port) of an HTTP proxy, None for
    straight out, and False when only the opener can (a SOCKS proxy, or one
    with a password).

    For a caller with hundreds of small questions for one host, who has to
    keep its connections open: urllib closes after every answer."""
    out = []
    for label, opener in openers():
        port = re.search(r'127\.0\.0\.1:(\d+)', label)
        if label == 'direct':
            at = None
        elif port:
            at = ('127.0.0.1', _http_port(int(port.group(1))))
        else:
            at = False
            try:
                found = urllib.parse.urlsplit(
                    urllib.request.getproxies().get('https') or '')
                if (found.scheme in ('http', 'https') and found.hostname
                        and found.port and not found.username):
                    at = (found.hostname, found.port)
            except ValueError:
                pass
        out.append((label, opener, at))
    return out
