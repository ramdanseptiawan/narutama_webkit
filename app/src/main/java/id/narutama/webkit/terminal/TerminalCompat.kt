package id.narutama.webkit.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import id.narutama.webkit.AccentAmber
import id.narutama.webkit.AccentCyan
import id.narutama.webkit.AccentCyanDim
import id.narutama.webkit.AccentMint
import id.narutama.webkit.AccentMintDim
import id.narutama.webkit.AccentViolet
import id.narutama.webkit.AccentVioletDim
import id.narutama.webkit.BgElevated
import id.narutama.webkit.BgSurface
import id.narutama.webkit.BorderSubtle
import id.narutama.webkit.TextMuted

internal data class ForgeColors(
    val amberWarning: Color = AccentAmber,
    val cyanBg: Color = AccentCyanDim,
    val cyanFocus: Color = AccentCyan,
    val elevatedCardBg: Color = BgElevated,
    val emeraldBg: Color = AccentMintDim,
    val emeraldVerified: Color = AccentMint,
    val hairlineBorder: Color = BorderSubtle,
    val mutedText: Color = TextMuted,
    val panelBg: Color = BgSurface,
    val violetBg: Color = AccentVioletDim,
    val violetGit: Color = AccentViolet,
)

internal val LocalForgeColors = compositionLocalOf { ForgeColors() }
internal val LocalHapticsEnabled = compositionLocalOf { true }
internal val NarutamaMonoFont: FontFamily = FontFamily.Monospace

internal enum class ForgeHapticType { TICK }

internal object NarutamaHaptics {
    fun perform(view: View, enabled: Boolean, @Suppress("UNUSED_PARAMETER") type: ForgeHapticType) {
        if (enabled) {
            runCatching { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        }
    }
}

internal fun ClipboardManager.copyPlainText(text: String, label: String = "Narutama Terminal") {
    runCatching { setPrimaryClip(ClipData.newPlainText(label, text)) }
}
