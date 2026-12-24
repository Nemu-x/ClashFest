package main

/*
#cgo LDFLAGS: -llog

#include "bridge.h"
*/
import "C"

import (
	"runtime"
	"runtime/debug"

	"cfa/native/app"
	"cfa/native/config"
	"cfa/native/delegate"
	"cfa/native/desync"
	"cfa/native/tunnel"

	"github.com/metacubex/mihomo/log"
)

func main() {
	panic("Stub!")
}

//export coreInit
func coreInit(home, versionName, gitVersion, coreTag C.c_string, sdkVersion C.int, debug C.int) {
	defer guard("coreInit")()
	h := C.GoString(home)
	v := C.GoString(versionName)
	g := C.GoString(gitVersion)
	c := C.GoString(coreTag)
	s := int(sdkVersion)

	// Set before delegate.Init so the very first core log lines are already gated correctly.
	app.ApplyDebugBuild(debug != 0)

	delegate.Init(h, v, g, c, s)

	reset()
}

//export reset
func reset() {
	defer guard("reset")()
	// A profile that still waits for a geodata download is not going to run.
	app.GeoDownloader.Cancel()
	app.GeoDownloader.Forget()
	// Abort in-flight health checks on the outgoing config first: their url-test dials to dead nodes
	// otherwise keep the tunnel (and, on teardown, the Android VpnService / system VPN key) alive for
	// their full timeout — 10-30s after the tunnel is already logically down. See CancelHealthChecks.
	tunnel.CancelHealthChecks()
	desync.StopOverlayRouting()
	config.LoadDefault()
	tunnel.ResetStatistic()
	tunnel.CloseAllConnections()

	runtime.GC()
	debug.FreeOSMemory()
}

//export forceGc
func forceGc() {
	go func() {
		defer guard("forceGc")()

		log.Infoln("[APP] request force GC")

		runtime.GC()
		debug.FreeOSMemory()
	}()
}
