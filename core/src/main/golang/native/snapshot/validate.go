package snapshot

import (
	"io"

	"github.com/metacubex/mihomo/component/ca"
	"github.com/metacubex/mihomo/component/geodata"
	"github.com/metacubex/mihomo/config"

	// config.ParseRawConfig declares temporaryUpdateGeneral via go:linkname;
	// the actual implementation lives in mihomo/hub/executor. Importing it
	// blank pulls the symbol into the link graph so go test (and any other
	// consumer of this package) resolves the relocation. The production
	// libclash.so build already pulls hub/executor transitively via
	// cfa/native/config -> mihomo/hub; we make it explicit here so the
	// isolated snapshot package stays self-sufficient.
	_ "github.com/metacubex/mihomo/hub/executor"
)

// ValidateBytes runs the engine's full UnmarshalRawConfig + ParseRawConfig
// pipeline on in-memory YAML and returns the engine's verbatim error message,
// or an empty string on success.
//
// This is the same parse mihomo performs at load time minus the ClashFest-
// specific processors (patchDns/patchTun/...) which mutate paths and DNS for
// the running tunnel. For "is this YAML valid?" — which is what the WRITE
// path needs before committing to disk — this is enough: rule grammar,
// proxy/group reference resolution, provider definition shape, and regex
// compilation all happen inside ParseRawConfig.
//
// Lives in the snapshot package on purpose: it stays isolated from
// cfa/native/app and its Linux-only platform helpers, so `go test` runs on
// any developer workstation.
func ValidateBytes(data []byte) string {
	rawCfg, err := config.UnmarshalRawConfig(data)
	if err != nil {
		return err.Error()
	}
	cfg, err := parseReadOnly(rawCfg)
	if err != nil {
		return err.Error()
	}
	closeProviders(cfg)
	return ""
}

// parseReadOnly is config.ParseRawConfig for a parse that is not applied:
// without store-fake-ip / store-selected. With them the engine opens its
// cache file (cachefile.Cache: an exclusive bbolt lock, kept for the life of
// the process) while building the fake-ip pool, and a UI process that does
// so first leaves the core in the service process without fake-ip mappings.
// Neither flag changes whether a config is valid or what its groups are.
func parseReadOnly(rawCfg *config.RawConfig) (*config.Config, error) {
	rawCfg.Profile.StoreFakeIP = false
	rawCfg.Profile.StoreSelected = false
	return ParseUnapplied(rawCfg)
}

// ParseUnapplied is config.ParseRawConfig for a config that is only looked at.
// A config with tls.ca-roots or tls.ca-denylist installs its root pool while it
// is parsed (core patch 0047), and the config that is running needs its own
// back. The same goes for the list of geodata databases in use (0066).
func ParseUnapplied(rawCfg *config.RawConfig) (*config.Config, error) {
	running := ca.CurrentRoots()
	usage := geodata.SwapUsage(geodata.Usage{})
	cfg, err := config.ParseRawConfig(rawCfg)
	ca.SwapRoots(running)
	geodata.SwapUsage(usage)
	return cfg, err
}

// closeProviders mirrors cfa/native/config.destroyProviders but lives here to
// keep the snapshot package free of the app/platform dependency. Providers
// created during ParseRawConfig hold open files / sockets that must be
// released even on success — the engine itself only does this on apply.
func closeProviders(cfg *config.Config) {
	for _, p := range cfg.Providers {
		if c, ok := p.(io.Closer); ok {
			_ = c.Close()
		}
	}
	for _, p := range cfg.RuleProviders {
		if c, ok := p.(io.Closer); ok {
			_ = c.Close()
		}
	}
}
