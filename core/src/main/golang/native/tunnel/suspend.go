package tunnel

import (
	"runtime"
	"runtime/debug"
	"sync"
	"sync/atomic"
	"time"

	"github.com/metacubex/mihomo/log"
)

var (
	screenSuspended atomic.Bool
	suspendMu       sync.Mutex
	suspendTimer    *time.Timer
)

func IsSuspended() bool {
	return screenSuspended.Load()
}

func Suspend(s bool) {
	// WARNING: never call core's Tunnel.OnSuspend/OnRunning here,
	// because that stops processing new incoming connections while screen is locked.
	// Instead, record screen-off state to throttle periodic background health checks
	// and release idle Go heap pages after a short debounce to prevent LMK kills.
	screenSuspended.Store(s)

	suspendMu.Lock()
	defer suspendMu.Unlock()

	if suspendTimer != nil {
		suspendTimer.Stop()
		suspendTimer = nil
	}

	if s {
		suspendTimer = time.AfterFunc(20*time.Second, func() {
			if screenSuspended.Load() {
				log.Debugln("[APP] screen-off power saving: releasing unused Go memory")
				runtime.GC()
				debug.FreeOSMemory()
			}
		})
	}
}
