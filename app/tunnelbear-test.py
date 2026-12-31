"""What can be checked about TunnelBear without a TunnelBear account.

    python app/tunnelbear-test.py

Against a stubbed network that answers in the shapes seen 2026-12-31:

  The sign-in: one request for each press, what a wrong password, too many
  tries and a two-step code each lead to, and no password on disk.

  The session: sealed, its refresh token replaced before the new one is used,
  one per account.

  A cut line: the second address of an API is asked when the first is silent,
  and asked first from then on; a refusal is not asked again elsewhere.

  The credential, the account's data, the fleet, and the worker.
"""

import json
import os
import sys
import tempfile
import time
import types
import urllib.error

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import accounts                                              # noqa: E402
import engine                                                # noqa: E402
import main as window                                        # noqa: E402
import paths                                                 # noqa: E402
import proton                                                # noqa: E402
import report                                                # noqa: E402
import tunnelbear as tb                                      # noqa: E402
import upstream                                              # noqa: E402

px = engine.px
PASS, FAIL = [], []
MAIL, SECRET = 'Bear@example.test', 'pass word "1"'


def check(what, ok, more=''):
    (PASS if ok else FAIL).append(what)
    print(f"  {'ok  ' if ok else 'FAIL'}  {what}" + ('' if ok else f'\n        {more}'))


def raises(call, *a, **k):
    try:
        call(*a, **k)
    except Exception as e:
        return e
    return None


class Bear:
    """TunnelBear's side: one account, and its lists."""

    def __init__(self):
        self.calls, self.bodies, self.refuse = [], [], {}
        self.n = 0                       # tokens handed out
        self.mfa = self.paid = False
        self.used = 340 * 1024 ** 2
        self.vpn_token = 'v' * 40
        self.bearer = None
        self.countries = [
            {'iso': 'DE', 'name': 'Germany', 'enabled': True, 'paidOnly': False, 'down': False},
            {'iso': 'US', 'name': 'United States', 'enabled': True, 'paidOnly': False, 'down': False},
            {'iso': 'UK', 'name': 'United Kingdom', 'enabled': True, 'paidOnly': False, 'down': False},
            {'iso': 'JP', 'name': 'Japan', 'enabled': True, 'paidOnly': True, 'down': False},
            {'iso': 'FR', 'name': 'France', 'enabled': False, 'paidOnly': False, 'down': False},
            {'iso': 'NO', 'name': 'Norway', 'enabled': True, 'paidOnly': False, 'down': True},
        ]
        self.regions = [
            {'id': 0, 'country_iso': 'US', 'region_name': 'Chicago', 'tier': 1},
            {'id': 1, 'country_iso': 'US', 'region_name': 'New York', 'tier': 1},
            {'id': 5, 'country_iso': 'US', 'region_name': 'New York', 'tier': 2},
            {'id': 2, 'country_iso': 'US', 'region_name': 'Dallas', 'tier': 2},
            {'id': 4, 'country_iso': 'DE', 'region_name': 'Germany', 'tier': 1},
            {'id': 3, 'country_iso': 'FR', 'region_name': 'Paris', 'tier': 1}]
        self.batch = 0

    def tokens(self):
        self.n += 1
        return {'access_token': f'a{self.n}', 'refresh_token': f'r{self.n}',
                'expires_in': 86400}

    def vpns(self, net):
        return {'vpns': [{'host': f'10.{net}.{self.batch}.{i}', 'port': 443,
                          'protocol': 'tcp',
                          'url': f'ip-10-{net}-{self.batch}-{i}.lazerpenguin.com'}
                         for i in range(1, 5)]}

    def __call__(self, which, path, method='GET', body=None, headers=None,
                 timeout=0):
        self.calls.append((method, path))
        self.bodies.append(body or {})
        if path in self.refuse:
            status, answer = self.refuse[path]
            return status, {}, json.dumps(answer).encode()
        head, status, out = {}, 200, {}
        sent = (headers or {}).get('Authorization', '')
        if path == 'token' and body['grant_type'] == 'password':
            if body['password'] != SECRET:
                status, out = 401, {'error_code': 10001, 'error_message': 'x'}
            elif self.mfa:
                out = {'mfa_type': 'totp', 'login_token': 'L'}
            else:
                out = self.tokens()
        elif path == 'token':
            if body['refresh_token'] != f'r{self.n}':
                status, out = 401, {'error_message': 'gone'}
            else:
                out = self.tokens()
        elif path == 'mfa':
            if body['mfa_token'] != '123456' or body['login_token'] != 'L':
                status, out = 401, {'error_message': 'no'}
            else:
                out = self.tokens()
        elif path == 'auth':
            if body['token'] != f'a{self.n}':
                status = 401
            else:
                self.bearer = f'b{len(self.calls)}'
                head = {'x-amzn-remapped-authorization': f'Bearer {self.bearer}'}
        elif sent != f'Bearer {self.bearer}':
            status = 401
        elif path == 'user':
            out = {'vpn_token': self.vpn_token, 'is_data_unlimited': self.paid,
                   'data_limit_bytes': 2097152000,
                   'tier': 2 if self.paid else 1}
        elif path == 'data':
            out = {'devices': [{'up_bytes_used': 0, 'down_bytes_used': self.used},
                               {'up_bytes_used': None}]}
        elif path == 'countries':
            out = self.countries
        elif path == 'regions/all':
            out = self.regions
        elif path.startswith('vpns/regions/'):
            region = next(r for r in self.regions if r['id'] == int(path[13:]))
            if region['tier'] > (2 if self.paid else 1):
                status = 401
            else:
                out = self.vpns(1 if region['id'] == 4 else 90 + region['id'])
        else:
            out = self.vpns({'DE': 1, 'US': 2, 'UK': 3, 'JP': 4}[path.split('/')[-1]])
        return status, head, json.dumps(out).encode()

    def count(self, path):
        return sum(p == path for _, p in self.calls)


