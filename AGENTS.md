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

- Update servers keeps the exits that answered in the last six hours and
  changes the rest for ones that were not here lately; one that failed, and
  every other port of its address, comes last. The rule is `_choose` and
  `known` in `app/proton.py` and `protonChoose` and `protonKnown` in
  `mobile/core/proton.go`: change both together. The hash alone gave the same
  three a city for ever, blocked or not. `proton-offered.json` is what keeps
  it from going round the same two sets.

## TunnelBear

`app/tunnelbear.py` says how it works. `mobile/core/tunnelbear.go` is the same
for the phone: change both together.

- The exits are CONNECT proxies on 8080, whatever port the API writes beside
  them, and `vpn_token` is both the username and the password.
- Filtered lines cut the names of both its APIs while the exits answer. Each
  has a second address on Amazon (`_HOSTS`, `bearHosts`): keep both. They do
  answer Go's TLS client, so nothing here goes through `PlatformHttps.kt`.
- The refresh token is replaced at every use: keep the new one before using
  it, and never copy a session to a second device. For a TV the phone signs in
  once more, as with Proton (`tvLogins` in `RelayCore.kt`).
- A sign-in is one request for each press, never repeated by itself.
- Which countries and towns an account gets is what TunnelBear's lists say
  (`enabled`, `paidOnly`, `tier`), not a rule of ours. A place above the
  account's tier is answered 401.
- How much data a free account has is `data_limit_bytes`, not always 2 GB: one
  had 2 and then 101 (2026-12-31). Never write the number in a sentence.
- How long `vpn_token` lives is not known, so it is in `accounts.RENEWED` and
  goes into no phone file. The phone asks for a new one every six hours of
  use, and once a Connect when the exits turn the old one down (`askBear`).
- Update servers asks about the account first: one paid for since has more
  towns.
- The country of an exit is in its file's name (`countryOfExit`), never the
  first letters of its host: `ip-...` was read as a country called IP, and
  Proton's `node-...` as Norway.

## Windscribe and its servers' names

Whether a Windscribe server has to be named depends on the line. On one line in
Iran uploads never finished without the name; on another every handshake with
`.totallyacdn.com` in it got the filter's page back, and uploads were fine
without it (both measured 2026-12-26, `NAMED_EXITS` in `core/ovpn-proxy.py`).

- Both apps try the name, then go without, and remember that for the line:
  `Exit.connect` in `core/ovpn-proxy.py`, `mobile/core/sayname.go`. Change both
  together. A cut name comes in three ways and all three must fall back: hung
  up, answered in plain text (TLS says "wrong version number"), or silence.
- The name goes first. A cut name shows in the handshake; a missing one shows
  only when an upload hangs, so "unnamed answered" never proves a line.
- Nobody waits the silence out: after 0.6 to 1.5 s a second handshake goes
  without the name and the first to finish is used. What the line does is
  settled by the named one alone. Slow is not cut, and a dead server says
  nothing about the line. The loser is closed before CONNECT, so it is no
  sign-in.
- A line that cut it is tried again after 5, 15, then every 60 minutes, on a
  connection nobody waits for. Android starts afresh when the network changes
  (`Relay.lineChanged`, from `RelayApp.kt`).
