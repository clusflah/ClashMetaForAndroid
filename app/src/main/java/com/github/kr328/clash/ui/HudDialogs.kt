package com.github.kr328.clash.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.getSystemService
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.theme.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shared futuristic HUD modal surface matching Route A (Dark Deep-Space Glass)
 * and Route B (Light Cold-Silver Dot-Matrix Industrial HUD).
 */
@Composable
fun HudDialogCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    accentColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val resolvedAccent = accentColor ?: if (ext.isDark) ext.accentCyan else ext.techAccent
    val surfaceColor = if (ext.isDark) Color(0xFF0E1525) else Color(0xFFF3F6FB)
    val borderBrush = Brush.linearGradient(
        colors = listOf(
            resolvedAccent.copy(alpha = if (ext.isDark) 0.56f else 0.45f),
            ext.accentViolet.copy(alpha = if (ext.isDark) 0.28f else 0.20f),
            ext.borderHighlightEnd,
        )
    )

    val dotMatrixBrush = rememberHudDotMatrixBrush(
        isDark = ext.isDark,
        darkStepDp = 24.dp,
        lightStepDp = 18.dp,
        darkRadiusDp = 0.75.dp,
        lightRadiusDp = 0.75.dp,
        darkAlpha = 0.03f,
        lightAlpha = 0.07f,
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(surfaceColor)
            .border(BorderStroke(1.dp, borderBrush), shape)
            .hudCornerReticles(
                color = resolvedAccent.copy(alpha = if (ext.isDark) 0.62f else 0.48f),
                cornerRadius = cornerRadius,
                tailLength = 7.dp,
                strokeWidth = 1.4.dp,
            )
    ) {
        // Subtle ambient top glow + hardware-tiled dot matrix matching HudBackground
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        resolvedAccent.copy(alpha = if (ext.isDark) 0.14f else 0.09f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.16f, h * 0.04f),
                    radius = w * 0.82f
                ),
                radius = w * 0.82f,
                center = Offset(w * 0.16f, h * 0.04f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ext.accentViolet.copy(alpha = if (ext.isDark) 0.10f else 0.06f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.90f, h * 0.18f),
                    radius = w * 0.65f
                ),
                radius = w * 0.65f,
                center = Offset(w * 0.90f, h * 0.18f)
            )
            drawRect(brush = dotMatrixBrush)
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content
        )
    }
}

/**
 * Compose-native HUD dialog wrapper for Compose screens (About, Pure Proxy, etc.).
 */
@Composable
fun HudComposeDialog(
    onDismissRequest: () -> Unit,
    accentColor: Color? = null,
    dismissOnClickOutside: Boolean = true,
    dismissOnBackPress: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnClickOutside = dismissOnClickOutside,
            dismissOnBackPress = dismissOnBackPress,
            usePlatformDefaultWidth = false,
        )
    ) {
        val screenWidth = LocalConfiguration.current.screenWidthDp
        val maxW = if (screenWidth >= 600) 480.dp else 380.dp
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .widthIn(max = maxW)
        ) {
            HudDialogCard(accentColor = accentColor, content = content)
        }
    }
}

