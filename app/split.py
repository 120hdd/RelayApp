"""The rules: what happens to a connection. It goes through the exit, it goes
straight out by this machine's own line, or it does not go at all.

Each program and each site can have a rule of its own, and everything without
one does what the rest does. There is no order to get right. What is asked,
and the first of these that has an answer gives it:

  1  the program is blocked
  2  the site is blocked
  3  the name is on the list of ads and trackers (adlist.py), unless the site
     has a rule of its own
  4  the program's rule
  5  the site's rule
  6  Iranian sites: Iran's registered address ranges and the domains of
     Iranian services, read from lists/ at the top of the repo, the same
     files the phone embeds
  7  the rest

Between two rules for sites the closer one wins: a.example.com over
example.com, a /24 over the /8 around it, a name over an address. So .ir can
go straight and one site of it through the exit. The torrent clients in
lists/torrent-programs.txt are programs with one rule between them.

mobile/core/rules.go is the phone's half and says why the order is what it is.
lists/rule-cases.json is what both have to answer alike: change it first.

Who carries the rules depends on how Windows is routed, because the two
ways see different things:

  tun     sing-box sees every connection: its program, its address, and -
          by sniffing the first packet - its name. It gets every rule.
  proxy   the worker sees what proxy-aware programs hand it: a name or an
          address, and the program that opened the socket. It gets every
          rule too, but a program that ignores the proxy setting never
          reaches it, and a name is matched as a name - looking every one
          up to compare its address would send the whole browsing history
          to this line's resolver.

Never both at once: in tun mode the worker is told there are none, so a
connection sing-box already decided is not decided again by something that
can see less of it. This module is what both are built from, so they agree.
"""

import bisect
import ipaddress
import json
import os
import re

import paths

# What a rule does. 'off' is a rule that is kept and not in use.
ACTS = ('relay', 'line', 'block', 'off')

LISTS_DIR = paths.LISTS_DIR
WORKER_FILE = os.path.join(paths.STATE_DIR, 'split.json')


class Invalid(ValueError):
    pass


def _punycode_label(label):
    if all(ord(c) < 128 for c in label):
        return label
    # Raw RFC 3492, no IDNA mapping: what the phone's core does, so the two
    # spell every name the same way.
    return 'xn--' + label.lower().encode('punycode').decode('ascii')


def _valid_label(label):
    if not label or len(label) > 63 or label[0] == '-' or label[-1] == '-':
        return False
    return all(c.isascii() and (c.isalnum() or c in '-_') for c in label)


def normalize(text):
    """What somebody typed or pasted, in the one form a rule is kept in.

    The same answers as NormalizeSplitEntry in mobile/core/split.go:

        https://WWW.Digikala.com/x?y  ->  www.digikala.com
        *.digikala.com, .digikala.com ->  digikala.com
        digikala.com:443              ->  digikala.com
        5.6.7.8/16                    ->  5.6.0.0/16

    IPv6 is refused: nothing here carries it, so a rule for it never matches.
    """
    s = str(text or '').strip().lower()
    if not s:
        raise Invalid('empty')
    if '/' in s:
        try:
            net = ipaddress.ip_network(s, strict=False)
        except ValueError:
            net = None
        if net is not None:
            if net.version != 4:
                raise Invalid(f'{text!r} is IPv6, which is not carried')
            return str(net)
    if '://' in s:
        s = s.split('://', 1)[1]
    for sep in '/?#':
        s = s.split(sep, 1)[0]
    s = s.rsplit('@', 1)[-1]
    if s.startswith('['):
        s = s[1:].split(']', 1)[0]
    elif s.count(':') == 1:
        host, port = s.split(':')
        if port.isdigit():
            s = host
    try:
        addr = ipaddress.ip_address(s)
    except ValueError:
        addr = None
    if addr is not None:
        if addr.version == 6:
            if addr.ipv4_mapped is None:
                raise Invalid(f'{text!r} is IPv6, which is not carried')
            addr = addr.ipv4_mapped
        return str(addr)
    s = s.lstrip('*').strip('.')
    if not s:
        raise Invalid(f'{text!r} is not a domain or an address')
    try:
        labels = [_punycode_label(l) for l in s.split('.')]
    except UnicodeError:
        raise Invalid(f'{text!r} is not a domain or an address')
    name = '.'.join(labels)
    if len(name) > 253:
        raise Invalid(f'{text!r} is longer than a domain can be')
    if not all(_valid_label(l) for l in labels):
        raise Invalid(f'{text!r} is not a domain or an address')
    return name


