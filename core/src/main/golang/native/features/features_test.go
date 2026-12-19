package features

import (
	"regexp"
	"testing"
)

// The tag becomes a User-Agent token: nothing that could split it may get in.
func TestCitrusCompatIsAReleaseTag(t *testing.T) {
	tag := regexp.MustCompile(`^v\d+\.\d+\.\d+(?:-[0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*)?$`)
	if !tag.MatchString(CitrusCompat) {
		t.Fatalf("CitrusCompat = %q is not a Citrus release tag", CitrusCompat)
	}
}
