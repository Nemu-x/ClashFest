package snapshot

import (
	"testing"

	"github.com/metacubex/mihomo/component/ca"
)

// Engine oracle for the options of core patches 0045, 0047, 0051 and 0052: the
// spellings the docs give are accepted, a value that cannot work is refused.

const optionsOracleNode = `
  - name: node
    type: trojan
    server: 1.2.3.4
    port: 443
    password: dummy
    sni: www.example.com
`

func TestCorePatchOracle_FingerprintNames(t *testing.T) {
	for _, name := range []string{"auto", "chrome", "chrome155", "firefox", "firefox160", "random", "randomized", "safari"} {
		profile := patchOracleProfile(optionsOracleNode + "    client-fingerprint: " + name + "\n")
		if errMsg := ValidateBytes([]byte(profile)); errMsg != "" {
			t.Errorf("client-fingerprint %s rejected: %s", name, errMsg)
		}
	}
}

func TestCorePatchOracle_CARoots(t *testing.T) {
	base := patchOracleProfile(optionsOracleNode)
	before := ca.GetCertPool()
	for _, block := range []string{
		"tls:\n  ca-roots: system\n",
		"tls:\n  ca-denylist: true\n",
	} {
		if errMsg := ValidateBytes([]byte(base + block)); errMsg != "" {
			t.Errorf("%q rejected: %s", block, errMsg)
		}
		if ca.GetCertPool() != before {
			t.Fatalf("validating %q changed the roots of the running config", block)
		}
	}
	for _, block := range []string{
		"tls:\n  ca-roots: everything\n",
		"tls:\n  ca-denylist: sometimes\n",
	} {
		if errMsg := ValidateBytes([]byte(base + block)); errMsg == "" {
			t.Errorf("%q accepted", block)
		}
	}
}

func TestCorePatchOracle_ProviderFallbackURLs(t *testing.T) {
	profile := func(fallback string) string {
		return `
proxy-providers:
  remote:
    type: http
    url: https://a.example.com/nodes.yaml
    fallback-urls: ` + fallback + `
    path: ./providers/remote.yaml
    interval: 3600
rule-providers:
  list:
    type: http
    behavior: domain
    url: https://a.example.com/list.yaml
    fallback-urls: ` + fallback + `
    path: ./providers/list.yaml
    interval: 3600
proxy-groups:
  - name: GLOBAL
    type: select
    use:
      - remote
rules:
  - RULE-SET,list,DIRECT
  - MATCH,GLOBAL
`
	}
	for _, fallback := range []string{"[https://b.example.com/x.yaml, https://c.example.com/x.yaml]", "https://b.example.com/x.yaml", "[]"} {
		if errMsg := ValidateBytes([]byte(profile(fallback))); errMsg != "" {
			t.Errorf("fallback-urls %s rejected: %s", fallback, errMsg)
		}
	}
}

func TestCorePatchOracle_GroupTransferCheck(t *testing.T) {
	profile := func(kind, options string) string {
		return "proxies:\n" + optionsOracleNode + `
proxy-groups:
  - name: GLOBAL
    type: ` + kind + `
    url: https://speed.example.com/64k
    interval: 300
` + options + `
    proxies:
      - node
rules:
  - MATCH,GLOBAL
`
	}
	for _, kind := range []string{"url-test", "fallback"} {
		if errMsg := ValidateBytes([]byte(profile(kind, "    min-bytes: 65536\n    stall: 3000"))); errMsg != "" {
			t.Errorf("%s with min-bytes rejected: %s", kind, errMsg)
		}
	}
	if errMsg := ValidateBytes([]byte(profile("url-test", ""))); errMsg != "" {
		t.Errorf("url-test without the options rejected: %s", errMsg)
	}
}