@Composable
fun HudModalPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    accentColor: Color? = null,
    focusRequester: FocusRequester? = null,
) {
    val ext = LocalCmfaColors.current
    val fill = accentColor ?: if (ext.isDark) ext.accentCyan else MaterialTheme.colorScheme.primary
    val textColor = if (fill.luminance() > 0.45f) Color(0xFF031720) else Color.White
    val shape = RoundedCornerShape(12.dp)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .clip(shape)
            .background(fill)
            .tvFocusHighlight(12)
            .bouncyClickable(pressedScale = 0.95f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun HudModalSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color? = null,
) {
    val ext = LocalCmfaColors.current
    val shape = RoundedCornerShape(12.dp)
    val contentTint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .clip(shape)
            .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.9f else 0.72f))
            .border(0.9.dp, ext.cardBorder, shape)
            .tvFocusHighlight(12)
            .bouncyClickable(pressedScale = 0.95f, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 10.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentTint,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = contentTint,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Futuristic HUD QR Scanner Bay: keeps a crisp white rounded quiet-zone around dark slate QR
 * modules so every phone camera scans instantaneously in both Light & Dark HUD themes.
 */
@Composable
fun HudQrScannerBay(
    bitmap: Bitmap?,
    size: Dp = 208.dp,
    modifier: Modifier = Modifier,
) {
    val ext = LocalCmfaColors.current
    val outerShape = RoundedCornerShape(20.dp)
    val innerShape = RoundedCornerShape(14.dp)
    val accent = if (ext.isDark) ext.accentCyan else ext.techAccent

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(outerShape)
            .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.92f else 0.65f))
            .border(
                BorderStroke(
                    1.dp,
                    Brush.linearGradient(
                        listOf(accent.copy(alpha = 0.45f), ext.cardBorder)
                    )
                ),
                outerShape
            )
            .hudCornerReticles(
                color = accent.copy(alpha = 0.72f),
                cornerRadius = 20.dp,
                tailLength = 8.dp,
                strokeWidth = 1.6.dp,
            )
            .padding(11.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .clip(innerShape)
                .background(Color.White)
                .padding(8.dp)
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "QR Code",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.WifiOff,
                    contentDescription = null,
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier.size(44.dp)
                )
            }
        }
    }
}

internal fun generateHudQrBitmap(content: String, sizePx: Int = 560): Bitmap? {
    return try {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val fg = AndroidColor.parseColor("#0F172A")
        val bg = AndroidColor.WHITE
        val pixels = IntArray(matrix.width * matrix.height) { i ->
            if (matrix[i % matrix.width, i / matrix.width]) fg else bg
        }
        Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    } catch (_: Exception) {
        null
    }
}

private fun showHudComponentDialog(
    context: Context,
    cancelable: Boolean = true,
    maxWidthPortraitDp: Float = 400f,
    maxWidthLandscapeDp: Float = 700f,
    onDismissed: (() -> Unit)? = null,
    content: @Composable (ComponentDialog) -> Unit,
): ComponentDialog {
    val dialog = ComponentDialog(context)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setCancelable(cancelable)
    dialog.setCanceledOnTouchOutside(cancelable)
    if (onDismissed != null) {
        dialog.setOnDismissListener { onDismissed() }
    }

    val composeView = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            CmfaTheme {
                content(dialog)
            }
        }
    }

    dialog.setContentView(composeView)
    dialog.window?.decorView?.let { decor ->
        decor.setViewTreeLifecycleOwner(dialog)
        decor.setViewTreeSavedStateRegistryOwner(dialog)
        findViewModelStoreOwner(context)?.let { vmOwner ->
            decor.setViewTreeViewModelStoreOwner(vmOwner)
        }
    }

    dialog.show()

    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
        setDimAmount(0.56f)
        setGravity(Gravity.CENTER)
        val dm = context.resources.displayMetrics
        val isWide = dm.widthPixels > dm.heightPixels ||
            (dm.widthPixels / dm.density) >= 580f
        val capDp = if (isWide) maxWidthLandscapeDp else maxWidthPortraitDp
        val capPx = (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, capDp, dm) + 0.5f).toInt()
        val targetW = (dm.widthPixels * 0.90f).toInt().coerceAtMost(capPx)
        setLayout(targetW, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    return dialog
}

private fun findViewModelStoreOwner(context: Context): ViewModelStoreOwner? {
    var cur: Context? = context
    while (cur is ContextWrapper) {
        if (cur is ViewModelStoreOwner) return cur
        cur = cur.baseContext
    }
    return cur as? ViewModelStoreOwner
}

private fun copyUrlWithToast(context: Context, url: String) {
    context.getSystemService<ClipboardManager>()?.setPrimaryClip(
        ClipData.newPlainText("url", url)
    )
    Toast.makeText(context, DesignR.string.tv_link_copied, Toast.LENGTH_SHORT).show()
}

