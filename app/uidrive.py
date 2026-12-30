"""Drive the two new sheets through what a person actually does with them.

uilayout answers "is anything in the wrong place" and ui-check answers "does
everything still do what it did". Neither answers the question these two
sheets raise, which is whether the buttons move the right files: a set-aside
that took the wrong folder would photograph perfectly.

So this one presses them for real, against a throwaway copy of the tree, and
checks the folders afterwards. Run with:

    python app/main.py --ui-drive

Nothing here connects and nothing here touches the real folders - RELAY_DATA
points the whole app at a temporary tree built by _fixture(), which is thrown
away at the end.
"""

import os
import shutil
import sys
import time

import paths
import uilayout

SETTLE = 0.45


def _out(line=''):
    sys.stdout.write(line.encode('ascii', 'replace').decode('ascii') + '\n')
    sys.stdout.flush()


class Checks:
    def __init__(self):
        self.rows = []

    def is_(self, label, got, want):
        ok = got == want
        self.rows.append((ok, label, got, want))
        _out(f"  {'ok  ' if ok else 'FAIL'}  {label:<44} "
             + (f'{got}' if ok else f'{got!r}, wanted {want!r}'))
        return ok

    def true(self, label, got):
        return self.is_(label, bool(got), True)

    def done(self):
        bad = [r for r in self.rows if not r[0]]
        _out(f"\nUI-DRIVE: {len(self.rows) - len(bad)} of {len(self.rows)} "
             f"checks passed")
        return not bad


def _files(*rel):
    p = os.path.join(paths.DATA_DIR, *rel)
    try:
        return sorted(f for f in os.listdir(p) if f.endswith('.ovpn'))
    except OSError:
        return []


def run(window):
    p = uilayout.Page(window)
    c = Checks()
    time.sleep(2.0)
    _out(f"\nUI-DRIVE - {time.strftime('%H:%M:%S')}")
    _out(f"  tree: {paths.DATA_DIR}\n")

    try:
        _drive(p, c)
    except Exception as e:
        import traceback
        _out(f"  DRIVE FAILED: {e!r}")
        traceback.print_exc()
        c.rows.append((False, 'run completed', 'threw', 'finished'))
    ok = c.done()
    window.destroy()
    sys.exit(0 if ok else 1)


def _drive(p, c):
    before_success = _files('success')
    before_pinned = _files('pinned')
    _out(f"  success/ {len(before_success)}   pinned/ {len(before_pinned)}\n")

    # -- the header mark ---------------------------------------------------
    p.do('refreshDead()', 1.2)
    c.true('header button is showing',
           p.ask("!document.getElementById('dropOpen').hidden"))
    c.is_('and says how many did not answer',
          p.ask("document.getElementById('dropOpen').dataset.n"), '3')

    # -- the sheet, opened ------------------------------------------------
    p.click('#dropOpen', 1.2)
    c.true('the sheet is open',
           p.ask("document.getElementById('dropDlg').open"))
    c.is_('the title says how many',
          p.ask("document.getElementById('dropTitle').textContent"),
          '3 servers did not answer')
    c.is_('a red square for each of them',
          p.ask("document.querySelectorAll('#dropRows [data-dead]').length"), 3)
    c.is_('and nothing is hidden yet',
          p.ask("document.getElementById('dropHidden').hidden"), True)
    # Opening it must not have moved anything. This is the whole promise.
    c.is_('opening it moved nothing', _files('success'), before_success)

    # -- test them again --------------------------------------------------
    # Only the start is stubbed: this run asks nothing of anybody's servers.
    # The answers come in the way the engine sends them.
    p.do("window.__files = [...document.querySelectorAll("
         "'#dropRows [data-dead]')].map(x => x.dataset.dead);"
         "window.__stops = 0;"
         "window.pywebview.api.testDead = async () => ({ok: true, total: 3});"
         "window.pywebview.api.cancelReach = async () => {"
         " window.__stops++; return {ok: true}; }")
    p.click('#dropTest', 0.6)
    c.is_('the button stops the test while it runs',
          p.ask("document.getElementById('dropTest').textContent"),
          'Stop testing')
    c.true('and nothing can be hidden from under it',
           p.ask("document.getElementById('dropGo').disabled"))
    p.do("window.onReach({phase: 'pinging', done: 1, total: 3,"
         " file: window.__files[0], result: {ok: null, ms: 80}})")
    c.is_('the one that answers turns green',
          p.ask("document.querySelectorAll('#dropRows [data-back]').length"), 1)
    p.do("window.onReach({phase: 'testing', done: 1, total: 1,"
         " file: window.__files[0], result: {ok: false, ms: 80}})")
    c.is_('and red again when its handshake fails',
          p.ask("document.querySelectorAll('#dropRows [data-back]').length"), 0)
    p.click('#dropTest', 0.6)
    c.is_('a second press stops it', p.ask('window.__stops'), 1)
    p.do("window.onReachDone({ok: true, code: 'dead', cancelled: true,"
         " answered: 0, tested: 1, refused: 0})", 1.8)
    c.is_('and the button is itself again',
          p.ask("document.getElementById('dropTest').textContent"),
          'Test these 3 again')
    p.do("window.onReachDone({ok: true, code: 'dead', cancelled: false,"
         " answered: 2, tested: 2, total: 3, refused: 0})", 1.8)
    c.is_('a run says how many of all of them answered',
          p.ask("document.getElementById('dropSaid').textContent"),
          '2 of 3 answered this time.')

    # -- hide -------------------------------------------------------------
    p.click('#dropGo', 2.0)
    c.is_('three left success/', len(_files('success')),
          len(before_success) - 3)
    c.is_('and their copies left pinned/', len(_files('pinned')),
          len(before_pinned) - 3)
    c.is_('they are in the hidden folder',
          (len(_files('dropped', 'success')), len(_files('dropped', 'pinned'))),
          (3, 3))
    c.is_('counted as three servers, not six files',
          p.ask("document.getElementById('dropTitle').textContent"),
          '3 servers hidden')
    c.true('with nothing left to test or hide',
           p.ask("document.getElementById('dropActs').hidden"))

    # -- show again -------------------------------------------------------
    c.true('the way back is there',
           not p.ask("document.getElementById('dropHidden').hidden"))
    p.click('#dropRestore', 2.0)
    c.is_('everything came back to success/', _files('success'), before_success)
    c.is_('and to pinned/', _files('pinned'), before_pinned)
    c.is_('and the hidden folder is empty', _files('dropped', 'success'), [])
    p.click('#dropClose', 0.6)

    # -- the source picker ------------------------------------------------
    p.click('#pick', 1.0)
    everything = p.ask("document.getElementById('listCount').textContent")
    c.true('the list head names the source',
           p.ask("document.getElementById('sourceName').textContent")
           == 'Everything')
    c.is_('and is not marked as filtered',
          p.ask("document.getElementById('sourcePick').dataset.narrow"), '0')

    p.click('#sourcePick', 1.0)
    c.true('the source sheet is open',
           p.ask("document.getElementById('srcDlg').open"))
    rows = p.ask("Array.from(document.querySelectorAll("
                 "'#srcRows .menu__row')).map(r => r.dataset.source)")
    c.true('Everything and Pinned are both offered',
           'all' in (rows or []) and 'pinned' in (rows or []))

    p.do("document.querySelector("
         "'#srcRows .menu__row[data-source=\"pinned\"]').click()", 2.2)
    c.true('choosing one closes the sheet',
           not p.ask("document.getElementById('srcDlg').open"))
    c.is_('the head says which pool is on',
          p.ask("document.getElementById('sourceName').textContent"), 'Pinned')
    c.is_('and is lit, because a filter is on',
          p.ask("document.getElementById('sourcePick').dataset.narrow"), '1')
    # listCount is places, not exits - the line has always read "All
    # locations, 99". The pool really did change; what proves it is the
    # source sheet's own numbers, which the head is now drawn from.
    c.is_('the source sheet counts places the way the head does',
          p.ask("(() => { const s = state.sources;"
                " const r = s.rows.find(x => x.key === s.source);"
                " return String(r.count); })()"),
          p.ask("document.getElementById('listCount').textContent"))
    c.true('and says how many exits are behind them',
           p.ask("(() => { const s = state.sources;"
                 " return s.rows.find(x => x.key === 'pinned').exits; })()")
           == 8)

    # Back where we found it, or every run after this one starts somewhere
    # else - and the settings file would keep it.
    p.click('#sourcePick', 1.0)
    p.do("document.querySelector("
         "'#srcRows .menu__row[data-source=\"all\"]').click()", 2.2)
    c.is_('and switching back restores the whole list',
          p.ask("document.getElementById('listCount').textContent"), everything)


