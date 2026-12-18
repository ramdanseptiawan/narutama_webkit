package id.narutama.webkit

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.analysis.AnalyzeManager
import io.github.rosemoe.sora.lang.analysis.SimpleAnalyzeManager
import io.github.rosemoe.sora.lang.styling.MappedSpans
import io.github.rosemoe.sora.lang.styling.SpanFactory
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.lang.styling.TextStyle
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme

@Composable
internal fun HighlightedEditor(
    path: String,
    text: String,
    enabled: Boolean,
    onEdit: (String) -> Unit,
    wordWrap: Boolean = false,
    fontSizeSp: Float = 13.5f,
    modifier: Modifier = Modifier,
) {
    val latestEdit by rememberUpdatedState(onEdit)
    val changing = remember { booleanArrayOf(false) }
    key(path) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                CodeEditor(context).apply {
                    contentDescription = "Editor kode"
                    typefaceText = Typeface.MONOSPACE
                    typefaceLineNumber = Typeface.MONOSPACE
                    setTextSize(fontSizeSp)
                    setScaleTextSizes(10f, 26f)
                    isScalable = true
                    isLineNumberEnabled = true
                    isHighlightBracketPair = true
                    isWordwrap = wordWrap
                    tabWidth = 2
                    colorScheme = editorColors()
                    setEditorLanguage(WebLanguage())
                    setText(text)
                    subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                        if (!changing[0]) latestEdit(this.text.toString())
                    }
                }
            },
            update = { editor ->
                editor.isEditable = enabled
                if (editor.isWordwrap != wordWrap) editor.isWordwrap = wordWrap
                editor.setTextSize(fontSizeSp)
                if (editor.text.toString() != text) {
                    changing[0] = true
                    try { editor.setText(text) } finally { changing[0] = false }
                }
            },
            onRelease = { it.release() },
        )
    }
}

private fun editorColors() = EditorColorScheme().apply {
    val colors = mapOf(
        EditorColorScheme.WHOLE_BACKGROUND to BgEditor,
        EditorColorScheme.LINE_NUMBER_BACKGROUND to BgEditor,
        EditorColorScheme.LINE_DIVIDER to BorderSubtle,
        EditorColorScheme.LINE_NUMBER to TextMuted,
        EditorColorScheme.LINE_NUMBER_CURRENT to AccentMint,
        EditorColorScheme.TEXT_NORMAL to TextPrimary,
        EditorColorScheme.CURRENT_LINE to Color(0xFF16211B),
        EditorColorScheme.SELECTION_INSERT to AccentMint,
        EditorColorScheme.SELECTION_HANDLE to AccentMint,
        EditorColorScheme.SELECTED_TEXT_BACKGROUND to Color(0xFF284A3A),
        EditorColorScheme.KEYWORD to Color(0xFFD5B5F5),
        EditorColorScheme.ANNOTATION to Color(0xFF8CDCFE),
        EditorColorScheme.LITERAL to Color(0xFFFFC794),
        EditorColorScheme.COMMENT to Color(0xFF6E8B73),
        EditorColorScheme.OPERATOR to Color(0xFFA8F4B8),
    )
    colors.forEach { (slot, color) -> setColor(slot, color.toArgb()) }
}

private class WebLanguage : EmptyLanguage() {
    private val manager = WebSyntax()
    override fun getAnalyzeManager(): AnalyzeManager = manager
    override fun destroy() = manager.destroy()
}

private class WebSyntax : SimpleAnalyzeManager<Unit>() {
    override fun analyze(content: StringBuilder, delegate: Delegate<Unit>): Styles {
        val builder = MappedSpans.Builder()
        val normal = TextStyle.makeStyle(EditorColorScheme.TEXT_NORMAL)
        var blockComment = false
        content.lineSequence().forEachIndexed { index, line ->
            if (delegate.isCancelled) return@forEachIndexed
            val colors = LongArray(line.length) { normal }
            var start = 0
            if (blockComment) {
                val end = line.indexOf("*/")
                start = if (end < 0) line.length else end + 2
                colors.fill(TextStyle.makeStyle(EditorColorScheme.COMMENT), 0, start)
                blockComment = end < 0
            }
            for (match in tokens.findAll(line, start)) {
                val token = match.value
                val slot = when {
                    token.startsWith("//") || token.startsWith("/*") || token.startsWith("<!--") -> {
                        if (token.startsWith("/*") && !token.endsWith("*/")) blockComment = true
                        EditorColorScheme.COMMENT
                    }
                    token.first() in charArrayOf('"', '\'', '`') -> EditorColorScheme.LITERAL
                    token.first().isDigit() -> EditorColorScheme.OPERATOR
                    token.startsWith("<") || token.startsWith("$") || token.startsWith("@") -> EditorColorScheme.ANNOTATION
                    token in keywords -> EditorColorScheme.KEYWORD
                    else -> EditorColorScheme.TEXT_NORMAL
                }
                colors.fill(TextStyle.makeStyle(slot), match.range.first, match.range.last + 1)
            }
            if (colors.isEmpty()) builder.addNormalIfNull()
            else colors.forEachIndexed { column, color ->
                if (column == 0 || colors[column - 1] != color) builder.add(index, SpanFactory.obtain(column, color))
            }
            builder.determine(index)
        }
        return Styles().apply { this.spans = builder.build() }
    }

