package main

/*
#cgo LDFLAGS: -llog

#include "bridge.h"
*/
import "C"

import (
	"math"
	"runtime"
	"runtime/debug"

	"cfa/native/config"
	"cfa/native/delegate"
	"cfa/native/tunnel"

	"github.com/metacubex/mihomo/log"
)

func main() {
	panic("Stub!")
}

//export coreInit
func coreInit(home, versionName, gitVersion C.c_string, sdkVersion C.int) {
	h := C.GoString(home)
	v := C.GoString(versionName)
	g := C.GoString(gitVersion)
	s := int(sdkVersion)

	delegate.Init(h, v, g, s)

	reset()
}

//export reset
func reset() {
	config.LoadDefault()
	tunnel.ResetStatistic()
	tunnel.ResetTcpDelays()
	tunnel.CloseAllConnections()

	runtime.GC()
	debug.FreeOSMemory()
}

//export forceGc
func forceGc() {
	go func() {
		log.Infoln("[APP] request force GC")

		runtime.GC()
		debug.FreeOSMemory()
	}()
}

//export setMemoryLimit
func setMemoryLimit(limitBytes C.int64_t, gcPercent C.int) {
	limit := int64(limitBytes)
	gc := int(gcPercent)
	if limit > 0 {
		if gc <= 0 {
			gc = 50
		}
		debug.SetMemoryLimit(limit)
		debug.SetGCPercent(gc)
		log.Infoln("[APP] applied Go memory limit: %d MiB (GOGC=%d)", limit/(1024*1024), gc)
	} else {
		if gc <= 0 {
			gc = 100
		}
		debug.SetMemoryLimit(math.MaxInt64)
		debug.SetGCPercent(gc)
		log.Infoln("[APP] restored Go memory limit to unlimited (GOGC=%d)", gc)
	}
}

//export setDelayTestConfig
func setDelayTestConfig(mode, rawUrl C.c_string) {
	tunnel.ApplyDelayTestConfig(C.GoString(mode), C.GoString(rawUrl))
}
