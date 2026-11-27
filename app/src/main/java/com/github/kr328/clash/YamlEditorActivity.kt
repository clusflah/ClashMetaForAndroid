package com.github.kr328.clash

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.kr328.clash.ui.BaseComposeActivity
import com.github.kr328.clash.ui.theme.CmfaTheme
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class YamlEditorActivity : BaseComposeActivity() {

    private var documentUri: Uri? = null
    private var fileTitle by mutableStateOf("YAML Editor")
    private var readOnly by mutableStateOf(false)
    private var editorValue by mutableStateOf(TextFieldValue(""))
    private var validationError by mutableStateOf<String?>(null)
    private var errorLineNumber by mutableStateOf<Int?>(null)
    private var indentWarnings by mutableStateOf<List<String>>(emptyList())
    private var loading by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        documentUri = intent?.data
        fileTitle = intent?.getStringExtra(EXTRA_TITLE) ?: "config.yaml"
        readOnly = intent?.getBooleanExtra(EXTRA_READ_ONLY, false) ?: false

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
                    onBack = { finish() },
                    onValueChange = { next ->
                        editorValue = next
                        validationError = null
                        errorLineNumber = null
                        indentWarnings = checkIndentation(next.text)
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
                    onSave = ::saveDocument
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
                val text = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                }
                editorValue = TextFieldValue(text)
                indentWarnings = checkIndentation(text)
            } catch (e: Exception) {
                Toast.makeText(this@YamlEditorActivity, "Load failed: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                loading = false
            }
        }
    }

    private fun validateCurrentYaml() {
        launch {
            val content = editorValue.text
            val err = runCatching {
                withClash { validateYaml(content) }
            }.getOrElse { it.message ?: "Validation failed" }

            if (err.isBlank()) {
                validationError = null
                errorLineNumber = null
                Toast.makeText(this@YamlEditorActivity, "YAML is valid / 校验通过", Toast.LENGTH_SHORT).show()
            } else {
                validationError = err
                errorLineNumber = Regex("line\\s+(\\d+)", RegexOption.IGNORE_CASE)
                    .find(err)?.groupValues?.getOrNull(1)?.toIntOrNull()
            }
        }
    }

    private fun saveDocument() {
        val uri = documentUri ?: return
        if (readOnly) {
            Toast.makeText(this, "File is read-only", Toast.LENGTH_SHORT).show()
            return
        }
        launch {
            val content = editorValue.text
            val err = runCatching { withClash { validateYaml(content) } }.getOrDefault("")
            if (err.isNotBlank()) {
                validationError = err
                errorLineNumber = Regex("line\\s+(\\d+)", RegexOption.IGNORE_CASE)
                    .find(err)?.groupValues?.getOrNull(1)?.toIntOrNull()
                Toast.makeText(this@YamlEditorActivity, "Fix YAML error before saving", Toast.LENGTH_LONG).show()
                return@launch
            }
            try {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use {
                        it.write(content)
                    } ?: throw IllegalStateException("Cannot open output stream")
                }
                Toast.makeText(this@YamlEditorActivity, "Saved / 已保存", Toast.LENGTH_SHORT).show()
                finish()
            } catch (e: Exception) {
                Toast.makeText(this@YamlEditorActivity, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun checkIndentation(text: String): List<String> {
        val warnings = mutableListOf<String>()
        text.lines().forEachIndexed { idx, line ->
            val lineNo = idx + 1
            if (line.startsWith("\t") || line.takeWhile { it == ' ' || it == '\t' }.contains('\t')) {
                warnings.add("Line $lineNo: Tab character in indentation (YAML requires spaces)")
            } else {
                val trimmed = line.trimStart(' ')
                if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                    val spaces = line.length - trimmed.length
                    if (spaces % 2 != 0 && !trimmed.startsWith("-")) {
                        warnings.add("Line $lineNo: Odd indentation ($spaces spaces)")
                    }
                }
            }
            if (warnings.size >= 5) return warnings
        }
        return warnings
    }

    companion object {
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_READ_ONLY = "extra_read_only"

        fun createIntent(context: Context, uri: Uri, title: String, readOnly: Boolean = false): Intent {
            return Intent(context, YamlEditorActivity::class.java).apply {
                data = uri
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_READ_ONLY, readOnly)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        }
    }
}

private class YamlHighlightTransformation(
    private val keyColor: Color,
    private val commentColor: Color,
    private val stringColor: Color,
    private val boolNumColor: Color,
    private val dashColor: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val annotated = buildAnnotatedString {
            append(raw)
            var offset = 0
            raw.split('\n').forEach { line ->
                val trimmed = line.trimStart()
                val leading = line.length - trimmed.length
                when {
                    trimmed.startsWith("#") -> {
                        addStyle(SpanStyle(color = commentColor), offset, offset + line.length)
                    }
                    else -> {
                        // Highlight list marker "- "
                        if (trimmed.startsWith("- ")) {
                            addStyle(
                                SpanStyle(color = dashColor, fontWeight = FontWeight.Bold),
                                offset + leading,
                                offset + leading + 1
                            )
                        }
                        // Highlight inline comments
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
                                val valStart = line.indexOf(valuePart, startIndex = colonIdx + 1)
                                if (valStart >= 0) {
                                    val styleColor = when {
                                        valuePart == "true" || valuePart == "false" || valuePart == "null" || valuePart.toDoubleOrNull() != null -> boolNumColor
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
        return TransformedText(annotated, OffsetMapping.Identity)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun YamlEditorScreen(
    title: String,
    readOnly: Boolean,
    loading: Boolean,
    value: TextFieldValue,
    validationError: String?,
    errorLineNumber: Int?,
    indentWarnings: List<String>,
    onBack: () -> Unit,
    onValueChange: (TextFieldValue) -> Unit,
    onInsertSnippet: (String) -> Unit,
    onValidate: () -> Unit,
    onSave: () -> Unit,
) {
    val lineCount = remember(value.text) { value.text.count { it == '\n' } + 1 }
    val highlight = YamlHighlightTransformation(
        keyColor = MaterialTheme.colorScheme.primary,
        commentColor = MaterialTheme.colorScheme.outline,
        stringColor = MaterialTheme.colorScheme.tertiary,
        boolNumColor = Color(0xFFEF6C00),
        dashColor = MaterialTheme.colorScheme.secondary,
    )

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(title, fontWeight = FontWeight.Bold)
                        Text(
                            text = "$lineCount lines" + if (readOnly) " (Read-only)" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onValidate) {
                        Icon(Icons.Rounded.FactCheck, contentDescription = "Validate YAML")
                    }
                    if (!readOnly) {
                        IconButton(onClick = onSave) {
                            Icon(Icons.Rounded.Save, contentDescription = "Save")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Quick YAML helper bar
            if (!readOnly) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    listOf(
                        "2 Spaces" to "  ",
                        "- " to "- ",
                        ": " to ": ",
                        "# " to "# ",
                        "DIRECT" to "DIRECT",
                        "PROXY" to "PROXY",
                        "REJECT" to "REJECT",
                    ).forEach { (label, snippet) ->
                        AssistChip(
                            onClick = { onInsertSnippet(snippet) },
                            label = { Text(label, fontFamily = FontFamily.Monospace) }
                        )
                    }
                }
            }

            // Validation error banner
            validationError?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = (errorLineNumber?.let { "Error at Line $it: " } ?: "YAML Error: ") + err,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Live indentation warnings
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
            } else {
                val vScroll = rememberScrollState()
                val hScroll = rememberScrollState()
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(vScroll)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    // Line numbers gutter
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        for (i in 1..lineCount) {
                            val isErrLine = errorLineNumber == i
                            Text(
                                text = i.toString(),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                lineHeight = 20.sp,
                                color = if (isErrLine) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
                                fontWeight = if (isErrLine) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }

                    Spacer(Modifier.width(8.dp))

                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        readOnly = readOnly,
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        visualTransformation = highlight,
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(hScroll)
                            .padding(vertical = 4.dp)
                    )
                }
            }
        }
    }
}
