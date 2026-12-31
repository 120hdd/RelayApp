package core

import (
	"context"
	"crypto/rand"
	"crypto/sha1"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// TunnelBear, signed in to the way its own browser extension is. This is
// app/tunnelbear.py, and that file says what was seen and when: change both
// together.
//
// Each exit is an HTTPS CONNECT proxy on port 8080, opened with one token sent
// as both the username and the password (BearUser). The port its API writes
// beside an exit is the tunnel's, not this one's.
//
// A sign-in gives an access token (a day) and a refresh token, which is
// replaced every time it is used. The access token buys a second one from the
// API that runs the servers, and that one is shown the servers, the account's
// allowance, and the token that opens an exit.
//
// Renewing is a call of its own (BearRefresh), because what it answers has to
// be kept before it is used. A call that finds the access token at its end
// says so with an error whose Expired is true, and is to be asked again with
// the session BearRefresh gave.

const (
	// BearProxyPort is where every TunnelBear exit takes the proxy.
	BearProxyPort = 8080

	bearSuffix = ".lazerpenguin.com"
	bearMark   = ".tb."

	bearWrongLogin = 10001
	// Taken off a token's life, so that one is not used in its last minutes.
	bearEarly = 600
	bearDay   = 24 * 3600

	// Exits kept for each place. TunnelBear names four at a time, and others
	// the next time it is asked.
	bearPerPlace = 4
	// Places asked at once: sixty questions for one server list.
	bearWorkers = 4

	// BearPassFor is how old the exits' token may get while it is in use
	// before it is asked for again. How long it lives is not known.
	BearPassFor = 6 * time.Hour
)

// bearHosts is where each API answers, the usual address first. The usual
// names are cut on filtered lines while the exits answer; the second ones are
// TunnelBear's own, on Amazon, which its extension goes to by itself.
var bearHosts = map[string][2]string{
	"sign in": {
		"https://prod-api-dashboard.tunnelbear.com/dashboard/web/v2/",
		"https://8tiodxhk8a.execute-api.us-east-1.amazonaws.com/prod/v2/"},
	// The code goes to another name than the password did.
	"code": {
		"https://api.tunnelbear.com/v2/",
		"https://8tiodxhk8a.execute-api.us-east-1.amazonaws.com/prod/v2/"},
	"servers": {
		"https://api.polargrizzly.com/",
		"https://w6wgmwa4bd.execute-api.us-east-1.amazonaws.com/prod/polarbear/"},
}

// bearAnswered is which of the two answered last, so that a line that cuts the
// first is not asked it again before every request.
var bearAnswered sync.Map

// bearLogin is the Basic value every TunnelBear exit sends now, read afresh
// for each CONNECT so that a tunnel already up takes a new one.
var bearLogin atomic.Pointer[string]

// SetTunnelbearLogin hands the core the current credential.
func SetTunnelbearLogin(token string) {
	if token == "" {
		bearLogin.Store(nil)
		return
	}
	v := base64.StdEncoding.EncodeToString([]byte(token + ":" + token))
	bearLogin.Store(&v)
}

// BearError is something between here and TunnelBear saying no. Status is the
// HTTP status, Code TunnelBear's own number when it gave one.
type BearError struct {
	Message string
	Status  int
	Code    int
	// Expired is the session wanting BearRefresh, and the question again.
	Expired bool
	// Over is the sign-in being no more: only signing in again helps.
	Over bool
}

func (e *BearError) Error() string { return e.Message }

func bearStatus(err error) int {
	var be *BearError
	if errors.As(err, &be) {
		return be.Status
	}
	return 0
}

// BearSession is what a sign-in is kept as.
type BearSession struct {
	UID       string   `json:"uid"` // no secret
	Device    string   `json:"device"`
	Email     string   `json:"email"`
	Access    string   `json:"access"`
	AccessExp int64    `json:"access_exp"`
	Refresh   string   `json:"refresh"`
	Bearer    string   `json:"bearer"`
	BearerExp int64    `json:"bearer_exp"`
	Plan      BearPlan `json:"plan"`
}

// BearPlan is what an account is allowed and has used, in bytes.
type BearPlan struct {
	Paid  bool  `json:"paid"`
	Level int   `json:"level"`
	Max   int64 `json:"max"`
	Used  int64 `json:"used"`
	At    int64 `json:"at"` // 0: not known
}

// -- talking to TunnelBear ---------------------------------------------------

// bearFetch is fetchAny, as a variable so a test can be TunnelBear.
var bearFetch = fetchAny

// bearOwn is whether an answer that is not JSON is TunnelBear's: the second
// token comes in a header, and a refusal may come with no words.
func bearOwn(status int, answered http.Header, body []byte) bool {
	return len(body) == 0 && status >= 400 || bearHeader(answered) != ""
}

// bearHeader is the token out of an answer's headers. Amazon renames the
// header on its way through.
func bearHeader(h http.Header) string {
	v := h.Get("Authorization")
	if v == "" {
		v = h.Get("X-Amzn-Remapped-Authorization")
	}
	v = strings.TrimSpace(v)
	if len(v) > 7 && strings.EqualFold(v[:7], "bearer ") {
		v = strings.TrimSpace(v[7:])
	}
	return v
}

// bearCall is one request, answered into got or refused as a *BearError.
func bearCall(ctx context.Context, which, method, path string, body any, bearer string,
	timeout time.Duration, got any) (http.Header, error) {

	head := map[string]string{"Accept": "application/json", "User-Agent": "Relay"}
	if bearer != "" {
		head["Authorization"] = "Bearer " + bearer
	}
	var payload []byte
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return nil, err
		}
		payload = b
		head["Content-Type"] = "application/json"
	}
	hosts := bearHosts[which]
	if last, ok := bearAnswered.Load(which); ok && last == hosts[1] {
		hosts[0], hosts[1] = hosts[1], hosts[0]
	}
	var ask []address
	for _, h := range hosts {
		name, _, _ := strings.Cut(strings.TrimPrefix(h, "https://"), "/")
		ask = append(ask, address{name, h + path})
	}
	at, status, answered, raw, err := bearFetch(ctx, ask, method, head, payload, timeout, bearOwn)
	if err != nil {
		said := "Could not reach TunnelBear - " + err.Error()
		if LiveWay() == nil {
			said += ". Connect Relay first, through any provider, then try again: the request will go through it."
		}
		return nil, &BearError{Message: said}
	}
	bearAnswered.Store(which, hosts[at])
	if status < 400 {
		if got != nil {
			if err := json.Unmarshal(raw, got); err != nil {
				return nil, &BearError{Message: "TunnelBear's answer was not in a shape this app knows.", Status: status}
			}
		}
		return answered, nil
	}
	var no struct {
		Message string `json:"error_message"`
		Code    any    `json:"error_code"`
	}
	_ = json.Unmarshal(raw, &no)
	e := &BearError{Message: no.Message, Status: status, Code: int(bearNumber(no.Code))}
	if e.Message == "" {
		e.Message = fmt.Sprintf("TunnelBear answered %d.", status)
	}
	return nil, e
}

