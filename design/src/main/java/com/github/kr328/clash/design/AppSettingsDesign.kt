package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import com.github.kr328.clash.design.databinding.DesignSettingsCommonBinding
import com.github.kr328.clash.design.model.Behavior
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.preference.*
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.bindAppBarElevation
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.root
import com.github.kr328.clash.service.store.ServiceStore

class AppSettingsDesign(
    context: Context,
    uiStore: UiStore,
    srvStore: ServiceStore,
    behavior: Behavior,
    running: Boolean,
    onHideIconChange: (hide: Boolean) -> Unit,
) : Design<AppSettingsDesign.Request>(context) {
    enum class Request {
        ReCreateAllActivities,
        CheckUpdate,
        OpenGithub,
    }

    private val binding = DesignSettingsCommonBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    init {
        binding.surface = surface

        binding.activityBarLayout.applyFrom(context)

        binding.scrollRoot.bindAppBarElevation(binding.activityBarLayout)

        val screen = preferenceScreen(context) {
            category(R.string.behavior)

            switch(
                value = behavior::autoRestart,
                icon = R.drawable.ic_baseline_restore,
                title = R.string.auto_restart,
                summary = R.string.allow_clash_auto_restart,
            )

            category(R.string.interface_)

            selectableList(
                value = uiStore::darkMode,
                values = DarkMode.values(),
                valuesText = arrayOf(
                    R.string.follow_system_android_10,
                    R.string.always_light,
                    R.string.always_dark
                ),
                icon = R.drawable.ic_baseline_brightness_4,
                title = R.string.dark_mode
            ) {
                listener = OnChangedListener {
                    requests.trySend(Request.ReCreateAllActivities)
                }
            }

            selectableList(
                value = uiStore::fontScalePreset,
                values = arrayOf("small", "default", "large", "xlarge"),
                valuesText = arrayOf(
                    R.string.opt_font_small,
                    R.string.opt_font_default,
                    R.string.opt_font_large,
                    R.string.opt_font_xlarge,
                ),
                icon = R.drawable.ic_outline_article,
                title = R.string.opt_font_scale
            ) {
                listener = OnChangedListener {
                    requests.trySend(Request.ReCreateAllActivities)
                }
            }

            selectableList(
                value = uiStore::appLanguage,
                values = arrayOf("system", "zh-CN", "zh-TW", "en"),
                valuesText = arrayOf(
                    R.string.opt_lang_system,
                    R.string.opt_lang_zh_cn,
                    R.string.opt_lang_zh_tw,
                    R.string.opt_lang_en,
                ),
                icon = R.drawable.ic_baseline_extension,
                title = R.string.opt_language
            ) {
                listener = OnChangedListener {
                    requests.trySend(Request.ReCreateAllActivities)
                }
            }

            switch(
                value = uiStore::hideAppIcon,
                icon = R.drawable.ic_baseline_hide,
                title = R.string.hide_app_icon_title,
                summary = R.string.hide_app_icon_desc,
            ) {
                listener = OnChangedListener {
                    onHideIconChange(uiStore::hideAppIcon.get())
                }
            }

            switch(
                value = uiStore::hideFromRecents,
                icon = R.drawable.ic_baseline_stack,
                title = R.string.hide_from_recents_title,
                summary = R.string.hide_from_recents_desc,
            ) {
                listener = OnChangedListener {
                    requests.trySend(Request.ReCreateAllActivities)
                }
            }

            category(R.string.opt_runtime_tuning)

            switch(
                value = srvStore::dynamicNotification,
                icon = R.drawable.ic_baseline_domain,
                title = R.string.show_traffic,
                summary = R.string.show_traffic_summary
            ) {
                enabled = !running
            }

            switch(
                value = srvStore::tvLowMemoryMode,
                icon = R.drawable.ic_baseline_flash_on,
                title = R.string.tv_low_memory_mode,
                summary = R.string.tv_low_memory_mode_summary
            ) {
                enabled = !running
            }

            selectableList(
                value = srvStore::goMemoryLimitMb,
                values = arrayOf(-1, 48, 64, 96, 128, 256, 0),
                valuesText = arrayOf(
                    R.string.opt_go_mem_auto,
                    R.string.opt_go_mem_48,
                    R.string.opt_go_mem_64,
                    R.string.opt_go_mem_96,
                    R.string.opt_go_mem_128,
                    R.string.opt_go_mem_256,
                    R.string.opt_go_mem_unlimited,
                ),
                icon = R.drawable.ic_baseline_settings,
                title = R.string.opt_go_mem_limit
            ) {
                enabled = !running
            }

            selectableList(
                value = srvStore::goGcPercent,
                values = arrayOf(30, 50, 75, 100),
                valuesText = arrayOf(
                    R.string.opt_go_gc_30,
                    R.string.opt_go_gc_50,
                    R.string.opt_go_gc_75,
                    R.string.opt_go_gc_100,
                ),
                icon = R.drawable.ic_baseline_sync,
                title = R.string.opt_go_gc_percent
            ) {
                enabled = !running
            }

            switch(
                value = srvStore::preferMrsBinary,
                icon = R.drawable.ic_outline_inbox,
                title = R.string.opt_prefer_mrs,
                summary = R.string.opt_prefer_mrs_summary
            ) {
                enabled = !running
            }

            selectableList(
                value = srvStore::backgroundProviderUpdateHours,
                values = arrayOf(0, 6, 12, 24, 72),
                valuesText = arrayOf(
                    R.string.opt_provider_auto_off,
                    R.string.opt_provider_auto_6h,
                    R.string.opt_provider_auto_12h,
                    R.string.opt_provider_auto_24h,
                    R.string.opt_provider_auto_72h,
                ),
                icon = R.drawable.ic_outline_update,
                title = R.string.opt_provider_auto_update
            )

            category(R.string.about)

            clickable(
                icon = R.drawable.ic_baseline_update,
                title = R.string.tv_check_update,
                summary = R.string.tv_check_update_summary,
            ) {
                clicked {
                    requests.trySend(Request.CheckUpdate)
                }
            }

            clickable(
                icon = R.drawable.ic_baseline_info,
                title = R.string.tv_github_repo,
                summary = R.string.tv_github_repo_url,
            ) {
                clicked {
                    requests.trySend(Request.OpenGithub)
                }
            }
        }

        binding.content.addView(screen.root)
    }
}
