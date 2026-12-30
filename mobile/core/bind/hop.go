package relay

import (
	"context"
	"net"
	"strconv"
	"sync"
	"time"

	"github.com/ERelay/ovpn-pin/mobile/core"
)

// The first hop, Cloudflare between this line and the exits: core/hop.go. The
// phone runs the program for it (Hop.kt); this is how the two talk.

// HopRunner is the phone's side.
type HopRunner interface {
	// Up brings it up, or finds it up, and answers its port. It blocks for as
	// long as that takes. What it throws begins with "first-hop".
	Up() (int, error)
}

// SetHop has every exit reached through the hop from now on; nil for not.
func SetHop(h HopRunner) {
	if h == nil {
		core.SetHop(nil)
		return
	}
	core.SetHop(h.Up)
}

// HopOn is whether it is what the exits are reached through.
func HopOn() bool { return core.HopOn() }

// HopAt says which port it answers on now; 0 while it is down.
func HopAt(port int) { core.HopAt(port) }

// NeedHop waits for it to be up. Nothing to wait for when it is off.
func NeedHop() error { return core.NeedHop() }

// HopGreets is whether the tunnel behind that port is up.
func HopGreets(port, timeoutMs int) bool { return core.HopGreets(port, ms(timeoutMs)) }

// HopAnswers is whether something comes back from the other side of it.
func HopAnswers(port, timeoutMs int) bool { return core.HopAnswers(port, ms(timeoutMs)) }

// HopCarries is whether an upload gets through it.
func HopCarries(port, timeoutMs int) bool { return core.HopCarries(port, ms(timeoutMs)) }

// SetHopVantage judges the exits as they answer through the hop, with a store
// of their own, or from this line again: SetProxyVantage's rules.
func SetHopVantage(on bool) {
	stopReach()
	if on {
		core.SetVantage(core.HopVantage, nil)
	} else {
		core.SetVantage("", nil)
	}
}

// LiveCarriesUpload is whether what is sent through the tunnel that is up
// arrives: some lines open the connection, bring pages down and swallow
// everything going up. True with none up: there is nothing to say about it.
func LiveCarriesUpload(timeoutMs int) bool {
	w := core.LiveWay()
	return w == nil || core.Carries(w, ms(timeoutMs))
}

var (
	hopHelperMu   sync.Mutex
	hopHelperStop func()
)

// OpenHopHelper is a loopback proxy the hop's program asks for its key through
// when the line will not let that be asked: by the connection that is up, else
// by an exit of an account that works. Answers its URL. To be closed again.
func OpenHopHelper() (string, error) {
	CloseHopHelper()
	be, back := core.NewHopHelper(func() core.Way {
		ctx, cancel := context.WithTimeout(context.Background(), 25*time.Second)
		defer cancel()
		return core.HelperWay(ctx)
	})
	if be == nil {
		return "", core.ErrNoHelper
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		back()
		return "", err
	}
	p := core.NewLANProxy(be, nil)
	p.LoopbackOnly()
	if err := p.Serve(ln); err != nil {
		back()
		return "", err
	}
	hopHelperMu.Lock()
	hopHelperStop = func() { p.Close(); back() }
	hopHelperMu.Unlock()
	return "http://" + net.JoinHostPort("127.0.0.1", strconv.Itoa(p.Port())), nil
}

// CloseHopHelper ends that one. Safe when there is none.
func CloseHopHelper() {
	hopHelperMu.Lock()
	stop := hopHelperStop
	hopHelperStop = nil
	hopHelperMu.Unlock()
	if stop != nil {
		stop()
	}
}
