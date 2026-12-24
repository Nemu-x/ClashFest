// Package replacefile writes a download over a file in one step.
package replacefile

import (
	"io"
	"net/url"
	"os"
	"path/filepath"
	"strings"
)

// Write stores r at path. The old file stays until r has been read to the end,
// so a download that breaks off does not cost the copy that worked.
func Write(path string, r io.Reader) (err error) {
	f, err := os.CreateTemp(filepath.Dir(path), filepath.Base(path)+".*.tmp")
	if err != nil {
		return err
	}
	defer func() {
		if err != nil {
			_ = os.Remove(f.Name())
		}
	}()
	_, err = io.Copy(f, r)
	if closeErr := f.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	return os.Rename(f.Name(), path)
}

// ProviderURLs is main and the fallback-urls of a provider (core patch 0051: a
// list or a single address, http and https only), in the order to try them.
func ProviderURLs(main string, fallback any) []*url.URL {
	raw := []string{main}
	switch v := fallback.(type) {
	case string:
		raw = append(raw, v)
	case []string:
		raw = append(raw, v...)
	case []any:
		for _, item := range v {
			if s, ok := item.(string); ok {
				raw = append(raw, s)
			}
		}
	}
	var out []*url.URL
	seen := map[string]bool{}
	for i, s := range raw {
		if s = strings.TrimSpace(s); s == "" || seen[s] {
			continue
		}
		seen[s] = true
		u, err := url.Parse(s)
		if err != nil || (i > 0 && u.Scheme != "http" && u.Scheme != "https") {
			continue
		}
		out = append(out, u)
	}
	return out
}