def normalize_app(text):
    """A program as a rule names it: the exe's file name, lowercased.

    A path is cut to its name, and a name without .exe gets it - Windows
    reports the image name with it, and "telegram" would never match.
    """
    name = os.path.basename(str(text or '').strip().strip('"')).lower()
    if not name or any(c in name for c in '<>:"|?*'):
        raise Invalid(f'{text!r} is not a program')
    if not name.endswith('.exe'):
        name += '.exe'
    return name


def _lines(name):
    try:
        with open(os.path.join(LISTS_DIR, name), encoding='utf-8') as f:
            text = f.read()
    except OSError:
        return []
    out = []
    for line in text.splitlines():
        line = line.split('#', 1)[0].strip()
        if line:
            out.append(line)
    return out


def iran_lists():
    """(domains, prefixes) of the Iran preset; empty when lists/ is missing."""
    return _lines('iran-domains.txt'), _lines('iran-ipv4.txt')


def _net(entry):
    """The entry as a network, or None when it is a name."""
    try:
        return ipaddress.ip_network(entry, strict=False)
    except ValueError:
        return None


def iran_check(text, off=(), added=()):
    """What somebody typed to add to the Iran preset, sorted out.

    {'add': [...], 'back': [...], 'covered': [[entry, by], ...], 'bad': [...]}
    - entries to add, as a rule keeps them; lines of the preset they had
    taken out, to be put back; entries the list already covers, and the line
    that does (digikala.ir is under ir); and what is not a site, an address
    or a range, as it was typed."""
    out = {'add': [], 'back': [], 'covered': [], 'bad': []}
    off = {str(v) for v in off or ()}
    domains, ranges = iran_lists()
    names = {d: d for d in domains if d not in off}
    nets = [(n, r) for r in ranges if r not in off for n in [_net(r)] if n]
    for v in added or ():
        n = _net(v)
        if n:
            nets.append((n, v))
        else:
            names[v] = v
    # A space inside an entry is a mistake to name, not a separator.
    for part in re.split(r'[,;\n]+', str(text or '')):
        part = part.strip()
        if not part:
            continue
        try:
            entry = normalize(part)
        except Invalid:
            out['bad'].append(part)
            continue
        if entry in off:
            if entry not in out['back']:
                out['back'].append(entry)
            continue
        net, by = _net(entry), None
        if net:
            by = next((r for n, r in nets if net.subnet_of(n)), None)
        else:
            up = entry
            while up and not by:
                by, up = names.get(up), up.partition('.')[2]
        if by:
            out['covered'].append([entry, by])
        elif entry not in out['add']:
            out['add'].append(entry)
    return out


_IRAN_NETS = []


def in_iran(addresses):
    """Whether any of these IPv4 addresses is in the Iran preset's ranges -
    the same lists/iran-ipv4.txt split tunnelling uses. False when none is,
    None when the list is missing and there is nothing to judge by."""
    if not _IRAN_NETS:
        for line in iran_lists()[1]:
            try:
                _IRAN_NETS.append(ipaddress.ip_network(line, strict=False))
            except ValueError:
                continue
    if not _IRAN_NETS:
        return None
    for value in addresses or ():
        try:
            ip = ipaddress.ip_address(str(value).strip())
        except ValueError:
            continue
        if ip.version == 4 and any(ip in n for n in _IRAN_NETS):
            return True
    return False


def iran_counts():
    d, r = iran_lists()
    return {'domains': len(d), 'ranges': len(r)}


def torrent_programs():
    """The torrent clients there are for this system, as rules name them."""
    return [n for n in _lines('torrent-programs.txt')
            if n.endswith('.exe') == (os.name == 'nt')]


DEFAULT = {'rest': 'relay', 'ads': False, 'iran': 'off', 'torrents': 'off'}
FRESH = {'iran': 'line'}      # where nothing was ever set


def from_modes(old):
    """The rules a split tunnel of before 0.5.1 stands for. It had one list and
    one switch over all of it: off, everything through the exit except the
    list ('bypass'), or only the list through it. Off kept the list for later,
    and Iranian sites went straight all the same."""
    mode, iran = old.get('mode'), bool(old.get('iran', True))
    act = {'bypass': 'line', 'only': 'relay'}.get(mode, 'off')
    return {'rest': 'line' if mode == 'only' else 'relay',
            'iran': ('relay' if mode == 'only' else 'line') if iran else 'off',
            'apps': {str(v): act for v in old.get('apps') or ()},
            'sites': {str(v): act for v in old.get('domains') or ()},
            'iranOff': old.get('iranOff'), 'iranAdd': old.get('iranAdd')}


