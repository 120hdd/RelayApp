package relay

import "github.com/ERelay/ovpn-pin/mobile/core"

// LastFailures is what each exit said in the last race, one a line; empty
// when it asked nobody. For the phone's log of failed connects.
func LastFailures() string { return core.LastFailures() }
