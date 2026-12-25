package app

import (
	"context"
	"io"
	"net/http"

	"cfa/native/geofetch"

	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/geodata"
	clashHttp "github.com/metacubex/mihomo/component/http"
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
