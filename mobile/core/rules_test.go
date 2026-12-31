package core

import (
	"bytes"
	"compress/gzip"
	"context"
	"encoding/json"
	"net/netip"
	"os"
	"path/filepath"
	"reflect"
	"strconv"
	"strings"
	"testing"
	"time"
)

// What each app in the table is here. The torrent apps' rule is put into the
// uids by the phone (data/Rules.kt), so the test does it too.
var caseUids = map[string]int{"one": 10101, "two": 10102, "three": 10103, "four": 10104, "torrent": 10105}

type caseRules struct {
	RulesSpec
	Apps     map[string]string `json:"apps"`
	Torrents string            `json:"torrents"`
}

func (c caseRules) spec() RulesSpec {
	c.Uids = map[string]string{}
	if c.Torrents != "" {
		c.Uids[strconv.Itoa(caseUids["torrent"])] = c.Torrents
	}
	for app, word := range c.Apps {
		c.Uids[strconv.Itoa(caseUids[app])] = word
	}
	return c.RulesSpec
}

// The table the desktop answers too. See rules.go.
func TestRuleCases(t *testing.T) {
	b, err := os.ReadFile(filepath.Join("..", "..", "lists", "rule-cases.json"))
	if err != nil {
		t.Skipf("no table to read: %v", err)
	}
	var table struct {
		Sets []struct {
			Say   string
			Rules caseRules
			Cases []struct{ App, Name, IP, Want string }
		}
	}
	if err := json.Unmarshal(b, &table); err != nil || len(table.Sets) == 0 {
		t.Fatalf("%d sets, %v", len(table.Sets), err)
	}
	for _, set := range table.Sets {
		r, err := NewRules(set.Rules.spec(), "")
		if err != nil {
			t.Fatalf("%s: %v", set.Say, err)
		}
		for _, c := range set.Cases {
			want, err := actOf(c.Want)
			if err != nil {
				t.Fatal(err)
			}
			uid, ip := -1, netip.Addr{}
			if c.App != "" {
				uid = caseUids[c.App]
			}
			if c.IP != "" {
				ip = netip.MustParseAddr(c.IP)
			}
			if got, why := r.Decide(uid, c.Name, ip); got != want || (got == Blocked) != (why != "") {
				t.Errorf("%s: %+v is %d (%s), want %d", set.Say, c, got, why, want)
			}
		}
	}
}

func gz(text string) []byte {
	var b bytes.Buffer
	z := gzip.NewWriter(&b)
	z.Write([]byte(text))
	z.Close()
	return b.Bytes()
}

func rulesFor(t *testing.T, text, dns string) *Rules {
	t.Helper()
	spec, err := ReadRules(text)
	if err != nil {
		t.Fatal(err)
	}
	r, err := NewRules(spec, dns)
	if err != nil {
		t.Fatal(err)
	}
	return r
}

func TestNoRulesAskNothing(t *testing.T) {
	var none *Rules
	for _, r := range []*Rules{none, rulesFor(t, `{}`, ""), rulesFor(t, `{"rest":"relay","iran":"off","sites":{"a.com":"off"}}`, ""),
		rulesFor(t, `{"rest":"line"}`, "")} {
		if r.Active() || r.NeedsName() || r.NeedsOwner() || r.Guards() {
			t.Errorf("%+v has nothing to decide", r)
		}
		if act, _ := r.Decide(1, "a.com", netip.Addr{}); act != ToExit {
			t.Errorf("without rules everything goes through, not %d", act)
		}
	}
	if act, _ := none.Lookup("a.com"); act != ToExit {
		t.Error("a lookup without rules")
	}
	if r := rulesFor(t, `{"sites":{"9.9.9.0/24":"line"}}`, ""); !r.Active() || r.NeedsName() || r.NeedsOwner() {
		t.Error("addresses alone need neither the name nor the app")
	}
	if r := rulesFor(t, `{"uids":{"10101":"block"}}`, ""); !r.NeedsOwner() || r.NeedsName() {
		t.Error("an app's rule needs the app alone")
	}
	if r := rulesFor(t, `{"ads":true}`, ""); !r.Active() || !r.NeedsName() {
		t.Error("ads are found by name")
	}
}

func TestRulesRefuse(t *testing.T) {
	for _, text := range []string{`{"rest":"block"}`, `{"rest":"sometimes"}`, `{"sites":{"not a domain":"line"}}`,
		`{"sites":{"a.com":"perhaps"}}`, `{"uids":{"x":"line"}}`, `{"iran":"line","iranAdd":["-bad.com"]}`} {
		spec, err := ReadRules(text)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := NewRules(spec, ""); err == nil {
			t.Errorf("%s should be refused, not ignored", text)
		}
	}
	if _, err := ReadRules(`{"rest":`); err == nil {
		t.Error("half a set of rules")
	}
	if _, err := NewRules(RulesSpec{}, "dns.example"); err == nil {
		t.Error("the direct resolver must be an address")
	}
	if r, ok := rulesFor(t, `{}`, "192.168.1.1").Resolver(); !ok || r.String() != "192.168.1.1:53" {
		t.Errorf("Resolver() = %v, %v", r, ok)
	}
}

