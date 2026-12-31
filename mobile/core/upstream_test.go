package core

import (
	"bufio"
	"context"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

// proxyFor is a small proxy of either kind, played by the test: it notes what
// it was asked for and connects every question to `to`.
type proxyFor struct {
	kind, user, password string
	to                   string
	no                   bool // it is there, and reaches nothing

	mu    sync.Mutex
	asked []string
}

func (p *proxyFor) Asked() []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return append([]string(nil), p.asked...)
}

// start serves it and answers its port.
func (p *proxyFor) start(t *testing.T) int {
	t.Helper()
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go p.serve(c)
		}
	}()
	return ln.Addr().(*net.TCPAddr).Port
}

func (p *proxyFor) serve(c net.Conn) {
	defer c.Close()
	in := bufio.NewReader(c)
	var target, yes, no string
	if p.kind == UpstreamSocks {
		head := make([]byte, 2)
		if _, err := io.ReadFull(in, head); err != nil || head[0] != 5 {
			return
		}
		methods := make([]byte, head[1])
		io.ReadFull(in, methods)
		if p.user != "" {
			if !strings.Contains(string(methods), "\x02") {
				c.Write([]byte{5, 0xff})
				return
			}
			c.Write([]byte{5, 2})
			in.ReadByte()
			said := []string{}
			for range 2 {
				n, _ := in.ReadByte()
				b := make([]byte, n)
				io.ReadFull(in, b)
				said = append(said, string(b))
			}
			if said[0] != p.user || said[1] != p.password {
				c.Write([]byte{1, 1})
				return
			}
			c.Write([]byte{1, 0})
		} else {
			c.Write([]byte{5, 0})
		}
		req := make([]byte, 4)
		if _, err := io.ReadFull(in, req); err != nil {
			return
		}
		n := map[byte]int{1: 4, 4: 16}[req[3]]
		if req[3] == 3 {
			b, _ := in.ReadByte()
			n = int(b)
		}
		at := make([]byte, n+2)
		io.ReadFull(in, at)
		host := string(at[:n])
		if req[3] != 3 {
			host = net.IP(at[:n]).String()
		}
		target = net.JoinHostPort(host, strconv.Itoa(int(binary.BigEndian.Uint16(at[n:]))))
		yes, no = "\x05\x00\x00\x01\x00\x00\x00\x00\x00\x00", "\x05\x04\x00\x01\x00\x00\x00\x00\x00\x00"
	} else {
		req, err := http.ReadRequest(in)
		if err != nil {
			return
		}
		want := "Basic " + base64.StdEncoding.EncodeToString([]byte(p.user+":"+p.password))
		if p.user != "" && req.Header.Get("Proxy-Authorization") != want {
			io.WriteString(c, "HTTP/1.1 407 no\r\n\r\n")
			return
		}
		target = req.Host
		yes, no = "HTTP/1.1 200 OK\r\n\r\n", "HTTP/1.1 502 Bad Gateway\r\n\r\n"
	}
	p.mu.Lock()
	p.asked = append(p.asked, target)
	p.mu.Unlock()
	if p.no {
		io.WriteString(c, no)
		return
	}
	far, err := net.DialTimeout("tcp", p.to, time.Second)
	if err != nil {
		io.WriteString(c, no)
		return
	}
	defer far.Close()
	io.WriteString(c, yes)
	go func() { io.Copy(far, in); far.Close() }()
	io.Copy(c, far)
}

// using puts it in front of every exit for the length of a test.
func (p *proxyFor) using(t *testing.T) *Upstream {
	t.Helper()
	u, err := NewUpstream(p.kind, "127.0.0.1", p.start(t), p.user, p.password)
	if err != nil {
		t.Fatal(err)
	}
	SetUpstream(u)
	t.Cleanup(func() { SetUpstream(nil) })
	return u
}

// closedPort is a port nothing is on.
func closedPort(t *testing.T) int {
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	return ln.Addr().(*net.TCPAddr).Port
}

func testExit(t *testing.T) string {
	s := httptest.NewUnstartedServer(http.NotFoundHandler())
	s.Config.ErrorLog = nil
	s.StartTLS()
	t.Cleanup(s.Close)
	return strings.TrimPrefix(s.URL, "https://")
}

func TestAnAddressIsChecked(t *testing.T) {
	for _, c := range []struct {
		kind, host string
		port       int
		ok         bool
	}{
		{"socks5", "127.0.0.1", 10808, true}, {"http", " localhost ", 1, true},
		{"socks5", "::1", 1080, true}, {"socks5", "[::1]", 1080, true},
		{"socks4", "127.0.0.1", 10808, false}, {"socks5", "", 10808, false},
		{"socks5", "socks5://127.0.0.1", 10808, false}, {"socks5", "127.0.0.1:10808", 10808, false},
		{"http", "127.0.0.1", 0, false}, {"http", "127.0.0.1", 65536, false},
	} {
		u, err := NewUpstream(c.kind, c.host, c.port, "", "")
		if (err == nil) != c.ok {
			t.Errorf("%+v: %v", c, err)
		}
		if err == nil && !u.OnThisDevice() {
			t.Errorf("%s is not this device", c.host)
		}
	}
	if u, _ := NewUpstream("socks5", "192.168.1.5", 1080, "", ""); u.OnThisDevice() {
		t.Error("another machine is taken for this one")
	}
}

