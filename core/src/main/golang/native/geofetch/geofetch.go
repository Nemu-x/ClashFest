// Package geofetch downloads the geodata databases a config needs.
//
// The APK carries none. When a rule or a DNS policy uses GEOIP, GEOSITE or
// IP-ASN and the database is not on the device, the engine asks for it while it
// parses the config (core patch 0054, geodata.SetFetcher) and ends up here: the
// configured source first, then the mirrors of the same file. A config without
// such rules downloads nothing. A database that cannot be had fails the load
// with an error, the rule is never skipped.
//
// The engine checks what arrives (geox-sha256, format) and replaces the file in
// one step, so a mirror that serves something else is passed over and a failed
// update leaves the old database.
package geofetch

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/url"
	"regexp"
	"sync"
	"sync/atomic"
	"time"

	"github.com/metacubex/mihomo/component/geodata"
	"github.com/metacubex/mihomo/log"
)

const (
	// openTimeout is how long a source has to answer, stallTimeout how long a
	// download may stand still, totalTimeout how long one source may take.
	openTimeout  = 15 * time.Second
	stallTimeout = 15 * time.Second
	totalTimeout = 5 * time.Minute
	// failureMemory is how long a failed database is not asked for again: a
	// start validates a config more than once, and each parse would go through
	// all the sources anew.
	failureMemory = 20 * time.Second
)

// ErrCancelled is a download the user stopped.
var ErrCancelled = errors.New("geodata download cancelled")

// Prefix starts the message of every failure; the app recognizes it in the
// engine's error, which only keeps the text.
const Prefix = "geodata unavailable"

// Open starts a download. direct asks for a connection past the rules of the
// running config. size is -1 when unknown.
type Open func(ctx context.Context, url string, direct bool) (body io.ReadCloser, size int64, err error)

// Status is the download in progress, for the UI.
type Status struct {
	Asset    string `json:"asset"`
	Host     string `json:"host"`
	Received int64  `json:"received"`
	Total    int64  `json:"total"` // -1 when unknown
}

type failure struct {
	err error
	at  time.Time
}

// Downloader is a geodata.Fetcher.
type Downloader struct {
	open Open
	// tunnelled says whether a config is running whose rules may send the
	// download through a node; only then is a second, direct attempt different.
	tunnelled func() bool

	mu       sync.Mutex
	cancels  map[int]context.CancelCauseFunc
	next     int
	failures map[string]failure

	status atomic.Pointer[Status]
}

func New(open Open, tunnelled func() bool) *Downloader {
	return &Downloader{open: open, tunnelled: tunnelled, cancels: map[int]context.CancelCauseFunc{}, failures: map[string]failure{}}
}

// Status is the download in progress, nil when there is none.
func (d *Downloader) Status() *Status { return d.status.Load() }

// Cancel stops the downloads in progress.
func (d *Downloader) Cancel() {
	d.mu.Lock()
	defer d.mu.Unlock()
	for _, cancel := range d.cancels {
		cancel(ErrCancelled)
	}
}

// Forget lets a database that just failed be asked for again at once, for a
// download the user started.
func (d *Downloader) Forget() {
	d.mu.Lock()
	defer d.mu.Unlock()
	clear(d.failures)
}

func (d *Downloader) begin(parent context.Context) (context.Context, func()) {
	ctx, cancel := context.WithCancelCause(parent)
	d.mu.Lock()
	id := d.next
	d.next++
	d.cancels[id] = cancel
	d.mu.Unlock()
	return ctx, func() {
		d.mu.Lock()
		delete(d.cancels, id)
		d.mu.Unlock()
		cancel(nil)
	}
}

// Fetch implements geodata.Fetcher.
func (d *Downloader) Fetch(parent context.Context, asset geodata.AssetType, source string, accept func(data []byte) error) error {
	key := string(asset) + " " + source
	d.mu.Lock()
	last, failed := d.failures[key]
	d.mu.Unlock()
	if failed && time.Since(last.at) < failureMemory {
		return last.err
	}

	ctx, end := d.begin(parent)
	defer end()
	defer d.status.Store(nil)

	routes := []bool{false}
	if d.tunnelled() {
		routes = append(routes, true)
	}
	var lastErr error
	for _, direct := range routes {
		for _, mirror := range Mirrors(source) {
			err := d.try(ctx, asset, mirror, direct, accept)
			if err == nil {
				log.Infoln("[GEO] %s downloaded from %s", asset, hostOf(mirror))
				d.mu.Lock()
				delete(d.failures, key)
				d.mu.Unlock()
				return nil
			}
			if cause := context.Cause(ctx); cause != nil {
				err = cause
			} else {
				log.Warnln("[GEO] %s from %s: %s", asset, hostOf(mirror), reason(err))
			}
			lastErr = err
			if ctx.Err() != nil {
				break
			}
		}
		if ctx.Err() != nil {
			break
		}
	}
	err := fmt.Errorf("%s: %s: %w", Prefix, asset, reason(lastErr))
	if parent.Err() != nil {
		return err // ended by who asked for it, which says nothing about the sources
	}
	d.mu.Lock()
	d.failures[key] = failure{err: err, at: time.Now()}
	d.mu.Unlock()
	return err
}

