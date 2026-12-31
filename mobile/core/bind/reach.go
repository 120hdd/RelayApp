package relay

import (
	"encoding/json"
	"strings"
	"sync"

	"github.com/ERelay/ovpn-pin/mobile/core"
)

// The row-at-a-time reachability test, across the bridge.
//
// One row rather than the whole list, and that is the whole of the design.
// Asking all four hundred was a single button in the header and it was the
// wrong shape twice over: nobody wants to know about ninety countries, and a
// run that long is where the line starts dropping connections and the answers
// stop being about the exits. A country is twenty addresses and four seconds,
// and it is the country somebody was already looking at.

// ReachProgress is what the phone implements to hear how a run is going. Each
// call carries one JSON object in the shape window.onReach reads.
//
// Called from worker goroutines, which on Android are not the main thread: an
// implementation that touches the page has to post the work itself.
type ReachProgress interface {
	OnReach(payload string)
}

type reachSaid struct{ f func(string) }

func (r reachSaid) OnReach(p string) { r.f(p) }

// The channel a running test watches for a cancel. Held on the package rather
// than on the Client because the window can hold more than one Client over a
// run and there is only ever one test.
var (
	reachMu   sync.Mutex
	reachStop chan struct{}
)

// TestReach asks the exits behind one row whether they answer.
//
// Blocking, and meant to be: the phone calls it off its own thread and stops
// it with CancelReach. Returns the run in the shape onReachDone reads, minus
// the country list - which the caller splices in, because it has to reload
// the catalogue afterwards anyway and doing it twice would be two scans.
//
// `check` is "tls" for Testing servers - a handshake, nothing signed in to - or
// "login" for the real ping, which signs in and only to exits found alive.
func (c *Client) TestReach(code string, timeoutMs, width int, check string, p ReachProgress) (out string) {
	defer said(&out)

	c.mu.Lock()
	cat := c.cat
	logins := core.Logins{}
	for k, v := range c.logins {
		logins[k] = v
	}
	c.mu.Unlock()

	if cat == nil {
		return refused("no-servers")
	}
	pool := cat.Pool(code)
	if len(pool) == 0 {
		return refused("no-servers")
	}

	stop, leave := takeReach()
	if stop == nil {
		return refused("busy")
	}
	defer leave()

	var progress core.ReachProgress
	if p != nil {
		progress = reachSaid{p.OnReach}
	}

	if why := wayOut(); why != "" {
		return refused(why)
	}

	tested, total, ok, refusedBy, cancelled, err := core.TestReach(
		pool, logins, core.LoadReach(), ms(timeoutMs), width, check, progress, stop)
	if err != nil {
		return refused(err.Error())
	}

	b, mErr := json.Marshal(struct {
		OK        bool `json:"ok"`
		Tested    int  `json:"tested"`
		Total     int  `json:"total"`
		Answered  int  `json:"answered"`
		Refused   int  `json:"refused"`
		Cancelled bool `json:"cancelled"`
		Relay     bool `json:"relay"`
	}{true, tested, total, ok, refusedBy, cancelled, core.FromServer()})
	if mErr != nil {
		return refused(mErr.Error())
	}
	return string(b)
}

// takeReach is the one test's turn: what stops it, and what ends it. Nil when
// there is one already.
func takeReach() (stop chan struct{}, leave func()) {
	reachMu.Lock()
	defer reachMu.Unlock()
	if reachStop != nil {
		return nil, nil
	}
	stop = make(chan struct{})
	reachStop = stop
	return stop, func() {
		reachMu.Lock()
		// Another may have its turn since this one was cancelled.
		if reachStop == stop {
			reachStop = nil
		}
		reachMu.Unlock()
	}
}

// wayOut is what is wrong with the way the exits are reached, or "".
//
// From the relay: the server first, once. Without it a server that is
// down marks every exit in the list dead in the relay's store, for a
// fault that is not theirs.
func wayOut() string {
	if cfg, _ := relayVantage(); cfg != nil {
		if _, err := TestServer(cfg, 15000); err != nil {
			return "Your relay did not answer, so nothing could be tested through it: " +
				err.Error()
		}
	} else if err := core.NeedHop(); err != nil {
		// The window has its own sentence for each of these.
		return err.Error()
	} else if err := CheckUpstream(5000); err != nil {
		// The person's own proxy, the same: closed, it is not the servers.
		return "Your proxy could not be used, so nothing was tested: " +
			strings.TrimPrefix(err.Error(), "upstream-proxy: ") + "."
	}
	return ""
}

// CancelReach stops a run in flight. Safe when none is going.
func (c *Client) CancelReach() {
	reachMu.Lock()
	defer reachMu.Unlock()
	if reachStop != nil {
		close(reachStop)
		reachStop = nil
	}
}

// refused is a run that did not start, in the shape onReachDone reads. The
// page prints `error`, and the three it knows how to reword - no-servers,
// no-credentials, busy - go across unchanged.
func refused(why string) string {
	b, err := json.Marshal(struct {
		OK    bool   `json:"ok"`
		Error string `json:"error"`
	}{false, why})
	if err != nil {
		return `{"ok":false,"error":"could not start"}`
	}
	return string(b)
}
