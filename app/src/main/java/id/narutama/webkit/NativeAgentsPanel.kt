package id.narutama.webkit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun NativeAgentsPanel(
    agents: List<CliAgentInfo>,
    project: WebProject?,
    onLaunchAgent: (CliAgent) -> Unit,
    onOpenUrl: ((String) -> Unit)? = null,
    onOpenProjectPicker: (() -> Unit)? = null,
    packInstaller: CompanionPackInstaller? = null,
    onRefreshAgents: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val tasks by if (packInstaller != null) {
        packInstaller.tasks.collectAsState()
    } else {
        remember { mutableStateOf(emptyMap()) }
    }
    var pendingDownload by remember { mutableStateOf<CliAgentInfo?>(null) }
    var showProjectRequiredDialog by remember { mutableStateOf(false) }
    var canInstallUnknown by remember { mutableStateOf(packInstaller?.canRequestInstalls() ?: false) }

    DisposableEffect(lifecycleOwner, onRefreshAgents, packInstaller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canInstallUnknown = packInstaller?.canRequestInstalls() ?: false
                onRefreshAgents?.invoke()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasAnyNativeOrDownloadable = remember(agents) {
        agents.any { it.agent.isNativeAgent && (it.installed || it.canDownload) }
    }

    if (showProjectRequiredDialog && project == null) {
        AlertDialog(
            onDismissRequest = { showProjectRequiredDialog = false },
            containerColor = BgElevated,
            titleContentColor = TextPrimary,
            textContentColor = TextSecondary,
            title = {
                Text("Belum Ada Project", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    "Anda perlu buka project terlebih dahulu sebelum membuka sesi PTY.",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                )
            },
            dismissButton = {
                if (onOpenProjectPicker != null) {
                    TextButton(onClick = { showProjectRequiredDialog = false }) {
                        Text("Tutup", color = TextSecondary, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                if (onOpenProjectPicker != null) {
                    Button(
                        onClick = {
                            showProjectRequiredDialog = false
                            onOpenProjectPicker()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AccentMint,
                            contentColor = AccentMintInk,
                        ),
                    ) {
                        Text("Pilih Project", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    TextButton(onClick = { showProjectRequiredDialog = false }) {
                        Text("OK", color = AccentMint, fontSize = 12.sp)
                    }
                }
            },
        )
    }

    pendingDownload?.let { info ->
        val spec = info.packSpec
        if (spec != null && packInstaller != null) {
            DownloadAgentDialog(
                spec = spec,
                canInstallUnknown = canInstallUnknown,
                onOpenSettings = {
                    packInstaller.openInstallPermissionSettings(context)
                },
                onConfirm = {
                    pendingDownload = null
                    packInstaller.startInstall(spec.agent)
                },
                onDismiss = { pendingDownload = null },
            )
        } else {
            pendingDownload = null
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().background(BgCanvas),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "Native AI Coding CLI",
                    color = TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "CLI ARM64 asli yang sama dengan Narutama Android DevKit. Unduh hanya CLI yang Anda butuhkan agar APK utama tetap ringan — autentikasi 100% milik provider (BYOA/BYOK) di dalam PTY.",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
            }
        }

        item {
            val shape = RoundedCornerShape(10.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AccentAmberDim.copy(alpha = 0.55f), shape)
                    .border(1.dp, AccentAmberBorder, shape)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "Same-UID & Companion APK (W^X)",
                    color = AccentAmber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Setiap CLI diunduh langsung dari server resmi upstream, dicek SHA-256, dibungkus sebagai APK companion 16 KB aligned, dan ditandatangani dengan kunci lokal Android Keystore agar patuh SELinux W^X tanpa root.",
                    color = TextSecondary,
                    fontSize = 10.sp,
                    lineHeight = 15.sp,
                )
            }
        }

        if (project == null) {
            item {
                val shape = RoundedCornerShape(10.dp)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(BgSurface, shape)
                        .border(1.dp, BorderSubtle, shape)
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Anda perlu buka project terlebih dahulu untuk menjalankan sesi PTY. Anda tetap bisa mengunduh AI CLI sekarang.",
                        color = TextSecondary,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (onOpenProjectPicker != null) {
                        OutlinedButton(
                            onClick = onOpenProjectPicker,
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("Pilih Proyek", fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        items(agents, key = { it.agent.id }) { info ->
            val task = tasks[info.agent] ?: PackTaskState()
            AgentCard(
                info = info,
                task = task,
                hasProject = project != null,
                onLaunch = {
                    if (project != null) {
                        onLaunchAgent(info.agent)
                    } else {
                        showProjectRequiredDialog = true
                    }
                },
                onDownloadClick = {
                    canInstallUnknown = packInstaller?.canRequestInstalls() ?: false
                    pendingDownload = info
                },
                onCancelDownload = { packInstaller?.cancel(info.agent) },
                onOpenInstaller = {
                    task.pendingConfirmIntent?.let { runCatching { context.startActivity(it) } }
                },
                onUninstall = { packInstaller?.requestUninstall(context, info.agent) },
                onOpenUrl = onOpenUrl,
            )
        }

        if (!hasAnyNativeOrDownloadable) {
            item {
                val recipe = """
                    # Bangun runtime dasar ringan (~4 MB, launcher + glibc):
                    python3 tools/bundle_agent_clis.py --runtime-only \
                      --from-devkit-payload ~/Downloads/narutama-arm64-payload \
                      --clang "${'$'}ANDROID_HOME/ndk/28.2.13676358/toolchains/llvm/prebuilt/darwin-x86_64/bin/clang" \
                      --output app/build/agent-payload

                    ./gradlew :app:assembleDebug
                """.trimIndent()
                val shape = RoundedCornerShape(10.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(BgSurface, shape)
                        .border(1.dp, BorderSubtle, shape)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "Runtime dasar AI CLI belum dibundel",
                            color = AccentCyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            "Copy",
                            color = AccentMint,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { copyToClipboard(context, "Bundle AI CLI runtime", recipe) }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        text = recipe,
                        color = TextSecondary,
                        fontSize = 9.sp,
                        lineHeight = 13.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadAgentDialog(
    spec: CompanionPackSpec,
    canInstallUnknown: Boolean,
    onOpenSettings: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val needMb = (spec.requiredFreeBytes / (1024L * 1024L)).toInt()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BgElevated,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Unduh ${spec.displayName}", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(
                    "v${spec.version} · ${spec.packageName}",
                    fontSize = 10.sp,
                    color = AccentCyan,
                    fontFamily = FontFamily.Monospace,
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val shape = RoundedCornerShape(8.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(BgSurface, shape)
                        .border(1.dp, BorderSubtle, shape)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("Ukuran unduhan: ~${spec.downloadSizeMb} MB", fontSize = 11.sp, color = TextPrimary)
                    Text("Ukuran terpasang: ~${spec.installedSizeMb} MB", fontSize = 11.sp, color = TextPrimary)
                    Text("Ruang sementara dibutuhkan: ~${needMb} MB", fontSize = 10.sp, color = TextMuted)
                    Text(
                        "Sumber: ${spec.upstreamLabel}",
                        fontSize = 10.sp,
                        color = AccentCyan,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Text(
                    "File diunduh langsung dari upstream resmi, diverifikasi SHA-256, dibungkus menjadi APK companion 16 KB aligned, dan ditandatangani dengan kunci lokal di perangkat Anda. Setelah selesai, popup Install Android akan muncul.",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                Text(
                    "Lisensi: ${spec.licenseSummary}",
                    fontSize = 10.sp,
                    color = TextMuted,
                    lineHeight = 14.sp,
                )
                if (!canInstallUnknown) {
                    val warnShape = RoundedCornerShape(8.dp)
                    Text(
                        "Izin \"Install unknown apps\" belum aktif untuk Narutama Web DevKit. Aktifkan dulu lewat tombol di bawah agar popup installer bisa dibuka.",
                        fontSize = 10.sp,
                        color = AccentAmber,
                        lineHeight = 14.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(warnShape)
                            .background(AccentAmberDim, warnShape)
                            .border(1.dp, AccentAmberBorder, warnShape)
                            .padding(8.dp),
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Batal", color = TextSecondary, fontSize = 12.sp)
            }
        },
        confirmButton = {
            if (!canInstallUnknown) {
                Button(
                    onClick = onOpenSettings,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AccentAmber,
                        contentColor = AccentMintInk,
                    ),
                ) {
                    Text("Buka Pengaturan Izin", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            } else {
                Button(
                    onClick = onConfirm,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AccentMint,
                        contentColor = AccentMintInk,
                    ),
                ) {
                    Text("Unduh & Pasang", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
    )
}

@Composable
private fun AgentCard(
    info: CliAgentInfo,
    task: PackTaskState,
    hasProject: Boolean,
    onLaunch: () -> Unit,
    onDownloadClick: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenInstaller: () -> Unit,
    onUninstall: () -> Unit,
    onOpenUrl: ((String) -> Unit)?,
) {
    val agent = info.agent
    val shape = RoundedCornerShape(10.dp)
    val isHttpSource = info.sourceUrl.startsWith("https://")
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(BgSurface, shape)
            .border(1.dp, if (info.installed) BorderStrong else BorderSubtle, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    agent.displayName,
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "cmd: ${agent.cliBinary} · v${info.version}",
                    color = AccentCyan,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            when {
                task.isBusy -> StatusPill(
                    label = when (task.stage) {
                        PackStage.DOWNLOADING -> "Mengunduh"
                        PackStage.VERIFYING -> "Verifikasi"
                        PackStage.EXTRACTING -> "Ekstrak"
                        PackStage.PACKAGING -> "Memaketkan"
                        PackStage.SIGNING -> "Signing"
                        PackStage.AWAITING_INSTALL -> "Memasang"
                        else -> "Proses"
                    },
                    fg = AccentCyan,
                    bg = AccentCyanDim,
                    border = AccentCyanBorder,
                    dot = AccentCyan,
                )
                info.installSource == AgentInstallSource.COMPANION_PACK -> StatusPill(
                    label = "Siap · Pack",
                    fg = AccentMint,
                    bg = AccentMintDim,
                    border = BorderStrong,
                    dot = AccentMint,
                )
                info.installed -> StatusPill(
                    label = "Siap",
                    fg = AccentMint,
                    bg = AccentMintDim,
                    border = BorderStrong,
                    dot = AccentMint,
                )
                info.installSource == AgentInstallSource.UNTRUSTED_COMPANION -> StatusPill(
                    label = "Cert ditolak",
                    fg = AccentCoral,
                    bg = AccentCoralDim,
                    border = AccentCoralBorder,
                    dot = AccentCoral,
                )
                info.canDownload -> StatusPill(
                    label = "Belum dipasang",
                    fg = AccentAmber,
                    bg = AccentAmberDim,
                    border = AccentAmberBorder,
                    dot = AccentAmber,
                )
                else -> StatusPill(
                    label = "Opsional",
                    fg = TextMuted,
                    bg = BgElevated,
                    border = BorderSubtle,
                    dot = TextMuted,
                )
            }
        }

        Text(
            "Runtime: ${info.runtimeStrategy} · ${agent.providerName}",
            color = TextMuted,
            fontSize = 10.sp,
        )

        if (isHttpSource && onOpenUrl != null) {
            Text(
                text = "Sumber: ${info.sourceUrl.removePrefix("https://")}",
                color = AccentCyan,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                textDecoration = TextDecoration.Underline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable { onOpenUrl(info.sourceUrl) },
            )
        } else {
            Text(
                text = "Sumber: ${info.sourceUrl}",
                color = TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Text(
            "Auth: ${agent.authInstructions}",
            color = TextSecondary,
            fontSize = 10.sp,
            lineHeight = 14.sp,
        )

        if (info.rejectionReason != null) {
            Text(
                info.rejectionReason,
                color = AccentCoral,
                fontSize = 10.sp,
                lineHeight = 14.sp,
            )
        }

        if (task.stage == PackStage.ERROR && !task.error.isNullOrBlank()) {
            val errShape = RoundedCornerShape(8.dp)
            Text(
                task.error,
                color = AccentCoral,
                fontSize = 10.sp,
                lineHeight = 14.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(errShape)
                    .background(AccentCoralDim, errShape)
                    .border(1.dp, AccentCoralBorder, errShape)
                    .padding(8.dp),
            )
        }

        Spacer(Modifier.height(2.dp))
        when {
            info.installed -> {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onLaunch,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(vertical = 8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (hasProject) AccentMint else BgElevated,
                                contentColor = if (hasProject) AccentMintInk else TextMuted,
                            ),
                            border = if (hasProject) null else BorderStroke(1.dp, BorderSubtle),
                        ) {
                            Text(
                                "Buka PTY (${agent.cliBinary})",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        if (info.installSource == AgentInstallSource.COMPANION_PACK) {
                            OutlinedButton(
                                onClick = onUninstall,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, AccentCoralBorder),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Text("Hapus", fontSize = 11.sp, color = AccentCoral)
                            }
                        }
                    }
                    if (!hasProject) {
                        Text(
                            "Anda perlu buka project terlebih dahulu.",
                            color = AccentAmber,
                            fontSize = 10.sp,
                        )
                    }
                }
            }
            task.isBusy -> {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        task.detail.ifBlank { "Memproses…" },
                        color = AccentCyan,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (task.progress != null) {
                        LinearProgressIndicator(
                            progress = { task.progress },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = AccentMint,
                            trackColor = BgElevated,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = AccentCyan,
                            trackColor = BgElevated,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (task.stage == PackStage.AWAITING_INSTALL && task.pendingConfirmIntent != null) {
                            Button(
                                onClick = onOpenInstaller,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 6.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AccentCyan,
                                    contentColor = AccentMintInk,
                                ),
                            ) {
                                Text("Buka Installer", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        OutlinedButton(
                            onClick = onCancelDownload,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, BorderStrong),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("Batal", fontSize = 11.sp, color = TextSecondary)
                        }
                    }
                }
            }
            info.installSource == AgentInstallSource.UNTRUSTED_COMPANION -> {
                OutlinedButton(
                    onClick = onUninstall,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, AccentCoralBorder),
                    contentPadding = PaddingValues(vertical = 8.dp),
                ) {
                    Text("Uninstall APK Tidak Valid", fontSize = 11.sp, color = AccentCoral)
                }
            }
            info.canDownload && info.packSpec != null -> {
                Button(
                    onClick = onDownloadClick,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AccentCyanDim,
                        contentColor = AccentCyan,
                    ),
                    border = BorderStroke(1.dp, AccentCyanBorder),
                ) {
                    val label = if (task.stage == PackStage.ERROR) {
                        "Coba Lagi · Download (~${info.packSpec.downloadSizeMb} MB)"
                    } else {
                        "Download & Install (~${info.packSpec.downloadSizeMb} MB)"
                    }
                    Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            else -> {
                Text(
                    "Opsional — tidak dibundel di Narutama Android DevKit maupun Web DevKit.",
                    color = TextMuted,
                    fontSize = 10.sp,
                )
            }
        }
    }
}
