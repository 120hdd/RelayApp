"""TunnelBear, signed in to the way its own browser extension is.

What it is
----------
TunnelBear's extension runs no VPN protocol. Each exit is an HTTPS CONNECT
proxy on port 8080 (`ip-a-b-c-d.lazerpenguin.com`), opened with one token sent
as both the username and the password. That is Windscribe's and Proton's
shape, so it is one more fleet of the exits this app races, tests and carries.
The port the API writes beside an exit (443) is the tunnel's, not this one's.

How a person signs in
---------------------
With their email and password, in Relay's own form, and a code when the
account has two steps. There is no captcha. Three things follow, each bought
with the one before (all of it seen working 2026-12-31):

  TunnelBear's API answers with an access token (a day) and a refresh token,
  which is replaced every time it is used.
  The access token buys a second one from the API that runs the servers (a
  day), sent back in a header.
  That one is shown the servers, the account's allowance, and `vpn_token`:
  what opens an exit.

How long `vpn_token` lives is not known. It was the same after a new second
token, so it is asked for again now and then, and when an exit refuses it.

A line that cuts the names
--------------------------
The names of both APIs are cut on filtered lines while the exits answer.
TunnelBear has a second address for each, on Amazon, which its extension goes
to by itself; so does this (_HOSTS).

What is kept
------------
ACCOUNT_FILE holds a session per account, sealed to this Windows user, as
Proton's does and for the same reason: the refresh token in the only copy is
the only one that works. The roster holds the session's id. The password is
kept nowhere.
"""

import concurrent.futures
import hashlib
import json
import os
import re
import ssl
import threading
import time
import urllib.error
import urllib.request
import uuid

import paths
import proton
import upstream
import windscribe

# {which API: the addresses it answers on, the usual one first}
_HOSTS = {
    'sign in': (
        'https://prod-api-dashboard.tunnelbear.com/dashboard/web/v2/',
        'https://8tiodxhk8a.execute-api.us-east-1.amazonaws.com/prod/v2/'),
    # The code goes to another name than the password did.
    'code': (
        'https://api.tunnelbear.com/v2/',
        'https://8tiodxhk8a.execute-api.us-east-1.amazonaws.com/prod/v2/'),
    'servers': (
        'https://api.polargrizzly.com/',
        'https://w6wgmwa4bd.execute-api.us-east-1.amazonaws.com/prod/polarbear/'),
}
# Which of the two answered last, so that a line that cuts the first is not
# asked it again before every request.
_ANSWERED = {}

# Two lines - username, then password - like every provider's file. Both are
# the vpn_token.
AUTH_FILE = os.path.join(paths.DATA_DIR, '.tunnelbear-auth')
# {'active': uid, 'sessions': {uid: sealed}} - what buys the two lines above.
ACCOUNT_FILE = os.path.join(paths.DATA_DIR, '.tunnelbear-account')
META_PATH = os.path.join(paths.STATE_DIR, 'tunnelbear-meta.json')
STATE_PATH = os.path.join(paths.STATE_DIR, 'tunnelbear-state.json')
CONFIG_DIR = os.path.join(paths.DATA_DIR, 'pinned')

MARK = '.tb.'
TIMEOUT = 20
# Taken off a token's life, so that one is not used in its last minutes.
EARLY = 600
A_DAY = 24 * 3600
# How old the credential may get while it is in use before it is asked again.
PASS_FOR = 6 * 3600

# Exits kept for each place. TunnelBear names four at a time, and others the
# next time it is asked.
PER_PLACE = 4
# Places asked at once: sixty questions for one server list.
WORKERS = 4

FREE, PAID = 'free', 'paid'

WRONG_LOGIN = 10001


class ApiError(RuntimeError):
    """Something between here and TunnelBear said no. `status` is the HTTP
    status, `code` TunnelBear's own number when it gave one."""

    def __init__(self, message, status=0, code=0):
        super().__init__(message)
        self.status, self.code = status, code


# -- talking to TunnelBear ---------------------------------------------------