/**
 * Futuristic HUD replacement for RemoteInputDialog ("手机扫码遥控" / "手机端输入").
 */
class HudRemoteInputDialog(
    private val context: Context,
    private val titleText: CharSequence,
    private val subtitleText: CharSequence,
    private val onRefreshIpRequested: () -> List<String>,
    private val onDismissed: () -> Unit,
) {
    private enum class StatusTone { Normal, Success, Error }

    private var dialog: ComponentDialog? = null
    private var currentPort by mutableIntStateOf(0)
    private var currentIps by mutableStateOf<List<String>>(emptyList())
    private var currentAuthToken by mutableStateOf("")
    private var selectedIpIndex by mutableIntStateOf(0)
    private var qrBitmap by mutableStateOf<Bitmap?>(null)
    private var statusMessage by mutableStateOf("")
    private var statusTone by mutableStateOf(StatusTone.Normal)

    suspend fun show(port: Int, ips: List<String>, initialStatus: CharSequence, authToken: String = "") {
        currentPort = port
        currentIps = ips
        currentAuthToken = authToken
        selectedIpIndex = 0
        statusMessage = initialStatus.toString()
        statusTone = StatusTone.Normal

        val initialUrl = buildCurrentUrl()
        qrBitmap = if (initialUrl != null) {
            withContext(Dispatchers.Default) { generateHudQrBitmap(initialUrl) }
        } else {
            null
        }

        withContext(Dispatchers.Main) {
            val created = showHudComponentDialog(
                context = context,
                cancelable = true,
                maxWidthPortraitDp = 396f,
                maxWidthLandscapeDp = 700f,
                onDismissed = onDismissed,
            ) { dlg ->
                RemoteConsoleHudContent(
                    title = titleText.toString(),
                    subtitle = subtitleText.toString(),
                    port = currentPort,
                    ips = currentIps,
                    selectedIndex = selectedIpIndex,
                    url = buildCurrentUrl(),
                    noIpText = context.getString(DesignR.string.remote_input_no_lan_ip),
                    qrBitmap = qrBitmap,
                    statusMessage = statusMessage,
                    statusTone = statusTone,
                    onSelectIp = { idx ->
                        selectedIpIndex = idx
                        refreshQrAsync()
                    },
                    onCopyUrl = { url -> copyUrlWithToast(context, url) },
                    onRefreshIp = {
                        currentIps = onRefreshIpRequested()
                        selectedIpIndex = 0
                        refreshQrAsync()
                    },
                    onClose = { dlg.dismiss() },
                )
            }
            dialog = created
        }
    }

    fun updateStatus(
        message: CharSequence,
        highlightSuccess: Boolean = false,
        highlightError: Boolean = false,
    ) {
        val tone = when {
            highlightSuccess -> StatusTone.Success
            highlightError -> StatusTone.Error
            else -> StatusTone.Normal
        }
        val dlg = dialog
        val decor = dlg?.window?.decorView
        if (decor != null) {
            decor.post {
                statusMessage = message.toString()
                statusTone = tone
            }
        } else {
            statusMessage = message.toString()
            statusTone = tone
        }
    }

    fun dismiss() {
        val d = dialog
        dialog = null
        d?.dismiss()
    }

    private fun buildCurrentUrl(): String? {
        val ip = currentIps.getOrNull(selectedIpIndex)
        if (ip == null || currentPort <= 0) return null
        return if (currentAuthToken.isNotBlank()) {
            "http://$ip:$currentPort/?token=$currentAuthToken"
        } else {
            "http://$ip:$currentPort"
        }
    }

    private fun refreshQrAsync() {
        val url = buildCurrentUrl()
        if (url == null) {
            qrBitmap = null
            return
        }
        Thread {
            val bmp = generateHudQrBitmap(url)
            dialog?.window?.decorView?.post {
                qrBitmap = bmp
            }
        }.start()
    }

    @Composable
    private fun RemoteConsoleHudContent(
        title: String,
        subtitle: String,
        port: Int,
        ips: List<String>,
        selectedIndex: Int,
        url: String?,
        noIpText: String,
        qrBitmap: Bitmap?,
        statusMessage: String,
        statusTone: StatusTone,
        onSelectIp: (Int) -> Unit,
        onCopyUrl: (String) -> Unit,
        onRefreshIp: () -> Unit,
        onClose: () -> Unit,
    ) {
        val ext = LocalCmfaColors.current
        val isWide = LocalConfiguration.current.screenWidthDp >= 560
        val closeFocus = remember { FocusRequester() }

        LaunchedEffect(Unit) {
            runCatching { closeFocus.requestFocus() }
        }

        val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
        val statusColor by animateColorAsState(
            targetValue = when (statusTone) {
                StatusTone.Success -> ext.success
                StatusTone.Error -> ext.danger
                StatusTone.Normal -> accent
            },
            label = "remoteStatusTone"
        )

        HudDialogCard(accentColor = accent) {
            if (isWide) {
                // Landscape / Android TV two-column cockpit
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(22.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HudQrScannerBay(bitmap = qrBitmap, size = 212.dp)

                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        RemoteHeaderRow(title = title, port = port, accent = accent)
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                lineHeight = 18.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        UrlCapsuleRow(
                            url = url,
                            fallbackText = noIpText,
                            accent = accent,
                            onCopy = onCopyUrl,
                        )
                        if (ips.size > 1) {
                            IpChipsRow(ips = ips, selectedIndex = selectedIndex, accent = accent, onSelect = onSelectIp)
                        }
                        LiveStatusStrip(message = statusMessage, statusColor = statusColor)
                        Spacer(Modifier.height(2.dp))
                        RemoteActionRow(
                            closeFocus = closeFocus,
                            onRefreshIp = onRefreshIp,
                            onClose = onClose,
                        )
                    }
                }
            } else {
                // Portrait phone layout
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    RemoteHeaderRow(title = title, port = port, accent = accent)

                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 12.sp,
                            lineHeight = 18.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.fillMaxWidth()
                    )

                    HudQrScannerBay(
                        bitmap = qrBitmap,
                        size = 204.dp,
                        modifier = Modifier.padding(vertical = 2.dp)
                    )

                    UrlCapsuleRow(
                        url = url,
                        fallbackText = noIpText,
                        accent = accent,
                        onCopy = onCopyUrl,
                    )

                    if (ips.size > 1) {
                        IpChipsRow(ips = ips, selectedIndex = selectedIndex, accent = accent, onSelect = onSelectIp)
                    }

                    LiveStatusStrip(message = statusMessage, statusColor = statusColor)

                    RemoteActionRow(
                        closeFocus = closeFocus,
                        onRefreshIp = onRefreshIp,
                        onClose = onClose,
                    )
                }
            }
        }
    }

    @Composable
    private fun RemoteHeaderRow(title: String, port: Int, accent: Color) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            HudIconBadge(icon = Icons.Rounded.QrCodeScanner, tint = accent)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (port > 0) {
                HudTechBadge(text = "LAN // $port", accent = accent)
            }
        }
    }

    @Composable
    private fun UrlCapsuleRow(
        url: String?,
        fallbackText: String,
        accent: Color,
        onCopy: (String) -> Unit,
    ) {
        val ext = LocalCmfaColors.current
        val shape = RoundedCornerShape(12.dp)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.95f else 0.78f))
                .border(0.9.dp, accent.copy(alpha = 0.30f), shape)
                .then(
                    if (url != null) {
                        Modifier
                            .tvFocusHighlight(12)
                            .bouncyClickable(pressedScale = 0.98f) { onCopy(url) }
                    } else Modifier
                )
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Icon(
                imageVector = if (url != null) Icons.Rounded.Link else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = if (url != null) accent else ext.warning,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = url ?: fallbackText,
                style = HudMonoTextStyle.copy(
                    fontSize = if (url != null) 13.5.sp else 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (url != null) MaterialTheme.colorScheme.onSurface else ext.warning,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (url != null) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = stringResource(DesignR.string.copy_link),
                    tint = accent,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }

    @Composable
    private fun IpChipsRow(
        ips: List<String>,
        selectedIndex: Int,
        accent: Color,
        onSelect: (Int) -> Unit,
    ) {
        val ext = LocalCmfaColors.current
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            ips.forEachIndexed { idx, ip ->
                val selected = idx == selectedIndex
                val shape = RoundedCornerShape(9.dp)
                Box(
                    modifier = Modifier
                        .clip(shape)
                        .background(
                            if (selected) accent.copy(alpha = if (ext.isDark) 0.22f else 0.14f)
                            else ext.recessedSurface
                        )
                        .border(
                            0.9.dp,
                            if (selected) accent.copy(alpha = 0.65f) else ext.cardBorder,
                            shape
                        )
                        .tvFocusHighlight(9)
                        .bouncyClickable(pressedScale = 0.95f) { onSelect(idx) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = ip,
                        style = HudMonoTextStyle.copy(
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    @Composable
    private fun LiveStatusStrip(message: String, statusColor: Color) {
        val ext = LocalCmfaColors.current
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(statusColor.copy(alpha = if (ext.isDark) 0.12f else 0.09f))
                .border(0.8.dp, statusColor.copy(alpha = 0.28f), RoundedCornerShape(10.dp))
                .padding(horizontal = 11.dp, vertical = 8.dp)
        ) {
            LivePulseDot(color = statusColor, dotSize = 6.dp)
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = if (statusColor == ext.success || statusColor == ext.danger) {
                    statusColor
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }

    @Composable
    private fun RemoteActionRow(
        closeFocus: FocusRequester,
        onRefreshIp: () -> Unit,
        onClose: () -> Unit,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            HudModalSecondaryButton(
                text = stringResource(DesignR.string.remote_input_refresh_ip),
                icon = Icons.Rounded.Refresh,
                onClick = onRefreshIp,
            )
            HudModalPrimaryButton(
                text = stringResource(DesignR.string.close),
                onClick = onClose,
                focusRequester = closeFocus,
            )
        }
    }
}

/**
 * Unified HUD dialogs for LinkOpener QR fallback and AppUpdateManager flows.
 */
object HudDialogs {

    fun showUrlQrDialog(
        context: Context,
        url: String,
        title: CharSequence?,
        canOpenBrowser: Boolean,
        browserIntent: Intent,
    ) {
        val resolvedTitle = (title ?: context.getString(DesignR.string.tv_github_repo)).toString()
        val qrBitmap = generateHudQrBitmap(url, sizePx = 480)

        showHudComponentDialog(
            context = context,
            cancelable = true,
            maxWidthPortraitDp = 392f,
            maxWidthLandscapeDp = 640f,
        ) { dlg ->
            val ext = LocalCmfaColors.current
            val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
            val closeFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { closeFocus.requestFocus() } }

            HudDialogCard(accentColor = accent) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        HudIconBadge(icon = Icons.Rounded.QrCode2, tint = accent)
                        Text(
                            text = resolvedTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        HudTechBadge(text = "HTTPS", accent = accent)
                    }

                    HudQrScannerBay(bitmap = qrBitmap, size = 200.dp)

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.95f else 0.78f))
                            .border(0.9.dp, ext.cardBorder, RoundedCornerShape(12.dp))
                            .tvFocusHighlight(12)
                            .bouncyClickable(pressedScale = 0.98f) {
                                copyUrlWithToast(context, url)
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    ) {
                        Text(
                            text = url,
                            style = HudMonoTextStyle.copy(fontSize = 11.5.sp),
                            color = accent,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(DesignR.string.copy_link),
                            tint = accent,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    Text(
                        text = stringResource(DesignR.string.tv_scan_qr_to_open_link),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        HudModalSecondaryButton(
                            text = stringResource(DesignR.string.copy_link),
                            icon = Icons.Rounded.ContentCopy,
                            onClick = {
                                copyUrlWithToast(context, url)
                                dlg.dismiss()
                            }
                        )
                        if (canOpenBrowser) {
                            HudModalPrimaryButton(
                                text = stringResource(DesignR.string.tv_open_in_browser),
                                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                                onClick = {
                                    dlg.dismiss()
                                    runCatching { context.startActivity(browserIntent) }
                                },
                                focusRequester = closeFocus,
                            )
                        } else {
                            HudModalPrimaryButton(
                                text = stringResource(DesignR.string.close),
                                onClick = { dlg.dismiss() },
                                focusRequester = closeFocus,
                            )
                        }
                    }
                }
            }
        }
    }

    fun showCheckingUpdateDialog(
        context: Context,
        title: String,
        message: String,
    ): ComponentDialog {
        return showHudComponentDialog(
            context = context,
            cancelable = true,
            maxWidthPortraitDp = 356f,
            maxWidthLandscapeDp = 420f,
        ) {
            val ext = LocalCmfaColors.current
            val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
            HudDialogCard(accentColor = accent) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CircularProgressIndicator(
                        color = accent,
                        strokeWidth = 2.6.dp,
                        modifier = Modifier.size(28.dp)
                    )
                    Column(
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    fun showReleaseInfoDialog(
        context: Context,
        title: String,
        hasUpdate: Boolean,
        currentTag: String,
        latestTag: String,
        assetSummary: String?,
        releaseNotes: String?,
        positiveLabel: String?,
        onPositive: (() -> Unit)?,
        onOpenReleases: () -> Unit,
    ): ComponentDialog {
        return showHudComponentDialog(
            context = context,
            cancelable = true,
            maxWidthPortraitDp = 400f,
            maxWidthLandscapeDp = 520f,
        ) { dlg ->
            val ext = LocalCmfaColors.current
            val accent = if (hasUpdate) {
                if (ext.isDark) ext.accentCyan else ext.techAccent
            } else {
                ext.success
            }
            val primaryFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { primaryFocus.requestFocus() } }

            HudDialogCard(accentColor = accent) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        HudIconBadge(
                            icon = if (hasUpdate) Icons.Rounded.SystemUpdate else Icons.Rounded.CheckCircle,
                            tint = accent
                        )
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (hasUpdate) {
                            HudTechBadge(text = "UPDATE", accent = accent)
                        }
                    }

                    // Version transition capsule
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.95f else 0.78f))
                            .border(0.9.dp, ext.cardBorder, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = currentTag,
                            style = HudMonoTextStyle.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = latestTag,
                            style = HudMonoTextStyle.copy(
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = accent,
                        )
                    }

                    if (!assetSummary.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(accent.copy(alpha = if (ext.isDark) 0.12f else 0.08f))
                                .border(0.8.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Android,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = assetSummary,
                                style = HudMonoTextStyle.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (!releaseNotes.isNullOrBlank()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ext.recessedSurface.copy(alpha = if (ext.isDark) 0.8f else 0.6f))
                                .border(0.8.dp, ext.cardBorder, RoundedCornerShape(10.dp))
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 11.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = releaseNotes,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 11.8.sp,
                                    lineHeight = 18.sp
                                ),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                            )
                        }
                    }

                    // Action buttons
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (positiveLabel != null && onPositive != null) {
                            HudModalPrimaryButton(
                                text = positiveLabel,
                                icon = Icons.Rounded.Download,
                                accentColor = accent,
                                onClick = {
                                    dlg.dismiss()
                                    onPositive()
                                },
                                focusRequester = primaryFocus,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            HudModalSecondaryButton(
                                text = "Releases",
                                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                                onClick = {
                                    dlg.dismiss()
                                    onOpenReleases()
                                },
                                modifier = Modifier.weight(1f),
                            )
                            HudModalSecondaryButton(
                                text = stringResource(DesignR.string.close),
                                onClick = { dlg.dismiss() },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }

    class DownloadProgressController(
        private val dialog: ComponentDialog,
        private val statusState: MutableState<String>,
        private val progressState: MutableState<Float?>,
    ) {
        fun update(statusText: String, fraction: Float?) {
            dialog.window?.decorView?.post {
                statusState.value = statusText
                progressState.value = fraction
            }
        }

        fun dismiss() {
            runCatching { dialog.dismiss() }
        }
    }

    fun showDownloadProgressDialog(
        context: Context,
        title: String,
        initialStatus: String,
        onCancel: () -> Unit,
    ): DownloadProgressController {
        val statusState = mutableStateOf(initialStatus)
        val progressState = mutableStateOf<Float?>(null)

        val dlg = showHudComponentDialog(
            context = context,
            cancelable = false,
            maxWidthPortraitDp = 388f,
            maxWidthLandscapeDp = 460f,
        ) { d ->
            val ext = LocalCmfaColors.current
            val accent = if (ext.isDark) ext.accentCyan else ext.techAccent
            val fraction = progressState.value
            val animatedFrac by animateFloatAsState(
                targetValue = (fraction ?: 0f).coerceIn(0f, 1f),
                animationSpec = tween(160),
                label = "apkDownloadFrac"
            )

            HudDialogCard(accentColor = accent) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        HudIconBadge(icon = Icons.Rounded.Downloading, tint = accent)
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (fraction != null) {
                            HudTechBadge(
                                text = "${(fraction * 100f).toInt().coerceIn(0, 100)}%",
                                accent = accent
                            )
                        }
                    }

                    Text(
                        text = statusState.value,
                        style = HudMonoTextStyle.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (fraction != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(CircleShape)
                                .background(ext.recessedSurface)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(animatedFrac.coerceAtLeast(0.02f))
                                    .clip(CircleShape)
                                    .background(
                                        Brush.horizontalGradient(listOf(accent, ext.accentViolet))
                                    )
                            )
                        }
                    } else {
                        LinearProgressIndicator(
                            color = accent,
                            trackColor = ext.recessedSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape)
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.End,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        HudModalSecondaryButton(
                            text = stringResource(DesignR.string.cancel),
                            onClick = {
                                onCancel()
                                d.dismiss()
                            }
                        )
                    }
                }
            }
        }

        return DownloadProgressController(dlg, statusState, progressState)
    }

    fun showInfoActionDialog(
        context: Context,
        title: String,
        message: String,
        icon: ImageVector = Icons.Rounded.Info,
        isError: Boolean = false,
        positiveLabel: String? = null,
        onPositive: (() -> Unit)? = null,
        neutralLabel: String? = null,
        onNeutral: (() -> Unit)? = null,
        negativeLabel: String = context.getString(DesignR.string.close),
    ): ComponentDialog {
        return showHudComponentDialog(
            context = context,
            cancelable = true,
            maxWidthPortraitDp = 392f,
            maxWidthLandscapeDp = 480f,
        ) { dlg ->
            val ext = LocalCmfaColors.current
            val accent = if (isError) ext.danger else if (ext.isDark) ext.accentCyan else ext.techAccent
            val focusReq = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { focusReq.requestFocus() } }

            HudDialogCard(accentColor = accent) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        HudIconBadge(icon = icon, tint = accent)
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 12.5.sp,
                            lineHeight = 19.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (neutralLabel != null && onNeutral != null) {
                            HudModalSecondaryButton(
                                text = neutralLabel,
                                onClick = {
                                    dlg.dismiss()
                                    onNeutral()
                                }
                            )
                        }
                        HudModalSecondaryButton(
                            text = negativeLabel,
                            onClick = { dlg.dismiss() }
                        )
                        if (positiveLabel != null && onPositive != null) {
                            HudModalPrimaryButton(
                                text = positiveLabel,
                                accentColor = accent,
                                onClick = {
                                    dlg.dismiss()
                                    onPositive()
                                },
                                focusRequester = focusReq,
                            )
                        }
                    }
                }
            }
        }
    }
}
