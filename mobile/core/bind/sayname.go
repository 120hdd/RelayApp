package relay

import "github.com/ERelay/ovpn-pin/mobile/core"

// LineChanged is the phone having moved to another network, or lost one: what
// the last one did with a Windscribe server's name no longer holds
// (core/sayname.go).
func LineChanged() { core.LineChanged() }

// WindscribeNamed is how Relay last reached a Windscribe server on the phone's
// own line: "sent" with the server's name in the handshake, "hidden" without
// it, "" when it has not yet. What the export screen starts on.
func WindscribeNamed() string {
	switch sent, known := core.LastNameSent(); {
	case !known:
		return ""
	case sent:
		return "sent"
	}
	return "hidden"
}