// bearNumber is a count that may have come as a number, as text or not at all.
func bearNumber(v any) int64 {
	switch v := v.(type) {
	case float64:
		return max(0, int64(v))
	case string:
		n, _ := strconv.ParseInt(v, 10, 64)
		return max(0, n)
	}
	return 0
}

// -- signing in --------------------------------------------------------------

// bearTokens is what a sign-in or a renewal answers.
type bearTokens struct {
	Access     string `json:"access_token"`
	Refresh    string `json:"refresh_token"`
	Expires    any    `json:"expires_in"`
	MFA        string `json:"mfa_type"`
	LoginToken string `json:"login_token"`
}

func (t bearTokens) into(s BearSession) (BearSession, error) {
	if t.Access == "" || t.Refresh == "" {
		return s, &BearError{Message: "TunnelBear handed over no session."}
	}
	life := bearNumber(t.Expires)
	if life == 0 {
		life = bearDay
	}
	s.Access, s.Refresh, s.AccessExp = t.Access, t.Refresh, time.Now().Unix()+life
	s.Bearer, s.BearerExp = "", 0
	return s, nil
}

// BearLogin is one sign-in, from a password to a session. Submit and Code
// answer with what is wanted next: "code" (then Code) or "done" (then Finish).
// One request each, never repeated by itself: TunnelBear counts the wrong
// ones.
type BearLogin struct {
	username, password string
	waiting            string
	s                  BearSession
}

