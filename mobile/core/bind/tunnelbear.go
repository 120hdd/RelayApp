package relay

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"sync"

	"github.com/ERelay/ovpn-pin/mobile/core"
)

// TunnelBear sign-in, credential and fleet, for the phone. See
// core/tunnelbear.go for what each step is.
//
// A session crosses as one JSON text, which the app keeps sealed and gives
// back as it is. Every answer, a refusal too, carries `session` as it is now,
// to be kept. Its refresh token works once, so renewing is a call of its own
// (TunnelbearRefreshJSON), whose answer is kept before it is used. A call that
// says `expired` wants that, and asking again.

// TunnelbearLogin is one sign-in, held here between its steps.
type TunnelbearLogin struct {
	mu sync.Mutex
	l  *core.BearLogin
}

// NewTunnelbearLogin starts one. Nothing is asked until SubmitJSON.
func NewTunnelbearLogin(username, password string) *TunnelbearLogin {
	return &TunnelbearLogin{l: core.NewBearLogin(username, password)}
}

func bearNext(want string, err error) string {
	if err != nil {
		return bearRefusal(err, nil)
	}
	return encode(struct {
		OK   bool   `json:"ok"`
		Next string `json:"next"` // "code" or "done"
	}{true, want})
}

// SubmitJSON sends the password, once. Its `next` is what is wanted now:
// "code" (CodeJSON) or "done" (FinishJSON).
func (p *TunnelbearLogin) SubmitJSON(timeoutMs int) (out string) {
	defer said(&out)
	p.mu.Lock()
	defer p.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 2*ms(timeoutMs))
	defer cancel()
	return bearNext(p.l.Submit(ctx, ms(timeoutMs)))
}

// CodeJSON sends the two-step code.
func (p *TunnelbearLogin) CodeJSON(digits string, timeoutMs int) (out string) {
	defer said(&out)
	p.mu.Lock()
	defer p.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 2*ms(timeoutMs))
	defer cancel()
	return bearNext(p.l.Code(ctx, digits, ms(timeoutMs)))
}

// FinishJSON hands over the session, to be kept, the account's name, and the
// token its exits take.
func (p *TunnelbearLogin) FinishJSON(timeoutMs int) (out string) {
	defer said(&out)
	p.mu.Lock()
	defer p.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 3*ms(timeoutMs))
	defer cancel()
	s, token, err := p.l.Finish(ctx, ms(timeoutMs))
	if err != nil {
		return bearRefusal(err, nil)
	}
	return bearOut(s, token)
}

// bearPlan is kept on the account, in the shape Windscribe's is.
type bearPlan struct {
	Premium bool   `json:"premium"`
	Usage   string `json:"usage"`
	Limit   string `json:"limit"`
	Used    int64  `json:"used"`
	Max     int64  `json:"max"`
	At      int64  `json:"at"`
}

func bearPlanOf(s core.BearSession) bearPlan {
	return bearPlan{s.Plan.Paid, s.Plan.Said(), s.Plan.Limit(), s.Plan.Used, s.Plan.Max, s.Plan.At}
}

func bearText(s core.BearSession) string {
	b, _ := json.Marshal(s)
	return string(b)
}

func bearOut(s core.BearSession, token string) string {
	return encode(struct {
		OK      bool     `json:"ok"`
		Session string   `json:"session"`
		Name    string   `json:"name"`
		Token   string   `json:"token"`
		Plan    bearPlan `json:"plan"`
	}{true, bearText(s), s.Email, token, bearPlanOf(s)})
}

func bearSession(text string) (core.BearSession, error) {
	var s core.BearSession
	if err := json.Unmarshal([]byte(text), &s); err != nil || s.UID == "" || s.Refresh == "" {
		return s, errors.New("Sign in to TunnelBear again.")
	}
	return s, nil
}

// TunnelbearRefreshJSON renews a session's tokens. The one given is dead once
// this has answered.
func TunnelbearRefreshJSON(session string, timeoutMs int) (out string) {
	defer said(&out)
	s, err := bearSession(session)
	if err != nil {
		return bearRefusal(err, nil)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*ms(timeoutMs))
	defer cancel()
	s, err = core.BearRefresh(ctx, s, ms(timeoutMs))
	if err != nil {
		return bearRefusal(err, nil)
	}
	return bearOut(s, "")
}

// TunnelbearUserJSON asks for the exits' token and what the account is allowed
// and has used. SetTunnelbearLogin hands the token to the exits.
func TunnelbearUserJSON(session string, timeoutMs int) (out string) {
	defer said(&out)
	s, err := bearSession(session)
	if err != nil {
		return bearRefusal(err, nil)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*ms(timeoutMs))
	defer cancel()
	s, token, err := core.BearUser(ctx, s, ms(timeoutMs))
	if err != nil {
		return bearRefusal(err, &s)
	}
	return bearOut(s, token)
}

// SetTunnelbearLogin is the credential in use now, "" for none. Every
// TunnelBear exit, including the one a tunnel is already carrying through,
// sends it on its next CONNECT.
func SetTunnelbearLogin(token string) { core.SetTunnelbearLogin(token) }

// TunnelbearPassForSeconds is how old that credential may get while it is in
// use before it is asked for again.
func TunnelbearPassForSeconds() int { return int(core.BearPassFor.Seconds()) }

// TunnelbearServersJSON makes the pinned folder's TunnelBear exits what this
// account has now: the ones that answered lately stay and the others are
// changed for the ones TunnelBear names. stay is files that may not be, a line
// each: the one connected to, the one chosen and the starred.
//
// The account is asked about first, as TunnelbearUserJSON does: one paid for
// since the sign-in has more towns. The answer carries what that said.
func TunnelbearServersJSON(session string, timeoutMs int, stay string) (out string) {
	defer said(&out)
	s, err := bearSession(session)
	if err != nil {
		return bearRefusal(err, nil)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*ms(timeoutMs))
	defer cancel()
	s, token, err := core.BearUser(ctx, s, ms(timeoutMs))
	if err != nil {
		return bearRefusal(err, &s)
	}
	places, s, err := core.BearServers(ctx, s, ms(timeoutMs))
	if err != nil {
		return bearRefusal(err, &s)
	}
	did, err := core.WriteBearConfigs(core.PinnedDir(), places, core.BearKnown(strings.Split(stay, "\n")))
	if err != nil {
		return bearRefusal(err, &s)
	}
	return encode(struct {
		OK bool `json:"ok"`
		core.BearWritten
		Session string   `json:"session"`
		Token   string   `json:"token"`
		Plan    bearPlan `json:"plan"`
	}{true, did, bearText(s), token, bearPlanOf(s)})
}

func bearRefusal(err error, s *core.BearSession) string {
	session := ""
	if s != nil {
		session = bearText(*s)
	}
	var be *core.BearError
	if !errors.As(err, &be) {
		return refused(err.Error())
	}
	return encode(struct {
		OK      bool   `json:"ok"`
		Error   string `json:"error"`
		Status  int    `json:"status"`
		Expired bool   `json:"expired"` // renew it, and ask again
		Over    bool   `json:"over"`    // the sign-in is no more
		Session string `json:"session,omitempty"`
	}{false, be.Message, be.Status, be.Expired, be.Over, session})
}