def lines():
    with open(tb.AUTH_FILE, encoding='utf-8') as f:
        return f.read().split()


def sign_in(name=MAIL, secret=SECRET):
    login = tb.Login(name, secret)
    assert login.submit() == 'done'
    return login.finish()


def network():
    """_request itself, over openers that answer or do not."""
    print('a line that cuts the names')
    asked = []
    first, second = tb._HOSTS['servers']

    class Answer:
        status, headers = 200, {'X-One': '1'}
        read = staticmethod(lambda: b'{}')
        __enter__ = lambda self: self                            # noqa: E731
        __exit__ = lambda self, *a: False                        # noqa: E731

    def opener(request, timeout=0):
        asked.append(request.full_url)
        if request.full_url.startswith(first):
            raise ConnectionResetError('cut')
        return Answer()
    was, upstream.openers = upstream.openers, lambda: [('direct', opener)]
    tb._ANSWERED.clear()
    try:
        got = tb._request('servers', 'user')
        check('the usual address is silent: the other one is asked',
              asked == [first + 'user', second + 'user'] and got[1] == {'x-one': '1'}, asked)
        asked.clear()
        tb._request('servers', 'user')
        check('...and asked first the next time', asked == [second + 'user'], asked)

        def refuses(request, timeout=0):
            asked.append(request.full_url)
            raise urllib.error.HTTPError(request.full_url, 401, 'no', {},
                                         __import__('io').BytesIO(b'{"error_code": 10001}'))
        upstream.openers = lambda: [('direct', refuses), ('via', refuses)]
        asked.clear()
        e = raises(tb.Login(MAIL, 'wrong').submit)
        check('a refused password is sent once, by one way',
              len(asked) == 1 and 'did not accept' in str(e), (asked, e))

        def dead(request, timeout=0):
            raise OSError('nothing')
        upstream.openers = lambda: [('direct', dead)]
        e = raises(tb._request, 'servers', 'user')
        check('nothing answers: said, with the way out',
              isinstance(e, tb.ApiError) and 'Connect Relay first' in str(e), e)
    finally:
        upstream.openers = was
        tb._ANSWERED.clear()


