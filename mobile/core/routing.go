package core

// Action routing on top of split tunnelling.
//
// Split tunnelling answers one question: is this destination on the list,
// and does the mode send listed things around the exit or through it?
// PattNG-style routing needs three answers instead - proxy, direct or
// block - and a few presets that are not destinations at all: advertising
// names are blocked, BitTorrent goes direct, and UDP/443 is dropped so
// QUIC falls back to TCP. Custom rules are checked first, so a person can
// always override a preset for one site, range or app.
//
// This is deliberately a small decision layer, not a second rule engine:
// custom rules are few and checked in the order written; the advertising
// preset is a suffix map; Iran ranges keep split.go's binary search.

import (
	"bytes"
	"encoding/binary"
	"errors"
	"net/netip"
	"strconv"
	"strings"
)

// RouteAction is where one connection goes.
type RouteAction uint8

const (
	RouteProxy RouteAction = iota
	RouteDirect
	RouteBlock
)

func (a RouteAction) String() string {
	switch a {
	case RouteDirect:
		return "direct"
	case RouteBlock:
		return "block"
	default:
		return "proxy"
	}
}

// routeRule is one custom rule: exactly one of name, prefix or uid is set.
type routeRule struct {
	action RouteAction
	name   string
	prefix netip.Prefix
	uid    int
	hasUID bool
}

// RoutingOptions are the presets and custom rules from Settings.
type RoutingOptions struct {
	BlockAds      bool
	TorrentDirect bool
	BlockUDP443   bool
	// Rules are lines such as "direct example.com", "proxy 5.6.0.0/16",
	// "block ads.example" or "direct uid:10123". The Android layer turns
	// "app:org.example" into a uid before the core sees it.
	Rules []string
}

// SetRouting installs the presets and custom rules. Called once, right
// after NewSplit and before the Split is handed to a tunnel, like Guard.
func (s *Split) SetRouting(o RoutingOptions) error {
	if s == nil {
		return errors.New("no split to route with")
	}
	rules := make([]routeRule, 0, len(o.Rules))
	for _, line := range o.Rules {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		r, err := ParseRouteRule(line)
		if err != nil {
			return err
		}
		rules = append(rules, r)
	}
	s.blockAds, s.torrentDirect, s.blockUDP443 = o.BlockAds, o.TorrentDirect, o.BlockUDP443
	s.routeRules = rules
	return nil
}

// ParseRouteRule parses and normalises one custom rule, for Settings to
// validate before saving and for SetRouting to compile.
func ParseRouteRule(line string) (routeRule, error) {
	fields := strings.Fields(strings.TrimSpace(line))
	if len(fields) != 2 {
		return routeRule{}, errors.New("a rule is \"direct\", \"proxy\" or \"block\", then a domain, address, range or uid: " + strconv.Quote(line))
	}
	var action RouteAction
	switch strings.ToLower(fields[0]) {
	case "direct":
		action = RouteDirect
	case "proxy":
		action = RouteProxy
	case "block":
		action = RouteBlock
	default:
		return routeRule{}, errors.New("a rule starts with direct, proxy or block: " + strconv.Quote(line))
	}
	target := fields[1]
	if strings.HasPrefix(strings.ToLower(target), "uid:") {
		uid, err := strconv.Atoi(target[4:])
		if err != nil || uid < 0 {
			return routeRule{}, errors.New("not an app uid: " + strconv.Quote(target))
		}
		return routeRule{action: action, uid: uid, hasUID: true}, nil
	}
	norm, err := NormalizeSplitEntry(target)
	if err != nil {
		return routeRule{}, err
	}
	if p, ok := asPrefix(norm); ok {
		return routeRule{action: action, prefix: p}, nil
	}
	return routeRule{action: action, name: norm}, nil
}

// NormalizeRouteRule is ParseRouteRule in the form Settings keeps. An
// app:package target is kept as written apart from case, because only the
// platform can turn a package name into the uid the core matches.
func NormalizeRouteRule(line string) (string, error) {
	fields := strings.Fields(strings.TrimSpace(line))
	if len(fields) == 2 && strings.HasPrefix(strings.ToLower(fields[1]), "app:") {
		pkg := strings.ToLower(fields[1][4:])
		if pkg == "" || strings.ContainsAny(pkg, "/\\") {
			return "", errors.New("not an app package: " + strconv.Quote(fields[1]))
		}
		// Reuse the action check.
		if _, err := ParseRouteRule(fields[0] + " uid:0"); err != nil {
			return "", err
		}
		return strings.ToLower(fields[0]) + " app:" + pkg, nil
	}
	r, err := ParseRouteRule(line)
	if err != nil {
		return "", err
	}
	switch {
	case r.hasUID:
		return r.action.String() + " uid:" + strconv.Itoa(r.uid), nil
	case r.name != "":
		return r.action.String() + " " + r.name, nil
	default:
		return r.action.String() + " " + r.prefix.String(), nil
	}
}

