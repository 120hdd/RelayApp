package core

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/binary"
	"errors"
	"io"
	"math/big"
	"net"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// A Windscribe server on this machine, on a line that does one thing or
// another with a handshake that has its name in it.

type lineDoes int32

const (
	lets lineDoes = iota
	hangsUp
	answersWithAPage
	saysNothing
	isSlow
	isDown // with a name or without
)

type fakeExit struct {
	t        *testing.T
	ln       net.Listener
	does     atomic.Int32
	slow     time.Duration
	cfg      *tls.Config
	mu       sync.Mutex
	names    []string // what each handshake said, in order
	connects atomic.Int32
}

var testCA = sync.OnceValues(func() (*x509.Certificate, *ecdsa.PrivateKey) {
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	ca := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "Relay test"},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour),
		IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	der, _ := x509.CreateCertificate(rand.Reader, ca, ca, &key.PublicKey, key)
	ca, _ = x509.ParseCertificate(der)
	exitRoots().AddCert(ca)
	return ca, key
})

func newFakeExit(t *testing.T, does lineDoes, serves string) *fakeExit {
	t.Helper()
	ca, caKey := testCA()
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	leaf := &x509.Certificate{SerialNumber: big.NewInt(2), DNSNames: []string{serves},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, err := x509.CreateCertificate(rand.Reader, leaf, ca, &key.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	f := &fakeExit{t: t, ln: ln, cfg: &tls.Config{
		Certificates: []tls.Certificate{{Certificate: [][]byte{der}, PrivateKey: key}}}}
	f.does.Store(int32(does))
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go f.serve(c)
		}
	}()

	// A folder of its own: what one test kept is not the next one's past.
	oldDir := DataDir()
	SetDataDir(t.TempDir())
	t.Cleanup(func() { SetDataDir(oldDir) })
	oldAgain, oldWait := nameAgain, nameWait
	nameWait = 1600 * time.Millisecond
	fresh := func() {
		LineChanged()
		names.mu.Lock()
		names.last, names.loaded = lineUnknown, false
		names.mu.Unlock()
	}
	fresh()
	t.Cleanup(func() { nameAgain, nameWait = oldAgain, oldWait; fresh() })
	return f
}

func (f *fakeExit) serve(c net.Conn) {
	defer c.Close()
	head := make([]byte, 5)
	if _, err := io.ReadFull(c, head); err != nil {
		return
	}
	body := make([]byte, binary.BigEndian.Uint16(head[3:]))
	if _, err := io.ReadFull(c, body); err != nil {
		return
	}
	hello := append(head, body...)
	name := ""
	if bytes.Contains(hello, []byte("totallyacdn.com")) || bytes.Contains(hello, []byte("surfshark.com")) {
		name = "named"
	}
	f.mu.Lock()
	f.names = append(f.names, name)
	f.mu.Unlock()

	does := lineDoes(f.does.Load())
	if name != "" || does == isDown {
		switch does {
		case hangsUp:
			_ = c.(*net.TCPConn).SetLinger(0)
			return
		case answersWithAPage:
			io.WriteString(c, "HTTP/1.1 302 found\r\nLocation: http://10.10.34.35:80\r\n\r\n")
			return
		case saysNothing, isDown:
			io.Copy(io.Discard, c)
			return
		case isSlow:
			time.Sleep(f.slow)
		}
	}
	t := tls.Server(&earlyConn{Conn: c, early: hello}, f.cfg)
	if t.Handshake() != nil {
		return
	}
	buf := make([]byte, 4096)
	for {
		n, err := t.Read(buf)
		if bytes.HasPrefix(buf[:n], []byte("CONNECT ")) {
			f.connects.Add(1)
			io.WriteString(t, "HTTP/1.1 200 OK\r\n\r\n")
		}
		if err != nil {
			return
		}
	}
}

func (f *fakeExit) said() string {
	f.mu.Lock()
	defer f.mu.Unlock()
	var out []string
	for _, n := range f.names {
		if n == "" {
			n = "bare"
		}
		out = append(out, n)
	}
	return strings.Join(out, " ")
}

func (f *fakeExit) forget() { f.mu.Lock(); f.names = nil; f.mu.Unlock() }

func (f *fakeExit) exit(name string) *Exit {
	e := NewExit("127.0.0.1", name, "u", "p")
	e.Port = f.ln.Addr().(*net.TCPAddr).Port
	return e
}

func (f *fakeExit) dial(timeout time.Duration) (time.Duration, error) {
	began := time.Now()
	c, err := f.exit(wsName).Dial(timeout)
	if c != nil {
		c.Close()
	}
	return time.Since(began), err
}

const wsName = "nl-024.totallyacdn.com"

func saysOf(line string) lineSays { s, _, _ := names.ask(line); return s }