def signing(api):
    print('the sign-in')
    check('nobody signed in: the word the page knows',
          str(raises(tb.ensure_pass)) == 'no-tunnelbear-credentials')
    got = sign_in()
    check('a password becomes a session, with what the account is allowed',
          got['email'] == MAIL and got['plan']['tier'] == tb.FREE
          and got['plan']['used'] == api.used, got)
    raw = open(tb.ACCOUNT_FILE, encoding='utf-8').read()
    check('neither the password nor a token is readable on disk',
          SECRET not in raw and json.dumps(SECRET)[1:-1] not in raw
          and 'refresh' not in raw and MAIL not in raw)
    check('...and the password is not in the session',
          SECRET not in json.dumps(tb.load_session(got['uid'])))
    check('signed in is not in use until it is told so', not tb.have_credentials())
    e = raises(sign_in, secret='wrong')
    check('a wrong password says so', e and 'did not accept' in str(e), e)
    api.refuse['token'] = (429, {})
    e = raises(sign_in)
    check('too many tries says to wait', e and 'Wait' in str(e), e)
    api.refuse.clear()
    api.refuse['user'] = (500, {})
    e = raises(sign_in, 'other@example.test')
    check('one that comes to nothing leaves nothing behind',
          e and len(tb._store()['sessions']) == 1, e)
    api.refuse.clear()

    app = window.Api.__new__(window.Api)
    app._tb_pending = None
    app._tb_finish = lambda got, label: {'ok': True, 'label': label}
    api.mfa = True
    asked = api.count('token')
    got = app.tunnelbearSignIn('mine', MAIL, SECRET)
    check('two steps: the code is asked for', got.get('need2fa') and not got['ok'], got)
    got = app.tunnelbearCode('000 000')
    check('a wrong one can be typed again', got.get('need2fa') and app._tb_pending, got)
    got = app.tunnelbearCode('123 456')
    check('the right one signs in', got == {'ok': True, 'label': 'mine'}
          and app._tb_pending is None, got)
    check('...with the password sent once', api.count('token') == asked + 1)
    got = app.tunnelbearCode('123456')
    check('a code with no sign-in waiting says so', not got['ok'] and 'again' in got['error'])
    api.mfa = False
    check('an empty form asks nothing of TunnelBear',
          not app.tunnelbearSignIn('', '', 'x')['ok']
          and not app.tunnelbearSignIn('', 'x', '')['ok']
          and api.count('token') == asked + 1)


def credential(api):
    print('the credential')
    uid = sign_in()['uid']
    check('the same address is the same account', len(tb._store()['sessions']) == 1)
    tb.activate(uid)
    check('two lines, both the token', lines() == ['v' * 40] * 2, lines())
    asked = len(api.calls)
    tb.ensure_pass()
    check('one that is there holds nothing up', len(api.calls) == asked)
    api.vpn_token = 'w' * 40
    tb.ensure_pass(force=True)
    check('asked for again, the new one is kept', lines() == ['w' * 40] * 2)
    check('...with the tokens in hand', api.n == int(tb.load_session()['access'][1:]))

    api.bearer = 'elsewhere'
    was = api.count('token')
    tb.ensure_pass(force=True)
    check('the second token refused: another, and no sign-in for it',
          api.count('token') == was)
    s = tb.load_session()
    tb._keep_session(dict(s, access_exp=0, bearer_exp=0))
    tb.ensure_pass(force=True)
    check('both ran out: renewed, and the new refresh token is the one kept',
          api.count('token') == was + 1
          and tb.load_session()['refresh'] == f'r{api.n}')
    tb._keep_session(dict(tb.load_session(), access_exp=0, bearer_exp=0))
    api.refuse['auth'] = (500, {})
    raises(tb.ensure_pass, force=True)
    api.refuse.clear()
    check('kept even when the next step fails',
          tb.load_session()['refresh'] == f'r{api.n}')
    tb.ensure_pass(force=True)
    good = tb.load_session()
    tb._keep_session(dict(good, refresh='old', access_exp=0, bearer_exp=0))
    e = raises(tb.ensure_pass, force=True)
    check('a session TunnelBear ended says to sign in again',
          e and 'Sign in to TunnelBear again' in str(e), e)
    check('...and the credential in hand stays', lines() == ['w' * 40] * 2)
    tb._keep_session(good)

    print('the data')
    plan = tb.plan_of()
    check('how much is used', tb.usage_said(plan) == 'Free · 0.3 of 2 GB used',
          tb.usage_said(plan))
    check('with some left, nothing is wrong', tb.limit_said(plan) is None)
    row = {'provider': accounts.TUNNELBEAR, 'id': 'x', 'proxy': [None, accounts._seal(uid)]}
    check('the roster shows it', accounts._plan(row)[1:]
          == ('Free · 0.3 of 2 GB used', None), accounts._plan(row))
    app = window.Api.__new__(window.Api)
    check('refused with the same credential: no use in trying again',
          app._tb_refused() == (False, None))
    api.vpn_token = 'x' * 40
    check('refused, and there is a new one: worth another try',
          app._tb_refused() == (True, None))
    api.used = 2097152000
    fresh, limit = app._tb_refused()
    check('refused because the data is gone: said', limit and 'used up' in limit, limit)
    api.used = 340 * 1024 ** 2
    tb.ensure_pass(force=True)