// NewBearLogin starts one. Nothing is asked until Submit.
func NewBearLogin(username, password string) *BearLogin {
	username = strings.TrimSpace(username)
	// From the address: signed in to again, it is the same account.
	uid := sha1.Sum([]byte(strings.ToLower(username)))
	return &BearLogin{username: username, password: password,
		s: BearSession{UID: hex.EncodeToString(uid[:])[:16], Device: bearDevice(), Email: username}}
}

// bearDevice is a name for this sign-in, made up for it: a UUID.
func bearDevice() string {
	var b [16]byte
	_, _ = rand.Read(b[:])
	b[6], b[8] = b[6]&0x0f|0x40, b[8]&0x3f|0x80
	h := hex.EncodeToString(b[:])
	return h[:8] + "-" + h[8:12] + "-" + h[12:16] + "-" + h[16:20] + "-" + h[20:]
}

func (l *BearLogin) Submit(ctx context.Context, timeout time.Duration) (string, error) {
	password := l.password
	l.password = ""
	var got bearTokens
	_, err := bearCall(ctx, "sign in", "POST", "token", map[string]string{"username": l.username,
		"password": password, "grant_type": "password", "device": l.s.Device}, "", timeout, &got)
	if err != nil {
		var be *BearError
		if errors.As(err, &be) {
			switch {
			case be.Status == http.StatusTooManyRequests:
				be.Message = "TunnelBear says there were too many tries. Wait a while before the next one."
			// One answer for both, so it cannot be said which.
			case be.Code == bearWrongLogin || be.Status == http.StatusUnauthorized:
				be.Message = "TunnelBear did not accept that email and password."
			}
		}
		return "", err
	}
	if got.MFA != "" {
		l.waiting = got.LoginToken
		return "code", nil
	}
	l.s, err = got.into(l.s)
	return "done", err
}

func (l *BearLogin) Code(ctx context.Context, digits string, timeout time.Duration) (string, error) {
	var got bearTokens
	_, err := bearCall(ctx, "code", "POST", "mfa", map[string]string{"mfa_token": digits,
		"grant_type": "mfa_login", "device": l.s.Device, "username": l.username,
		"login_token": l.waiting}, "", timeout, &got)
	if err != nil {
		var be *BearError
		if errors.As(err, &be) && slices.Contains([]int{400, 401, 403}, be.Status) {
			be.Message = "That code was not accepted. Type the one showing now."
		}
		return "", err
	}
	l.s, err = got.into(l.s)
	return "done", err
}

// Finish is the session, with what the account is allowed in it, and the
// token its exits take.
func (l *BearLogin) Finish(ctx context.Context, timeout time.Duration) (BearSession, string, error) {
	if l.s.Refresh == "" {
		return l.s, "", &BearError{Message: "That sign-in was not finished. Start again."}
	}
	return BearUser(ctx, l.s, timeout)
}

// -- the credential ----------------------------------------------------------

// BearRefresh is the session with new tokens. The one given is worth nothing
// once this has answered.
func BearRefresh(ctx context.Context, s BearSession, timeout time.Duration) (BearSession, error) {
	var got bearTokens
	_, err := bearCall(ctx, "sign in", "POST", "token", map[string]string{"refresh_token": s.Refresh,
		"grant_type": "refresh_token", "device": s.Device}, "", timeout, &got)
	if err != nil {
		var be *BearError
		if errors.As(err, &be) && slices.Contains([]int{400, 401, 403}, be.Status) {
			be.Over = true
			be.Message = "TunnelBear has ended this sign-in. Sign in to TunnelBear again in Settings."
		}
		return s, err
	}
	return got.into(s)
}

