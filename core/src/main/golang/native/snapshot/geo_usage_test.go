package snapshot

import (
	"context"
	"errors"
	"testing"

	"github.com/metacubex/mihomo/component/geodata"
	C "github.com/metacubex/mihomo/constant"
)

// Checking another profile must not add its databases to the updates of the
// running one, nor drop those the running one uses.
func TestValidationLeavesGeodataUsageAlone(t *testing.T) {
	home := C.Path.HomeDir()
	C.SetHomeDir(t.TempDir())
	asked := 0
	geodata.SetFetcher(func(context.Context, geodata.AssetType, string, func([]byte) error) error {
		asked++
		return errors.New("offline")
	})
	running := geodata.Usage{GeoIP: true}
	before := geodata.SwapUsage(running)
	t.Cleanup(func() {
		C.SetHomeDir(home)
		geodata.SetFetcher(nil)
		geodata.SwapUsage(before)
	})

	if msg := ValidateBytes([]byte("rules: [\"GEOSITE,cn,DIRECT\", \"MATCH,DIRECT\"]")); msg == "" || asked == 0 {
		t.Fatalf("the rule did not ask for its database: %q, %d", msg, asked)
	}
	if got := geodata.SwapUsage(running); got != running {
		t.Fatalf("usage is %+v", got)
	}
}