def fleet(api, tmp):
    print('the fleet')
    dest = os.path.join(tmp, 'pinned')
    os.makedirs(dest)
    other = os.path.join(dest, 'de-ber.nv.de1.proxy.nordvpn.com_1.2.3.4.ovpn')
    open(other, 'w').write('x')
    mine = lambda: sorted(n for n in os.listdir(dest) if tb.is_tunnelbear(n))  # noqa: E731
    out = tb.write_configs(dest)
    names = mine()
    check('a free account: every place of its tier, four each, and no other',
          len(names) == 16 and {n[:6] for n in names}
          == {'de-ger', 'us-chi', 'us-new', 'gb-uni'}
          and out['total'] == 16 and out['countries'] == 3, (names, out))
    path = os.path.join(dest, names[0])
    ip, host = px.read_config(path)
    check('read_config finds the address and the certificate\'s name',
          (ip, host) == ('10.1.0.1', 'ip-10-1-0-1.lazerpenguin.com'), (ip, host))
    check('the proxy\'s port, not the one in the list',
          paths.exit_port(host, path) == 8080 and 'remote 10.1.0.1 8080\n' in open(path).read())
    check('provider and credentials file, from the name',
          engine.provider_of(names[0]) == accounts.TUNNELBEAR
          and engine.auth_file_of(accounts.TUNNELBEAR, 'x') == tb.AUTH_FILE)
    m = engine.CONFIG.match(names[0])
    check('country and place, from the name', m and m.group(2, 3) == ('de', 'ger'))
    check('a report names the provider and not the exit',
          'lazerpenguin' not in report.EXIT.sub('', names[0]))

    # Others the next time, as TunnelBear does.
    api.batch = 1
    now = time.time()
    timed = os.path.join(dest, '01.8s-' + names[1])
    os.replace(os.path.join(dest, names[1]), timed)
    known = tb.known({names[0]: {'ok': False, 'why': 'timed out', 'at': now},
                      names[1]: {'ok': True, 'ms': 90, 'at': now}},
                     stay=[names[2]], blames=lambda why: True)
    out = tb.write_configs(dest, known=known)
    de = [n for n in mine() if 'de-ger' in n]
    check('what answered and what was chosen stay, the rest is new',
          len(de) == 4 and os.path.exists(timed) and names[2] in de
          and names[0] not in de and sum('10-1-1' in n for n in de) == 2, de)
    check('another provider\'s file is not touched', os.path.exists(other))

    before = set(mine())
    api.refuse['vpns/regions/1'] = (500, {})
    api.batch = 2
    out = tb.write_configs(dest)
    after = set(mine())
    check('a country that did not answer keeps what it had',
          out['unasked'] == 1 and {n for n in before if 'us-new' in n}
          == {n for n in after if 'us-new' in n}, out)
    for path in ('regions/0', 'regions/4', 'countries/UK'):
        api.refuse[f'vpns/{path}'] = (500, {'error_message': 'down'})
    e = raises(tb.write_configs, dest)
    check('none answered: an error, and nothing is taken away',
          isinstance(e, tb.ApiError) and set(mine()) == after, e)
    api.refuse.clear()

    api.paid = True
    tb.ensure_pass(force=True)
    tb.write_configs(dest)
    places = {n[:6] for n in mine() if not n.startswith('0')}
    asked = api.calls[-12:]
    check('New York once, by the higher tier', ('GET', 'vpns/regions/5') in asked
          and ('GET', 'vpns/regions/1') not in asked, asked)
    check('a paid account: the higher towns too, and what is for paid ones',
          {'us-dal', 'jp-jap'} <= places and not any(p.startswith('fr') for p in places),
          places)
    check('...said as unlimited', tb.usage_said(tb.plan_of()) == 'Unlimited')
    check('the notes name the place', any(
        note['city'] == 'Dallas' for note in proton._read_json(tb.META_PATH).values()))


