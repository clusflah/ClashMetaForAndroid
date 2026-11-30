package main

//#include "bridge.h"
import "C"

import (
	"unsafe"

	"cfa/native/app"
	"cfa/native/config"
	"cfa/native/tunnel"
)

//export queryTunnelState
func queryTunnelState() *C.char {
	mode := tunnel.QueryMode()

	response := &struct {
		Mode string `json:"mode"`
	}{mode}

	return marshalJson(response)
}

//export queryNow
func queryNow(upload, download *C.uint64_t) {
	up, down := tunnel.Now()

	*upload = C.uint64_t(up)
	*download = C.uint64_t(down)
}

//export queryTotal
func queryTotal(upload, download *C.uint64_t) {
	up, down := tunnel.Total()

	*upload = C.uint64_t(up)
	*download = C.uint64_t(down)
}

//export queryGroupNames
func queryGroupNames(excludeNotSelectable C.int) *C.char {
	return marshalJson(tunnel.QueryProxyGroupNames(excludeNotSelectable != 0))
}

//export queryGroup
func queryGroup(name C.c_string, sortMode C.c_string) *C.char {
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
		defer C.release_object(completable)

		tunnel.HealthCheck(name)

		C.complete(completable, nil)
	}(C.GoString(name))
}

//export healthCheckAll
func healthCheckAll() {
	tunnel.HealthCheckAll()
}

//export patchSelector
func patchSelector(selector, name C.c_string) C.int {
	s := C.GoString(selector)
	n := C.GoString(name)

	if tunnel.PatchSelector(s, n) {
		return 1
	}

	return 0
}

//export queryProviders
func queryProviders() *C.char {
	return marshalJson(tunnel.QueryProviders())
}

//export updateProvider
func updateProvider(completable unsafe.Pointer, pType C.c_string, name C.c_string) {
	go func(pType, name string) {
		C.complete(completable, marshalString(tunnel.UpdateProvider(pType, name)))

		C.release_object(completable)
	}(C.GoString(pType), C.GoString(name))
}

//export suspend
func suspend(suspended C.int) {
	tunnel.Suspend(suspended != 0)
}

//export queryConnections
func queryConnections() *C.char {
	return marshalJson(tunnel.QueryConnections())
}

//export closeConnection
func closeConnection(id C.c_string) C.int {
	if tunnel.CloseConnection(C.GoString(id)) {
		return 1
	}
	return 0
}

//export closeAllConnections
func closeAllConnections() {
	tunnel.CloseAllConnections()
}

//export queryProxyDetail
func queryProxyDetail(name C.c_string) *C.char {
	return marshalJson(tunnel.QueryProxyDetail(C.GoString(name)))
}

//export probeProxyHttp
func probeProxyHttp(
	proxyName C.c_string,
	rawUrl C.c_string,
	userAgent C.c_string,
	timeoutMs C.int,
	followRedirects C.int,
) *C.char {
	return marshalJson(
		tunnel.ProbeProxyHttp(
			C.GoString(proxyName),
			C.GoString(rawUrl),
			C.GoString(userAgent),
			int(timeoutMs),
			followRedirects != 0,
		),
	)
}

//export queryRules
func queryRules(profilePath C.c_string, filterQuery C.c_string) *C.char {
	q := C.GoString(filterQuery)
	if live := tunnel.QueryLiveRules(q); live != nil {
		return marshalJson(live)
	}
	return marshalJson(config.PreviewOfflineRules(C.GoString(profilePath), q))
}

//export setRuleDisabled
func setRuleDisabled(index C.int, disabled C.int) C.int {
	if tunnel.SetRuleDisabled(int(index), disabled != 0) {
		return 1
	}
	return 0
}

//export matchRule
func matchRule(target C.c_string, network C.c_string, port C.int, profilePath C.c_string) *C.char {
	t := C.GoString(target)
	n := C.GoString(network)
	p := int(port)
	if live := tunnel.MatchLiveRules(t, n, p); live != nil {
		return marshalJson(live)
	}
	return marshalJson(config.MatchOfflineRules(C.GoString(profilePath), t, n, p))
}

//export querySelectableNodes
func querySelectableNodes(profilePath C.c_string) *C.char {
	customNames, chainNames := config.CustomAndChainNameSets()
	if live := tunnel.QueryLiveSelectableNodes(customNames, chainNames); len(live) > 0 {
		return marshalJson(live)
	}
	return marshalJson(config.QueryOfflineSelectableNodes(C.GoString(profilePath)))
}
