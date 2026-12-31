package core

// The rules: what happens to a connection. It goes through the exit, it goes
// straight out by the phone's own line, or it does not go at all.
//
// Each app and each site can have a rule of its own, and everything without
// one does what the rest does. There is no order to get right. What is asked,
// and the first of these that has an answer gives it:
//
//	1  the app is blocked
//	2  the site is blocked
//	3  the name is on the list of ads and trackers (adlist.go), unless the
//	   site has a rule of its own
//	4  the app's rule
//	5  the site's rule
//	6  the Iran preset
//	7  the rest
//
// Between two rules for sites the closer one wins: a.example.com over
// example.com, a /24 over the /8 around it, a name over an address. So .ir can
// go straight and one site of it through the exit.
//
// An app before a site, because an app that goes straight is left out of the
// VPN altogether (RelayVpnService.splitInto) and nothing here ever sees it: any
// other order would hold for some apps and not for others. A block before
// both, because somebody who blocks a site means it for every app.
//
// The desktop decides the same things in app/split.py, app/tun.py and
// core/ovpn-proxy.py. lists/rule-cases.json is what all of them have to answer
// alike: change it first.
//
// What a connection is matched by is what the tun can know about it before
// the first byte is sent anywhere: its address, the name the phone looked
// that address up under (dnsnames.go saw the answer go past), and - when
// there is none and a name could change the answer - the name in its TLS
// ClientHello.

import (
	"encoding/json"
	"errors"
	"net/netip"
	"sort"
	"strconv"
	"strings"
)

// Act is what a rule does.
type Act uint8

const (
	NoRule  Act = iota // no rule here, or one that is kept and not in use
	ToExit             // through Relay
	ToLine             // straight out, by the phone's own line
	Blocked            // nowhere
)

// The words the settings hold and both apps share.
func actOf(word string) (Act, error) {
	switch word {
	case "relay":
		return ToExit, nil
	case "line":
		return ToLine, nil
	case "block":
		return Blocked, nil
	case "off", "":
		return NoRule, nil
	}
	return NoRule, errors.New("a rule is relay, line, block or off, not " + strconv.Quote(word))
}

// RulesSpec is a set of rules as the phone hands it over.
type RulesSpec struct {
	Rest    string            `json:"rest"`
	Ads     bool              `json:"ads"`
	Iran    string            `json:"iran"`
	IranOff []string          `json:"iranOff"` // lines of the preset taken out
	IranAdd []string          `json:"iranAdd"` // the person's own lines, put in
	Sites   map[string]string `json:"sites"`
	// Apps by uid, for those that have to be told apart inside the tun. The
	// torrent apps and the Iranian ones are among them already, as whatever
	// their own rule says.
	Uids map[string]string `json:"uids"`
	// Apps whose straight-out UDP is dropped (Settings, leak protection).
	Guarded  []int `json:"guarded"`
	GuardAll bool  `json:"guardAll"`
}

// ReadRules is a RulesSpec out of its JSON.
func ReadRules(text string) (spec RulesSpec, err error) {
	if err = json.Unmarshal([]byte(text), &spec); err != nil {
		err = errors.New("the rules did not parse: " + err.Error())
	}
	return spec, err
}

// Rules is one decided set. Built once and never changed after - a new set is
// a new Rules - so it is read from every connection's goroutine without a lock.
type Rules struct {
	rest Act
	ads  bool

	names map[string]Act // the person's own sites
	nets  []netRule      // and their addresses, the closest first

	iran      Act
	iranNames map[string]struct{}
	iranNets  []span

	uids map[int]Act

	// Apps whose UDP is never let out around the exit: browsers, whose STUN
	// would otherwise answer with this line's address from wherever the rules
	// send them straight. guardAll: every app's.
	guard    map[int]struct{}
	guardAll bool

	// The resolver of the line underneath, for names that go straight out.
	// Asked directly rather than through the exit, because a name that is
	// going to be reached from here should be answered as seen from here:
	// Iranian services answer inside Iran with addresses abroad would not.
	dns netip.AddrPort
}

type netRule struct {
	span
	bits int
	act  Act
}

