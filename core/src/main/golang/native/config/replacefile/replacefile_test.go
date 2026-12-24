package replacefile

import (
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

type broken struct{ sent bool }

func (b *broken) Read(p []byte) (int, error) {
	if b.sent {
		return 0, errors.New("connection reset")
	}
	b.sent = true
	return copy(p, "half"), nil
}

func TestWriteKeepsTheOldFileUntilTheNewOneIsComplete(t *testing.T) {
	path := filepath.Join(t.TempDir(), "provider.yaml")
	check := func(r io.Reader, wantErr bool, want string) {
		t.Helper()
		if err := Write(path, r); (err != nil) != wantErr {
			t.Fatal(err)
		}
		got, _ := os.ReadFile(path)
		if string(got) != want {
			t.Fatalf("file has %q", got)
		}
		if entries, _ := os.ReadDir(filepath.Dir(path)); len(entries) != 1 {
			t.Fatalf("left behind: %v", entries)
		}
	}
	check(strings.NewReader("one"), false, "one")
	check(&broken{}, true, "one")
	check(strings.NewReader("two"), false, "two")
}

func TestProviderURLs(t *testing.T) {
	join := func(fallback any) string {
		var out []string
		for _, u := range ProviderURLs("https://a.example/x", fallback) {
			out = append(out, u.String())
		}
		return strings.Join(out, " ")
	}
	for want, fallback := range map[string]any{
		"https://a.example/x":                                        nil,
		"https://a.example/x https://b.example/x":                    " https://b.example/x ",
		"https://a.example/x http://b.example/x https://c.example/x": []any{"http://b.example/x", "https://a.example/x", "", "file:///etc/hosts", 5, "https://c.example/x"},
	} {
		if got := join(fallback); got != want {
			t.Errorf("%v: %s", fallback, got)
		}
	}
}
