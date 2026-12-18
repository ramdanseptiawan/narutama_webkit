package id.narutama.webkit.terminal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.net.URI
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

data class VtCell(
    val ch: Char = ' ',
    val fgArgb: Long = DEFAULT_FG,
    val bgArgb: Long = DEFAULT_BG,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val inverse: Boolean = false,
    val strikethrough: Boolean = false,
    val link: String? = null
) {
    companion object {
        const val DEFAULT_FG = 0xFFE6EDF7L
        const val DEFAULT_BG = 0x00000000L
    }
}

private val WebUrl = Regex("""(?i)\bhttps?://[^\s<>"'`|▋\u001B]+""")
private val DeviceAuthCodeRegex = Regex("""\b([A-Z0-9]{4}-[A-Z0-9]{4,5})\b""")
private val TerminalLinkStyle = TextLinkStyles(
    style = SpanStyle(color = Color(0xFF38BDF8), textDecoration = TextDecoration.Underline)
)
private val LoopbackHosts = setOf("localhost", "127.0.0.1", "[::1]")

private fun webUri(value: String): URI? = runCatching { URI(value) }.getOrNull()?.takeIf {
    (it.scheme.equals("https", ignoreCase = true) || it.scheme.equals("http", ignoreCase = true)) &&
        it.host != null && it.rawUserInfo == null
}

private fun urlFromOutput(candidate: String): String? {
    var url = candidate
    for ((open, close) in listOf('(' to ')', '[' to ']', '{' to '}')) {
        while (url.endsWith(close) && url.count { it == close } > url.count { it == open }) {
            url = url.dropLast(1)
        }
    }
    if ('?' !in url && '#' !in url) url = url.trimEnd('.', ',', ';', '!')
    return url.takeIf { webUri(it) != null }
}

private fun annotateWebLinks(lines: List<AnnotatedString>, wrapped: List<Boolean>): List<AnnotatedString> {
    val result = lines.toMutableList()
    var first = 0
    while (first < lines.size) {
        var last = first
        while (last < lines.lastIndex && wrapped[last]) last++
        val text = if (first == last) lines[first].text else buildString {
            for (row in first..last) append(lines[row].text)
        }
        val matches = WebUrl.findAll(text).mapNotNull { match ->
            urlFromOutput(match.value)?.let { url -> match.range.first to url }
        }.toList()
        if (matches.isNotEmpty()) {
            var offset = 0
            for (row in first..last) {
                val line = lines[row]
                val next = offset + line.length
                val additions = matches.mapNotNull { (start, url) ->
                    val from = maxOf(start, offset) - offset
                    val to = minOf(start + url.length, next) - offset
                    if (from < to && line.getLinkAnnotations(from, to).isEmpty()) Triple(url, from, to) else null
                }
                if (additions.isNotEmpty()) {
                    result[row] = AnnotatedString.Builder(line).apply {
                        additions.forEach { (url, from, to) -> addLink(LinkAnnotation.Url(url, TerminalLinkStyle), from, to) }
                    }.toAnnotatedString()
                }
                offset = next
            }
        }
        first = last + 1
    }
    return result
}

/**
 * Clean-room Apache-2.0 VT100/ANSI Virtual Terminal Emulator Buffer supporting:
 * - Stateful streaming UTF-8 byte decoding across arbitrary WebSocket chunk boundaries
 * - 16 ANSI colors, 256-color xterm palette (`38;5;n`), and 24-bit TrueColor (`38;2;r;g;b`)
 * - Cursor positioning (`H`/`f`, `A`, `B`, `C`, `D`, `G`), Erase Display (`J`) & Line (`K`)
 * - Alternate screen buffer (`?1049h` / `?1049l`) for TUI coding agents (`codex`, `claude`, `agy`)
 * - Security: explicit rejection of OSC 52 clipboard escape injection (architecture.md §11.2, §15)
 * - Bounded scrollback ring (default 10,000 lines — NFR-09)
 */
