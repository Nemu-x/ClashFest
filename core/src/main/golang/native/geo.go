package main

//#include "bridge.h"
import "C"

import (
	"fmt"
	"unsafe"

	"cfa/native/app"

	"github.com/metacubex/mihomo/component/geodata"
	"github.com/metacubex/mihomo/component/updater"
)

// updateGeoDatabases downloads fresh GeoIP/GeoSite databases from the given URLs
// into the data dir (mihomo's own UpdateGeoDatabases). The loaded profile may
// still name an earlier source. Returns an empty string on success, or the error
// message on failure.
//
//export updateGeoDatabases
func updateGeoDatabases(geoIP, geoSite, mmdb C.c_string) *C.char {
	defer guard("updateGeoDatabases")()
	// Asked for by the user: do not answer with a failure from a moment ago.
	app.GeoDownloader.Forget()
	geodata.SetGeoIpUrl(C.GoString(geoIP))
	geodata.SetGeoSiteUrl(C.GoString(geoSite))
	geodata.SetMmdbUrl(C.GoString(mmdb))
	if err := updater.UpdateGeoDatabases(); err != nil {
		return marshalString(err.Error())
	}
	return marshalString("")
}

// queryGeoDownload is the geodata download in progress as JSON (geofetch.Status),
// or an empty string when there is none.
//
//export queryGeoDownload
func queryGeoDownload() *C.char {
	defer guard("queryGeoDownload")()
	status := app.GeoDownloader.Status()
	if status == nil {
		return marshalString("")
	}
	return marshalJson(status)
}

//export cancelGeoDownload
func cancelGeoDownload() {
	defer guard("cancelGeoDownload")()
	app.GeoDownloader.Cancel()
}

// queryGeoUpdateDue is the time in milliseconds until a database of the running
// profile is due for an update, -1 when none ever is.
//
//export queryGeoUpdateDue
func queryGeoUpdateDue() C.longlong {
	defer guard("queryGeoUpdateDue")()
	due, ok := app.GeoUpdateDueIn()
	if !ok {
		return -1
	}
	return C.longlong(due.Milliseconds())
}

//export updateStaleGeo
func updateStaleGeo(completable unsafe.Pointer) {
	update := app.StaleGeoUpdate()
	go func() {
		completed := false
		defer func() {
			if r := recover(); r != nil {
				logRecover("updateStaleGeo", r)
				if !completed {
					C.complete(completable, marshalString(fmt.Sprintf("native panic: %v", r)))
				}
			}
		}()

		err := update()

		if err != nil {
			C.complete(completable, marshalString(err.Error()))
		} else {
			C.complete(completable, nil)
		}
		completed = true
	}()
}

//export cancelGeoUpdate
func cancelGeoUpdate() {
	defer guard("cancelGeoUpdate")()
	app.CancelGeoUpdate()
}
