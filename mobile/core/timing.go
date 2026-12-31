package core

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strings"
	"sync"
	"time"
)

// Settings, Servers: timing them.
//
// One question, how long you have. The ways of choosing which servers are
// timed each come to a number of them, and that to a time. A run then pings
// each one, signs in to it with the account and times that, a few at a time,
// and opens the sites that were named from there.
//
// The desktop's on Linux is app/signtest.py, and what a choice comes to is
// app/sweep.py's selected_names: change them together.

// The ways of choosing.
const (
	TimeCompany         = "company"
	TimeCompanyLocation = "company-location"
	TimeLocation        = "location"
	TimeAll             = "all"
)

var timeScopes = []string{TimeCompany, TimeCompanyLocation, TimeLocation, TimeAll}

const (
	// Servers asked at once. Each is a sign-in, and more than about five at a
	// time and some providers answer 407 to all of them.
	timeAtOnce = 3
	// What a server costs when the account's own pace does not set it.
	timeEach  = 2 * time.Second
	timePing  = 4 * time.Second
	timeLogin = 6 * time.Second
	timeSite  = 15 * time.Second
	// This many refusals of the account in a row and its provider is left
	// alone: going on is how an account gets locked.
	timeRefusals  = 8
	timeSaveEvery = 12
)

// -- how fast an account may be signed in with ---------------------------------

// signInPace is engine.py's SIGNIN_BURST and SIGNIN_EVERY, and nordvpn.py's.
func signInPace(provider string) (burst float64, every time.Duration) {
	if provider == "nordvpn" {
		return 4, 15 * time.Second
	}
	return 40, 2 * time.Second
}

type signInLeft struct {
	left float64
	at   time.Time
}

var (
	signInMu   sync.Mutex
	signInHeld = map[string]signInLeft{}
)

// takeSignIn waits for this provider's turn, or says false when stopped.
var takeSignIn = func(provider string, stop <-chan struct{}) bool {
	burst, every := signInPace(provider)
	for {
		signInMu.Lock()
		now := time.Now()
		h, known := signInHeld[provider]
		if !known {
			h = signInLeft{burst, now}
		}
		h.left = min(burst, h.left+float64(now.Sub(h.at))/float64(every))
		h.at = now
		wait := time.Duration(0)
		if h.left >= 1 {
			h.left--
		} else {
			wait = time.Duration((1 - h.left) * float64(every))
		}
		signInHeld[provider] = h
		signInMu.Unlock()
		if wait == 0 {
			select {
			case <-stop:
				return false
			default:
				return true
			}
		}
		select {
		case <-stop:
			return false
		case <-time.After(wait):
		}
	}
}

// -- who the addresses are rented from -----------------------------------------

// Landlord is one row of .state/owners.tsv, the desktop's file: ip, asn, owner,
// country, city, when it was asked.
type Landlord struct{ ASN, Name, Country, City string }

// Label is what a company is called and chosen by; "" when nobody could name it.
func (o Landlord) Label() string {
	if o.Name == "" || o.Name == "-" {
		return ""
	}
	if o.ASN == "" {
		return o.Name
	}
	return o.Name + " " + o.ASN
}

func OwnersPath() string { return filepath.Join(StateDir(), "owners.tsv") }

// LoadOwners is that table by address. Missing is empty: nothing is known.
func LoadOwners() map[string]Landlord {
	out := map[string]Landlord{}
	b, err := os.ReadFile(OwnersPath())
	if err != nil {
		return out
	}
	for _, line := range strings.Split(string(b), "\n") {
		cell := strings.Split(strings.TrimRight(line, "\r"), "\t")
		if len(cell) < 3 || cell[0] == "" {
			continue
		}
		o := Landlord{ASN: cell[1], Name: cell[2]}
		if len(cell) > 4 {
			o.Country, o.City = cell[3], cell[4]
		}
		out[cell[0]] = o
	}
	return out
}

