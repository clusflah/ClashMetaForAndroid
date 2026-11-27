package com.github.kr328.clash.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.ui.HudDialogs

object LinkOpener {
    fun openUrl(context: Context, url: String, title: CharSequence? = null) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        if (!TvCompat.isTelevision(context)) {
            val opened = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (opened) return
        }

        val canOpenBrowser = runCatching {
            intent.resolveActivity(context.packageManager) != null
        }.getOrDefault(false)

        // On Android TV (often lacking a usable browser) or when no browser is installed,
        // show a futuristic HUD QR dialog with copy / browser options.
        HudDialogs.showUrlQrDialog(context, url, title, canOpenBrowser, intent)
    }
}
