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
  session to a second device: for a TV the phone signs in once more, sends
  that session and keeps none of it (`protonToTv` in `RelayCore.kt`).
- Sign-in goes as `Other`; only the request for the proxy login goes as the
  browser extension (`APP_VERSION` in `app/proton.py`, `protonExtension` in
  `mobile/core/proton.go`: change both together). The user agreed to that one.
- Proton has a free list (tier 0) and a paid one, and they share no server. An
  account is given only its own. Which one is on disk is in
  `proton-fleet.json`; anything that changes the account in use has to fetch
  again when it does not match (`_other_list` in `app/main.py`, `fitsFleet` in
  `RelayCore.kt`).

## Pinning on a filtered line (Android)

Surfshark, NordVPN, Proton and every DoH resolver are blocked in Iran, so
`core.Fetch` tries in this order: the live tunnel, the plain line, then an exit
of an account that already works (`helper.go`).

- Firefox's pass never goes by the helper, or it would wait for itself.
  Proton's exits are never the helper: its login needs Proton's own API.
- The helper opens few connections (`throughFew`, `sparing` in `pin.go`). More
  than about five at once and the exit answers 407 to all of them.
- `fleet.json` is the public list used when a provider does not answer. The
  app carries one and renews it from the branch `fleet` of this repo, written
  by `.github/workflows/fleet.yml`. Installed apps have that address built in:
  do not rename the branch or the file.
- A new class Go calls into for this needs its `-keep` line too, as below.

## The tunnel on Android

- sing-tun never tells its reader to stop, so the VPN stayed up after
  Disconnect until the next packet. `tunnel_leave.go` does it. Its test runs
  only with `-tags with_gvisor`. Drop the file once sing-tun does this itself.
- A killed process takes the VpnService with it for good, sticky or not (seen
  on Android 9 and 15). `ComebackReceiver.kt` brings a TV's connection back by
  an alarm. A phone's is not brought back.

## Android TV

- Google's home screen shows one icon for an app, whatever the manifest says.
  Quick connect is therefore a row of cards there (`HomeRow.kt`, pictures from
  `CardArt.kt`); `QuickActivity`'s own icon is for other home screens.
- Take the focus ring from `onFocusChanged`, never from an interaction source:
  a button focused as its screen opens had it before anything was listening.
- After a `Z` in an icon's path use an absolute `M`. Android takes a relative
  one from the wrong point, and draws a spike.
- A country is shown as its own land (`LandArt.kt`, `ui/tv/TvLand.kt`): the
  user chose it, and turned down a globe, an orb and a flag in a disc. The
  pictures in `assets/land` are made, not drawn: `android/land/ground.py`, then
  `render.py` in Blender, then `pack.py`. A new country with a flag needs all
  three, and a provider's town that is not found goes in `TOWNS` in
  `ground.py`; `LandTest` fails for either.
- `assets/land/CREDITS.txt` and the lines on the About page are what the makers
  of the height data ask for. They stay as long as the pictures do.
- What the remote is on is filled with `LIT` and its words turn dark. A row or
  a field has a ring instead.
- Calling `read_factory_settings` in Blender forgets the graphics card, and it
  goes on without a word on the processor, five times slower.

## Releasing Android

Pushing an `android-v*` tag builds, signs and publishes the APK in CI
(`.github/workflows/release.yml`). The tag must match `versionName` in
`android/app/build.gradle.kts`. A new class that Go calls into needs a
`-keep class * implements relay.<Interface>` line in
`android/app/proguard-rules.pro`, or R8 strips it from the release build.