var errBearExpired = &BearError{Message: "TunnelBear's sign-in needs renewing.", Expired: true}

// withBearer is the session with a token for the servers' API that is still
// good.
func (s BearSession) withBearer(ctx context.Context, timeout time.Duration) (BearSession, error) {
	now := time.Now().Unix()
	if s.Bearer != "" && s.BearerExp-now > bearEarly {
		return s, nil
	}
	if s.AccessExp-now < bearEarly {
		return s, errBearExpired
	}
	answered, err := bearCall(ctx, "servers", "POST", "auth",
		map[string]string{"partner": "tunnelbear", "token": s.Access}, "", timeout, nil)
	if st := bearStatus(err); st == http.StatusUnauthorized || st == http.StatusForbidden {
		return s, errBearExpired
	}
	if err != nil {
		return s, err
	}
	if s.Bearer = bearHeader(answered); s.Bearer == "" {
		return s, &BearError{Message: "TunnelBear sent nothing to ask its servers with."}
	}
	s.BearerExp = now + bearDay
	return s, nil
}

// bearSigned is one question to the servers' API, and once more with a new
// second token when it no longer takes this one.
func bearSigned(ctx context.Context, path string, s BearSession, timeout time.Duration, got any) (BearSession, error) {
	s, err := s.withBearer(ctx, timeout)
	if err != nil {
		return s, err
	}
	_, err = bearCall(ctx, "servers", "GET", path, nil, s.Bearer, timeout, got)
	if bearStatus(err) != http.StatusUnauthorized {
		return s, err
	}
	s.Bearer = ""
	if s, err = s.withBearer(ctx, timeout); err != nil {
		return s, err
	}
	_, err = bearCall(ctx, "servers", "GET", path, nil, s.Bearer, timeout, got)
	return s, err
}

// BearUser is the session with what the account is allowed and has used in it,
// and the token its exits take.
func BearUser(ctx context.Context, s BearSession, timeout time.Duration) (BearSession, string, error) {
	var user struct {
		Token     string `json:"vpn_token"`
		Unlimited bool   `json:"is_data_unlimited"`
		Limit     any    `json:"data_limit_bytes"`
		Tier      any    `json:"tier"`
	}
	s, err := bearSigned(ctx, "user", s, timeout, &user)
	if err != nil {
		return s, "", err
	}
	was := s.Plan.Used
	s.Plan = BearPlan{Paid: user.Unlimited, Level: int(bearNumber(user.Tier)),
		Max: bearNumber(user.Limit), At: time.Now().Unix()}
	if !s.Plan.Paid {
		var data struct {
			Devices []struct {
				Up   any `json:"up_bytes_used"`
				Down any `json:"down_bytes_used"`
			} `json:"devices"`
		}
		// Only a number to show.
		if with, err := bearSigned(ctx, "data", s, timeout, &data); err != nil {
			s.Plan.Used = was
		} else {
			s = with
			for _, d := range data.Devices {
				s.Plan.Used += bearNumber(d.Up) + bearNumber(d.Down)
			}
		}
	}
	if user.Token == "" || strings.ContainsAny(user.Token, " \t\r\n:") {
		return s, "", &BearError{Message: "TunnelBear sent no credential for its servers."}
	}
	return s, user.Token, nil
}

// Said is "Free · 0.3 of 2 GB used", "Unlimited", or "" when it is not known.
func (p BearPlan) Said() string {
	switch {
	case p.At == 0:
		return ""
	case p.Paid:
		return "Unlimited"
	case p.Max == 0:
		return "Free"
	}
	return "Free · " + gbOf(p.Used) + " of " + gbOf(p.Max) + " GB used"
}

