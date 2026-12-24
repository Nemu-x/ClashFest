package config

import (
	"os"
	"path/filepath"
	"testing"

	C "github.com/metacubex/mihomo/constant"
)

func TestCheckProvider(t *testing.T) {
	C.SetHomeDir(t.TempDir())
	for _, c := range []struct {
		name, prefix, content string
		mapping               map[string]any
		ok                    bool
	}{
		{"rules", RULES, "payload:\n  - example.com\n", map[string]any{"behavior": "domain"}, true},
		{"page as rules", RULES, "<html>\n<body>\n</body></html>\n", map[string]any{"behavior": "domain", "format": "text"}, false},
		{"json as rules", RULES, "{\"code\": 403}", map[string]any{"behavior": "domain", "format": "text"}, false},
		{"empty rules", RULES, "", map[string]any{"behavior": "domain", "format": "text"}, false},
		{"yaml as mrs", RULES, "payload:\n  - example.com\n", map[string]any{"behavior": "domain", "format": "mrs"}, false},
		{"proxies", PROXIES, "proxies:\n  - {name: a, type: direct}\n", map[string]any{"health-check": map[string]any{"enable": true, "url": "http://127.0.0.1:1", "interval": 60}}, true},
		{"page as proxies", PROXIES, "<!DOCTYPE html>\n<html></html>\n", map[string]any{}, false},
		{"json as proxies", PROXIES, "{\"code\": 403}", map[string]any{}, false},
	} {
		file := filepath.Join(C.Path.HomeDir(), "x.tmp")
		if err := os.WriteFile(file, []byte(c.content), 0600); err != nil {
			t.Fatal(err)
		}
		c.mapping["type"], c.mapping["url"], c.mapping["path"] = "http", "http://127.0.0.1:1/", "other"
		if err := checkProvider(c.name, c.prefix, c.mapping, file); (err == nil) != c.ok {
			t.Errorf("%s: %v", c.name, err)
		}
		if c.mapping["type"] != "http" || c.mapping["path"] != "other" {
			t.Errorf("%s: the provider of the profile was changed", c.name)
		}
	}
}
