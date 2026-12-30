//go:build android || linux || darwin

// The tunnel's half of the rules: what goes around the exit, and how. What
// they answer is rules.go's business; this file is only the doing of it.
//
// Going around is the same three things the exit path does, done on the
// phone's own line instead - each socket protected out of the tun by the
// same dialControl the exit's socket is:
//
//	TCP     dialled straight to the address the app asked for
//	UDP     carried both ways, which the exit cannot do at all - so a call
//	        or a game that is going around works fully, not as TCP-only
//	DNS     asked of the line's own resolver, for names going around, so
//	        they are answered as seen from here
package core

import (
	"context"
	"net"
	"net/netip"
	"time"

	"github.com/sagernet/sing/common/bufio"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

// SetRules puts a set of rules under the running stack. nil, or one that is
// not Active, carries everything through the exit. Connections already open
// keep the way they were opened by.
func (t *Tunnel) SetRules(r *Rules) {
	if !r.Active() {
		r = nil
	}
	t.rules.Store(r)
}

// Rules is the rules in force, nil when there are none.
func (t *Tunnel) Rules() *Rules { return t.rules.Load() }

// Blocks is how many times a rule has stopped something.
func (t *Tunnel) Blocks() int { return t.hosts.Blocks() }

// decide decides one TCP connection, before anything is dialled.
//
// The app is a binder call, asked only when apps have rules. The name is
// usually already known from the DNS answer that produced the address, and
// only when it is not, and a name could change the answer, is the client's
// first message read for one. That is also what catches a browser that asks a
// resolver of its own, past ours. The read is the ClientHello
// for anything over TLS, which arrives as soon as the stack accepts, so it
// costs a few milliseconds there and at most firstBytes' short deadline for
// a protocol where the server speaks first.
//
// Returns whatever was read, so the caller can send it on: those bytes are
// the start of the connection and belong at the far end whichever way it
// goes.
func (h *handler) decide(conn net.Conn, r *Rules, source, destination M.Socksaddr, name string) (act Act, why string, first []byte, sni string) {
	ip, uid := destination.Addr.Unmap(), -1
	if r.NeedsOwner() {
		uid = ownerOf(ipProtoTCP, source.String(), destination.String())
	}
	if act, why = r.Decide(uid, name, ip); act != Blocked && name == "" && r.NeedsName() {
		if b, err := firstBytes(conn); err == nil && len(b) > 0 {
			first = b
			if sni = sniFrom(b); sni != "" {
				act, why = r.Decide(uid, sni, ip)
			}
		}
	}
	return act, why, first, sni
}

// decideUDP is the same decision for a UDP flow, made in JudgeFlow - where
// "through the exit" is a drop, since the exit has no UDP to offer. No first
// message to read here, so a name only counts if a lookup produced it.
func (h *handler) decideUDP(r *Rules, source, destination netip.AddrPort) (Act, string) {
	ip, uid := destination.Addr().Unmap(), -1
	if r.NeedsOwner() {
		uid = ownerOf(ipProtoUDP, source.String(), destination.String())
	}
	return r.Decide(uid, h.names.Name(ip), ip)
}

// dialStraight is one TCP connection on the phone's own line.
func dialStraight(ctx context.Context, target string, timeout time.Duration) (net.Conn, error) {
	d := net.Dialer{Timeout: timeout, Control: dialControl}
	return d.DialContext(ctx, "tcp4", target)
}

// carryUDP carries one UDP flow both ways on the phone's own line, until the
// stack's NAT times it out or either side closes.
//
// An unconnected socket rather than one dialled to the destination, because
// a flow in the stack's sense is keyed by its source: one app socket may
// send to several addresses, and each reply has to come back labelled with
// the address it came from.
func carryUDP(ctx context.Context, conn N.PacketConn) error {
	lc := net.ListenConfig{Control: dialControl}
	pc, err := lc.ListenPacket(ctx, "udp4", ":0")
	if err != nil {
		return err
	}
	defer pc.Close()
	return bufio.CopyPacketConn(ctx, conn, bufio.NewPacketConn(pc))
}

// askStraight asks one DNS query of the line's own resolver, over plain UDP
// on a protected socket. Plain, because that is all a line's resolver is
// guaranteed to speak - and these are names that are not filtered here, so
// what the line would forge is not what is being asked.
func askStraight(resolver netip.AddrPort, query []byte) ([]byte, error) {
	d := net.Dialer{Timeout: 4 * time.Second, Control: dialControl}
	c, err := d.Dial("udp4", resolver.String())
	if err != nil {
		return nil, err
	}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(4 * time.Second))
	if _, err := c.Write(query); err != nil {
		return nil, err
	}
	buf := make([]byte, 65535)
	for {
		n, err := c.Read(buf)
		if err != nil {
			return nil, err
		}
		// Only the answer to this query: the same ID. Anything else on the
		// socket is late from somewhere and not this question's business.
		if n >= 12 && len(query) >= 2 && buf[0] == query[0] && buf[1] == query[1] {
			return buf[:n], nil
		}
	}
}

// askDNSFor asks a query whichever way its name goes: the line's own
// resolver for a name going around, the exit for everything else - and the
// exit as well when the line's resolver does not answer, because an answer
// from the far side still lets the connection go straight; no answer at all
// lets nothing.
func (h *handler) askDNSFor(query []byte) ([]byte, error) {
	r := (*Tunnel)(h).Rules()
	if act, _ := r.Lookup(questionName(query)); act == ToLine {
		if resolver, ok := r.Resolver(); ok {
			if answer, err := askStraight(resolver, query); err == nil && len(answer) > 0 {
				return answer, nil
			}
		}
	}
	return h.askDNS(query)
}
