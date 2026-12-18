package id.narutama.webkit.terminal

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * High-performance fixed-metric Canvas cell-grid terminal renderer (prd.md UX-03b, MUX-03, MUX-06).
 *
 * Eliminates Compose LazyColumn per-row text layout jitter and pixel seams between Unicode
 * box-drawing characters (`╭─╮│╰─╯`) by drawing only visible rows directly on Android Canvas
 * with pixel-snapped vector geometry for box-drawing and block-element glyphs.
 */
@Composable
internal fun TerminalCanvasGridViewport(
    lines: List<AnnotatedString>,
    fontSizeSp: Float,
    scrollToBottomSignal: Int,
    onAtBottomChanged: (Boolean) -> Unit,
    onPinchZoom: (Float) -> Unit,
    onResizeGrid: (cols: Int, rows: Int) -> Unit,
    onUrlClick: (String) -> Unit,
    onFileReferenceClick: ((TerminalFileReference) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val resources = LocalResources.current
    val density = LocalDensity.current
    val effectiveFontSp = fontSizeSp.coerceIn(9f, 22f)
    val fontSizePx = with(density) { effectiveFontSp.sp.toPx() }
    val padPx = with(density) { 10.dp.toPx() }

    val regularTypeface = remember(resources) {
        Typeface.MONOSPACE
    }
    val boldTypeface = remember(regularTypeface) {
        Typeface.create(regularTypeface, Typeface.BOLD)
    }
    val italicTypeface = remember(regularTypeface) {
        Typeface.create(regularTypeface, Typeface.ITALIC)
    }
    val boldItalicTypeface = remember(boldTypeface) {
        Typeface.create(boldTypeface, Typeface.BOLD_ITALIC)
    }

    val textPaint = remember(regularTypeface, fontSizePx) {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = regularTypeface
            textSize = fontSizePx
        }
    }
    val bgPaint = remember { Paint().apply { style = Paint.Style.FILL } }
    val linePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.SQUARE
            strokeJoin = Paint.Join.MITER
        }
    }

    val metrics = remember(textPaint, fontSizePx) {
        val fm = textPaint.fontMetrics
        val cellW = textPaint.measureText("M").coerceAtLeast(6f)
        val cellH = ceil((fm.descent - fm.ascent + fm.leading).toDouble()).toFloat().coerceAtLeast(12f)
        val baseline = -fm.ascent
        TerminalCellMetrics(cellW = cellW, cellH = cellH, baseline = baseline)
    }

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var scrollOffsetPx by remember { mutableFloatStateOf(0f) }
    var stickToBottom by remember { mutableStateOf(true) }

    val totalContentHeight = lines.size * metrics.cellH + padPx * 2f
    val maxScrollPx = (totalContentHeight - viewportSize.height).coerceAtLeast(0f)

    // Keep scroll offset clamped and auto-stick to bottom when new lines arrive
    LaunchedEffect(lines.size, maxScrollPx, scrollToBottomSignal) {
        if (stickToBottom) {
            scrollOffsetPx = maxScrollPx
        } else {
            scrollOffsetPx = scrollOffsetPx.coerceIn(0f, maxScrollPx)
        }
    }
    LaunchedEffect(scrollToBottomSignal) {
        if (scrollToBottomSignal > 0) {
            stickToBottom = true
            scrollOffsetPx = maxScrollPx
            onAtBottomChanged(true)
        }
    }

    // Debounced PTY grid resize on viewport size or zoom changes (MUX-03)
    val latestResizeGrid by rememberUpdatedState(onResizeGrid)
    LaunchedEffect(viewportSize, metrics.cellW, metrics.cellH) {
        if (viewportSize.width > 0 && viewportSize.height > 0) {
            delay(110L)
            val usableW = (viewportSize.width - padPx * 2f).coerceAtLeast(metrics.cellW)
            val usableH = (viewportSize.height - padPx * 2f).coerceAtLeast(metrics.cellH)
            val cols = (usableW / metrics.cellW).toInt().coerceIn(40, 240)
            val rows = (usableH / metrics.cellH).toInt().coerceIn(12, 100)
            latestResizeGrid(cols, rows)
        }
    }

    val latestLines by rememberUpdatedState(lines)
    val latestMetrics by rememberUpdatedState(metrics)
    val latestMaxScroll by rememberUpdatedState(maxScrollPx)
    val latestOnUrlClick by rememberUpdatedState(onUrlClick)
    val latestOnFileRefClick by rememberUpdatedState(onFileReferenceClick)
    val latestOnPinchZoom by rememberUpdatedState(onPinchZoom)

    val scrollableState = rememberScrollableState { delta ->
        val currentMax = latestMaxScroll
        val previous = scrollOffsetPx
        val next = (previous - delta).coerceIn(0f, currentMax)
        scrollOffsetPx = next
        val atBottom = currentMax <= 0f || next >= currentMax - latestMetrics.cellH * 1.5f
        stickToBottom = atBottom
        onAtBottomChanged(atBottom)
        previous - next
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
            .scrollable(
                state = scrollableState,
                orientation = Orientation.Vertical
            )
            // 2-finger pinch-to-zoom without blocking 1-finger scroll or tap
            .pointerInput(Unit) {
                awaitEachGesture {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            val zoom = event.calculateZoom()
                            if (abs(zoom - 1f) > 0.015f) {
                                latestOnPinchZoom(zoom)
                                pressed.forEach { it.consume() }
                            }
                        }
                    }
                }
            }
            // Tap hit-testing for OSC 8 URLs, plain URLs, and clickable File:Line references (MUX-06)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val m = latestMetrics
                    val rowIdx = floor(((offset.y + scrollOffsetPx - padPx) / m.cellH).toDouble()).toInt()
                    val colIdx = floor(((offset.x - padPx) / m.cellW).toDouble()).toInt()
                    val row = latestLines.getOrNull(rowIdx) ?: return@detectTapGestures
                    if (colIdx < 0 || colIdx >= row.length) return@detectTapGestures

                    // 1. Check URL link annotation at tapped column
                    val urlHit = row.getLinkAnnotations(colIdx, (colIdx + 1).coerceAtMost(row.length))
                        .firstNotNullOfOrNull { (it.item as? LinkAnnotation.Url)?.url }
                    if (urlHit != null) {
                        latestOnUrlClick(urlHit)
                        return@detectTapGestures
                    }

                    // 2. Check File:Line[:Col] reference at tapped column
                    val fileRefCallback = latestOnFileRefClick
                    if (fileRefCallback != null) {
                        val ref = TerminalFileReferenceMatcher.findAtOffset(row.text, colIdx)
                        if (ref != null) {
                            fileRefCallback(ref)
                        }
                    }
                }
            }
    ) {
        val currentLines = lines
        if (currentLines.isEmpty()) return@Canvas

        val cellW = metrics.cellW
        val cellH = metrics.cellH
        val baseline = metrics.baseline
        val firstVisible = floor(((scrollOffsetPx - padPx) / cellH).toDouble()).toInt().coerceAtLeast(0)
        val lastVisible = ceil(((scrollOffsetPx + size.height - padPx) / cellH).toDouble()).toInt()
            .coerceAtMost(currentLines.lastIndex)

        val defaultFgArgb = VtCell.DEFAULT_FG.toInt()
        val linkFgArgb = Color(0xFF38BDF8).toArgb()
        val fileRefUnderlineArgb = Color(0xFF2DD4BF).toArgb()

        drawIntoCanvas { composeCanvas ->
            val nativeCanvas = composeCanvas.nativeCanvas
            val strokeThin = max(1.2f, cellW * 0.14f)
            val strokeThick = max(2.2f, cellW * 0.24f)

            for (rowIdx in firstVisible..lastVisible) {
                val annotated = currentLines[rowIdx]
                val text = annotated.text
                if (text.isEmpty()) continue

                val rowTop = padPx + rowIdx * cellH - scrollOffsetPx
                val rowBottom = rowTop + cellH
                if (rowBottom < 0f || rowTop > size.height) continue

                val len = text.length
                val fgArr = IntArray(len) { defaultFgArgb }
                val bgArr = IntArray(len)
                val flagsArr = IntArray(len) // bit 0=bold, 1=italic, 2=underline, 3=strike

                // Apply SpanStyles from AnnotatedString
                for (range in annotated.spanStyles) {
                    val s = range.start.coerceIn(0, len)
                    val e = range.end.coerceIn(s, len)
                    if (s >= e) continue
                    val style: SpanStyle = range.item
                    val fg = if (style.color != Color.Unspecified) style.color.toArgb() else Int.MIN_VALUE
                    val bg = if (style.background != Color.Unspecified) style.background.toArgb() else 0
                    val isBold = style.fontWeight == FontWeight.Bold
                    val isItalic = style.fontStyle == FontStyle.Italic
                    val isUnder = style.textDecoration?.contains(TextDecoration.Underline) == true
                    val isStrike = style.textDecoration?.contains(TextDecoration.LineThrough) == true
                    val flagBits = (if (isBold) 1 else 0) or
                        (if (isItalic) 2 else 0) or
                        (if (isUnder) 4 else 0) or
                        (if (isStrike) 8 else 0)
                    for (c in s until e) {
                        if (fg != Int.MIN_VALUE) fgArr[c] = fg
                        if (bg != 0) bgArr[c] = bg
                        flagsArr[c] = flagsArr[c] or flagBits
                    }
                }

                // Highlight URL links
                for (link in annotated.getLinkAnnotations(0, len)) {
                    val s = link.start.coerceIn(0, len)
                    val e = link.end.coerceIn(s, len)
                    for (c in s until e) {
                        fgArr[c] = linkFgArgb
                        flagsArr[c] = flagsArr[c] or 4
                    }
                }

                // Highlight File:Line[:Col] references when clickable handler is attached
                if (onFileReferenceClick != null && text.contains(':')) {
                    for (ref in TerminalFileReferenceMatcher.findAll(text)) {
                        val s = ref.startIndex.coerceIn(0, len)
                        val e = ref.endIndex.coerceIn(s, len)
                        for (c in s until e) {
                            flagsArr[c] = flagsArr[c] or 4
                            if (fgArr[c] == defaultFgArgb) {
                                fgArr[c] = fileRefUnderlineArgb
                            }
                        }
                    }
                }

                // Pass 1: Draw contiguous cell background spans
                var col = 0
                while (col < len) {
                    val bg = bgArr[col]
                    if (bg != 0) {
                        var endCol = col + 1
                        while (endCol < len && bgArr[endCol] == bg) endCol++
                        bgPaint.color = bg
                        nativeCanvas.drawRect(
                            padPx + col * cellW,
                            rowTop,
                            padPx + endCol * cellW,
                            rowBottom,
                            bgPaint
                        )
                        col = endCol
                    } else {
                        col++
                    }
                }

                // Pass 2: Draw glyphs (vector geometry for box-drawing/blocks, batched runs for text)
                col = 0
                while (col < len) {
                    val ch = text[col]
                    val fg = fgArr[col]
                    val flags = flagsArr[col]

                    if (isBoxOrBlockChar(ch)) {
                        val cellLeft = padPx + col * cellW
                        drawBoxOrBlockGlyph(
                            canvas = nativeCanvas,
                            ch = ch,
                            left = cellLeft,
                            top = rowTop,
                            w = cellW,
                            h = cellH,
                            fgArgb = fg,
                            strokeThin = strokeThin,
                            strokeThick = strokeThick,
                            fillPaint = bgPaint,
                            strokePaint = linePaint
                        )
                        col++
                        continue
                    }

                    if (ch == ' ' && (flags and 12) == 0) {
                        col++
                        continue
                    }

                    var endCol = col + 1
                    while (
                        endCol < len &&
                        !isBoxOrBlockChar(text[endCol]) &&
                        fgArr[endCol] == fg &&
                        flagsArr[endCol] == flags
                    ) {
                        endCol++
                    }

                    val isBold = (flags and 1) != 0
                    val isItalic = (flags and 2) != 0
                    val isUnder = (flags and 4) != 0
                    val isStrike = (flags and 8) != 0

                    textPaint.color = fg
                    textPaint.typeface = when {
                        isBold && isItalic -> boldItalicTypeface
                        isBold -> boldTypeface
                        isItalic -> italicTypeface
                        else -> regularTypeface
                    }
                    textPaint.isUnderlineText = isUnder
                    textPaint.isStrikeThruText = isStrike

                    nativeCanvas.drawText(
                        text,
                        col,
                        endCol,
                        padPx + col * cellW,
                        rowTop + baseline,
                        textPaint
                    )
                    col = endCol
                }
            }
        }
    }
}

