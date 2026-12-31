package core

import (
	"crypto/tls"
	"encoding/json"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// Whether an exit is called by its name in the handshake, where that is a
// choice. Only Windscribe's are: they answer with it and without.
//
// Which of the two carries depends on the line, not on the server (both
// measured in Iran, 2026-12-26, NAMED_EXITS in core/ovpn-proxy.py):
//
//   - On one home line everything opened without the name, and then an upload
//     never finished. Telegram worked and hardly a page did.
//   - On another every handshake with .totallyacdn.com in it was cut, and
//     without it uploads were fine.
//
// So the name goes first. A line that cuts it shows that during the handshake;
// a line that needs it shows nothing until an upload hangs. What was found is
// kept per line, and core/ovpn-proxy.py does the same: change both together.

// Saying is what an exit is called by. Only an exit that answers both ways
// listens to it.
type Saying int

const (
	// SayByLine finds out which one this line carries, and remembers it.
	SayByLine Saying = iota
	// SayName and SayNothing are for Diagnose, which compares the two.
	SayName
	SayNothing
)

const (
	windscribeSuffix = ".totallyacdn.com"

	// Nobody waits nameWait out: after a few round trips the same exit is
	// asked without its name too, on a second connection, and the first of the
	// two is used. The one that loses is closed before anything is signed in to.
	secondAskMin = 600 * time.Millisecond
	secondAskMax = 1500 * time.Millisecond
)

// nameWait is how long a named handshake may go unanswered before the line
// counts as having swallowed it. A variable so a test need not sit through it.
var nameWait = 5 * time.Second

// nameAgain is how long a line that cut the name is dialled without it before
// the name is tried again, on a connection of its own that nobody waits for.
var nameAgain = []time.Duration{5 * time.Minute, 15 * time.Minute, time.Hour}

type lineSays int

const (
	lineUnknown lineSays = iota
	lineCarries          // the name gets through
	lineCuts             // it does not, and the exit answers without
)

type lineName struct {
	says   lineSays
	missed int // cut in a row on a line that carried it before
	step   int // into nameAgain
	again  time.Time
}

// nameMemory is what each line did with a name. A line is the address the
// socket left from, so Wi-Fi and mobile data are two of them.
type nameMemory struct {
	mu    sync.Mutex
	lines map[string]*lineName
	// Goes up when the network changes, so that a handshake begun on the old
	// one has no say about the new one, even at the same address.
	gen    int
	last   lineSays
	loaded bool
}

var names nameMemory

// LineChanged is the phone having moved to another network: what the last one
// did with a name says nothing about this one.
func LineChanged() {
	Note(LogDetail, "exit", false, "the phone's network changed")
	names.mu.Lock()
	defer names.mu.Unlock()
	names.lines = nil
	names.gen++
}

// ask is what is known about a line. again is true for one caller when the
// name is due another try there.
func (m *nameMemory) ask(line string) (says lineSays, gen int, again bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	l := m.lines[line]
	if l == nil {
		return lineUnknown, m.gen, false
	}
	if l.says == lineCuts && time.Now().After(l.again) {
		// Held off while that try is under way.
		l.again = time.Now().Add(2 * nameWait)
		again = true
	}
	return l.says, m.gen, again
}

// known is whether anything has been found out yet, going by the road an exit
// with this Via is dialled on.
func (m *nameMemory) known(via Way) bool {
	road := roadOf(via)
	m.mu.Lock()
	defer m.mu.Unlock()
	for line, l := range m.lines {
		if (line == road || road == "" && !strings.HasPrefix(line, "by ")) && l.says != lineUnknown {
			return true
		}
	}
	return false
}

func (m *nameMemory) at(line string, gen int) *lineName {
	if gen != m.gen {
		return nil
	}
	if m.lines == nil {
		m.lines = map[string]*lineName{}
	}
	if m.lines[line] == nil {
		m.lines[line] = &lineName{}
	}
	return m.lines[line]
}

// carried is a named handshake that was answered.
func (m *nameMemory) carried(line string, gen int) {
	m.mu.Lock()
	defer m.mu.Unlock()
	l := m.at(line, gen)
	if l == nil {
		return
	}
	if l.says != lineCarries {
		Note(LogInfo, "exit", false, "Windscribe servers are called by their name on this line")
	}
	*l = lineName{says: lineCarries}
}

// cut is a named handshake that failed where the exit answered without.
func (m *nameMemory) cut(line string, gen int, err error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	l := m.at(line, gen)
	if l == nil {
		return
	}
	if l.says == lineCarries {
		// It has carried names until now, so one that failed may be that one
		// server's doing. Two in a row are the line's.
		if l.missed++; l.missed < 2 {
			return
		}
	}
	if l.says != lineCuts {
		Note(LogInfo, "exit", false, "a Windscribe server's name is cut on this line (%v) - going on without it", err)
		*l = lineName{says: lineCuts}
	} else if l.step < len(nameAgain)-1 {
		l.step++
	}
	l.again = time.Now().Add(nameAgain[l.step])
}

func lastNamePath() string { return filepath.Join(StateDir(), "windscribe-name.json") }

type lastName struct {
	Sent bool `json:"sent"`
}

// load reads what the last run used. Called with the lock held.
func (m *nameMemory) load() {
	if m.loaded || DataDir() == "" {
		return
	}
	m.loaded = true
	var was lastName
	if b, err := os.ReadFile(lastNamePath()); err == nil && m.last == lineUnknown && json.Unmarshal(b, &was) == nil {
		m.last = lineCuts
		if was.Sent {
			m.last = lineCarries
		}
	}
}

// used keeps how a straight connection was opened, for the file the phone
// exports. Written only when it is not what was there.
func (m *nameMemory) used(line string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.load()
	l := m.lines[line]
	if l == nil || l.says == lineUnknown || l.says == m.last {
		return
	}
	m.last = l.says
	if DataDir() != "" {
		_ = writeJSON(lastNamePath(), lastName{Sent: l.says == lineCarries})
	}
}

// LastNameSent is whether the last straight connection to a Windscribe server
// said its name. known is false when there has not been one.
func LastNameSent() (sent, known bool) {
	names.mu.Lock()
	defer names.mu.Unlock()
	names.load()
	return names.last == lineCarries, names.last != lineUnknown
}

// eitherWay is an exit that answers with its name and without.
func (e *Exit) eitherWay() bool {
	return strings.HasSuffix(strings.ToLower(strings.TrimSuffix(e.Name, ".")), windscribeSuffix)
}

// roadOf is what stands between this phone and an exit: the user's server, the
// person's own proxy, or nothing. Past either of the first two it is another
// line that sees the name, whatever address the socket left from.
func roadOf(via Way) string {
	if via != nil {
		return "by the server"
	}
	if u := CurrentUpstream(); u != nil && u.hop {
		return "by the first hop" // its port is another one each time
	} else if u != nil {
		return "by the proxy " + u.kind + " " + u.addr
	}
	return ""
}

// line is which one a connection went out on.
func (e *Exit) line(raw net.Conn) string {
	if road := roadOf(e.Via); road != "" {
		return road
	}
	host, _, err := net.SplitHostPort(raw.LocalAddr().String())
	if err != nil {
		return raw.LocalAddr().String()
	}
	return host
}

// used is a connection opened, kept for the export when it was a straight one:
// the phone that imports the file has neither the server nor the proxy.
func (e *Exit) used(line string) {
	if !strings.HasPrefix(line, "by ") {
		names.used(line)
	}
}

type shake struct {
	conn  *tls.Conn
	err   error
	named bool
}

// dialByLine is Dial for an exit that answers both ways.
func (e *Exit) dialByLine(timeout time.Duration) (*tls.Conn, error) {
	began := time.Now()
	deadline := began.Add(timeout)
	raw, err := e.reach(timeout)
	if err != nil {
		return nil, err // the address did not answer: no name was said yet
	}
	trip := time.Since(began)
	line := e.line(raw)
	says, gen, again := names.ask(line)

	if says == lineCuts {
		if again {
			go e.sayAgain()
		}
		conn, err := e.shake(raw, deadline, "")
		if err == nil {
			e.used(line)
		}
		return conn, err
	}

	got := make(chan shake, 2)
	go func() {
		// To its own deadline, which can be past the caller's: a name that is
		// answered late was not cut, and only the end of this tells.
		conn, err := e.shake(raw, time.Now().Add(nameWait), e.Name)
		got <- shake{conn, err, true}
	}()
	bare := false
	askBare := func() {
		bare = true
		go func() {
			raw, err := e.reach(time.Until(deadline))
			if err != nil {
				got <- shake{nil, err, false}
				return
			}
			conn, err := e.shake(raw, deadline, "")
			got <- shake{conn, err, false}
		}()
	}

	wait := min(max(4*trip, secondAskMin), secondAskMax)
	if says == lineCarries {
		wait = secondAskMax
	}
	second := time.NewTimer(wait)
	defer second.Stop()
	over := time.NewTimer(time.Until(deadline))
	defer over.Stop()

	var nameErr, bareErr error
	for {
		select {
		case <-second.C:
			if !bare {
				askBare()
			}
		case <-over.C:
			left := 0
			if nameErr == nil {
				left++
			}
			if bare && bareErr == nil {
				left++
			}
			go e.hearOut(got, left, line, gen, false)
			return nil, e.throughWhat(ErrFiltered)
		case r := <-got:
			switch {
			case r.named && r.err == nil:
				names.carried(line, gen)
				if bare && bareErr == nil {
					go e.hearOut(got, 1, line, gen, false)
				}
				e.used(line)
				return r.conn, nil
			case r.named && isCertificate(r.err):
				// Somebody answered, and it is not them. Not asked again.
				if bare && bareErr == nil {
					go e.hearOut(got, 1, line, gen, false)
				}
				return nil, r.err
			case r.named:
				nameErr = r.err
				if bareErr != nil {
					return nil, bareErr
				}
				if !bare {
					askBare()
				}
			case r.err == nil:
				if nameErr != nil {
					names.cut(line, gen, nameErr)
					e.used(line)
				} else {
					go e.hearOut(got, 1, line, gen, true)
				}
				return r.conn, nil
			default:
				bareErr = r.err
				if nameErr != nil {
					return nil, bareErr
				}
			}
		}
	}
}

// hearOut waits for the handshakes nobody needs any more, closes them, and
// keeps what the named one says about the line. bareWorked is whether the exit
// answered without its name: only then is silence at the name the line's doing.
func (e *Exit) hearOut(got <-chan shake, n int, line string, gen int, bareWorked bool) {
	for ; n > 0; n-- {
		r := <-got
		if r.conn != nil {
			r.conn.Close()
		}
		if !r.named {
			continue
		}
		if r.err == nil {
			names.carried(line, gen)
		} else if bareWorked && !isCertificate(r.err) {
			names.cut(line, gen, r.err)
		}
	}
}

// sayAgain tries the name on a line that cut it, on a connection of its own.
// It stops at the handshake, so the account is not signed in to.
func (e *Exit) sayAgain() {
	raw, err := e.reach(nameWait)
	if err != nil {
		return
	}
	line := e.line(raw)
	_, gen, _ := names.ask(line)
	conn, err := e.shake(raw, time.Now().Add(nameWait), e.Name)
	if err == nil {
		conn.Close()
		names.carried(line, gen)
	} else if !isCertificate(err) {
		names.cut(line, gen, err)
	}
}

// settleName finds out what the line does with a name before a run asks a
// whole list, so that they do not each find out for themselves. A variable so
// a test needs no exits.
var settleName = func(pool []Server, timeout time.Duration) {
	if names.known(reachVia()) {
		return
	}
	for _, s := range pool {
		if s.Provider == "windscribe" {
			_, _ = tlsCheckThrough(s, timeout, reachVia())
			return
		}
	}
}
