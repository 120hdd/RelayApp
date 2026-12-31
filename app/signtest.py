"""Timing the servers by signing in to them, where openvpn cannot do it.

sweep.py's run connects each server with openvpn and is a Windows script.
On Linux Relay reaches an exit through its proxy, so that is what is timed
here: a ping, then the account's own sign-in, a few servers at a time. The
connection that is up is never touched, and the answers go where the country
list reads its times from.

The same page, the same choices and the same events as sweep.py. The phone's
is mobile/core/timing.go: change both together.
"""

import concurrent.futures as cf
import json
import math
import os
import shutil
import threading
import time

import accounts
import sweep
import upstream

# Servers asked at once. Each is a sign-in, and more than about five at a time
# and some providers answer 407 to all of them.
AT_ONCE = 3
# What a server costs when the account's own pace does not set it.
SECONDS_EACH = 2.0
PING_WAIT = 4
SIGN_IN_WAIT = 6
SITE_WAIT = 15
# This many refusals of the account in a row and its provider is left alone:
# going on is how an account gets locked.
REFUSALS = 8
SAVE_EVERY = 12

OWNERS_URL = ('http://ip-api.com/batch?fields='
              'status,query,country,city,isp,org,as,asname')


class SignTest(sweep.Sweep):
    """sweep.Sweep, with the run done here."""

    signs_in = True

    def __init__(self):
        super().__init__()
        self.halt = threading.Event()
        self.renewing, self.renewed = threading.Lock(), {}
        # Set by whoever starts a run: points the engine the way connecting
        # would go, and gives back how to undo that.
        self.aim = None

    # -- before it starts --------------------------------------------------

    def offered(self, engine):
        """{file: server} of the ones connecting would choose from: there
        is an account for no others."""
        have = {}
        out = {}
        for s in engine.servers():
            path = engine.auth_file_for(s)
            if path not in have:
                have[path] = os.path.isfile(path)
            if have[path]:
                out[s.file] = s
        return out

    def minutes(self, engine, names, sites):
        """By the slowest of two things: the servers a few at a time, and the
        pace the busiest account may sign in at. A site is a sign-in more."""
        per = {}
        for name in names:
            path = engine.auth_file_for(name)
            per[path] = per.get(path, 0) + 1 + sites
        budget = engine.signins
        paced = max((max(0, n - budget.limits.get(p, (budget.burst, 0))[0])
                     * budget.limits.get(p, (0, budget.every))[1]
                     for p, n in per.items()), default=0)
        flat = sum(per.values()) * SECONDS_EACH / AT_ONCE
        return max(1, math.ceil(max(paced, flat) / 60))

    def blockers(self, engine, folder=None, ask_windows=True,
                 through='provider'):
        folder = folder or engine.folder
        if not sweep.configs_in(folder):
            return [{'kind': 'no-configs',
                     'say': 'There are no servers here yet. Get them under '
                            'Accounts first.'}]
        if not self.offered(engine):
            return [{'kind': 'no-account',
                     'say': 'Sign in under Accounts first. Relay times the '
                            'servers with your account.'}]
        if engine.running() and not engine.vantage:
            return [{'kind': 'connected',
                     'say': 'Disconnect first. Through a connection, the '
                            "times would be the connection's."}]
        return []

    # -- running it --------------------------------------------------------

    def cancel(self):
        if self.state != 'running':
            return {'ok': False}
        self.halt.set()
        self.engine.cancelled.set()      # what is waiting for its turn
        return {'ok': True}

    def _run(self, folder, into, total, sites, scope, chosen, first, emit):
        self.halt.clear()
        self.engine.cancelled.clear()
        emit({'phase': 'starting', 'total': total})
        undo = None
        try:
            undo = self.aim() if self.aim else None
            said = self._ask_all(folder, sites, scope, chosen, first, emit)
        except Exception as e:                   # the page must hear of it
            said = str(e) or 'The test did not run.'
        finally:
            if undo:
                undo()
        self._finish(emit, error=said, cancelled=self.halt.is_set())

    def _ask_all(self, folder, sites, scope, chosen, first, emit):
        """None, or what stopped it."""
        engine = self.engine
        by_file = self.offered(engine)
        pool = [by_file[n] for n in sweep.selected_names(
            folder, scope, chosen, first, by_file)]
        pool, creds = engine.with_credentials(pool)
        pool = [s for s in pool if not engine._still(
            engine.turned_away, engine.auth_file_for(s))]
        if not pool:
            return ('This account was turned away everywhere just now. It is '
                    'left alone for a few minutes, so the provider does not '
                    'lock it.')
        if engine.answered_here():
            return ('Another VPN is on. Its tunnel would answer for every '
                    'server, so turn it off first.')

        found = engine.reach()
        refused, given_up, lock = {}, set(), threading.Lock()
        was_up = engine.running()
        ended = []

        def one(s):
            if self.halt.is_set() or s.provider in given_up:
                return None
            if engine.running() and not was_up and not engine.vantage:
                # Connected in the middle of it: from here on every time would
                # be the connection's.
                ended.append('Stopped, because Relay connected. What was '
                             'timed before that is kept.')
                self.halt.set()
                return None
            got = self._ask(s, creds, sites)
            # Counted here and not where the answers are written down: that
            # can be dozens of sign-ins behind.
            if got:
                with lock:
                    if got[1].get('ok'):
                        refused[s.provider] = -10 ** 6      # it does take it
                    elif sweep_refused(got[1]):
                        refused[s.provider] = refused.get(s.provider, 0) + 1
                        if refused[s.provider] == REFUSALS:
                            given_up.add(s.provider)
            return got

        done = 0
        with cf.ThreadPoolExecutor(AT_ONCE) as ex:
            asked = {ex.submit(one, s): s for s in pool}
            for fut in cf.as_completed(asked):
                s, got = asked[fut], fut.result()
                if got is None:
                    continue
                row, rec = got
                done += 1
                found[s.file] = rec
                self.results.append(row)
                self.progress = {'done': done, 'total': len(pool),
                                 'name': s.file}
                emit({'phase': 'result', 'done': done, 'total': len(pool),
                      **row})
                if done % SAVE_EVERY == 0:
                    engine._save_reach(found)
        engine._save_reach(found)
        if ended:
            self.halt.clear()                    # its own doing, not Stop
            return ended[0]
        if given_up and not any(r['outcome'] == 'up' for r in self.results):
            return ('The account was turned away by every server asked, so '
                    'the rest were left alone. Check it under Accounts.')
        return None

    def _renew(self, s, creds):
        """Proton's and Firefox's login lasts minutes and a run may be
        longer: read again once a minute, which buys a new one when it is
        due."""
        if s.provider not in accounts.RENEWED:
            return
        with self.renewing:
            if time.time() - self.renewed.get(s.provider, 0) < 60:
                return
            creds[self.engine.auth_file_for(s)] = self.engine.credentials_for(s)
            self.renewed[s.provider] = time.time()

    def _ask(self, s, creds, sites):
        """One server: (row for the page, record for the list), or None when
        Stop came first."""
        engine = self.engine
        px = sweep_px()
        now = int(time.time())
        row = {'name': s.file, 'outcome': 'unreachable', 'seconds': None,
               'kept': None, 'detail': None, 'verdict': None, 'exit': None,
               'sites': [], **self.places.get(s.file, {})}
        try:
            took, ip = engine._ping(s, PING_WAIT, False)
        except Exception as e:
            if self.halt.is_set():
                return None
            row['detail'] = engine.said(e)
            return row, {'ok': False, 'ms': None, 'why': row['detail'],
                         'at': now}
        rec = {'ok': None, 'ms': int(took * 1000), 'ip': ip, 'at': now}
        try:
            self._renew(s, creds)
            took, ip, host = engine.ask_exit(s, creds, SIGN_IN_WAIT)
        except Exception as e:
            if self.halt.is_set():
                return None              # stopped, not refused
            row.update(outcome='noconnect', detail=engine.said(e))
            return row, {**rec, 'ok': False, 'why': row['detail'],
                         'check': 'login'}
        rec.update(ok=True, opened=round(took, 3), check='login')
        rec.pop('why', None)
        row.update(outcome='up', seconds=round(took, 1))
        if sites:
            path = engine.auth_file_for(s)
            user, password = creds[path]
            import paths
            way = px.Exit(ip, paths.exit_port(host, s.path), host, user,
                          password)
            for site in sites:
                if self.halt.is_set() or not engine.signins.take(
                        path, self.halt):
                    break
                try:
                    status, headers, body, _ = px.fetch(way, site, '/',
                                                        SITE_WAIT)
                    served = px.verdict_of(status, headers, body) == 'ok'
                except (OSError, ValueError):
                    served = False
                row['sites'].append({'host': site, 'served': served})
                keep_for_site(s, site, took if served else None)
        return row, rec


