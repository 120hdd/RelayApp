#!/usr/bin/env python3
"""Sharing the connection: what the switch, the port and the password do.

The real Api and Engine with the demo's worker, proxy setting and firewall in
place of the real ones, so nothing is opened, moved or asked for.
"""

import atexit
import os
import shutil
import tempfile

import paths

STATE = tempfile.mkdtemp(prefix='relay-share-')
atexit.register(shutil.rmtree, STATE, ignore_errors=True)
paths.STATE_DIR = STATE

import demo                                                    # noqa: E402
import engine                                                  # noqa: E402
import main                                                    # noqa: E402

FAILED = []


def check(what, ok, got=''):
    print(('  ok    ' if ok else '  FAIL  ') + what + ('' if ok else f'   {got!r}'))
    if not ok:
        FAILED.append(what)


demo._install_engine(engine, engine.px)
demo.time.sleep = lambda s: None
main.winproxy.SystemProxy = demo.FakeSystemProxy
main.save_settings = lambda data: None
SPAWNED, ASKED = [], []
real_spawn = engine.Engine._spawn


def spawn(self, *a, **k):
    SPAWNED.append((self.port, self.listen_host(), self.lan_password))
    return real_spawn(self, *a, **k)


engine.Engine._spawn = spawn


def a_copy(up=True, rules=(), refuse=False, **settings):
    """An Api as it stands with these settings, connected or not."""
    main.load_settings = lambda: dict(settings)
    api = main.Api()
    api._emit = lambda *a: None
    api._engine.tun = demo.FakeTun()
    have = set(rules)

    def change(action, port, timeout=180, drop=None):
        ASKED.append((action, port, drop))
        if refuse:
            return False, 'Administrator rights were refused.'
        have.discard(drop)
        (have.add if action == 'add' else have.discard)(port)
        return True, ''

    engine.change_firewall = change
    engine.probe_network = lambda port, fresh=False: {
        'rule': port in have, 'found': port in have,
        'adapters': [{'ip': '192.168.1.23', 'alias': 'Wi-Fi', 'category': 'Private'}]}
    engine.port_holder = lambda port, host='127.0.0.1': None
    if up:
        api._engine.exit_info = {'ip': '1.2.3.4', 'host': 'x.prod.surfshark.com'}
        api._engine._demo_rec = {'pid': os.getpid(), 'ip': '1.2.3.4', 'name': 'x', 'since': 0,
                                 'host': api._engine.listen_host(), 'port': api._engine.port}
    SPAWNED.clear()
    ASKED.clear()
    return api, have


PW, NEW = 'first-password', 'another-password'
KEPT = {'lanSharePassword': 'plain:' + PW, 'port': 8877}

api, _ = a_copy(port=8877)
r = api.setLanShare(True)
check('no password: asked for, and nothing else happens',
      r.get('needPassword') and not r['ok'] and not ASKED and not SPAWNED
      and not api._engine.lan_share, r)
r = api.setLanShare(True, 'short')
check('...nor with one that is too short', r.get('needPassword') and not ASKED, r)
r = api.setLanShare(True, PW, '8877')
check('a password turns it on, listening on the network',
      r['ok'] and r['lanShare'] and SPAWNED == [(8877, paths.LAN_HOST, PW)], (r, SPAWNED))
check('...with one rule', ASKED == [('add', 8877, None)], ASKED)
check('...and is not kept in the clear', os.name != 'nt'
      or PW not in str(api._settings), api._settings)

r = api.saveLanShare(NEW, '9050')
check('port and password together: one restart, on the new ones',
      r['ok'] and r['port'] == 9050 and SPAWNED[1:] == [(9050, paths.LAN_HOST, NEW)],
      (r, SPAWNED))
check('...one prompt, which also takes the old rule away',
      ASKED[1:] == [('add', 9050, 8877)], ASKED)
check('...and still sharing', api._engine.lan_share and api._engine.lan_listening()
      and api._settings['port'] == 9050)
r = api.saveLanShare(PW, '9050')
check('the password alone: one restart and no prompt',
      r['ok'] and SPAWNED[2:] == [(9050, paths.LAN_HOST, PW)] and len(ASKED) == 2,
      (SPAWNED, ASKED))
r = api.setLanShare(False)
check('off: back to this PC alone, and the rule for the port in use goes',
      r['ok'] and not api._engine.lan_listening() and ASKED[2:] == [('remove', 9050, None)],
      (r, ASKED))

api, _ = a_copy(**KEPT)
r = api.setLanShare(True, PW, 9050)
check('turned on with a new port: one restart', r['ok'] and r['port'] == 9050
      and SPAWNED == [(9050, paths.LAN_HOST, PW)] and ASKED == [('add', 9050, None)],
      (r, SPAWNED, ASKED))

api, have = a_copy(refuse=True, lanShare=True, rules={8877}, **KEPT)
r = api.saveLanShare(NEW, 9050)
check('the prompt refused: nothing changed', not r['ok'] and r['lanShare'] and not SPAWNED
      and api._engine.port == 8877 and api._engine.lan_password == PW and have == {8877},
      (r, SPAWNED, have))

api, _ = a_copy(lanShare=True, rules={8877}, **KEPT)
engine.port_holder = lambda port, host='127.0.0.1': {'pid': 1}
r = api.saveLanShare(PW, 9050)
check('a port in use: said before anybody is asked', r.get('badPort') and not ASKED
      and not SPAWNED and api._engine.lan_share, r)
api._multi.slots = lambda: [{'port': 9100}]
r = api.setLanShare(True, PW, 9100)
check('...and so is one of Multi connection\'s', r.get('badPort') and not ASKED, r)
r = api.setLanShare(True, PW, 'abc')
check('...and one that is no port', r.get('badPort') and not ASKED, r)

api, _ = a_copy(up=False, **KEPT)
r = api.saveLanShare(NEW, '9050')
check('off: kept for later, and nothing is opened', r['ok'] and not r['lanShare']
      and api._engine.port == 9050 and api._engine.lan_password == NEW
      and not ASKED and not SPAWNED, (r, ASKED))
check('...the password can be read back', api.lanSharePassword() == {'ok': True, 'password': NEW})
check('...and the address is there before it is on',
      api.lanShareState()['addrs'] == ['192.168.1.23'] and not api.lanShareState()['on'])
r = api.saveLanShare('nope', 9050)
check('...but not a password no phone would take', r.get('needPassword') and not r['ok'], r)

# Both systems' firewall take the port that is being left.
if os.name == 'nt':
    import importlib
    ran = []
    fresh = importlib.reload(engine)
    fresh.run_elevated = lambda script, tag, **k: (ran.append(script), (True, ''))[1]
    fresh.change_firewall('add', 9050, drop=8877)
    check('Windows: both rules in one script', len(ran) == 1
          and ran[0].index("(8877)' ") < ran[0].index('New-NetFirewallRule')
          and "'Relay LAN share (9050)' -Direction Inbound" in ran[0], ran)

print()
print('all pass' if not FAILED else f'{len(FAILED)} failed')
raise SystemExit(1 if FAILED else 0)