// A name going around is asked of this line only while the rest goes through:
// the other way round, one with no rule may still belong to an app that does.
func TestLookup(t *testing.T) {
	r := rulesFor(t, `{"ads":true,"iran":"line","sites":{"a.com":"line","news.ir":"relay","b.com":"block"}}`, "")
	for name, want := range map[string]Act{"x.a.com": ToLine, "digikala.com": ToLine, "news.ir": ToExit,
		"github.com": ToExit, "b.com": Blocked, "cdn.yektanet.com": Blocked} {
		if got, _ := r.Lookup(name); got != want {
			t.Errorf("Lookup(%s) = %d, want %d", name, got, want)
		}
	}
	r = rulesFor(t, `{"rest":"line","sites":{"a.com":"relay","b.com":"line","c.com":"block"}}`, "")
	for name, want := range map[string]Act{"a.com": ToExit, "b.com": ToExit, "github.com": ToExit, "c.com": Blocked} {
		if got, _ := r.Lookup(name); got != want {
			t.Errorf("the rest straight: Lookup(%s) = %d, want %d", name, got, want)
		}
	}
}

func TestGuard(t *testing.T) {
	r := rulesFor(t, `{"guarded":[10101,-1]}`, "")
	if !r.Guards() || r.GuardsAll() || !r.Guarded(10101) || r.Guarded(10102) || r.Guarded(-1) {
		t.Error("the browsers alone")
	}
	if r = rulesFor(t, `{"guardAll":true}`, ""); !r.GuardsAll() || !r.Guarded(-1) {
		t.Error("every app")
	}
}

func TestIranPreset(t *testing.T) {
	if domains, ranges := IranCounts(); domains < 20 || ranges < 1000 {
		t.Fatalf("the preset looks empty: %d domains, %d ranges", domains, ranges)
	}
	if len(IranApps()) == 0 || len(TorrentApps()) == 0 {
		t.Error("no preset apps")
	}
	r := rulesFor(t, `{"iran":"line"}`, "")
	for _, name := range []string{"shaparak.ir", "www.digikala.com", "aparat.com", "xn--mgba3a4f16a", "WWW.APARAT.COM."} {
		if act, _ := r.Decide(-1, name, netip.Addr{}); act != ToLine {
			t.Errorf("%s should be in the preset", name)
		}
	}
	for _, name := range []string{"google.com", "telegram.org", "irish.com", "aparat.com.evil.net"} {
		if act, _ := r.Decide(-1, name, netip.Addr{}); act != ToExit {
			t.Errorf("%s should not be in the preset", name)
		}
	}
	for addr, want := range map[string]Act{"2.144.1.1": ToLine, "::ffff:2.144.1.1": ToLine, "1.1.1.1": ToExit, "2001:db8::1": ToExit} {
		if act, _ := r.Decide(-1, "", netip.MustParseAddr(addr)); act != want {
			t.Errorf("%s: %d, want %d", addr, act, want)
		}
	}
}

func TestAdList(t *testing.T) {
	l, err := ReadAds(adsCarried)
	if err != nil {
		t.Fatal(err)
	}
	if l.Len() < adsAtLeast || l.At < 1_798_000_000 {
		t.Fatalf("%d names, made at %d", l.Len(), l.At)
	}
	for name, want := range map[string]bool{"yektanet.com": true, "cdn.yektanet.com": true, "CDN.Yektanet.com.": true,
		"app-measurement.com": true, "notyektanet.com": false, "yektanet.com.evil.net": false, "com": false, "ir": false, "": false,
		// What Relay itself opens, and what nobody would forgive.
		"github.com": false, "raw.githubusercontent.com": false, "accounts.firefox.com": false, "account.proton.me": false,
		"google.com": false, "www.youtube.com": false, "web.telegram.org": false, "www.instagram.com": false,
		"digikala.com": false, "shaparak.ir": false} {
		if got := l.Has(name); got != want {
			t.Errorf("Has(%q) = %v, want %v", name, got, want)
		}
	}
	if _, err := ReadAds(gz("a.com\nb.com\n")); err == nil {
		t.Error("a list of two names is a download cut short")
	}
	if _, err := ReadAds([]byte("<html>")); err == nil {
		t.Error("a page is not a list")
	}
}

