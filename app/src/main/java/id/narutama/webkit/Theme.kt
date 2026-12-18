package id.narutama.webkit

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Narutama Precision Obsidian-Pine IDE Tokens (synced with docs/design/narutama-ui-ux.figcraft)
internal val BgCanvas = Color(0xFF0B0F0D)
internal val BgSurface = Color(0xFF111714)
internal val BgElevated = Color(0xFF17201B)
internal val BgHover = Color(0xFF1E2A23)
internal val BgEditor = Color(0xFF0E1411)

internal val BorderSubtle = Color(0xFF233128)
internal val BorderStrong = Color(0xFF34483B)

internal val AccentMint = Color(0xFF7CEEA6)
internal val AccentMintBright = Color(0xFFA8F4B8)
internal val AccentMintDim = Color(0xFF143020)
internal val AccentMintInk = Color(0xFF0B2416)

internal val AccentCyan = Color(0xFF7DD3FC)
internal val AccentCyanDim = Color(0xFF112938)
internal val AccentCyanBorder = Color(0xFF234B63)

internal val AccentAmber = Color(0xFFFBBF24)
internal val AccentAmberDim = Color(0xFF30240D)
internal val AccentAmberBorder = Color(0xFF543F14)

internal val AccentCoral = Color(0xFFFB7185)
internal val AccentCoralDim = Color(0xFF34141B)
internal val AccentCoralBorder = Color(0xFF5A222E)

internal val AccentViolet = Color(0xFFC4B5FD)
internal val AccentVioletDim = Color(0xFF241B38)
internal val AccentVioletBorder = Color(0xFF3E2E63)

internal val TextPrimary = Color(0xFFEDF3EE)
internal val TextSecondary = Color(0xFF9BB0A1)
internal val TextMuted = Color(0xFF687C6E)

// Compatibility aliases used across existing files
internal val Ink = BgCanvas
internal val Panel = BgSurface
internal val Line = BorderSubtle
internal val Muted = TextSecondary
internal val Mint = AccentMint
internal val Cream = TextPrimary
internal val Amber = AccentAmber
internal val Error = AccentCoral

internal enum class WindowMode {
    COMPACT,  // < 600dp (Phone portrait)
    MEDIUM,   // 600..839dp (Phone landscape / foldable / small split)
    DEX,      // 840..1179dp (Tablet / Samsung DeX window)
    DESKTOP;  // >= 1180dp (Samsung DeX fullscreen / external monitor)

    val isRail get() = this != COMPACT
    val isWide get() = this == DEX || this == DESKTOP
    val isDesktop get() = this == DESKTOP
}

internal fun resolveWindowMode(widthDp: Dp): WindowMode = when {
    widthDp >= 1180.dp -> WindowMode.DESKTOP
    widthDp >= 840.dp -> WindowMode.DEX
    widthDp >= 600.dp -> WindowMode.MEDIUM
    else -> WindowMode.COMPACT
}

internal fun isDexConfiguration(config: Configuration): Boolean = runCatching {
    val field = config.javaClass.getField("semDesktopModeEnabled")
    val enabled = config.javaClass.getField("SEM_DESKTOP_MODE_ENABLED").getInt(null)
    field.getInt(config) == enabled
}.getOrDefault(false)

internal enum class AppSection(val label: String, val shortLabel: String, val glyph: String) {
    WORKSPACE("Proyek", "Proyek", "[]"),
    AI_CLI("AI CLI", "AI CLI", ">_"),
    API("API", "API", "{}"),
    DIAGNOSTICS("Diagnostik", "Diag", "OK"),
}

private val NarutamaColorScheme = darkColorScheme(
    primary = AccentMint,
    onPrimary = AccentMintInk,
    primaryContainer = AccentMintDim,
    onPrimaryContainer = AccentMintBright,
    secondary = AccentCyan,
    onSecondary = Color(0xFF061E2B),
    secondaryContainer = AccentCyanDim,
    onSecondaryContainer = AccentCyan,
    tertiary = AccentViolet,
    onTertiary = Color(0xFF1D1138),
    background = BgCanvas,
    onBackground = TextPrimary,
    surface = BgSurface,
    onSurface = TextPrimary,
    surfaceVariant = BgElevated,
    onSurfaceVariant = TextSecondary,
    outline = BorderStrong,
    outlineVariant = BorderSubtle,
    error = AccentCoral,
    onError = Color(0xFF310910),
    errorContainer = AccentCoralDim,
    onErrorContainer = AccentCoral,
)

@Composable
internal fun NarutamaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = NarutamaColorScheme, content = content)
}

@Composable
internal fun BrandMark(size: Dp = 36.dp, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(size * 0.25f)
    Canvas(
        modifier
            .size(size)
            .background(AccentMintDim, shape)
            .border(1.dp, BorderStrong, shape),
    ) {
        val stroke = (size.toPx() * 0.068f).coerceAtLeast(1.8f)
        fun seg(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(
            color = AccentMintBright,
            start = Offset(this.size.width * x1, this.size.height * y1),
            end = Offset(this.size.width * x2, this.size.height * y2),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        seg(.25f, .71f, .25f, .29f)
        seg(.25f, .29f, .58f, .71f)
        seg(.58f, .71f, .58f, .29f)
        drawCircle(
            color = AccentMintBright,
            radius = stroke * 0.8f,
            center = Offset(this.size.width * .73f, this.size.height * .69f),
        )
    }
}

@Composable
internal fun StatusPill(
    label: String,
    fg: Color,
    bg: Color,
    border: Color = Color.Transparent,
    dot: Color? = null,
    mono: Boolean = true,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(bg, shape)
            .then(if (border != Color.Transparent) Modifier.border(1.dp, border, shape) else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (dot != null) {
            Box(Modifier.size(6.dp).background(dot, CircleShape))
        }
        Text(
            text = label,
            color = fg,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.SansSerif,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MethodBadge(method: String, modifier: Modifier = Modifier) {
    val (fg, bg, border) = when (method.uppercase()) {
        "GET" -> Triple(AccentCyan, AccentCyanDim, AccentCyanBorder)
        "POST" -> Triple(AccentViolet, AccentVioletDim, AccentVioletBorder)
        "PUT", "PATCH" -> Triple(AccentAmber, AccentAmberDim, AccentAmberBorder)
        "DELETE" -> Triple(AccentCoral, AccentCoralDim, AccentCoralBorder)
        else -> Triple(TextSecondary, BgElevated, BorderSubtle)
    }
    StatusPill(method.uppercase(), fg, bg, border, modifier = modifier)
}

@Composable
internal fun SectionLabel(text: String, color: Color = TextMuted, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        modifier = modifier.semantics { heading() },
        color = color,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = FontFamily.Monospace,
        letterSpacing = 0.8.sp,
    )
}

@Composable
internal fun SurfaceCard(
    modifier: Modifier = Modifier,
    color: Color = BgSurface,
    border: Color = BorderSubtle,
    radius: Dp = 12.dp,
    padding: Dp = 14.dp,
    spacing: Dp = 10.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    Column(
        modifier = modifier
            .background(color, shape)
            .border(1.dp, border, shape)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

internal fun copyToClipboard(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText(label, text))
}