def load(settings):
    """The rules out of the app's settings: `rules`, or before there were any,
    the `split` that is still there. That one is left as it is, for whoever
    goes back to an older version."""
    settings = settings or {}
    return clean(settings.get('rules') or settings.get('split'))[0]


def clean(plan):
    """The rules as they are kept, from whatever was saved or sent.

    Returns (rules, rejected): what survived, and every entry that could not
    be a rule, as it was typed - so the window can say which and why rather
    than dropping it in silence.
    """
    plan = plan if plan and isinstance(plan, dict) else FRESH
    if 'rest' not in plan and ('mode' in plan or 'domains' in plan
                               or isinstance(plan.get('iran'), bool)):
        plan = from_modes(plan)

    def one_of(key, *words):
        return plan.get(key) if plan.get(key) in words else DEFAULT[key]

    out = {'rest': one_of('rest', 'relay', 'line'),
           'ads': bool(plan.get('ads', DEFAULT['ads'])),
           'iran': one_of('iran', 'relay', 'line', 'off'),
           'torrents': one_of('torrents', 'line', 'block', 'off'),
           'apps': {}, 'sites': {}, 'iranOff': [], 'iranAdd': []}
    # Lines of the Iran preset taken out of it, as they are written there.
    for value in plan.get('iranOff') or []:
        value = str(value).strip()[:120]
        if value and value not in out['iranOff']:
            out['iranOff'].append(value)
    rejected = []
    for key, fix in (('apps', normalize_app), ('sites', normalize)):
        for value, act in dict(plan.get(key) or {}).items():
            try:
                name = fix(value)
            except Invalid:
                rejected.append(str(value))
                continue
            if name not in out[key]:
                out[key][name] = act if act in ACTS else 'off'
    # And lines of the person's own put into the preset.
    for value in plan.get('iranAdd') or []:
        try:
            entry = normalize(value)
        except Invalid:
            rejected.append(str(value))
            continue
        if entry not in out['iranAdd']:
            out['iranAdd'].append(entry)
    return out, rejected


# Iranian DNS services that answer blocked or sanctioned names with the
# address of their own proxy, inside Iran: Shecan, 403.online, Begzar,
# Electro, Radar. With one of these as the line's resolver its "Iranian"
# answer for docker.com is a third party's proxy, not Iran - so the line's
# DNS is not asked to decide (the lists still are).
DNS_PROXIES = frozenset((
    '178.22.122.100', '185.51.200.2', '185.51.200.1',
    '10.202.10.202', '10.202.10.102', '10.202.10.10', '10.202.10.11',
    '185.55.226.26', '185.55.225.25', '185.55.225.26',
    '78.157.42.100', '78.157.42.101',
))


def smart_ok(resolver):
    """Whether this line's resolver may decide what goes straight."""
    return bool(resolver) and str(resolver).strip() not in DNS_PROXIES


def _collapse(entries):
    names, nets = [], []
    for entry in entries:
        try:
            norm = normalize(entry)
        except Invalid:
            continue
        try:
            nets.append(ipaddress.ip_network(norm, strict=False))
        except ValueError:
            names.append(norm)
    nets = [str(n) for n in ipaddress.collapse_addresses(
        n for n in nets if n.version == 4)]
    return sorted(set(names)), nets


def rules(plan):
    """Everything a carrier needs to decide, expanded: names and prefixes
    apart, the Iran preset folded together, the torrent clients among the
    programs. None when there is nothing to decide.

    The rest straight out and nothing set to go through the exit would be a
    VPN that carries nothing, so there the rest goes through too; the window
    says so.

    Wherever Iran goes straight and the rest does not, `smart` says so: a name
    no rule knows is asked of this line's DNS too, and sent straight when that
    answer is an Iranian address - how an Iranian site on a foreign CDN, whose
    answer through the exit is foreign, is still found (see the worker's Rules
    and tun.py).
    """
    plan, _ = clean(plan)
    names, nets = {}, []
    for entry, act in plan['sites'].items():
        if act == 'off':
            continue
        if _net(entry):
            nets.append([str(_net(entry)), act])
        else:
            names[entry] = act
    nets.sort(key=lambda n: -_net(n[0]).prefixlen)
    apps = {}
    if plan['torrents'] != 'off':
        apps.update(dict.fromkeys(torrent_programs(), plan['torrents']))
    apps.update((a, act) for a, act in plan['apps'].items() if act != 'off')

    iran = plan['iran'] if plan['iran'] != 'off' else None
    iran_names, iran_nets = [], []
    if iran:
        # Entries of the preset the person took out are not Iranian for any
        # purpose, and their own are for every one: a range of theirs counts
        # when the line's DNS is asked, too.
        d, r = iran_lists()
        off = set(plan['iranOff'])
        iran_names, iran_nets = _collapse(
            [e for e in d + r if e not in off] + plan['iranAdd'])
        if not (iran_names or iran_nets):
            iran = None

    acts = {iran, *names.values(), *apps.values(), *(act for _, act in nets)}
    rest = plan['rest'] if 'relay' in acts else 'relay'
    if rest == 'relay' and not (plan['ads'] or acts - {None}):
        return None
    return {'rest': rest, 'ads': plan['ads'], 'names': names, 'nets': nets,
            'apps': apps, 'iran': iran, 'iranNames': iran_names,
            'iranNets': iran_nets,
            'smart': iran == 'line' and rest == 'relay' and bool(iran_nets)}


