package core

import (
	"encoding/binary"
	"net/netip"
	"testing"
)

func TestRouteRules(t *testing.T) {
	s, err := NewSplit(SplitOff, false, nil, nil, "")
	if err != nil {
		t.Fatal(err)
	}
	if s.Active() {
		t.Fatal("off with no routing must stay inactive")
	}
	err = s.SetRouting(RoutingOptions{
		BlockAds: true, BlockUDP443: true,
		Rules: []string{
			"proxy www.doubleclick.net", // custom whitelist beats the ads preset
			"direct example.com",
			"block 5.6.0.0/16",
			"direct uid:10123",
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if !s.Active() || !s.NeedsOwner() || !s.NeedsName() {
		t.Fatal("routing alone must activate the split")
	}
	ip := netip.MustParseAddr("5.6.7.8")
	cases := []struct {
		name string
		ip   netip.Addr
		uid  int
		udp  bool
		port uint16
		want RouteAction
		ok   bool
	}{
		{"www.doubleclick.net", netip.Addr{}, -1, false, 443, RouteProxy, true},
		{"ads.doubleclick.net", netip.Addr{}, -1, false, 443, RouteBlock, true},
		{"a.example.com", netip.Addr{}, -1, false, 443, RouteDirect, true},
		{"", ip, -1, false, 80, RouteBlock, true},
		{"other.example", netip.Addr{}, 10123, false, 443, RouteDirect, true},
		{"other.example", netip.Addr{}, -1, true, 443, RouteBlock, true},
		{"other.example", netip.Addr{}, -1, true, 53, RouteProxy, false},
		{"other.example", netip.Addr{}, -1, false, 443, RouteProxy, false},
	}
	for _, c := range cases {
		got, ok := s.presetAction(c.name, c.ip, c.uid, c.udp, c.port)
		if got != c.want || ok != c.ok {
			t.Errorf("presetAction(%q,%v,%d,udp=%v,port=%d) = %v,%v; want %v,%v",
				c.name, c.ip, c.uid, c.udp, c.port, got, ok, c.want, c.ok)
		}
	}
	// Mode off never sends the split list direct by itself.
	if s.Direct(true) || s.Direct(false) {
		t.Error("off must not direct anything through the split list")
	}
	for _, bad := range []string{"sideways example.com", "direct", "direct uid:-1", "direct -bad.com"} {
		if _, err := ParseRouteRule(bad); err == nil {
			t.Errorf("ParseRouteRule(%q) should fail", bad)
		}
	}
	if got, err := NormalizeRouteRule("DIRECT app:Org.Example.App"); err != nil || got != "direct app:org.example.app" {
		t.Errorf("NormalizeRouteRule app = %q, %v", got, err)
	}
}

func TestTorrentDetection(t *testing.T) {
	if !IsTorrentTCP([]byte("\x13BitTorrent protocol\x00\x00")) {
		t.Error("peer handshake")
	}
	if IsTorrentTCP([]byte("GET / HTTP/1.1\r\n")) || IsTorrentTCP(nil) {
		t.Error("ordinary traffic is not torrent")
	}
	tracker := make([]byte, 16)
	binary.BigEndian.PutUint64(tracker[:8], 0x41727101980)
	if !IsTorrentUDP(tracker) {
		t.Error("tracker connect")
	}
	if !IsTorrentUDP([]byte("d1:ad2:id20:abcdefghijklmnopqrst6:target20:abcdefghijklmnopqrste1:q9:find_node1:t2:aa1:y1:qe")) {
		t.Error("DHT query")
	}
	if IsTorrentUDP([]byte{0xc0, 0x00, 0x00, 0x01}) || IsTorrentUDP(nil) {
		t.Error("QUIC-looking bytes are not torrent")
	}
}

func TestNXDomain(t *testing.T) {
	q := []byte{0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0,
		3, 'a', 'd', 's', 7, 'e', 'x', 'a', 'm', 'p', 'l', 'e', 3, 'c', 'o', 'm', 0, 0, 1, 0, 1}
	r := nxdomain(q)
	if len(r) != len(q) || r[0] != 0x12 || r[2]&0x80 == 0 || r[3]&0x0f != 3 {
		t.Fatalf("nxdomain = % x", r)
	}
	if nxdomain(q[:8]) != nil {
		t.Error("a short query has no answer")
	}
}
