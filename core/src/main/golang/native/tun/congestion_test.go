package tun

import (
	"slices"
	"testing"

	"github.com/metacubex/mipstack"
)

// The app offers these names (TunCongestionResolver.KNOWN); each must be one mipstack accepts,
// or picking it in Settings would silently fall back to the default.
func TestOfferedCongestionControlsExist(t *testing.T) {
	available := mipstack.AvailableCongestionControls()
	for _, name := range []string{"cubic", "reno", "bbr", "bbr3"} {
		if !slices.Contains(available, name) {
			t.Errorf("mipstack has no %q congestion control (has %v)", name, available)
		}
	}
}
