package core

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"
)

// fakeBear is TunnelBear's side: one account and its lists, in the shapes seen
// 2026-12-31. app/tunnelbear-test.py has the same one.
type fakeBear struct {
	mu        sync.Mutex
	n         int // tokens handed out
	mfa, paid bool
	bearer    string
	batch     int
	refuse    map[string]int
	calls     []string
}

func (f *fakeBear) install(t *testing.T) {
	f.refuse = map[string]int{}
	old := bearFetch
	bearAnswered.Clear()
	t.Cleanup(func() { bearFetch = old; bearAnswered.Clear() })
	bearFetch = func(_ context.Context, asked []address, _ string, h map[string]string, body []byte,
		_ time.Duration, _ func(int, http.Header, []byte) bool) (int, int, http.Header, []byte, error) {
		f.mu.Lock()
		defer f.mu.Unlock()
		path := asked[0].url
		for _, two := range bearHosts {
			path = strings.TrimPrefix(strings.TrimPrefix(path, two[0]), two[1])
		}
		f.calls = append(f.calls, path)
		var in map[string]string
		_ = json.Unmarshal(body, &in)
		if st := f.refuse[path]; st != 0 {
			return 0, st, http.Header{}, []byte("{}"), nil
		}
		status, head, out := f.answer(path, h["Authorization"], in)
		b, _ := json.Marshal(out)
		return 0, status, head, b, nil
	}
}

func (f *fakeBear) tokens() any {
	f.n++
	return map[string]any{"access_token": fmt.Sprintf("a%d", f.n), "refresh_token": fmt.Sprintf("r%d", f.n), "expires_in": 86400}
}

func (f *fakeBear) vpns(net int) any {
	var all []any
	for i := 1; i < 5; i++ {
		all = append(all, map[string]any{"host": fmt.Sprintf("10.%d.%d.%d", net, f.batch, i), "port": 443,
			"url": fmt.Sprintf("ip-10-%d-%d-%d.lazerpenguin.com", net, f.batch, i)})
	}
	return map[string]any{"vpns": all}
}

func (f *fakeBear) answer(path, sent string, in map[string]string) (int, http.Header, any) {
	h := http.Header{}
	no := map[string]any{"error_code": 10001, "error_message": "x"}
	switch {
	case path == "token" && in["grant_type"] == "password":
		if in["password"] != "right" {
			return 401, h, no
		}
		if f.mfa {
			return 200, h, map[string]any{"mfa_type": "totp", "login_token": "L"}
		}
		return 200, h, f.tokens()
	case path == "token":
		if in["refresh_token"] != fmt.Sprintf("r%d", f.n) {
			return 401, h, no
		}
		return 200, h, f.tokens()
	case path == "mfa":
		if in["mfa_token"] != "123456" || in["login_token"] != "L" {
			return 401, h, no
		}
		return 200, h, f.tokens()
	case path == "auth":
		if in["token"] != fmt.Sprintf("a%d", f.n) {
			return 401, h, no
		}
		f.bearer = fmt.Sprintf("b%d", len(f.calls))
		h.Set("x-amzn-remapped-authorization", "Bearer "+f.bearer)
		return 200, h, map[string]any{}
	case sent != "Bearer "+f.bearer:
		return 401, h, no
	case path == "user":
		return 200, h, map[string]any{"vpn_token": strings.Repeat("v", 40), "is_data_unlimited": f.paid,
			"data_limit_bytes": 2097152000, "tier": map[bool]int{false: 1, true: 2}[f.paid]}
	case path == "data":
		return 200, h, map[string]any{"devices": []any{
			map[string]any{"up_bytes_used": 0, "down_bytes_used": 340 << 20}, map[string]any{"up_bytes_used": nil}}}
	case path == "countries":
		row := func(iso, name string, on, paid, down bool) any {
			return map[string]any{"iso": iso, "name": name, "enabled": on, "paidOnly": paid, "down": down}
		}
		return 200, h, []any{row("DE", "Germany", true, false, false), row("US", "United States", true, false, false),
			row("UK", "United Kingdom", true, false, false), row("JP", "Japan", true, true, false),
			row("FR", "France", false, false, false), row("NO", "Norway", true, false, true)}
	case path == "regions/all":
		row := func(id int, iso, name string, tier int) any {
			return map[string]any{"id": id, "country_iso": iso, "region_name": name, "tier": tier}
		}
		return 200, h, []any{row(0, "US", "Chicago", 1), row(1, "US", "New York", 1), row(5, "US", "New York", 2),
			row(2, "US", "Dallas", 2), row(4, "DE", "Germany", 1), row(3, "FR", "Paris", 1)}
	case strings.HasPrefix(path, "vpns/regions/"):
		id := int(path[len(path)-1] - '0')
		if (id == 5 || id == 2) && !f.paid {
			return 401, h, no
		}
		if id == 4 {
			return 200, h, f.vpns(1)
		}
		return 200, h, f.vpns(90 + id)
	}
	return 200, h, f.vpns(map[string]int{"US": 2, "UK": 3, "JP": 4}[path[len(path)-2:]])
}

