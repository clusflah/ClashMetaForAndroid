package com.github.kr328.clash

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.github.kr328.clash.common.compat.startForegroundServiceCompat
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.service.ClashService
import com.github.kr328.clash.service.StatusProvider
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.util.StartClashResult
import com.github.kr328.clash.util.startClashServiceChecked

class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val store = ServiceStore(context)
                val shouldStart = StatusProvider.shouldStartClashOnBoot ||
                    (store.startOnBoot && store.activeProfile != null)
                if (!shouldStart) return

                when (val result = context.startClashServiceChecked()) {
                    StartClashResult.Started -> Unit
                    is StartClashResult.NeedsVpnConsent -> {
                        Log.w("Boot auto-start requires VPN consent; falling back to pure proxy ClashService")
                        runCatching {
                            context.startForegroundServiceCompat(ClashService::class.intent)
                        }
                    }
                    is StartClashResult.VpnUnsupported -> {
                        Log.w("Boot auto-start VPN unsupported; falling back to pure proxy ClashService")
                        runCatching {
                            context.startForegroundServiceCompat(ClashService::class.intent)
                        }
                    }
                }
            }
        }
    }
}
