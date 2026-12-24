package main

//#include "bridge.h"
import "C"

import (
	"fmt"
	"unsafe"

	"cfa/native/app"
	"cfa/native/desync"
	"cfa/native/tunnel"

	"github.com/metacubex/mihomo/component/powersave"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

//export queryTunnelState
func queryTunnelState() *C.char {
	defer guard("queryTunnelState")()
	mode := tunnel.QueryMode()

	response := &struct {
		Mode string `json:"mode"`
	}{mode}

	return marshalJson(response)
}

//export queryNow
func queryNow(upload, download *C.uint64_t) {
	defer guard("queryNow")()
	up, down := tunnel.Now()

	*upload = C.uint64_t(up)
	*download = C.uint64_t(down)
}

//export queryTotal
func queryTotal(upload, download *C.uint64_t) {
	defer guard("queryTotal")()
	up, down := tunnel.Total()

	*upload = C.uint64_t(up)
	*download = C.uint64_t(down)
}

//export queryGroupNames
func queryGroupNames(excludeNotSelectable C.int) *C.char {
	defer guard("queryGroupNames")()
	return marshalJson(tunnel.QueryProxyGroupNames(excludeNotSelectable != 0))
}

//export queryAllGroupNamesIncludingHidden
func queryAllGroupNamesIncludingHidden() *C.char {
	defer guard("queryAllGroupNamesIncludingHidden")()
	return marshalJson(tunnel.QueryAllProxyGroupNamesIncludingHidden())
}

//export queryGroupSelections
func queryGroupSelections() *C.char {
	defer guard("queryGroupSelections")()
	return marshalJson(tunnel.QueryProxyGroupSelections())
}

//export queryGroup
func queryGroup(name C.c_string, sortMode C.c_string) *C.char {
	defer guard("queryGroup")()
	n := C.GoString(name)
	s := C.GoString(sortMode)

	mode := tunnel.Default

	switch s {
	case "Title":
		mode = tunnel.Title
	case "Delay":
		mode = tunnel.Delay
	}

	response := tunnel.QueryProxyGroup(n, mode, app.SubtitlePattern())

	if response == nil {
		return nil
	}

	return marshalJson(response)
}

//export healthCheck
func healthCheck(completable unsafe.Pointer, name C.c_string) {
	go func(name string) {
		completed := false
		defer func() {
			if r := recover(); r != nil {
				logRecover("healthCheck", r)
				if !completed {
					C.complete(completable, marshalString(fmt.Sprintf("native panic: %v", r)))
				}
			}
		}()

		tunnel.HealthCheck(name)

		C.complete(completable, nil)
		completed = true
	}(C.GoString(name))
}

//export healthCheckWithCallback
func healthCheckWithCallback(callback unsafe.Pointer, name C.c_string, testUrl C.c_string) {
	go func(name string, testUrl string, callback unsafe.Pointer) {
		completed := false
		defer func() {
			if r := recover(); r != nil {
				logRecover("healthCheckWithCallback", r)
				if !completed {
					C.proxy_delay_complete(callback, marshalString(fmt.Sprintf("native panic: %v", r)))
					C.release_object(callback)
				}
			}
		}()

		earlyErr := tunnel.HealthCheckWithCallback(name, testUrl, func(proxyName string, delayMs int, errMsg string) {
			var errCStr *C.char
			if errMsg != "" {
				errCStr = marshalString(errMsg)
			}
			C.proxy_delay_report(callback, marshalString(proxyName), C.int(delayMs), errCStr)
		})

		var earlyErrCStr *C.char
		if earlyErr != "" {
			earlyErrCStr = marshalString(earlyErr)
		}
		C.proxy_delay_complete(callback, earlyErrCStr)

		C.release_object(callback)
		completed = true
	}(C.GoString(name), C.GoString(testUrl), callback)
}

//export healthCheckProxyWithCallback
func healthCheckProxyWithCallback(callback unsafe.Pointer, group C.c_string, name C.c_string, testUrl C.c_string) {
	go func(group string, name string, testUrl string, callback unsafe.Pointer) {
		completed := false
		defer func() {
			if r := recover(); r != nil {
				logRecover("healthCheckProxyWithCallback", r)
				if !completed {
					C.proxy_delay_complete(callback, marshalString(fmt.Sprintf("native panic: %v", r)))
					C.release_object(callback)
				}
			}
		}()

		earlyErr := tunnel.HealthCheckProxyWithCallback(group, name, testUrl, func(proxyName string, delayMs int, errMsg string) {
			var errCStr *C.char
			if errMsg != "" {
				errCStr = marshalString(errMsg)
			}
			C.proxy_delay_report(callback, marshalString(proxyName), C.int(delayMs), errCStr)
		})

		var earlyErrCStr *C.char
		if earlyErr != "" {
			earlyErrCStr = marshalString(earlyErr)
		}
		C.proxy_delay_complete(callback, earlyErrCStr)

		C.release_object(callback)
		completed = true
	}(C.GoString(group), C.GoString(name), C.GoString(testUrl), callback)
}

//export healthCheckAll
func healthCheckAll() {
	defer guard("healthCheckAll")()
	tunnel.HealthCheckAll()
}

//export healthCheckAutoGroups
func healthCheckAutoGroups(completable unsafe.Pointer) {
	go func() {
		completed := false
		defer func() {
			if r := recover(); r != nil {
				logRecover("healthCheckAutoGroups", r)
				if !completed {
					C.complete(completable, marshalString(fmt.Sprintf("native panic: %v", r)))
				}
			}
		}()

		tunnel.HealthCheckAutoGroups()

		C.complete(completable, nil)
		completed = true
	}()
}

//export patchSelector
func patchSelector(selector, name C.c_string) C.int {
	defer guard("patchSelector")()
	s := C.GoString(selector)
	n := C.GoString(name)

	// Automatic strategy selection owns its groups; a stored choice of an
	// earlier session must not come back over it.
	if desync.Managed(s) {
		return 0
	}

	if tunnel.PatchSelector(s, n) {
		return 1
	}

	return 0
}

//export queryProviders
func queryProviders() *C.char {
	defer guard("queryProviders")()
	return marshalJson(tunnel.QueryProviders())
}

//export queryConnectionsSnapshot
func queryConnectionsSnapshot() *C.char {
	defer guard("queryConnectionsSnapshot")()
	return marshalJson(tunnel.QueryConnectionsSnapshot())
}

//export closeConnection
func closeConnection(id C.c_string) C.int {
	defer guard("closeConnection")()
	if tunnel.CloseConnection(C.GoString(id)) {
		return 1
	}
	return 0
}

// queryFailedConnections is the last connections that could not be opened, as JSON
// (core patch 0053).
//
//export queryFailedConnections
func queryFailedConnections() *C.char {
	defer guard("queryFailedConnections")()
	return marshalJson(statistic.DefaultManager.FailedConnections(0))
}

//export clearFailedConnections
func clearFailedConnections() {
	defer guard("clearFailedConnections")()
	statistic.DefaultManager.ClearFailed()
}

//export closeAllConnections
func closeAllConnections() C.int {
	defer guard("closeAllConnections")()
	return C.int(tunnel.CloseAllConnections())
}

//export updateProvider
func updateProvider(completable unsafe.Pointer, pType C.c_string, name C.c_string) {
	go func(pType, name string) {
		completed := false
		defer func() {
			if r := recover(); r != nil {
				logRecover("updateProvider", r)
				if !completed {
					C.complete(completable, marshalString(fmt.Sprintf("native panic: %v", r)))
					C.release_object(completable)
				}
			}
		}()

		C.complete(completable, marshalString(tunnel.UpdateProvider(pType, name)))

		C.release_object(completable)
		completed = true
	}(C.GoString(pType), C.GoString(name))
}

// setPowerMode tells the core's periodic work what the device is doing (core patch 0044):
// 0 active, 1 background, 2 idle. Traffic is the same in every mode.
//
//export setPowerMode
func setPowerMode(mode C.int) {
	defer guard("setPowerMode")()
	powersave.Set(powersave.Mode(mode))
}