def sweep_px():
    import engine
    return engine.px


def sweep_refused(rec):
    import engine
    return engine.REFUSED in (rec.get('why') or '')


def keep_for_site(server, site, took):
    """A site's folder holds the servers that really served it, quickest
    first: put in, or taken out when it no longer does."""
    folder = os.path.join(sweep.sitetest_dir(), sweep.name_tag(site))
    base = sweep.base_name(server.file)
    try:
        for name in sweep.configs_in(folder):
            if sweep.base_name(name) == base:
                os.remove(os.path.join(folder, name))
        if took is not None:
            os.makedirs(folder, exist_ok=True)
            shutil.copyfile(server.path, os.path.join(
                folder, f'{sweep_px().fmt_tenths(took)}-{base}'))
    except OSError:
        pass


# -- who the addresses are rented from ---------------------------------------

def _post(url, data=None, wait=20):
    import urllib.request
    last = None
    for _label, opener in upstream.openers():
        try:
            req = urllib.request.Request(url, data=data, headers={
                'User-Agent': 'ovpn-pin',
                'Content-Type': 'application/json'})
            with opener(req, timeout=wait) as r:
                return json.loads(r.read(1 << 20).decode('utf-8', 'replace'))
        except Exception as e:
            last = e
    raise OSError(str(last) or 'no answer')


