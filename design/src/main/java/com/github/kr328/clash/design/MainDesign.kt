package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficTotal
import com.github.kr328.clash.design.databinding.DesignAboutBinding
import com.github.kr328.clash.design.databinding.DesignMainBinding
import com.github.kr328.clash.design.util.TvFocusController
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainDesign(context: Context) : Design<MainDesign.Request>(context) {
    enum class Request {
        ToggleStatus,
        OpenProxy,
        OpenProfiles,
        OpenProviders,
        OpenLogs,
        OpenSettings,
        OpenHelp,
        OpenAbout,
        OpenRemoteControl,
    }

    private val binding = DesignMainBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    suspend fun setProfileName(name: String?) {
        withContext(Dispatchers.Main) {
            binding.profileName = name
        }
    }

    suspend fun setClashRunning(running: Boolean) {
        withContext(Dispatchers.Main) {
            binding.clashRunning = running
        }
    }

    suspend fun setPureProxyEndpoint(endpoint: String?) {
        withContext(Dispatchers.Main) {
            binding.pureProxyEndpoint = endpoint
        }
    }

    suspend fun setForwarded(value: Long) {
        withContext(Dispatchers.Main) {
            binding.forwarded = value.trafficTotal()
        }
    }

    suspend fun setMode(mode: TunnelState.Mode) {
        withContext(Dispatchers.Main) {
            binding.mode = when (mode) {
                TunnelState.Mode.Direct -> context.getString(R.string.direct_mode)
                TunnelState.Mode.Global -> context.getString(R.string.global_mode)
                TunnelState.Mode.Rule -> context.getString(R.string.rule_mode)
                else -> context.getString(R.string.rule_mode)
            }
        }
    }

    suspend fun setHasProviders(has: Boolean) {
        withContext(Dispatchers.Main) {
            binding.hasProviders = has
        }
    }

    suspend fun showAbout(
        versionName: String,
        onCheckUpdate: () -> Unit = {},
        onOpenGithub: () -> Unit = {},
    ) {
        withContext(Dispatchers.Main) {
            val binding = DesignAboutBinding.inflate(context.layoutInflater).apply {
                this.versionName = versionName
            }

            val dialog = AlertDialog.Builder(context)
                .setView(binding.root)
                .show()
            binding.btnCheckUpdate.setOnClickListener {
                dialog.dismiss()
                onCheckUpdate()
            }
            binding.btnOpenGithub.setOnClickListener {
                dialog.dismiss()
                onOpenGithub()
            }
            TvFocusController.enhanceShownDialog(dialog)
        }
    }

    suspend fun showPureProxyFallbackDialog(
        defaultPort: Int,
        onConfirmPureProxy: () -> Unit,
    ) {
        withContext(Dispatchers.Main) {
            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle(R.string.tv_vpn_unsupported_title)
                .setMessage(context.getString(R.string.tv_vpn_unsupported_message, defaultPort))
                .setPositiveButton(context.getString(R.string.tv_switch_pure_proxy, defaultPort)) { _, _ ->
                    onConfirmPureProxy()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            TvFocusController.enhanceShownDialog(dialog)
        }
    }

    init {
        binding.self = this

        binding.colorClashStarted = context.resolveThemedColor(com.google.android.material.R.attr.colorPrimary)
        binding.colorClashStopped = context.resolveThemedColor(R.attr.colorClashStopped)
    }

    fun request(request: Request) {
        requests.trySend(request)
    }
}
