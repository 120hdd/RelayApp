package relay

import (
	"context"
	"encoding/json"
	"strings"
	"time"

	"github.com/ERelay/ovpn-pin/mobile/core"
)

// Settings, Servers: timing them (core/timing.go), across the bridge.

// timed is the servers there are to time: the ones the list offers that there
// is an account for.
func (c *Client) timed() (cat *core.Catalogue, pool []core.Server) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.cat == nil {
		return nil, nil
	}
	for _, s := range c.cat.Servers() {
		if _, ok := c.logins.For(s); ok {
			pool = append(pool, s)
		}
	}
	return c.cat, pool
}

// TimingPlan is core.TimePlan for those choices. chosen is one company a line,
// sites one site a line.
func (c *Client) TimingPlan(scope, chosen, sites string) (out string) {
	defer said(&out)
	_, pool := c.timed()
	b, err := json.Marshal(core.PlanTiming(pool, scope, lines(chosen), lines(sites)))
	if err != nil {
		return refused(err.Error())
	}
	return string(b)
}

// SplitSites is what was typed as {"kept":[…],"dropped":[…]}.
func SplitSites(text string) (out string) {
	defer said(&out)
	kept, dropped := core.SplitSites(text)
	b, err := json.Marshal(map[string][]string{"kept": append([]string{}, kept...),
		"dropped": append([]string{}, dropped...)})
	if err != nil {
		return refused(err.Error())
	}
	return string(b)
}

// SiteFiles is the servers that opened a site the last time they were asked,
// one a line.
func SiteFiles(host string) (out string) {
	defer func() {
		if recover() != nil {
			out = ""
		}
	}()
	return strings.Join(core.LoadSites()[host], "\n")
}

// LookUpOwners asks whose the addresses are that nobody has been asked about.
// Blocking: a hundred a request, one every five seconds.
func (c *Client) LookUpOwners() (out string) {
	defer said(&out)
	_, pool := c.timed()
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
	defer cancel()
	asked, err := core.LookUpOwners(ctx, pool)
	if err != nil && asked == 0 {
		return refused("The lookup did not answer: " + err.Error())
	}
	b, err := json.Marshal(map[string]any{"ok": true, "asked": asked})
	if err != nil {
		return refused(err.Error())
	}
	return string(b)
}

// TimeServers runs that choice. p hears one JSON object a server. Blocking,
// and stopped with CancelReach: there is one test at a time, of either kind.
func (c *Client) TimeServers(scope, chosen, sites string, p ReachProgress) (out string) {
	defer said(&out)
	cat, pool := c.timed()
	if len(pool) == 0 {
		return refused("no-servers")
	}
	pool = core.PickTimed(pool, core.LoadOwners(), scope, lines(chosen))

	stop, leave := takeReach()
	if stop == nil {
		return refused("busy")
	}
	defer leave()
	if why := wayOut(); why != "" {
		return refused(why)
	}
	var progress core.ReachProgress
	if p != nil {
		progress = reachSaid{p.OnReach}
	}
	login := func(s core.Server) (core.Login, bool) {
		c.mu.Lock()
		defer c.mu.Unlock()
		return c.logins.For(s)
	}
	run, err := core.TimeServers(pool, lines(sites), login, cat.PlaceOf, progress, stop)
	if err != nil {
		run.Error = err.Error()
	}
	b, err := json.Marshal(run)
	if err != nil {
		return refused(err.Error())
	}
	return string(b)
}