const ownersService = "http://ip-api.com/batch?fields=status,query,country,city,isp,org,as,asname"

// How long between two of its requests: it takes fifteen a minute.
var ownersPause = 5 * time.Second

// askOwners is one request, a hundred addresses at most.
var askOwners = func(ctx context.Context, ips []string) ([]byte, error) {
	body, err := json.Marshal(ips)
	if err != nil {
		return nil, err
	}
	status, got, err := Fetch(ctx, "ip-api.com", ownersService, http.MethodPost,
		map[string]string{"Content-Type": "application/json"}, body, 20*time.Second)
	if err != nil {
		return nil, err
	}
	if status != http.StatusOK {
		return nil, fmt.Errorf("the lookup answered %d", status)
	}
	return got, nil
}

// LookUpOwners asks whose the addresses are that nobody was asked about yet,
// and adds them to the table. How many were asked about.
func LookUpOwners(ctx context.Context, pool []Server) (asked int, err error) {
	have := LoadOwners()
	var missing []string
	for _, s := range pool {
		if _, ok := have[s.Addr]; !ok && s.Addr != "" {
			have[s.Addr] = Landlord{}
			missing = append(missing, s.Addr)
		}
	}
	sort.Strings(missing)
	var rows strings.Builder
	today := time.Now().Format("2006-01-02")
	for i := 0; i < len(missing); i += 100 {
		if i > 0 {
			select {
			case <-ctx.Done():
			case <-time.After(ownersPause):
			}
		}
		part := missing[i:min(i+100, len(missing))]
		var got []byte
		if got, err = askOwners(ctx, part); err != nil {
			break
		}
		var list []struct{ Query, Country, City, Isp, Org, As, Asname string }
		if err = json.Unmarshal(got, &list); err != nil {
			break
		}
		named := map[string]Landlord{}
		for _, o := range list {
			who := Landlord{Country: cell(o.Country), City: cell(o.City)}
			for _, n := range []string{o.Asname, o.Isp, o.Org} {
				if who.Name = cell(n); who.Name != "" {
					break
				}
			}
			if asn, _, _ := strings.Cut(cell(o.As), " "); strings.HasPrefix(asn, "AS") {
				who.ASN = asn
			}
			named[o.Query] = who
		}
		for _, ip := range part {
			o := named[ip]
			if o.Name == "" {
				// Written down too, or it is asked about again every time.
				o.Name = "-"
			}
			fmt.Fprintf(&rows, "%s\t%s\t%s\t%s\t%s\t%s\n", ip, o.ASN, o.Name, o.Country, o.City, today)
		}
		asked += len(part)
	}
	if asked == 0 {
		return 0, err
	}
	f, openErr := os.OpenFile(OwnersPath(), os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600)
	if openErr != nil {
		return 0, openErr
	}
	defer f.Close()
	if _, writeErr := f.WriteString(rows.String()); writeErr != nil {
		return 0, writeErr
	}
	return asked, nil
}

// cell is a value as the table can hold it: tabs are what separates them.
func cell(s string) string { return strings.Join(strings.Fields(s), " ") }

// -- what a choice comes to ----------------------------------------------------

var pinnedTail = regexp.MustCompile(`_[0-9.]+\.ovpn$`)

// timeKey is what two servers have in common that makes them one location:
// their name without the time in front and the address behind.
func timeKey(file string) string { return pinnedTail.ReplaceAllString(BaseName(file), "") }

