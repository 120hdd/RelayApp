package core

import (
	"bufio"
	"context"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// hopOn has the hop on, brought up by `up`.
func hopOn(t *testing.T, up func() (int, error)) {
	t.Helper()
	SetHop(up)
	hopWake.Lock()
	hopWake.rest = time.Time{}
	hopWake.Unlock()
	t.Cleanup(func() { SetHop(nil) })
}

// On and not up, an exit is not dialled from this line behind its back, and
// what is said is about the hop and not about a proxy nobody set.
func TestAHopThatIsDownIsNotGoneAround(t *testing.T) {
	restClock(t)
	hopOn(t, func() (int, error) { return 0, errors.New("first-hop-register: nobody answered") })
	_, err := NewExit("127.0.0.1", "example.com", "u", "p").Dial(time.Second)
	if !errors.Is(err, ErrUpstream) || err.Error() != "first-hop: it is not up" {
		t.Fatalf("said %v", err)
	}
	if err = NeedHop(); !errors.Is(err, ErrUpstream) || err.Error() != "first-hop-register: nobody answered" {
		t.Fatalf("said %v", err)
	}
	if _, err = Race(context.Background(), pool(9, "surfshark"), both, 3*time.Second, 2, nil); !errors.Is(err, ErrUpstream) {
		t.Fatalf("the race said %v", err)
	}
}

func TestAnExitIsReachedThroughTheHop(t *testing.T) {
	p := &proxyFor{kind: UpstreamSocks, to: testExit(t)}
	port := p.start(t)
	hopOn(t, func() (int, error) { return port, nil })
	if err := NeedHop(); err != nil {
		t.Fatal(err)
	}
	if !HopOn() || !CurrentUpstream().Hop() || !UpstreamHolds(port) {
		t.Fatal("it is not in front of the exits")
	}
	_, err := NewExit("203.0.113.7", "example.com", "u", "p").Dial(3 * time.Second)
	if err == nil || !strings.Contains(err.Error(), "certificate") {
		t.Fatalf("ended with %v", err)
	}
	if got := p.Asked(); len(got) != 1 || got[0] != "203.0.113.7:443" {
		t.Fatalf("the hop was asked for %v", got)
	}
}

// What the hop could not reach is its own kind of failure.
func TestARaceThatEndsPastCloudflare(t *testing.T) {
	restClock(t)
	port := (&proxyFor{kind: UpstreamSocks, no: true}).start(t)
	hopOn(t, func() (int, error) { return port, nil })
	if err := NeedHop(); err != nil {
		t.Fatal(err)
	}
	_, err := Race(context.Background(), pool(3, "surfshark"), both, 2*time.Second, 2, nil)
	if err == nil || err.Error() != "all-refused: 3 not reached past Cloudflare" {
		t.Fatalf("said %v", err)
	}
}

// Up is not enough, and nor is an answer from Cloudflare's own addresses: the
// way out behind it can be stuck by itself.
func TestAHopWhoseWayOutIsStuckDoesNotAnswer(t *testing.T) {
	open := &proxyFor{kind: UpstreamSocks, to: testExit(t)}
	if !HopAnswers(open.start(t), 3*time.Second) {
		t.Fatal("one that reaches the outside is said not to")
	}
	for _, at := range open.Asked() {
		if at != "8.8.8.8:443" && at != "9.9.9.9:443" {
			t.Fatalf("it was asked for %s", at)
		}
	}
	shut := &proxyFor{kind: UpstreamSocks, no: true}
	port := shut.start(t)
	if !HopGreets(port, time.Second) || HopAnswers(port, time.Second) {
		t.Fatal("one that reaches nothing is said to")
	}
}

// The two take each other's place, and turning one off leaves the other.
func TestTheHopAndAProxyOfYourOwn(t *testing.T) {
	hopOn(t, func() (int, error) { return 1, nil })
	own, _ := NewUpstream(UpstreamHTTP, "127.0.0.1", 8080, "", "")
	SetUpstream(own)
	t.Cleanup(func() { SetUpstream(nil) })
	if HopOn() || NeedHop() != nil {
		t.Fatal("the hop is still in front")
	}
	SetHop(nil)
	if CurrentUpstream() != own {
		t.Fatal("turning the hop off took the proxy with it")
	}
	SetHop(func() (int, error) { return 1, nil })
	if !HopOn() {
		t.Fatal("the hop is not in front")
	}
	SetHop(nil)
	if CurrentUpstream() != nil {
		t.Fatal("something is left")
	}
}

// While its key is fetched there is no hop: the exit that fetches it is
// reached straight, and a question asked for that does not wait for the hop.
func TestTheKeyIsFetchedWithoutTheHop(t *testing.T) {
	SetLive(nil)
	var asked atomic.Int32
	hopOn(t, func() (int, error) { asked.Add(1); return 0, errors.New("no") })
	be, back := NewHopHelper(func() Way {
		if CurrentUpstream() != nil {
			t.Error("the helper would go by the hop")
		}
		wakeHop()
		return &wayTo{}
	})
	if be == nil || UpstreamWay() != nil || asked.Load() != 0 {
		t.Fatalf("helper %v, hop %v, asked for %d times", be, UpstreamWay(), asked.Load())
	}
	back()
	back()
	if UpstreamWay() == nil || hopAside.Load() != 0 {
		t.Fatal("the hop did not come back")
	}
	if be, _ = NewHopHelper(func() Way { return nil }); be != nil || hopAside.Load() != 0 {
		t.Fatal("nobody to ask, and still aside")
	}
	SetLive(&wayTo{})
	t.Cleanup(func() { SetLive(nil) })
	if be, _ = NewHopHelper(func() Way { t.Error("looked for another"); return nil }); be == nil || hopAside.Load() != 0 {
		t.Fatal("the connection that is up was not used")
	}
}

// A question brings it up, goes on without one that will not come, and does
// not ask for that one again at once.
func TestAQuestionWakesTheHopOnce(t *testing.T) {
	SetLive(nil)
	api := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.Write([]byte(`{"ok":1}`)) }))
	defer api.Close()
	ask := func() {
		t.Helper()
		if status, _, err := Fetch(context.Background(), "127.0.0.1", api.URL, "GET", nil, nil, 5*time.Second); err != nil || status != 200 {
			t.Fatalf("%d, %v", status, err)
		}
	}
	p := &proxyFor{kind: UpstreamSocks, to: strings.TrimPrefix(api.URL, "http://")}
	port := p.start(t)
	hopOn(t, func() (int, error) { return port, nil })
	if ask(); len(p.Asked()) != 1 {
		t.Fatalf("the hop was asked for %v", p.Asked())
	}
	var tries atomic.Int32
	SetHop(nil)
	hopOn(t, func() (int, error) { tries.Add(1); return 0, errors.New("no") })
	ask()
	ask()
	if tries.Load() != 1 {
		t.Fatalf("brought up %d times", tries.Load())
	}
}

// swallows is a way whose uploads never arrive, or do.
type swallows struct{ up bool }

func (s swallows) Open(string, time.Duration) (net.Conn, []byte, error) {
	a, b := net.Pipe()
	go func() {
		defer b.Close()
		req, err := http.ReadRequest(bufio.NewReader(b))
		if err != nil || req.ContentLength > 0 && !s.up {
			time.Sleep(time.Second)
			return
		}
		buf := make([]byte, 32<<10)
		for got := int64(0); got < req.ContentLength; {
			n, err := req.Body.Read(buf)
			if got += int64(n); err != nil {
				break
			}
		}
		b.Write([]byte("HTTP/1.1 204 No Content\r\n\r\n"))
	}()
	return a, nil, nil
}

func TestAnUploadThatIsSwallowed(t *testing.T) {
	if !Carries(swallows{up: true}, 3*time.Second) {
		t.Error("one that arrives is not counted")
	}
	if Carries(swallows{}, 300*time.Millisecond) {
		t.Error("one that is swallowed is counted")
	}
	if askThrough(swallows{}, 0, 2*time.Second) != nil {
		t.Error("the same way answers small questions")
	}
}
