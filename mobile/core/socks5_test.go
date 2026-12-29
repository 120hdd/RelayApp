package core

import (
	"bytes"
	"io"
	"net"
	"strings"
	"testing"
	"time"
)

func TestParseSocks5Upstream(t *testing.T) {
	up, err := ParseSocks5Upstream(" socks5://127.0.0.1:10808 ")
	if err != nil {
		t.Fatal(err)
	}
	if up.Address != "127.0.0.1:10808" || up.Username != "" || up.Password != "" {
		t.Fatalf("unexpected upstream: %+v", up)
	}

	up, err = ParseSocks5Upstream("socks5://user:p%40ss@[::1]:1080")
	if err != nil {
		t.Fatal(err)
	}
	if up.Address != "[::1]:1080" || up.Username != "user" || up.Password != "p@ss" {
		t.Fatalf("unexpected authenticated upstream: %+v", up)
	}
	if strings.Contains(up.String(), "p@ss") || strings.Contains(up.String(), "p%40ss") {
		t.Fatalf("String leaked the password: %s", up.String())
	}

	for _, bad := range []string{
		"", "127.0.0.1:10808", "http://127.0.0.1:10808", "socks5://127.0.0.1",
		"socks5://127.0.0.1:0", "socks5://127.0.0.1:65536",
		"socks5://127.0.0.1:10808/path", "socks5://127.0.0.1:10808?x=1",
	} {
		if _, err := ParseSocks5Upstream(bad); err == nil {
			t.Errorf("ParseSocks5Upstream(%q) succeeded", bad)
		}
	}
}

func TestSocks5UpstreamOpenNoAuth(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		greeting := make([]byte, 3)
		if _, err := io.ReadFull(c, greeting); err != nil || !bytes.Equal(greeting, []byte{5, 1, 0}) {
			return
		}
		_, _ = c.Write([]byte{5, 0})
		request := make([]byte, 10)
		if _, err := io.ReadFull(c, request); err != nil {
			return
		}
		want := []byte{5, 1, 0, 1, 203, 0, 113, 7, 0x01, 0xbb} // 203.0.113.7:443
		if !bytes.Equal(request, want) {
			return
		}
		_, _ = c.Write([]byte{5, 0, 0, 1, 127, 0, 0, 1, 0x04, 0x38})
		_, _ = io.Copy(c, c)
	}()

	up := &Socks5Upstream{Address: ln.Addr().String()}
	conn, early, err := up.Open("203.0.113.7:443", 2*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	if len(early) != 0 {
		t.Fatalf("early = %q, want none", early)
	}
	if _, err := conn.Write([]byte("ping")); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, 4)
	if _, err := io.ReadFull(conn, buf); err != nil {
		t.Fatal(err)
	}
	if string(buf) != "ping" {
		t.Fatalf("echo = %q", buf)
	}
}

func TestSocks5UpstreamOpenUsernamePasswordAndDomain(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		greeting := make([]byte, 4)
		if _, err := io.ReadFull(c, greeting); err != nil || !bytes.Equal(greeting, []byte{5, 2, 0, 2}) {
			return
		}
		_, _ = c.Write([]byte{5, 2})
		auth := make([]byte, 11) // 1, 4, user, 4, pass
		if _, err := io.ReadFull(c, auth); err != nil ||
			!bytes.Equal(auth, []byte{1, 4, 'u', 's', 'e', 'r', 4, 'p', 'a', 's', 's'}) {
			return
		}
		_, _ = c.Write([]byte{1, 0})
		head := make([]byte, 5)
		if _, err := io.ReadFull(c, head); err != nil {
			return
		}
		if !bytes.Equal(head, []byte{5, 1, 0, 3, 11}) {
			return
		}
		tail := make([]byte, 13) // example.com + port 443
		if _, err := io.ReadFull(c, tail); err != nil {
			return
		}
		if string(tail[:11]) != "example.com" || tail[11] != 0x01 || tail[12] != 0xbb {
			return
		}
		_, _ = c.Write([]byte{5, 0, 0, 3, 9, 'l', 'o', 'c', 'a', 'l', 'h', 'o', 's', 't', 0x04, 0x38})
		_, _ = io.Copy(c, c)
	}()

	up := &Socks5Upstream{Address: ln.Addr().String(), Username: "user", Password: "pass"}
	conn, _, err := up.Open("example.com:443", 2*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	conn.Close()
}

func TestSocks5UpstreamRefusalIsClear(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		defer c.Close()
		_, _ = io.CopyN(io.Discard, c, 3)
		_, _ = c.Write([]byte{5, 0})
		_, _ = io.CopyN(io.Discard, c, 10)
		_, _ = c.Write([]byte{5, 5, 0, 1, 0, 0, 0, 0, 0, 0})
	}()

	up := &Socks5Upstream{Address: ln.Addr().String()}
	_, _, err = up.Open("203.0.113.7:443", 2*time.Second)
	if err == nil || !strings.Contains(err.Error(), "connection refused") ||
		!strings.Contains(err.Error(), "203.0.113.7:443") {
		t.Fatalf("err = %v", err)
	}
}