def _request(which, path, method='GET', body=None, headers=None,
             timeout=TIMEOUT):
    """(status, headers, body bytes), by whichever way out and whichever
    address answers. A refusal is an answer; only no answer at all moves on
    to the next."""
    head = {'Accept': 'application/json', 'User-Agent': 'Relay'}
    head.update(headers or {})
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        head['Content-Type'] = 'application/json'
    hosts = list(_HOSTS[which])
    if _ANSWERED.get(which) in hosts:
        hosts.sort(key=lambda h: h != _ANSWERED[which])
    trouble = []
    for label, opener in upstream.openers():
        for host in hosts:
            request = urllib.request.Request(host + path, data=data,
                                             headers=head, method=method)
            try:
                with opener(request, timeout=timeout) as response:
                    answer = (response.status, response.headers,
                              response.read())
            except urllib.error.HTTPError as e:
                answer = (e.code, e.headers, e.read())
            except (OSError, ssl.SSLError) as e:
                trouble.append(f'{label}: {e}')
                continue
            _ANSWERED[which] = host
            return (answer[0], {k.lower(): v for k, v in answer[1].items()},
                    answer[2])
    said = 'Could not reach TunnelBear - ' + '; '.join(trouble[:2])
    if not any(t.startswith('through Relay') for t in trouble):
        said += ('. Connect Relay first (through any provider), then try '
                 'again - the request will go through it.')
    raise ApiError(said)


def _number(value):
    try:
        return max(0, int(value))
    except (TypeError, ValueError):
        return 0


def _call(which, path, method='GET', body=None, bearer=None):
    """(answer as JSON, headers), or an ApiError."""
    head = {'Authorization': f'Bearer {bearer}'} if bearer else {}
    status, answered, raw = _request(which, path, method, body, head)
    try:
        got = json.loads((raw or b'{}').decode('utf-8', 'replace'))
    except ValueError:
        got = {}
    if status < 400:
        return got, answered
    got = got if isinstance(got, dict) else {}
    raise ApiError(str(got.get('error_message') or '')
                   or f'TunnelBear answered {status}.',
                   status, _number(got.get('error_code')))


# -- signing in --------------------------------------------------------------


def _tokens(got):
    """What a sign-in or a renewal answered, as the session keeps it."""
    if not (isinstance(got, dict) and got.get('access_token')
            and got.get('refresh_token')):
        raise ApiError('TunnelBear handed over no session.')
    return {'access': got['access_token'], 'refresh': got['refresh_token'],
            'access_exp': int(time.time())
            + (_number(got.get('expires_in')) or A_DAY)}


class Login:
    """One sign-in, from a password to a session kept on disk.

    submit() and code() answer with what is wanted next: 'code' (then
    code(digits)) or 'done' (then finish()). One request each, never repeated
    by itself: TunnelBear counts the wrong ones. The password is not kept.
    """

    def __init__(self, username, password):
        self.username, self._password = username, password
        self._device = str(uuid.uuid4())
        self._waiting = self._session = None

    def submit(self):
        password, self._password = self._password, None
        try:
            got, _ = _call('sign in', 'token', 'POST', {
                'username': self.username, 'password': password,
                'grant_type': 'password', 'device': self._device})
        except ApiError as e:
            if e.status == 429:
                raise ApiError('TunnelBear says there were too many tries. '
                               'Wait a while before the next one.', e.status,
                               e.code)
            # One answer for both, so it cannot be said which.
            if e.code == WRONG_LOGIN or e.status == 401:
                raise ApiError('TunnelBear did not accept that email and '
                               'password.', e.status, e.code)
            raise
        if isinstance(got, dict) and got.get('mfa_type'):
            self._waiting = got.get('login_token')
            return 'code'
        self._session = _tokens(got)
        return 'done'

    def code(self, digits):
        try:
            got, _ = _call('code', 'mfa', 'POST', {
                'mfa_token': digits, 'grant_type': 'mfa_login',
                'device': self._device, 'username': self.username,
                'login_token': self._waiting})
        except ApiError as e:
            if e.status in (400, 401, 403):
                raise ApiError('That code was not accepted. Type the one '
                               'showing now.', e.status, e.code)
            raise
        self._session = _tokens(got)
        return 'done'

    def finish(self):
        """The session, kept. {'uid', 'email', 'plan'}."""
        # From the address: signed in to again, it is the same account, and
        # the new session takes the old one's place.
        uid = hashlib.sha1(self.username.strip().lower().encode()).hexdigest()
        session = dict(self._session, uid=uid[:16], device=self._device,
                       email=self.username)
        there = load_session(session['uid'])
        try:
            session, _ = _ask_user(session)
        except Exception:
            # Kept by its tokens already, for an account no roster holds.
            if not there:
                sign_out(session['uid'])
            raise
        self._session = self._waiting = None
        return {'uid': session['uid'], 'email': self.username,
                'plan': plan_of(session['uid'])}