def worker(tmp):
    print('the worker')
    auth = os.path.join(tmp, 'auth')
    open(auth, 'w').write('one\none\n')
    exit_ = px.Exit('10.0.0.1', 8080, 'ip-10-0-0-1.lazerpenguin.com', 'one', 'one')
    check('it follows its file, and sends no name', exit_.renewed and not exit_.sni)
    exit_.follow = auth
    first = exit_.authz()
    open(auth, 'w').write('two\ntwo\n')
    os.utime(auth, (1, 1))
    exit_._asked = 0
    check('a new token is taken without a restart',
          first.startswith('Basic ') and exit_.authz() != first)
    check('Sectigo\'s root is carried', any(
        'Sectigo Public Server Authentication Root R46' in str(c)
        for c in exit_.ctx.get_ca_certs()))
    check('Surfshark\'s is not a renewed one',
          not px.Exit('1.2.3.4', 443, 'de.prod.surfshark.com', 'a', 'b').renewed)


def roster(api, tmp):
    print('the roster')
    accounts.STORE = os.path.join(tmp, 'accounts.json')
    accounts.windscribe._lock_down = lambda path: True
    app = window.Api.__new__(window.Api)
    app._tb_pending, app._settings = None, {}
    app._engine = types.SimpleNamespace(providers=None)
    app._sync_providers = lambda: None
    api.paid = False
    a = app.accountAdd('tunnelbear', '', 'a@example.test', SECRET)
    b = app.accountAdd('tunnelbear', 'second', 'b@example.test', SECRET)
    check('the first is in use, the next a spare',
          a['ok'] and not a['spare'] and b['ok'] and b['spare'], (a, b))
    rows = {r['label']: r for r in accounts.listing()}
    check('both can be used, each with its own data',
          all(r['signedIn'] and r['usage'].startswith('Free') for r in rows.values()), rows)
    check('and the spare is one to fall back on',
          [s['label'] for s in accounts.spares('tunnelbear')] == ['second'])
    was = window.save_settings
    window.save_settings = lambda s: None
    try:
        app.accountRemove(rows['a@example.test']['id'])
        check('removing the one in use puts the other in its place',
              tb.load_session()['email'] == 'b@example.test'
              and len([u for u in tb._store()['sessions']]) == 2, tb._store().keys())
        app.accountRemove(rows['second']['id'])
    finally:
        window.save_settings = was
    check('removing the last takes the credential too',
          not os.path.exists(tb.AUTH_FILE) and not os.path.exists(tb.ACCOUNT_FILE))
    check('it never goes into a phone\'s file or onto the server',
          accounts.TUNNELBEAR in accounts.RENEWED and not window.Api.chain_holds(
              types.SimpleNamespace(provider='tunnelbear')))


def main():
    network()
    with tempfile.TemporaryDirectory() as tmp:
        tb.AUTH_FILE = os.path.join(tmp, '.tunnelbear-auth')
        tb.ACCOUNT_FILE = os.path.join(tmp, '.tunnelbear-account')
        tb.STATE_PATH = os.path.join(tmp, 'state.json')
        tb.META_PATH = os.path.join(tmp, 'meta.json')
        proton.windscribe._lock_down = lambda path: True    # no icacls in a test
        api = tb._request = Bear()
        signing(api)
        credential(api)
        fleet(api, tmp)
        worker(tmp)
        roster(api, tmp)
    print(f'\n{len(PASS)} ok, {len(FAIL)} failed')
    return 1 if FAIL else 0


if __name__ == '__main__':
    sys.exit(main())