    companion object {
        private val tokens = Regex("""//.*|<!--.*?(?:-->|$)|/\*.*?(?:\*/|$)|"(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|`[^`]*`|</?[A-Za-z][\w-]*|[@$][A-Za-z_]\w*|\b\d+(?:\.\d+)?\b|\b[A-Za-z_]\w*\b""")
        private val keywords = (
            "import export from const let var function async await class interface package func type struct " +
                "return if else for switch case break continue go defer select range map chan new make nil true false null " +
                "use namespace public private protected extends implements static try catch throw finally"
            ).split(' ').toSet()
    }
}

private data class TreeEntry(val path: String, val depth: Int, val directory: Boolean)

private fun extensionColor(name: String): Color = when (name.substringAfterLast('.', "").lowercase()) {
    "js", "jsx", "mjs", "cjs" -> AccentAmber
    "ts", "tsx" -> AccentCyan
    "go", "mod" -> Color(0xFF67E8F9)
    "php" -> AccentViolet
    "json", "yml", "yaml", "toml" -> AccentMint
    "css", "html", "svg" -> AccentCoral
    "sql" -> Color(0xFFFDE68A)
    else -> TextMuted
}

@Composable
internal fun ProjectTree(
    files: List<String>,
    selected: String?,
    query: String,
    onOpen: (String) -> Unit,
    onRename: ((String) -> Unit)? = null,
    onDelete: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val rows = remember(files, query, expanded, selected) {
        val visible = linkedMapOf<String, TreeEntry>()
        files.filter { it.contains(query, ignoreCase = true) }.forEach { path ->
            val parts = path.split('/')
            for (level in parts.indices) {
                val key = parts.take(level + 1).joinToString("/")
                val dir = level < parts.lastIndex
                visible.putIfAbsent(key, TreeEntry(key, level, dir))
                val selectedHere = selected?.startsWith("$key/") == true
                if (dir && query.isBlank() && key !in expanded && !selectedHere) break
            }
        }
        visible.values.toList()
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 4.dp, horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        items(rows, key = { it.path }) { row ->
            val isSelected = row.path == selected
            val name = row.path.substringAfterLast('/')
            val isOpenDir = row.directory && (
                row.path in expanded || selected?.startsWith("${row.path}/") == true || query.isNotBlank()
                )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (isSelected) AccentMintDim else Color.Transparent)
                    .clickable {
                        if (row.directory) expanded = ArrayList(expanded).apply {
                            if (!remove(row.path)) add(row.path)
                        } else onOpen(row.path)
                    }
                    .padding(start = (8 + 12 * row.depth).dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = if (row.directory) (if (isOpenDir) "v" else ">") else "•",
                    color = if (row.directory) TextMuted else extensionColor(name),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.width(10.dp),
                )
                Text(
                    text = name,
                    color = when {
                        isSelected -> AccentMintBright
                        row.directory -> TextPrimary
                        else -> TextSecondary
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    fontWeight = if (isSelected || row.directory) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!row.directory && isSelected) {
                    if (onRename != null) {
                        Text(
                            text = "Ren",
                            color = AccentCyan,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { onRename(row.path) }
                                .padding(horizontal = 4.dp),
                        )
                    }
                    if (onDelete != null) {
                        Text(
                            text = "×",
                            color = TextMuted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { onDelete(row.path) }
                                .padding(horizontal = 4.dp),
                        )
                    }
                }
            }
        }
    }
}