func eventually(t *testing.T, what string, is func() bool) {
	t.Helper()
	for end := time.Now().Add(8 * time.Second); time.Now().Before(end); time.Sleep(20 * time.Millisecond) {
		if is() {
			return
		}
	}
	t.Fatalf("never happened: %s", what)
}

func TestTheNameIsSaidWhereItCarries(t *testing.T) {
	f := newFakeExit(t, lets, "*.totallyacdn.com")
	for range 3 {
		if _, err := f.dial(3 * time.Second); err != nil {
			t.Fatal(err)
		}
	}
	if f.said() != "named named named" || saysOf("127.0.0.1") != lineCarries {
		t.Fatalf("said %q", f.said())
	}
}

func TestACutNameIsLeftOutAndRemembered(t *testing.T) {
	for what, does := range map[string]lineDoes{"hangs up": hangsUp, "a page": answersWithAPage} {
		t.Run(what, func(t *testing.T) {
			f := newFakeExit(t, does, "*.totallyacdn.com")
			took, err := f.dial(3 * time.Second)
			if err != nil {
				t.Fatal(err)
			}
			if took > secondAskMin {
				t.Fatalf("waited %v on a name that was plainly cut", took)
			}
			if _, err := f.dial(3 * time.Second); err != nil {
				t.Fatal(err)
			}
			if f.said() != "named bare bare" || saysOf("127.0.0.1") != lineCuts {
				t.Fatalf("said %q", f.said())
			}
		})
	}
}

// Silence is the slow one: nobody waits it out, and what it means is settled
// behind their back.
func TestANameThatGetsNoAnswerDoesNotHoldAnybodyUp(t *testing.T) {
	f := newFakeExit(t, saysNothing, "*.totallyacdn.com")
	took, err := f.dial(4 * time.Second)
	if err != nil {
		t.Fatal(err)
	}
	if took > 1200*time.Millisecond {
		t.Fatalf("took %v", took)
	}
	if saysOf("127.0.0.1") != lineUnknown {
		t.Fatal("called cut before the name had its time")
	}
	eventually(t, "the line called one that cuts names", func() bool { return saysOf("127.0.0.1") == lineCuts })
	f.forget()
	if took, err := f.dial(4 * time.Second); err != nil || took > 300*time.Millisecond || f.said() != "bare" {
		t.Fatalf("after: %v %v %q", took, err, f.said())
	}
}

func TestASlowNameIsNotACutOne(t *testing.T) {
	f := newFakeExit(t, isSlow, "*.totallyacdn.com")
	f.slow = 1100 * time.Millisecond
	if _, err := f.dial(4 * time.Second); err != nil {
		t.Fatal(err)
	}
	eventually(t, "the line called one that carries names", func() bool { return saysOf("127.0.0.1") == lineCarries })
	if n := f.connects.Load(); n != 0 {
		t.Fatalf("%d sign-ins from handshakes alone", n)
	}
}

