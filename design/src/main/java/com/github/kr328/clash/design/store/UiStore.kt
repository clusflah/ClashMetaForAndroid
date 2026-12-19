package com.github.kr328.clash.design.store

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.github.kr328.clash.common.store.Store
import com.github.kr328.clash.common.store.asStoreProvider
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.design.model.AppInfoSort
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.util.TvCompat

class UiStore(context: Context) {
    private val store = Store(
        context
            .getSharedPreferences(PREFERENCE_NAME, Context.MODE_PRIVATE)
            .asStoreProvider()
    )

    var enableVpn: Boolean by store.boolean(
        key = "enable_vpn",
        defaultValue = true
    )

    var darkMode: DarkMode by store.enum(
        key = "dark_mode",
        defaultValue = if (TvCompat.isTelevision(context)) DarkMode.ForceDark else DarkMode.Auto,
        values = DarkMode.values()
    )

    // "small" (0.85), "default" (1.0), "large" (1.15), "xlarge" (1.3)
    var fontScalePreset: String by store.string(
        key = "font_scale_preset",
        defaultValue = "default"
    )

    // "system", "zh-CN", "zh-TW", "en"
    var appLanguage: String by store.string(
        key = "app_language",
        defaultValue = "system"
    )

    var hideAppIcon: Boolean by store.boolean(
        key = "hide_app_icon",
        defaultValue = context.packageManager.getComponentEnabledSetting(context.mainActivityAlias)
            .let { state ->
                state != PackageManager.COMPONENT_ENABLED_STATE_ENABLED &&
                        state != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            },
    )

    var hideFromRecents: Boolean by store.boolean(
        key = "hide_from_recents",
        defaultValue = false,
    )

    var proxyExcludeNotSelectable by store.boolean(
        key = "proxy_exclude_not_selectable",
        defaultValue = false,
    )

    var proxyHideTimeout by store.boolean(
        key = "proxy_hide_timeout",
        defaultValue = false,
    )

    var proxyFavorites by store.stringSet(
        key = "proxy_favorites",
        defaultValue = emptySet(),
    )

    var proxyLine: Int by store.int(
        key = "proxy_line",
        defaultValue = 2
    )

    var proxySort: ProxySort by store.enum(
        key = "proxy_sort",
        defaultValue = ProxySort.Default,
        values = ProxySort.values()
    )

    var proxyLastGroup: String by store.string(
        key = "proxy_last_group",
        defaultValue = ""
    )

    var accessControlSort: AppInfoSort by store.enum(
        key = "access_control_sort",
        defaultValue = AppInfoSort.Label,
        values = AppInfoSort.values(),
    )

    var accessControlReverse: Boolean by store.boolean(
        key = "access_control_reverse",
        defaultValue = false
    )

    var accessControlSystemApp: Boolean by store.boolean(
        key = "access_control_system_app",
        defaultValue = false,
    )

    // WebDAV Sync config
    var webDavUrl: String by store.string(
        key = "webdav_url",
        defaultValue = ""
    )

    var webDavUsername: String by store.string(
        key = "webdav_username",
        defaultValue = ""
    )

    private var webDavPasswordRaw: String by store.string(
        key = "webdav_password",
        defaultValue = ""
    )

    var webDavPassword: String
        get() = SecretPrefCipher.decrypt(webDavPasswordRaw)
        set(value) {
            webDavPasswordRaw = if (value.isEmpty()) "" else SecretPrefCipher.encrypt(value)
        }

    var webDavRemoteDir: String by store.string(
        key = "webdav_remote_dir",
        defaultValue = "cmfa-backups"
    )

    // AI Diagnostics (OpenAI-compatible endpoint) config
    var aiBaseUrl: String by store.string(
        key = "ai_base_url",
        defaultValue = ""
    )

    private var aiApiKeyRaw: String by store.string(
        key = "ai_api_key",
        defaultValue = ""
    )

    var aiApiKey: String
        get() = SecretPrefCipher.decrypt(aiApiKeyRaw)
        set(value) {
            aiApiKeyRaw = if (value.isEmpty()) "" else SecretPrefCipher.encrypt(value)
        }

    var aiModel: String by store.string(
        key = "ai_model",
        defaultValue = ""
    )

    // "auto" = smart anti-deadlock fallback, "direct" = bypass VPN physical network, "proxy" = follow system/VPN
    var aiRouteMode: String by store.string(
        key = "ai_route_mode",
        defaultValue = "auto"
    )

    var aiSanitizeStrict: Boolean by store.boolean(
        key = "ai_sanitize_strict",
        defaultValue = true
    )

    var aiEnableTools: Boolean by store.boolean(
        key = "ai_enable_tools",
        defaultValue = true
    )

    private var aiProviderProfilesJsonRaw: String by store.string(
        key = "ai_provider_profiles_json",
        defaultValue = "{}"
    )

    var aiProviderProfilesJson: String
        get() = SecretPrefCipher.decrypt(aiProviderProfilesJsonRaw).ifBlank { "{}" }
        set(value) {
            aiProviderProfilesJsonRaw = if (value.isBlank() || value == "{}") "{}" else SecretPrefCipher.encrypt(value)
        }

    var tvAdbLastEndpoint: String by store.string(
        key = "tv_adb_last_endpoint",
        defaultValue = ""
    )

    fun fontScaleMultiplier(): Float = when (fontScalePreset) {
        "small" -> 0.85f
        "large" -> 1.15f
        "xlarge" -> 1.30f
        else -> 1.0f
    }

    companion object {
        private const val PREFERENCE_NAME = "ui"

        val Context.mainActivityAlias: ComponentName
            get() = ComponentName(this, "com.github.kr328.clash.MainActivityAlias")
    }
}
