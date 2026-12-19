// Package useragent builds the User-Agent sent on subscription fetches.
//
// It is dependency-free on purpose: cfa/native/app pulls in Android-only
// platform helpers, so this package is what `go test` exercises on a
// developer workstation (see goTestNativeSnapshot in core/build.gradle.kts).
package useragent

import (
	"regexp"
	"strings"
)

// Panels choose the output format by matching the FIRST product token:
// Marzban / Remnawave serve the clash-meta format for
// `^(clash-verge|clash[-.]?meta|flclash|mihomo)` and fall back to the legacy
// clash format for anything else that starts with `clash` — which is exactly
// what `ClashFest/...` would hit. So the core token leads and the app token
// follows. `mihomo/` repeats the version for panels and scripts that look for
// that name only. mikan gates protocols on `(mihomo|clash[.-]?meta)/v?X.Y.Z` found
// anywhere in the UA, and panels tell a Citrus client from a stock mihomo by
// the `citrus/<release>` token, written the way a Citrus core writes its own.
// SlothClash sends the same shape without the `mihomo/` token.
const (
	core    = "clash.meta"
	mihomo  = "mihomo"
	citrus  = "citrus"
	product = "ClashFest"
)

var semver = regexp.MustCompile(`^v?(\d+\.\d+\.\d+)`)
var releaseTag = regexp.MustCompile(`^v?(\d+\.\d+\.\d+)$`)

// CoreVersionFromTag turns the mihomo tag the core was built from ("v1.19.32")
// into the bare version advertised in the User-Agent ("1.19.32"). Anything
// that is not a release tag (a branch name, "unknown", an empty string from a
// checkout without tags) yields "", and Build then sends `clash.meta/mihomo`:
// a panel must never be told a version the core is not.
func CoreVersionFromTag(tag string) string {
	m := releaseTag.FindStringSubmatch(strings.TrimSpace(tag))
	if m == nil {
		return ""
	}
	return m[1]
}

// Build composes the default subscription User-Agent, e.g.
//
//	clash.meta/v1.19.35 mihomo/v1.19.35 citrus/v1.0.0-beta.4 ClashFest/1.5.1
//
// The ClashFest token carries the bare semver of versionName (flavour and
// build-type suffixes stripped) so it can be matched like the core one.
// Without a known core version the first token is `clash.meta/mihomo` — still
// the right format for every panel, never a made-up number. An empty
// citrusCompat leaves its token out.
func Build(versionName, coreVersion, citrusCompat string) string {
	ua := core + "/" + mihomo
	if coreVersion != "" {
		ua = core + "/v" + coreVersion + " " + mihomo + "/v" + coreVersion
	}
	if citrusCompat != "" {
		ua += " " + citrus + "/" + citrusCompat
	}
	return ua + " " + product + "/" + appVersion(versionName)
}

func appVersion(versionName string) string {
	if m := semver.FindStringSubmatch(versionName); m != nil {
		return m[1]
	}
	return versionName
}
