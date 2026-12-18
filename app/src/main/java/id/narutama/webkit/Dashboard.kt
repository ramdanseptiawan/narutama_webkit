package id.narutama.webkit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun Dashboard(
    state: DiagnosticsState,
    device: Device,
    windowMode: WindowMode,
    isDex: Boolean,
    onRun: () -> Unit,
    onExport: () -> Unit,
    onOpenAiCli: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(BgCanvas)) {
        Box(Modifier.fillMaxWidth().background(BgSurface), contentAlignment = Alignment.Center) {
            Row(
                Modifier.widthIn(max = 1160.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BrandMark(34.dp)
                Column {
                    Text("Diagnostik Perangkat", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    Text("G0 · VALIDASI RUNTIME ARM64", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
                Spacer(Modifier.weight(1f))
                if (isDex || windowMode.isWide) {
                    StatusPill(
                        if (isDex) "Samsung DeX" else windowMode.name,
                        AccentCyan, AccentCyanDim, AccentCyanBorder, dot = AccentCyan,
                    )
                }
            }
        }
        HorizontalDivider(color = BorderSubtle)
        Box(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier.widthIn(max = 1160.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                if (windowMode.isWide) {
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Column(Modifier.weight(1.5f), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            Intro(state, onRun, onExport)
                            CheckList(state)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            DeviceCard(device, windowMode, isDex)
                            EmbeddedCliCard(onOpenAiCli)
                            PendingCard()
                        }
                    }
                } else {
                    Intro(state, onRun, onExport)
                    DeviceCard(device, windowMode, isDex)
                    CheckList(state)
                    EmbeddedCliCard(onOpenAiCli)
                    PendingCard()
                }
            }
        }
    }
}

@Composable
private fun Intro(state: DiagnosticsState, onRun: () -> Unit, onExport: () -> Unit) {
    val total = Check.entries.count(Check::available)
    val passed = state.results.values.count { it.verdict == Verdict.PASS }
    val headline = when {
        state.loading -> "Memuat laporan…"
        state.running -> "Diagnostik berjalan…"
        state.report != null -> "$passed dari $total probe lulus"
        else -> "Siap diuji"
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Validasi runtime lokal",
            Modifier.semantics { heading() },
            color = TextPrimary,
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Uji apakah Android dapat menjalankan executable ARM64, PTY terminal, PRoot rootfs, penyimpanan atomik, dan port loopback.",
            color = TextSecondary,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
        SurfaceCard(Modifier.fillMaxWidth(), color = AccentMintDim.copy(alpha = 0.5f), border = BorderStrong) {
            Text(
                headline,
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = AccentMintBright,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (state.running && total > 0) {
                LinearProgressIndicator(
                    progress = { state.results.size.toFloat() / total },
                    modifier = Modifier.fillMaxWidth(),
                    color = AccentMint,
                    trackColor = BorderSubtle,
                )
            }
            val caption = state.current?.takeIf { state.running }?.title
                ?: state.report?.let { "Direkam ${it.recordedAt.take(10)} · hasil probe G0" }
                ?: "Pemeriksaan dilakukan sepenuhnya lokal di perangkat ini."
            Text(caption, color = TextSecondary, fontSize = 12.sp)
            state.message?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = TextPrimary, fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onRun,
                    enabled = !state.loading && !state.running,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                ) {
                    Text(if (state.report != null) "Uji ulang" else "Jalankan diagnostik", fontWeight = FontWeight.SemiBold)
                }
                if (state.report != null) {
                    OutlinedButton(
                        onClick = onExport,
                        modifier = Modifier.height(44.dp),
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, BorderStrong),
                    ) { Text("Ekspor JSON") }
                }
            }
        }
    }
}

@Composable
private fun DeviceCard(device: Device, windowMode: WindowMode, isDex: Boolean) {
    SurfaceCard(Modifier.fillMaxWidth()) {
        SectionLabel("Perangkat")
        Text(device.model, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Text(
            "Android ${device.os} · API ${device.sdk}\nTarget API ${device.target} · ${device.abis.firstOrNull() ?: "ABI tidak diketahui"}\nMode layar: ${windowMode.name}${if (isDex) " (DeX)" else ""}",
            color = TextSecondary,
            fontSize = 12.sp,
            lineHeight = 19.sp,
            fontFamily = FontFamily.Monospace,
        )
        HorizontalDivider(color = BorderSubtle)
        Text(
            if (device.emulator) "Emulator · ${device.build}" else "Perangkat fisik · ${device.build}",
            color = if (device.emulator) AccentAmber else AccentMint,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
private fun CheckList(state: DiagnosticsState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Pemeriksaan Tersedia")
        SurfaceCard(Modifier.fillMaxWidth()) {
            Check.entries.filter(Check::available).forEachIndexed { index, check ->
                if (index > 0) HorizontalDivider(color = BorderSubtle)
                CheckRow(check, state.results[check], state.running && state.current == check)
            }
        }
    }
}

@Composable
private fun PendingCard() {
    val pending = Check.entries.filterNot(Check::available)
    if (pending.isEmpty()) return
    SurfaceCard(Modifier.fillMaxWidth()) {
        SectionLabel("Menunggu Verifikasi")
        pending.forEachIndexed { i, check ->
            if (i > 0) HorizontalDivider(color = BorderSubtle)
            CheckRow(check, null, false)
        }
    }
}

@Composable
private fun EmbeddedCliCard(onOpenAiCli: () -> Unit) {
    SurfaceCard(Modifier.fillMaxWidth(), color = AccentCyanDim.copy(alpha = 0.45f), border = AccentCyanBorder) {
        SectionLabel("CLI & AI Tertanam", color = AccentCyan)
        Text(
            "AI CLI (Gemini, OpenAI, Claude, Ollama, Lokal) dan Terminal PRoot PTY berjalan langsung di dalam aplikasi ini tanpa membuka aplikasi lain.",
            color = TextSecondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
        OutlinedButton(
            onClick = onOpenAiCli,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, AccentCyanBorder),
        ) {
            Text("Buka AI CLI  ->", color = AccentCyan, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun CheckRow(check: Check, finding: Finding?, active: Boolean) {
    val (label, fg, bg) = when (finding?.verdict) {
        Verdict.PASS -> Triple("LULUS", AccentMint, AccentMintDim)
        Verdict.FAIL -> Triple("GAGAL", AccentCoral, AccentCoralDim)
        else -> if (active) Triple("MENGUJI", AccentAmber, AccentAmberDim) else Triple("BELUM", TextMuted, BgElevated)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(check.title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            StatusPill(
                if (finding?.elapsedMs == null) label else "$label · ${finding.elapsedMs}ms",
                fg, bg,
            )
        }
        Text(finding?.detail ?: check.description, color = TextSecondary, fontSize = 12.sp, lineHeight = 18.sp)
    }
}
