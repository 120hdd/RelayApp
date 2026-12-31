//go:build android || linux || darwin

package core

import (
	"context"
	"crypto/tls"
	"io"
	"net"
	"net/netip"
	"testing"
	"time"

	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/buf"
	M "github.com/sagernet/sing/common/metadata"
)

// recordWay is a way out that says where it was asked to go and hands over
// what it was sent.
type recordWay struct {
	asked chan string
	got   chan []byte
}

func (w *recordWay) Open(target string, _ time.Duration) (net.Conn, []byte, error) {
	w.asked <- target
	near, far := net.Pipe()
	go func() {
		b := make([]byte, 4096)
		n, _ := far.Read(b)
		w.got <- b[:n]
		far.Close()
	}()
	return near, nil, nil
}

func ruledTunnel(t *testing.T, rules string) (*handler, *recordWay) {
	w := &recordWay{asked: make(chan string, 4), got: make(chan []byte, 4)}
	tn := &Tunnel{hosts: newHosts(), names: newDNSNames()}
	tn.exit.Store(&wayBox{w})
	tn.SetRules(rulesFor(t, rules, ""))
	return (*handler)(tn), w
}

// hello is what a browser says first to a site.
func hello(t *testing.T, name string) []byte {
	near, far := net.Pipe()
	go tls.Client(near, &tls.Config{ServerName: name}).Handshake()
	b := make([]byte, 4096)
	n, err := far.Read(b)
	far.Close()
	if err != nil {
		t.Fatal(err)
	}
	return b[:n]
}

// One connection whose name nothing looked up here: what a browser that asks a
// resolver of its own looks like. The name is read off its first message.
func TestCarryByRule(t *testing.T) {
	h, w := ruledTunnel(t, `{"ads":true,"sites":{"example.com":"block"}}`)
	to := M.ParseSocksaddr("93.184.216.34:443")
	for name, through := range map[string]bool{"cdn.yektanet.com": false, "www.example.com": false, "github.com": true} {
		app, conn := net.Pipe()
		first := hello(t, name)
		done := make(chan struct{})
		go func() { h.carry(context.Background(), conn, M.Socksaddr{}, to); conn.Close(); close(done) }()
		if _, err := app.Write(first); err != nil {
			t.Fatal(err)
		}
		if !through {
			app.SetReadDeadline(time.Now().Add(3 * time.Second))
			if _, err := app.Read(make([]byte, 1)); err != io.EOF {
				t.Errorf("%s: a blocked connection should be closed, got %v", name, err)
			}
		} else if got := <-w.got; string(got) != string(first) {
			t.Errorf("%s: what was read to decide was not sent on: %d bytes of %d", name, len(got), len(first))
		}
		app.Close()
		<-done
	}
	if n := len(w.asked); n != 1 {
		t.Errorf("the exit was asked for %d connections, want the one", n)
	}
	if n := h.hosts.Blocks(); n != 2 {
		t.Errorf("%d counted as blocked, want 2", n)
	}
}

type answers chan []byte

func (a answers) WritePacket(b *buf.Buffer, _ M.Socksaddr) error {
	a <- append([]byte(nil), b.Bytes()...)
	return nil
}

func TestBlockedLookup(t *testing.T) {
	h, w := ruledTunnel(t, `{"ads":true}`)
	got := make(answers, 1)
	h.NewDNSPacket(question("cdn.yektanet.com"), M.Socksaddr{}, M.Socksaddr{}, got)
	select {
	case a := <-got:
		if answerCode(a) != 3 {
			t.Errorf("%x", a)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("no answer")
	}
	if len(w.asked) != 0 {
		t.Error("the resolver was asked for a blocked name")
	}
	if h.hosts.Blocks() != 1 {
		t.Errorf("%d counted", h.hosts.Blocks())
	}
}

func TestJudgeFlowByRule(t *testing.T) {
	h, _ := ruledTunnel(t, `{"sites":{"9.0.0.0/8":"line","9.9.9.9":"block","a.example":"line"}}`)
	h.names.remember(netip.MustParseAddr("1.2.3.4"), "x.a.example")
	for to, want := range map[string]tun.FlowAction{"9.1.1.1:443": tun.ActionAccept, "9.9.9.9:443": tun.ActionDrop,
		"1.2.3.4:443": tun.ActionAccept, "8.8.8.8:443": tun.ActionDrop} {
		if got := h.JudgeFlow(ipProtoUDP, netip.AddrPort{}, netip.MustParseAddrPort(to), nil).Action; got != want {
			t.Errorf("udp to %s: %v, want %v", to, got, want)
		}
	}
	h, _ = ruledTunnel(t, `{"guardAll":true,"sites":{"9.0.0.0/8":"line"}}`)
	if h.JudgeFlow(ipProtoUDP, netip.AddrPort{}, netip.MustParseAddrPort("9.1.1.1:443"), nil).Action != tun.ActionDrop {
		t.Error("leak protection lets no UDP around the exit")
	}
}