func (r routeRule) matches(name string, ip netip.Addr, uid int) bool {
	switch {
	case r.hasUID:
		return uid >= 0 && uid == r.uid
	case r.name != "":
		return name != "" && domainUnder(name, r.name)
	default:
		return ip.IsValid() && r.prefix.Contains(ip.Unmap())
	}
}

// domainUnder is whether name is domain or below it, without allocating
// the parent names NameListed walks through.
func domainUnder(name, domain string) bool {
	name = strings.TrimSuffix(strings.ToLower(name), ".")
	return name == domain || strings.HasSuffix(name, "."+domain)
}

// customAction is the first custom rule that matches, in written order.
func (s *Split) customAction(name string, ip netip.Addr, uid int) (RouteAction, bool) {
	if s == nil {
		return RouteProxy, false
	}
	for _, r := range s.routeRules {
		if r.matches(name, ip, uid) {
			return r.action, true
		}
	}
	return RouteProxy, false
}

// HasRouteRules is whether any preset or custom rule can change a decision.
func (s *Split) HasRouteRules() bool {
	return s != nil && (s.blockAds || s.torrentDirect || s.blockUDP443 || len(s.routeRules) > 0)
}

// NeedsRouteOwner is whether a custom app rule makes the owner worth asking.
func (s *Split) NeedsRouteOwner() bool {
	if s == nil {
		return false
	}
	for _, r := range s.routeRules {
		if r.hasUID {
			return true
		}
	}
	return false
}

// NeedsRouteName is whether a name can change a routing decision.
func (s *Split) NeedsRouteName() bool {
	if s == nil {
		return false
	}
	if s.blockAds {
		return true
	}
	for _, r := range s.routeRules {
		if r.name != "" {
			return true
		}
	}
	return false
}

// TorrentDirect is whether BitTorrent is sent around the exit.
func (s *Split) TorrentDirect() bool { return s != nil && s.torrentDirect }

// AdBlocked is whether a name is on the advertising preset.
func (s *Split) AdBlocked(name string) bool {
	if s == nil || !s.blockAds || name == "" {
		return false
	}
	name = strings.TrimSuffix(strings.ToLower(name), ".")
	for {
		if _, ok := adDomains[name]; ok {
			return true
		}
		i := strings.IndexByte(name, '.')
		if i < 0 {
			return false
		}
		name = name[i+1:]
	}
}

// presetAction is the decision before split tunnelling and before any
// payload is read: custom rules, then ads, then UDP/443. The bool says a
// rule decided; false means "ask the split".
func (s *Split) presetAction(name string, ip netip.Addr, uid int, udp bool, port uint16) (RouteAction, bool) {
	if a, ok := s.customAction(name, ip, uid); ok {
		return a, true
	}
	if s.AdBlocked(name) {
		return RouteBlock, true
	}
	if udp && port == 443 && s != nil && s.blockUDP443 {
		return RouteBlock, true
	}
	return RouteProxy, false
}

// DNSAction decides a lookup by name alone: custom rules and ads. A name
// with no rule is left to DirectDNS and the exit.
func (s *Split) DNSAction(name string) (RouteAction, bool) {
	if a, ok := s.customAction(name, netip.Addr{}, -1); ok {
		return a, true
	}
	if s.AdBlocked(name) {
		return RouteBlock, true
	}
	return RouteProxy, false
}

// nxdomain answers a blocked lookup at once, so an app does not wait for a
// timeout or fall back to a resolver outside the tunnel. Only the header
// and question are echoed, with the response and NXDOMAIN bits set.
func nxdomain(query []byte) []byte {
	if len(query) < 12 {
		return nil
	}
	// Find the end of the question: labels, root, QTYPE and QCLASS.
	pos := 12
	for pos < len(query) {
		n := int(query[pos])
		pos++
		if n == 0 {
			break
		}
		if n&0xC0 != 0 || pos+n > len(query) {
			return nil
		}
		pos += n
	}
	if pos+4 > len(query) {
		return nil
	}
	out := make([]byte, pos+4)
	copy(out, query[:pos+4])
	out[2] |= 0x80                  // response
	out[3] = (out[3] & 0x70) | 0x03 // NXDOMAIN, recursion available left clear
	binary.BigEndian.PutUint16(out[6:8], 0)
	binary.BigEndian.PutUint16(out[8:10], 0)
	binary.BigEndian.PutUint16(out[10:12], 0)
	return out
}

