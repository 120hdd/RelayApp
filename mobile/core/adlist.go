package core

import (
	"bytes"
	"compress/gzip"
	"context"
	_ "embed"
	"errors"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// The names of ads and trackers, for the rule that blocks them. lists/ads.py
// says whose list it is and how it is made. The app carries one, so blocking
// works from the first connection on a line that lets nothing be fetched, and
// a newer one is read from this project's own repository while it is in use.
//
// All the list can do is block a name, so the worst a wrong one does is a site
// that does not open, and the connection list has Allow for that. ReadAds
// still refuses what would block half the internet: a name of one label.

//go:embed lists/ads.txt.gz
var adsCarried []byte

// AdList is the names as sorted hashes: a hundred thousand of them in 800 KB,
// where the same in a map is some ten times that, on a phone, for as long as
// the VPN is up. Two names with one hash is a chance of one in a hundred
// trillion for each name looked up.
type AdList struct {
	At     int64 // when it was made
	Source string
	hashes []uint64
}

const (
	// Fewer than this is a download cut short. lists/ads.py writes no less.
	adsAtLeast = 50_000

	adsFresh = 3 * 24 * time.Hour // older than this is worth asking for again
	adsRest  = time.Hour          // and one asked for in vain is left as long
)

func nameHash(name string) uint64 {
	h := uint64(14695981039346656037)
	for i := 0; i < len(name); i++ {
		h = (h ^ uint64(name[i])) * 1099511628211
	}
	return h
}

// ReadAds is a list out of its gzipped file.
func ReadAds(b []byte) (*AdList, error) {
	z, err := gzip.NewReader(bytes.NewReader(b))
	if err != nil {
		return nil, err
	}
	text, err := io.ReadAll(io.LimitReader(z, 32<<20))
	if err != nil {
		return nil, err
	}
	l := &AdList{hashes: make([]uint64, 0, 1<<17)}
	for len(text) > 0 {
		line, rest, _ := bytes.Cut(text, []byte{'\n'})
		text = rest
		name := string(bytes.TrimSpace(line))
		if at, ok := strings.CutPrefix(name, "# at: "); ok {
			l.At, _ = strconv.ParseInt(at, 10, 64)
		} else if v, ok := strings.CutPrefix(name, "# version: "); ok {
			l.Source = v
		} else if name != "" && name[0] != '#' && strings.IndexByte(name, '.') > 0 {
			l.hashes = append(l.hashes, nameHash(name))
		}
	}
	if len(l.hashes) < adsAtLeast {
		return nil, errors.New("the ad list is cut short")
	}
	sort.Slice(l.hashes, func(i, j int) bool { return l.hashes[i] < l.hashes[j] })
	return l, nil
}

// Len is how many names it holds, each meaning everything under it too.
func (l *AdList) Len() int { return len(l.hashes) }

// Has is whether a name, or any domain above it, is on the list.
func (l *AdList) Has(name string) bool {
	return up(name, func(s string) bool {
		h := nameHash(s)
		i := sort.Search(len(l.hashes), func(i int) bool { return l.hashes[i] >= h })
		return i < len(l.hashes) && l.hashes[i] == h
	})
}

// -- the copy in use ----------------------------------------------------------

var adsHeld atomic.Pointer[AdList]

var adsBook struct {
	sync.Mutex
	asked time.Time
}

func adsPath() string { return filepath.Join(StateDir(), "ads.txt.gz") }

var adsURLs = [][2]string{
	{"raw.githubusercontent.com", "https://raw.githubusercontent.com/120hdd/RelayApp/fleet/ads.txt.gz"},
	{"cdn.jsdelivr.net", "https://cdn.jsdelivr.net/gh/120hdd/RelayApp@fleet/ads.txt.gz"},
}

// Ads is the newest list there is on this phone. Read the first time blocking
// is used and kept.
func Ads() *AdList {
	if l := adsHeld.Load(); l != nil {
		return l
	}
	adsBook.Lock()
	defer adsBook.Unlock()
	if l := adsHeld.Load(); l != nil {
		return l
	}
	l, err := ReadAds(adsCarried)
	if err != nil {
		// Only a build with a broken file in it, and a test fails for that.
		l = &AdList{}
	}
	if b, err := os.ReadFile(adsPath()); err == nil {
		if newer, err := ReadAds(b); err == nil && newer.At > l.At {
			l = newer
		}
	}
	adsHeld.Store(l)
	return l
}

// IsAd is whether a name is one to block.
func IsAd(name string) bool { return name != "" && Ads().Has(name) }

// RefreshAds looks for a newer list if this one is old, and puts it in use
// under whatever is running. It takes as long as the line does, so on a
// goroutine of its own.
func RefreshAds() {
	held := Ads()
	adsBook.Lock()
	due := time.Since(time.Unix(held.At, 0)) > adsFresh && time.Since(adsBook.asked) > adsRest
	if due {
		adsBook.asked = time.Now()
	}
	adsBook.Unlock()
	if !due {
		return
	}
	for _, u := range adsURLs {
		ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
		status, body, err := fleetFetch(ctx, u[0], u[1], "GET", nil, nil, 30*time.Second)
		cancel()
		if err != nil || status != 200 {
			continue
		}
		l, err := ReadAds(body)
		if err != nil || l.At <= held.At {
			continue
		}
		adsHeld.Store(l)
		if err := writeWhole(adsPath(), body); err != nil {
			Note(LogWarn, "ads", false, "the new list was not kept: %v", err)
		}
		Note(LogInfo, "ads", false, "a newer list of %d names is in use", l.Len())
		return
	}
}
