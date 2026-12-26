package com.github.kr328.clash

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.design.R as DesignR
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.*
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class YamlEditorActivity : BaseComposeActivity() {

    private var documentUri: Uri? = null
    private var fileTitle by mutableStateOf("config.yaml")
    private var readOnly by mutableStateOf(false)
    private var skipSavedToast: Boolean = false
    private var editorValue by mutableStateOf(TextFieldValue(""))
    private var validationError by mutableStateOf<String?>(null)
    private var errorLineNumber by mutableStateOf<Int?>(null)
    private var indentWarnings by mutableStateOf<List<String>>(emptyList())
    private var loading by mutableStateOf(true)
    private var largePreviewLines by mutableStateOf<List<String>?>(null)
    private var previewLineCount by mutableStateOf(1)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        documentUri = intent?.data
        fileTitle = intent?.getStringExtra(EXTRA_TITLE) ?: "config.yaml"
        readOnly = intent?.getBooleanExtra(EXTRA_READ_ONLY, false) ?: false
        skipSavedToast = intent?.getBooleanExtra(EXTRA_SKIP_SAVED_TOAST, false) ?: false

        setContent {
            CmfaTheme {
                YamlEditorScreen(
                    title = fileTitle,
                    readOnly = readOnly,
                    loading = loading,
                    value = editorValue,
                    validationError = validationError,
                    errorLineNumber = errorLineNumber,
                    indentWarnings = indentWarnings,
                    largePreviewLines = largePreviewLines,
                    previewLineCount = previewLineCount,
                    onBack = { finish() },
                    onValueChange = { next ->
                        val textChanged = next.text != editorValue.text
                        editorValue = next
                        if (textChanged && !readOnly) {
                            validationError = null
                            errorLineNumber = null
                            indentWarnings = checkIndentation(next.text)
                        }
                    },
                    onInsertSnippet = { snippet ->
                        if (!readOnly) {
                            val t = editorValue.text
                            val sel = editorValue.selection
                            val start = sel.min.coerceIn(0, t.length)
                            val end = sel.max.coerceIn(0, t.length)
                            val updated = t.substring(0, start) + snippet + t.substring(end)
                            val cursor = start + snippet.length
                            editorValue = TextFieldValue(updated, TextRange(cursor))
                            indentWarnings = checkIndentation(updated)
                        }
                    },
                    onValidate = ::validateCurrentYaml,
                    onSave = ::saveDocument,
                    onOpenExtendedOverride = {
                        startActivity(ExtendedOverrideActivity::class.intent)
                    }
                )
            }
        }

        loadDocument()
    }

    private fun loadDocument() {
        val uri = documentUri
        if (uri == null) {
            loading = false
            return
        }
        launch {
            try {
                val (text, initialWarnings, preview) = withContext(Dispatchers.IO) {
                    val loaded = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                    val warns = if (readOnly) emptyList() else checkIndentation(loaded)
                    Triple(loaded, warns, if (readOnly) buildLargePreview(loaded) else null)
                }
                if (preview != null) {
                    // Huge / single-line read-only configs (e.g. some subscriptions) must not go
                    // through BasicTextField: laying out one mega-line ANRs the app.
                    previewLineCount = preview.first
                    largePreviewLines = preview.second
                } else {
                    editorValue = TextFieldValue(text)
                }
                indentWarnings = initialWarnings
            } catch (e: Exception) {
                Toast.makeText(
                    this@YamlEditorActivity,
                    getString(DesignR.string.opt_yaml_load_failed, e.message ?: ""),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                loading = false
            }
        }
    }

    private fun validateCurrentYaml() {
        if (largePreviewLines != null) {
            Toast.makeText(this, DesignR.string.opt_yaml_large_preview, Toast.LENGTH_SHORT).show()
            return
        }
        launch {
            val content = editorValue.text
            val err = runCatching {
                withClash { validateYaml(content) }
            }.getOrElse { it.message ?: "Validation failed" }

            if (err.isBlank()) {
                validationError = null
                errorLineNumber = null
                Toast.makeText(this@YamlEditorActivity, DesignR.string.opt_yaml_valid, Toast.LENGTH_SHORT).show()
            } else {
                validationError = err
                errorLineNumber = LINE_NUMBER_REGEX.find(err)?.groupValues?.getOrNull(1)?.toIntOrNull()
            }
        }
    }

    private fun saveDocument() {
        val uri = documentUri ?: return
        if (readOnly) {
            Toast.makeText(this, DesignR.string.opt_yaml_readonly_toast, Toast.LENGTH_SHORT).show()
            return
        }
        launch {
            val content = editorValue.text
            val err = runCatching { withClash { validateYaml(content) } }.getOrDefault("")
            if (err.isNotBlank()) {
                validationError = err
                errorLineNumber = LINE_NUMBER_REGEX.find(err)?.groupValues?.getOrNull(1)?.toIntOrNull()
                Toast.makeText(this@YamlEditorActivity, DesignR.string.opt_yaml_fix_before_save, Toast.LENGTH_LONG).show()
                return@launch
            }
            try {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use {
                        it.write(content)
                    } ?: throw IllegalStateException("Cannot open output stream")
                }
                if (!skipSavedToast) {
                    Toast.makeText(this@YamlEditorActivity, DesignR.string.opt_yaml_saved, Toast.LENGTH_SHORT).show()
                }
                setResult(RESULT_OK)
                finish()
            } catch (e: Exception) {
                Toast.makeText(
                    this@YamlEditorActivity,
                    getString(DesignR.string.opt_yaml_save_failed, e.message ?: ""),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun checkIndentation(text: String): List<String> {
        val warnings = mutableListOf<String>()
        var lineNo = 1
        var start = 0
        val len = text.length
        while (start <= len) {
            val nl = text.indexOf('\n', start)
            val end = if (nl >= 0) {
                if (nl > start && text[nl - 1] == '\r') nl - 1 else nl
            } else {
                len
            }
            var hasTab = false
            var spaces = 0
            var i = start
            while (i < end) {
                val ch = text[i]
                if (ch == ' ') {
                    spaces++
                    i++
                } else if (ch == '\t') {
                    hasTab = true
                    break
                } else {
                    break
                }
            }
            if (hasTab) {
                warnings.add(getString(DesignR.string.opt_yaml_warn_tab, lineNo))
            } else if (i < end) {
                val firstChar = text[i]
                if (firstChar != '#' && spaces % 2 != 0 && firstChar != '-') {
                    warnings.add(getString(DesignR.string.opt_yaml_warn_odd, lineNo, spaces))
                }
            }
            if (warnings.size >= 5 || nl < 0) break
            start = nl + 1
            lineNo++
        }
        return warnings
    }

    companion object {
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_READ_ONLY = "extra_read_only"
        private const val EXTRA_SKIP_SAVED_TOAST = "extra_skip_saved_toast"
        private val LINE_NUMBER_REGEX = Regex("line\\s+(\\d+)", RegexOption.IGNORE_CASE)

        fun createIntent(
            context: Context,
            uri: Uri,
            title: String,
            readOnly: Boolean = false,
            skipSavedToast: Boolean = false,
        ): Intent {
            return Intent(context, YamlEditorActivity::class.java).apply {
                data = uri
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_READ_ONLY, readOnly)
                putExtra(EXTRA_SKIP_SAVED_TOAST, skipSavedToast)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        }
    }
}

private const val MAX_HIGHLIGHT_CHARS = 300_000
private const val MAX_HIGHLIGHT_LINE_CHARS = 2_000
private const val LARGE_PREVIEW_MIN_CHARS = 300_000
private const val LARGE_PREVIEW_MIN_LINE_CHARS = 5_000
private const val LARGE_PREVIEW_MAX_CHARS = 5_000_000
private const val PREVIEW_CHUNK_CHARS = 1_000

/**
 * Returns (original line count, display lines) when a read-only document is too large
 * or has a mega-line for BasicTextField, else null. Long lines are chunked so the
 * LazyColumn preview never has to lay out one huge line. Runs on Dispatchers.IO.
 */
private fun buildLargePreview(text: String): Pair<Int, List<String>>? {
    val lineCount = text.count { it == '\n' } + 1
    var longest = 0
    var start = 0
    while (start <= text.length) {
        val nl = text.indexOf('\n', start)
        val end = if (nl >= 0) nl else text.length
        if (end - start > longest) longest = end - start
        if (nl < 0) break
        start = nl + 1
    }
    if (text.length <= LARGE_PREVIEW_MIN_CHARS && longest <= LARGE_PREVIEW_MIN_LINE_CHARS) {
        return null
    }
    val capped = if (text.length > LARGE_PREVIEW_MAX_CHARS) {
        text.substring(0, LARGE_PREVIEW_MAX_CHARS)
    } else {
        text
    }
    val lines = ArrayList<String>()
    capped.split('\n').forEach { line ->
        if (line.length <= PREVIEW_CHUNK_CHARS) {
            lines.add(line)
        } else {
            var i = 0
            while (i < line.length) {
                val end = minOf(i + PREVIEW_CHUNK_CHARS, line.length)
                lines.add(line.substring(i, end))
                i = end
            }
        }
    }
    if (capped.length < text.length) {
        lines.add("… (preview truncated)")
    }
    return lineCount to lines
}

private class YamlHighlightTransformation(
    private val keyColor: Color,
    private val commentColor: Color,
    private val stringColor: Color,
    private val boolNumColor: Color,
    private val dashColor: Color,
) : VisualTransformation {
    private var lastRawText: String? = null
    private var lastTransformed: TransformedText? = null

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw == lastRawText) {
            lastTransformed?.let { return it }
        }
        if (raw.length > MAX_HIGHLIGHT_CHARS) {
            return TransformedText(AnnotatedString(raw), OffsetMapping.Identity).also {
                lastRawText = raw
                lastTransformed = it
            }
        }
        val annotated = buildAnnotatedString {
            append(raw)
            var offset = 0
            raw.split('\n').forEach { line ->
                if (line.length > MAX_HIGHLIGHT_LINE_CHARS) {
                    offset += line.length + 1
                    return@forEach
                }
                val trimmed = line.trimStart()
                val leading = line.length - trimmed.length
                when {
                    trimmed.startsWith("#") -> {
                        addStyle(SpanStyle(color = commentColor), offset, offset + line.length)
                    }
                    else -> {
                        if (trimmed.startsWith("- ")) {
                            addStyle(
                                SpanStyle(color = dashColor, fontWeight = FontWeight.Bold),
                                offset + leading,
                                offset + leading + 1
                            )
                        }
                        val commentIdx = line.indexOf(" #")
                        val codeEnd = if (commentIdx >= 0) {
                            addStyle(SpanStyle(color = commentColor), offset + commentIdx, offset + line.length)
                            commentIdx
                        } else line.length

                        val colonIdx = line.indexOf(':', startIndex = leading)
                        if (colonIdx in (leading + 1) until codeEnd) {
                            val keyStart = if (trimmed.startsWith("- ")) leading + 2 else leading
                            if (keyStart < colonIdx) {
                                addStyle(
                                    SpanStyle(color = keyColor, fontWeight = FontWeight.SemiBold),
                                    offset + keyStart,
                                    offset + colonIdx
                                )
                            }
                            val valuePart = line.substring(colonIdx + 1, codeEnd).trim()
                            if (valuePart.isNotEmpty()) {
                                var valStart = colonIdx + 1
                                while (valStart < codeEnd && (line[valStart] == ' ' || line[valStart] == '\t')) valStart++
                                if (valStart < codeEnd) {
                                    val styleColor = when {
                                        valuePart == "true" || valuePart == "false" || valuePart == "null" || (valuePart.length <= 32 && valuePart.toDoubleOrNull() != null) -> boolNumColor
                                        valuePart.startsWith("\"") || valuePart.startsWith("'") -> stringColor
                                        else -> null
                                    }
                                    if (styleColor != null) {
                                        addStyle(SpanStyle(color = styleColor), offset + valStart, offset + valStart + valuePart.length)
                                    }
                                }
                            }
                        }
                    }
                }
                offset += line.length + 1
            }
        }
        return TransformedText(annotated, OffsetMapping.Identity).also {
            lastRawText = raw
            lastTransformed = it
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private val EditorNoOpBringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

private fun isEditorNavKeyCode(keyCode: Int): Boolean {
    return keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP ||
        keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN ||
        keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT ||
        keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT ||
        keyCode == android.view.KeyEvent.KEYCODE_MOVE_HOME ||
        keyCode == android.view.KeyEvent.KEYCODE_MOVE_END ||
        keyCode == android.view.KeyEvent.KEYCODE_PAGE_UP ||
        keyCode == android.view.KeyEvent.KEYCODE_PAGE_DOWN
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun YamlEditorScreen(
    title: String,
    readOnly: Boolean,
    loading: Boolean,
    value: TextFieldValue,
    validationError: String?,
    errorLineNumber: Int?,
    indentWarnings: List<String>,
    largePreviewLines: List<String>?,
    previewLineCount: Int,
    onBack: () -> Unit,
    onValueChange: (TextFieldValue) -> Unit,
    onInsertSnippet: (String) -> Unit,
    onValidate: () -> Unit,
    onSave: () -> Unit,
    onOpenExtendedOverride: () -> Unit,
) {
    val extColors = LocalCmfaColors.current
    val editorLineCount = remember(value.text) { value.text.count { it == '\n' } + 1 }
    val lineCount = if (largePreviewLines != null) previewLineCount else editorLineCount
    val primaryColor = MaterialTheme.colorScheme.primary
    val outlineColor = MaterialTheme.colorScheme.outline
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val highlight = remember(primaryColor, outlineColor, tertiaryColor, extColors.warning, secondaryColor) {
        YamlHighlightTransformation(
            keyColor = primaryColor,
            commentColor = outlineColor,
            stringColor = tertiaryColor,
            boolNumColor = extColors.warning,
            dashColor = secondaryColor,
        )
    }

    HudBackground(active = false) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    modifier = Modifier.tvTopBarDownTarget(),
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent
                    ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.tvFocusHighlight(24)) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(DesignR.string.opt_back)
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = title,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(DesignR.string.opt_yaml_lines, lineCount) +
                                if (readOnly) stringResource(DesignR.string.opt_yaml_readonly_suffix) else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onValidate, modifier = Modifier.tvFocusHighlight(24)) {
                        Icon(
                            Icons.AutoMirrored.Rounded.FactCheck,
                            contentDescription = stringResource(DesignR.string.opt_ext_validate)
                        )
                    }
                    if (!readOnly) {
                        IconButton(onClick = onSave, modifier = Modifier.tvFocusHighlight(24)) {
                            Icon(
                                Icons.Rounded.Save,
                                contentDescription = stringResource(DesignR.string.opt_save)
                            )
                        }
                    } else {
                        HudFilterPill(
                            label = stringResource(DesignR.string.opt_extended_override),
                            selected = true,
                            onClick = onOpenExtendedOverride,
                            leadingIcon = Icons.Rounded.Tune,
                            accentColor = extColors.accentCyan,
                            modifier = Modifier.padding(end = 10.dp)
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
        ) {
            if (!readOnly) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    listOf(
                        stringResource(DesignR.string.opt_yaml_two_spaces) to "  ",
                        "- " to "- ",
                        ": " to ": ",
                        "# " to "# ",
                        "DIRECT" to "DIRECT",
                        "PROXY" to "PROXY",
                        "REJECT" to "REJECT",
                    ).forEach { (label, snippet) ->
                        AssistChip(
                            onClick = { onInsertSnippet(snippet) },
                            label = {
                                Text(label, fontFamily = FontFamily.Monospace, maxLines = 1, softWrap = false)
                            }
                        )
                    }
                }
            }

            validationError?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (errorLineNumber != null) {
                            stringResource(DesignR.string.opt_yaml_err_line, errorLineNumber, err)
                        } else {
                            stringResource(DesignR.string.opt_yaml_err_generic, err)
                        },
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (indentWarnings.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = indentWarnings.joinToString("\n"),
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            if (loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (largePreviewLines != null) {
                Text(
                    text = stringResource(DesignR.string.opt_yaml_large_preview),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    items(largePreviewLines) { line ->
                        Text(
                            text = line.ifEmpty { " " },
                            style = HudMonoTextStyle.copy(
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            softWrap = true,
                        )
                    }
                }
            } else {
                val vScroll = rememberScrollState()
                val hScroll = rememberScrollState()
                val errorColor = MaterialTheme.colorScheme.error
                val gutterNumbers = remember(lineCount, errorLineNumber, errorColor, outlineColor) {
                    buildAnnotatedString {
                        for (i in 1..lineCount) {
                            val numStr = i.toString()
                            if (errorLineNumber == i) {
                                pushStyle(SpanStyle(color = errorColor, fontWeight = FontWeight.Bold))
                                append(numStr)
                                pop()
                            } else {
                                append(numStr)
                            }
                            if (i < lineCount) append('\n')
                        }
                    }
                }
                val keyboardController = LocalSoftwareKeyboardController.current
                val density = LocalDensity.current
                val imeVisible = WindowInsets.isImeVisible
                var directFocused by remember(readOnly) { mutableStateOf(false) }
                val tvMode = LocalTvConfirmEditMode.current && !readOnly && !directFocused
                var tvEditing by remember(readOnly) { mutableStateOf(false) }
                var outerFocused by remember { mutableStateOf(false) }
                var confirmDown by remember { mutableStateOf(false) }
                var hadInnerFocus by remember(tvEditing) { mutableStateOf(false) }
                var sawImeOpen by remember(tvEditing) { mutableStateOf(false) }
                val outerFocus = remember { FocusRequester() }
                val innerFocus = remember { FocusRequester() }

                val currentValue by rememberUpdatedState(value)
                val currentOnValueChange by rememberUpdatedState(onValueChange)
                var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
                var viewportHeightPx by remember { mutableFloatStateOf(0f) }
                var viewportWidthPx by remember { mutableFloatStateOf(0f) }
                var lastKnownText by remember { mutableStateOf(value.text) }
                var lastViewportHeightPx by remember { mutableFloatStateOf(0f) }
                var pendingArrowScroll by remember { mutableStateOf(false) }
                val isEditorFocused = if (tvMode) tvEditing else directFocused
                val currentIsEditorFocused by rememberUpdatedState(isEditorFocused)
                val rowVertPadPx = with(density) { 6.dp.toPx() }
                val fieldVertPadPx = with(density) { 4.dp.toPx() }
                val editorTopOffsetPx = rowVertPadPx + fieldVertPadPx
                val vertMarginPx = with(density) { 36.dp.toPx() }
                val horizMarginPx = with(density) { 24.dp.toPx() }

                suspend fun ensureCursorVisible(onlyScrollDownIfCovered: Boolean = false) {
                    val layout = textLayoutResult ?: return
                    if (viewportHeightPx <= 0f || viewportWidthPx <= 0f) return
                    val textLen = layout.layoutInput.text.length
                    val offset = currentValue.selection.end.coerceIn(0, textLen)
                    val cursorRect = runCatching { layout.getCursorRect(offset) }.getOrNull() ?: return

                    val cursorTop = editorTopOffsetPx + cursorRect.top
                    val cursorBottom = editorTopOffsetPx + cursorRect.bottom
                    val curV = vScroll.value.toFloat()
                    val targetV = when {
                        cursorBottom > curV + viewportHeightPx - vertMarginPx &&
                            (!onlyScrollDownIfCovered || cursorTop >= curV) -> {
                            (cursorBottom - viewportHeightPx + vertMarginPx).roundToInt()
                        }
                        !onlyScrollDownIfCovered && cursorTop < curV + vertMarginPx -> {
                            (cursorTop - vertMarginPx).roundToInt()
                        }
                        else -> null
                    }
                    if (targetV != null) {
                        val clampedV = targetV.coerceIn(0, vScroll.maxValue)
                        if (clampedV != vScroll.value) {
                            vScroll.scrollTo(clampedV)
                        }
                    }

                    if (!onlyScrollDownIfCovered) {
                        val curH = hScroll.value.toFloat()
                        val targetH = when {
                            cursorRect.right > curH + viewportWidthPx - horizMarginPx -> {
                                (cursorRect.right - viewportWidthPx + horizMarginPx).roundToInt()
                            }
                            cursorRect.left < curH + horizMarginPx -> {
                                (cursorRect.left - horizMarginPx).roundToInt()
                            }
                            else -> null
                        }
                        if (targetH != null) {
                            val clampedH = targetH.coerceIn(0, hScroll.maxValue)
                            if (clampedH != hScroll.value) {
                                hScroll.scrollTo(clampedH)
                            }
                        }
                    }
                }

                LaunchedEffect(value.text) {
                    if (value.text != lastKnownText) {
                        lastKnownText = value.text
                        if (isEditorFocused) {
                            withFrameNanos { }
                            ensureCursorVisible(onlyScrollDownIfCovered = false)
                        }
                    }
                }

                LaunchedEffect(value.selection) {
                    if (pendingArrowScroll) {
                        pendingArrowScroll = false
                        if (currentIsEditorFocused) {
                            ensureCursorVisible(onlyScrollDownIfCovered = false)
                        }
                    } else if (currentIsEditorFocused && imeVisible) {
                        ensureCursorVisible(onlyScrollDownIfCovered = true)
                    }
                }

                // Track viewport shrink frame-by-frame as the IME animates open (without cancelling
                // mid-animation) so a line tapped in the lower half rises smoothly above the keyboard.
                LaunchedEffect(Unit) {
                    snapshotFlow { viewportHeightPx }
                        .collect { curH ->
                            val prevH = lastViewportHeightPx
                            lastViewportHeightPx = curH
                            if (currentIsEditorFocused && prevH > 0f && curH > 0f && curH < prevH - 1f) {
                                ensureCursorVisible(onlyScrollDownIfCovered = true)
                            }
                        }
                }

                LaunchedEffect(imeVisible) {
                    if (imeVisible && currentIsEditorFocused) {
                        withFrameNanos { }
                        ensureCursorVisible(onlyScrollDownIfCovered = true)
                    }
                }

                LaunchedEffect(tvEditing, tvMode) {
                    if (tvEditing && tvMode) {
                        kotlinx.coroutines.delay(16)
                        runCatching { innerFocus.requestFocus() }
                        keyboardController?.show()
                    }
                }

                LaunchedEffect(tvEditing, tvMode, imeVisible) {
                    if (!tvMode || !tvEditing) return@LaunchedEffect
                    if (imeVisible) {
                        sawImeOpen = true
                    } else if (sawImeOpen) {
                        tvEditing = false
                        runCatching { outerFocus.requestFocus() }
                    }
                }

                // Disable Compose's automatic BringIntoView on the outer scroll containers:
                // CoreTextField's focusModifier invokes bringSelectionEndIntoView with the stale
                // pre-tap selection (initially 0,0) before setCursorOffset runs, and FocusableNode
                // triggers scrollIntoView(null) on the whole editor bounds — either of which yanks
                // vScroll/hScroll back to the very beginning whenever a line is tapped/selected.
                CompositionLocalProvider(LocalBringIntoViewSpec provides EditorNoOpBringIntoViewSpec) {
                    BoxWithConstraints(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        val editorMinHeight = (maxHeight - 12.dp).coerceAtLeast(160.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .onSizeChanged { viewportHeightPx = it.height.toFloat() }
                                .verticalScroll(vScroll)
                                .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 36.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.TopEnd,
                                modifier = Modifier
                                    .heightIn(min = editorMinHeight)
                                    .background(extColors.cardSurface)
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = gutterNumbers,
                                    style = HudMonoTextStyle.copy(
                                        fontSize = 13.sp,
                                        lineHeight = 20.sp,
                                        color = outlineColor,
                                        textAlign = TextAlign.End,
                                    ),
                                    softWrap = false,
                                )
                            }

                            Spacer(Modifier.width(8.dp))

                            BoxWithConstraints(
                                modifier = Modifier
                                    .weight(1f)
                                    .then(
                                        if (tvMode) {
                                            Modifier
                                                .then(
                                                    if (outerFocused && !tvEditing) {
                                                        Modifier.border(1.5.dp, extColors.accentCyan, RoundedCornerShape(8.dp))
                                                    } else Modifier
                                                )
                                                .focusRequester(outerFocus)
                                                .onFocusChanged { outerFocused = it.isFocused }
                                                .onPreviewKeyEvent { event ->
                                                    if (!tvEditing && outerFocused && isTvConfirmKeyCode(event.nativeKeyEvent.keyCode)) {
                                                        when (event.type) {
                                                            KeyEventType.KeyDown -> { confirmDown = true; true }
                                                            KeyEventType.KeyUp -> {
                                                                if (confirmDown) {
                                                                    confirmDown = false
                                                                    val layout = textLayoutResult
                                                                    if (layout != null && viewportHeightPx > 0f) {
                                                                        val curOff = currentValue.selection.end.coerceIn(0, layout.layoutInput.text.length)
                                                                        val curRect = runCatching { layout.getCursorRect(curOff) }.getOrNull()
                                                                        val curTop = curRect?.let { editorTopOffsetPx + it.top }
                                                                        val curBot = curRect?.let { editorTopOffsetPx + it.bottom }
                                                                        val visible = curTop != null && curBot != null &&
                                                                            curBot >= vScroll.value && curTop <= vScroll.value + viewportHeightPx
                                                                        if (!visible) {
                                                                            val visibleY = (vScroll.value.toFloat() - editorTopOffsetPx).coerceAtLeast(0f)
                                                                            val line = layout.getLineForVerticalPosition(visibleY)
                                                                            val lineStart = layout.getLineStart(line).coerceIn(0, currentValue.text.length)
                                                                            currentOnValueChange(currentValue.copy(selection = TextRange(lineStart)))
                                                                        }
                                                                    }
                                                                    tvEditing = true
                                                                }
                                                                true
                                                            }
                                                            else -> false
                                                        }
                                                    } else false
                                                }
                                                .pointerInput(tvEditing) {
                                                    if (!tvEditing) {
                                                        detectTapGestures { tapOffset ->
                                                            val layout = textLayoutResult
                                                            if (layout != null) {
                                                                val textPos = Offset(
                                                                    x = (tapOffset.x + hScroll.value.toFloat()).coerceAtLeast(0f),
                                                                    y = (tapOffset.y - fieldVertPadPx).coerceAtLeast(0f),
                                                                )
                                                                val offset = runCatching { layout.getOffsetForPosition(textPos) }
                                                                    .getOrNull()
                                                                    ?.coerceIn(0, currentValue.text.length)
                                                                if (offset != null) {
                                                                    currentOnValueChange(currentValue.copy(selection = TextRange(offset)))
                                                                }
                                                            }
                                                            tvEditing = true
                                                        }
                                                    }
                                                }
                                                .focusable()
                                        } else Modifier
                                    )
                            ) {
                                val editorMinWidth = maxWidth
                                val measuredViewportWidthPx = with(density) { maxWidth.toPx() }
                                SideEffect { viewportWidthPx = measuredViewportWidthPx }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(hScroll)
                                ) {
                                    BasicTextField(
                                        value = value,
                                        onValueChange = onValueChange,
                                        readOnly = readOnly,
                                        onTextLayout = { textLayoutResult = it },
                                        textStyle = HudMonoTextStyle.copy(
                                            fontSize = 13.sp,
                                            lineHeight = 20.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        ),
                                        cursorBrush = SolidColor(extColors.accentCyan),
                                        visualTransformation = highlight,
                                        modifier = Modifier
                                            .widthIn(min = editorMinWidth)
                                            .heightIn(min = editorMinHeight)
                                            .padding(vertical = 4.dp)
                                            .onPreviewKeyEvent { event ->
                                                if (event.type == KeyEventType.KeyDown && isEditorNavKeyCode(event.nativeKeyEvent.keyCode)) {
                                                    pendingArrowScroll = true
                                                }
                                                false
                                            }
                                            .then(
                                                if (tvMode) {
                                                    Modifier
                                                        .focusRequester(innerFocus)
                                                        .focusProperties { canFocus = tvEditing }
                                                        .onFocusChanged { st ->
                                                            if (st.isFocused) {
                                                                hadInnerFocus = true
                                                            } else if (hadInnerFocus && tvEditing) {
                                                                tvEditing = false
                                                            }
                                                        }
                                                        .onPreviewKeyEvent { event ->
                                                            if (event.type == KeyEventType.KeyDown) {
                                                                when (event.nativeKeyEvent.keyCode) {
                                                                    android.view.KeyEvent.KEYCODE_ESCAPE -> {
                                                                        keyboardController?.hide()
                                                                        tvEditing = false
                                                                        runCatching { outerFocus.requestFocus() }
                                                                        true
                                                                    }
                                                                    android.view.KeyEvent.KEYCODE_BACK -> if (!imeVisible) {
                                                                        keyboardController?.hide()
                                                                        tvEditing = false
                                                                        runCatching { outerFocus.requestFocus() }
                                                                        true
                                                                    } else false
                                                                    else -> false
                                                                }
                                                            } else false
                                                        }
                                                } else {
                                                    Modifier.onFocusChanged { directFocused = it.hasFocus }
                                                }
                                            )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}
