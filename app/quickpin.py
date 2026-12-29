"""Pinning in seconds: a provider's names looked up here, all at once.

NordVPN's list carries each server's address, so its configs arrive pinned.
Surfshark's and Windscribe's carry only names, and until this file every one
of those names went through Resolve-OvpnRemote.ps1 - a PowerShell run, one
config at a time, the better part of a minute for a folder. The lookup itself
is not what costs: measured 2026-12-22, all 142 Surfshark names over
Cloudflare's DoH, 24 at once, in 2.1 s.

The connections are kept open (Line). A new one for every name was most of the
wait: measured 2026-12-29, the 142 names took Google 12.4 s that way and 1.8 s
over twelve connections that stayed.

So this does the lookup and writes the pinned copies itself, in the shape the
script writes them - `<source stem>_<ip>.ovpn` in the pinned folder, a header
naming the host and the address, the remote line swapped for the address -
so nothing downstream can tell the two apart. The script stays: it is still
the way to pin a folder of somebody's own downloads, and the way round when
these lookups cannot get out.

More addresses than one answer gives
------------------------------------
A Surfshark name answers two addresses, but which two depends on who asks:
Cloudflare, Google, and Google asked on behalf of a network in Iran, Germany,
the US or Japan each gave a different pair (de-fra: 12 distinct across six
asks, nl-ams 10, tr-ist 6). Asking more of them is how "more per server" is
had, without touching a single exit: these are questions to two resolvers,
not logins, so the account's limit on logins at once never comes into it.

A Windscribe name is one machine with one address, the same from everywhere
asked, so for it the number is 1 and the extra asks are not made.

Every answer is DoH over TLS, so a forged LAN address is the only lie the
line can tell, and it is dropped (is_global). A wrong public address costs
nothing either: connecting checks the exit's certificate against the name.
"""

import concurrent.futures
import http.client
import ipaddress
import json
import os
import re
import ssl
import threading
import time
import urllib.parse
import urllib.request

import upstream

CLOUDFLARE = 'https://cloudflare-dns.com/dns-query'
GOOGLE = 'https://dns.google/resolve'

# Asked in this order, each only for the names still short of the number
# wanted. The subnets are only "a network in that country", for Google's
# EDNS client-subnet; nothing is sent from them.
SOURCES = (
    ('cloudflare', CLOUDFLARE, None),
    ('google', GOOGLE, None),
    ('google/ir', GOOGLE, '5.160.0.0/16'),
    ('google/de', GOOGLE, '46.4.0.0/16'),
    ('google/us', GOOGLE, '8.8.8.0/24'),
    ('google/jp', GOOGLE, '126.0.0.0/16'),
    ('google/sg', GOOGLE, '101.100.0.0/16'),
    ('google/br', GOOGLE, '177.0.0.0/16'),
)

# Addresses per server, for the names that have more than one.
PER_HOST = 2
PER_HOST_MAX = 10

# How many at once. Google throttles a burst - at 48 wide a third came back
# empty - and twelve kept-open connections are not one.
WIDTH = 12
# Through Relay itself each connection is one more on the exit, and an exit
# that sees many arrive together answers 407 to all of them.
WIDTH_RELAY = 5
TIMEOUT = 8
UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)'

REMOTE = re.compile(r'^([ \t]*remote[ \t]+)(\S+)(.*)$', re.MULTILINE)
IS_IPV4 = re.compile(r'^\d{1,3}(?:\.\d{1,3}){3}$')
# A timed copy ("02.0s-de-fra...") is the same file with a measured time on
# the front - see windscribe.STEM_HEAD.
TIMED = re.compile(r'^\d+\.\d+s-')


class NoAnswer(RuntimeError):
    """Not one name could be looked up - the resolvers are out of reach."""


def clean_per_host(value):
    try:
        n = int(value)
    except (TypeError, ValueError):
        return PER_HOST
    return max(1, min(PER_HOST_MAX, n))