def _clean(text):
    """A cell of the table: it is separated by tabs."""
    return ' '.join(str(text or '').split())


def read_owner(o):
    """One answer of ip-api's as (ip, asn, owner, country, city), or None."""
    owner = _clean(o.get('asname') or o.get('isp') or o.get('org'))
    if not o.get('query') or not owner:
        return None
    asn = _clean(o.get('as')).split(' ')[0]
    return (o['query'], asn if asn.startswith('AS') else '', owner,
            _clean(o.get('country')), _clean(o.get('city')))


def look_up_owners(folder, timeout=600, pause=5):
    """sweep.look_up_owners without PowerShell: the same service, the same
    table, a hundred addresses a request."""
    cache = sweep.owner_cache()
    missing = sorted({ip for ip in (sweep.config_address(folder, n)
                                    for n in sweep.configs_in(folder))
                      if ip and ip not in cache})
    rows, failed = [], None
    for i in range(0, len(missing), 100):
        part = missing[i:i + 100]
        if i:
            time.sleep(pause)             # fifteen requests a minute, no more
        try:
            got = _post(OWNERS_URL, json.dumps(part).encode())
        except OSError as e:
            failed = str(e)
            break
        named = {r[0]: r for r in map(read_owner, got) if r}
        # One nobody can name is written down too, or it is asked about again
        # every time.
        rows += [named.get(ip, (ip, '', '-', '', '')) for ip in part]
    if rows:
        path = sweep.owners_path()
        os.makedirs(os.path.dirname(path), exist_ok=True)
        today = time.strftime('%Y-%m-%d')
        with open(path, 'a', encoding='utf-8', newline='\n') as f:
            f.writelines('\t'.join((*r, today)) + '\n' for r in rows)
    if failed and not rows:
        return {'ok': False,
                'error': f'The lookup did not answer: {failed}'}
    return {'ok': True, 'asked': len(rows),
            'unknown': sweep.landlords(folder)[1]}