// The race of the two is over before anything is signed in to: one CONNECT.
func TestTheLoserDoesNotSignIn(t *testing.T) {
	f := newFakeExit(t, isSlow, "*.totallyacdn.com")
	f.slow = 900 * time.Millisecond
	c, _, err := f.exit(wsName).Open("example.com:443", 4*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	time.Sleep(time.Second)
	if n := f.connects.Load(); n != 1 || f.said() != "named bare" {
		t.Fatalf("%d sign-ins, said %q", n, f.said())
	}
}

func TestAWrongCertificateIsNotAskedAround(t *testing.T) {
	f := newFakeExit(t, lets, "somebody.else.example")
	_, err := f.dial(3 * time.Second)
	if err == nil || !strings.Contains(err.Error(), "does not serve") {
		t.Fatalf("said %v", err)
	}
	if f.said() != "named" || saysOf("127.0.0.1") != lineUnknown {
		t.Fatalf("said %q", f.said())
	}
}

func TestADeadServerSaysNothingAboutTheLine(t *testing.T) {
	f := newFakeExit(t, isDown, "*.totallyacdn.com")
	took, err := f.dial(1200 * time.Millisecond)
	if err != ErrFiltered || took > 1500*time.Millisecond {
		t.Fatalf("%v after %v", err, took)
	}
	time.Sleep(nameWait - 900*time.Millisecond)
	if saysOf("127.0.0.1") != lineUnknown {
		t.Fatal("a server that is down was taken for a line that cuts names")
	}
}

func TestAnotherNetworkStartsAfresh(t *testing.T) {
	f := newFakeExit(t, hangsUp, "*.totallyacdn.com")
	if _, err := f.dial(3 * time.Second); err != nil {
		t.Fatal(err)
	}
	_, gen, _ := names.ask("127.0.0.1")
	LineChanged()
	f.does.Store(int32(lets))
	f.forget()
	// One begun on the old network ends now, and has no say.
	names.cut("127.0.0.1", gen, io.EOF)
	if _, err := f.dial(3 * time.Second); err != nil {
		t.Fatal(err)
	}
	if f.said() != "named" {
		t.Fatalf("said %q", f.said())
	}
}

// A line that stops cutting is noticed by a try nobody waits for.
func TestTheNameIsTriedAgainBehindTheConnection(t *testing.T) {
	f := newFakeExit(t, hangsUp, "*.totallyacdn.com")
	nameAgain = []time.Duration{10 * time.Millisecond, time.Hour}
	if _, err := f.dial(3 * time.Second); err != nil {
		t.Fatal(err)
	}
	time.Sleep(30 * time.Millisecond)
	f.does.Store(int32(isSlow))
	f.slow = 700 * time.Millisecond
	f.forget()
	took, err := f.dial(3 * time.Second)
	if err != nil || took > 400*time.Millisecond {
		t.Fatalf("the connection waited for the try: %v %v", took, err)
	}
	eventually(t, "the name carried again", func() bool { return saysOf("127.0.0.1") == lineCarries })
	if f.connects.Load() != 0 {
		t.Fatal("the try signed in")
	}
}

func TestOneFailureDoesNotTurnALineThatCarried(t *testing.T) {
	f := newFakeExit(t, lets, "*.totallyacdn.com")
	_, _ = f.dial(3 * time.Second)
	f.does.Store(int32(hangsUp))
	if _, err := f.dial(3 * time.Second); err != nil {
		t.Fatal(err)
	}
	if saysOf("127.0.0.1") != lineCarries {
		t.Fatal("turned at the first")
	}
	if _, err := f.dial(3 * time.Second); err != nil {
		t.Fatal(err)
	}
	if saysOf("127.0.0.1") != lineCuts {
		t.Fatal("not turned at the second")
	}
}

func TestSurfsharkIsNeverNamed(t *testing.T) {
	f := newFakeExit(t, lets, "*.prod.surfshark.com")
	e := f.exit("de-fra.prod.surfshark.com")
	for _, say := range []Saying{SayByLine, SayName, SayNothing} {
		e.Say = say
		c, err := e.Dial(3 * time.Second)
		if err != nil {
			t.Fatal(err)
		}
		c.Close()
	}
	if f.said() != "bare bare bare" {
		t.Fatalf("said %q", f.said())
	}
}

func TestTheLastWayIsKeptForTheExport(t *testing.T) {
	f := newFakeExit(t, lets, "*.totallyacdn.com")
	if _, known := LastNameSent(); known {
		t.Fatal("known before anything was dialled")
	}
	_, _ = f.dial(3 * time.Second)
	if sent, known := LastNameSent(); !sent || !known {
		t.Fatal("a name that carried was not kept")
	}
	LineChanged()
	f.does.Store(int32(hangsUp))
	_, _ = f.dial(3 * time.Second)
	// Read back as the next run would.
	names.mu.Lock()
	names.last, names.loaded = lineUnknown, false
	names.mu.Unlock()
	if sent, known := LastNameSent(); sent || !known {
		b, _ := os.ReadFile(lastNamePath())
		t.Fatalf("a cut name was not kept: %s", b)
	}
}

// Past the person's own proxy another line sees the name: what is found there
// is kept apart from this one, and is not what a phone file starts on.
func TestTheProxysLineIsItsOwn(t *testing.T) {
	f := newFakeExit(t, hangsUp, "*.totallyacdn.com")
	(&proxyFor{kind: UpstreamSocks, to: f.ln.Addr().String()}).using(t)
	for range 2 {
		if _, err := f.dial(3 * time.Second); err != nil {
			t.Fatal(err)
		}
	}
	if f.said() != "named bare bare" {
		t.Fatalf("said %q", f.said())
	}
	if _, known := LastNameSent(); known || saysOf("127.0.0.1") != lineUnknown {
		t.Fatal("the proxy's line was taken for this one")
	}
	if !names.known(nil) {
		t.Fatal("the proxy's line is not remembered")
	}
	SetUpstream(nil)
	if names.known(nil) {
		t.Fatal("and is taken for this one once the proxy is gone")
	}
}

func TestADeadServerPastTheProxySaysSo(t *testing.T) {
	f := newFakeExit(t, isDown, "*.totallyacdn.com")
	(&proxyFor{kind: UpstreamSocks, to: f.ln.Addr().String()}).using(t)
	_, err := f.dial(1200 * time.Millisecond)
	if !errors.Is(err, ErrUpstreamNoWay) || !errors.Is(err, ErrFiltered) {
		t.Fatalf("said %v", err)
	}
}