func (f *fakeBear) count(path string) (n int) {
	for _, c := range f.calls {
		if c == path {
			n++
		}
	}
	return n
}

func bearSignIn(t *testing.T) (BearSession, string) {
	t.Helper()
	l := NewBearLogin(" Bear@example.test ", "right")
	if want, err := l.Submit(context.Background(), time.Second); err != nil || want != "done" {
		t.Fatal(want, err)
	}
	s, token, err := l.Finish(context.Background(), time.Second)
	if err != nil {
		t.Fatal(err)
	}
	return s, token
}

func TestBearSignIn(t *testing.T) {
	ctx := context.Background()
	f := &fakeBear{}
	f.install(t)
	s, token := bearSignIn(t)
	if token != strings.Repeat("v", 40) || s.Email != "Bear@example.test" || s.Plan.Said() != "Free · 0.3 of 2 GB used" ||
		s.Plan.Limit() != "" || len(s.UID) != 16 {
		t.Fatalf("%+v %q", s, token)
	}
	// The desktop names the account alike.
	if again := NewBearLogin("bear@EXAMPLE.test", ""); again.s.UID != s.UID || again.s.Device == s.Device {
		t.Error("the same address is the same account, on another device")
	}
	b, _ := json.Marshal(s)
	if strings.Contains(string(b), "right") {
		t.Error("the password is in the session")
	}
	_, err := NewBearLogin("x", "wrong").Submit(ctx, time.Second)
	if err == nil || !strings.Contains(err.Error(), "did not accept") {
		t.Error(err)
	}
	f.refuse["token"] = 429
	if _, err = NewBearLogin("x", "right").Submit(ctx, time.Second); err == nil || !strings.Contains(err.Error(), "Wait") {
		t.Error(err)
	}
	delete(f.refuse, "token")

	f.mfa = true
	asked := f.count("token")
	l := NewBearLogin("x", "right")
	if want, err := l.Submit(ctx, time.Second); err != nil || want != "code" {
		t.Fatal(want, err)
	}
	if _, _, err := l.Finish(ctx, time.Second); err == nil {
		t.Error("finished without the code")
	}
	if _, err := l.Code(ctx, "000000", time.Second); err == nil || !strings.Contains(err.Error(), "code") {
		t.Error(err)
	}
	if want, err := l.Code(ctx, "123456", time.Second); err != nil || want != "done" {
		t.Fatal(want, err)
	}
	if _, _, err := l.Finish(ctx, time.Second); err != nil {
		t.Fatal(err)
	}
	if f.count("token") != asked+1 {
		t.Error("the password was sent more than once")
	}
}