- Past the user's server or the person's own proxy it is another line that sees
  the name: remembered apart (`roadOf`, and `VIA` in the desktop's key), and
  never what Export starts on.
- The phone file has no second try, so there the person chooses: Export's
  "Send Windscribe's server name" switch, which starts on what Relay last got
  through with here (`windscribe-name.json`), or off. Only Windscribe's names are ever
  sent: Surfshark's and Nord's are cut, whatever was chosen.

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
- WebKit drops a click when the words under the pointer change between press
  and release, which a running test does several times a second (STOP? then
  took several presses). `lin/ui/clicks.js` sends those clicks itself.
- Proton's captcha is a second view in the same window there, not a process.
  It must stay inside the window: the user turned down a window of its own.
- Only `root_helper.py` runs as root. Give it no command, path or address it
  does not check itself.
- Try it in a container before saying it works: install the .deb on Ubuntu
  24.04, then `relay --demo` under Xvfb. The adapter needs
  `--cap-add NET_ADMIN --device /dev/net/tun`, and has the container's own
  network to break rather than this PC's.

## Timing the servers (Settings, Servers)

One question, how long you have: a ruler whose stops are the ways of choosing
which servers are timed. The user chose this design of three.

- What a choice comes to is said twice: `selected_names` in `app/sweep.py`, and
  `PickTimed` in `mobile/core/timing.go`. The stops of the ruler too: `stopsOf`
  in `app/ui/app.js` and `PlanTiming`. Change both together.
- Windows brings each server up in OpenVPN, and the connection drops for it
  (`drops` in the plan, which the page's words go by). Linux
  (`app/signtest.py`) and Android (`mobile/core/timing.go`) ping it and sign in
  instead, and nothing drops: change those two together.
- Every one timed is a sign-in, and every site opened from it one more. Three
  at once, 40 and then one every two seconds an account, NordVPN 4 and then one
  in fifteen; after eight refusals in a row the provider is left alone. More
  than that is how an account gets locked. The refusals are counted where the
  answer comes in, not where it is written down, which is behind.
- Firefox's and Proton's logins end in the middle of a run, so they are read
  again for each server and renewed once a minute.
- A site is asked by our own roots as well (`siteClient`): by the phone's alone
  an old one says that no server opens it.

## The desktop widget

It lies on the desktop, under every window: the user turned down one that
floats over them.

- Windows: `winwindow.settle` puts it right above the desktop's own window.
  `HWND_BOTTOM` alone is not enough: Win+D brings the desktop to the front, and
  the widget is then behind the wallpaper. `_Keeper` settles it again whenever
  another window comes to the front.
- Do not make it a child of Progman, or owned by it: that ties our input to
  Explorer's, and a hang in one hangs both.
- Linux: its type is NORMAL with keep-below. As UTILITY it lay over Relay's own
  window. "Show desktop" there hides it with the rest.

## Motion on the desktop

It is all in `app/ui/app.js`, in the block that starts at `EASE_IN`.

- `hidden` is the truth from the first moment, also while the thing is still
  leaving the screen. What reads `hidden` needs to know nothing of the motion.
- A row or a message that comes and goes: `reveal`. A menu closing: `putAway`.
  The tray of Multi connection and Export: `trayUp` and `trayDown`.
  The words of a button that is in sight: `reword`, not `textContent`.
- The pages of the settings change as they always did. The user turned down
  having them come in from the side, as they do on the phone.
- Everything can be turned back halfway, and goes on from where it is. Do not
  wait for a motion to end before the next click counts.
- A click anywhere on a row with one switch in it is a click on the switch
  (`SWITCH_ROWS`). A row with two switches in it is not one of those.
- With reduced motion asked for, nothing moves and everything still works.

## Routing rules

A rule for each app and site, shown as Relay, Direct, Blocked and Off (`relay`,
`line`, `block` and `off` in the files: do not rename those), one for
everything else, and the list of ads.

- Four places decide: `mobile/core/rules.go`, `app/split.py` with `app/tun.py`,
  `core/ovpn-proxy.py`, and `carry` in `Rules.kt`. `lists/rule-cases.json` is
  what all of them have to answer alike. Change it first, then all four.
- The order: app blocked, site blocked, the list of ads unless the site has a
  rule of its own, the app's rule, the site's, Iran, everything else. Between two
  sites the closer one wins.
- On Android an app that goes straight is not in the interface, so no block
  reaches it. Leave it that way: bank apps refuse to run inside a VPN.
- While everything else goes straight out, the line's own DNS is asked nothing:
  its answer for a filtered name is forged, and another app may need the name.
- The settings of before 0.5.1 (`split` on the desktop, `split*` on Android) stay
  in the file, and an update must change what nobody asked to change: nothing.
  A phone still sends the old names to a TV (`RulePlan.old`).
- A change on Android is taken by the running tunnel unless the apps let in
  change (`Carry.sameDoor`).
- Icons and names of programs come from `app/programs.py`, and on Linux from
  `app/lin/programs.py`: a new function in one needs its twin in the other.
- `ads.txt.gz` is made by `lists/ads.py`, never by hand, and goes out on the
  branch `fleet` beside `fleet.json`: the same warning about its name. It is
  under the GPL, and `ads-LICENSE.txt` goes wherever it goes.

## Sharing the connection

- There is no password, and the user does not want one back: Android's Wi-Fi
  settings have nowhere to put it. A new device's connections are held until
  the person allows it (`Guests` in `core/ovpn-proxy.py`, `mobile/core/guests.go`:
  change both together).
- Nothing may listen beyond the loopback without that question. The worker
  refuses without `--guests`, and `LANProxy.Start` without its `Guests`.
- Desktop remembers a device by hardware address and IP together; behind a
  repeater many devices show one hardware address. Android cannot read them,
  so there an answer lasts until sharing is turned off.
- A television shows no notification over what is playing, so `ShareGuests`
  says it in a toast there, and Relay asks once it is open (`TvGuest`). Its
  question starts on Don't allow and takes no press for the first 0.7 s: it
  comes up under a remote somebody is using.
- What a device says it is (its User-Agent) is shown only as one of our own
  words, never as the device wrote it.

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

## The person's own proxy (SOCKS5 or HTTP, in front of the exits)

- Android: it is applied in one place, `Exit.reach` in `mobile/core/exit.go`,
  and only when the exit has no `Via`, so the user's relay server is dialled
  without it. Dial an exit any other way and that dial goes around the proxy.
- Its own faults are `ErrUpstream` (`upstream.go`): the race stops at the
  first, and a running tunnel waits for the proxy (`awaitProxy`) instead of
  setting its server aside.
- The app that runs the proxy has to be out of the tunnel, or its connections
  come back to it for ever. `OwnProxy.kt` finds it: from Android 10 by
  `getConnectionOwnerUid` between `establish()` and `startTunnel`, asked as
  (proxy's address, ours), never the other way round; below that from
  `/proc/net/tcp`. -1 means not inside. `splitInto` leaves it out in every mode.
- A change under a running tunnel waits for the next connect: that tunnel was
  built without knowing whose app the proxy is.
- Phones only, not a TV: the user's choice.
- Desktop: `VIA` in `core/ovpn-proxy.py` speaks both kinds. urllib and the pin
  scripts speak only HTTP, so for a SOCKS5 one they get `app/socksbridge.py`.
  The connection itself must not go by the bridge: it ends with the window.

## Through Cloudflare (the first hop, in front of the exits)

`app/hop.py` is the desktop's and says what was measured and why. The phone's
is `HopEngine.kt` (the process), `Hop.kt` (Android) and `mobile/core/hop.go`.
Keep `hop.py` and `HopEngine.kt` alike.

- The program is Aether's release, unmodified, under AGPL-3.0: a process of its
  own, never linked in. `tunnel/first_hop.py` fetches it by digest. Its licence
  and notices go wherever it goes, and its source goes on the release page. Its
  name is said only there and in About: the window says "Through Cloudflare".
- One process a key, always. Two on one key put each other out within a
  minute, so the next is started only once the last is gone.
- Its port is open from the first moment. Up means an answer from outside
  Cloudflare (`OUTSIDE`, `hopOutside`): a session's way out can stall while
  Cloudflare's own addresses go on answering, and it is then replaced. Do not
  ask a Cloudflare address whether it works.
- Its faults are its own ("first-hop...", "not reached past Cloudflare"). A
  quiet hop is never a server's fault: it is looked at before one is changed.
- Android: `UpstreamHere()` is false for it. True, Relay looks for the app that
  runs the proxy, finds itself, and ends up leaving out every other VPN app.
- "Block connections without VPN" does not cut it off, as it does a proxy of
  the person's own: Android exempts the VPN app's uid (tried on Android 15).
- `useLegacyPackaging` stays on: Android runs a program only from where an
  app's libraries are unpacked. An APK built without `app/first-hop` hides the
  setting.
- Linux: the adapter coming up moves connections that are open already, so
  `hop_rules` in `root_helper.py` keeps the hop's on the line, and the block
  lets the same addresses out. `ip rule` takes no port range that ends in
  65535. Either key means it is in use (`hop_used` in `lin/tunnel.py`).
- The keys are the device's own: never in an export, a log, a report or what
  goes to a TV.
- Phones only, not a TV, and off until turned on or accepted. The offer comes
  once a network: the user's choice.

## The tunnel on Android

- sing-tun never tells its reader to stop, so the VPN stayed up after
  Disconnect until the next packet. `tunnel_leave.go` does it. Its test runs
  only with `-tags with_gvisor`. Drop the file once sing-tun does this itself.
- A killed process takes the VpnService with it for good, sticky or not (seen
  on Android 9 and 15). `ComebackReceiver.kt` brings a TV's connection back by
  an alarm. A phone's is not brought back.

## Motion on Android (phones)

The rule of it: what moves follows the finger one to one, goes on at the
finger's speed, and can be caught and turned back on its way. The user looked
at a film of every one of these.

- Springs come from `Move` in `ui/Motion.kt` and nowhere else: `tap` for what
  a tap opens, `free` for what a finger lets go of, `control` for a switch.
- A sheet is `Sheet` or `SheetCard`, a panel over part of a page is `Tray`
  (`ui/Sheets.kt`). One with work in it that a slip would lose, a sign-in or a
  captcha, has `holds`: it gives a little and stays.
- A page of the settings is a `Spot` with a `parent`; `PageStack` moves it.
  Do not swap pages with a bare `when`.
- A row or a message that comes and goes is in `Unfold`, a menu is a `Bubble`,
  a button's words change through `Reworded`.
- The country list: `animateItem` springs rows only when the order changes.
  While a row opens, the ones under it have no spring (`LocalOpens`), or they
  land on top of what opened.
- Haptics are few: `press` has none of its own. A tick is for something that
  changed under the finger, a buzz for the tunnel. Do not give one to every tap.
- The Android TV screens use none of this.

## The log (Android)

`mobile/core/journal.go` keeps it, `flow.go` writes a line for each connection,
`diagnose.go` is Test sites, and the screen is `LogText` in `ui/Log.kt`.

- A line that names a site or an app is written with `sites` true. It stays in
  memory and never reaches the disk.
- Kotlin's lines go through `com.erelay.relay.Log`, not `android.util.Log`, and
  are written to disk, so they must not name a site.
- The case it is for has no error: a connection that opened, sent and got
  nothing back (NO ANSWER AT ALL in `flow.go`). Keep that a warning.
- Test sites opens one connection at a time: more, and the exit answers 407.
- The file somebody shares names sites on purpose. The GitHub report
  (`Report.kt`) is public and must not: do not put the log in it.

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

## Releasing

One tag, `v0.5.0`, is one release with every app in it: the Windows zip, the
APK and the Ubuntu .deb (`.github/workflows/release.yml`). The tag must match
`versionName` in `android/app/build.gradle.kts`, `versionCode` goes up by one,
and `whatsnew.json` needs an entry for each app: 12 lines of 300 letters at
most, the apps cut the rest.

- Installed apps find an update by the tag and the file names
  (`app/updates.py`, `app/lin/host.py`, `Updates.kt`). Rename a file and they
  stop hearing of new versions.
- Copies from before 0.5.0 know only `desktop-v*` and `android-v*`. The two
  releases `desktop-v0.5.0` and `android-v0.5.0` are there for them: never
  delete them.
- The apps ask for the repository by its number, and older ones follow
  GitHub's redirect from `ovpn-pin`. Never make a new repository of that name.

A new class that Go calls into needs a
`-keep class * implements relay.<Interface>` line in
`android/app/proguard-rules.pro`, or R8 strips it from the release build.