// PickTimed is which servers a choice comes to: the first of each group, in
// the order of their names, so that two runs of one choice time the same ones.
// sweep.py's selected_names.
func PickTimed(pool []Server, owners map[string]Landlord, scope string, chosen []string) []Server {
	pool = slices.Clone(pool)
	sort.SliceStable(pool, func(i, j int) bool { return pool[i].File < pool[j].File })
	wanted, seen := map[string]bool{}, map[string]bool{}
	for _, c := range chosen {
		wanted[c] = true
	}
	var out []Server
	for _, s := range pool {
		who := owners[s.Addr].Label()
		if len(wanted) > 0 && !wanted[who] {
			continue
		}
		var key string
		switch scope {
		case TimeCompany, TimeCompanyLocation:
			if who == "" {
				continue // there is no company to be one of
			}
			if key = who; scope == TimeCompanyLocation {
				key += "|" + timeKey(s.File)
			}
		case TimeLocation:
			key = timeKey(s.File)
		default:
			key = s.File
		}
		if !seen[key] {
			seen[key] = true
			out = append(out, s)
		}
	}
	return out
}

// timeMinutes is what those would take: by the slower of the servers a few at
// a time, and the pace the busiest account may sign in at. A site is a sign-in
// more.
func timeMinutes(pool []Server, sites int) int {
	per := map[string]int{}
	for _, s := range pool {
		per[s.Provider] += 1 + sites
	}
	all, paced := 0, time.Duration(0)
	for p, n := range per {
		burst, every := signInPace(p)
		all += n
		paced = max(paced, time.Duration(max(0, float64(n)-burst)*float64(every)))
	}
	took := max(paced, time.Duration(all)*timeEach/timeAtOnce)
	return max(1, int((took+time.Minute-1)/time.Minute))
}

// saidMinutes is a time as finely as the page says it: from two hours on by
// the half hour (howLong, in both apps).
func saidMinutes(m int) int {
	if m < 120 {
		return m
	}
	return (m + 15) / 30 * 30
}

// Company is one that rents addresses out, and how many of the pool are its.
type Company struct {
	Name  string `json:"name"`
	Owner string `json:"owner"`
	ASN   string `json:"asn"`
	Count int    `json:"count"`
}

// TimeStop is one place on the ruler.
type TimeStop struct {
	Scope   string `json:"scope"`
	Count   int    `json:"count"`
	Minutes int    `json:"minutes"`
}

// TimePlan is what the screen draws before a run.
type TimePlan struct {
	OK        bool       `json:"ok"`
	Total     int        `json:"total"`
	Pool      int        `json:"pool"`
	Scope     string     `json:"scope"`
	Stops     []TimeStop `json:"stops"`
	Companies []Company  `json:"companies"`
	Chosen    []string   `json:"chosen"`
	Untraced  int        `json:"untraced"`
	Sites     []string   `json:"sites"`
	// The sites earlier runs opened, and how many servers opened each.
	Opened []SiteCount `json:"opened"`
}

type SiteCount struct {
	Host  string `json:"host"`
	Count int    `json:"count"`
}

