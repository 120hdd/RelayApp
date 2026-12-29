package core

import (
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// Socks5Upstream is a SOCKS5 proxy Relay dials through before it reaches a
// provider exit: phone -> local proxy (for example PattNG/Aether in
// proxy-only mode) -> provider exit -> internet.
//
// It is a Way, like Exit and TunnelServer, so Exit.Via can carry the TLS
// connection to the provider through it without changing how the provider
// certificate is checked or how CONNECT is spoken afterwards.
type Socks5Upstream struct {
	Address  string // host:port of the SOCKS5 proxy
	Username string
	Password string
}

var _ Way = (*Socks5Upstream)(nil)

// ParseSocks5Upstream reads socks5://[user[:password]@]host:port.
//
// The password is deliberately never included in an error. A path, query or
// fragment is refused rather than ignored: silently dropping part of what
// somebody pasted would make Relay connect somewhere other than where they
// asked.
func ParseSocks5Upstream(text string) (*Socks5Upstream, error) {
	text = strings.TrimSpace(text)
	if text == "" {
		return nil, errors.New("enter a SOCKS5 address, like socks5://127.0.0.1:10808")
	}
	u, err := url.Parse(text)
	if err != nil {
		return nil, errors.New("that SOCKS5 address could not be read; use socks5://127.0.0.1:10808")
	}
	if !strings.EqualFold(u.Scheme, "socks5") {
		return nil, errors.New("the upstream proxy must start with socks5://")
	}
	if u.Path != "" && u.Path != "/" || u.RawQuery != "" || u.Fragment != "" {
		return nil, errors.New("a SOCKS5 address is only socks5://host:port, with nothing after the port")
	}
	host := u.Hostname()
	portText := u.Port()
	if host == "" || portText == "" {
		return nil, errors.New("a SOCKS5 address needs a host and a port, like socks5://127.0.0.1:10808")
	}
	port, err := strconv.Atoi(portText)
	if err != nil || port < 1 || port > 65535 {
		return nil, errors.New("the SOCKS5 port must be from 1 to 65535")
	}
	up := &Socks5Upstream{Address: net.JoinHostPort(host, strconv.Itoa(port))}
	if u.User != nil {
		up.Username = u.User.Username()
		up.Password, _ = u.User.Password()
		if len(up.Username) > 255 || len(up.Password) > 255 {
			return nil, errors.New("the SOCKS5 username and password must each be at most 255 bytes")
		}
	}
	return up, nil
}

// String is the address safe to show in settings and errors: no password.
func (s *Socks5Upstream) String() string {
	if s == nil {
		return ""
	}
	if s.Username == "" {
		return "socks5://" + s.Address
	}
	return "socks5://" + url.User(s.Username).String() + "@" + s.Address
}

// Open asks the SOCKS5 proxy for a TCP connection to target ("host:port").
// The returned connection is ready for Exit's TLS handshake; SOCKS5 itself
// adds no bytes after its reply, so there is never early data.
func (s *Socks5Upstream) Open(target string, timeout time.Duration) (net.Conn, []byte, error) {
	if s == nil || s.Address == "" {
		return nil, nil, errors.New("no SOCKS5 upstream is set")
	}
	if timeout <= 0 {
		timeout = 10 * time.Second
	}
	dialer := net.Dialer{Timeout: timeout, Control: dialControl}
	conn, err := dialer.Dial("tcp", s.Address)
	if err != nil {
		return nil, nil, fmt.Errorf("could not reach the SOCKS5 upstream at %s: %w", s.Address, err)
	}
	_ = conn.SetDeadline(time.Now().Add(timeout))
	if err := s.handshake(conn, target); err != nil {
		conn.Close()
		return nil, nil, err
	}
	_ = conn.SetDeadline(time.Time{})
	if tcp, ok := conn.(*net.TCPConn); ok {
		_ = tcp.SetNoDelay(true)
	}
	return conn, nil, nil
}

func (s *Socks5Upstream) handshake(conn net.Conn, target string) error {
	methods := []byte{0x00} // no authentication
	if s.Username != "" || s.Password != "" {
		methods = []byte{0x00, 0x02} // no auth, or username/password
	}
	if _, err := conn.Write(append([]byte{0x05, byte(len(methods))}, methods...)); err != nil {
		return fmt.Errorf("the SOCKS5 upstream at %s did not answer: %w", s.Address, err)
	}
	var greeting [2]byte
	if _, err := io.ReadFull(conn, greeting[:]); err != nil {
		return fmt.Errorf("the SOCKS5 upstream at %s did not answer: %w", s.Address, err)
	}
	if greeting[0] != 0x05 {
		return fmt.Errorf("%s is not speaking SOCKS5", s.Address)
	}
	switch greeting[1] {
	case 0x00:
	case 0x02:
		if s.Username == "" && s.Password == "" {
			return fmt.Errorf("the SOCKS5 upstream at %s wants a username and password", s.Address)
		}
		if err := s.authenticate(conn); err != nil {
			return err
		}
	case 0xff:
		return fmt.Errorf("the SOCKS5 upstream at %s accepted neither no-auth nor username/password", s.Address)
	default:
		return fmt.Errorf("the SOCKS5 upstream at %s chose an unsupported sign-in method (%d)", s.Address, greeting[1])
	}

	request, err := socks5ConnectRequest(target)
	if err != nil {
		return err
	}
	if _, err := conn.Write(request); err != nil {
		return fmt.Errorf("the SOCKS5 upstream at %s did not take the connection request: %w", s.Address, err)
	}
	var head [4]byte
	if _, err := io.ReadFull(conn, head[:]); err != nil {
		return fmt.Errorf("the SOCKS5 upstream at %s did not answer the connection request: %w", s.Address, err)
	}
	if head[0] != 0x05 {
		return fmt.Errorf("%s is not speaking SOCKS5", s.Address)
	}
	if head[1] != 0x00 {
		return fmt.Errorf("the SOCKS5 upstream at %s refused the connection to %s: %s",
			s.Address, target, socks5ReplyName(head[1]))
	}
	// Consume the bound address. Its value is not needed, but leaving any of
	// it unread would corrupt the provider TLS handshake that follows.
	var rest int
	switch head[3] {
	case 0x01: // IPv4 + port
		rest = net.IPv4len + 2
	case 0x04: // IPv6 + port
		rest = net.IPv6len + 2
	case 0x03: // domain length, domain, port
		var n [1]byte
		if _, err := io.ReadFull(conn, n[:]); err != nil {
			return fmt.Errorf("the SOCKS5 upstream at %s sent an incomplete reply: %w", s.Address, err)
		}
		rest = int(n[0]) + 2
	default:
		return fmt.Errorf("the SOCKS5 upstream at %s sent an unknown address type (%d)", s.Address, head[3])
	}
	if _, err := io.CopyN(io.Discard, conn, int64(rest)); err != nil {
		return fmt.Errorf("the SOCKS5 upstream at %s sent an incomplete reply: %w", s.Address, err)
	}
	return nil
}

func (s *Socks5Upstream) authenticate(conn net.Conn) error {
	user := []byte(s.Username)
	pass := []byte(s.Password)
	if len(user) > 255 || len(pass) > 255 {
		return errors.New("the SOCKS5 username and password must each be at most 255 bytes")
	}
	req := make([]byte, 0, 3+len(user)+len(pass))
	req = append(req, 0x01, byte(len(user)))
	req = append(req, user...)
	req = append(req, byte(len(pass)))
	req = append(req, pass...)
	if _, err := conn.Write(req); err != nil {
		return fmt.Errorf("the SOCKS5 upstream at %s did not answer sign-in: %w", s.Address, err)
	}
	var reply [2]byte
	if _, err := io.ReadFull(conn, reply[:]); err != nil {
		return fmt.Errorf("the SOCKS5 upstream at %s did not answer sign-in: %w", s.Address, err)
	}
	if reply[0] != 0x01 || reply[1] != 0x00 {
		return fmt.Errorf("the SOCKS5 upstream at %s refused the username or password", s.Address)
	}
	return nil
}

func socks5ConnectRequest(target string) ([]byte, error) {
	host, portText, err := net.SplitHostPort(target)
	if err != nil {
		return nil, fmt.Errorf("cannot ask SOCKS5 for %q: it is not host:port", target)
	}
	port, err := strconv.Atoi(portText)
	if err != nil || port < 1 || port > 65535 {
		return nil, fmt.Errorf("cannot ask SOCKS5 for %q: the port must be from 1 to 65535", target)
	}
	req := []byte{0x05, 0x01, 0x00} // version, CONNECT, reserved
	if ip := net.ParseIP(host); ip != nil {
		if ip4 := ip.To4(); ip4 != nil {
			req = append(req, 0x01)
			req = append(req, ip4...)
		} else {
			req = append(req, 0x04)
			req = append(req, ip.To16()...)
		}
	} else {
		if host == "" || len(host) > 255 {
			return nil, fmt.Errorf("cannot ask SOCKS5 for %q: the host name is empty or too long", target)
		}
		req = append(req, 0x03, byte(len(host)))
		req = append(req, host...)
	}
	var p [2]byte
	binary.BigEndian.PutUint16(p[:], uint16(port))
	return append(req, p[:]...), nil
}

func socks5ReplyName(code byte) string {
	switch code {
	case 0x01:
		return "general SOCKS server failure"
	case 0x02:
		return "connection not allowed by ruleset"
	case 0x03:
		return "network unreachable"
	case 0x04:
		return "host unreachable"
	case 0x05:
		return "connection refused"
	case 0x06:
		return "TTL expired"
	case 0x07:
		return "command not supported"
	case 0x08:
		return "address type not supported"
	default:
		return fmt.Sprintf("reply code %d", code)
	}
}