func TestBearSessionRenews(t *testing.T) {
	ctx := context.Background()
	f := &fakeBear{}
	f.install(t)
	s, _ := bearSignIn(t)
	auths := f.count("auth")
	s, _, err := BearUser(ctx, s, time.Second)
	if err != nil || f.count("auth") != auths {
		t.Fatal("a second token that is good was replaced", err)
	}
	f.bearer = "elsewhere"
	if s, _, err = BearUser(ctx, s, time.Second); err != nil || f.count("token") != 1 {
		t.Fatal("another second token should have done", err)
	}
	// Both ran out: said, and nothing renewed behind the app's back.
	old := s
	old.AccessExp, old.BearerExp = 0, 0
	_, _, err = BearUser(ctx, old, time.Second)
	var be *BearError
	if !errors.As(err, &be) || !be.Expired || f.count("token") != 1 {
		t.Fatal(err)
	}
	fresh, err := BearRefresh(ctx, old, time.Second)
	if err != nil || fresh.Refresh != "r2" || fresh.Bearer != "" || fresh.Device != s.Device {
		t.Fatalf("%+v %v", fresh, err)
	}
	if _, _, err = BearUser(ctx, fresh, time.Second); err != nil {
		t.Fatal(err)
	}
	if _, err = BearRefresh(ctx, old, time.Second); !errors.As(err, &be) || !be.Over {
		t.Error("a refresh token used twice is a sign-in that is over", err)
	}
	f.refuse["user"] = 500
	if _, _, err = BearUser(ctx, fresh, time.Second); !errors.As(err, &be) || be.Over || be.Expired {
		t.Error("a server's fault is not the session's", err)
	}
}

func TestBearLimit(t *testing.T) {
	p := BearPlan{Max: 2097152000, Used: 2097152000, At: 1}
	if !strings.Contains(p.Limit(), "used up") {
		t.Error(p.Limit())
	}
	p.Paid = true
	if p.Limit() != "" || p.Said() != "Unlimited" {
		t.Error("a paid account has no limit")
	}
}

func bearFiles(t *testing.T, dest string) (out []string) {
	entries, err := os.ReadDir(dest)
	if err != nil {
		t.Fatal(err)
	}
	for _, e := range entries {
		if strings.Contains(e.Name(), bearMark) {
			out = append(out, e.Name())
		}
	}
	return out
}

func TestBearFleet(t *testing.T) {
	SetDataDir(t.TempDir())
	ctx := context.Background()
	f := &fakeBear{}
	f.install(t)
	s, _ := bearSignIn(t)
	dest := t.TempDir()
	other := filepath.Join(dest, "de-ber.nv.de1.proxy.nordvpn.com_1.2.3.4.ovpn")
	_ = os.WriteFile(other, []byte("x"), 0o644)
	fetch := func(known map[string]ProtonRank) BearWritten {
		t.Helper()
		places, _, err := BearServers(ctx, s, time.Second)
		if err != nil {
			t.Fatal(err)
		}
		did, err := WriteBearConfigs(dest, places, known)
		if err != nil {
			t.Fatal(err)
		}
		return did
	}
	did := fetch(nil)
	names := bearFiles(t, dest)
	// Germany, the United Kingdom, Chicago and New York; not Dallas, not
	// Japan, not what is off or down.
	if did.Total != 16 || did.Countries != 3 || did.Written != 16 || len(names) != 16 {
		t.Fatalf("%+v %v", did, names)
	}
	if !slices.Contains(names, "gb-uni.tb.ip-10-3-0-1.lazerpenguin.com_10.3.0.1.ovpn") {
		t.Error("the United Kingdom is GB everywhere else", names)
	}
	cat, err := Scan(dest)
	if err != nil {
		t.Fatal(err)
	}
	at := slices.IndexFunc(cat.Servers(), func(s Server) bool {
		return s.File == "us-new.tb.ip-10-91-0-1.lazerpenguin.com_10.91.0.1.ovpn"
	})
	if at < 0 {
		t.Fatal(names)
	}
	if one := cat.Servers()[at]; one.Addr != "10.91.0.1" || one.Name != "ip-10-91-0-1.lazerpenguin.com" ||
		one.Provider != "tunnelbear" || one.ProxyPort() != 8080 {
		t.Fatalf("%+v", one)
	}
	if n := LoadNotes()[ConfigStem("us-new.tb.ip-10-91-0-1.lazerpenguin.com_10.91.0.1.ovpn")]; n.City != "New York" {
		t.Errorf("%+v", n)
	}

	// The next time it names others: what stays, stays, and one that failed
	// makes room.
	f.batch = 1
	keep := "ip-10-1-0-2.lazerpenguin.com_10.1.0.2"
	did = fetch(map[string]ProtonRank{keep: {Level: protonStays}})
	names = bearFiles(t, dest)
	if did.Total != 16 || did.Kept != 1 || !slices.Contains(names, "de-ger.tb."+keep+".ovpn") {
		t.Fatalf("%+v %v", did, names)
	}
	// A place that cannot be asked keeps what it has.
	f.batch = 2
	f.refuse["vpns/countries/UK"] = 500
	did = fetch(nil)
	if did.Unasked != 1 || did.Kept != 4 {
		t.Fatalf("%+v", did)
	}
	if _, err := os.Stat(other); err != nil {
		t.Error("another provider's file was touched")
	}
	f.paid = true
	s, _ = bearSignIn(t)
	if did = fetch(nil); did.Countries != 4 {
		t.Errorf("a paid account has Japan and Dallas: %+v", did)
	}
}