def _url(base, name, subnet):
    query = {'name': name, 'type': 'A'}
    if subnet:
        query['edns_client_subnet'] = subnet
    return f'{base}?{urllib.parse.urlencode(query)}'


HEADERS = {'Accept': 'application/dns-json', 'User-Agent': UA}


def lookup(name, source, timeout=TIMEOUT, routes=None):
    """Public A records for one name from one source. [] when the source
    answered and there are none - the name is gone (NXDOMAIN) or has no
    address - and None when it did not answer at all, which a busy Google
    does. Tried by every way out Settings allows, best first."""
    _label, base, subnet = source
    request = urllib.request.Request(_url(base, name, subnet), headers=HEADERS)
    body = None
    for _way, opener in (routes or upstream.openers()):
        try:
            with opener(request, timeout=timeout) as response:
                body = json.loads(response.read().decode('utf-8', 'replace'))
            break
        except (OSError, ValueError):
            continue
    return _addresses(body)


def _addresses(body):
    if not isinstance(body, dict) or body.get('Status') not in (0, 3):
        return None
    out = []
    for answer in body.get('Answer') or []:
        if answer.get('type') != 1:
            continue
        try:
            address = ipaddress.ip_address(str(answer.get('data')))
        except ValueError:
            continue
        if address.version == 4 and address.is_global:
            out.append(str(address))
    return out


class Line:
    """The resolvers, over connections that stay open between questions: one
    for each thread and resolver. Which way out reaches each resolver is found
    once, before the first name, so a way that is dead costs one wait."""

    def __init__(self, sources=SOURCES, timeout=TIMEOUT):
        self._timeout = timeout
        self._mine = threading.local()
        self._all = []
        self._tls = ssl.create_default_context()
        ways = upstream.ways()
        bases = sorted({s[1] for s in sources})
        tries = [(b, w) for b in bases for w in ways]
        self.way = {}
        if tries:
            with concurrent.futures.ThreadPoolExecutor(len(tries)) as pool:
                for (base, way), ok in zip(tries, pool.map(
                        lambda t: self._answers(*t), tries)):
                    if ok:
                        self.way.setdefault(base, way)
        self.width = WIDTH_RELAY if any(
            w[0].startswith('through Relay') for w in self.way.values()) \
            else WIDTH

    def _answers(self, base, way):
        """Whether this way reaches this resolver, asked of a name that
        always has an address."""
        source = ('', base, None)
        if way[2] is False:
            return bool(lookup('one.one.one.one', source, self._timeout,
                               [way[:2]]))
        link = None
        try:
            link = self._open(base, way)
            return bool(self._get(link, 'one.one.one.one', source))
        except (OSError, ValueError, http.client.HTTPException):
            return False
        finally:
            if link:
                link.close()

    def _open(self, base, way):
        host = urllib.parse.urlsplit(base).hostname
        at = way[2]
        link = http.client.HTTPSConnection(
            *(at or (host, 443)), timeout=self._timeout, context=self._tls)
        if at:
            link.set_tunnel(host, 443)
        return link

    @staticmethod
    def _get(link, name, source):
        url = urllib.parse.urlsplit(_url(source[1], name, source[2]))
        link.request('GET', f'{url.path}?{url.query}', headers=HEADERS)
        with link.getresponse() as response:
            return _addresses(json.loads(
                response.read().decode('utf-8', 'replace')))

    def ask(self, name, source, timeout=None, routes=None):
        """As lookup()."""
        base = source[1]
        way = self.way.get(base)
        if not way:
            return None
        if way[2] is False:
            return lookup(name, source, self._timeout, [way[:2]])
        links = self._mine.__dict__.setdefault('links', {})
        # Twice: a kept connection the other end has closed fails its next
        # question, and that says nothing about the name.
        for _ in range(2):
            try:
                if base not in links:
                    links[base] = self._open(base, way)
                    self._all.append(links[base])
                return self._get(links[base], name, source)
            except (OSError, ValueError, http.client.HTTPException):
                gone = links.pop(base, None)
                if gone:
                    gone.close()
        return None

    def close(self):
        for link in self._all:
            link.close()


