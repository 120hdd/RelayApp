package relay

import (
	"errors"
	"time"

	"github.com/ERelay/ovpn-pin/mobile/core"
)

// The person's own proxy, in front of every exit: core/upstream.go.
// Package-level, as it is what the ports, the tests and the sign-ins go by
// too, and they have no Client.

// newUpstream refuses a port one of Relay's own listeners is on.
func newUpstream(kind, host string, port int, user, password string) (*core.Upstream, error) {
	u, err := core.NewUpstream(kind, host, port, user, password)
	if err != nil {
		return nil, err
	}
	portMu.Lock()
	_, ours := portsUp[port]
	portMu.Unlock()
	if ours && u.OnThisDevice() {
		return nil, errors.New("that port is one of Relay's own, from Multi connection")
	}
	return u, nil
}

// SetUpstream puts the proxy in front of every exit dialled from now on. kind
// is "socks5" or "http"; user and password are empty for a proxy without.
func SetUpstream(kind, host string, port int, user, password string) error {
	u, err := newUpstream(kind, host, port, user, password)
	if err != nil {
		return err
	}
	core.SetUpstream(u)
	return nil
}

// ClearUpstream goes back to dialling exits from this line.
func ClearUpstream() { core.SetUpstream(nil) }

// UpstreamOn is whether there is one.
func UpstreamOn() bool { return core.CurrentUpstream() != nil }

// UpstreamHere is whether an app on this device runs it: that app's own
// connections must then stay out of the tunnel. Not the first hop: Relay runs
// that one, and is out of its own tunnel already (core/hop.go).
func UpstreamHere() bool {
	u := core.CurrentUpstream()
	return u != nil && !u.Hop() && u.OnThisDevice()
}

// CheckUpstream is whether the proxy in use is there and takes us, asked of
// the proxy alone. Nil when none is set.
func CheckUpstream(timeoutMs int) error {
	u := core.CurrentUpstream()
	if u == nil {
		return nil
	}
	return u.Check(ms(timeoutMs))
}

// TestUpstream is what the Test button asks, of settings that need not be in
// use: whether the proxy is there, and whether something abroad answers
// through it. Answers how long that took, in milliseconds.
func TestUpstream(kind, host string, port int, user, password string, timeoutMs int) (int, error) {
	u, err := newUpstream(kind, host, port, user, password)
	if err != nil {
		return 0, err
	}
	if err := u.Check(min(ms(timeoutMs), 5*time.Second)); err != nil {
		return 0, err
	}
	began := time.Now()
	if _, err := core.SeenAsThrough(u, ms(timeoutMs)); err != nil {
		return 0, errors.New("the proxy is there, but nothing came back through it")
	}
	return int(time.Since(began).Milliseconds()), nil
}

// SetProxyVantage judges the exits as they answer through that proxy, with a
// store of their own (core/vantage.go), or from this line again. Not to be
// mixed with SetRelayVantage, which is asked for first.
func SetProxyVantage(on bool) {
	stopReach()
	if on {
		core.SetVantage(core.ProxyVantage, nil)
	} else {
		core.SetVantage("", nil)
	}
}