// Both kinds, with a password and without: the exit is reached, and the proxy
// was asked for its own address.
func TestAnExitIsReachedThroughTheProxy(t *testing.T) {
	for _, p := range []*proxyFor{
		{kind: UpstreamSocks}, {kind: UpstreamHTTP},
		{kind: UpstreamSocks, user: "me", password: "s3cret"}, {kind: UpstreamHTTP, user: "me", password: "s3cret"},
	} {
		t.Run(p.kind+p.user, func(t *testing.T) {
			p.to = testExit(t)
			p.using(t)
			_, err := NewExit("203.0.113.7", "example.com", "u", "p").Dial(3 * time.Second)
			// A test certificate: getting as far as refusing it is the whole way.
			if err == nil || !strings.Contains(err.Error(), "certificate") || errors.Is(err, ErrUpstreamNoWay) {
				t.Fatalf("ended with %v", err)
			}
			if got := p.Asked(); len(got) != 1 || got[0] != "203.0.113.7:443" {
				t.Fatalf("the proxy was asked for %v", got)
			}
		})
	}
}

// The user's own server is dialled by itself, proxy or not.
func TestAViaOfItsOwnIsLeftAlone(t *testing.T) {
	p := &proxyFor{kind: UpstreamSocks, no: true}
	p.using(t)
	w := &wayTo{err: errors.New("closed")}
	e := NewExit("203.0.113.7", "x", "u", "p")
	e.Via = w
	if _, err := e.Dial(time.Second); err == nil || errors.Is(err, ErrUpstreamNoWay) {
		t.Fatalf("said %v", err)
	}
	if w.asked == "" || len(p.Asked()) != 0 {
		t.Fatalf("the server was asked %q, the proxy %v", w.asked, p.Asked())
	}
}

func TestWhatIsWrongWithTheProxyIsSaid(t *testing.T) {
	open := func(kind, user, password string, port int) *Upstream {
		u, err := NewUpstream(kind, "127.0.0.1", port, user, password)
		if err != nil {
			t.Fatal(err)
		}
		return u
	}
	plain := map[string]int{}
	locked := map[string]int{}
	for _, k := range []string{UpstreamSocks, UpstreamHTTP} {
		plain[k] = (&proxyFor{kind: k, no: true}).start(t)
		locked[k] = (&proxyFor{kind: k, no: true, user: "me", password: "right"}).start(t)
		other := map[string]string{UpstreamSocks: UpstreamHTTP, UpstreamHTTP: UpstreamSocks}[k]
		for _, c := range []struct {
			u    *Upstream
			want string
		}{
			{open(k, "", "", closedPort(t)), "nothing is listening"},
			{open(k, "", "", locked[k]), "wants a username and a password"},
			{open(k, "me", "wr0ng", locked[k]), "refused the username or the password"},
			{open(k, "", "", plain[k]), ""},
			{open(k, "me", "right", locked[k]), ""},
		} {
			err := c.u.Check(2 * time.Second)
			if c.want == "" && err == nil {
				continue
			}
			if c.want == "" || !errors.Is(err, ErrUpstream) || !strings.Contains(err.Error(), c.want) ||
				!strings.HasPrefix(err.Error(), upstreamPrefix) || strings.Contains(err.Error(), "wr0ng") {
				t.Errorf("%s, wanted %q: %v", k, c.want, err)
			}
		}
		if p, ok := plain[other]; ok {
			for kind, port := range map[string]int{k: p, other: plain[k]} {
				err := open(kind, "", "", port).Check(2 * time.Second)
				if err == nil || !strings.Contains(err.Error(), "speaks") {
					t.Errorf("asked as %s: %v", kind, err)
				}
			}
		}
	}
}

// A closed proxy ends the race at once, as itself and not as the servers.
func TestARaceStopsAtAClosedProxy(t *testing.T) {
	restClock(t)
	u, _ := NewUpstream(UpstreamSocks, "127.0.0.1", closedPort(t), "", "")
	SetUpstream(u)
	t.Cleanup(func() { SetUpstream(nil) })
	forgetFailures()
	_, err := Race(context.Background(), pool(20, "surfshark"), both, 5*time.Second, 2, nil)
	if !errors.Is(err, ErrUpstream) || errors.Is(err, ErrAllRefused) || LastFailures() != "" {
		t.Fatalf("said %v, kept %q", err, LastFailures())
	}
}

