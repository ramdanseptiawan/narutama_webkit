package id.narutama.webkit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
internal fun HostingPanel(project: WebProject, workspace: WorkspaceState, model: HostingModel) {
    val share by model.state.collectAsState()
    var mode by rememberSaveable { mutableStateOf<HostingMode?>(null) }
    val context = LocalContext.current
    var elapsed by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(share.deadline) {
        while (share.deadline != null) {
            elapsed = android.os.SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    SurfaceCard(Modifier.fillMaxWidth(), border = if (share.active) AccentMint else BorderSubtle) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            SectionLabel("Hosting & Berbagi", modifier = Modifier.weight(1f))
            StatusPill(
                label = if (share.active) (share.mode?.label ?: "AKTIF") else "LOKAL",
                fg = if (share.active) AccentMint else TextMuted,
                bg = if (share.active) AccentMintDim else BgElevated,
                border = if (share.active) BorderStrong else BorderSubtle,
                dot = if (share.active) AccentMint else null,
            )
        }
        if (share.url == null) {
            Text(
                share.note ?: "Hanya perangkat ini. Bagikan aplikasi yang sedang berjalan (akses penuh termasuk CRUD) sementara lewat LAN, Tailscale, atau Cloudflare Access.",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = if (share.note?.contains("gagal", ignoreCase = true) == true) AccentCoral else TextSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
        }
        if (share.building) LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentMint, trackColor = BorderSubtle)
        if (share.active) {
            share.url?.let { address ->
                Surface(
                    color = AccentMintDim,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, BorderStrong),
                    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            share.hostPort?.let { "Sudah bisa diakses di $it" }
                                ?: (share.note ?: "Sudah bisa diakses"),
                            color = AccentMint,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (share.ip != null && share.port != null) {
                            Text(
                                "IP: ${share.ip}  ·  Port: ${share.port}",
                                color = TextPrimary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        SelectionContainer {
                            Text(address, color = TextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        }
                        Text(
                            "Akses langsung ke server & database lokal (CRUD aktif). Berakhir otomatis.",
                            color = TextMuted,
                            fontSize = 11.sp,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { copyToClipboard(context, "URL preview", address) }, shape = RoundedCornerShape(8.dp)) {
                        Text("Salin URL", fontSize = 11.sp)
                    }
                    share.testUrl?.let { testAddr ->
                        OutlinedButton(onClick = { copyToClipboard(context, "URL uji laptop", testAddr) }, shape = RoundedCornerShape(8.dp)) {
                            Text("Salin URL Uji", fontSize = 11.sp)
                        }
                    }
                }
            }
            share.deadline?.let {
                val seconds = ((it - elapsed) / 1000).coerceAtLeast(0)
                Text("Sisa ${seconds / 60} mnt ${seconds % 60} dtk", color = AccentAmber, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
            share.testedAt?.let {
                Text("Uji diterima ${java.text.DateFormat.getTimeInstance().format(java.util.Date(it))}", color = AccentMint, fontSize = 11.sp)
            }
            Button(
                onClick = model::stop,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
            ) { Text("Stop Sharing", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
        } else {
            val canShare = workspace.run == RunState.RUNNING && workspace.url != null
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(HostingMode.LAN, HostingMode.TAILSCALE).forEach {
                    OutlinedButton(
                        onClick = { mode = it },
                        enabled = canShare,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) { Text(it.label, fontSize = 12.sp) }
                }
            }
            OutlinedButton(
                onClick = { mode = HostingMode.CLOUDFLARE },
                enabled = BuildConfig.DEMO_CONNECTOR && canShare,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) { Text("Cloudflare Access", fontSize = 12.sp) }
            if (!canShare) {
                Text("Jalankan proyek (Run) terlebih dahulu untuk mengaktifkan opsi berbagi.", color = TextMuted, fontSize = 11.sp)
            }
        }
    }
    mode?.let { selected ->
        if (selected == HostingMode.CLOUDFLARE) {
            CloudflareDialog(
                onClose = { mode = null },
                onConfirm = { value -> mode = null; model.start(project, selected, workspace.url, value) },
            )
        } else {
            val network = remember(selected) { model.network(selected) }
            AlertDialog(
                onDismissRequest = { mode = null },
                containerColor = BgSurface,
                title = { Text("Bagikan lewat ${selected.label}", color = TextPrimary) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (selected == HostingMode.LAN) "Dapat dibuka perangkat satu jaringan Wi-Fi."
                            else "Dapat dibuka perangkat yang diizinkan oleh aturan akses tailnet Anda.",
                            color = TextSecondary,
                        )
                        Text("Terhubung langsung ke server & database lokal (mendukung CRUD penuh). Sesi berlaku 30 menit.", color = TextSecondary, fontSize = 12.sp)
                        if (network != null) {
                            Text("IP: ${network.ip.hostAddress} (port otomatis)", color = AccentMint, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        } else {
                            Text("Jaringan belum terdeteksi.", color = AccentAmber)
                        }
                        if (selected == HostingMode.TAILSCALE && network == null) {
                            TextButton(onClick = {
                                context.packageManager.getLaunchIntentForPackage("com.tailscale.ipn")?.let(context::startActivity)
                                mode = null
                            }) { Text("Buka Tailscale") }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { mode = null; model.start(project, selected, workspace.url) },
                        enabled = network != null,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                    ) { Text("Mulai berbagi") }
                },
                dismissButton = { TextButton(onClick = { mode = null }) { Text("Batal") } },
            )
        }
    }
}

@Composable
private fun CloudflareDialog(onClose: () -> Unit, onConfirm: (CloudflareInput) -> Unit) {
    var host by rememberSaveable { mutableStateOf("") }
    var team by rememberSaveable { mutableStateOf("") }
    var audience by rememberSaveable { mutableStateOf("") }
    var identities by rememberSaveable { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var minutes by rememberSaveable { mutableIntStateOf(30) }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = BgSurface,
        title = { Text("Cloudflare Access", color = TextPrimary) },
        text = {
            Column(
                Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Gunakan named tunnel yang diarahkan ke http://127.0.0.1:8787 dan dilindungi Cloudflare Access. Email yang diizinkan mendapat akses penuh (CRUD).", color = TextSecondary, fontSize = 12.sp)
                OutlinedTextField(host, { host = it }, label = { Text("Hostname demo") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(team, { team = it }, label = { Text("Nama tim Access") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(audience, { audience = it }, label = { Text("Application Audience (AUD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(identities, { identities = it }, label = { Text("Email diizinkan, pisahkan koma") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    token, { token = it }, label = { Text("Token connector") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(15, 30, 60).forEach { ttl ->
                        FilterChip(minutes == ttl, { minutes = ttl }, { Text("$ttl mnt") })
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(
                        CloudflareInput(
                            host.trim(), team.trim(), audience.trim(),
                            identities.split(',').map(String::trim).filter(String::isNotEmpty), token.trim(), minutes,
                        ),
                    )
                },
                enabled = host.isNotBlank() && team.isNotBlank() && audience.isNotBlank() && identities.isNotBlank() && token.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
            ) { Text("Mulai demo") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Batal") } },
    )
}
