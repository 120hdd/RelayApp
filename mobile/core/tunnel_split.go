//go:build android || linux || darwin

// The tunnel's half of split tunnelling: what goes around the exit, and how.
// What is listed, and which way round that cuts, is split.go's business;
// this file is only the doing of it.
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

// SetSplit puts a set of rules under the running stack. nil, or one that is
// not Active, carries everything through the exit. Connections already open
// keep the way they were opened by.
func (t *Tunnel) SetSplit(s *Split) {
	if s != nil && !s.Active() {
		s = nil
	}
	t.split.Store(s)
}

// Split is the rules in force, nil when there are none.
func (t *Tunnel) Split() *Split { return t.split.Load() }

// decideTCP decides one TCP connection, before anything is dialled.
//
// Cheapest evidence first: custom rules, the ads preset and the split list
// by address and known name; the app only when a rule can use it; the first
// message only when a name or a BitTorrent handshake can still change the
// answer. Returns whatever was read, so the caller can send it on: those
// bytes belong at the far end whichever way the connection goes.
func (h *handler) decideTCP(conn net.Conn, s *Split, source, destination M.Socksaddr, name string) (action RouteAction, first []byte, sni string) {
	ip := destination.Addr.Unmap()
	uid := -1
	owner := func() int {
		if uid < 0 && s.NeedsOwner() {
			uid = ownerOf(ipProtoTCP, source.String(), destination.String())
		}
		return uid
	}
	if a, ok := s.presetAction(name, ip, owner(), false, destination.Port); ok {
		return a, nil, ""
	}
	listed := s.mode != SplitOff && (s.AddrListed(ip) || s.NameListed(name) || s.UidListed(owner()))
	if s.Direct(listed) {
		return RouteDirect, nil, ""
	}
	// Still proxy-bound. Peek only when the first message can change that:
	// an unknown name a rule might match, or a torrent handshake.
	if (name == "" && s.NeedsName()) || s.TorrentDirect() {
		if b, err := firstBytes(conn); err == nil && len(b) > 0 {
			first = b
			if s.TorrentDirect() && IsTorrentTCP(b) {
				return RouteDirect, first, ""
			}
			if name == "" {
				if sni = sniFrom(b); sni != "" {
					if a, ok := s.presetAction(sni, ip, uid, false, destination.Port); ok {
						return a, first, sni
					}
					if s.Direct(s.mode != SplitOff && s.NameListed(sni)) {
						return RouteDirect, first, sni
					}
				}
			}
		}
	}
	return RouteProxy, first, sni
}

// decideUDP is the same decision for a UDP flow, made in JudgeFlow - where
// proxy means drop, since the exit has no UDP to offer. The first packet is
// available there, so tracker and DHT traffic can go direct. exempt says
// leak protection must not hold this flow back: a custom direct rule or
// torrent-direct is the person asking for the bare line on purpose.
func (h *handler) decideUDP(s *Split, source, destination netip.AddrPort, first []byte) (action RouteAction, exempt bool) {
	ip := destination.Addr().Unmap()
	name := h.names.Name(ip)
	uid := -1
	if s.NeedsOwner() {
		uid = ownerOf(ipProtoUDP, source.String(), destination.String())
	}
	if a, ok := s.presetAction(name, ip, uid, true, destination.Port()); ok {
		return a, a == RouteDirect
	}
	if s.TorrentDirect() && IsTorrentUDP(first) {
		return RouteDirect, true
	}
	listed := s.mode != SplitOff && (s.AddrListed(ip) || s.NameListed(name) || s.UidListed(uid))
	if s.Direct(listed) {
		return RouteDirect, false
	}
	return RouteProxy, false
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
	s := (*Tunnel)(h).Split()
	if s != nil {
		if a, ok := s.DNSAction(questionName(query)); ok && a == RouteBlock {
			if answer := nxdomain(query); answer != nil {
				return answer, nil
			}
		}
	}
	if s != nil && s.DirectDNS(questionName(query)) {
		if resolver, ok := s.Resolver(); ok {
			if answer, err := askStraight(resolver, query); err == nil && len(answer) > 0 {
				return answer, nil
			}
		}
	}
	return h.askDNS(query)
}
