package useragent

import (
	"regexp"
	"testing"
)

const testCitrus = "v1.0.0-beta.4"

func TestBuild(t *testing.T) {
	cases := []struct{ version, core, citrus, want string }{
		{"1.5.1.Alpha", "1.19.35", testCitrus, "clash.meta/v1.19.35 mihomo/v1.19.35 citrus/v1.0.0-beta.4 ClashFest/1.5.1"},
		{"1.5.1", "1.19.35", "", "clash.meta/v1.19.35 mihomo/v1.19.35 ClashFest/1.5.1"},
		{"1.5.1.Alpha.debug", "", testCitrus, "clash.meta/mihomo citrus/v1.0.0-beta.4 ClashFest/1.5.1"},
		{"unknown", "1.19.35", "", "clash.meta/v1.19.35 mihomo/v1.19.35 ClashFest/unknown"},
	}
	for _, tc := range cases {
		if got := Build(tc.version, tc.core, tc.citrus); got != tc.want {
			t.Errorf("Build(%q, %q, %q) = %q, want %q", tc.version, tc.core, tc.citrus, got, tc.want)
		}
	}
}

// The panel-side pickers this UA has to satisfy.
var (
	marzbanClashMeta = regexp.MustCompile(`^([Cc]lash-verge|[Cc]lash[-.]?[Mm]eta|[Ff][Ll][Cc]lash|[Mm]ihomo)`)
	remnawaveMihomo  = regexp.MustCompile(`(?i)^(?:flclash|rabbit|flowvy|murge|mihomo|prizrak-box|koala-clash|clash(?:-verge|-nyanpasu|x meta|[-.]?meta))`)
	mikanCore        = regexp.MustCompile(`(?:mihomo|clash[.-]?meta)/v?(\d+\.\d+\.\d+)`)
	mikanCitrus      = regexp.MustCompile(`(?:^|\s)citrus/v?(\d+\.\d+\.\d+(?:-[0-9a-z.]+)?)`)
)

func TestBuildMatchesPanelPickers(t *testing.T) {
	known, unknown := Build("1.5.1", "1.19.35", testCitrus), Build("1.5.1.Alpha", "", testCitrus)
	for _, ua := range []string{known, unknown} {
		// Both panels test this branch before their legacy `^clash` one.
		if !marzbanClashMeta.MatchString(ua) || !remnawaveMihomo.MatchString(ua) {
			t.Errorf("%q must select the clash-meta format on Marzban/Remnawave", ua)
		}
		if m := mikanCitrus.FindStringSubmatch(ua); m == nil || m[1] != "1.0.0-beta.4" {
			t.Errorf("mikan must read the Citrus release from %q", ua)
		}
	}
	if m := mikanCore.FindStringSubmatch(known); m == nil || m[1] != "1.19.35" {
		t.Errorf("mikan must read the core version from %q", known)
	}
	if mikanCore.MatchString(unknown) {
		t.Errorf("no core version known: mikan must not see one in %q", unknown)
	}
}

func TestCoreVersionFromTag(t *testing.T) {
	cases := map[string]string{
		"v1.19.32":        "1.19.32",
		"1.19.32":         "1.19.32",
		" v1.19.32\n":     "1.19.32",
		"":                "",
		"unknown":         "",
		"Alpha":           "",
		"v1.19.32-3-gabc": "", // describe output off a tag is not a release
		"a5fd5dd":         "",
	}
	for tag, want := range cases {
		if got := CoreVersionFromTag(tag); got != want {
			t.Errorf("CoreVersionFromTag(%q) = %q, want %q", tag, got, want)
		}
	}
}