// PlanTiming lays the choices out. The stops are only the ones that are a
// choice: nothing in it is none, and two that come to the same servers are one.
func PlanTiming(pool []Server, scope string, chosen, sites []string) TimePlan {
	owners := LoadOwners()
	p := TimePlan{OK: true, Total: len(pool), Sites: sites,
		Stops: []TimeStop{}, Companies: []Company{}, Chosen: []string{}, Opened: []SiteCount{}}
	at := map[string]int{}
	for _, s := range pool {
		o := owners[s.Addr]
		name := o.Label()
		if name == "" {
			p.Untraced++
			continue
		}
		i, ok := at[name]
		if !ok {
			i = len(p.Companies)
			at[name] = i
			p.Companies = append(p.Companies, Company{Name: name, Owner: o.Name, ASN: o.ASN})
		}
		p.Companies[i].Count++
	}
	sort.SliceStable(p.Companies, func(i, j int) bool {
		a, b := p.Companies[i], p.Companies[j]
		return a.Count > b.Count || a.Count == b.Count && a.Name < b.Name
	})
	// A company chosen last week whose addresses are all gone would narrow the
	// run to nothing without a word.
	for _, c := range chosen {
		if _, ok := at[c]; ok {
			p.Chosen = append(p.Chosen, c)
		}
	}
	p.Pool = len(PickTimed(pool, owners, TimeAll, p.Chosen))
	for _, s := range timeScopes {
		picked := PickTimed(pool, owners, s, p.Chosen)
		if len(picked) == 0 {
			continue
		}
		stop := TimeStop{s, len(picked), timeMinutes(picked, len(sites))}
		twin := slices.IndexFunc(p.Stops, func(t TimeStop) bool { return t.Count == stop.Count })
		if twin < 0 {
			p.Stops = append(p.Stops, stop)
		} else if p.Stops[twin].Scope != scope {
			p.Stops[twin] = stop
		}
	}
	// By the time each takes, which is what the ruler is about: with two
	// accounts, more servers can be done sooner than fewer of one of them.
	sort.SliceStable(p.Stops, func(i, j int) bool {
		a, b := p.Stops[i], p.Stops[j]
		return a.Minutes < b.Minutes || a.Minutes == b.Minutes && a.Count < b.Count
	})
	// Of those that take the same time only the most servers: fewer in the
	// same minutes is no choice, and two labels that say the same look wrong.
	every := p.Stops
	p.Stops = []TimeStop{}
	for i, s := range every {
		if i == len(every)-1 || saidMinutes(s.Minutes) != saidMinutes(every[i+1].Minutes) {
			p.Stops = append(p.Stops, s)
		}
	}
	// The way it was left on, or one of each location, or what there is; and
	// for one that went just now, the one that takes as long.
	for _, want := range []string{scope, TimeLocation} {
		i := slices.IndexFunc(every, func(t TimeStop) bool { return t.Scope == want })
		if i < 0 {
			continue
		}
		for _, t := range p.Stops {
			if saidMinutes(t.Minutes) == saidMinutes(every[i].Minutes) {
				p.Scope = t.Scope
			}
		}
		break
	}
	if p.Scope == "" && len(p.Stops) > 0 {
		p.Scope = p.Stops[0].Scope
	}
	here := map[string]bool{}
	for _, s := range pool {
		here[s.File] = true
	}
	for host, files := range LoadSites() {
		n := 0
		for _, f := range files {
			if here[f] {
				n++
			}
		}
		if n > 0 {
			p.Opened = append(p.Opened, SiteCount{host, n})
		}
	}
	sort.Slice(p.Opened, func(i, j int) bool { return p.Opened[i].Host < p.Opened[j].Host })
	return p
}

// -- the sites -----------------------------------------------------------------

var siteName = regexp.MustCompile(`^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]*[a-z0-9]$`)

// SplitSites is what was typed as hostnames, and the pieces that are none.
// sweep.py's split_sites.
func SplitSites(text string) (kept, dropped []string) {
	for _, piece := range strings.FieldsFunc(text, func(r rune) bool {
		return r == ',' || r == ';' || r == ' ' || r == '\n' || r == '\t' || r == '\r'
	}) {
		host := strings.ToLower(piece)
		if _, after, ok := strings.Cut(host, "://"); ok {
			host = after
		}
		if i := strings.IndexAny(host, "/?#"); i >= 0 {
			host = host[:i]
		}
		if i := strings.LastIndexByte(host, '@'); i >= 0 {
			host = host[i+1:]
		}
		host, _, _ = strings.Cut(host, ":")
		host = strings.Trim(host, ".")
		if !siteName.MatchString(host) {
			dropped = append(dropped, piece)
		} else if !slices.Contains(kept, host) {
			kept = append(kept, host)
		}
	}
	return kept, dropped
}

func sitesPath() string { return filepath.Join(StateDir(), "sites.json") }

var sitesMu sync.Mutex

// LoadSites is which servers opened each site, by the site's name.
func LoadSites() map[string][]string {
	out := map[string][]string{}
	if b, err := os.ReadFile(sitesPath()); err == nil && json.Unmarshal(b, &out) != nil {
		return map[string][]string{}
	}
	return out
}