// Limit is a sentence when the account's free data is gone, else "".
func (p BearPlan) Limit() string {
	if p.At == 0 || p.Paid || p.Max == 0 || p.Used < p.Max {
		return ""
	}
	return "This TunnelBear account has used up its free data - " + gbOf(p.Used) + " of " + gbOf(p.Max) +
		" GB. Use another account, or wait until TunnelBear gives it more."
}

// -- the fleet ---------------------------------------------------------------

// BearPlace is one town, or a country with none, and the exits TunnelBear
// named there. Asked is false when it could not be asked.
type BearPlace struct {
	Country, City, Code string
	Exits               [][2]string // name, address
	Asked               bool
	path                string
}

var (
	bearHost = regexp.MustCompile(`^[a-z0-9.-]+$`)
	bearID   = regexp.MustCompile(`^[\w-]+$`)
)

// bearPlaces is where this account's exits are.
//
// Which countries are open, and which towns in them, is TunnelBear's to say: a
// place above the account's tier is answered 401. Three towns in the US are of
// the lowest tier, so a free account has those.
func bearPlaces(ctx context.Context, s BearSession, timeout time.Duration) ([]BearPlace, BearSession, error) {
	var countries []struct {
		ISO     string `json:"iso"`
		Name    string `json:"name"`
		Enabled *bool  `json:"enabled"`
		Paid    bool   `json:"paidOnly"`
		Down    bool   `json:"down"`
	}
	s, err := bearSigned(ctx, "countries", s, timeout, &countries)
	if err != nil {
		return nil, s, err
	}
	level := max(s.Plan.Level, 1)
	if s.Plan.Paid {
		level = max(level, 2)
	}
	names, whole := map[string]string{}, map[string]string{}
	for _, c := range countries {
		iso := strings.ToLower(c.ISO)
		if !twoLetters.MatchString(iso) || c.Enabled != nil && !*c.Enabled || c.Down || c.Paid && !s.Plan.Paid {
			continue
		}
		names[iso], whole[iso] = c.Name, "vpns/countries/"+c.ISO
		if c.Name == "" {
			names[iso] = c.ISO
		}
	}
	var regions []struct {
		ID   any    `json:"id"`
		ISO  string `json:"country_iso"`
		Town string `json:"region_name"`
		Tier any    `json:"tier"`
	}
	if s, err = bearSigned(ctx, "regions/all", s, timeout, &regions); err != nil {
		return nil, s, err
	}
	sort.SliceStable(regions, func(i, j int) bool { return bearNumber(regions[i].Tier) < bearNumber(regions[j].Tier) })
	out := map[[2]string]string{}
	towns := map[string]bool{}
	for _, r := range regions {
		iso, id := strings.ToLower(r.ISO), ""
		switch v := r.ID.(type) {
		case string:
			id = v
		case float64:
			id = strconv.FormatInt(int64(v), 10)
		}
		if names[iso] == "" || r.Town == "" || bearNumber(r.Tier) > int64(level) || !bearID.MatchString(id) {
			continue
		}
		// New York is there twice, once for each tier: the higher one.
		out[[2]string{iso, r.Town}] = "vpns/regions/" + id
		towns[iso] = true
	}
	// One with no region of its own is asked for whole.
	for iso, name := range names {
		if !towns[iso] {
			out[[2]string{iso, name}] = whole[iso]
		}
	}
	if len(out) == 0 {
		return nil, s, &BearError{Message: "TunnelBear listed no country this account can use."}
	}
	var places []BearPlace
	for at, path := range out {
		country := Canon(at[0])
		if country == "uk" {
			country = "gb"
		}
		places = append(places, BearPlace{Country: country, City: at[1], path: path})
	}
	sort.Slice(places, func(i, j int) bool {
		return places[i].Country+" "+places[i].City < places[j].Country+" "+places[j].City
	})
	return places, s, nil
}