# -- what is kept on disk ----------------------------------------------------

_LOCK = threading.RLock()


def _store():
    got = proton._read_json(ACCOUNT_FILE)
    if not isinstance(got.get('sessions'), dict):
        got['sessions'] = {}
    return got


def _keep_session(session):
    import accounts
    with _LOCK:
        store = _store()
        store['sessions'][session['uid']] = accounts._seal(json.dumps(session))
        proton._write_private(ACCOUNT_FILE, json.dumps(store))
    return session


def load_session(uid=None):
    """One account's session, the one in use unless named, or None."""
    import accounts
    store = _store()
    raw = accounts._open(store['sessions'].get(uid or store.get('active') or ''))
    try:
        got = json.loads(raw) if raw else None
    except ValueError:
        got = None
    return got if isinstance(got, dict) and got.get('refresh') else None


def have_credentials():
    return load_session() is not None


def state():
    """When the credential in AUTH_FILE was bought, and whose it is. No
    secret."""
    return proton._read_json(STATE_PATH)


def forget():
    return [p for p in (AUTH_FILE, ACCOUNT_FILE, STATE_PATH)
            if proton._remove(p)]


def sign_out(uid):
    """Take one account's session away from here. TunnelBear is not told: no
    request that ends one is known."""
    with _LOCK:
        store = _store()
        store['sessions'].pop(uid, None)
        if store.get('active') == uid:
            store.pop('active')
            proton._remove(AUTH_FILE)
            proton._remove(STATE_PATH)
        proton._write_private(ACCOUNT_FILE, json.dumps(store))


# -- the credential ----------------------------------------------------------


def _refreshed(session):
    """The session with new tokens, kept before they are used: the old refresh
    token is worth nothing from here on."""
    try:
        got, _ = _call('sign in', 'token', 'POST', {
            'refresh_token': session['refresh'], 'grant_type': 'refresh_token',
            'device': session['device']})
    except ApiError as e:
        if e.status in (400, 401, 403):
            raise ApiError('TunnelBear has ended this sign-in. Sign in to '
                           'TunnelBear again in Settings.', e.status, e.code)
        raise
    return _keep_session(dict(session, **_tokens(got), bearer='', bearer_exp=0))


def _with_bearer(session):
    """The session with a token for the servers' API that is still good."""
    now = time.time()
    if session.get('bearer') and session.get('bearer_exp', 0) - now > EARLY:
        return session
    if session.get('access_exp', 0) - now < EARLY:
        session = _refreshed(session)

    def buy(session):
        return _call('servers', 'auth', 'POST', {
            'partner': 'tunnelbear', 'token': session['access']})[1]
    try:
        answered = buy(session)
    except ApiError as e:
        if e.status not in (401, 403):
            raise
        session = _refreshed(session)
        answered = buy(session)
    # Amazon renames the header on its way through.
    bearer = (answered.get('authorization')
              or answered.get('x-amzn-remapped-authorization') or '')
    bearer = re.sub(r'^Bearer\s+', '', bearer.strip(), flags=re.I)
    if not bearer:
        raise ApiError('TunnelBear sent nothing to ask its servers with.')
    return _keep_session(dict(session, bearer=bearer,
                              bearer_exp=int(now) + A_DAY))


def _signed(path, session):
    """(answer, session): one question to the servers' API, and once more
    with new tokens when it no longer takes these."""
    session = _with_bearer(session)
    try:
        return _call('servers', path, bearer=session['bearer'])[0], session
    except ApiError as e:
        if e.status != 401:
            raise
    session = _with_bearer(dict(session, bearer=''))
    return _call('servers', path, bearer=session['bearer'])[0], session


