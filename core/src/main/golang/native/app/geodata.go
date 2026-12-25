package app

import (
	"context"
	"errors"
	"io"
	"net/http"
	"sync"
	"time"

	"cfa/native/geofetch"

	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/geodata"
	clashHttp "github.com/metacubex/mihomo/component/http"
	"github.com/metacubex/mihomo/component/updater"
	"github.com/metacubex/mihomo/tunnel"
)

// GeoDownloader fetches the geodata databases a config needs and the device
// does not have; the APK carries none.
var GeoDownloader = geofetch.New(openGeoSource, func() bool { return len(tunnel.Rules()) != 0 })

func init() {
	geodata.SetFetcher(GeoDownloader.Fetch)
}

func openGeoSource(ctx context.Context, url string, direct bool) (io.ReadCloser, int64, error) {
	var options []clashHttp.Option
	if direct {
		options = append(options, clashHttp.WithDialer(dialer.NewDialer()))
	}
	response, err := clashHttp.HttpRequest(ctx, url, http.MethodGet, nil, nil, options...)
	if err != nil {
		return nil, 0, err
	}
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		_ = response.Body.Close()
		return nil, 0, geofetch.StatusError(response.Status)
	}
	return response.Body, response.ContentLength, nil
}

// The profile says whether its databases are kept up to date (geo-auto-update,
// geo-update-interval). When a download may run is up to the app, which knows
// the network: service/clash/module/GeoUpdateModule.kt.

func geoUpdateInterval() time.Duration {
	if !updater.GeoAutoUpdate() || updater.GeoUpdateInterval() <= 0 {
		return 0
	}
	return time.Duration(updater.GeoUpdateInterval()) * time.Hour
}

// GeoUpdateDueIn is the time until a database the running profile uses is due.
// ok is false when the profile wants no updates or uses no database.
func GeoUpdateDueIn() (due time.Duration, ok bool) {
	interval := geoUpdateInterval()
	if interval == 0 {
		return 0, false
	}
	return updater.GeoUpdateDueIn(interval)
}

var (
	errGeoUpdateEnded = errors.New("the update was stopped")

	geoUpdateMutex sync.Mutex
	endGeoUpdate   context.CancelCauseFunc
)

// StaleGeoUpdate prepares the download of the databases that are due and returns
// it; CancelGeoUpdate reaches it from here on, started or not.
func StaleGeoUpdate() func() error {
	interval := geoUpdateInterval()
	ctx, cancel := context.WithCancelCause(context.Background())
	geoUpdateMutex.Lock()
	endGeoUpdate = cancel
	geoUpdateMutex.Unlock()
	return func() error {
		defer cancel(nil)
		if interval == 0 {
			return nil
		}
		return updater.UpdateStaleGeoDatabases(ctx, interval)
	}
}

// CancelGeoUpdate stops that update, and no download anything else waits for.
func CancelGeoUpdate() {
	geoUpdateMutex.Lock()
	defer geoUpdateMutex.Unlock()
	if endGeoUpdate != nil {
		endGeoUpdate(errGeoUpdateEnded)
	}
}
