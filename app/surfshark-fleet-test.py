#!/usr/bin/env python3
"""Surfshark's servers on disk are the number asked for: more are added, the
ones over go (surfshark.write_configs). The list and the resolvers are faked.
"""

import importlib.util
import os
import tempfile

import paths
import quickpin
import surfshark

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location(
    'ovpn_proxy', os.path.join(HERE, '..', 'core', 'ovpn-proxy.py'))
px = importlib.util.module_from_spec(spec)
spec.loader.exec_module(px)

FRA, IST = 'de-fra.prod.surfshark.com', 'tr-ist.prod.surfshark.com'


def listed(*hosts):
    return lambda timeout=None: [
        {'hostname': h, 'country': h[:2], 'code': h[3:6], 'place': 'P',
         'countryName': 'C', 'load': 1} for h in hosts]


def lookups(day=1, only=None):
    """Ten addresses a name, another ten on another day."""
    def resolve(names, per_host, **k):
        found = {n: [f'{1 + i}.{day}.{len(n)}.{ord(n[0])}' for i in range(10)][:per_host]
                 if only is None or n in only else [] for n in names}
        return found, {n: dict.fromkeys(v, 'fake') for n, v in found.items()}
    return resolve


def touch(folder, *names):
    os.makedirs(folder, exist_ok=True)
    for n in names:
        open(os.path.join(folder, n), 'w').close()


def of(folder, host):
    return sorted(f for f in os.listdir(folder) if host in f)


def in_a_folder(test):
    def run():
        was = surfshark.servers, surfshark.META_PATH, surfshark.TEMPLATE_DIR, paths.STATE_DIR
        with tempfile.TemporaryDirectory() as d:
            paths.STATE_DIR = os.path.join(d, 'state')
            surfshark.META_PATH = os.path.join(d, 'state', 'meta.json')
            surfshark.TEMPLATE_DIR = os.path.join(d, 'configs')
            surfshark.servers = listed(FRA, IST)
            try:
                test(d, os.path.join(d, 'pinned'))
            finally:
                (surfshark.servers, surfshark.META_PATH,
                 surfshark.TEMPLATE_DIR, paths.STATE_DIR) = was
    run.__name__ = test.__name__
    return run


@in_a_folder
def test_ten_then_three_then_ten(d, out):
    go = lambda n, **k: surfshark.write_configs(out, n, resolve=lookups(), **k)
    r = go(10)
    assert (r['total'], r['written'], r['removed'], r['cities']) == (20, 20, 0, 2), r
    r = go(3)
    assert (r['total'], r['written'], r['removed']) == (6, 0, 14), r
    assert len(of(out, FRA)) == len(of(out, IST)) == 3, os.listdir(out)
    r = go(10)
    assert (r['total'], r['written'], r['removed']) == (20, 14, 0), r
    r = go(10)
    assert (r['written'], r['removed'], r['kept']) == (0, 0, 20), r
    assert not os.path.exists(os.path.join(d, 'configs')), 'no inbox is made'
    path = os.path.join(out, of(out, FRA)[0])
    ip, host = px.read_config(path)
    assert host == FRA and ip in path, (ip, host)


@in_a_folder
def test_other_days_addresses_do_not_pile_up(d, out):
    for day in range(1, 6):
        r = surfshark.write_configs(out, 3, resolve=lookups(day))
        assert r['total'] == 6 and len(os.listdir(out)) == 6, (day, r)


@in_a_folder
def test_the_fastest_tested_stay_and_the_failed_go(d, out):
    names = [f'{FRA}_tcp_9.9.9.{i}.ovpn' for i in range(1, 6)]
    touch(out, *names)
    known = {names[0]: (1, 300), names[1]: (1, 40), names[2]: (4, 0),
             names[3]: (0, 0)}
    surfshark.write_configs(out, 3, resolve=lookups(),
                            rank=lambda n: known.get(n, (2, 0)))
    assert of(out, FRA) == sorted([names[0], names[1], names[3]]), of(out, FRA)
    # Room for more: what the name answers now, before one nobody tested.
    surfshark.write_configs(out, 4, resolve=lookups(),
                            rank=lambda n: known.get(n, (2, 0)))
    assert f'{FRA}_tcp_1.1.25.100.ovpn' in of(out, FRA), of(out, FRA)


@in_a_folder
def test_the_other_folders_and_the_copies_go_too(d, out):
    servers = os.path.join(d, 'servers')
    touch(out, f'{FRA}_tcp_9.9.9.1.ovpn', f'02.0s-{FRA}_tcp_9.9.9.2_9.9.9.2.ovpn')
    touch(servers, f'{FRA}_tcp_9.9.9.1.ovpn', f'01.5s-{FRA}_tcp_9.9.9.1.ovpn',
          *[f'{FRA}_tcp_8.8.8.{i}.ovpn' for i in range(20)])
    surfshark.write_configs(out, 2, also=[None, servers, out],
                            resolve=lookups(),
                            rank=lambda n: (1, 5) if '9.9.9' in n else (2, 0))
    assert of(servers, FRA) == [f'01.5s-{FRA}_tcp_9.9.9.1.ovpn'], of(servers, FRA)
    assert of(out, FRA) == [f'02.0s-{FRA}_tcp_9.9.9.2_9.9.9.2.ovpn'], of(out, FRA)


@in_a_folder
def test_what_it_did_not_make_is_left(d, out):
    mine = (f'{FRA}_tcp.ovpn',                          # a download, unpinned
            'us-nyc-st001.prod.surfshark.com_tcp_7.7.7.7.ovpn',   # static
            'de-ber.nv.de1.proxy.nordvpn.com_7.7.7.7.ovpn', 'home.ovpn')
    touch(out, *mine, 'xx-old.prod.surfshark.com_tcp_7.7.7.7.ovpn')
    r = surfshark.write_configs(out, 1, resolve=lookups())
    assert set(mine) <= set(os.listdir(out)), os.listdir(out)
    assert r['removed'] == 1 and not of(out, 'xx-old'), r


@in_a_folder
def test_no_list_or_no_lookup_loses_nothing(d, out):
    touch(out, *[f'{FRA}_tcp_9.9.9.{i}.ovpn' for i in range(4)],
          f'{IST}_tcp_9.9.9.1.ovpn')
    before = sorted(os.listdir(out))
    try:
        surfshark.write_configs(out, 2, resolve=lookups(only=()))
        raise AssertionError('nothing looked up, and nothing said')
    except quickpin.NoAnswer:
        assert sorted(os.listdir(out)) == before
    # One name that does not resolve keeps what it had.
    surfshark.write_configs(out, 2, resolve=lookups(only=(FRA,)))
    assert of(out, IST) == [f'{IST}_tcp_9.9.9.1.ovpn'], of(out, IST)

    def refuse(timeout=None):
        raise surfshark.ApiError('Connection reset by peer')
    surfshark.servers = refuse
    r = surfshark.write_configs(out, 1, resolve=lookups())
    assert 'reset' in r['unreached'] and r['cities'] == 2, r
    try:
        surfshark.write_configs(os.path.join(d, 'empty'), 1, resolve=lookups())
        raise AssertionError('no list and no servers, and nothing said')
    except surfshark.ApiError:
        pass


if __name__ == '__main__':
    for name, test in list(globals().items()):
        if name.startswith('test_'):
            test()
            print(f'ok {name}')
    print('all passed')
