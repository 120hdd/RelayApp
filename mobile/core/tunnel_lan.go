//go:build android || linux || darwin

package core

import (
	"context"
	"net"
	"net/netip"
	"time"
)

// tunnelLAN is a running tunnel as the LAN proxy sees it.
type tunnelLAN struct{ t *Tunnel }

// LANBackend is this tunnel's way out, offered to a LANProxy. It follows the
// tunnel: when SetWay replaces the exit, connections the proxy opens from
// then on go through the new one, exactly as the phone's own do.
func (t *Tunnel) LANBackend() LANBackend { return tunnelLAN{t} }

func (b tunnelLAN) Open(target string, timeout time.Duration) (net.Conn, []byte, error) {
	return b.t.open(target, timeout)
}

// Decide asks the rules what the phone's own connections are asked, as far as
// they can be asked of a device that is not this one: the address, and the
// name (given, or remembered from the DNS answer that produced the address).
// The app cannot be: the connection belongs to none here, so no app's rule
// covers it.
func (b tunnelLAN) Decide(host string) (Act, string) {
	name, ip := host, netip.Addr{}
	if a, err := netip.ParseAddr(host); err == nil {
		name, ip = b.t.names.Name(a.Unmap()), a
	}
	return b.t.Rules().Decide(-1, name, ip)
}

func (b tunnelLAN) DialStraight(ctx context.Context, target string, timeout time.Duration) (net.Conn, error) {
	return dialStraight(ctx, target, timeout)
}

func (b tunnelLAN) Hosts() *Hosts { return b.t.hosts }