// keepSites writes down what a run found: in, or out when it no longer opens.
func keepSites(found map[string]map[string]bool) {
	if len(found) == 0 {
		return
	}
	sitesMu.Lock()
	defer sitesMu.Unlock()
	all := LoadSites()
	for host, files := range found {
		kept := slices.DeleteFunc(slices.Clone(all[host]), func(f string) bool { _, asked := files[f]; return asked })
		for f, yes := range files {
			if yes {
				kept = append(kept, f)
			}
		}
		if sort.Strings(kept); len(kept) == 0 {
			delete(all, host)
		} else {
			all[host] = kept
		}
	}
	_ = writeJSON(sitesPath(), all)
}

// The same words the desktop judges a page by (core/ovpn-proxy.py verdict_of).
var challenged = regexp.MustCompile(`Just a moment|Attention Required|Checking your browser|` +
	`cf-challenge|__cf_chl|Error 10(?:20|15|09)`)

const siteAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
	"(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

// siteClient asks a site through an exit. By our own roots as well as the
// phone's: an old one lacks what many sites chain to now, and every server
// would be said not to open them.
func siteClient(w Way, timeout time.Duration) *http.Client {
	c := through(w, timeout)
	c.Transport.(*http.Transport).TLSClientConfig = &tls.Config{RootCAs: exitRoots()}
	return c
}

var siteOpens = func(s Server, l Login, host string, timeout time.Duration) bool {
	e := NewExit(s.Addr, s.Name, l.User, l.Password)
	e.Port = s.ProxyPort()
	e.Via = reachVia()
	return opensBy(siteClient(e, timeout), host)
}

// opensBy is whether a site gives that client its own page: not a refusal, and
// not a page asking whether you are a person.
func opensBy(client *http.Client, host string) bool {
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	req, err := http.NewRequest(http.MethodGet, "https://"+host+"/", nil)
	if err != nil {
		return false
	}
	req.Header.Set("User-Agent", siteAgent)
	req.Header.Set("Accept", "text/html,application/xhtml+xml,*/*")
	resp, err := client.Do(req)
	if err != nil {
		return false
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 64<<10))
	return resp.StatusCode >= 200 && resp.StatusCode < 400 &&
		resp.Header.Get("cf-mitigated") != "challenge" && !challenged.Match(body)
}

// -- a run ---------------------------------------------------------------------

// SiteSaid is one named site, asked for from one server.
type SiteSaid struct {
	Host   string `json:"host"`
	Served bool   `json:"served"`
}

// timedServer is what a run says of each server.
type timedServer struct {
	Done    int     `json:"done"`
	Total   int     `json:"total"`
	File    string  `json:"file"`
	Country string  `json:"country"`
	Place   string  `json:"place"`
	Up      bool    `json:"up"`
	Seconds float64 `json:"seconds"`
	Why     string  `json:"why,omitempty"`
	// Whether anything was at the address at all.
	Answered bool       `json:"answered"`
	Sites    []SiteSaid `json:"sites,omitempty"`
}

// TimedRun is how one ended.
type TimedRun struct {
	OK        bool   `json:"ok"`
	Tested    int    `json:"tested"`
	Total     int    `json:"total"`
	Up        int    `json:"up"`
	Cancelled bool   `json:"cancelled"`
	Error     string `json:"error,omitempty"`
}

// ErrTurnedAway is every sign-in of a run refused.
var ErrTurnedAway = errors.New("the account was turned away by every server asked, so the rest were left alone")