func TestBearChoose(t *testing.T) {
	name := func(i int) string { return fmt.Sprintf("de-ger.tb.ip-1-1-1-%d.lazerpenguin.com_1.1.1.%d.ovpn", i, i) }
	known := map[string]ProtonRank{bearExitKey(name(1)): {Level: protonFailed}, bearExitKey(name(2)): {protonAnswered, 300},
		bearExitKey(name(3)): {protonAnswered, 100}}
	got := bearChoose([]string{name(1), name(6), name(7), name(8)}, []string{name(1), name(2), name(3)}, known)
	if !slices.Equal(got, []string{name(3), name(2), name(6), name(7)}) {
		t.Error(got)
	}
}

// The exit is dialled without its name, on 8080, with the newest token.
func TestBearExit(t *testing.T) {
	t.Cleanup(func() { SetTunnelbearLogin("") })
	e := NewExit("10.1.0.1", "ip-10-1-0-1.lazerpenguin.com", "old", "old")
	SetTunnelbearLogin("new")
	if e.authz() != "Basic "+base64.StdEncoding.EncodeToString([]byte("new:new")) {
		t.Error(e.authz())
	}
	if e.behindFastly() || e.isProton() || e.eitherWay() {
		t.Error("its name is not to be sent")
	}
	other := NewExit("1.1.1.1", "de-ber.prod.surfshark.com", "u", "p")
	if other.authz() != "Basic "+base64.StdEncoding.EncodeToString([]byte("u:p")) {
		t.Error("another provider's exit took TunnelBear's token")
	}
}

// A line that cuts one address: the other is asked before anything is looked
// up, and a refusal ends it.
func TestFetchAnyTriesTheOtherAddress(t *testing.T) {
	var asked []string
	status := 200
	there := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked = append(asked, r.URL.Path)
		w.Header().Set("Authorization", "Bearer x")
		w.WriteHeader(status)
	}))
	defer there.Close()
	host := strings.TrimPrefix(there.URL, "http://")
	two := []address{{"127.0.0.1", "http://127.0.0.1:1/a"}, {host, there.URL + "/b"}}
	at, got, h, _, err := fetchAny(context.Background(), two, "GET", nil, nil, 5*time.Second, bearOwn)
	if err != nil || at != 1 || got != 200 || bearHeader(h) != "x" || len(asked) != 1 {
		t.Fatal(at, got, err, asked)
	}
	status = 401
	if _, got, _, _, err = fetchAny(context.Background(), two[1:], "GET", nil, nil, 5*time.Second, bearOwn); err != nil || got != 401 || len(asked) != 2 {
		t.Fatal("a refusal with no words is an answer", got, err, asked)
	}
}