class VtAnsiTerminalBuffer(
    cols: Int = 100,
    rows: Int = 32,
    private val maxScrollbackLines: Int = 10_000
) {
    var cols: Int = cols.coerceIn(20, 300)
        private set
    var rows: Int = rows.coerceIn(8, 150)
        private set

    var cursorRow: Int = 0
        private set
    var cursorCol: Int = 0
        private set

    var inAlternateScreen: Boolean = false
        private set

    var applicationCursorKeys: Boolean = false
        private set

    var bracketedPasteMode: Boolean = false
        private set

    var synchronizedOutputActive: Boolean = false
        private set

    var blockedOsc52Count: Int = 0
        private set

    private var syncHeldSnapshot: List<AnnotatedString>? = null
    private var syncStartedAtMs: Long = 0L

    private var scrollTop: Int = 0
    private var scrollBottom: Int = this.rows - 1
    private var savedDecCursorRow: Int = 0
    private var savedDecCursorCol: Int = 0

    private var primaryGrid = Array(this.rows) { Array(this.cols) { VtCell() } }
    private var wrappedWidths = IntArray(this.rows)
    private var savedPrimaryGrid: Array<Array<VtCell>>? = null
    private var savedWrappedWidths: IntArray? = null
    private var savedCursorRow = 0
    private var savedCursorCol = 0
    private var activeLink: String? = null
    private var savedActiveLink: String? = null

    private data class TerminalRow(val cells: List<VtCell>, val wrappedWidth: Int)

    private val scrollback = ArrayDeque<TerminalRow>()

    // Active SGR attributes
    private var curFg = VtCell.DEFAULT_FG
    private var curBg = VtCell.DEFAULT_BG
    private var curBold = false
    private var curDim = false
    private var curItalic = false
    private var curUnderline = false
    private var curInverse = false
    private var curStrikethrough = false

    // Stateful UTF-8 decoder retaining trailing incomplete bytes across feedBytes() calls
    private val utf8Decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var pendingUtf8Bytes = ByteArray(0)

    // Parser state machine
    private enum class ParseState { NORMAL, ESC, CSI, OSC, OSC_ESC }
    private var parseState = ParseState.NORMAL
    private val escParams = StringBuilder()
    private var oscOverflow = false

    @Synchronized
    fun feedBytes(bytes: ByteArray): ByteArray {
        if (bytes.isEmpty()) return ByteArray(0)
        val combined = if (pendingUtf8Bytes.isEmpty()) bytes else pendingUtf8Bytes + bytes
        val inBuf = ByteBuffer.wrap(combined)
        val outBuf = CharBuffer.allocate(combined.size * 2 + 4)
        utf8Decoder.decode(inBuf, outBuf, false)
        pendingUtf8Bytes = if (inBuf.hasRemaining()) {
            ByteArray(inBuf.remaining()).also { inBuf.get(it) }
        } else {
            ByteArray(0)
        }
        outBuf.flip()
        val replies = StringBuilder()
        for (i in 0 until outBuf.limit()) {
            processChar(outBuf.get(i), replies)
        }
        return replies.toString().toByteArray(Charsets.US_ASCII)
    }

    @Synchronized
    fun resize(newCols: Int, newRows: Int) {
        val targetCols = newCols.coerceIn(20, 300)
        val targetRows = newRows.coerceIn(8, 150)
        if (targetCols == cols && targetRows == rows) return

        val resized = Array(targetRows) { r ->
            Array(targetCols) { c ->
                if (r < rows && c < cols) primaryGrid[r][c] else VtCell()
            }
        }
        primaryGrid = resized
        wrappedWidths = IntArray(targetRows) { r -> wrappedWidths.getOrElse(r) { 0 }.takeIf { it <= targetCols } ?: 0 }
        cols = targetCols
        rows = targetRows
        scrollTop = 0
        scrollBottom = rows - 1
        cursorRow = cursorRow.coerceIn(0, rows - 1)
        cursorCol = cursorCol.coerceIn(0, cols - 1)
    }

    /**
     * Translates outbound arrow/home/end CSI sequences to SS3 (`ESC O ...`) when
     * the running TUI has enabled DECCKM Application Cursor Keys (`ESC[?1h`).
     */
    @Synchronized
    fun translateOutboundBytes(bytes: ByteArray): ByteArray {
        if (!applicationCursorKeys || bytes.size != 3) return bytes
        if (bytes[0] == 0x1B.toByte() && bytes[1] == '['.code.toByte()) {
            val ch = bytes[2].toInt().toChar()
            if (ch in charArrayOf('A', 'B', 'C', 'D', 'H', 'F')) {
                return byteArrayOf(0x1B, 'O'.code.toByte(), bytes[2])
            }
        }
        return bytes
    }

    private fun processChar(ch: Char, replies: StringBuilder) {
        when (parseState) {
            ParseState.NORMAL -> when (ch) {
                '\u001B' -> {
                    escParams.clear()
                    parseState = ParseState.ESC
                }
                '\r' -> cursorCol = 0
                '\n' -> lineFeed()
                '\b' -> cursorCol = (cursorCol - 1).coerceAtLeast(0)
                '\t' -> {
                    val nextStop = ((cursorCol / 4) + 1) * 4
                    cursorCol = nextStop.coerceAtMost(cols - 1)
                }
                else -> if (ch >= ' ') putGraphicChar(ch)
            }
            ParseState.ESC -> when (ch) {
                '[' -> {
                    escParams.clear()
                    parseState = ParseState.CSI
                }
                ']' -> {
                    escParams.clear()
                    oscOverflow = false
                    parseState = ParseState.OSC
                }
                '7' -> {
                    savedDecCursorRow = cursorRow
                    savedDecCursorCol = cursorCol
                    parseState = ParseState.NORMAL
                }
                '8' -> {
                    cursorRow = savedDecCursorRow.coerceIn(0, rows - 1)
                    cursorCol = savedDecCursorCol.coerceIn(0, cols - 1)
                    parseState = ParseState.NORMAL
                }
                'M' -> {
                    reverseIndex()
                    parseState = ParseState.NORMAL
                }
                'c' -> {
                    resetAttributes()
                    activeLink = null
                    applicationCursorKeys = false
                    scrollTop = 0
                    scrollBottom = rows - 1
                    clearScreen(2)
                    cursorRow = 0
                    cursorCol = 0
                    parseState = ParseState.NORMAL
                }
                else -> parseState = ParseState.NORMAL
            }
            ParseState.CSI -> {
                if (ch.code in 0x40..0x7E) {
                    handleCsiSequence(escParams.toString(), ch, replies)
                    parseState = ParseState.NORMAL
                } else if (escParams.length < 128) {
                    escParams.append(ch)
                } else {
                    parseState = ParseState.NORMAL
                }
            }
            ParseState.OSC -> when (ch) {
                '\u0007' -> {
                    handleOscSequence(escParams.toString(), replies)
                    parseState = ParseState.NORMAL
                }
                '\u001B' -> parseState = ParseState.OSC_ESC
                else -> if (escParams.length < 8192) escParams.append(ch) else oscOverflow = true
            }
            ParseState.OSC_ESC -> {
                if (ch == '\\') handleOscSequence(escParams.toString(), replies)
                parseState = ParseState.NORMAL
            }
        }
    }

    private fun handleOscSequence(payload: String, replies: StringBuilder) {
        // Block OSC 52 clipboard read/write attacks (architecture.md §11.2, §15)
        if (payload.startsWith("52;")) {
            blockedOsc52Count++
            return
        }
        if (payload.startsWith("8;")) {
            activeLink = if (oscOverflow) null else payload.split(';', limit = 3).getOrNull(2)
                ?.takeIf { webUri(it) != null }
            return
        }
        when (payload) {
            "10;?" -> replies.append("\u001B]10;rgb:e6e6/eded/f7f7\u001B\\")
            "11;?" -> replies.append("\u001B]11;rgb:0707/0a0a/0f0f\u001B\\")
        }
    }

    private fun putGraphicChar(ch: Char) {
        if (cursorCol >= cols) {
            cursorCol = 0
            lineFeed(softWrap = true)
        }
        primaryGrid[cursorRow][cursorCol] = VtCell(
            ch = ch,
            fgArgb = curFg,
            bgArgb = curBg,
            bold = curBold,
            dim = curDim,
            italic = curItalic,
            underline = curUnderline,
            inverse = curInverse,
            strikethrough = curStrikethrough,
            link = activeLink
        )
        cursorCol++
    }

    private fun lineFeed(softWrap: Boolean = false) {
        wrappedWidths[cursorRow] = if (softWrap) cols else 0
        if (cursorRow == scrollBottom) {
            scrollRegionUp(scrollTop, scrollBottom, 1)
        } else if (cursorRow + 1 < rows) {
            cursorRow++
        } else {
            scrollRegionUp(0, rows - 1, 1)
        }
    }

    private fun reverseIndex() {
        if (cursorRow == scrollTop) {
            scrollRegionDown(scrollTop, scrollBottom, 1)
        } else if (cursorRow > 0) {
            cursorRow--
        }
    }

    private fun scrollRegionUp(top: Int, bottom: Int, count: Int) {
        val t = top.coerceIn(0, rows - 1)
        val b = bottom.coerceIn(t, rows - 1)
        val n = count.coerceIn(1, b - t + 1)
        repeat(n) {
            if (!inAlternateScreen && t == 0 && b == rows - 1) {
                scrollback.addLast(TerminalRow(primaryGrid[0].toList(), wrappedWidths[0]))
                while (scrollback.size > maxScrollbackLines) {
                    scrollback.removeFirst()
                }
            }
            for (r in t until b) {
                primaryGrid[r] = primaryGrid[r + 1]
                wrappedWidths[r] = wrappedWidths[r + 1]
            }
            primaryGrid[b] = Array(cols) { VtCell() }
            wrappedWidths[b] = 0
        }
    }

    private fun scrollRegionDown(top: Int, bottom: Int, count: Int) {
        val t = top.coerceIn(0, rows - 1)
        val b = bottom.coerceIn(t, rows - 1)
        val n = count.coerceIn(1, b - t + 1)
        repeat(n) {
            for (r in b downTo t + 1) {
                primaryGrid[r] = primaryGrid[r - 1]
                wrappedWidths[r] = wrappedWidths[r - 1]
            }
            primaryGrid[t] = Array(cols) { VtCell() }
            wrappedWidths[t] = 0
        }
    }

    private fun handleCsiSequence(rawParams: String, finalByte: Char, replies: StringBuilder) {
        if (finalByte == 'c') {
            when (rawParams) {
                "", "0" -> replies.append("\u001B[?1;0c")
                ">", ">0" -> replies.append("\u001B[>0;0;0c")
            }
            return
        }
        if (rawParams.startsWith("?")) {
            val privCodes = rawParams.removePrefix("?").split(';').mapNotNull { it.toIntOrNull() }
            for (privCode in privCodes) {
                when (privCode) {
                    1 -> {
                        if (finalByte == 'h') applicationCursorKeys = true
                        else if (finalByte == 'l') applicationCursorKeys = false
                    }
                    2004 -> {
                        if (finalByte == 'h') bracketedPasteMode = true
                        else if (finalByte == 'l') bracketedPasteMode = false
                    }
                    2026 -> {
                        if (finalByte == 'h' && !synchronizedOutputActive) {
                            syncHeldSnapshot = buildSnapshotAnnotatedLines()
                            syncStartedAtMs = System.currentTimeMillis()
                            synchronizedOutputActive = true
                        } else if (finalByte == 'l') {
                            synchronizedOutputActive = false
                            syncHeldSnapshot = null
                        }
                    }
                    1049, 47, 1047 -> {
                        if (finalByte == 'h' && !inAlternateScreen) {
                            savedPrimaryGrid = Array(rows) { r -> primaryGrid[r].clone() }
                            savedWrappedWidths = wrappedWidths.copyOf()
                            savedActiveLink = activeLink
                            savedCursorRow = cursorRow
                            savedCursorCol = cursorCol
                            primaryGrid = Array(rows) { Array(cols) { VtCell() } }
                            wrappedWidths = IntArray(rows)
                            activeLink = null
                            scrollTop = 0
                            scrollBottom = rows - 1
                            cursorRow = 0
                            cursorCol = 0
                            inAlternateScreen = true
                        } else if (finalByte == 'l' && inAlternateScreen) {
                            savedPrimaryGrid?.let { primaryGrid = it }
                            savedPrimaryGrid = null
                            wrappedWidths = savedWrappedWidths?.copyOf(rows) ?: IntArray(rows)
                            savedWrappedWidths = null
                            activeLink = savedActiveLink
                            savedActiveLink = null
                            scrollTop = 0
                            scrollBottom = rows - 1
                            cursorRow = savedCursorRow.coerceIn(0, rows - 1)
                            cursorCol = savedCursorCol.coerceIn(0, cols - 1)
                            inAlternateScreen = false
                        }
                    }
                }
            }
            return
        }

        val nums = if (rawParams.isBlank()) emptyList()
        else rawParams.split(';').map { it.toIntOrNull() ?: 0 }

        when (finalByte) {
            'm' -> applySgr(if (nums.isEmpty()) listOf(0) else nums)
            'A' -> cursorRow = (cursorRow - (nums.firstOrNull()?.coerceAtLeast(1) ?: 1)).coerceAtLeast(0)
            'B' -> cursorRow = (cursorRow + (nums.firstOrNull()?.coerceAtLeast(1) ?: 1)).coerceAtMost(rows - 1)
            'C' -> cursorCol = (cursorCol + (nums.firstOrNull()?.coerceAtLeast(1) ?: 1)).coerceAtMost(cols - 1)
            'D' -> cursorCol = (cursorCol - (nums.firstOrNull()?.coerceAtLeast(1) ?: 1)).coerceAtLeast(0)
            'E' -> {
                cursorRow = (cursorRow + (nums.firstOrNull()?.coerceAtLeast(1) ?: 1)).coerceAtMost(rows - 1)
                cursorCol = 0
            }
            'F' -> {
                cursorRow = (cursorRow - (nums.firstOrNull()?.coerceAtLeast(1) ?: 1)).coerceAtLeast(0)
                cursorCol = 0
            }
            'G' -> cursorCol = ((nums.firstOrNull()?.coerceAtLeast(1) ?: 1) - 1).coerceIn(0, cols - 1)
            'd' -> cursorRow = ((nums.firstOrNull()?.coerceAtLeast(1) ?: 1) - 1).coerceIn(0, rows - 1)
            'H', 'f' -> {
                val r = ((nums.getOrNull(0)?.coerceAtLeast(1) ?: 1) - 1).coerceIn(0, rows - 1)
                val c = ((nums.getOrNull(1)?.coerceAtLeast(1) ?: 1) - 1).coerceIn(0, cols - 1)
                cursorRow = r
                cursorCol = c
            }
            'r' -> {
                val top = ((nums.getOrNull(0)?.coerceAtLeast(1) ?: 1) - 1).coerceIn(0, rows - 1)
                val bottom = ((nums.getOrNull(1)?.takeIf { it > 0 } ?: rows) - 1).coerceIn(top, rows - 1)
                scrollTop = top
                scrollBottom = bottom
                cursorRow = 0
                cursorCol = 0
            }
            's' -> {
                savedDecCursorRow = cursorRow
                savedDecCursorCol = cursorCol
            }
            'u' -> {
                cursorRow = savedDecCursorRow.coerceIn(0, rows - 1)
                cursorCol = savedDecCursorCol.coerceIn(0, cols - 1)
            }
            'L' -> if (cursorRow in scrollTop..scrollBottom) {
                scrollRegionDown(cursorRow, scrollBottom, nums.firstOrNull()?.coerceAtLeast(1) ?: 1)
            }
            'M' -> if (cursorRow in scrollTop..scrollBottom) {
                scrollRegionUp(cursorRow, scrollBottom, nums.firstOrNull()?.coerceAtLeast(1) ?: 1)
            }
            'S' -> scrollRegionUp(scrollTop, scrollBottom, nums.firstOrNull()?.coerceAtLeast(1) ?: 1)
            'T' -> scrollRegionDown(scrollTop, scrollBottom, nums.firstOrNull()?.coerceAtLeast(1) ?: 1)
            'P' -> {
                val n = (nums.firstOrNull()?.coerceAtLeast(1) ?: 1).coerceAtMost(cols - cursorCol)
                val row = primaryGrid[cursorRow]
                for (c in cursorCol until cols - n) row[c] = row[c + n]
                for (c in (cols - n).coerceAtLeast(cursorCol) until cols) row[c] = VtCell()
                wrappedWidths[cursorRow] = 0
            }
            '@' -> {
                val n = (nums.firstOrNull()?.coerceAtLeast(1) ?: 1).coerceAtMost(cols - cursorCol)
                val row = primaryGrid[cursorRow]
                for (c in cols - 1 downTo cursorCol + n) row[c] = row[c - n]
                for (c in cursorCol until (cursorCol + n).coerceAtMost(cols)) row[c] = VtCell()
                wrappedWidths[cursorRow] = 0
            }
            'X' -> {
                val n = (nums.firstOrNull()?.coerceAtLeast(1) ?: 1).coerceAtMost(cols - cursorCol)
                val row = primaryGrid[cursorRow]
                for (c in cursorCol until (cursorCol + n).coerceAtMost(cols)) row[c] = VtCell()
            }
            'J' -> clearScreen(nums.firstOrNull() ?: 0)
            'K' -> clearLine(nums.firstOrNull() ?: 0)
            'n' -> when (rawParams) {
                "5" -> replies.append("\u001B[0n")
                "6" -> replies.append("\u001B[${cursorRow + 1};${cursorCol.coerceAtMost(cols - 1) + 1}R")
            }
        }
    }

    private fun clearScreen(mode: Int) {
        when (mode) {
            0 -> {
                for (c in cursorCol until cols) primaryGrid[cursorRow][c] = VtCell()
                for (r in cursorRow + 1 until rows) primaryGrid[r] = Array(cols) { VtCell() }
                wrappedWidths.fill(0, cursorRow, rows)
            }
            1 -> {
                for (r in 0 until cursorRow) primaryGrid[r] = Array(cols) { VtCell() }
                for (c in 0..cursorCol.coerceAtMost(cols - 1)) primaryGrid[cursorRow][c] = VtCell()
                wrappedWidths.fill(0, 0, cursorRow + 1)
            }
            2, 3 -> {
                primaryGrid = Array(rows) { Array(cols) { VtCell() } }
                wrappedWidths.fill(0)
                if (mode == 3) scrollback.clear()
            }
        }
    }

    private fun clearLine(mode: Int) {
        wrappedWidths[cursorRow] = 0
        when (mode) {
            0 -> for (c in cursorCol until cols) primaryGrid[cursorRow][c] = VtCell()
            1 -> for (c in 0..cursorCol.coerceAtMost(cols - 1)) primaryGrid[cursorRow][c] = VtCell()
            2 -> primaryGrid[cursorRow] = Array(cols) { VtCell() }
        }
    }

    private fun resetAttributes() {
        curFg = VtCell.DEFAULT_FG
        curBg = VtCell.DEFAULT_BG
        curBold = false
        curDim = false
        curItalic = false
        curUnderline = false
        curInverse = false
        curStrikethrough = false
    }

    private fun applySgr(codes: List<Int>) {
        var i = 0
        while (i < codes.size) {
            when (val code = codes[i]) {
                0 -> resetAttributes()
                1 -> curBold = true
                2 -> curDim = true
                3 -> curItalic = true
                4 -> curUnderline = true
                7 -> curInverse = true
                9 -> curStrikethrough = true
                22 -> {
                    curBold = false
                    curDim = false
                }
                23 -> curItalic = false
                24 -> curUnderline = false
                27 -> curInverse = false
                29 -> curStrikethrough = false
                in 30..37 -> curFg = ansi16Color(code - 30, bright = curBold)
                39 -> curFg = VtCell.DEFAULT_FG
                in 40..47 -> curBg = ansi16Color(code - 40, bright = false)
                49 -> curBg = VtCell.DEFAULT_BG
                in 90..97 -> curFg = ansi16Color(code - 90, bright = true)
                in 100..107 -> curBg = ansi16Color(code - 100, bright = true)
                38, 48 -> {
                    val isFg = code == 38
                    val mode = codes.getOrNull(i + 1)
                    if (mode == 5 && i + 2 < codes.size) {
                        val color = xterm256Color(codes[i + 2])
                        if (isFg) curFg = color else curBg = color
                        i += 2
                    } else if (mode == 2 && i + 4 < codes.size) {
                        val r = codes[i + 2].coerceIn(0, 255)
                        val g = codes[i + 3].coerceIn(0, 255)
                        val b = codes[i + 4].coerceIn(0, 255)
                        val argb = (0xFFL shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
                        if (isFg) curFg = argb else curBg = argb
                        i += 4
                    }
                }
            }
            i++
        }
    }

    private fun ansi16Color(index: Int, bright: Boolean): Long {
        val normal = longArrayOf(
            0xFF1E293BL, // Black
            0xFFF43F5EL, // Red
            0xFF10B981L, // Green
            0xFFF59E0BL, // Yellow
            0xFF38BDF8L, // Blue
            0xFFA78BFAL, // Magenta
            0xFF2DD4BFL, // Cyan
            0xFFE2E8F0L  // White
        )
        val hi = longArrayOf(
            0xFF64748BL,
            0xFFFB7185L,
            0xFF34D399L,
            0xFFFBBF24L,
            0xFF7DD3FCL,
            0xFFC4B5FDL,
            0xFF5EEAD4L,
            0xFFFFFFFFL
        )
        val arr = if (bright) hi else normal
        return arr[index.coerceIn(0, 7)]
    }

    private fun xterm256Color(n: Int): Long {
        val idx = n.coerceIn(0, 255)
        if (idx < 8) return ansi16Color(idx, false)
        if (idx < 16) return ansi16Color(idx - 8, true)
        if (idx < 232) {
            val cube = idx - 16
            val r = cube / 36 * 51
            val g = cube % 36 / 6 * 51
            val b = cube % 6 * 51
            return (0xFFL shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
        }
        val gray = 8 + (idx - 232) * 10
        return (0xFFL shl 24) or (gray.toLong() shl 16) or (gray.toLong() shl 8) or gray.toLong()
    }

    @Synchronized
    fun snapshotAnnotatedLines(): List<AnnotatedString> {
        if (synchronizedOutputActive) {
            val held = syncHeldSnapshot
            if (held != null && (System.currentTimeMillis() - syncStartedAtMs) < 100L) {
                return held
            }
            // Safety watchdog flush after 100ms so stalled TUIs never freeze UI
            synchronizedOutputActive = false
            syncHeldSnapshot = null
        }
        return buildSnapshotAnnotatedLines()
    }

    private fun buildSnapshotAnnotatedLines(): List<AnnotatedString> {
        val combinedRows = mutableListOf<TerminalRow>()
        if (!inAlternateScreen) {
            combinedRows.addAll(scrollback)
        }
        var lastNonBlankRow = -1
        for (r in 0 until rows) {
            if (primaryGrid[r].any { it.ch != ' ' } || r == cursorRow) {
                lastNonBlankRow = r
            }
        }
        val activeLimit = (lastNonBlankRow + 1).coerceAtLeast(1)
        for (r in 0 until activeLimit) {
            combinedRows += TerminalRow(primaryGrid[r].toList(), wrappedWidths[r])
        }

        val lines = combinedRows.mapIndexed { rowIndex, row ->
            val rowCells = row.cells
            val isCursorLine = (inAlternateScreen && rowIndex == cursorRow) ||
                (!inAlternateScreen && rowIndex == scrollback.size + cursorRow)
            buildAnnotatedString {
                val trimmedEnd = maxOf(rowCells.indexOfLast { it.ch != ' ' }, row.wrappedWidth - 1)
                    .let { if (isCursorLine) maxOf(it, cursorCol) else it }
                if (trimmedEnd < 0) return@buildAnnotatedString
                var linkedUrl: String? = null
                var linkStart = 0
                for (c in 0..trimmedEnd.coerceAtMost(rowCells.lastIndex)) {
                    val cell = rowCells[c]
                    val isCursorCell = isCursorLine && c == cursorCol
                    val start = length
                    if (cell.link != linkedUrl) {
                        linkedUrl?.let { addLink(LinkAnnotation.Url(it, TerminalLinkStyle), linkStart, start) }
                        linkedUrl = cell.link
                        linkStart = start
                    }
                    append(if (isCursorCell && cell.ch == ' ') '▋' else cell.ch)
                    val rawFg = if (isCursorCell && cell.ch == ' ') Color(0xFF38BDF8) else Color(cell.fgArgb)
                    val rawBg = if (cell.bgArgb != 0L) Color(cell.bgArgb) else Color.Unspecified
                    val resolvedFg = when {
                        cell.inverse -> if (rawBg != Color.Unspecified) rawBg else Color(0xFF070A0F)
                        cell.dim -> rawFg.copy(alpha = 0.62f)
                        else -> rawFg
                    }
                    val resolvedBg = if (cell.inverse) rawFg else rawBg
                    val decoration = when {
                        cell.underline && cell.strikethrough -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                        cell.underline -> TextDecoration.Underline
                        cell.strikethrough -> TextDecoration.LineThrough
                        else -> TextDecoration.None
                    }
                    addStyle(
                        SpanStyle(
                            color = resolvedFg,
                            background = resolvedBg,
                            fontWeight = if (cell.bold) FontWeight.Bold else FontWeight.Normal,
                            fontStyle = if (cell.italic) FontStyle.Italic else FontStyle.Normal,
                            textDecoration = decoration
                        ),
                        start,
                        start + 1
                    )
                }
                linkedUrl?.let { addLink(LinkAnnotation.Url(it, TerminalLinkStyle), linkStart, length) }
            }
        }
        return annotateWebLinks(lines, combinedRows.map { it.wrappedWidth > 0 })
    }

    @Synchronized
    fun plainTextTranscript(): String =
        snapshotAnnotatedLines().joinToString("\n") { it.text }
}

private enum class ModifierKeyState {
    OFF,
    LATCHED,
    LOCKED;

    fun next(): ModifierKeyState = when (this) {
        OFF -> LATCHED
        LATCHED -> LOCKED
        LOCKED -> OFF
    }
}

private data class AccessoryKey(val label: String, val payload: ByteArray)

private val TerminalSpecialKeys = listOf(
    AccessoryKey("↑", "\u001B[A".toByteArray()),
    AccessoryKey("↓", "\u001B[B".toByteArray()),
    AccessoryKey("←", "\u001B[D".toByteArray()),
    AccessoryKey("→", "\u001B[C".toByteArray()),
    AccessoryKey("ESC", byteArrayOf(0x1B)),
    AccessoryKey("TAB", byteArrayOf(0x09)),
    AccessoryKey("BKSP", byteArrayOf(0x7F)),
    AccessoryKey("^C", byteArrayOf(0x03)),
    AccessoryKey("^D", byteArrayOf(0x04)),
    AccessoryKey("HOME", "\u001B[H".toByteArray()),
    AccessoryKey("END", "\u001B[F".toByteArray()),
    AccessoryKey("/", "/".toByteArray()),
    AccessoryKey("-", "-".toByteArray()),
    AccessoryKey("|", "|".toByteArray()),
    AccessoryKey("~", "~".toByteArray())
)

@Composable
fun NarutamaTerminalView(
    lines: List<AnnotatedString>,
    modifier: Modifier = Modifier,
    fontSizeSp: Int = 12,
    showAccessoryBar: Boolean = true,
    onSendBytes: (ByteArray) -> Unit,
    onResizeGrid: (cols: Int, rows: Int) -> Unit,
    onOpenFileReference: ((rawPath: String, line: Int, column: Int) -> Unit)? = null
) {
    val forge = LocalForgeColors.current
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val density = LocalDensity.current
    var isAtBottom by remember { mutableStateOf(true) }
    var scrollToBottomSignal by remember { mutableIntStateOf(0) }
    var activeFontSizeSp by remember(fontSizeSp) { mutableFloatStateOf(fontSizeSp.toFloat()) }
    var zoomFeedback by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(zoomFeedback) {
        if (zoomFeedback != null) {
            delay(1100)
            zoomFeedback = null
        }
    }
    val clipboard = LocalClipboard.current.nativeClipboard
    val uriHandler = LocalUriHandler.current
    val recentLink = remember(lines) {
        val urls = lines.takeLast(40).asReversed().flatMap { line ->
            line.getLinkAnnotations(0, line.length).asReversed().mapNotNull { (it.item as? LinkAnnotation.Url)?.url }
        }
        urls.firstOrNull { webUri(it)?.host?.lowercase() !in LoopbackHosts } ?: urls.firstOrNull()
    }
    val recentDeviceCode = remember(lines) {
        val recentText = lines.takeLast(25).joinToString("\n") { it.text }
        if (recentText.contains("code", ignoreCase = true) ||
            recentText.contains("login", ignoreCase = true) ||
            recentText.contains("auth", ignoreCase = true) ||
            recentText.contains("device", ignoreCase = true)
        ) {
            DeviceAuthCodeRegex.findAll(recentText).lastOrNull()?.groupValues?.getOrNull(1)
        } else null
    }
    val recentFileRef = remember(lines, onOpenFileReference) {
        if (onOpenFileReference == null) null
        else lines.takeLast(30).asReversed().firstNotNullOfOrNull { line ->
            TerminalFileReferenceMatcher.findAll(line.text).lastOrNull()
        }
    }
    var linkOpenFailed by remember(recentLink) { mutableStateOf(false) }
    var copiedFeedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback != null) {
            delay(1800)
            copiedFeedback = null
        }
    }

    var inputCommand by remember { mutableStateOf("") }
    var ctrlState by remember { mutableStateOf(ModifierKeyState.OFF) }
    var altState by remember { mutableStateOf(ModifierKeyState.OFF) }
    var directKeyMode by remember { mutableStateOf(false) }
    var pendingMultilinePaste by remember { mutableStateOf<String?>(null) }
    val triggerPaste = {
        val clip = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
        if (clip.isNotEmpty()) {
            if (clip.contains('\n') || clip.contains('\r')) {
                pendingMultilinePaste = clip
            } else if (directKeyMode) {
                onSendBytes(clip.toByteArray(Charsets.UTF_8))
            } else {
                inputCommand += clip
            }
        }
    }
    val submitInput = {
        onSendBytes((inputCommand + "\r").toByteArray(Charsets.UTF_8))
        inputCommand = ""
    }

    // Multiline paste warning dialog (architecture.md §11.2)
    pendingMultilinePaste?.let { textToPaste ->
        AlertDialog(
            onDismissRequest = { pendingMultilinePaste = null },
            title = { Text("Confirm Multiline Terminal Paste") },
            text = {
                Text(
                    "Clipboard contains ${textToPaste.lines().size} lines, which may execute commands immediately in the shell:\n\n" +
                        textToPaste.take(240)
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = {
                            val framed = "\u001B[200~$textToPaste\u001B[201~"
                            onSendBytes(framed.toByteArray(Charsets.UTF_8))
                            pendingMultilinePaste = null
                        }
                    ) {
                        Text("Paste")
                    }
                    Button(
                        onClick = {
                            val framed = "\u001B[200~$textToPaste\u001B[201~\r"
                            onSendBytes(framed.toByteArray(Charsets.UTF_8))
                            pendingMultilinePaste = null
                        }
                    ) {
                        Text("Paste & Enter")
                    }
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingMultilinePaste = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF070A0F))
    ) {
        // VT100/ANSI Fixed-Metric Canvas Cell-Grid Viewport (UX-03b, MUX-03, MUX-06)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            TerminalCanvasGridViewport(
                lines = lines,
                fontSizeSp = activeFontSizeSp,
                scrollToBottomSignal = scrollToBottomSignal,
                onAtBottomChanged = { isAtBottom = it },
                onPinchZoom = { zoom ->
                    val updated = (activeFontSizeSp * zoom).coerceIn(9f, 22f)
                    if (kotlin.math.abs(updated - activeFontSizeSp) >= 0.35f) {
                        activeFontSizeSp = updated
                        zoomFeedback = "${updated.toInt()} sp"
                    }
                },
                onResizeGrid = onResizeGrid,
                onUrlClick = { url ->
                    linkOpenFailed = runCatching { uriHandler.openUri(url) }.isFailure
                },
                onFileReferenceClick = onOpenFileReference?.let { callback ->
                    { ref ->
                        NarutamaHaptics.perform(view, hapticsEnabled, ForgeHapticType.TICK)
                        callback(ref.rawPath, ref.line, ref.column)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            zoomFeedback?.let { label ->
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = forge.elevatedCardBg,
                    border = BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = forge.cyanFocus,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
            if (!isAtBottom && lines.isNotEmpty()) {
                Surface(
                    onClick = { scrollToBottomSignal++ },
                    shape = RoundedCornerShape(999.dp),
                    color = forge.cyanBg,
                    border = BorderStroke(1.dp, forge.cyanFocus),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                ) {
                    Text(
                        text = "↓ Bottom",
                        style = MaterialTheme.typography.labelMedium,
                        color = forge.cyanFocus,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Tactile Developer Terminal Accessory Key Bar (prd.md §7.2, AI-05)
        if (showAccessoryBar) {
            Surface(
                color = forge.panelBg,
                border = BorderStroke(1.dp, forge.hairlineBorder)
            ) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        Surface(
                            onClick = submitInput,
                            shape = RoundedCornerShape(6.dp),
                            color = forge.cyanBg,
                            border = BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.65f))
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                                Text(
                                    text = "↵ Enter",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    color = forge.cyanFocus
                                )
                            }
                        }
                    }

                    item {
                        Surface(
                            onClick = triggerPaste,
                            shape = RoundedCornerShape(6.dp),
                            color = forge.elevatedCardBg,
                            border = BorderStroke(1.dp, forge.hairlineBorder)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Paste",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont)
                                )
                            }
                        }
                    }

                    item {
                        Surface(
                            onClick = {
                                val text = lines.joinToString("\n") { it.text }.trimEnd()
                                if (text.isNotEmpty()) {
                                    clipboard.copyPlainText(text)
                                    copiedFeedback = "Terminal output copied"
                                }
                            },
                            shape = RoundedCornerShape(6.dp),
                            color = forge.elevatedCardBg,
                            border = BorderStroke(1.dp, forge.hairlineBorder)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Copy",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont)
                                )
                            }
                        }
                    }

                    item {
                        val isActive = ctrlState != ModifierKeyState.OFF
                        val isLocked = ctrlState == ModifierKeyState.LOCKED
                        Surface(
                            onClick = {
                                ctrlState = ctrlState.next()
                                NarutamaHaptics.perform(view, hapticsEnabled, ForgeHapticType.TICK)
                            },
                            shape = RoundedCornerShape(6.dp),
                            color = when {
                                isLocked -> forge.cyanFocus
                                isActive -> forge.cyanBg
                                else -> forge.elevatedCardBg
                            },
                            border = BorderStroke(1.dp, if (isActive) forge.cyanFocus else forge.hairlineBorder)
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                                Text(
                                    text = when (ctrlState) {
                                        ModifierKeyState.OFF -> "CTRL"
                                        ModifierKeyState.LATCHED -> "CTRL·"
                                        ModifierKeyState.LOCKED -> "CTRL*"
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    color = when {
                                        isLocked -> Color.Black
                                        isActive -> forge.cyanFocus
                                        else -> MaterialTheme.colorScheme.onSurface
                                    }
                                )
                            }
                        }
                    }

                    item {
                        val isActive = altState != ModifierKeyState.OFF
                        val isLocked = altState == ModifierKeyState.LOCKED
                        Surface(
                            onClick = {
                                altState = altState.next()
                                NarutamaHaptics.perform(view, hapticsEnabled, ForgeHapticType.TICK)
                            },
                            shape = RoundedCornerShape(6.dp),
                            color = when {
                                isLocked -> forge.violetGit
                                isActive -> forge.violetBg
                                else -> forge.elevatedCardBg
                            },
                            border = BorderStroke(1.dp, if (isActive) forge.violetGit else forge.hairlineBorder)
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                                Text(
                                    text = when (altState) {
                                        ModifierKeyState.OFF -> "ALT"
                                        ModifierKeyState.LATCHED -> "ALT·"
                                        ModifierKeyState.LOCKED -> "ALT*"
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    color = when {
                                        isLocked -> Color.Black
                                        isActive -> forge.violetGit
                                        else -> MaterialTheme.colorScheme.onSurface
                                    }
                                )
                            }
                        }
                    }

                    item {
                        var scrubAccumPx by remember { mutableFloatStateOf(0f) }
                        val stepPx = with(density) { 18.dp.toPx() }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = forge.elevatedCardBg,
                            border = BorderStroke(1.dp, forge.hairlineBorder),
                            modifier = Modifier.pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragEnd = { scrubAccumPx = 0f },
                                    onDragCancel = { scrubAccumPx = 0f }
                                ) { change, dragAmount ->
                                    change.consume()
                                    scrubAccumPx += dragAmount
                                    while (scrubAccumPx >= stepPx) {
                                        onSendBytes("\u001B[C".toByteArray())
                                        NarutamaHaptics.perform(view, hapticsEnabled, ForgeHapticType.TICK)
                                        scrubAccumPx -= stepPx
                                    }
                                    while (scrubAccumPx <= -stepPx) {
                                        onSendBytes("\u001B[D".toByteArray())
                                        NarutamaHaptics.perform(view, hapticsEnabled, ForgeHapticType.TICK)
                                        scrubAccumPx += stepPx
                                    }
                                }
                            }
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                                Text(
                                    text = "◀ ╍ ▶",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    color = forge.cyanFocus
                                )
                            }
                        }
                    }

                    items(TerminalSpecialKeys) { key ->
                        Surface(
                            onClick = {
                                onSendBytes(key.payload)
                                NarutamaHaptics.perform(view, hapticsEnabled, ForgeHapticType.TICK)
                            },
                            shape = RoundedCornerShape(6.dp),
                            color = forge.elevatedCardBg,
                            border = BorderStroke(1.dp, forge.hairlineBorder)
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                                Text(
                                    text = key.label,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }

        if (recentLink != null || recentDeviceCode != null || recentFileRef != null || copiedFeedback != null) {
            Surface(
                color = forge.cyanBg,
                border = BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (recentLink != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (linkOpenFailed) "Could not open browser" else "Agent / Login Link Detected",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (linkOpenFailed) forge.amberWarning else forge.cyanFocus
                                )
                                Text(
                                    text = recentLink,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedButton(
                                onClick = {
                                    clipboard.copyPlainText(recentLink)
                                    copiedFeedback = "Link copied"
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("Copy URL", style = MaterialTheme.typography.labelSmall)
                            }
                            Button(
                                onClick = {
                                    linkOpenFailed = runCatching { uriHandler.openUri(recentLink) }.isFailure
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("Open ↗", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    if (recentDeviceCode != null || recentFileRef != null || copiedFeedback != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (recentFileRef != null && onOpenFileReference != null) {
                                Surface(
                                    onClick = {
                                        NarutamaHaptics.perform(view, hapticsEnabled, ForgeHapticType.TICK)
                                        onOpenFileReference(recentFileRef.rawPath, recentFileRef.line, recentFileRef.column)
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    color = forge.elevatedCardBg,
                                    border = BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.55f))
                                ) {
                                    Text(
                                        text = "↗ ${recentFileRef.displayLabel}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                        color = forge.cyanFocus,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            if (recentDeviceCode != null) {
                                Surface(
                                    onClick = {
                                        clipboard.copyPlainText(recentDeviceCode)
                                        copiedFeedback = "Device code $recentDeviceCode copied"
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    color = forge.emeraldBg,
                                    border = BorderStroke(1.dp, forge.emeraldVerified.copy(alpha = 0.6f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "Copy Code: $recentDeviceCode",
                                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                            color = forge.emeraldVerified
                                        )
                                    }
                                }
                            }
                            copiedFeedback?.let { msg ->
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = forge.emeraldVerified
                                )
                            }
                        }
                    }
                }
            }
        }

        // Keyboard / Prompt Input Bar
        Surface(
            color = forge.panelBg,
            border = BorderStroke(1.dp, forge.hairlineBorder)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = { directKeyMode = !directKeyMode },
                    shape = RoundedCornerShape(8.dp),
                    color = if (directKeyMode) forge.cyanBg else forge.elevatedCardBg,
                    border = BorderStroke(1.dp, if (directKeyMode) forge.cyanFocus else forge.hairlineBorder)
                ) {
                    Text(
                        text = if (directKeyMode) "TUI" else "Line",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (directKeyMode) forge.cyanFocus else forge.mutedText,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
                    )
                }
                OutlinedTextField(
                    value = inputCommand,
                    onValueChange = { next ->
                        if (ctrlState != ModifierKeyState.OFF && next.length == 1) {
                            val ch = next[0].uppercaseChar()
                            if (ch in 'A'..'Z') {
                                val ctrlByte = (ch.code - 64).toByte()
                                onSendBytes(byteArrayOf(ctrlByte))
                                if (ctrlState == ModifierKeyState.LATCHED) ctrlState = ModifierKeyState.OFF
                                inputCommand = ""
                                return@OutlinedTextField
                            }
                        }
                        if (altState != ModifierKeyState.OFF && next.length == 1) {
                            onSendBytes("\u001B${next[0]}".toByteArray(Charsets.UTF_8))
                            if (altState == ModifierKeyState.LATCHED) altState = ModifierKeyState.OFF
                            inputCommand = ""
                            return@OutlinedTextField
                        }
                        if (directKeyMode) {
                            if (next.isNotEmpty()) {
                                onSendBytes(next.toByteArray(Charsets.UTF_8))
                            } else if (inputCommand.isNotEmpty()) {
                                onSendBytes(byteArrayOf(0x7F))
                            }
                            inputCommand = ""
                            return@OutlinedTextField
                        }
                        inputCommand = next
                    },
                    placeholder = {
                        Text(
                            when {
                                ctrlState == ModifierKeyState.LOCKED -> "CTRL locked — press letter..."
                                ctrlState == ModifierKeyState.LATCHED -> "Press letter for CTRL+<key>..."
                                altState == ModifierKeyState.LOCKED -> "ALT locked — press key..."
                                altState == ModifierKeyState.LATCHED -> "Press key for ALT+<key>..."
                                directKeyMode -> "Direct TUI keystroke mode..."
                                else -> "Send prompt or shell command..."
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont)
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = NarutamaMonoFont),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitInput() }),
                    trailingIcon = {
                        IconButton(onClick = triggerPaste) {
                            Text(
                                text = "Paste",
                                color = forge.mutedText,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                            )
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .onPreviewKeyEvent { ev ->
                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (ev.key) {
                                Key.Enter, Key.NumPadEnter -> {
                                    submitInput()
                                    true
                                }
                                Key.Escape -> {
                                    onSendBytes(byteArrayOf(0x1B))
                                    true
                                }
                                Key.Tab -> {
                                    onSendBytes(byteArrayOf(0x09))
                                    true
                                }
                                Key.DirectionUp -> if (directKeyMode || inputCommand.isEmpty()) {
                                    onSendBytes("\u001B[A".toByteArray())
                                    true
                                } else false
                                Key.DirectionDown -> if (directKeyMode || inputCommand.isEmpty()) {
                                    onSendBytes("\u001B[B".toByteArray())
                                    true
                                } else false
                                Key.DirectionLeft -> if (directKeyMode || inputCommand.isEmpty()) {
                                    onSendBytes("\u001B[D".toByteArray())
                                    true
                                } else false
                                Key.DirectionRight -> if (directKeyMode || inputCommand.isEmpty()) {
                                    onSendBytes("\u001B[C".toByteArray())
                                    true
                                } else false
                                else -> false
                            }
                        }
                )
                Button(
                    onClick = submitInput,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text("Enter")
                }
            }
        }
    }
}