// TimeServers times those servers and writes down what each one said, where
// the country list reads it. login is asked again for each: two providers'
// last minutes. place is the name a server's city goes by. Blocking.
func TimeServers(
	pool []Server, sites []string, login func(Server) (Login, bool), place func(Server) string,
	p ReachProgress, stop <-chan struct{},
) (run TimedRun, err error) {
	if len(pool) == 0 {
		return run, ErrNoServers
	}
	if !reachRunning.CompareAndSwap(false, true) {
		return run, ErrReachBusy
	}
	defer reachRunning.Store(false)

	stopped := func() bool {
		select {
		case <-stop:
			return true
		default:
			return false
		}
	}
	reach := LoadReach()
	var mu sync.Mutex
	refused, left := map[string]int{}, map[string]bool{}
	opened := map[string]map[string]bool{}
	run.Total = len(pool)

	one := func(s Server) (said timedServer, rec ReachRec, ok bool) {
		mu.Lock()
		skip := left[s.Provider]
		mu.Unlock()
		if skip || stopped() {
			return said, rec, false
		}
		said = timedServer{File: s.File, Country: s.Country, Place: place(s)}
		no, yes := false, true
		began := time.Now()
		if err := ping1(s, timePing); err != nil {
			if stopped() {
				return said, rec, false
			}
			said.Why = why(err)
			return said, ReachRec{OK: &no, Why: said.Why, At: time.Now().Unix()}, true
		}
		ms := int(time.Since(began).Milliseconds())
		said.Answered = true
		rec = ReachRec{OK: &no, Ms: &ms, IP: s.Addr, Check: CheckLogin}
		l, have := login(s)
		if !have || !takeSignIn(s.Provider, stop) {
			return said, rec, false
		}
		took, err := askOne(s, l, timeLogin)
		if err != nil {
			if stopped() {
				return said, rec, false // stopped, not refused
			}
			rec.Why, rec.At = why(err), time.Now().Unix()
			said.Why = rec.Why
			// Counted here and not where the answers are written down: that
			// can be behind.
			if strings.Contains(rec.Why, REFUSED) {
				mu.Lock()
				if refused[s.Provider]++; refused[s.Provider] == timeRefusals {
					left[s.Provider] = true
				}
				mu.Unlock()
			}
			return said, rec, true
		}
		mu.Lock()
		refused[s.Provider] = -1 << 30 // it does take the account
		mu.Unlock()
		seconds := took.Seconds()
		rec.OK, rec.Opened, rec.At = &yes, &seconds, time.Now().Unix()
		said.Up, said.Seconds = true, seconds
		for _, host := range sites {
			if l, have = login(s); !have || !takeSignIn(s.Provider, stop) {
				break
			}
			served := siteOpens(s, l, host, timeSite)
			if stopped() {
				break
			}
			said.Sites = append(said.Sites, SiteSaid{host, served})
		}
		return said, rec, true
	}

	next := make(chan Server)
	go func() {
		defer close(next)
		for _, s := range pool {
			select {
			case next <- s:
			case <-stop:
				return
			}
		}
	}()
	var wg sync.WaitGroup
	for range timeAtOnce {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for s := range next {
				said, rec, ok := one(s)
				if !ok {
					continue
				}
				// Told under the lock: they arrive in the order of their count.
				mu.Lock()
				reach[s.File] = rec
				for _, site := range said.Sites {
					if opened[site.Host] == nil {
						opened[site.Host] = map[string]bool{}
					}
					opened[site.Host][s.File] = site.Served
				}
				run.Tested++
				if said.Up {
					run.Up++
				}
				said.Done, said.Total = run.Tested, run.Total
				if run.Tested%timeSaveEvery == 0 {
					_ = SaveReach(reach)
				}
				if p != nil {
					if b, err := json.Marshal(said); err == nil {
						p.OnReach(string(b))
					}
				}
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	run.OK, run.Cancelled = true, stopped()
	keepSites(opened)
	if err = SaveReach(reach); err != nil {
		return run, err
	}
	if run.Up == 0 && len(left) > 0 && !run.Cancelled {
		return run, ErrTurnedAway
	}
	return run, nil
}