// A newer list replaces the one in use; an older, a short or a broken one
// does not, and the second place is asked when the first gives nothing.
func TestRefreshAds(t *testing.T) {
	was, dir, fetch := adsHeld.Load(), DataDir(), fleetFetch
	defer func() { adsHeld.Store(was); SetDataDir(dir); fleetFetch = fetch; adsBook.asked = time.Time{} }()
	SetDataDir(t.TempDir())

	list := func(at int, extra string) []byte {
		var b strings.Builder
		b.WriteString("# at: " + strconv.Itoa(at) + "\n")
		for i := 0; i < adsAtLeast; i++ {
			b.WriteString("n" + strconv.Itoa(i) + ".example\n")
		}
		return gz(b.String() + extra)
	}
	answers := map[string][]byte{}
	var asked []string
	fleetFetch = func(_ context.Context, host, _, _ string, _ map[string]string, _ []byte, _ time.Duration) (int, []byte, error) {
		asked = append(asked, host)
		return 200, answers[host], nil
	}
	try := func() { adsBook.asked = time.Time{}; asked = nil; RefreshAds() }

	old, _ := ReadAds(list(1000, "old.example\n"))
	adsHeld.Store(old)
	answers["raw.githubusercontent.com"], answers["cdn.jsdelivr.net"] = []byte("404"), list(900, "older.example\n")
	if try(); IsAd("older.example") || !IsAd("x.old.example") || len(asked) != 2 {
		t.Fatalf("an older list was taken (asked %v)", asked)
	}
	answers["cdn.jsdelivr.net"] = list(int(time.Now().Unix()), "new.example\n")
	if try(); !IsAd("new.example") || IsAd("old.example") {
		t.Fatal("the newer list is not in use")
	}
	if try(); len(asked) != 0 {
		t.Fatalf("a fresh list was asked for again: %v", asked)
	}
	adsHeld.Store(nil)
	if !IsAd("new.example") {
		t.Fatal("and is gone at the next start")
	}
}

func TestNoSuchName(t *testing.T) {
	q := question("ads.example.com")
	q[0], q[1] = 0x12, 0x34
	// With an EDNS record behind it, as Android sends.
	full := append(append([]byte(nil), q...), 0, 0, 41, 4, 0xd0, 0, 0, 0, 0, 0, 0)
	full[11] = 1
	a := noSuchName(full)
	if answerCode(a) != 3 || a[2]&0x80 == 0 || a[0] != 0x12 || a[1] != 0x34 || questionName(a) != "ads.example.com" {
		t.Fatalf("%x", a)
	}
	if !reflect.DeepEqual(a[12:], q[12:]) || a[11] != 0 || a[7] != 0 {
		t.Fatalf("the question back and nothing else: %x", a)
	}
	for _, bad := range [][]byte{nil, q[:8], q[:len(q)-3]} {
		if noSuchName(bad) != nil {
			t.Errorf("%x is not a question", bad)
		}
	}
}

func TestBlockedRows(t *testing.T) {
	h := newHosts()
	h.block("ads.example.com", "", false)
	h.block("ads.example.com", "Chrome", false)
	h.block("", "", false)
	for i := 0; i < stoppedLimit+5; i++ {
		h.block("n"+strconv.Itoa(i)+".example", "", false)
	}
	h.opened("1.2.3.4:443", "x.com:443", "")
	var got struct {
		Blocks int
		Rows   []hostRow
	}
	if err := json.Unmarshal([]byte(h.JSON()), &got); err != nil {
		t.Fatal(err)
	}
	if got.Blocks != stoppedLimit+7 || h.Blocks() != got.Blocks || len(got.Rows) != stoppedLimit+1 {
		t.Fatalf("%d blocks, %d rows", got.Blocks, len(got.Rows))
	}
	for _, r := range got.Rows {
		if r.Blocked == (r.Host == "x.com:443") {
			t.Errorf("%+v", r)
		}
	}
}

func BenchmarkIsAd(b *testing.B) {
	Ads()
	for i := 0; i < b.N; i++ {
		IsAd("www.some.site.example.com")
	}
}

// A name whose every block was the app's own says so: letting the name through
// would change nothing. One block of the name itself, and it no longer does.
func TestBlockedByTheAppIsSaid(t *testing.T) {
	h := newHosts()
	h.block("a.example", "Chrome", true)
	h.block("b.example", "Chrome", true)
	h.block("b.example", "", false)
	h.block("c.example", "", false)
	h.block("c.example", "Chrome", true)
	for name, want := range map[string]bool{"a.example": true, "b.example": false, "c.example": false} {
		if got := h.stopped[name].ByApp; got != want {
			t.Errorf("%s: byApp %v, want %v", name, got, want)
		}
	}
}