def fixture():
    """A throwaway tree with three dead exits in it.

    Built before the app boots, because paths.DATA_DIR is read at import time
    by half the modules. main.py calls this from the --ui-drive branch.
    """
    import json
    import re
    import tempfile

    real = paths.DATA_DIR
    root = tempfile.mkdtemp(prefix='relay-drive-')
    for rel in ('pinned', 'success', '.state'):
        os.makedirs(os.path.join(root, rel), exist_ok=True)

    # From success/ where it holds any, and from pinned/ where it does not:
    # with neither copied there is nothing on the screen to press.
    names = []
    for rel in ('success', 'pinned'):
        src = os.path.join(real, rel)
        if len(names) < 8 and os.path.isdir(src):
            names = sorted(f for f in os.listdir(src)
                           if f.endswith('.ovpn'))[:8]
    for i, n in enumerate(names):
        base = re.sub(r'^\d{1,3}(?:\.\d+)?s-', '', n)
        timed = f'01.{i}s-{base}'
        shutil.copy(os.path.join(src, n), os.path.join(root, 'success', timed))
        shutil.copy(os.path.join(src, n), os.path.join(root, 'pinned', base))
        names[i] = timed

    # Three refused, the rest fine. `ok: null` on one of them on purpose:
    # that is what a second look leaves when it could not judge, and it must
    # not be counted as dead.
    reach = {}
    for i, n in enumerate(names):
        if i < 3:
            reach[n] = {'ok': False, 'ip': f'10.0.0.{i}', 'at': int(time.time()),
                        'why': 'timed out'}
        elif i == 3:
            reach[n] = {'ok': None, 'ip': f'10.0.0.{i}', 'at': int(time.time())}
        else:
            reach[n] = {'ok': True, 'ms': 90, 'ip': f'10.0.0.{i}'}
    with open(os.path.join(root, '.state', 'reach.json'), 'w',
              encoding='utf-8') as f:
        json.dump(reach, f)

    # The credentials, or the window opens on the sign-in sheet instead of
    # the app. Copied rather than invented so the roster reads as set up.
    for name in ('.ovpn-auth', '.windscribe-auth'):
        got = os.path.join(real, name)
        if os.path.isfile(got):
            shutil.copy(got, os.path.join(root, name))
    for name in ('accounts.json',):
        got = os.path.join(real, '.state', name)
        if os.path.isfile(got):
            shutil.copy(got, os.path.join(root, '.state', name))
    return root
