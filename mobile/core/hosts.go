package core

import (
	"encoding/json"
	"io"
	"sort"
	"sync"
	"time"
)

// What went where, counted as it goes.
//
// The desktop's proxy writes this to a file every other second and the window
// reads it back; there is no file here and no second process to write one -
// the thing carrying the bytes is in the same address space as the thing
// being asked. So it is counted in memory, at the one place every connection
// already passes through.
//
// What a row is: one destination, as the program asked for it. Not resolved,
// not reverse-looked-up, not tidied. A hostname in here is whatever something
// on this phone asked for, and it reaches the page as text to put in a list -
// the same rule the desktop states, and it matters more here, because on a
// phone the asking program is usually not the one reading the list.
//
// There is no `app` column. The desktop knows which program opened a socket
// because it can look up the owner of a local port; an Android app cannot
// see another app's sockets, and the tun hands over packets rather than
// processes. Left null rather than guessed at - the page already draws a row
// without one, and a wrong name would be worse than none.
type Hosts struct {
	mu    sync.Mutex
	rows  map[string]*hostRow
	since time.Time

	// What the rules blocked, by name, apart from the rest: a page asks for
	// its ads over and over, and in one list they would push out the rows
	// somebody opened it for.
	stopped map[string]*hostRow
	// How many times something was blocked, whatever is left of the rows.
	blocks int

	// Capped, because a phone left connected overnight talking to a hundred
	// analytics endpoints should not grow a map until something notices. The
	// least recently seen goes when the cap is reached, which is the row
	// least likely to be the one somebody opened the sheet to find.
	limit int
}

type hostRow struct {
	// What the sheet shows: the name it was looked up under when this app
	// answered that lookup, and the address otherwise. The desktop's `host`
	// is a name because its proxy is asked for one by name; here the name has
	// to be remembered, and when it was not there is nothing honest to show
	// but the address.
	Host string `json:"host"`
	// The address, always, whatever Host says. Kept because it is what the
	// row is really about and what two names for one CDN would collapse.
	Addr  string  `json:"addr"`
	App   *string `json:"app"`
	Pid   int     `json:"pid"`
	Up    int64   `json:"up"`
	Down  int64   `json:"down"`
	Hits  int     `json:"hits"`
	Live  int     `json:"live"`
	First float64 `json:"first"`
	Last  float64 `json:"last"`
	// Went straight out by the phone's own line rather than through the
	// exit, because a rule said so. Absent when false, so the
	// desktop's shape is unchanged for every row it does not apply to.
	Direct bool `json:"direct,omitempty"`
	// Stopped by a rule, or by the list of ads and trackers: it never left.
	Blocked bool `json:"blocked,omitempty"`
	// Every time because the app itself is blocked, so that allowing the name
	// would let nothing through.
	ByApp bool `json:"byApp,omitempty"`
}

const (
	hostsLimit   = 400
	stoppedLimit = 200
)

func newHosts() *Hosts {
	return &Hosts{rows: map[string]*hostRow{}, stopped: map[string]*hostRow{},
		since: time.Now(), limit: hostsLimit}
}

