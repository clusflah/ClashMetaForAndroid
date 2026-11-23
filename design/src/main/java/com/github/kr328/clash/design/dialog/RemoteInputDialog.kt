package com.github.kr328.clash.design.dialog

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.util.TvFocusController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RemoteInputDialog(
    private val context: Context,
    private val titleText: CharSequence,
    private val subtitleText: CharSequence,
    private val onRefreshIpRequested: () -> List<String>,
    private val onDismissed: () -> Unit,
) {
    private var dialog: AlertDialog? = null
    private var qrImage: ImageView? = null
    private var urlText: TextView? = null
    private var statusText: TextView? = null
    private var ipGroup: LinearLayout? = null

    private var currentPort: Int = 0
    private var currentIps: List<String> = emptyList()
    private var selectedIpIndex: Int = 0

    suspend fun show(port: Int, ips: List<String>, initialStatus: CharSequence) {
        currentPort = port
        currentIps = ips
        selectedIpIndex = 0

        val rootView = withContext(Dispatchers.Main) {
            LayoutInflater.from(context).inflate(R.layout.dialog_remote_input, null, false)
        }

        qrImage = rootView.findViewById(R.id.qr_image)
        urlText = rootView.findViewById(R.id.tv_url)
        statusText = rootView.findViewById(R.id.tv_status)
        ipGroup = rootView.findViewById(R.id.ip_selector_group)
        val titleView = rootView.findViewById<TextView>(R.id.tv_title)
        val subtitleView = rootView.findViewById<TextView>(R.id.tv_subtitle)
        val refreshBtn = rootView.findViewById<Button>(R.id.btn_refresh_ip)
        val closeBtn = rootView.findViewById<Button>(R.id.btn_close)

        withContext(Dispatchers.Main) {
            titleView.text = titleText
            subtitleView.text = subtitleText
            statusText?.text = initialStatus

            refreshBtn.setOnClickListener {
                val refreshed = onRefreshIpRequested()
                currentIps = refreshed
                selectedIpIndex = 0
                rebuildIpChips()
                renderSelectedAddressAsync()
            }

            closeBtn.setOnClickListener {
                dismiss()
            }

            val created = MaterialAlertDialogBuilder(context)
                .setView(rootView)
                .setCancelable(true)
                .setOnDismissListener {
                    onDismissed()
                }
                .create()

            created.show()
            TvFocusController.enhanceShownDialog(created)

            val displayMetrics = context.resources.displayMetrics
            val maxWidth = (displayMetrics.widthPixels * 0.88f).toInt()
                .coerceAtMost(dpInt(760f))
            created.window?.setLayout(maxWidth, ViewGroup.LayoutParams.WRAP_CONTENT)

            dialog = created
            rebuildIpChips()
            closeBtn.requestFocus()
        }

        updateSelectedAddress()
    }

    fun updateStatus(message: CharSequence, highlightSuccess: Boolean = false, highlightError: Boolean = false) {
        val view = statusText ?: return
        view.post {
            view.text = message
            when {
                highlightSuccess -> view.setTextColor(Color.parseColor("#16A34A"))
                highlightError -> view.setTextColor(Color.parseColor("#DC2626"))
            }
        }
    }

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
    }

    private fun rebuildIpChips() {
        val container = ipGroup ?: return
        container.removeAllViews()
        if (currentIps.size <= 1) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        currentIps.forEachIndexed { idx, ip ->
            val btn = Button(context, null, android.R.attr.buttonStyleSmall).apply {
                text = ip
                isAllCaps = false
                isFocusable = true
                isClickable = true
                alpha = if (idx == selectedIpIndex) 1.0f else 0.65f
                gravity = Gravity.CENTER
                setPadding(dpInt(10f), dpInt(4f), dpInt(10f), dpInt(4f))
                setOnClickListener {
                    selectedIpIndex = idx
                    rebuildIpChips()
                    renderSelectedAddressAsync()
                }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dpInt(8f)
            }
            container.addView(btn, lp)
        }
    }

    private fun renderSelectedAddressAsync() {
        val ip = currentIps.getOrNull(selectedIpIndex)
        if (ip == null || currentPort <= 0) {
            urlText?.text = context.getString(R.string.remote_input_no_lan_ip)
            qrImage?.setImageBitmap(null)
            return
        }
        val url = "http://$ip:$currentPort"
        urlText?.text = url
        Thread {
            val bmp = generateQrBitmap(url)
            qrImage?.post {
                qrImage?.setImageBitmap(bmp)
            }
        }.start()
    }

    private suspend fun updateSelectedAddress() {
        val ip = currentIps.getOrNull(selectedIpIndex)
        if (ip == null || currentPort <= 0) {
            withContext(Dispatchers.Main) {
                urlText?.text = context.getString(R.string.remote_input_no_lan_ip)
                qrImage?.setImageBitmap(null)
            }
            return
        }
        val url = "http://$ip:$currentPort"
        val bmp = withContext(Dispatchers.Default) {
            generateQrBitmap(url)
        }
        withContext(Dispatchers.Main) {
            urlText?.text = url
            qrImage?.setImageBitmap(bmp)
        }
    }

    private fun generateQrBitmap(content: String): Bitmap? {
        return try {
            val size = 560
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

    private fun dpInt(value: Float): Int {
        return (TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        ) + 0.5f).toInt()
    }
}
