package com.github.kr328.clash.common.constants

import com.github.kr328.clash.common.util.packageName

object Intents {
    // Public
    val ACTION_PROVIDE_URL = "$packageName.action.PROVIDE_URL"
    val ACTION_START_CLASH = "$packageName.action.START_CLASH"
    val ACTION_STOP_CLASH = "$packageName.action.STOP_CLASH"
    val ACTION_TOGGLE_CLASH = "$packageName.action.TOGGLE_CLASH"

    const val EXTRA_NAME = "name"

    // Self
    val ACTION_SERVICE_RECREATED = "$packageName.intent.action.CLASH_RECREATED"
    val ACTION_CLASH_STARTED = "$packageName.intent.action.CLASH_STARTED"
    val ACTION_CLASH_STOPPED = "$packageName.intent.action.CLASH_STOPPED"
    val ACTION_CLASH_REQUEST_STOP = "$packageName.intent.action.CLASH_REQUEST_STOP"
    val ACTION_PROFILE_CHANGED = "$packageName.intent.action.PROFILE_CHANGED"
    val ACTION_PROFILE_UPDATE_COMPLETED = "$packageName.intent.action.PROFILE_UPDATE_COMPLETED"
    val ACTION_PROFILE_UPDATE_FAILED = "$packageName.intent.action.PROFILE_UPDATE_FAILED"
    val ACTION_PROFILE_REQUEST_UPDATE = "$packageName.intent.action.REQUEST_UPDATE"
    val ACTION_PROFILE_SCHEDULE_UPDATES = "$packageName.intent.action.SCHEDULE_UPDATES"
    val ACTION_PROFILE_LOADED = "$packageName.intent.action.PROFILE_LOADED"
    val ACTION_OVERRIDE_CHANGED = "$packageName.intent.action.OVERRIDE_CHANGED"

    // HUD Notification & Quick Shortcuts Actions
    val ACTION_HUD_SET_MODE = "$packageName.intent.action.HUD_SET_MODE"
    val ACTION_HUD_CYCLE_NODE = "$packageName.intent.action.HUD_CYCLE_NODE"
    val ACTION_HUD_CUT_CONNECTIONS = "$packageName.intent.action.HUD_CUT_CONNECTIONS"
    val ACTION_HUD_TOGGLE_LOGCAT = "$packageName.intent.action.HUD_TOGGLE_LOGCAT"
    val ACTION_HUD_STOP_LOGCAT = "$packageName.intent.action.HUD_STOP_LOGCAT"
    val ACTION_HUD_REFRESH = "$packageName.intent.action.HUD_REFRESH"
    val ACTION_LOGCAT_STATE_CHANGED = "$packageName.intent.action.LOGCAT_STATE_CHANGED"
    val ACTION_QUICK_HUD_OVERLAY_CLOSE = "$packageName.intent.action.QUICK_HUD_OVERLAY_CLOSE"
    val ACTION_QUICK_HUD_OVERLAY_TOGGLE_MINI = "$packageName.intent.action.QUICK_HUD_OVERLAY_TOGGLE_MINI"
    val ACTION_QUICK_HUD_OVERLAY_TOGGLE = "$packageName.intent.action.QUICK_HUD_OVERLAY_TOGGLE"
    val ACTION_QUICK_HUD_OVERLAY_REBIND_A11Y = "$packageName.intent.action.QUICK_HUD_OVERLAY_REBIND_A11Y"

    const val EXTRA_STOP_REASON = "stop_reason"
    const val EXTRA_UUID = "uuid"
    const val EXTRA_FAIL_REASON = "fail_reason"
    const val EXTRA_HUD_MODE = "hud_mode"
    const val EXTRA_QUICK_HUD_TAB = "quick_hud_tab"
    const val EXTRA_QUICK_HUD_FORCE_DIALOG = "quick_hud_force_dialog"
    const val EXTRA_QUICK_HUD_INTERACTIVE_FOCUS = "quick_hud_interactive_focus"
    const val EXTRA_LOGCAT_RUNNING = "logcat_running"
}