// block records something that was not let out: a name, or the address of a
// connection that had none. byApp: the app is what is blocked.
func (h *Hosts) block(what, app string, byApp bool) {
	if h == nil || what == "" {
		return
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	h.blocks++
	now := float64(time.Now().UnixNano()) / 1e9
	row := h.stopped[what]
	if row == nil {
		if len(h.stopped) >= stoppedLimit {
			evictOldest(h.stopped)
		}
		row = &hostRow{Host: what, Addr: what, First: now, Blocked: true, ByApp: true}
		h.stopped[what] = row
	}
	row.ByApp = row.ByApp && byApp
	if app != "" && row.App == nil {
		row.App = &app
	}
	row.Hits++
	row.Last = now
}

// Blocks is how many times something was blocked since the tunnel came up.
func (h *Hosts) Blocks() int {
	if h == nil {
		return 0
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	return h.blocks
}

// opened records a connection starting.
//
// Keyed on the address rather than on the label: the address is what the
// connection is actually to, and two rows for one destination because a name
// arrived late would be two rows nobody asked for.
func (h *Hosts) opened(addr, label, app string) *hostRow {
	if h == nil {
		return nil
	}
	h.mu.Lock()
	defer h.mu.Unlock()

	if len(addr) > 120 {
		addr = addr[:120]
	}
	if len(label) > 120 {
		label = label[:120]
	}
	now := float64(time.Now().UnixNano()) / 1e9

	row := h.rows[addr]
	if row == nil {
		if len(h.rows) >= h.limit {
			evictOldest(h.rows)
		}
		row = &hostRow{Host: addr, Addr: addr, First: now}
		h.rows[addr] = row
	}
	// A name learned later fills in a row that started without one: an app
	// can dial an address before anything looked it up, and the lookup that
	// explains it may land a second afterwards.
	if label != "" && row.Host == row.Addr {
		row.Host = label
	}
	// Same rule for the program: filled in the first time the platform will
	// say, and never overwritten - two apps sharing a destination is real,
	// and the first one to reach it is a truer answer than the last.
	if app != "" && row.App == nil {
		name := app
		row.App = &name
	}
	row.Hits++
	row.Live++
	row.Last = now
	return row
}

// straight marks a row as one that went around the exit.
func (h *Hosts) straight(row *hostRow) {
	if h == nil || row == nil {
		return
	}
	h.mu.Lock()
	row.Direct = true
	h.mu.Unlock()
}

// rename gives a row the name its own traffic announced.
//
// Separate from opened because the name arrives later: the connection has to
// exist before the client can say anything on it. Only ever fills in a row
// still labelled by address, so the first name wins and a second connection
// to a shared address cannot relabel the first one.
func (h *Hosts) rename(addr, label string) {
	if h == nil || label == "" {
		return
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	if row := h.rows[addr]; row != nil && row.Host == row.Addr {
		if len(label) > 120 {
			label = label[:120]
		}
		row.Host = label
	}
}

// moved adds bytes to a row while its connection is still carrying them.
//
// Counted as they pass, not when the connection ends. Adding at close was
// how a 50 MB download read as 1 MB: one long download is one connection,
// and its bytes reached the meter only when it closed - and an app keeps
// that connection open long after the file is done.
func (h *Hosts) moved(row *hostRow, up, down int64) {
	if h == nil || row == nil {
		return
	}
	h.mu.Lock()
	row.Up += up
	row.Down += down
	h.mu.Unlock()
}

// closed records a connection ending. What it carried is already counted.
func (h *Hosts) closed(row *hostRow) {
	if h == nil || row == nil {
		return
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	if row.Live > 0 {
		row.Live--
	}
	row.Last = float64(time.Now().UnixNano()) / 1e9
}

// counted is a writer that adds what it writes to a row as it goes. One
// lock per chunk io.Copy hands it - 32 KB at a time, nothing next to the
// cost of the write itself.
type counted struct {
	w    io.Writer
	h    *Hosts
	row  *hostRow
	down bool
	flow *flow
}

func (c counted) Write(p []byte) (int, error) {
	if c.flow != nil && !c.down {
		c.flow.sending(len(p))
	}
	n, err := c.w.Write(p)
	if c.flow != nil && !c.down {
		c.flow.sent(n)
	} else if c.flow != nil && n > 0 {
		c.flow.got(n)
	}
	if n > 0 {
		if c.down {
			c.h.moved(c.row, 0, int64(n))
		} else {
			c.h.moved(c.row, int64(n), 0)
		}
	}
	return n, err
}

// evictOldest drops the least recently seen row. Called with the lock held.
func evictOldest(rows map[string]*hostRow) {
	var oldest string
	var when float64
	for k, v := range rows {
		// A connection still open is never the one to drop: it is the row
		// most likely to be growing, and dropping it would lose the count
		// its own copiers are still adding to.
		if v.Live > 0 {
			continue
		}
		if oldest == "" || v.Last < when {
			oldest, when = k, v.Last
		}
	}
	if oldest != "" {
		delete(rows, oldest)
	}
}

// JSON is the shape the log sheet reads, and the desktop's shape exactly.
func (h *Hosts) JSON() string {
	if h == nil {
		return `{"live":false,"rows":[]}`
	}
	h.mu.Lock()
	rows := make([]hostRow, 0, len(h.rows)+len(h.stopped))
	for _, list := range []map[string]*hostRow{h.rows, h.stopped} {
		for _, v := range list {
			rows = append(rows, *v)
		}
	}
	since, blocks := float64(h.since.UnixNano())/1e9, h.blocks
	h.mu.Unlock()

	// Busiest first. The sheet sorts for itself, but a truncated list should
	// be truncated at the boring end.
	sort.Slice(rows, func(i, j int) bool {
		return rows[i].Up+rows[i].Down > rows[j].Up+rows[j].Down
	})

	out := map[string]any{
		"live":   true,
		"rows":   rows,
		"total":  len(rows),
		"blocks": blocks,
		"since":  since,
		"at":     float64(time.Now().UnixNano()) / 1e9,
	}
	b, err := json.Marshal(out)
	if err != nil {
		return `{"live":false,"rows":[]}`
	}
	return string(b)
}