var torrentHandshake = []byte("\x13BitTorrent protocol")

// IsTorrentTCP is the peer handshake every BitTorrent client opens with.
// Encrypted peers (MSE/PE) do not send it in the clear and are not guessed
// at: a wrong guess would send an ordinary connection around the exit.
func IsTorrentTCP(first []byte) bool {
	return bytes.HasPrefix(first, torrentHandshake)
}

// IsTorrentUDP recognises the two UDP shapes that name themselves: a
// tracker connect request (the fixed connection id, action 0) and DHT
// messages (bencoded dictionaries carrying the DHT keys). uTP payloads are
// not recognised, for the same reason encrypted TCP peers are not.
func IsTorrentUDP(first []byte) bool {
	if len(first) >= 16 && binary.BigEndian.Uint64(first[:8]) == 0x41727101980 &&
		binary.BigEndian.Uint32(first[8:12]) == 0 {
		return true
	}
	if len(first) < 8 || first[0] != 'd' {
		return false
	}
	// DHT: d1:ad2:id20:... / d1:q...1:y1:q / d1:r...1:y1:r / d1:y1:e
	return bytes.Contains(first, []byte("1:y1:q")) ||
		bytes.Contains(first, []byte("1:y1:r")) ||
		bytes.Contains(first, []byte("1:y1:e")) ||
		bytes.HasPrefix(first, []byte("d1:ad2:id20:"))
}

// adDomains is a small, hand-kept preset of advertising and tracking
// endpoints. It is not a downloaded blocklist: Relay embeds its lists so
// they work on a filtered line, and a megabyte of somebody else's list is
// a maintenance promise this app does not make. Custom block rules cover
// anything a person still sees.
var adDomains = func() map[string]struct{} {
	names := []string{
		"doubleclick.net", "googlesyndication.com", "googleadservices.com",
		"google-analytics.com", "googletagmanager.com", "googletagservices.com",
		"adservice.google.com", "pagead2.googlesyndication.com",
		"adsbygoogle.com", "admob.com", "app-measurement.com",
		"connect.facebook.net", "analytics.twitter.com", "ads.twitter.com", "ads-api.twitter.com",
		"analytics.tiktok.com", "ads.tiktok.com", "business-api.tiktok.com",
		"snap.licdn.com", "px.ads.linkedin.com", "ads.linkedin.com",
		"bat.bing.com", "ads.microsoft.com", "clarity.ms",
		"amazon-adsystem.com", "aax.amazon-adsystem.com",
		"adsrvr.org", "adnxs.com", "rubiconproject.com", "pubmatic.com",
		"openx.net", "smartadserver.com", "criteo.com", "criteo.net",
		"taboola.com", "outbrain.com", "mgid.com", "revcontent.com",
		"adcolony.com", "applovin.com", "unityads.unity3d.com",
		"vungle.com", "chartboost.com", "inmobi.com", "mopub.com",
		"scorecardresearch.com", "quantserve.com", "comscore.com",
		"hotjar.com", "fullstory.com", "mixpanel.com", "amplitude.com",
		"segment.io", "appsflyer.com",
		"adjust.com", "kochava.com", "singular.net", "tenjin.io",
		"mc.yandex.ru", "an.yandex.ru", "ads.yandex.ru",
		"top-fwz1.mail.ru", "counter.yadro.ru",
		"adform.net", "adroll.com", "bidswitch.net", "casalemedia.com",
		"contextweb.com", "districtm.io", "everesttech.net", "eyeota.net",
		"indexexchange.com", "lijit.com", "mathtag.com", "media.net",
		"moatads.com", "optimizely.com",
		"quantcast.com", "sharethrough.com", "sovrn.com", "spotxchange.com",
		"teads.tv", "tribalfusion.com", "triplelift.com", "yieldmo.com",
		"zedo.com", "zemanta.com", "adikteev.com", "admitad.com",
		"adsterra.com", "propellerads.com", "popads.net", "popcash.net",
		"exoclick.com", "juicyads.com", "trafficjunky.net", "hilltopads.net",
		"clickadu.com", "adcash.com", "bidvertiser.com", "yllix.com",
	}
	m := make(map[string]struct{}, len(names))
	for _, n := range names {
		m[n] = struct{}{}
	}
	return m
}()
