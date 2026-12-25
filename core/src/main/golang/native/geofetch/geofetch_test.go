package geofetch

import (
	"bytes"
	"context"
	"errors"
	"io"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/metacubex/mihomo/component/geodata"
)

const source = "https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat"

func direct() bool    { return false }
func tunnelled() bool { return true }

func TestMirrors(t *testing.T) {
	raw := "https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/release/geosite.dat"
	cdn := source
	fastly := "https://fastly.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat"
	release := "https://github.com/MetaCubeX/meta-rules-dat/releases/latest/download/geosite.dat"
	engineOwn := "https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geosite.dat"
	custom := "https://example.com/geosite.dat"
	otherRelease := "https://github.com/someone/rules/releases/latest/download/geosite.dat"
	for in, want := range map[string][]string{
		cdn:          {cdn, raw, fastly},
		fastly:       {fastly, raw, cdn},
		raw:          {raw, cdn, fastly},
		release:      {release, raw, cdn, fastly},
		engineOwn:    {engineOwn, raw, cdn, fastly},
		custom:       {custom},
		otherRelease: {otherRelease}, // it may have no such branch
	} {
		if got := Mirrors(in); !reflect.DeepEqual(got, want) {
			t.Errorf("%s: %v", in, got)
		}
	}
}

func serve(data string) (io.ReadCloser, int64, error) {
	return io.NopCloser(strings.NewReader(data)), int64(len(data)), nil
}

func acceptGood(got *[]byte) func([]byte) error {
	return func(data []byte) error {
		if string(data) != "good" {
			return errors.New("not a database")
		}
		*got = data
		return nil
	}
}

func TestBrokenMirrorsArePassedOver(t *testing.T) {
	var asked []string
	d := New(func(_ context.Context, url string, direct bool) (io.ReadCloser, int64, error) {
		asked = append(asked, url)
		switch len(asked) {
		case 1:
			return nil, 0, errors.New("HTTP 403")
		case 2:
			return serve("<html>")
		}
		return serve("good")
	}, direct)
	var got []byte
	if err := d.Fetch(context.Background(), geodata.AssetGeoSite, source, acceptGood(&got)); err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(got, []byte("good")) || !reflect.DeepEqual(asked, Mirrors(source)) {
		t.Fatalf("%q from %v", got, asked)
	}
	if d.Status() != nil {
		t.Fatal("status left behind")
	}
}

func TestFailureIsRememberedBriefly(t *testing.T) {
	calls, directCalls := 0, 0
	d := New(func(_ context.Context, _ string, direct bool) (io.ReadCloser, int64, error) {
		calls++
		if direct {
			directCalls++
		}
		return nil, 0, errors.New("no route")
	}, tunnelled)
	accept := func([]byte) error { return nil }
	err := d.Fetch(context.Background(), geodata.AssetMMDB, source, accept)
	if err == nil || !strings.HasPrefix(err.Error(), Prefix+": mmdb: no route") {
		t.Fatal(err)
	}
	if calls != 6 || directCalls != 3 {
		t.Fatalf("%d calls, %d direct", calls, directCalls)
	}
	if again := d.Fetch(context.Background(), geodata.AssetMMDB, source, accept); again == nil || calls != 6 {
		t.Fatalf("asked again: %v, %d calls", again, calls)
	}
	d.Forget()
	_ = d.Fetch(context.Background(), geodata.AssetMMDB, source, accept)
	if calls != 12 {
		t.Fatalf("not asked after Forget: %d calls", calls)
	}
}

func TestCancelStopsAtOnce(t *testing.T) {
	calls := 0
	reading := make(chan struct{})
	d := New(func(ctx context.Context, _ string, _ bool) (io.ReadCloser, int64, error) {
		calls++
		sent := false
		return io.NopCloser(readerFunc(func(p []byte) (int, error) {
			if !sent {
				sent = true
				return copy(p, "half"), nil
			}
			close(reading)
			<-ctx.Done()
			return 0, ctx.Err()
		})), 100, nil
	}, tunnelled)
	done := make(chan error, 1)
	go func() {
		done <- d.Fetch(context.Background(), geodata.AssetASN, source, func([]byte) error { t.Error("accepted half a file"); return nil })
	}()
	<-reading
	if s := d.Status(); s == nil || s.Received != 4 || s.Total != 100 || s.Asset != "asn" {
		t.Fatalf("status %+v", s)
	}
	d.Cancel()
	select {
	case err := <-done:
		if !errors.Is(err, ErrCancelled) || calls != 1 {
			t.Fatalf("%v after %d calls", err, calls)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("not cancelled")
	}
}

// An update that is ended by its own context is not a failure of the sources.
func TestEndedUpdateIsNotRemembered(t *testing.T) {
	ended := errors.New("the network is metered now")
	ctx, cancel := context.WithCancelCause(context.Background())
	calls := 0
	d := New(func(ctx context.Context, _ string, _ bool) (io.ReadCloser, int64, error) {
		if calls++; calls == 1 {
			cancel(ended)
			<-ctx.Done()
			return nil, 0, ctx.Err()
		}
		return serve("good")
	}, tunnelled)
	var got []byte
	if err := d.Fetch(ctx, geodata.AssetGeoSite, source, acceptGood(&got)); !errors.Is(err, ended) || calls != 1 {
		t.Fatalf("%v after %d calls", err, calls)
	}
	if err := d.Fetch(context.Background(), geodata.AssetGeoSite, source, acceptGood(&got)); err != nil {
		t.Fatal(err)
	}
}