// bearExits is the usable exits out of one place's answer.
func bearExits(raw json.RawMessage) [][2]string {
	var got struct {
		VPNs []struct {
			URL  string `json:"url"`
			Host string `json:"host"`
		} `json:"vpns"`
	}
	_ = json.Unmarshal(raw, &got)
	var out [][2]string
	for _, v := range got.VPNs {
		one := [2]string{strings.ToLower(v.URL), v.Host}
		if strings.HasSuffix(one[0], bearSuffix) && bearHost.MatchString(one[0]) &&
			nordIPv4.MatchString(one[1]) && !slices.Contains(out, one) {
			out = append(out, one)
		}
	}
	return out
}

// BearServers is every place this account has, with the exits TunnelBear names
// there now.
func BearServers(ctx context.Context, s BearSession, timeout time.Duration) ([]BearPlace, BearSession, error) {
	places, s, err := bearPlaces(ctx, s, timeout)
	if err != nil {
		return nil, s, err
	}
	var wg sync.WaitGroup
	var mu sync.Mutex
	var trouble error
	gate := make(chan struct{}, bearWorkers)
	for i := range places {
		wg.Add(1)
		gate <- struct{}{}
		go func(p *BearPlace) {
			defer wg.Done()
			defer func() { <-gate }()
			// One that fails is one place, not the list.
			for range 2 {
				var raw json.RawMessage
				_, err := bearCall(ctx, "servers", "GET", p.path, nil, s.Bearer, timeout, &raw)
				st := bearStatus(err)
				if err == nil || st == http.StatusUnauthorized || st == http.StatusForbidden {
					p.Asked, p.Exits = true, bearExits(raw) // refused: not this account's
					return
				}
				mu.Lock()
				trouble = err
				mu.Unlock()
			}
		}(&places[i])
	}
	wg.Wait()
	any := false
	pairs := make([][2]string, 0, len(places))
	for _, p := range places {
		any = any || len(p.Exits) > 0
		pairs = append(pairs, [2]string{p.Country, p.City})
	}
	if !any {
		if trouble == nil {
			trouble = &BearError{Message: "TunnelBear listed no servers this account can use."}
		}
		return nil, s, trouble
	}
	codes := cityCodes(pairs)
	for i := range places {
		places[i].Code = codes[pairs[i]]
	}
	return places, s, nil
}

func (p BearPlace) head() string { return p.Country + "-" + p.Code + bearMark }

func bearConfigName(p BearPlace, exit [2]string) string {
	return p.head() + exit[0] + "_" + exit[1] + ".ovpn"
}

// bearConfigText is a pinned config in the shape ReadConfig reads.
func bearConfigText(exit [2]string) string {
	return fmt.Sprintf("# pinned from TunnelBear's server list on %s\n"+
		"#   %s -> %s\n"+
		"# TunnelBear exit - this app talks to the HTTPS proxy on the port below and never runs OpenVPN against it.\n"+
		"client\ndev tun\nproto tcp\nremote %s %d\n",
		time.Now().Format("2006-01-02 15:04"), exit[0], exit[1], exit[1], BearProxyPort)
}

// bearExitKey is which exit a config is, whatever has been put in front of its
// name. "" when it is not TunnelBear's.
func bearExitKey(name string) string {
	_, key, _ := strings.Cut(name, bearMark)
	return strings.TrimSuffix(key, ".ovpn")
}

// BearKnown is what is known of the exits already here. stay is the files that
// may not be swapped for others.
func BearKnown(stay []string) map[string]ProtonRank {
	return exitsKnown(LoadReach(), stay, lostExits(), time.Now(), bearExitKey)
}