def _ask_user(session):
    """(session, vpn_token), the session with what the account is allowed and
    has used in it."""
    user, session = _signed('user', session)
    user = user if isinstance(user, dict) else {}
    plan = {'tier': PAID if user.get('is_data_unlimited') else FREE,
            'level': _number(user.get('tier')),
            'max': _number(user.get('data_limit_bytes')),
            'used': 0, 'at': int(time.time())}
    if plan['tier'] == FREE:
        try:
            data, session = _signed('data', session)
            plan['used'] = sum(
                _number(d.get(k))
                for d in (data.get('devices') or []) if isinstance(d, dict)
                for k in ('up_bytes_used', 'down_bytes_used'))
        except (ApiError, AttributeError):
            # Only a number to show.
            plan['used'] = (session.get('plan') or {}).get('used', 0)
    session = _keep_session(dict(session, plan=plan))
    return session, str(user.get('vpn_token') or '')


def ensure_pass(force=False):
    """A credential in AUTH_FILE. Returns the state. One that is there already
    is left as it is unless `force`: its age is no reason to hold a connect
    up (_keep renews it)."""
    with _LOCK:
        session = load_session()
        if not session:
            raise RuntimeError('no-tunnelbear-credentials')
        have = state()
        if (not force and have.get('uid') == session['uid']
                and os.path.isfile(AUTH_FILE)):
            return have
        session, token = _ask_user(session)
        if not token or not re.fullmatch(r'\S+', token):
            raise ApiError('TunnelBear sent no credential for its servers.')
        proton._write_private(AUTH_FILE, f'{token}\n{token}\n')
        fresh = {'uid': session['uid'], 'at': int(time.time())}
        proton._write_json(STATE_PATH, fresh)
        return fresh


def activate(uid):
    """Make this account the one in use, and get its credential."""
    with _LOCK:
        if not load_session(uid):
            raise ApiError('That TunnelBear account has no sign-in stored - '
                           'remove it and sign in again.')
        store = _store()
        store['active'] = uid
        proton._write_private(ACCOUNT_FILE, json.dumps(store))
        proton._remove(AUTH_FILE)
        return ensure_pass(force=True)


# -- what the account is allowed ---------------------------------------------


def plan_of(uid=None):
    """{'tier', 'used', 'max', 'at'} as TunnelBear last said it, of the
    account in use unless named. None when it is not known."""
    plan = (load_session(uid) or {}).get('plan')
    return plan if isinstance(plan, dict) and plan.get('tier') else None


def usage_said(plan):
    """"Free · 0.3 of 2 GB used", "Unlimited", or '' when it is not known."""
    if not plan:
        return ''
    if plan['tier'] == PAID:
        return 'Unlimited'
    if not plan.get('max'):
        return 'Free'
    return (f"Free · {windscribe._gb(plan.get('used') or 0)} of "
            f"{windscribe._gb(plan['max'])} GB used")


def limit_said(plan):
    """A sentence when the account's free data is gone, else None."""
    if (not plan or plan['tier'] == PAID or not plan.get('max')
            or (plan.get('used') or 0) < plan['max']):
        return None
    return ('This TunnelBear account has used up its free data - '
            f"{windscribe._gb(plan['used'])} of {windscribe._gb(plan['max'])} "
            'GB. Use another account, or wait until TunnelBear gives it more.')


# -- the fleet ---------------------------------------------------------------


def exit_key(name):
    """Which exit a config is, whatever has been put in front of its name."""
    return re.sub(r'\.ovpn$', '', (name or '').partition(MARK)[2])


def known(*args, **more):
    """What is known of the exits already here: proton.known, by this
    module's names."""
    return proton.known(*args, key=exit_key, **more)


