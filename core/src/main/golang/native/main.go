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
func setMemoryLimit(limitBytes C.int64_t) {
	limit := int64(limitBytes)
	if limit > 0 {
		debug.SetMemoryLimit(limit)
		debug.SetGCPercent(50)
		log.Infoln("[APP] applied Go memory limit: %d MiB (GOGC=50)", limit/(1024*1024))
	} else {
		debug.SetMemoryLimit(math.MaxInt64)
		debug.SetGCPercent(100)
		log.Infoln("[APP] restored default Go memory limit (GOGC=100)")
	}
}
