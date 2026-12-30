# Privacy policy

Relay has no analytics, advertising, crash-reporting service, or background
telemetry. It does not transfer information to networked systems unless the
user requests or enables a feature that needs that transfer. Two things happen
without a click: the apps ask GitHub for the public list of releases a little
after they open and every six hours, to show the Update button, and, with
Iranian sites set to Direct and Leak protection off, names are asked of
the line's DNS server as described under routing rules.

When the user connects, Relay sends network traffic and the chosen provider's
service credentials to that provider's proxy endpoints. If the user configures
their own tunnel, traffic and tunnel credentials are also sent to that server
and its configured CDN. Connection checks may contact Cloudflare's trace and
DNS-over-HTTPS services. Pinning, server refresh, address-owner lookup, and site
tests contact the providers and lookup/test services named by those actions.

"Through Cloudflare" is off until the user turns it on or accepts it when Relay
offers it. The first time, it registers the device with Cloudflare WARP, under
Cloudflare's terms: Cloudflare receives a public key and random identifiers made
on the device for this, and sees the address the request comes from. Relay's
developer receives nothing. From then on the connection to the chosen server
goes through Cloudflare, which sees the user's address, the server's address and
how much is sent, but not the sites or the provider's credentials. To know
whether it works, Relay uploads 128 KB of random bytes to cp.cloudflare.com
through it, and opens connections to 8.8.8.8 and 9.9.9.9 on which it sends
nothing. While it is off, the same upload is tried through the server after a
connect, to know whether to offer it. The key stays in Relay's own folder on the device and is not part of
exports, logs, problem reports or what is sent to a TV.

Account records are protected for the current Windows user. Provider proxy
credentials are also written locally beside the app in credential files with
Windows access controls restricted to that user. Logs, settings, sessions, and
generated configurations are kept in `%LOCALAPPDATA%\Relay`, not in the
extracted application folder. The connection log, `proxy.log`, names the sites
and addresses a connection failed for. It is kept to about 2 MB and is never
sent anywhere. On Android the last failed connects, with what the servers said,
are kept in the app's own storage. The password for the user's own relay server is kept in the
settings file there in clear text. Some
generated mobile or inline-auth configurations can contain credentials in
clear text; the app labels this behavior and does not publish those files.

Relay changes the Windows system proxy only when the user enables routing all
of Windows. It saves the previous configuration before making the change and
restores it on disconnect, exit, failed connection, or recovery after an
unclean shutdown.

When the user chooses Tunnel instead of the proxy setting, Relay asks Windows
for administrator rights and runs sing-box to add a temporary network adapter
and its routes, so that every program's traffic reaches the same connection.
DNS lookups are then sent over HTTPS to Cloudflare's 1.1.1.1 through that
connection. The adapter, its routes and its firewall filters are removed on
disconnect, exit, failed connection, or when the connection's proxy process
stops.

Routing rules, in Settings, Routing, say what goes through Relay, what goes out
directly and what is blocked. On the desktop, Iranian sites are set to Direct
from the start: connections to them leave by the user's own internet line and
are visible to that line like any traffic without a VPN. It can be changed
there. On Android that rule is Off until the user turns it on.

To recognise an Iranian site that is not on its list, the desktop app can ask
the line's own DNS server about a name, which tells the internet provider the
name of the site. Leak protection stops that. It is turned on with Iranian
sites, and from the start where the user has never set it; whoever turns it
off gets those lookups back. Leak protection also writes a WebRTC preference
into the browsers' profiles on this PC, and takes it out again when it is
turned off.

Every other rule is the user's own. Apps and sites set to Direct, or everything
without a rule when Everything else is set to Direct, leave by the user's own
line in the same way. While everything else goes through Relay, the names set
to Direct are looked up from the line's own DNS server. The lists of Iranian sites and of torrent apps are files shipped inside
the app; nothing is downloaded to use them.

Blocking ads and trackers is off until the user turns it on. Names are compared
with a list on the device, and no name is sent anywhere for it. While it is on,
the app downloads a newer copy of that list, one public file from Relay's
repository on GitHub or from the jsDelivr copy of it, through the connection
that is up. Nothing about the user is sent with that. What was blocked is shown
in the app while connected, and is not kept.

"Report a problem" puts together a text with Relay's version, the system's
version, which switches are on, which providers have an account, and the last
errors, with passwords, account names, addresses and visited sites taken out.
It is shown first and can be changed. Pressing the button opens GitHub's
new-issue page in the browser with that text; nothing is sent until the user
submits it there, and an issue is public.

Linking a TV sends, from the user's phone to their own television, the
accounts and settings the user ticks: the providers' credentials, the relay
server's key, the pinned servers and the routing rules for sites. They go straight
from one device to the other on the local network, encrypted with a key that is
only in the code on the TV's screen, works once and lasts five minutes. Relay's
developer receives none of it. Where the two share no network, the TV starts a
Wi-Fi of its own for as long as that code is shown, and the phone joins it for
the transfer. Android asks for the nearby-devices permission for that, or the
location permission before Android 13; Relay does not read the location for it.
The camera is used only while the phone scans a TV's code, and the picture is
not kept.

A problem report on a TV is opened on a phone through a page the TV serves on
the local network while the report is on its screen, at an address with a random
key in it.

"Connect when the TV starts" is off until the user turns it on. It then connects
to the chosen server after each restart without a press.

Sharing configs with other devices is done only when the user asks for it.
For each location chosen, Relay sends the user's own server the address of a
provider exit and that provider's account credentials, through the server's
API, and asks the server to save them to its configuration file so the
location keeps working after a restart. The credentials stay on the user's
server until the location is pointed elsewhere or the installer is run
again. The links Relay then shows give whoever holds them use of that
server.

To erase Relay's local data on Windows, quit it from the tray and delete both
`%LOCALAPPDATA%\Relay` and its extracted folder. On Android, uninstall the app
or clear its storage. No account or telemetry data is retained by the Relay project.
