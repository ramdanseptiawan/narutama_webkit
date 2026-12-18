package id.narutama.webkit

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

internal enum class PreviewViewport(val label: String, val maxWidthDp: Int?) {
    FULL("Full", null),
    TABLET("768", 768),
    PHONE("390", 390),
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PreviewPanel(
    url: String?,
    runState: RunState,
    phase: String,
    canRun: Boolean,
    onRun: () -> Unit,
    onOpenExternal: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var viewport by remember { mutableStateOf(PreviewViewport.FULL) }
    var currentUrl by remember(url) { mutableStateOf(url.orEmpty()) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    Column(modifier.fillMaxSize().background(BgCanvas)) {
        // Browser-like toolbar
        Row(
            Modifier
                .fillMaxWidth()
                .background(BgSurface)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PreviewIconBtn("<", enabled = webView?.canGoBack() == true) { webView?.goBack() }
            PreviewIconBtn(">", enabled = webView?.canGoForward() == true) { webView?.goForward() }
            PreviewIconBtn("R", enabled = url != null) {
                val target = webView
                if (target != null && url != null) {
                    if (target.url.isNullOrBlank()) target.loadUrl(url) else target.reload()
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .background(BgElevated, RoundedCornerShape(6.dp))
                    .border(1.dp, BorderSubtle, RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(
                    text = currentUrl.ifBlank { "http://127.0.0.1 (belum berjalan)" },
                    color = if (url != null) TextPrimary else TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PreviewViewport.entries.forEach { vp ->
                val active = viewport == vp
                Text(
                    vp.label,
                    color = if (active) AccentMint else TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (active) AccentMintDim else BgElevated)
                        .clickable { viewport = vp }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
            if (url != null) {
                PreviewIconBtn("Ext", enabled = true) { onOpenExternal(currentUrl.ifBlank { url }) }
            }
        }
        HorizontalDivider(color = BorderSubtle)

        if (url == null) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        when (runState) {
                            RunState.STARTING -> phase.ifBlank { "Menyiapkan server lokal…" }
                            RunState.STOPPING -> "Menghentikan layanan…"
                            RunState.FAILED -> "Server gagal dijalankan. Cek tab Log."
                            else -> "Preview lokal belum aktif"
                        },
                        color = if (runState == RunState.FAILED) AccentCoral else TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (runState == RunState.STARTING) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = AccentMint)
                    } else if (runState == RunState.STOPPED || runState == RunState.FAILED) {
                        Text(
                            "Jalankan proyek untuk melihat live preview langsung di dalam aplikasi.",
                            color = TextSecondary,
                            fontSize = 12.sp,
                        )
                        Button(
                            onClick = onRun,
                            enabled = canRun,
                            shape = RoundedCornerShape(9.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                        ) { Text("Run Proyek", fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        } else {
            val originPort = remember(url) { Uri.parse(url).port }
            Box(
                Modifier.fillMaxSize().background(BgEditor),
                contentAlignment = Alignment.TopCenter,
            ) {
                val frameMod = viewport.maxWidthDp?.let {
                    Modifier.widthIn(max = it.dp).fillMaxHeight().border(1.dp, BorderStrong)
                } ?: Modifier.fillMaxSize()
                key(url) {
                    AndroidView(
                        modifier = frameMod,
                        factory = { ctx ->
                            WebView(ctx).apply {
                                CookieManager.getInstance().setAcceptCookie(true)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.cacheMode = WebSettings.LOAD_NO_CACHE
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                        val target = request?.url ?: return false
                                        val sameLocal = target.scheme == "http" && target.host == "127.0.0.1" && target.port == originPort
                                        return !sameLocal
                                    }

                                    override fun onPageFinished(view: WebView?, loaded: String?) {
                                        if (!loaded.isNullOrBlank()) currentUrl = loaded
                                        CookieManager.getInstance().flush()
                                    }
                                }
                                webView = this
                                loadUrl(url)
                            }
                        },
                        onRelease = {
                            if (webView === it) webView = null
                            it.destroy()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewIconBtn(label: String, enabled: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        color = if (enabled) TextSecondary else TextMuted.copy(alpha = 0.5f),
        fontSize = 10.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(BgElevated)
            .border(1.dp, BorderSubtle, RoundedCornerShape(5.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp),
    )
}
