package core

import (
	"bytes"
	"encoding/base64"
	"errors"
	"fmt"
	"net"
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"
	"time"

	M "github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/common/varbin"
	"github.com/sagernet/sing/protocol/socks/socks5"
)

// A proxy of the person's own that every exit is reached through: another app
// on the same phone, or a machine on the same network, speaking SOCKS5 or
// HTTP CONNECT. The desktop's --via.
//
// For a line that blocks the exits' addresses outright and leaves that proxy
// working. The TLS to the exit, the check of its certificate and the CONNECT
// with the account travel inside, end to end, as they do without it: the proxy
// sees a stream to an address and nothing more.
//
// It is used in one place, Exit.reach, for every exit that has no Via of its
// own. So the race, the tests, the tunnel, an exit put in for another, the
// check of where it comes out and Multi connection's ports all go by it, and
// none of them has to be told. The user's own relay server does not: that is
// dialled straight, and is a Via.

// The two an Upstream can be.
const (
	UpstreamSocks = "socks5"
	UpstreamHTTP  = "http"
)

// upstreamPrefix begins every error that is about the proxy itself. The window
// knows it by this, as the desktop's does.
const upstreamPrefix = "upstream-proxy: "

var (
	// ErrUpstream is the proxy itself not being usable: closed, wanting a
	// password, or not the kind it was said to be. No exit was asked, so no
	// exit is to be blamed, and asking another one is no use.
	ErrUpstream = errors.New("the proxy cannot be used")

	// ErrUpstreamNoWay is the proxy working and the exit not reached through
	// it. That is about the exit, or about what is behind the proxy.
	ErrUpstreamNoWay = errors.New("not reached through your proxy")

	// errHopNoWay is that one when the hop is what is in front (hop.go).
	errHopNoWay error = hopNoWay{}
)

type upstreamError struct{ said string }

func (e *upstreamError) Error() string        { return e.said }
func (e *upstreamError) Is(target error) bool { return target == ErrUpstream }

// fault is one of them, about this proxy.
func (u *Upstream) fault(format string, args ...any) error {
	prefix := upstreamPrefix
	if u.hop {
		prefix = hopPrefix
	}
	return &upstreamError{prefix + fmt.Sprintf(format, args...)}
}

type hopNoWay struct{}

func (hopNoWay) Error() string { return "not reached past Cloudflare" }
func (hopNoWay) Unwrap() error { return ErrUpstreamNoWay }

// noWay is the proxy working and the exit not reached through it.
func (u *Upstream) noWay() error {
	if u.hop {
		return errHopNoWay
	}
	return ErrUpstreamNoWay
}

// Upstream is one such proxy.
type Upstream struct {
	kind           string
	addr           string // host:port; "" for a hop that is not up
	user, password string
	hop            bool // it is the first hop: see hop.go
}

var _ Way = (*Upstream)(nil)

// NewUpstream checks what somebody typed. The password never appears in what
// it says, nor in any other error here.
func NewUpstream(kind, host string, port int, user, password string) (*Upstream, error) {
	if kind != UpstreamSocks && kind != UpstreamHTTP {
		return nil, errors.New("choose SOCKS5 or HTTP")
	}
	host = strings.Trim(strings.TrimSpace(host), "[]")
	if host == "" || strings.ContainsAny(host, "/@ \t\r\n") ||
		strings.Contains(host, ":") && net.ParseIP(host) == nil {
		return nil, errors.New("the address is only a name or an IP address, like 127.0.0.1")
	}
	if port < 1 || port > 65535 {
		return nil, errors.New("the port is a number from 1 to 65535")
	}
	if len(user) > 255 || len(password) > 255 {
		return nil, errors.New("the username and the password can be 255 letters at most")
	}
	return &Upstream{kind: kind, addr: net.JoinHostPort(host, strconv.Itoa(port)),
		user: user, password: password}, nil
}

// Addr is where it is, host:port.
func (u *Upstream) Addr() string { return u.addr }