// NewRules builds the rules. Every entry is normalised again here, and a bad
// one is an error rather than a rule that silently never matches. directDNS is
// the underlying network's resolver, "" when the platform did not say.
func NewRules(spec RulesSpec, directDNS string) (*Rules, error) {
	rest, err := actOf(spec.Rest)
	if err != nil {
		return nil, err
	}
	if rest == Blocked {
		return nil, errors.New("everything else cannot be blocked")
	}
	if rest == NoRule {
		rest = ToExit
	}
	r := &Rules{rest: rest, ads: spec.Ads, names: map[string]Act{}, uids: map[int]Act{},
		iranNames: map[string]struct{}{}, guard: map[int]struct{}{}, guardAll: spec.GuardAll}

	carried := false // something is set to go through the exit
	for entry, word := range spec.Sites {
		act, err := actOf(word)
		if err != nil {
			return nil, err
		}
		if act == NoRule {
			continue
		}
		norm, err := NormalizeSplitEntry(entry)
		if err != nil {
			return nil, err
		}
		carried = carried || act == ToExit
		if p, ok := asPrefix(norm); ok {
			r.nets = append(r.nets, netRule{spanOf(p), p.Bits(), act})
		} else {
			r.names[norm] = act
		}
	}
	sort.SliceStable(r.nets, func(i, j int) bool { return r.nets[i].bits > r.nets[j].bits })

	if r.iran, err = actOf(spec.Iran); err != nil {
		return nil, err
	}
	if r.iran != NoRule {
		carried = carried || r.iran == ToExit
		if err := r.addIran(spec.IranOff, spec.IranAdd); err != nil {
			return nil, err
		}
	}

	for id, word := range spec.Uids {
		uid, err := strconv.Atoi(id)
		if err != nil {
			return nil, err
		}
		act, err := actOf(word)
		if err != nil {
			return nil, err
		}
		if act != NoRule && uid >= 0 {
			r.uids[uid] = act
			carried = carried || act == ToExit
		}
	}
	for _, uid := range spec.Guarded {
		if uid >= 0 {
			r.guard[uid] = struct{}{}
		}
	}

	// The rest straight out and nothing set to go through is a VPN that
	// carries nothing. Carrying everything is the safer way to be wrong, and
	// the window says so before it comes to this.
	if r.rest == ToLine && !carried {
		r.rest = ToExit
	}

	if directDNS != "" {
		a, err := netip.ParseAddr(directDNS)
		if err != nil || !a.Is4() {
			return nil, errors.New("the direct resolver is not an IPv4 address: " + strconv.Quote(directDNS))
		}
		r.dns = netip.AddrPortFrom(a, 53)
	}
	return r, nil
}

// addIran is the preset, less what the person took out and with what they put
// in. An entry that cannot be a rule is an error here too.
func (r *Rules) addIran(off, own []string) error {
	out := map[string]bool{}
	for _, line := range off {
		out[strings.TrimSpace(line)] = true
	}
	var prefixes []netip.Prefix
	add := func(entry string) error {
		norm, err := NormalizeSplitEntry(entry)
		if err != nil {
			return err
		}
		if p, ok := asPrefix(norm); ok {
			prefixes = append(prefixes, p)
		} else {
			r.iranNames[norm] = struct{}{}
		}
		return nil
	}
	for _, list := range [][]string{listLines(iranDomains), listLines(iranIPv4)} {
		for _, line := range list {
			if out[line] {
				continue
			}
			if err := add(line); err != nil {
				return errors.New("the Iran list: " + err.Error())
			}
		}
	}
	for _, line := range own {
		if strings.TrimSpace(line) == "" {
			continue
		}
		if err := add(line); err != nil {
			return err
		}
	}
	r.iranNets = spans(prefixes)
	return nil
}

// Active is whether there is anything to decide. Without it every connection
// goes through the exit and nothing here is asked.
func (r *Rules) Active() bool {
	return r != nil && (r.ads || r.rest != ToExit || r.iran != NoRule ||
		len(r.names) > 0 || len(r.nets) > 0 || len(r.uids) > 0)
}

// NeedsName is whether a connection's name can change the answer. Without it,
// peeking at a ClientHello would cost every connection a read for nothing.
func (r *Rules) NeedsName() bool {
	return r != nil && (r.ads || len(r.names) > 0 || len(r.iranNames) > 0)
}

// NeedsOwner is whether the app behind a connection can change the answer.
// Asking costs a binder call per connection, so only when it can.
func (r *Rules) NeedsOwner() bool { return r != nil && len(r.uids) > 0 }

