package com.github.kr328.clash.remote

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.service.RemoteService
import com.github.kr328.clash.service.remote.IRemoteService
import com.github.kr328.clash.service.remote.unwrap
import com.github.kr328.clash.util.ApplicationObserver
import com.github.kr328.clash.util.unbindServiceSilent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class Service(private val context: Application, val crashed: () -> Unit) {
    val remote = Resource<IRemoteService>()

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wantBound = false
    private var activeConnection: ServiceConnection? = null
    private var activeBinder: IBinder? = null
    private var lastBindAttemptAt = 0L
    private var rapidCrashCount = 0
    private var lastDisconnectedAt = 0L

    private val rebindRunnable = Runnable {
        rebindIfStalled(1500L)
    }

    private fun isBinderHealthyLocked(): Boolean {
        val b = activeBinder ?: return false
        return b.isBinderAlive && runCatching { b.pingBinder() }.getOrDefault(false) && remote.peek() != null
    }

    fun isHealthy(): Boolean = synchronized(lock) {
        isBinderHealthyLocked()
    }

    fun bind() {
        var needBind = false
        synchronized(lock) {
            wantBound = true
            if (activeConnection == null || (activeBinder != null && !isBinderHealthyLocked())) {
                needBind = true
            }
        }
        if (needBind) {
            forceRebind()
        }
    }

    fun ensureBound() {
        val needRebind = synchronized(lock) {
            wantBound = true
            activeConnection == null || (activeBinder != null && !isBinderHealthyLocked())
        }
        if (needRebind) {
            forceRebind()
        } else {
            val pendingConnect = synchronized(lock) { wantBound && activeBinder == null }
            if (pendingConnect) {
                rebindIfStalled(1600L)
                mainHandler.removeCallbacks(rebindRunnable)
                mainHandler.postDelayed(rebindRunnable, 1600L)
            }
        }
    }

    /**
     * Replaces an in-flight `bindService()` attempt ONLY if no connection is active, the connected
     * binder is dead, or the in-flight bind has genuinely stalled for at least [minAgeMs].
     * Prevents multiple concurrent UI coroutines from tearing down each other's connecting binder.
     */
    fun rebindIfStalled(minAgeMs: Long = 1500L) {
        val shouldForce = synchronized(lock) {
            if (!wantBound) return
            when {
                activeConnection == null -> true
                activeBinder != null -> !isBinderHealthyLocked()
                else -> (SystemClock.elapsedRealtime() - lastBindAttemptAt) >= minAgeMs
            }
        }
        if (shouldForce) {
            forceRebind()
        }
    }

    fun forceRebind() {
        mainHandler.removeCallbacks(rebindRunnable)
        val oldConn: ServiceConnection?
        val newConn: ServiceConnection
        synchronized(lock) {
            if (!wantBound) return
            oldConn = activeConnection
            activeBinder = null
            remote.set(null)
            newConn = createConnection()
            activeConnection = newConn
            lastBindAttemptAt = SystemClock.elapsedRealtime()
        }

        if (oldConn != null) {
            context.unbindServiceSilent(oldConn)
        }

        // Wake the :background process via ContentProvider first so OEM process freezers
        // (ColorOS Hans / MIUI / Vivo) unfreeze :background before bindService arrives.
        Global.launch(Dispatchers.IO) {
            runCatching { StatusClient(context).currentProfile() }
        }

        val flags = Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
        val ok = try {
            context.bindService(RemoteService::class.intent, newConn, flags)
        } catch (e: Exception) {
            Log.w("bindService(RemoteService) threw: ${e.message}", e)
            false
        }

        if (!ok) {
            context.unbindServiceSilent(newConn)
            val retry = synchronized(lock) {
                if (activeConnection === newConn) {
                    activeConnection = null
                }
                wantBound
            }
            if (retry) {
                mainHandler.postDelayed(rebindRunnable, 600L)
            }
        }
    }

    fun unbind() {
        mainHandler.removeCallbacks(rebindRunnable)
        val oldConn = synchronized(lock) {
            wantBound = false
            activeBinder = null
            val c = activeConnection
            activeConnection = null
            c
        }
        if (oldConn != null) {
            context.unbindServiceSilent(oldConn)
        }
        remote.set(null)
    }

    private fun createConnection(): ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder) {
            val accepted = synchronized(lock) {
                if (!wantBound || activeConnection !== this) {
                    false
                } else {
                    activeBinder = service
                    rapidCrashCount = 0
                    true
                }
            }
            if (!accepted) {
                context.unbindServiceSilent(this)
                return
            }

            runCatching {
                service.linkToDeath({
                    handleConnectionLost(this, "Binder died")
                }, 0)
            }
            remote.set(service.unwrap(IRemoteService::class))
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            handleConnectionLost(this, "RemoteService disconnected")
        }

        override fun onBindingDied(name: ComponentName?) {
            handleConnectionLost(this, "RemoteService binding died", mustReplaceConnection = true)
        }

        override fun onNullBinding(name: ComponentName?) {
            handleConnectionLost(this, "RemoteService null binding", mustReplaceConnection = true)
        }
    }

    private fun handleConnectionLost(
        conn: ServiceConnection,
        reason: String,
        mustReplaceConnection: Boolean = false,
    ) {
        var shouldNotifyCrash = false
        var shouldScheduleRebind = false
        synchronized(lock) {
            if (activeConnection !== conn) return
            activeBinder = null
            remote.set(null)
            if (mustReplaceConnection) {
                activeConnection = null
            }

            val now = System.currentTimeMillis()
            if (now - lastDisconnectedAt < TOGGLE_CRASHED_INTERVAL) {
                rapidCrashCount++
            } else {
                rapidCrashCount = 1
            }
            lastDisconnectedAt = now

            if (rapidCrashCount >= 3 && ApplicationObserver.isAppVisible) {
                rapidCrashCount = 0
                shouldNotifyCrash = true
            } else if (wantBound) {
                shouldScheduleRebind = true
            }
        }

        if (mustReplaceConnection) {
            context.unbindServiceSilent(conn)
        }
        Log.w("$reason (rebind=$shouldScheduleRebind)")

        if (shouldNotifyCrash) {
            unbind()
            crashed()
        } else if (shouldScheduleRebind) {
            mainHandler.removeCallbacks(rebindRunnable)
            mainHandler.postDelayed(rebindRunnable, 250L)
        }
    }

    companion object {
        private val TOGGLE_CRASHED_INTERVAL = TimeUnit.SECONDS.toMillis(10)
    }
}