def _places(session):
    """([{country, city, path}], session): where this account's exits are.

    Which countries are open, and which towns in them, is TunnelBear's to say:
    a place above the account's tier is answered 401 (Washington, asked for
    with a free account, 2026-12-31). Three towns in the US are of the lowest
    tier, so a free account has those.
    """
    countries, session = _signed('countries', session)
    if not isinstance(countries, list):
        raise ApiError('TunnelBear\'s list of countries was not in a shape '
                       'this app knows.')
    plan = session.get('plan') or {}
    paid = plan.get('tier') == PAID
    level = max(plan.get('level') or 1, 2 if paid else 1)
    names, paths_ = {}, {}
    for row in countries:
        iso = str((row or {}).get('iso') or '')
        if (not re.fullmatch(r'[A-Za-z]{2}', iso) or row.get('enabled') is False
                or row.get('down') or (row.get('paidOnly') and not paid)):
            continue
        names[iso.lower()] = str(row.get('name') or iso)
        paths_[iso.lower()] = f'vpns/countries/{iso}'
    regions, session = _signed('regions/all', session)
    out = {}
    for row in sorted((r for r in regions if isinstance(r, dict)),
                      key=lambda r: _number(r.get('tier'))) \
            if isinstance(regions, list) else []:
        iso = str(row.get('country_iso') or '').lower()
        town = str(row.get('region_name') or '')
        if (iso in names and town and _number(row.get('tier')) <= level
                and re.fullmatch(r'[\w-]+', str(row.get('id', '')))):
            # New York is there twice, once for each tier: the higher one.
            out[(iso, town)] = f"vpns/regions/{row['id']}"
    # One with no region of its own is asked for whole.
    for iso in names:
        if not any(place[0] == iso for place in out):
            out[(iso, names[iso])] = paths_[iso]
    if not out:
        raise ApiError('TunnelBear listed no country this account can use.')
    return [{'country': 'gb' if iso == 'uk' else iso, 'city': town,
             'path': path} for (iso, town), path in out.items()], session


def _exits_in(answer):
    """[(name, address)] out of one place's answer, the usable ones."""
    out = []
    rows = answer.get('vpns') if isinstance(answer, dict) else None
    for row in rows if isinstance(rows, list) else []:
        host = str((row or {}).get('url') or '').lower()
        ip = str((row or {}).get('host') or '')
        if (host.endswith(paths.TUNNELBEAR_PROXY_SUFFIX)
                and re.fullmatch(r'[a-z0-9.-]+', host)
                and proton.IS_IPV4.match(ip) and (host, ip) not in out):
            out.append((host, ip))
    return out


def servers():
    """[{country, city, code, exits}] for the account in use. `exits` is None
    for a place that could not be asked."""
    with _LOCK:
        session = load_session()
        if not session:
            raise ApiError('Sign in to TunnelBear first.')
        # One paid for since it was last asked about has more towns.
        session, _ = _ask_user(session)
        places, session = _places(session)
    trouble = []

    def ask(place):
        # One that fails is one place, not the list. A token that ran out has
        # been replaced by the question before these.
        for _ in range(2):
            try:
                return _exits_in(_call('servers', place['path'],
                                       bearer=session['bearer'])[0])
            except ApiError as e:
                if e.status in (401, 403):
                    return []       # not this account's
                why = e
        trouble.append(why)
        return None
    with concurrent.futures.ThreadPoolExecutor(max_workers=WORKERS) as pool:
        for place, exits in zip(places, pool.map(ask, places)):
            place['exits'] = exits
    if not any(p['exits'] for p in places):
        raise trouble[0] if trouble else ApiError(
            'TunnelBear listed no servers this account can use.')
    codes = windscribe._city_codes({(p['country'], p['city'])
                                    for p in places})
    for place in places:
        place['code'] = codes[(place['country'], place['city'])]
    return places


def config_name(place, host, ip):
    return f"{place['country']}-{place['code']}{MARK}{host}_{ip}.ovpn"


def config_text(host, ip):
    """A pinned config in the shape the pinning script writes, so that
    read_config finds the address on the remote line and the name the
    certificate must serve on the second comment line."""
    when = time.strftime('%Y-%m-%d %H:%M')
    return (f'# pinned from TunnelBear\'s server list on {when}\n'
            f'#   {host} -> {ip}\n'
            '# TunnelBear exit - this app talks to the HTTPS proxy on the '
            'port below and never runs OpenVPN against it.\n'
            'client\n'
            'dev tun\n'
            'proto tcp\n'
            f'remote {ip} {paths.TUNNELBEAR_PROXY_PORT}\n')