def resolve(names, per_host=PER_HOST, timeout=TIMEOUT, sources=SOURCES,
            ask=None):
    """{name: [addresses]} with up to per_host each, and which sources gave
    them: {name: {address: label}}.

    All the names at once, each asking one source after another until it has
    enough. A name a source says has no address is
    not asked of the others: 20 of Windscribe's 389 names are gone, and
    asking each of eight sources about them took half a minute. A name no
    source answers maps to [].
    """
    names = sorted(set(names))
    found = {n: [] for n in names}
    by = {n: {} for n in names}
    line = None
    if ask is None:
        line = Line(sources, timeout)
        if not line.way:
            return found, by
        ask = line.ask

    def fill(name):
        for source in sources:
            if len(found[name]) >= per_host:
                return
            ips = ask(name, source, timeout, None)
            if ips == [] and not found[name]:
                return
            for ip in ips or ():
                if ip not in found[name] and len(found[name]) < per_host:
                    found[name].append(ip)
                    by[name][ip] = source[0]

    try:
        with concurrent.futures.ThreadPoolExecutor(
                line.width if line else WIDTH) as pool:
            list(pool.map(fill, names))
    finally:
        if line:
            line.close()
    return found, by


def _host_of(text):
    m = REMOTE.search(text)
    return m.group(2) if m else None


def pinned_text(text, host, ip, label, when=None):
    """The source config pinned to one address, headed the way
    Resolve-OvpnRemote heads it, so read_config finds the name."""
    when = when or time.strftime('%Y-%m-%d %H:%M')
    body = REMOTE.sub(lambda m: f'{m.group(1)}{ip}{m.group(3)}', text, count=1)
    return (f'# pinned by Relay on {when} - {label} over DoH\n'
            f'#   {host} -> {ip}\n' + body)


def pin_folder(source, out, per_host=PER_HOST, keep=None, **kw):
    """Pin every config in `source` into `out`: up to per_host addresses per
    name, one file each. Additive - a file already in `out` for that name
    and address, timed or not, is left as it is.

    keep, when given, says which source filenames are this provider's.
    """
    try:
        files = sorted(f for f in os.listdir(source) if f.endswith('.ovpn'))
    except OSError as e:
        raise NoAnswer(f'Could not read {source}: {e}')
    if keep:
        files = [f for f in files if keep(f)]

    configs = {}
    for name in files:
        try:
            with open(os.path.join(source, name), encoding='utf-8',
                      errors='replace') as f:
                text = f.read()
        except OSError:
            continue
        host = _host_of(text)
        if host and not IS_IPV4.match(host):
            configs[name] = (host, text)
    if not configs:
        return {'read': 0, 'written': 0, 'kept': 0, 'unresolved': [],
                'out': out}

    found, by = resolve({h for h, _t in configs.values()}, per_host, **kw)
    if not any(found.values()):
        raise NoAnswer('Neither Cloudflare nor Google could be asked over '
                       'DoH from here, so nothing was looked up.')

    os.makedirs(out, exist_ok=True)
    try:
        there = {TIMED.sub('', f) for f in os.listdir(out)}
    except OSError:
        there = set()
    written = kept = failed = 0
    unresolved = []
    when = time.strftime('%Y-%m-%d %H:%M')
    for name, (host, text) in configs.items():
        ips = found.get(host) or []
        if not ips:
            unresolved.append(host)
            continue
        stem = name[:-len('.ovpn')]
        for ip in ips:
            target = f'{stem}_{ip}.ovpn'
            if target in there:
                kept += 1
                continue
            try:
                with open(os.path.join(out, target), 'w', encoding='utf-8',
                          newline='\n') as f:
                    f.write(pinned_text(text, host, ip, by[host][ip], when))
                written += 1
            except OSError:
                failed += 1
    return {'read': len(configs), 'written': written, 'kept': kept,
            'failed': failed, 'unresolved': sorted(set(unresolved)),
            'out': out}