// OnThisDevice is whether another app here runs it, whose own traffic must
// then stay out of the tunnel.
func (u *Upstream) OnThisDevice() bool {
	host, _, _ := net.SplitHostPort(u.addr)
	if strings.EqualFold(host, "localhost") {
		return true
	}
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

var upstream atomic.Pointer[Upstream]

// SetUpstream puts one in front of every exit from now on; nil for none.
func SetUpstream(u *Upstream) {
	upstream.Store(u)
	lineDead.Clear()
}

// CurrentUpstream is the one in use, or nil.
func CurrentUpstream() *Upstream {
	if u := upstream.Load(); u != nil && !(u.hop && hopAside.Load() > 0) {
		return u
	}
	return nil
}

// UpstreamWay is the same as a Way: nil, and not a nil pointer in one, when
// there is none.
func UpstreamWay() Way {
	if u := CurrentUpstream(); u != nil {
		return u
	}
	return nil
}

// UpstreamHolds is whether a port of this device is the proxy's. One of
// Relay's own listeners there would be the exit reached through itself.
func UpstreamHolds(port int) bool {
	u := upstream.Load()
	if u == nil || !u.OnThisDevice() {
		return false
	}
	_, at, _ := net.SplitHostPort(u.addr)
	return at == strconv.Itoa(port)
}

// connect opens the socket to the proxy, kept out of our own tunnel.
func (u *Upstream) connect(timeout time.Duration) (net.Conn, error) {
	if u.addr == "" {
		return nil, u.fault("it is not up")
	}
	d := net.Dialer{Timeout: timeout, Control: dialControl}
	conn, err := d.Dial("tcp", u.addr)
	if err == nil {
		_ = conn.SetDeadline(time.Now().Add(timeout))
		if tcp, ok := conn.(*net.TCPConn); ok {
			_ = tcp.SetNoDelay(true)
		}
		return conn, nil
	}
	if errors.Is(err, syscall.ECONNREFUSED) || said(err, "connection refused", "actively refused") {
		return nil, u.fault("nothing is listening at %s", u.addr)
	}
	if slow(err) {
		return nil, u.fault("%s does not answer", u.addr)
	}
	return nil, u.fault("%s could not be reached (%v)", u.addr, err)
}

func slow(err error) bool {
	var ne net.Error
	return errors.As(err, &ne) && ne.Timeout()
}

// Open asks the proxy for a connection to target ("host:port").
func (u *Upstream) Open(target string, timeout time.Duration) (net.Conn, []byte, error) {
	conn, err := u.connect(timeout)
	if err != nil {
		return nil, nil, err
	}
	var early []byte
	if u.kind == UpstreamSocks {
		if err = u.greet(conn); err == nil {
			err = u.askSocks(conn, target)
		}
	} else {
		early, err = u.askHTTP(conn, target)
	}
	if err != nil {
		conn.Close()
		return nil, nil, err
	}
	_ = conn.SetDeadline(time.Time{})
	return conn, early, nil
}

// greet is SOCKS5 as far as the sign-in: all of it is between here and the
// proxy, so whatever fails in it is the proxy's.
func (u *Upstream) greet(conn net.Conn) error {
	methods := []byte{socks5.AuthTypeNotRequired}
	if u.user != "" || u.password != "" {
		methods = append(methods, socks5.AuthTypeUsernamePassword)
	}
	if err := socks5.WriteAuthRequest(conn, socks5.AuthRequest{Methods: methods}); err != nil {
		return u.fault("%s hung up", u.addr)
	}
	in := varbin.StubReader(conn)
	picked, err := socks5.ReadAuthResponse(in)
	if err != nil {
		// An HTTP proxy says nothing: it is still waiting for a line's end.
		return u.fault("%s does not speak SOCKS5", u.addr)
	}
	switch picked.Method {
	case socks5.AuthTypeNotRequired:
		return nil
	case socks5.AuthTypeUsernamePassword:
		if len(methods) == 1 {
			return u.fault("%s wants a username and a password", u.addr)
		}
		if err := socks5.WriteUsernamePasswordAuthRequest(conn, socks5.UsernamePasswordAuthRequest{
			Username: u.user, Password: u.password}); err != nil {
			return u.fault("%s hung up", u.addr)
		}
		if got, err := socks5.ReadUsernamePasswordAuthResponse(in); err != nil ||
			got.Status != socks5.UsernamePasswordStatusSuccess {
			return u.fault("%s refused the username or the password", u.addr)
		}
		return nil
	}
	return u.fault("%s wants a username and a password", u.addr)
}

// askSocks is the question after it, whose "no" is about the target.
func (u *Upstream) askSocks(conn net.Conn, target string) error {
	if err := socks5.WriteRequest(conn, socks5.Request{
		Command: socks5.CommandConnect, Destination: M.ParseSocksaddr(target)}); err != nil {
		return fmt.Errorf("the proxy hung up when it was asked: %w", err)
	}
	got, err := socks5.ReadResponse(varbin.StubReader(conn))
	if err != nil {
		return fmt.Errorf("the proxy gave no answer about it: %w", err)
	}
	if got.ReplyCode != socks5.ReplyCodeSuccess {
		return fmt.Errorf("the proxy answered %s", socksSaid(got.ReplyCode))
	}
	return nil
}

func socksSaid(code byte) string {
	switch code {
	case socks5.ReplyCodeNotAllowed:
		return "that its rules do not allow it"
	case socks5.ReplyCodeNetworkUnreachable, socks5.ReplyCodeHostUnreachable:
		return "that it cannot be reached"
	case socks5.ReplyCodeConnectionRefused:
		return "that the connection was refused"
	case socks5.ReplyCodeTTLExpired:
		return "that it took too long"
	}
	return fmt.Sprintf("no (%d)", code)
}

// askHTTP is CONNECT. What arrived behind the answer is the target's.
func (u *Upstream) askHTTP(conn net.Conn, target string) ([]byte, error) {
	req := "CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\n"
	if u.user != "" || u.password != "" {
		req += "Proxy-Authorization: Basic " +
			base64.StdEncoding.EncodeToString([]byte(u.user+":"+u.password)) + "\r\n"
	}
	if _, err := conn.Write([]byte(req + "\r\n")); err != nil {
		return nil, u.fault("%s hung up", u.addr)
	}
	var head []byte
	buf := make([]byte, 2048)
	for !bytes.Contains(head, headEnd) {
		n, err := conn.Read(buf)
		head = append(head, buf[:n]...)
		if len(head) >= 5 && !bytes.HasPrefix(head, []byte("HTTP/")) || len(head) > 32768 {
			return nil, u.fault("%s does not speak HTTP", u.addr)
		}
		if err != nil {
			// A proxy that says nothing for a while is asking on our behalf;
			// one that hangs up without a word never understood the question.
			if len(head) == 0 && !slow(err) {
				return nil, u.fault("%s does not speak HTTP", u.addr)
			}
			return nil, fmt.Errorf("the proxy gave no answer about it: %w", err)
		}
	}
	end := bytes.Index(head, headEnd)
	line := strings.TrimSpace(string(bytes.SplitN(head[:end], []byte("\r\n"), 2)[0]))
	code := ""
	if parts := strings.Fields(line); len(parts) > 1 {
		code = parts[1]
	}
	switch {
	case code == "407" && u.user == "" && u.password == "":
		return nil, u.fault("%s wants a username and a password", u.addr)
	case code == "407":
		return nil, u.fault("%s refused the username or the password", u.addr)
	case !strings.HasPrefix(code, "2"):
		return nil, fmt.Errorf("the proxy answered %s", line)
	}
	return head[end+len(headEnd):], nil
}

// upstreamCheckAt is what the HTTP kind is asked for by Check: CONNECT is all
// it can be asked, and it has to name something.
const upstreamCheckAt = "1.1.1.1:443"

// Check is whether the proxy is there and is what it was said to be. It says
// nothing about whether anything can be reached through it, and is quick: the
// answer comes from the proxy itself. One of the other kind is said to be.
func (u *Upstream) Check(timeout time.Duration) error {
	err := u.check(timeout / 2)
	if err == nil || !said(err, "does not speak") {
		return err
	}
	other := *u
	other.kind = UpstreamHTTP
	if u.kind == UpstreamHTTP {
		other.kind = UpstreamSocks
	}
	// Wanting a password is speaking it.
	if e := other.check(timeout / 2); e == nil || said(e, "password") {
		return u.fault("%s speaks %s, not %s", u.addr, kindTitle(other.kind), kindTitle(u.kind))
	}
	return err
}

func kindTitle(kind string) string {
	if kind == UpstreamSocks {
		return "SOCKS5"
	}
	return "HTTP"
}

func (u *Upstream) check(timeout time.Duration) error {
	conn, err := u.connect(timeout)
	if err != nil {
		return err
	}
	defer conn.Close()
	if u.kind == UpstreamSocks {
		return u.greet(conn)
	}
	// Its own "no" to the address, or silence while it tries, is a proxy that
	// is there.
	if _, err = u.askHTTP(conn, upstreamCheckAt); errors.Is(err, ErrUpstream) {
		return err
	}
	return nil
}
