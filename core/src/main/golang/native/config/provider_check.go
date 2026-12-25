package config

import (
	"io"
	"os"

	"github.com/metacubex/mihomo/adapter/provider"
	"github.com/metacubex/mihomo/component/resource"
	"github.com/metacubex/mihomo/rules"
	RP "github.com/metacubex/mihomo/rules/provider"
	"github.com/metacubex/mihomo/tunnel"
)

// checkProvider loads file with the engine as the content of a provider, so
// that a block page, an empty answer or another format does not replace the
// copy that works (core patch 0062 does the same for the engine's own updates).
func checkProvider(name, prefix string, mapping map[string]any, file string) error {
	buf, err := os.ReadFile(file)
	if err != nil {
		return err
	}
	if err := resource.CheckDownload(buf); err != nil {
		return err
	}

	local := make(map[string]any, len(mapping))
	for k, v := range mapping {
		switch k {
		case "url", "fallback-urls", "proxy", "header", "interval", "health-check", "payload", "path-in-bundle":
		default:
			local[k] = v
		}
	}
	local["type"], local["path"] = "file", file

	// Update, not Initial: that one would watch the file and open the cache.
	var p interface{ Update() error }
	if prefix == PROXIES {
		p, err = provider.ParseProxyProvider(name, local, tunnel.Tunnel)
	} else {
		RP.SetTunnel(tunnel.Tunnel)
		p, err = RP.ParseRuleProvider(name, local, rules.ParseRule, func(string) resource.BundleFile { return nil })
	}
	if err != nil {
		return err
	}
	if closer, ok := p.(io.Closer); ok {
		defer closer.Close()
	}
	return p.Update()
}