def private(r):
    """The rules with leak protection on: no name is asked of this line's
    DNS to see whether it is Iranian. That lookup is the one thing that put
    the ISP's resolvers on a leak test (measured: TCI's 2.188.21.x and
    2.189.44.x beside the exit's own) - every site visited, named to the
    line. Iranian sites still go straight by the list and by address; one
    on a foreign CDN that only the lookup would have caught goes through
    the exit instead."""
    return dict(r, smart=False) if r and r.get('smart') else r


def with_ads(r, path):
    """The rules, naming the file the list of ads is in."""
    return dict(r, adsFile=path) if r and r['ads'] else r


def write_worker_file(plan, path=WORKER_FILE, resolver=None, leakproof=False,
                      ads=None, shared=False):
    """The worker's copy of the rules, which it reads again whenever the file
    changes - so a change applies to the next connection without a restart.
    `resolver` is the line's DNS server the worker's own lookups reach: when
    it is not one to trust with the decision (smart_ok), the worker goes by
    the lists alone. `ads` is the path of the list of ads, which it reads
    itself. `shared`: the adapter decides for this machine, and the worker is
    left with what other devices ask of it (SplitRules there).
    """
    r = rules(plan) if plan else None
    if r and r.get('smart') and not smart_ok(resolver):
        r = dict(r, smart=False)
    if leakproof:
        r = private(r)
    data = with_ads(r, ads) or {}
    if shared:
        data = (dict(data, shared=True, smart=False) if data and (
            data['ads'] or 'block' in data['names'].values()
            or any(act == 'block' for _, act in data['nets'])) else {})
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + '.tmp'
    with open(tmp, 'w', encoding='utf-8') as f:
        json.dump(data, f)
    os.replace(tmp, path)
    return data


class Matcher:
    """The rules as a question with an answer - 'relay', 'line' or 'block' -
    for the tests; the worker carries its own copy of this logic, being a
    separate program. `ads` is the set of names to block as ads.
    """

    def __init__(self, r, ads=()):
        r = r or {}
        self.r = r
        self.ads = ads if r.get('ads') else ()
        self.iran_names = set(r.get('iranNames') or ())
        self.nets = [(_net(n), act) for n, act in r.get('nets') or ()]
        spans = sorted((int(n.network_address), int(n.broadcast_address))
                       for n in map(_net, r.get('iranNets') or ()))
        self.lo = [s[0] for s in spans]
        self.hi = [s[1] for s in spans]

    @staticmethod
    def _up(name, found):
        """The first of a name and the domains above it that is in `found`."""
        while name:
            if name in found:
                return name
            name = name.partition('.')[2]
        return None

    def decide(self, name='', ip='', app=None):
        r = self.r
        name = (name or '').rstrip('.').lower()
        addr = ipaddress.ip_address(ip) if ip else None
        prog = (r.get('apps') or {}).get((app or '').lower())
        if prog == 'block':
            return 'block'
        site = (r.get('names') or {}).get(self._up(name, r.get('names') or ()))
        if not site and addr:
            site = next((act for net, act in self.nets if addr in net), None)
        if site == 'block' or (not site and self._up(name, self.ads)):
            return 'block'
        if prog or site:
            return prog or site
        if r.get('iran'):
            i = bisect.bisect_right(self.lo, int(addr)) if addr else 0
            if self._up(name, self.iran_names) or (
                    i > 0 and self.hi[i - 1] >= int(addr)):
                return r['iran']
        return r.get('rest', 'relay')

    def host(self, host, app=None):
        """decide() for the one thing a proxy is told: a name or an address."""
        try:
            return self.decide(ip=str(ipaddress.IPv4Address(host)), app=app)
        except ValueError:
            return self.decide(name=host, app=app)