private data class TerminalCellMetrics(
    val cellW: Float,
    val cellH: Float,
    val baseline: Float
)

internal fun isBoxOrBlockChar(ch: Char): Boolean {
    val code = ch.code
    return code in 0x2500..0x257F || code in 0x2580..0x259F
}

/**
 * Draws pixel-snapped vector geometry for Unicode Box Drawing (U+2500..257F) and
 * Block Elements (U+2580..259F) so TUI borders connect seamlessly with zero inter-row gaps.
 */
private fun drawBoxOrBlockGlyph(
    canvas: android.graphics.Canvas,
    ch: Char,
    left: Float,
    top: Float,
    w: Float,
    h: Float,
    fgArgb: Int,
    strokeThin: Float,
    strokeThick: Float,
    fillPaint: Paint,
    strokePaint: Paint
) {
    val right = left + w
    val bottom = top + h
    val cx = left + w * 0.5f
    val cy = top + h * 0.5f

    // Block elements (U+2580..259F)
    when (ch) {
        '█' -> {
            fillPaint.color = fgArgb
            canvas.drawRect(left, top, right, bottom, fillPaint)
            return
        }
        '▀' -> {
            fillPaint.color = fgArgb
            canvas.drawRect(left, top, right, cy, fillPaint)
            return
        }
        '▄' -> {
            fillPaint.color = fgArgb
            canvas.drawRect(left, cy, right, bottom, fillPaint)
            return
        }
        '▌' -> {
            fillPaint.color = fgArgb
            canvas.drawRect(left, top, cx, bottom, fillPaint)
            return
        }
        '▐' -> {
            fillPaint.color = fgArgb
            canvas.drawRect(cx, top, right, bottom, fillPaint)
            return
        }
        '▋' -> {
            fillPaint.color = fgArgb
            canvas.drawRect(left, top, left + w * 0.75f, bottom, fillPaint)
            return
        }
        '░' -> {
            fillPaint.color = (fgArgb and 0x00FFFFFF) or (0x40 shl 24)
            canvas.drawRect(left, top, right, bottom, fillPaint)
            return
        }
        '▒' -> {
            fillPaint.color = (fgArgb and 0x00FFFFFF) or (0x80 shl 24)
            canvas.drawRect(left, top, right, bottom, fillPaint)
            return
        }
        '▓' -> {
            fillPaint.color = (fgArgb and 0x00FFFFFF) or (0xBF shl 24)
            canvas.drawRect(left, top, right, bottom, fillPaint)
            return
        }
    }

    // Box drawing lines and corners
    strokePaint.color = fgArgb
    strokePaint.strokeWidth = strokeThin
    val radius = min(w, h) * 0.45f
    val dblGap = max(1.5f, strokeThin * 1.15f)

    when (ch) {
        '─', '╌', '┄', '┈' -> canvas.drawLine(left, cy, right, cy, strokePaint)
        '━', '╍', '┅', '┉' -> {
            strokePaint.strokeWidth = strokeThick
            canvas.drawLine(left, cy, right, cy, strokePaint)
        }
        '│', '╎', '┆', '┊' -> canvas.drawLine(cx, top, cx, bottom, strokePaint)
        '┃', '╏', '┇', '┋' -> {
            strokePaint.strokeWidth = strokeThick
            canvas.drawLine(cx, top, cx, bottom, strokePaint)
        }
        '┌', '┏' -> {
            if (ch == '┏') strokePaint.strokeWidth = strokeThick
            canvas.drawLine(cx, cy, right, cy, strokePaint)
            canvas.drawLine(cx, cy, cx, bottom, strokePaint)
        }
        '┐', '┓' -> {
            if (ch == '┓') strokePaint.strokeWidth = strokeThick
            canvas.drawLine(left, cy, cx, cy, strokePaint)
            canvas.drawLine(cx, cy, cx, bottom, strokePaint)
        }
        '└', '┗' -> {
            if (ch == '┗') strokePaint.strokeWidth = strokeThick
            canvas.drawLine(cx, top, cx, cy, strokePaint)
            canvas.drawLine(cx, cy, right, cy, strokePaint)
        }
        '┘', '┛' -> {
            if (ch == '┛') strokePaint.strokeWidth = strokeThick
            canvas.drawLine(cx, top, cx, cy, strokePaint)
            canvas.drawLine(left, cy, cx, cy, strokePaint)
        }
        '╭' -> {
            canvas.drawLine(cx + radius, cy, right, cy, strokePaint)
            canvas.drawLine(cx, cy + radius, cx, bottom, strokePaint)
            canvas.drawArc(RectF(cx, cy, cx + radius * 2f, cy + radius * 2f), 180f, 90f, false, strokePaint)
        }
        '╮' -> {
            canvas.drawLine(left, cy, cx - radius, cy, strokePaint)
            canvas.drawLine(cx, cy + radius, cx, bottom, strokePaint)
            canvas.drawArc(RectF(cx - radius * 2f, cy, cx, cy + radius * 2f), 270f, 90f, false, strokePaint)
        }
        '╰' -> {
            canvas.drawLine(cx, top, cx, cy - radius, strokePaint)
            canvas.drawLine(cx + radius, cy, right, cy, strokePaint)
            canvas.drawArc(RectF(cx, cy - radius * 2f, cx + radius * 2f, cy), 90f, 90f, false, strokePaint)
        }
        '╯' -> {
            canvas.drawLine(cx, top, cx, cy - radius, strokePaint)
            canvas.drawLine(left, cy, cx - radius, cy, strokePaint)
            canvas.drawArc(RectF(cx - radius * 2f, cy - radius * 2f, cx, cy), 0f, 90f, false, strokePaint)
        }
        '├', '┣' -> {
            if (ch == '┣') strokePaint.strokeWidth = strokeThick
            canvas.drawLine(cx, top, cx, bottom, strokePaint)
            canvas.drawLine(cx, cy, right, cy, strokePaint)
        }
        '┤', '┫' -> {
            if (ch == '┫') strokePaint.strokeWidth = strokeThick
            canvas.drawLine(cx, top, cx, bottom, strokePaint)
            canvas.drawLine(left, cy, cx, cy, strokePaint)
        }
        '┬', '┳' -> {
            if (ch == '┳') strokePaint.strokeWidth = strokeThick
            canvas.drawLine(left, cy, right, cy, strokePaint)
            canvas.drawLine(cx, cy, cx, bottom, strokePaint)
        }
        '┴', '┻' -> {
            if (ch == '┻') strokePaint.strokeWidth = strokeThick
            canvas.drawLine(left, cy, right, cy, strokePaint)
            canvas.drawLine(cx, top, cx, cy, strokePaint)
        }
        '┼', '╋' -> {
            if (ch == '╋') strokePaint.strokeWidth = strokeThick
            canvas.drawLine(left, cy, right, cy, strokePaint)
            canvas.drawLine(cx, top, cx, bottom, strokePaint)
        }
        '═' -> {
            canvas.drawLine(left, cy - dblGap, right, cy - dblGap, strokePaint)
            canvas.drawLine(left, cy + dblGap, right, cy + dblGap, strokePaint)
        }
        '║' -> {
            canvas.drawLine(cx - dblGap, top, cx - dblGap, bottom, strokePaint)
            canvas.drawLine(cx + dblGap, top, cx + dblGap, bottom, strokePaint)
        }
        '╔' -> {
            canvas.drawLine(cx - dblGap, cy - dblGap, right, cy - dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, cy + dblGap, right, cy + dblGap, strokePaint)
            canvas.drawLine(cx - dblGap, cy - dblGap, cx - dblGap, bottom, strokePaint)
            canvas.drawLine(cx + dblGap, cy + dblGap, cx + dblGap, bottom, strokePaint)
        }
        '╗' -> {
            canvas.drawLine(left, cy - dblGap, cx + dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(left, cy + dblGap, cx - dblGap, cy + dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, cy - dblGap, cx + dblGap, bottom, strokePaint)
            canvas.drawLine(cx - dblGap, cy + dblGap, cx - dblGap, bottom, strokePaint)
        }
        '╚' -> {
            canvas.drawLine(cx - dblGap, top, cx - dblGap, cy + dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, top, cx + dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(cx - dblGap, cy + dblGap, right, cy + dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, cy - dblGap, right, cy - dblGap, strokePaint)
        }
        '╝' -> {
            canvas.drawLine(cx + dblGap, top, cx + dblGap, cy + dblGap, strokePaint)
            canvas.drawLine(cx - dblGap, top, cx - dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(left, cy + dblGap, cx + dblGap, cy + dblGap, strokePaint)
            canvas.drawLine(left, cy - dblGap, cx - dblGap, cy - dblGap, strokePaint)
        }
        '╠' -> {
            canvas.drawLine(cx - dblGap, top, cx - dblGap, bottom, strokePaint)
            canvas.drawLine(cx + dblGap, top, cx + dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, cy + dblGap, cx + dblGap, bottom, strokePaint)
            canvas.drawLine(cx + dblGap, cy - dblGap, right, cy - dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, cy + dblGap, right, cy + dblGap, strokePaint)
        }
        '╣' -> {
            canvas.drawLine(cx + dblGap, top, cx + dblGap, bottom, strokePaint)
            canvas.drawLine(cx - dblGap, top, cx - dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(cx - dblGap, cy + dblGap, cx - dblGap, bottom, strokePaint)
            canvas.drawLine(left, cy - dblGap, cx - dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(left, cy + dblGap, cx - dblGap, cy + dblGap, strokePaint)
        }
        '╦' -> {
            canvas.drawLine(left, cy - dblGap, right, cy - dblGap, strokePaint)
            canvas.drawLine(left, cy + dblGap, cx - dblGap, cy + dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, cy + dblGap, right, cy + dblGap, strokePaint)
            canvas.drawLine(cx - dblGap, cy + dblGap, cx - dblGap, bottom, strokePaint)
            canvas.drawLine(cx + dblGap, cy + dblGap, cx + dblGap, bottom, strokePaint)
        }
        '╩' -> {
            canvas.drawLine(left, cy + dblGap, right, cy + dblGap, strokePaint)
            canvas.drawLine(left, cy - dblGap, cx - dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, cy - dblGap, right, cy - dblGap, strokePaint)
            canvas.drawLine(cx - dblGap, top, cx - dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, top, cx + dblGap, cy - dblGap, strokePaint)
        }
        '╬' -> {
            canvas.drawLine(left, cy - dblGap, cx - dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, cy - dblGap, right, cy - dblGap, strokePaint)
            canvas.drawLine(left, cy + dblGap, cx - dblGap, cy + dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, cy + dblGap, right, cy + dblGap, strokePaint)
            canvas.drawLine(cx - dblGap, top, cx - dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(cx + dblGap, top, cx + dblGap, cy - dblGap, strokePaint)
            canvas.drawLine(cx - dblGap, cy + dblGap, cx - dblGap, bottom, strokePaint)
            canvas.drawLine(cx + dblGap, cy + dblGap, cx + dblGap, bottom, strokePaint)
        }
        '╵' -> canvas.drawLine(cx, top, cx, cy, strokePaint)
        '╷' -> canvas.drawLine(cx, cy, cx, bottom, strokePaint)
        '╴' -> canvas.drawLine(left, cy, cx, cy, strokePaint)
        '╶' -> canvas.drawLine(cx, cy, right, cy, strokePaint)
        else -> {
            // Fallback: draw light cross/dash so unknown box chars still render cleanly
            canvas.drawLine(left, cy, right, cy, strokePaint)
        }
    }
}
