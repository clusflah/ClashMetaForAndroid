package com.github.kr328.clash.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.TypedValue
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.getSystemService
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.TvCompat
import com.github.kr328.clash.design.util.TvFocusController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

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
        // show a QR code dialog with an option to open in local browser if available.
        showUrlQrDialog(context, url, title, canOpenBrowser, intent)
    }

    private fun showUrlQrDialog(
        context: Context,
        url: String,
        title: CharSequence?,
        canOpenBrowser: Boolean,
        browserIntent: Intent,
    ) {
        val pad = dpInt(context, 20f)
        val qrSize = dpInt(context, 220f)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, dpInt(context, 14f), pad, dpInt(context, 8f))
        }

        val qrView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(qrSize, qrSize).apply {
                bottomMargin = dpInt(context, 12f)
            }
            setBackgroundColor(Color.WHITE)
            setPadding(dpInt(context, 8f), dpInt(context, 8f), dpInt(context, 8f), dpInt(context, 8f))
            setImageBitmap(generateQrBitmap(url))
        }
        container.addView(qrView)

        val urlText = TextView(context).apply {
            text = url
            gravity = Gravity.CENTER
            textSize = 14f
            setTextIsSelectable(true)
        }
        container.addView(urlText)

        val hintText = TextView(context).apply {
            text = context.getString(R.string.tv_scan_qr_to_open_link)
            gravity = Gravity.CENTER
            textSize = 12f
            alpha = 0.72f
            setPadding(0, dpInt(context, 8f), 0, 0)
        }
        container.addView(hintText)

        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(title ?: context.getString(R.string.tv_github_repo))
            .setView(container)
            .setNegativeButton(R.string.close, null)
            .setNeutralButton(R.string.copy_link) { _, _ ->
                context.getSystemService<ClipboardManager>()?.setPrimaryClip(
                    ClipData.newPlainText("url", url)
                )
                Toast.makeText(context, R.string.tv_link_copied, Toast.LENGTH_SHORT).show()
            }

        if (canOpenBrowser) {
            builder.setPositiveButton(R.string.tv_open_in_browser) { _, _ ->
                runCatching { context.startActivity(browserIntent) }
            }
        }

        val dialog = builder.show()
        TvFocusController.enhanceShownDialog(dialog)
    }

    private fun generateQrBitmap(content: String): Bitmap? {
        return try {
            val size = 480
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 1
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
            val pixels = IntArray(matrix.width * matrix.height) { i ->
                if (matrix[i % matrix.width, i / matrix.width]) Color.BLACK else Color.WHITE
            }
            Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            null
        }
    }

    private fun dpInt(context: Context, dp: Float): Int {
        return (TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp,
            context.resources.displayMetrics
        ) + 0.5f).toInt()
    }
}
