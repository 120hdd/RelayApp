package relay

import (
	"encoding/json"
	"strconv"
	"strings"
	"time"

	"github.com/ERelay/ovpn-pin/mobile/core"
)

// The rules, flattened for the bridge: text where core takes slices and maps.
// See core/rules.go for what they mean.

// SplitIranApps is the Iran preset's package names, one per line, for the
// phone to look for among what is installed.
func SplitIranApps() string { return strings.Join(core.IranApps(), "\n") }

// TorrentApps is the torrent clients' package names, likewise.
func TorrentApps() string { return strings.Join(core.TorrentApps(), "\n") }

// AdsCount is how many names the list of ads and trackers holds. The first
// call reads the list, which takes a moment.
func AdsCount() int { return core.Ads().Len() }

// SplitIranCounts is "domains,ranges" in the Iran preset, for a help line.
func SplitIranCounts() string {
	d, r := core.IranCounts()
	return strconv.Itoa(d) + "," + strconv.Itoa(r)
}

// SplitIranDomains and SplitIranRanges are the Iran preset as it is written,
// one a line, for the page that adds to it and takes lines out.
func SplitIranDomains() string {
	d, _ := core.IranLists()
	return strings.Join(d, "\n")
}

func SplitIranRanges() string {
	_, r := core.IranLists()
	return strings.Join(r, "\n")
}

// SplitIranCheckJSON is what somebody typed on that page, sorted out:
// {"add":[..],"back":[..],"covered":[[entry,by]..],"bad":[..]}. off and own
// are the lines taken out of the preset and put into it, one a line.
func SplitIranCheckJSON(text, off, own string) (out string) {
	defer said(&out)
	b, _ := json.Marshal(core.IranCheck(text, strings.Split(off, "\n"), strings.Split(own, "\n")))
	return string(b)
}

// SplitNormalize is one entry in the form it will be kept in, or the reason
// it cannot be one - for the settings screen to say before it is saved.
func SplitNormalize(entry string) (string, error) { return core.NormalizeSplitEntry(entry) }

// Owner is the uid behind a connection, from the platform - the phone's
// ConnectivityManager.getConnectionOwnerUid. -1 when it will not say.
type Owner interface {
	Uid(protocol int, source, destination string) int
}

// SetOwner hands that lookup over. Package-level, like SetNamer.
func SetOwner(o Owner) {
	if o == nil {
		core.SetOwner(nil)
		return
	}
	core.SetOwner(o)
}

// SetRules decides what goes through the exit, what around it and what
// nowhere, for the next StartTunnel or StartServerTunnel - and for the one
// that is running, if there is one.
//
// rules is core.RulesSpec as JSON: rest, ads, iran, iranOff, iranAdd, sites,
// and uids for the apps that have to be told apart inside the tun. guarded is
// the uids whose UDP never goes around the exit: the browsers, while leak
// protection is on, or guardAll for every app. directDns is the line's own
// resolver, "" when the phone could not find it.
func (c *Client) SetRules(rules string, directDns string) error {
	spec, err := core.ReadRules(rules)
	if err != nil {
		return err
	}
	r, err := core.NewRules(spec, directDns)
	if err != nil {
		return err
	}
	c.mu.Lock()
	c.rules = r
	if c.tunnel != nil {
		c.tunnel.SetRules(r)
	}
	c.mu.Unlock()
	if spec.Ads {
		// Read now rather than by the first connection, and a newer one looked
		// for once there is a way out to look through.
		go func() {
			core.Ads()
			time.Sleep(20 * time.Second)
			core.RefreshAds()
		}()
	}
	return nil
}

// Blocks is how many times a rule has stopped something since the tunnel came
// up, 0 without one.
func (c *Client) Blocks() int {
	c.mu.Lock()
	t := c.tunnel
	c.mu.Unlock()
	if t == nil {
		return 0
	}
	return t.Blocks()
}
