package core

import (
	"crypto/rand"
	"io"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// The first hop: a tunnel to Cloudflare that every exit is reached through.
// app/hop.py is the desktop's, with what was measured and why; this is the
// core's half of the phone's.
//
//	apps -> the tunnel -> [the hop] -> the exit -> the site
//
// The hop itself is a program of its own that the phone runs (Hop.kt), and
// what it gives is a SOCKS5 port on this device. So here it is an Upstream
// like the person's own proxy, dialled in the same one place, with three
// things that are different:
//
//   - its faults are its own, "first-hop: ...", so that nobody is told about
//     a proxy they never set;
//   - no app runs it, so nothing has to be looked for and left out of the
//     tunnel. Asking whose it is would find Relay, and then leave out every
//     VPN app on the phone in its place;
//   - it is brought up when it is wanted. While it is on and not up, an exit
//     is not dialled at all, rather than from this line behind its back.

// hopPrefix begins every error about the hop. The window knows it by this.
const hopPrefix = "first-hop: "

var (
	// hopUp is the phone bringing it up and answering its port: nil while the
	// hop is off. It answers at once for one that is up.
	hopUp atomic.Pointer[func() (int, error)]

	// hopAside counts what is fetching a key for it. Until there is one there
	// is no hop, and what fetches it must not wait for it.
	hopAside atomic.Int32
)

func newHop(port int) *Upstream {
	u := &Upstream{kind: UpstreamSocks, hop: true}
	if port > 0 {
		u.addr = net.JoinHostPort("127.0.0.1", strconv.Itoa(port))
	}
	return u
}

// SetHop puts the hop in front of every exit from now on, or takes it away
// again for nil. In the place of the person's own proxy: there is one thing
// in front of the exits, not two.
func SetHop(up func() (int, error)) {
	if up == nil {
		hopUp.Store(nil)
		if u := upstream.Load(); u != nil && u.hop {
			SetUpstream(nil)
		}
		return
	}
	hopUp.Store(&up)
	if u := upstream.Load(); u == nil || !u.hop {
		SetUpstream(newHop(0))
	}
}

// HopOn is whether it is what the exits are reached through.
func HopOn() bool {
	u := upstream.Load()
	return u != nil && u.hop
}

// Hop is whether this one is the first hop, and not somebody's own proxy.
func (u *Upstream) Hop() bool { return u.hop }

// HopAt says which port it answers on now; 0 while it is down.
func HopAt(port int) {
	if u := upstream.Load(); u != nil && u.hop && u.addr != newHop(port).addr {
		upstream.CompareAndSwap(u, newHop(port))
	}
}

// NeedHop waits for the hop to be up, for work that is nothing without it.
// Nil when it is off, too.
func NeedHop() error {
	up := hopUp.Load()
	if up == nil || !HopOn() {
		return nil
	}
	port, err := (*up)()
	if err != nil {
		HopAt(0)
		said := err.Error()
		if strings.HasPrefix(said, "first-hop") {
			return &upstreamError{said: said}
		}
		return &upstreamError{said: hopPrefix + said}
	}
	HopAt(port)
	return nil
}

const (
	// hopPatience is how long a question that has other ways to go waits for
	// the hop. The first time it takes longer than anybody asking would.
	hopPatience = 12 * time.Second
	hopRest     = 2 * time.Minute
)

var hopWake struct {
	sync.Mutex
	going chan struct{} // closed when the one under way is over
	rest  time.Time     // it would not come up; not asked again before this
}

// wakeHop is NeedHop for something that can go another way: it waits a while
// and no more, and not at all while something carries it already, or while the
// key that the hop needs is itself being fetched.
func wakeHop() {
	if !HopOn() || LiveWay() != nil || hopAside.Load() > 0 {
		return
	}
	hopWake.Lock()
	if time.Now().Before(hopWake.rest) {
		hopWake.Unlock()
		return
	}
	if hopWake.going == nil {
		done := make(chan struct{})
		hopWake.going = done
		go func() {
			err := NeedHop()
			hopWake.Lock()
			hopWake.going = nil
			if err != nil {
				hopWake.rest = time.Now().Add(hopRest)
			}
			hopWake.Unlock()
			close(done)
		}()
	}
	wait := hopWake.going
	hopWake.Unlock()
	select {
	case <-wait:
	case <-time.After(hopPatience):
	}
}

// HopAside has everything go without the hop until the answer is called: the
// key it needs is being fetched, by an exit of an account that already works
// or by the line, and both would otherwise be reached through the hop.
func HopAside() (back func()) {
	hopAside.Add(1)
	return sync.OnceFunc(func() { hopAside.Add(-1) })
}

// -- asking through it --------------------------------------------------------

// hopCheckHost is asked by name: it is looked up at the far end.
const hopCheckHost = "cp.cloudflare.com"

var hopCheckAt = net.JoinHostPort(hopCheckHost, "80")

// HopGreets is whether it answers a SOCKS5 greeting, which it does once the
// tunnel behind it is up and not before. Its port is open from the start.
func HopGreets(port int, timeout time.Duration) bool {
	return newHop(port).check(timeout) == nil
}

// hopOutside is asked for a connection and nothing else, both at once. Not on
// Cloudflare, and that is the point: now and then a session's way out stalls
// (measured 2026-12-30), and every new connection then waits 15 to 20 s while
// Cloudflare's own addresses go on answering in 0.1 s.
var hopOutside = []string{"8.8.8.8:443", "9.9.9.9:443"}

// HopAnswers is whether a new connection through it gets anywhere: out of the
// other side of Cloudflare, where the exits are.
func HopAnswers(port int, timeout time.Duration) bool {
	u := newHop(port)
	got := make(chan bool, len(hopOutside))
	for _, at := range hopOutside {
		go func() {
			conn, _, err := u.Open(at, timeout)
			if err == nil {
				conn.Close()
			}
			got <- err == nil
		}()
	}
	for range hopOutside {
		if <-got {
			return true
		}
	}
	return false
}

// CarrySmall is what an upload is tried with: more than what a line that
// swallows uploads lets by.
const CarrySmall = 128 << 10

// HopCarries is whether an upload gets through it. Twice, for a line that
// loses one now and then.
func HopCarries(port int, timeout time.Duration) bool {
	return Carries(newHop(port), timeout)
}

// Carries is whether an upload of CarrySmall gets all the way through w. Some
// lines let a connection to an exit open, answer small requests and bring
// pages down, and swallow what is sent up it: everything says Connected, and
// nothing can be sent.
func Carries(w Way, timeout time.Duration) bool {
	for range 2 {
		if askThrough(w, CarrySmall, timeout) == nil {
			return true
		}
	}
	return false
}

// askThrough sends a request with a body of that size and waits for any HTTP
// answer, which comes only once every byte of it has arrived.
func askThrough(w Way, size int, timeout time.Duration) error {
	conn, early, err := w.Open(hopCheckAt, timeout)
	if err != nil {
		return err
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(timeout))
	method := http.MethodGet
	if size > 0 {
		method = http.MethodPost
	}
	body := make([]byte, size)
	_, _ = rand.Read(body)
	head := method + " /generate_204 HTTP/1.1\r\nHost: " + hopCheckHost +
		"\r\nConnection: close\r\nContent-Length: " + strconv.Itoa(size) + "\r\n\r\n"
	if _, err = conn.Write(append([]byte(head), body...)); err != nil {
		return err
	}
	answer := make([]byte, len("HTTP/1."))
	n := copy(answer, early)
	if _, err = io.ReadFull(conn, answer[n:]); err != nil {
		return err
	}
	if string(answer) != "HTTP/1." {
		return io.ErrUnexpectedEOF
	}
	return nil
}

// NewHopHelper is what a key for the hop is fetched through when the line will
// not let that be asked: the connection that is up, else an exit of an account
// here that works. Nil when there is neither. Everything goes without the hop
// until `back`.
func NewHopHelper(find func() Way) (be LANBackend, back func()) {
	if w := LiveWay(); w != nil {
		return wayBackend{w}, func() {}
	}
	back = HopAside()
	if w := find(); w != nil {
		return wayBackend{w}, back
	}
	back()
	return nil, func() {}
}