var errStalled = errors.New("the download stopped")

func (d *Downloader) try(parent context.Context, asset geodata.AssetType, source string, direct bool, accept func([]byte) error) error {
	limited, stop := context.WithTimeout(parent, totalTimeout)
	defer stop()
	ctx, cancel := context.WithCancelCause(limited)
	defer cancel(nil)
	watchdog := time.AfterFunc(openTimeout, func() { cancel(errStalled) })
	defer watchdog.Stop()

	status := Status{Asset: string(asset), Host: hostOf(source), Total: -1}
	d.publish(status)
	body, size, err := d.open(ctx, source, direct)
	if err != nil {
		return causeOf(ctx, err)
	}
	defer body.Close()
	status.Total = size
	data, err := geodata.ReadDatabase(readerFunc(func(p []byte) (int, error) {
		watchdog.Reset(stallTimeout)
		n, err := body.Read(p)
		status.Received += int64(n)
		d.publish(status)
		return n, err
	}))
	if err != nil {
		return causeOf(ctx, err)
	}
	return accept(data)
}

func (d *Downloader) publish(s Status) { d.status.Store(&s) }

type readerFunc func(p []byte) (int, error)

func (f readerFunc) Read(p []byte) (int, error) { return f(p) }

func causeOf(ctx context.Context, err error) error {
	if cause := context.Cause(ctx); cause != nil {
		return cause
	}
	return err
}

// reason is err without the address a request error repeats.
func reason(err error) error {
	var urlErr *url.Error
	if errors.As(err, &urlErr) {
		return urlErr.Err
	}
	return err
}

func hostOf(raw string) string {
	if u, err := url.Parse(raw); err == nil {
		return u.Host
	}
	return ""
}

var (
	// a release asset of a rules repository, whose "release" branch has the
	// same files; "latest" is also a tag there, and the engine's own defaults
	// use that form
	releaseAsset = regexp.MustCompile(`^https://github\.com/((?:MetaCubeX/meta-rules-dat|Loyalsoldier/v2ray-rules-dat))/releases/(?:latest/download|download/latest)/([^/?#]+)$`)
	rawFile      = regexp.MustCompile(`^https://raw\.githubusercontent\.com/([^/]+/[^/]+)/(?:refs/heads/)?([^/]+)/([^?#]+)$`)
	jsdelivrFile = regexp.MustCompile(`^https://(?:cdn|fastly)\.jsdelivr\.net/gh/([^/]+/[^/@]+)@([^/]+)/([^?#]+)$`)
)

// Mirrors is source followed by the other addresses of the same file on the
// hosts the app trusts (GeoMirrors.TRUSTED_HOSTS): GitHub and jsDelivr. A source
// elsewhere has no mirrors.
func Mirrors(source string) []string {
	var repo, ref, file string
	if m := releaseAsset.FindStringSubmatch(source); m != nil {
		repo, ref, file = m[1], "release", m[2]
	} else if m := rawFile.FindStringSubmatch(source); m != nil {
		repo, ref, file = m[1], m[2], m[3]
	} else if m := jsdelivrFile.FindStringSubmatch(source); m != nil {
		repo, ref, file = m[1], m[2], m[3]
	} else {
		return []string{source}
	}
	out := []string{source}
	for _, mirror := range []string{
		"https://raw.githubusercontent.com/" + repo + "/" + ref + "/" + file,
		"https://cdn.jsdelivr.net/gh/" + repo + "@" + ref + "/" + file,
		"https://fastly.jsdelivr.net/gh/" + repo + "@" + ref + "/" + file,
	} {
		if mirror != source {
			out = append(out, mirror)
		}
	}
	return out
}

// StatusError is a response other than a success.
type StatusError string

func (e StatusError) Error() string { return "HTTP " + string(e) }