def is_tunnelbear(name):
    return MARK in (name or '')


def _choose(listed, here, known):
    """The files one place is to have. What must stay and what answered lately
    is kept, though TunnelBear named others this time; its new ones take the
    places left, and those that failed come last."""
    rank = lambda name: known.get(exit_key(name), (2, 0))    # noqa: E731
    good = sorted((n for n in here if rank(n)[0] < 2), key=rank)
    must = sum(rank(n)[0] == 0 for n in good)
    good = good[:max(must, PER_PLACE)]
    rest = sorted((n for n in listed if n not in good),
                  key=lambda n: rank(n)[0])
    return good + rest[:max(0, PER_PLACE - len(good))]


def write_configs(dest=None, known=None):
    """Make the folder's TunnelBear exits PER_PLACE for each place, already
    pinned: the ones `known` to work stay, and the others make room for the
    ones TunnelBear names now. Every `.tb.` file is this module's own, so one
    that is not among them is taken away; nothing else is touched."""
    dest, known = dest or CONFIG_DIR, known or {}
    try:
        already = [f for f in os.listdir(dest)
                   if f.endswith('.ovpn') and is_tunnelbear(f)]
    except FileNotFoundError:
        already = []
    except OSError as e:
        raise ApiError(f'Could not read {dest}: {e}')
    places = servers()
    have = {windscribe.STEM_HEAD.sub('', name) for name in already}
    wanted, new = {}, {}
    for place in places:
        head = f"{place['country']}-{place['code']}{MARK}"
        here = [n for n in have if n.startswith(head)]
        if place['exits'] is None:
            chosen = here
        else:
            listed = {config_name(place, *e): e for e in place['exits']}
            new.update(listed)
            chosen = _choose(list(listed), here, known)
        for name in chosen:
            wanted[name] = place
    os.makedirs(dest, exist_ok=True)
    # A timed copy ("01.8s-de-ger.tb....") is the same exit with a measured
    # time on the front, and is kept for as long as its exit is wanted.
    removed = sum(proton._remove(os.path.join(dest, name)) for name in already
                  if windscribe.STEM_HEAD.sub('', name) not in wanted)
    written, failed = 0, 0
    for name in wanted:
        if name in have:
            continue
        try:
            with open(os.path.join(dest, name), 'w', encoding='utf-8',
                      newline='\n') as f:
                f.write(config_text(*new[name]))
            written += 1
        except OSError:
            failed += 1
    proton._write_json(META_PATH, {
        windscribe.config_stem(name): {'city': place['city']}
        for name, place in wanted.items()})
    return {'folder': dest, 'total': len(wanted) - failed,
            'countries': len({p['country'] for p in wanted.values()}),
            'cities': len({(p['country'], p['city'])
                           for p in wanted.values()}),
            'written': written, 'removed': removed, 'failed': failed,
            'kept': len(wanted) - failed - written,
            'unasked': sum(p['exits'] is None for p in places)}


# -- keeping the credential fresh while it is in use -------------------------

_KEEPER = {'thread': None, 'used': 0.0}
# Set by the engine: whether a connection through these exits is up now.
IN_USE = None
# How long after the last use it goes on being renewed.
KEEP_FOR = 30 * 60


def touch():
    """Something is about to use the credential, or still is."""
    _KEEPER['used'] = time.time()
    with _LOCK:
        thread = _KEEPER['thread']
        if thread is None or not thread.is_alive():
            thread = _KEEPER['thread'] = threading.Thread(
                target=_keep, daemon=True, name='tunnelbear-pass')
            thread.start()


def _in_use():
    try:
        if IN_USE and IN_USE():
            _KEEPER['used'] = time.time()
    except Exception:
        pass
    return time.time() - _KEEPER['used'] < KEEP_FOR


def _keep():
    while _in_use():
        time.sleep(300)
        try:
            if time.time() - (state().get('at') or 0) > PASS_FOR:
                ensure_pass(force=True)
        except (ApiError, RuntimeError, OSError):
            pass            # the one in the file goes on being used
    with _LOCK:
        _KEEPER['thread'] = None
