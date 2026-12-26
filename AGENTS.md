# Relay (RelayApp on GitHub, ovpn-pin on disk): read before changing anything

Things that have already broken more than once. Each one has a fix in the
code; break it again and the user sees the same bug again.

## Exit certificates: "the certificate at <ip> does not verify"

Providers move their exits to new CAs, and older Android phones lack newer
public roots. Go does not fetch a root the phone's store lacks. This has
already happened three times: Surfshark (Sectigo R46), Firefox/Fastly (Sectigo
E46), then Firefox/Fastly again (GlobalSign Root E46).

- Do not fix it by adding one root. The Go core already embeds Mozilla's whole
  bundle, `mobile/core/roots/mozilla-bundle.pem`, on top of the phone's store
  (`roots.go`). If a provider's root is missing from it, refresh the bundle
  from https://curl.se/ca/cacert.pem.
- Add every root a provider is known to chain to (its SHA-256) to
  `TestExitRootsCarryProvidersRoots` in `mobile/core/roots_test.go`.
- Desktop: `core/ovpn-proxy.py` `FASTLY_ROOT` carries the Fastly roots. Python
  on Windows sees only roots already in the store, so a new Fastly root goes
  there too.
- See what an exit serves: `openssl s_client -connect <ip>:<port> -servername
  <name> -alpn http/1.1 -showcerts`. Prove a fix with the embedded roots alone,
  without the system store. That is an old phone's worst case.

Details and history: `note.md`, "Exit certificates".

## Firefox VPN on Android

- `api.accounts.firefox.com` (Fastly) answers Go's TLS client with an empty
  406, whatever the headers. The account calls go through Android's own HTTPS
  (`PlatformHttps.kt`, wired in by `mobile/core/fxhttps.go`). Do not move them
  back into Go, and do not disguise Go as a browser.
- In `FirefoxLogin.kt`, never run the session trade inside the
  `LaunchedEffect(phase)` that sets `phase`: changing the key cancels it, and
  the window hangs on "Signed in as".
- `vpn.mozilla.org` and the server list do answer Go.

## Proton VPN

- The port is part of the exit (`.pv.<port>.` in the config's name). In Go
  dial with `Server.ProxyPort()` or `ExitPort(provider, file)`, never
  `ProxyPortFor("proton")`. The name must be sent: no SNI, no handshake.
- The proxy login lasts ten minutes and Proton replaces both session tokens at
  every refresh. Keep the new session before using it, and never copy one
  session to a second device: that is why TV linking leaves Proton out.
- Sign-in goes as `Other`; only the request for the proxy login goes as the
  browser extension (`APP_VERSION` in `app/proton.py`, `protonExtension` in
  `mobile/core/proton.go`: change both together). The user agreed to that one.
- Proton has a free list (tier 0) and a paid one, and they share no server. An
  account is given only its own. Which one is on disk is in
  `proton-fleet.json`; anything that changes the account in use has to fetch
  again when it does not match (`_other_list` in `app/main.py`, `fitsFleet` in
  `RelayCore.kt`).

## Windscribe and its servers' names

Whether a Windscribe server has to be named depends on the line. On one line in
Iran uploads never finished without the name; on another every handshake with
`.totallyacdn.com` in it got the filter's page back, and uploads were fine
without it (both measured 2026-12-26, `NAMED_EXITS` in `core/ovpn-proxy.py`).

- `Exit.connect` tries the name, then goes without, and remembers that for the
  line. A cut name comes in three ways and all three must fall back: hung up,
  answered in plain text (TLS says "wrong version number"), or silence.
- Anything with no second try (the phone file, `app/phoneexport.py`) must not
  send the name.

## The desktop app on Linux

One copy of the page and the engine serves both systems. `app/lin` puts Linux
versions of the Windows modules in place, and `app/build_deb.py` makes the
package.

- Reword a sentence with "Windows" in it, or a line `FRAMES` names, and
  `app/lin/wording.py` needs the same change: the build and `lin-test.py` stop
  on text that is no longer there. A new sentence that says "Windows" needs an
  entry of its own.
- A new call into Windows (ctypes, winreg, PowerShell) needs a stand-in in
  `app/lin/host.py` or `gtkwin.py`. A new function in `winwindow.py` needs one
  of the same name in `gtkwin.py`.
- Leave nothing of pywebview's `js/` out of the package. Without its
  `lib/polyfill.js` the scripts load in the order the disk lists them, and on
  some machines the window came up empty.
- pywebview gives WebKit a script's length in letters where bytes are meant.
  `gtkwin.whole()` makes up for it. A script sent any other way does not run
  once it holds more than a few letters past ASCII, such as a Persian name.
- GTK is touched from its own thread only: `gtkwin.on_main()`.
- A page with a transparent root gets the body's background over all of it,
  corners included (`lin/ui/card.css`).
- Proton's captcha is a second view in the same window there, not a process.
  It must stay inside the window: the user turned down a window of its own.
- Only `root_helper.py` runs as root. Give it no command, path or address it
  does not check itself.
- Try it in a container before saying it works: install the .deb on Ubuntu
  24.04, then `relay --demo` under Xvfb. The adapter needs
  `--cap-add NET_ADMIN --device /dev/net/tun`, and has the container's own
  network to break rather than this PC's.

## Releasing Android

Pushing an `android-v*` tag builds, signs and publishes the APK in CI
(`.github/workflows/release.yml`). The tag must match `versionName` in
`android/app/build.gradle.kts`. A new class that Go calls into needs a
`-keep class * implements relay.<Interface>` line in
`android/app/proguard-rules.pro`, or R8 strips it from the release build.