// bearChoose is the files one place is to have. What must stay and what
// answered lately is kept, though TunnelBear named others this time; its new
// ones take the places left, and those that failed come last.
func bearChoose(listed, here []string, known map[string]ProtonRank) []string {
	rank := func(name string) ProtonRank {
		if r, ok := known[bearExitKey(name)]; ok {
			return r
		}
		return ProtonRank{Level: protonUnknown}
	}
	var good, rest []string
	must := 0
	for _, n := range here {
		if r := rank(n); r.Level < protonUnknown {
			good = append(good, n)
			if r.Level == protonStays {
				must++
			}
		}
	}
	sort.SliceStable(good, func(i, j int) bool {
		a, b := rank(good[i]), rank(good[j])
		return a.Level < b.Level || a.Level == b.Level && a.Ms < b.Ms
	})
	good = good[:min(len(good), max(must, bearPerPlace))]
	for _, n := range listed {
		if !slices.Contains(good, n) {
			rest = append(rest, n)
		}
	}
	sort.SliceStable(rest, func(i, j int) bool { return rank(rest[i]).Level < rank(rest[j]).Level })
	return append(good, rest[:min(len(rest), max(0, bearPerPlace-len(good)))]...)
}

// BearMetaPath is the sidecar the picker reads city names from.
func BearMetaPath() string { return filepath.Join(StateDir(), "tunnelbear-meta.json") }

// LoadBearMeta reads it.
func LoadBearMeta() map[string]WsNote {
	out := map[string]WsNote{}
	if b, err := os.ReadFile(BearMetaPath()); err == nil {
		_ = json.Unmarshal(b, &out)
	}
	return out
}

// BearWritten is what a fetch left in the folder.
type BearWritten struct {
	Folder    string `json:"folder"`
	Total     int    `json:"total"`
	Countries int    `json:"countries"`
	Written   int    `json:"written"`
	Removed   int    `json:"removed"`
	Kept      int    `json:"kept"`
	Unasked   int    `json:"unasked"`
}

// WriteBearConfigs makes the folder's TunnelBear exits bearPerPlace for each
// place, already pinned. Every `.tb.` file is this module's own, so one that
// is not among them is taken away; nothing else is touched.
func WriteBearConfigs(dest string, places []BearPlace, known map[string]ProtonRank) (BearWritten, error) {
	out := BearWritten{Folder: dest}
	if err := os.MkdirAll(dest, 0o755); err != nil {
		return out, err
	}
	entries, err := os.ReadDir(dest)
	if err != nil {
		return out, err
	}
	var files []string
	have := map[string]bool{}
	for _, e := range entries {
		if name := e.Name(); !e.IsDir() && strings.HasSuffix(name, ".ovpn") && strings.Contains(name, bearMark) {
			files = append(files, name)
			// A timed copy ("01.8s-de-ber.tb....") is the same exit.
			have[BaseName(name)] = true
		}
	}
	wanted, fresh := map[string]bool{}, map[string][2]string{}
	notes, countries := map[string]WsNote{}, map[string]bool{}
	for _, p := range places {
		var here, listed []string
		for name := range have {
			if strings.HasPrefix(name, p.head()) {
				here = append(here, name)
			}
		}
		sort.Strings(here)
		chosen := here
		if p.Asked {
			for _, e := range p.Exits {
				name := bearConfigName(p, e)
				listed = append(listed, name)
				fresh[name] = e
			}
			chosen = bearChoose(listed, here, known)
		} else {
			out.Unasked++
		}
		for _, name := range chosen {
			wanted[name] = true
			notes[ConfigStem(name)] = WsNote{City: p.City}
			countries[p.Country] = true
		}
	}
	for _, name := range files {
		if !wanted[BaseName(name)] && os.Remove(filepath.Join(dest, name)) == nil {
			out.Removed++
		}
	}
	out.Total, out.Countries = len(wanted), len(countries)
	for name := range wanted {
		if have[name] {
			continue
		}
		if err := os.WriteFile(filepath.Join(dest, name), []byte(bearConfigText(fresh[name])), 0o644); err != nil {
			return out, err // the phone is full; the rest would fail too
		}
		out.Written++
	}
	out.Kept = out.Total - out.Written
	_ = writeJSON(BearMetaPath(), notes)
	return out, nil
}