// One that is open and reaches nothing is its own kind of failure.
func TestARaceThroughAProxyThatReachesNothing(t *testing.T) {
	restClock(t)
	(&proxyFor{kind: UpstreamSocks, no: true}).using(t)
	_, err := Race(context.Background(), pool(3, "surfshark"), both, 2*time.Second, 2, nil)
	if err == nil || err.Error() != "all-refused: 3 not reached through your proxy" {
		t.Fatalf("said %v", err)
	}
}

// Everything that asks an exit something goes by the proxy.
func TestNothingAsksAnExitAroundTheProxy(t *testing.T) {
	s := Server{Addr: "203.0.113.7", Name: "example.com", Provider: "surfshark", File: "x.ovpn"}
	for name, ask := range map[string]func(){
		"ping":       func() { _ = ping1(s, 2*time.Second) },
		"handshake":  func() { _, _ = tlsCheck(s, 2*time.Second) },
		"sign-in":    func() { _, _ = askOne(s, Login{"u", "p"}, 2*time.Second) },
		"seen as":    func() { SeenAsForJSON("surfshark", "x.ovpn", s.Addr, s.Name, "u", "p", 2*time.Second) },
		"multi port": func() { NewExitBackend(NewExit(s.Addr, s.Name, "u", "p")).Open("example.com:443", 2*time.Second) },
		"helper":     func() { _, _ = helperTry(s, Login{"u", "p"}, 2*time.Second) },
		"pin test": func() {
			if c, err := pinReach("203.0.113.7:443", 2*time.Second); err == nil {
				c.Close()
			}
		},
	} {
		p := &proxyFor{kind: UpstreamSocks, to: testExit(t)}
		p.using(t)
		ask()
		if got := p.Asked(); len(got) == 0 || got[0] != "203.0.113.7:443" {
			t.Errorf("%s: the proxy was asked for %v", name, got)
		}
	}
}

func TestTheProxysTimesAreKeptApart(t *testing.T) {
	SetDataDir(t.TempDir())
	SetVantage(ProxyVantage, nil)
	t.Cleanup(func() { SetVantage("", nil) })
	if got := filepath.Base(ReachPath()); got != "reach-own-proxy.json" || FromServer() {
		t.Fatalf("kept in %s, from the server: %v", got, FromServer())
	}
}

// A provider's API is asked through the proxy first, and on the line when the
// proxy is closed.
func TestFetchGoesByTheProxyAndFallsBackToTheLine(t *testing.T) {
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.Write([]byte(`{"ok":1}`)) }))
	defer api.Close()
	SetLive(nil)
	p := &proxyFor{kind: UpstreamHTTP, to: strings.TrimPrefix(api.URL, "http://")}
	p.using(t)
	if status, _, err := Fetch(context.Background(), "api.invalid", "http://api.invalid/x", "GET", nil, nil, 5*time.Second); err != nil || status != 200 {
		t.Fatalf("%d, %v", status, err)
	}
	if got := p.Asked(); len(got) != 1 || got[0] != "api.invalid:80" {
		t.Fatalf("the proxy was asked for %v", got)
	}
	u, _ := NewUpstream(UpstreamHTTP, "127.0.0.1", closedPort(t), "", "")
	SetUpstream(u)
	if status, _, err := Fetch(context.Background(), "127.0.0.1", api.URL, "GET", nil, nil, 5*time.Second); err != nil || status != 200 {
		t.Fatalf("with the proxy closed: %d, %v", status, err)
	}
}

func TestThePlatformsHTTPSGoesByTheProxyToo(t *testing.T) {
	SetLive(nil)
	(&proxyFor{kind: UpstreamSocks}).using(t)
	var by []string
	SetFirefoxHTTPS(func(_ context.Context, _, _ string, _ map[string]string, _ []byte, proxy string, _ time.Duration) (int, []byte, error) {
		by = append(by, proxy)
		if proxy != "" {
			return 0, nil, errors.New("no")
		}
		return 200, []byte("{}"), nil
	})
	t.Cleanup(func() { SetFirefoxHTTPS(nil) })
	if _, _, err := fxFetch(context.Background(), "h", "https://h/", "GET", nil, nil, time.Second); err != nil {
		t.Fatal(err)
	}
	if len(by) != 2 || by[0] == "" || by[1] != "" {
		t.Fatalf("sent by %q", by)
	}
}

func TestRelaysOwnPortIsNotTheProxys(t *testing.T) {
	u, _ := NewUpstream(UpstreamSocks, "127.0.0.1", 10808, "", "")
	SetUpstream(u)
	t.Cleanup(func() { SetUpstream(nil) })
	if !UpstreamHolds(10808) || UpstreamHolds(10809) {
		t.Fatal("the wrong port is held")
	}
	u, _ = NewUpstream(UpstreamSocks, "192.168.1.2", 10808, "", "")
	if SetUpstream(u); UpstreamHolds(10808) {
		t.Fatal("another machine's port is held here")
	}
}