// up walks a name and every domain above it, until found says to stop.
func up(name string, found func(string) bool) bool {
	for name = strings.TrimSuffix(strings.ToLower(name), "."); name != ""; {
		if found(name) {
			return true
		}
		_, name, _ = strings.Cut(name, ".")
	}
	return false
}

// site is the person's own rule for where a connection goes, the closest one.
func (r *Rules) site(name string, ip netip.Addr) (act Act) {
	if len(r.names) > 0 && up(name, func(s string) bool { act = r.names[s]; return act != NoRule }) {
		return act
	}
	if ip = ip.Unmap(); ip.Is4() {
		v := be32(ip)
		for _, n := range r.nets {
			if n.lo <= v && v <= n.hi {
				return n.act
			}
		}
	}
	return NoRule
}

// iranian is whether a name or an address is on the preset. IPv4 only, like
// the tun: an IPv6 address never is.
func (r *Rules) iranian(name string, ip netip.Addr) bool {
	if r.iran == NoRule {
		return false
	}
	if up(name, func(s string) bool { _, ok := r.iranNames[s]; return ok }) {
		return true
	}
	ip = ip.Unmap()
	return ip.Is4() && inSpans(r.iranNets, be32(ip))
}

// Why a connection was blocked, for the log.
const (
	WhyApp  = "the app is blocked"
	WhySite = "the site is blocked"
	WhyAds  = "on the list of ads and trackers"
)

// Decide is the answer for one connection. uid is -1 when the app is not
// known, name is "" and ip the zero Addr where they are not. why is set for a
// block and says which kind.
func (r *Rules) Decide(uid int, name string, ip netip.Addr) (act Act, why string) {
	if r == nil {
		return ToExit, ""
	}
	app := NoRule
	if uid >= 0 {
		app = r.uids[uid]
	}
	if app == Blocked {
		return Blocked, WhyApp
	}
	site := r.site(name, ip)
	if site == Blocked {
		return Blocked, WhySite
	}
	if site == NoRule && r.ads && IsAd(name) {
		return Blocked, WhyAds
	}
	if app != NoRule {
		return app, ""
	}
	if site != NoRule {
		return site, ""
	}
	if r.iranian(name, ip) {
		return r.iran, ""
	}
	return r.rest, ""
}

// Lookup is what is done with a question for a name: Blocked is answered that
// there is no such name, ToLine is asked of the line's own resolver, and the
// rest through the exit. The app is not known: Android asks for all of them.
//
// The line's resolver only while the rest goes through the exit. The other way
// round a name with no rule may still be looked up by an app that goes
// through, and this line's answer for it is the forged one for anything
// filtered here. Through the exit every answer is the true one, and the
// connections that go straight work just as well with it.
func (r *Rules) Lookup(name string) (act Act, why string) {
	act, why = r.Decide(-1, name, netip.Addr{})
	if act == ToLine && r.rest != ToExit {
		return ToExit, ""
	}
	return act, why
}

// Guards is whether any app's UDP is held back - so an owner is asked only
// when the answer can change something. GuardsAll is every app's, and then
// none need be.
func (r *Rules) Guards() bool    { return r != nil && (r.guardAll || len(r.guard) > 0) }
func (r *Rules) GuardsAll() bool { return r != nil && r.guardAll }

// Guarded is whether this app's UDP may not go around the exit.
func (r *Rules) Guarded(uid int) bool {
	if r == nil {
		return false
	}
	_, ok := r.guard[uid]
	return r.guardAll || (uid >= 0 && ok)
}

// Resolver is the line's own resolver, when the platform said what it was.
func (r *Rules) Resolver() (netip.AddrPort, bool) {
	if r == nil || !r.dns.IsValid() {
		return netip.AddrPort{}, false
	}
	return r.dns, true
}

// noSuchName is the answer to a query for a name that is blocked: the question
// back, with "there is no such name". An answer rather than silence, which an
// app would wait out and ask again. nil for what is not a one-question query.
func noSuchName(query []byte) []byte {
	if len(query) < 12 || query[4] != 0 || query[5] != 1 {
		return nil
	}
	_, pos, ok := readName(query, 12)
	if !ok || pos+4 > len(query) {
		return nil
	}
	out := append([]byte(nil), query[:pos+4]...)
	out[2] = 0x80 | query[2]&0x79 // an answer, to the same kind of question
	out[3] = 0x80 | 3             // recursion there is, the name there is not
	for i := 6; i < 12; i++ {
		out[i] = 0
	}
	return out
}
