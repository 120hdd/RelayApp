"""Refresh the list of ad and tracker names that Relay can block.

One file, ads.txt.gz: a few comment lines and then one domain a line, each
meaning itself and everything under it. It is HaGeZi's "Multi Light", chosen
because it is made to break nothing and because it knows the Iranian ad
networks (Yektanet, Tapsell, Najva and the rest), which the general lists
mostly do not. The list is his, under the GPL (ads-LICENSE.txt), and goes out
as it is: nothing is added, and only the names Relay itself needs are taken
out, should one ever be on it.

Both apps carry a copy. The desktop reads it from here; Go embeds only what
is inside its own module, so this also writes mobile/core/lists. A newer one
is made twice a day by .github/workflows/fleet.yml and put on the branch
`fleet`, where the apps look for it while blocking is on.

    python lists/ads.py                 download, and write both copies
    python lists/ads.py --from FILE     use a list already downloaded
    python lists/ads.py --out FILE      write there alone (the workflow)
"""

import argparse
import calendar
import gzip
import io
import os
import re
import sys
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
NAME = 'ads.txt.gz'
COPIES = (os.path.join(HERE, NAME),
          os.path.join(os.path.dirname(HERE), 'mobile', 'core', 'lists', NAME))

SOURCE = ('https://raw.githubusercontent.com/hagezi/dns-blocklists/main/'
          'wildcard/light-onlydomains.txt')

# Fewer than this is a download cut short or a file that is not the list.
# The apps refuse a shorter one too (AT_LEAST in app/adlist.py, adsAtLeast in
# mobile/core/adlist.go).
AT_LEAST = 50_000

# What Relay itself opens, or a sign-in page does while the tunnel is up. An
# entry that would cover one of these is dropped.
NEEDED = (
    'github.com', 'api.github.com', 'raw.githubusercontent.com',
    'cdn.jsdelivr.net', 'cloudflare-dns.com', 'speed.cloudflare.com',
    'cp.cloudflare.com', 'surfshark.com', 'my.surfshark.com',
    'windscribe.com', 'api.windscribe.com', 'totallyacdn.com',
    'nordvpn.com', 'nordaccount.com', 'api.nordvpn.com', 'proton.me',
    'account.proton.me', 'verify.proton.me', 'vpn-api.proton.me',
    'protonvpn.net', 'accounts.firefox.com', 'cdn.accounts.firefox.com',
    'api.accounts.firefox.com', 'vpn.mozilla.org', 'tunnelbear.com',
    'api.tunnelbear.com', 'prod-api-dashboard.tunnelbear.com',
    'api.polargrizzly.com', 'lazerpenguin.com',
    '8tiodxhk8a.execute-api.us-east-1.amazonaws.com',
    'w6wgmwa4bd.execute-api.us-east-1.amazonaws.com')

LABEL = re.compile(r'[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?')


def valid(name):
    """A domain of two labels or more. One label would block a whole TLD."""
    labels = name.split('.')
    return (len(labels) > 1 and len(name) <= 253
            and all(LABEL.fullmatch(l) for l in labels))


def covers(name, needed=NEEDED):
    return any(n == name or n.endswith('.' + name) for n in needed)


def read(text):
    """(names, when it was made, its version) of a list as HaGeZi writes it."""
    names, at, version = set(), 0, ''
    for line in text.splitlines():
        line = line.strip()
        if line.startswith('#'):
            key, _, value = line[1:].partition(':')
            if key.strip() == 'Last modified':
                try:
                    at = calendar.timegm(time.strptime(
                        value.strip(), '%d %b %Y %H:%M UTC'))
                except ValueError:
                    pass
            elif key.strip() == 'Version':
                version = value.strip()
        elif line:
            name = line.lower().strip('.')
            if valid(name) and not covers(name):
                names.add(name)
    return names, at or int(time.time()), version


def write(names, at, version, paths):
    text = ('# HaGeZi\'s Multi Light: https://github.com/hagezi/dns-blocklists'
            ' (GPL-3.0)\n'
            f'# version: {version}\n# at: {at}\n'
            + '\n'.join(sorted(names)) + '\n')
    out = io.BytesIO()
    # No time and no name in the header: the same list is the same bytes.
    with gzip.GzipFile(filename='', mode='wb', fileobj=out, compresslevel=9,
                       mtime=0) as z:
        z.write(text.encode('ascii'))
    for path in paths:
        os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
        with open(path + '.tmp', 'wb') as f:
            f.write(out.getvalue())
        os.replace(path + '.tmp', path)
    return len(out.getvalue())


def main():
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('--from', dest='src', help='a list already downloaded')
    ap.add_argument('--out', help='write this file alone')
    args = ap.parse_args()
    if args.src:
        with open(args.src, encoding='utf-8') as f:
            text = f.read()
    else:
        with urllib.request.urlopen(SOURCE, timeout=60) as r:
            text = r.read().decode('utf-8', 'replace')
    names, at, version = read(text)
    if len(names) < AT_LEAST:
        sys.exit(f'only {len(names)} names - not writing that')
    size = write(names, at, version, (args.out,) if args.out else COPIES)
    print(f'{len(names):,} names, version {version}, {size:,} bytes')


if __name__ == '__main__':
    main()
