package core

import (
	"bufio"
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"math/big"
	"net"
	"net/http"
	"os"
	"slices"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func timedPool(n int) []Server {
	cities := []string{"de-fra", "de-fra", "nl-ams", "fr-par"}
	var out []Server
	for i := range n {
		c := cities[i%4]
		out = append(out, Server{Addr: fmt.Sprintf("192.0.2.%d", i+1), Name: c + ".prod.surfshark.com",
			File:    fmt.Sprintf("%s.prod.surfshark.com_tcp_192.0.2.%d.ovpn", c, i+1),
			Country: c[:2], City: c[3:], Provider: "surfshark"})
	}
	return out
}

type timedHeard struct {
	mu   sync.Mutex
	rows []timedServer
	on   func(int)
}

func (h *timedHeard) OnReach(s string) {
	var r timedServer
	_ = json.Unmarshal([]byte(s), &r)
	h.mu.Lock()
	h.rows = append(h.rows, r)
	n := len(h.rows)
	h.mu.Unlock()
	if h.on != nil {
		h.on(n)
	}
}

func timingWorld(t *testing.T, ask func(Server) error, dead ...string) (asked *[]string, peak *int32) {
	t.Helper()
	SetDataDir(t.TempDir())
	if err := EnsureDirs(); err != nil {
		t.Fatal(err)
	}
	a, p, s, take := askOne, ping1, siteOpens, takeSignIn
	t.Cleanup(func() { askOne, ping1, siteOpens, takeSignIn = a, p, s, take })
	takeSignIn = func(string, <-chan struct{}) bool { return true }
	ping1 = func(s Server, _ time.Duration) error {
		if slices.Contains(dead, s.Addr) {
			return errors.New("no answer")
		}
		return nil
	}
	var mu sync.Mutex
	var names []string
	var now, top int32
	askOne = func(s Server, _ Login, _ time.Duration) (time.Duration, error) {
		n := atomic.AddInt32(&now, 1)
		defer atomic.AddInt32(&now, -1)
		mu.Lock()
		top = max(top, n)
		names = append(names, s.File)
		mu.Unlock()
		time.Sleep(3 * time.Millisecond)
		return 400 * time.Millisecond, ask(s)
	}
	return &names, &top
}

func anyLogin(Server) (Login, bool) { return Login{"u", "p"}, true }
func cityOnly(s Server) string      { return s.City }
func fine(Server) error             { return nil }

func TestTimingChoosesLikeTheDesktop(t *testing.T) {
	pool := timedPool(8)
	owners := map[string]Landlord{
		"192.0.2.1": {ASN: "AS9009", Name: "M247"}, "192.0.2.2": {ASN: "AS9009", Name: "M247"},
		"192.0.2.3": {ASN: "AS9009", Name: "M247"}, "192.0.2.5": {ASN: "AS60068", Name: "CDN77"},
		"192.0.2.6": {Name: "-"},
	}
	for scope, want := range map[string]int{TimeAll: 8, TimeLocation: 3, TimeCompany: 2, TimeCompanyLocation: 3} {
		if got := len(PickTimed(pool, owners, scope, nil)); got != want {
			t.Errorf("%s: %d, want %d", scope, got, want)
		}
	}
	if got := len(PickTimed(pool, owners, TimeAll, []string{"M247 AS9009"})); got != 3 {
		t.Errorf("one company has %d, want 3", got)
	}
	// The same location with a time in front of its name is the same one.
	if a, b := timeKey("de-fra.prod.surfshark.com_tcp_1.2.3.4.ovpn"),
		timeKey("04.2s-de-fra.prod.surfshark.com_tcp_5.6.7.8.ovpn"); a != b || a != "de-fra.prod.surfshark.com_tcp" {
		t.Errorf("%q and %q", a, b)
	}
}

func TestTimingPlanLeavesOutWhatIsNoChoice(t *testing.T) {
	timingWorld(t, fine)
	// 250 are nine minutes, the three locations of them one.
	p := PlanTiming(timedPool(250), "", nil, nil)
	if p.Scope != TimeLocation || p.Untraced != 250 || len(p.Stops) != 2 || p.Stops[0].Count != 3 || p.Stops[1].Count != 250 {
		t.Fatalf("%+v", p)
	}
	// Eight or three, it is a minute: the eight, whichever it was left on.
	p = PlanTiming(timedPool(8), "", nil, nil)
	if len(p.Stops) != 1 || p.Stops[0].Count != 8 || p.Scope != TimeAll {
		t.Fatalf("%+v", p)
	}
	// Every location once: "every address" is the same choice.
	p = PlanTiming(timedPool(8)[1:4], TimeAll, []string{"gone AS1"}, nil)
	if len(p.Stops) != 1 || p.Stops[0].Scope != TimeAll || p.Scope != TimeAll || len(p.Chosen) != 0 {
		t.Fatalf("%+v", p)
	}
	b, _ := json.Marshal(PlanTiming(nil, "", nil, nil))
	if strings.Contains(string(b), `"stops":null`) || strings.Contains(string(b), `"companies":null`) {
		t.Error(string(b))
	}
}

func TestTimingMinutesFollowTheAccountsPace(t *testing.T) {
	// 387 of one account: forty at once, then one every two seconds.
	if m := timeMinutes(timedPool(387), 0); m != 12 {
		t.Errorf("%d minutes", m)
	}
	nord := timedPool(14)
	for i := range nord {
		nord[i].Provider = "nordvpn"
	}
	if m := timeMinutes(nord, 0); m != 3 {
		t.Errorf("NordVPN: %d minutes", m)
	}
}

func TestTimingARunAsksEachOnceAndWritesItDown(t *testing.T) {
	asked, peak := timingWorld(t, fine, "192.0.2.4")
	h := &timedHeard{}
	run, err := TimeServers(timedPool(12), nil, anyLogin, cityOnly, h, nil)
	if err != nil || run.Tested != 12 || run.Up != 11 || run.Cancelled {
		t.Fatalf("%+v %v", run, err)
	}
	if len(*asked) != 11 || *peak > timeAtOnce {
		t.Errorf("%d sign-ins, %d at once", len(*asked), *peak)
	}
	for i, r := range h.rows {
		if r.Done != i+1 || r.Total != 12 || r.Place == "" {
			t.Fatalf("row %d: %+v", i, r)
		}
	}
	reach := LoadReach()
	up, down := reach[timedPool(1)[0].File], reach[timedPool(4)[3].File]
	if !up.Answered() || *up.Opened != 0.4 || up.Check != CheckLogin || up.At == 0 {
		t.Errorf("%+v", up)
	}
	if down.OK == nil || *down.OK || down.Ms != nil {
		t.Errorf("%+v", down)
	}
}

func TestTimingStopKeepsWhatWasFound(t *testing.T) {
	timingWorld(t, fine)
	stop := make(chan struct{})
	h := &timedHeard{on: func(n int) {
		if n == 5 {
			close(stop)
		}
	}}
	run, err := TimeServers(timedPool(60), nil, anyLogin, cityOnly, h, stop)
	if err != nil || !run.Cancelled || run.Tested < 5 || run.Tested > 5+timeAtOnce {
		t.Fatalf("%+v %v", run, err)
	}
	if n := len(LoadReach()); n != run.Tested {
		t.Errorf("%d written down of %d", n, run.Tested)
	}
}

func TestTimingLeavesARefusedAccountAlone(t *testing.T) {
	asked, _ := timingWorld(t, func(Server) error { return errors.New(REFUSED) })
	run, err := TimeServers(timedPool(100), nil, anyLogin, cityOnly, nil, nil)
	if !errors.Is(err, ErrTurnedAway) || len(*asked) > timeRefusals+timeAtOnce {
		t.Fatalf("%d sign-ins, %+v, %v", len(*asked), run, err)
	}
}

func TestTimingRemembersWhoOpenedASite(t *testing.T) {
	timingWorld(t, fine)
	pool := timedPool(4)
	siteOpens = func(s Server, _ Login, _ string, _ time.Duration) bool { return s.Country != "de" }
	if _, err := TimeServers(pool, []string{"a.example"}, anyLogin, cityOnly, nil, nil); err != nil {
		t.Fatal(err)
	}
	if got := LoadSites()["a.example"]; len(got) != 2 {
		t.Fatalf("%v", got)
	}
	if p := PlanTiming(pool, "", nil, nil); len(p.Opened) != 1 || p.Opened[0].Count != 2 {
		t.Fatalf("%+v", p.Opened)
	}
	// One that no longer opens it goes; one not asked this time stays.
	siteOpens = func(Server, Login, string, time.Duration) bool { return false }
	if _, err := TimeServers(pool[2:3], []string{"a.example"}, anyLogin, cityOnly, nil, nil); err != nil {
		t.Fatal(err)
	}
	if got := LoadSites()["a.example"]; len(got) != 1 || got[0] != pool[3].File {
		t.Fatalf("%v", got)
	}
}

// pageWay is an exit past which every site is one server of ours.
type pageWay struct{ cfg *tls.Config }

func (w pageWay) Open(string, time.Duration) (net.Conn, []byte, error) {
	near, far := net.Pipe()
	go func() {
		c := tls.Server(far, w.cfg)
		defer c.Close()
		req, err := http.ReadRequest(bufio.NewReader(c))
		if err != nil {
			return
		}
		says := map[string]string{
			"own.example":  "200 OK\r\nContent-Length: 2\r\n\r\nhi",
			"away.example": "302 Found\r\nLocation: https://own.example/\r\nContent-Length: 0\r\n\r\n",
			"shut.example": "403 Forbidden\r\nContent-Length: 0\r\n\r\n",
			"asks.example": "200 OK\r\nContent-Length: 13\r\n\r\nJust a moment",
		}[req.Host]
		c.Write([]byte("HTTP/1.1 " + says))
	}()
	return near, nil, nil
}

// By our own roots: the site's is one no phone has.
func TestTimingJudgesASiteByItsPage(t *testing.T) {
	ca, caKey := testCA()
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	leaf := &x509.Certificate{SerialNumber: big.NewInt(3), DNSNames: []string{"*.example"},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, err := x509.CreateCertificate(rand.Reader, leaf, ca, &key.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	w := pageWay{&tls.Config{Certificates: []tls.Certificate{{Certificate: [][]byte{der}, PrivateKey: key}}}}
	for host, want := range map[string]bool{
		"own.example": true, "away.example": true, "shut.example": false, "asks.example": false, "other.test": false,
	} {
		if got := opensBy(siteClient(w, 3*time.Second), host); got != want {
			t.Errorf("%s: %v", host, got)
		}
	}
}

func TestTimingSites(t *testing.T) {
	kept, dropped := SplitSites("https://ChatGPT.com/a?b, youtube.com chatgpt.com; localhost example.com:8443 -bad-.com")
	if strings.Join(kept, " ") != "chatgpt.com youtube.com example.com" || len(dropped) != 2 {
		t.Errorf("%v, not %v", kept, dropped)
	}
}

func TestTimingLooksOwnersUpOnce(t *testing.T) {
	timingWorld(t, fine)
	was := askOwners
	defer func() { askOwners = was }()
	calls := 0
	askOwners = func(_ context.Context, ips []string) ([]byte, error) {
		calls++
		return []byte(`[{"query":"192.0.2.1","as":"AS9009 M247 Ltd","asname":"M247","country":"Germany","city":"Frank\tfurt"}]`), nil
	}
	pool := timedPool(3)
	if n, err := LookUpOwners(context.Background(), pool); n != 3 || err != nil {
		t.Fatal(n, err)
	}
	if n, _ := LookUpOwners(context.Background(), pool); n != 0 || calls != 1 {
		t.Errorf("asked again: %d, %d", n, calls)
	}
	p := PlanTiming(pool, "", nil, nil)
	if len(p.Companies) != 1 || p.Companies[0].Name != "M247 AS9009" || p.Untraced != 2 {
		t.Errorf("%+v", p)
	}
	b, _ := os.ReadFile(OwnersPath())
	if first := strings.Split(strings.Split(string(b), "\n")[0], "\t"); len(first) != 6 || first[4] != "Frank furt" {
		t.Errorf("%q", first)
	}
}

func TestSignInsAreHeldToThePace(t *testing.T) {
	signInMu.Lock()
	signInHeld["nordvpn"] = signInLeft{1, time.Now()}
	signInMu.Unlock()
	t.Cleanup(func() { signInMu.Lock(); delete(signInHeld, "nordvpn"); signInMu.Unlock() })
	stop := make(chan struct{})
	if !takeSignIn("nordvpn", stop) {
		t.Fatal("the one that was left was not given")
	}
	time.AfterFunc(40*time.Millisecond, func() { close(stop) })
	began := time.Now()
	if takeSignIn("nordvpn", stop) || time.Since(began) < 30*time.Millisecond {
		t.Error("a fifth sign-in was let through")
	}
}
