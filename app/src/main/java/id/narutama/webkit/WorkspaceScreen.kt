package id.narutama.webkit

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class PhonePane(val label: String) {
    EDITOR("Editor"),
    FILES("File"),
    GIT("Git"),
    DB("DB"),
    AI_CLI("AI CLI"),
    SHELL("Shell"),
    PREVIEW("Preview"),
    MORE("More"),
}

private enum class StageMode(val label: String) {
    CODE("Code"),
    SPLIT("Split"),
    PREVIEW("Preview"),
    GIT("Git"),
    DB("DB"),
}

private enum class DockTab(val label: String) {
    TERMINAL("Terminal"),
    LOGS("Log"),
    GIT("Git"),
    AI_CLI("AI CLI"),
}

@Composable
internal fun WorkspaceScreen(
    state: WorkspaceState,
    model: WorkspaceModel,
    hosting: HostingModel,
    terminal: ProjectTerminal,
    ai: AiCliModel,
    git: GitModel,
    database: DatabaseModel,
    bridge: AiCliBridge,
    windowMode: WindowMode,
    isDex: Boolean,
    showExplorer: Boolean,
    onToggleExplorer: () -> Unit,
    showBottomDock: Boolean,
    onToggleBottomDock: () -> Unit,
    showRightAi: Boolean,
    onToggleRightAi: () -> Unit,
    onPreviewExternal: (String) -> Unit,
    onOpenAiSection: () -> Unit,
    onOpenApiSection: () -> Unit,
) {
    var createOpen by rememberSaveable { mutableStateOf(false) }
    var importedUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var approveImport by rememberSaveable { mutableStateOf(false) }
    var cloneOpen by rememberSaveable { mutableStateOf(false) }
    var hostingDialogOpen by rememberSaveable { mutableStateOf(false) }
    var newFileOpen by rememberSaveable { mutableStateOf(false) }
    var searchFileOpen by rememberSaveable { mutableStateOf(false) }
    var renameProjectTarget by remember { mutableStateOf<WebProject?>(null) }
    var deleteProjectTarget by remember { mutableStateOf<WebProject?>(null) }
    var renameFileTarget by remember { mutableStateOf<String?>(null) }
    var deleteFileTarget by remember { mutableStateOf<String?>(null) }
    var restoreUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var wordWrap by rememberSaveable { mutableStateOf(false) }
    var editorFontSize by rememberSaveable { mutableFloatStateOf(13.5f) }

    val importZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { importedUri = uri; createOpen = true }
    }
    val exportZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let(model::exportProject)
    }
    val restoreDb = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoreUri = uri }
    val backupDb = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let { model.database(it, false) }
    }

    val share by hosting.state.collectAsState()
    val project = state.project

    LaunchedEffect(state.run) {
        if ((state.run == RunState.STOPPED || state.run == RunState.FAILED) && hosting.state.value.active) {
            hosting.stop()
        }
    }

    fun triggerRun() {
        if (project == null) return
        if (project.imported) approveImport = true else model.run()
    }

    fun triggerStop() {
        hosting.stop()
        database.reset()
        model.stop()
    }

    fun triggerExport() {
        project?.let { exportZip.launch(it.name.replace(Regex("[^A-Za-z0-9._-]"), "-") + ".zip") }
    }

    BackHandler(project != null || state.dirty || state.active) {
        when {
            state.dirty -> model.notify("Simpan atau batalkan perubahan sebelum meninggalkan proyek.")
            (state.active || share.active) -> model.notify("Hentikan proyek sebelum kembali ke daftar.")
            else -> model.select(null)
        }
    }

    if (project == null) {
        ProjectHub(
            state = state,
            windowMode = windowMode,
            isDex = isDex,
            onCreate = { importedUri = null; createOpen = true },
            onImport = { importZip.launch(arrayOf("application/zip", "application/octet-stream")) },
            onClone = { cloneOpen = true },
            onSelect = { git.clear(); database.reset(); model.select(it) },
            onRename = { renameProjectTarget = it },
            onDelete = { deleteProjectTarget = it },
            onOpenAiCli = onOpenAiSection,
        )
    } else if (windowMode.isWide) {
        DesktopIdeWorkspace(
            project = project,
            state = state,
            share = share,
            model = model,
            terminal = terminal,
            ai = ai,
            git = git,
            database = database,
            bridge = bridge,
            windowMode = windowMode,
            isDex = isDex,
            showExplorer = showExplorer,
            onToggleExplorer = onToggleExplorer,
            showBottomDock = showBottomDock,
            onToggleBottomDock = onToggleBottomDock,
            showRightAi = showRightAi,
            onToggleRightAi = onToggleRightAi,
            wordWrap = wordWrap,
            onToggleWrap = { wordWrap = !wordWrap },
            fontSize = editorFontSize,
            onFontDelta = { editorFontSize = (editorFontSize + it).coerceIn(10f, 22f) },
            onBack = { git.clear(); database.reset(); model.select(null) },
            onRun = ::triggerRun,
            onStop = ::triggerStop,
            onPreviewExternal = onPreviewExternal,
            onNewFile = { newFileOpen = true },
            onSearchFile = { searchFileOpen = true },
            onRenameFile = { renameFileTarget = it },
            onDeleteFile = { deleteFileTarget = it },
            onOpenHosting = { hostingDialogOpen = true },
            onBackupDb = { backupDb.launch("narutama-postgres.zip") },
            onRestoreDb = { restoreDb.launch(arrayOf("application/zip", "application/octet-stream")) },
            onExportZip = ::triggerExport,
        )
    } else {
        PhoneWorkspace(
            project = project,
            state = state,
            share = share,
            model = model,
            hosting = hosting,
            terminal = terminal,
            ai = ai,
            git = git,
            database = database,
            bridge = bridge,
            wordWrap = wordWrap,
            onToggleWrap = { wordWrap = !wordWrap },
            fontSize = editorFontSize,
            onFontDelta = { editorFontSize = (editorFontSize + it).coerceIn(10f, 22f) },
            onBack = { git.clear(); database.reset(); model.select(null) },
            onRun = ::triggerRun,
            onStop = ::triggerStop,
            onPreviewExternal = onPreviewExternal,
            onNewFile = { newFileOpen = true },
            onRenameFile = { renameFileTarget = it },
            onDeleteFile = { deleteFileTarget = it },
            onBackupDb = { backupDb.launch("narutama-postgres.zip") },
            onRestoreDb = { restoreDb.launch(arrayOf("application/zip", "application/octet-stream")) },
            onExportZip = ::triggerExport,
            onOpenApi = onOpenApiSection,
        )
    }

    // Shared Dialogs
    if (createOpen) {
        CreateProjectDialog(
            importing = importedUri != null,
            onClose = { createOpen = false; importedUri = null },
            onCreate = { name, stack ->
                val archive = importedUri
                importedUri = null
                createOpen = false
                model.create(name, stack, archive)
            },
        )
    }
    if (cloneOpen) {
        GitCloneDialog(
            onDismiss = { cloneOpen = false },
            onClone = { url, name, stack, token ->
                cloneOpen = false
                git.clear()
                model.cloneProject(url, name, stack, token)
            },
        )
    }
    renameProjectTarget?.let { target ->
        RenameDialog(
            title = "Ganti nama proyek",
            label = "Nama proyek baru",
            initial = target.name,
            onDismiss = { renameProjectTarget = null },
            onConfirm = { newName ->
                renameProjectTarget = null
                model.renameProject(target, newName)
            },
        )
    }
    renameFileTarget?.let { oldPath ->
        RenameDialog(
            title = "Ganti nama file",
            label = "Path relatif baru",
            initial = oldPath,
            onDismiss = { renameFileTarget = null },
            onConfirm = { newPath ->
                renameFileTarget = null
                model.renameFile(oldPath, newPath)
            },
        )
    }
    if (hostingDialogOpen && project != null) {
        AlertDialog(
            onDismissRequest = { hostingDialogOpen = false },
            containerColor = BgSurface,
            title = { Text("Hosting & Berbagi", color = TextPrimary) },
            text = { HostingPanel(project, state, hosting) },
            confirmButton = { TextButton(onClick = { hostingDialogOpen = false }) { Text("Tutup") } },
        )
    }
    if (newFileOpen && project != null) {
        NewFileDialog(
            onDismiss = { newFileOpen = false },
            onCreate = { path ->
                newFileOpen = false
                model.createFile(path)
            },
        )
    }
    if (searchFileOpen) {
        FileDialog(
            files = state.files,
            onClose = { searchFileOpen = false },
            onOpen = {
                searchFileOpen = false
                model.open(it)
            },
        )
    }
    deleteProjectTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteProjectTarget = null },
            containerColor = BgSurface,
            title = { Text("Hapus proyek?", color = TextPrimary) },
            text = { Text("Semua file source dan database lokal milik \"${target.name}\" akan dihapus permanen.", color = TextSecondary) },
            confirmButton = {
                Button(
                    onClick = { deleteProjectTarget = null; model.deleteProject(target) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
                ) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { deleteProjectTarget = null }) { Text("Batal") } },
        )
    }
    deleteFileTarget?.let { path ->
        AlertDialog(
            onDismissRequest = { deleteFileTarget = null },
            containerColor = BgSurface,
            title = { Text("Hapus file?", color = TextPrimary) },
            text = { Text("File $path akan dihapus permanen dari proyek.", color = TextSecondary) },
            confirmButton = {
                Button(
                    onClick = { deleteFileTarget = null; model.deleteFile(path) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
                ) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { deleteFileTarget = null }) { Text("Batal") } },
        )
    }
    restoreUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoreUri = null },
            containerColor = BgSurface,
            title = { Text("Pulihkan backup PostgreSQL", color = TextPrimary) },
            text = { Text("Backup dipulihkan ke database baru. Proyek memakai database lama sampai Stop dan Run.", color = TextSecondary) },
            confirmButton = {
                Button(
                    onClick = { restoreUri = null; model.database(uri, true) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                ) { Text("Pulihkan") }
            },
            dismissButton = { TextButton(onClick = { restoreUri = null }) { Text("Batal") } },
        )
    }
    if (approveImport) {
        AlertDialog(
            onDismissRequest = { approveImport = false },
            containerColor = BgSurface,
            title = { Text("Jalankan kode proyek impor?", color = TextPrimary) },
            text = { Text("Run mengeksekusi source dan migrasi proyek ini di perangkat. Lanjutkan setelah meninjau kodenya.", color = TextSecondary) },
            confirmButton = {
                Button(
                    onClick = { approveImport = false; model.run() },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                ) { Text("Setujui Run") }
            },
            dismissButton = { TextButton(onClick = { approveImport = false }) { Text("Batal") } },
        )
    }
}

@Composable
private fun ProjectHub(
    state: WorkspaceState,
    windowMode: WindowMode,
    isDex: Boolean,
    onCreate: () -> Unit,
    onImport: () -> Unit,
    onClone: () -> Unit,
    onSelect: (WebProject) -> Unit,
    onRename: (WebProject) -> Unit,
    onDelete: (WebProject) -> Unit,
    onOpenAiCli: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = remember(state.projects, query) {
        if (query.isBlank()) state.projects
        else state.projects.filter { it.name.contains(query, ignoreCase = true) || it.stack.title.contains(query, ignoreCase = true) }
    }

    Column(Modifier.fillMaxSize().background(BgCanvas)) {
        // Top header bar
        Box(Modifier.fillMaxWidth().background(BgSurface), contentAlignment = Alignment.Center) {
            Row(
                Modifier.widthIn(max = 1200.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!windowMode.isRail) BrandMark(34.dp)
                Column(Modifier.weight(1f)) {
                    Text("Narutama", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text("WEB DEVKIT · ARM64", color = TextMuted, fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                }
                if (isDex || windowMode.isWide) {
                    StatusPill(
                        if (isDex) "Samsung DeX" else windowMode.name,
                        AccentCyan, AccentCyanDim, AccentCyanBorder, dot = AccentCyan,
                    )
                }
                StatusPill(
                    label = if (BuildConfig.G0_REACT_LAB) "PRoot Ready" else "Base Build",
                    fg = if (BuildConfig.G0_REACT_LAB) AccentMint else AccentAmber,
                    bg = if (BuildConfig.G0_REACT_LAB) AccentMintDim else AccentAmberDim,
                    border = if (BuildConfig.G0_REACT_LAB) BorderStrong else AccentAmberBorder,
                    dot = if (BuildConfig.G0_REACT_LAB) AccentMint else AccentAmber,
                )
            }
        }
        HorizontalDivider(color = BorderSubtle)

        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 1200.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    "Workspace Proyek",
                    Modifier.semantics { heading() },
                    color = TextPrimary,
                    fontSize = if (windowMode.isWide) 28.sp else 24.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Bangun, jalankan, dan uji aplikasi web fullstack langsung di Android & Samsung DeX tanpa root.",
                    color = TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )

                // Clear 4-Step Workflow Card
                SurfaceCard(Modifier.fillMaxWidth()) {
                    SectionLabel("Alur Kerja", color = AccentMint)
                    val steps = listOf(
                        "1" to "Proyek",
                        "2" to "Code + AI",
                        "3" to "Run & API",
                        "4" to "Share",
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        steps.forEachIndexed { idx, (num, label) ->
                            val active = (idx == 0 && state.projects.isEmpty()) || (idx == 1 && state.projects.isNotEmpty())
                            Column(
                                Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(26.dp)
                                        .background(if (active) AccentMintDim else BgElevated, CircleShape)
                                        .border(1.dp, if (active) AccentMint else BorderSubtle, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        num,
                                        color = if (active) AccentMintBright else TextSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                Text(
                                    label,
                                    color = if (active) TextPrimary else TextMuted,
                                    fontSize = 11.sp,
                                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }

                // Quick actions
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onCreate,
                        enabled = !state.busy,
                        modifier = Modifier.weight(1.4f).height(44.dp),
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                    ) { Text("+ Buat Proyek", fontWeight = FontWeight.SemiBold, fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = onImport,
                        enabled = !state.busy,
                        modifier = Modifier.weight(1f).height(44.dp),
                        shape = RoundedCornerShape(9.dp),
                        border = BorderStroke(1.dp, BorderStrong),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) { Text("Impor ZIP", fontSize = 12.sp) }
                    if (BuildConfig.GIT_RUNTIME) {
                        OutlinedButton(
                            onClick = onClone,
                            enabled = !state.busy,
                            modifier = Modifier.weight(1f).height(44.dp),
                            shape = RoundedCornerShape(9.dp),
                            border = BorderStroke(1.dp, BorderStrong),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                        ) { Text("Git Clone", fontSize = 12.sp) }
                    }
                }

                state.notice?.let {
                    Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = AccentAmber, fontSize = 12.sp)
                }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentMint, trackColor = BorderSubtle)

                if (state.projects.isNotEmpty()) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Cari proyek…", color = TextMuted, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = BgElevated,
                            unfocusedContainerColor = BgElevated,
                            focusedBorderColor = AccentMint,
                            unfocusedBorderColor = BorderSubtle,
                        ),
                    )
                }

                SectionLabel("Proyek Tersimpan (${filtered.size})")

                if (state.projects.isEmpty()) {
                    SurfaceCard(Modifier.fillMaxWidth(), padding = 20.dp) {
                        Text("Belum ada proyek", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (BuildConfig.G0_REACT_LAB) "Pilih + Buat Proyek untuk mulai dari template React, Laravel, Express, atau Go — atau impor ZIP / Git clone."
                            else "Build ini belum menyertakan runtime fullstack PRoot. Pasang APK lab fullstack untuk membuat dan menjalankan proyek.",
                            color = TextSecondary,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                    }
                } else {
                    val cols = if (windowMode.isDesktop) 3 else if (windowMode.isWide) 2 else 1
                    val rows = filtered.chunked(cols)
                    rows.forEach { rowItems ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            rowItems.forEach { item ->
                                ProjectCard(
                                    project = item,
                                    enabled = !state.busy,
                                    onOpen = { onSelect(item) },
                                    onRename = { onRename(item) },
                                    onDelete = { onDelete(item) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(cols - rowItems.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }

                // Direct embedded AI CLI banner
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(AccentCyanDim.copy(alpha = 0.65f))
                        .border(1.dp, AccentCyanBorder, RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenAiCli)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(">_", color = AccentCyan, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Text(
                        "AI CLI & Terminal PRoot berjalan langsung di dalam aplikasi ini.",
                        color = AccentCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    Text("Buka ->", color = AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ProjectCard(
    project: WebProject,
    enabled: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(BgSurface)
            .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onOpen)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                project.name,
                color = TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (project.imported) {
                StatusPill("IMPOR", AccentAmber, AccentAmberDim, AccentAmberBorder)
            }
        }
        Text(project.stack.title, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Text(
                "Rename",
                color = AccentCyan,
                fontSize = 11.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .clickable(enabled = enabled, onClick = onRename)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
            Text(
                "Hapus",
                color = TextMuted,
                fontSize = 11.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .clickable(enabled = enabled, onClick = onDelete)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
            Spacer(Modifier.weight(1f))
            Text("Buka ->", color = AccentMint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun PhoneWorkspace(
    project: WebProject,
    state: WorkspaceState,
    share: HostingState,
    model: WorkspaceModel,
    hosting: HostingModel,
    terminal: ProjectTerminal,
    ai: AiCliModel,
    git: GitModel,
    database: DatabaseModel,
    bridge: AiCliBridge,
    wordWrap: Boolean,
    onToggleWrap: () -> Unit,
    fontSize: Float,
    onFontDelta: (Float) -> Unit,
    onBack: () -> Unit,
    onRun: () -> Unit,
    onStop: () -> Unit,
    onPreviewExternal: (String) -> Unit,
    onNewFile: () -> Unit,
    onRenameFile: (String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onBackupDb: () -> Unit,
    onRestoreDb: () -> Unit,
    onExportZip: () -> Unit,
    onOpenApi: () -> Unit,
) {
    var pane by rememberSaveable(project.id) { mutableStateOf(PhonePane.EDITOR) }
    var fileQuery by rememberSaveable(project.id) { mutableStateOf("") }

    Column(Modifier.fillMaxSize().background(BgCanvas)) {
        // Top project bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(BgSurface)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val canLeave = !state.active && !share.active && !state.dirty && !state.busy
            Text(
                "<-",
                color = if (canLeave) TextPrimary else TextMuted.copy(alpha = 0.4f),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(enabled = canLeave, onClick = onBack)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(project.name, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when (state.run) {
                        RunState.RUNNING -> state.url?.removePrefix("http://") ?: "Berjalan"
                        RunState.STARTING -> state.phase.ifBlank { "Memulai…" }
                        RunState.STOPPING -> "Menghentikan…"
                        RunState.FAILED -> "Run gagal"
                        RunState.STOPPED -> project.stack.title
                    },
                    color = when (state.run) {
                        RunState.RUNNING -> AccentMint
                        RunState.FAILED -> AccentCoral
                        RunState.STARTING -> AccentAmber
                        else -> TextMuted
                    },
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (state.active) {
                Button(
                    onClick = onStop,
                    enabled = !state.busy && state.run in setOf(RunState.RUNNING, RunState.STARTING),
                    shape = RoundedCornerShape(7.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.height(32.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
                ) { Text("Stop", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
            } else {
                Button(
                    onClick = onRun,
                    enabled = !state.busy && !state.dirty,
                    shape = RoundedCornerShape(7.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.height(32.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                ) { Text("Run", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
            }
        }

        // Sub-tab strip
        HorizontalDivider(color = BorderSubtle)
        Row(
            Modifier
                .fillMaxWidth()
                .background(BgSurface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PhonePane.entries.forEach { item ->
                val selected = pane == item
                val shape = RoundedCornerShape(7.dp)
                Text(
                    text = item.label,
                    color = if (selected) AccentMintBright else TextMuted,
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier
                        .clip(shape)
                        .background(if (selected) AccentMintDim else Color.Transparent, shape)
                        .then(if (selected) Modifier.border(1.dp, BorderStrong, shape) else Modifier)
                        .clickable { pane = item }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                )
            }
        }
        HorizontalDivider(color = BorderSubtle)

        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentMint, trackColor = BorderSubtle)
        state.notice?.let { notice ->
            Text(
                notice,
                color = AccentAmber,
                fontSize = 11.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AccentAmberDim.copy(alpha = 0.6f))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            )
        }

        // Full-height active pane
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (pane) {
                PhonePane.EDITOR -> EditorStage(
                    state = state,
                    model = model,
                    wordWrap = wordWrap,
                    onToggleWrap = onToggleWrap,
                    fontSize = fontSize,
                    onFontDelta = onFontDelta,
                    onOpenFiles = { pane = PhonePane.FILES },
                )
                PhonePane.FILES -> Column(Modifier.fillMaxSize().background(BgSurface)) {
                    Row(
                        Modifier.fillMaxWidth().padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = fileQuery,
                            onValueChange = { fileQuery = it },
                            placeholder = { Text("Cari file (${state.files.size})…", fontSize = 12.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                        )
                        Button(
                            onClick = onNewFile,
                            enabled = !state.busy && !state.dirty,
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                        ) { Text("+ File", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                    }
                    HorizontalDivider(color = BorderSubtle)
                    ProjectTree(
                        files = state.files,
                        selected = state.open?.path,
                        query = fileQuery,
                        onOpen = {
                            if (!state.busy && !state.dirty) {
                                model.open(it)
                                pane = PhonePane.EDITOR
                            } else model.notify("Simpan atau batalkan perubahan dulu.")
                        },
                        onRename = onRenameFile,
                        onDelete = onDeleteFile,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
                PhonePane.GIT -> GitChangesPanel(
                    project = project,
                    model = git,
                    editorDirty = state.dirty,
                    onFilesChanged = model::reloadFromDisk,
                    onOpenFile = { path ->
                        if (!state.busy && !state.dirty) {
                            model.open(path)
                            pane = PhonePane.EDITOR
                        } else model.notify("Simpan atau batalkan perubahan dulu.")
                    },
                )
                PhonePane.DB -> DatabasePanel(
                    project = project,
                    runState = state.run,
                    dbEnv = model.liveDatabaseEnv(),
                    model = database,
                    wide = false,
                    canRun = !state.busy && !state.dirty,
                    onRunProject = onRun,
                    onBackupDb = onBackupDb,
                    onRestoreDb = onRestoreDb,
                )
                PhonePane.AI_CLI -> AiCliPanel(
                    ai = ai,
                    workspaceState = state,
                    bridge = bridge,
                    onApplyCode = { path, code -> model.applyFile(path, code) },
                    onRunShell = { cmd ->
                        terminal.ensureStarted(project)
                        terminal.command(cmd)
                        pane = PhonePane.SHELL
                    },
                    agents = terminal.agents.collectAsState().value,
                    onLaunchAgent = { agent ->
                        terminal.launchAgent(project, agent)
                        pane = PhonePane.SHELL
                    },
                    onOpenExternal = onPreviewExternal,
                    packInstaller = terminal.packInstaller,
                    onRefreshAgents = terminal::refreshAgents,
                    compactHeader = true,
                )
                PhonePane.SHELL -> TerminalPanel(model = terminal, project = project)
                PhonePane.PREVIEW -> PreviewPanel(
                    url = state.url,
                    runState = state.run,
                    phase = state.phase,
                    canRun = !state.busy && !state.dirty,
                    onRun = onRun,
                    onOpenExternal = onPreviewExternal,
                )
                PhonePane.MORE -> Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    HostingPanel(project, state, hosting)
                    SurfaceCard(Modifier.fillMaxWidth()) {
                        SectionLabel("Alat Proyek")
                        if (BuildConfig.GIT_RUNTIME) {
                            OutlinedButton(onClick = { pane = PhonePane.GIT }, enabled = !state.busy, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
                                Text("Buka Manajemen Git")
                            }
                        }
                        if (project.stack.hasDatabase) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onBackupDb,
                                    enabled = state.run == RunState.RUNNING && !state.busy,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(8.dp),
                                ) { Text("Backup DB", fontSize = 12.sp) }
                                OutlinedButton(
                                    onClick = onRestoreDb,
                                    enabled = state.run == RunState.RUNNING && !state.busy,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(8.dp),
                                ) { Text("Restore DB", fontSize = 12.sp) }
                            }
                        }
                        OutlinedButton(onClick = onOpenApi, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
                            Text("Buka API Workbench")
                        }
                        OutlinedButton(onClick = onExportZip, enabled = !state.busy, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(8.dp)) {
                            Text("Ekspor Source ZIP")
                        }
                    }
                    SurfaceCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            SectionLabel("Log Layanan (${state.logs.size})", modifier = Modifier.weight(1f))
                            if (state.logs.isNotEmpty()) {
                                Text("Clear", color = TextMuted, fontSize = 11.sp, modifier = Modifier.clickable(onClick = model::clearLogs))
                            }
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 100.dp, max = 260.dp)
                                .background(BgEditor, RoundedCornerShape(8.dp))
                                .border(1.dp, BorderSubtle, RoundedCornerShape(8.dp))
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp),
                        ) {
                            SelectionContainer {
                                Text(
                                    state.logs.takeLast(80).joinToString("\n").ifEmpty { "Belum ada log layanan." },
                                    color = TextSecondary,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopIdeWorkspace(
    project: WebProject,
    state: WorkspaceState,
    share: HostingState,
    model: WorkspaceModel,
    terminal: ProjectTerminal,
    ai: AiCliModel,
    git: GitModel,
    database: DatabaseModel,
    bridge: AiCliBridge,
    windowMode: WindowMode,
    isDex: Boolean,
    showExplorer: Boolean,
    onToggleExplorer: () -> Unit,
    showBottomDock: Boolean,
    onToggleBottomDock: () -> Unit,
    showRightAi: Boolean,
    onToggleRightAi: () -> Unit,
    wordWrap: Boolean,
    onToggleWrap: () -> Unit,
    fontSize: Float,
    onFontDelta: (Float) -> Unit,
    onBack: () -> Unit,
    onRun: () -> Unit,
    onStop: () -> Unit,
    onPreviewExternal: (String) -> Unit,
    onNewFile: () -> Unit,
    onSearchFile: () -> Unit,
    onRenameFile: (String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onOpenHosting: () -> Unit,
    onBackupDb: () -> Unit,
    onRestoreDb: () -> Unit,
    onExportZip: () -> Unit,
) {
    var stageMode by rememberSaveable(project.id) { mutableStateOf(StageMode.CODE) }
    var dockTab by rememberSaveable(project.id) { mutableStateOf(DockTab.TERMINAL) }
    val rightAiVisible = showRightAi && windowMode.isDesktop

    Column(Modifier.fillMaxSize().background(BgCanvas)) {
        // Top Workspace Header Bar (48dp)
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(BgSurface)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val canLeave = !state.active && !share.active && !state.dirty && !state.busy
            Text(
                "Proyek /",
                color = if (canLeave) TextMuted else TextMuted.copy(alpha = 0.4f),
                fontSize = 12.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .clickable(enabled = canLeave, onClick = onBack)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
            Text(project.name, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            StatusPill(project.stack.key.uppercase(), TextSecondary, BgElevated, BorderSubtle)
            val (statusLabel, sfg, sbg, sdot) = when (state.run) {
                RunState.RUNNING -> Quad("RUNNING ${state.url?.substringAfterLast(':')?.let { ":$it" }.orEmpty()}", AccentMint, AccentMintDim, AccentMint)
                RunState.STARTING -> Quad(state.phase.ifBlank { "STARTING" }, AccentAmber, AccentAmberDim, AccentAmber)
                RunState.STOPPING -> Quad("STOPPING", AccentAmber, AccentAmberDim, AccentAmber)
                RunState.FAILED -> Quad("FAILED", AccentCoral, AccentCoralDim, AccentCoral)
                RunState.STOPPED -> Quad("STOPPED", TextMuted, BgElevated, null)
            }
            StatusPill(statusLabel, sfg, sbg, if (sdot != null) BorderStrong else BorderSubtle, dot = sdot)

            Spacer(Modifier.weight(1f))

            // Code | Split | Preview segmented switcher
            Row(
                Modifier
                    .background(BgElevated, RoundedCornerShape(8.dp))
                    .border(1.dp, BorderSubtle, RoundedCornerShape(8.dp))
                    .padding(2.dp),
            ) {
                StageMode.entries.forEach { mode ->
                    val active = stageMode == mode
                    Text(
                        mode.label,
                        color = if (active) AccentMintBright else TextMuted,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (active) AccentMintDim else Color.Transparent)
                            .clickable { stageMode = mode }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            // Pane toggles
            SmallToggle("Tree", showExplorer, onToggleExplorer)
            SmallToggle("Dock", showBottomDock, onToggleBottomDock)
            if (windowMode.isDesktop) SmallToggle("AI", rightAiVisible, onToggleRightAi)

            if (state.active) {
                Button(
                    onClick = onStop,
                    enabled = !state.busy && state.run in setOf(RunState.RUNNING, RunState.STARTING),
                    shape = RoundedCornerShape(7.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier.height(30.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
                ) { Text("Stop", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
            } else {
                Button(
                    onClick = onRun,
                    enabled = !state.busy && !state.dirty,
                    shape = RoundedCornerShape(7.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier.height(30.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                ) { Text("Run", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
            }

            OutlinedButton(
                onClick = onOpenHosting,
                shape = RoundedCornerShape(7.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.height(30.dp),
                border = BorderStroke(1.dp, if (share.active) AccentMint else BorderStrong),
            ) {
                Text(
                    if (share.active) {
                        share.hostPort?.let { "Live · $it" } ?: "Live"
                    } else "Hosting",
                    color = if (share.active) AccentMint else TextPrimary,
                    fontSize = 11.sp,
                )
            }

            if (isDex) {
                StatusPill("DeX", AccentCyan, AccentCyanDim, AccentCyanBorder, dot = AccentCyan)
            }
        }
        HorizontalDivider(color = BorderSubtle)

        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = AccentMint, trackColor = BorderSubtle)

        // Main IDE Row
        Row(Modifier.weight(1f).fillMaxWidth()) {
            // Left Explorer Sidebar
            if (showExplorer) {
                Column(Modifier.width(232.dp).fillMaxHeight().background(BgSurface)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SectionLabel("Explorer", modifier = Modifier.weight(1f))
                        Text("+", color = TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable(onClick = onNewFile).padding(horizontal = 4.dp))
                        Text("Cari", color = TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable(onClick = onSearchFile).padding(horizontal = 4.dp))
                        Text("R", color = TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable(onClick = model::refreshFiles).padding(horizontal = 4.dp))
                    }
                    HorizontalDivider(color = BorderSubtle)
                    ProjectTree(
                        files = state.files,
                        selected = state.open?.path,
                        query = "",
                        onOpen = {
                            if (!state.busy && !state.dirty) model.open(it)
                            else model.notify("Simpan atau batalkan perubahan dulu.")
                        },
                        onRename = onRenameFile,
                        onDelete = onDeleteFile,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    HorizontalDivider(color = BorderSubtle)
                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionLabel("Aksi Proyek")
                        if (BuildConfig.GIT_RUNTIME) {
                            SidebarBtn("Git · Manajemen", onClick = { stageMode = StageMode.GIT }, enabled = !state.busy)
                        }
                        if (project.stack.hasDatabase) {
                            SidebarBtn("Database · Studio", onClick = { stageMode = StageMode.DB }, enabled = !state.busy)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SidebarBtn("Backup DB", onClick = onBackupDb, enabled = state.run == RunState.RUNNING && !state.busy, modifier = Modifier.weight(1f))
                                SidebarBtn("Restore DB", onClick = onRestoreDb, enabled = state.run == RunState.RUNNING && !state.busy, modifier = Modifier.weight(1f))
                            }
                        }
                        SidebarBtn("Ekspor Source ZIP", onClick = onExportZip, enabled = !state.busy)
                    }
                }
                VerticalDivider(color = BorderSubtle)
            }

            // Center Stage (Editor/Preview + Bottom Dock)
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (stageMode) {
                        StageMode.CODE -> EditorStage(state, model, wordWrap, onToggleWrap, fontSize, onFontDelta, onSearchFile)
                        StageMode.PREVIEW -> PreviewPanel(state.url, state.run, state.phase, !state.busy && !state.dirty, onRun, onPreviewExternal)
                        StageMode.GIT -> GitChangesPanel(
                            project = project,
                            model = git,
                            editorDirty = state.dirty,
                            onFilesChanged = model::reloadFromDisk,
                            onOpenFile = { path ->
                                if (!state.busy && !state.dirty) {
                                    model.open(path)
                                    stageMode = StageMode.CODE
                                } else model.notify("Simpan atau batalkan perubahan dulu.")
                            },
                        )
                        StageMode.DB -> DatabasePanel(
                            project = project,
                            runState = state.run,
                            dbEnv = model.liveDatabaseEnv(),
                            model = database,
                            wide = true,
                            canRun = !state.busy && !state.dirty,
                            onRunProject = onRun,
                            onBackupDb = onBackupDb,
                            onRestoreDb = onRestoreDb,
                        )
                        StageMode.SPLIT -> Row(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1.1f).fillMaxHeight()) {
                                EditorStage(state, model, wordWrap, onToggleWrap, fontSize, onFontDelta, onSearchFile)
                            }
                            VerticalDivider(color = BorderSubtle)
                            Box(Modifier.weight(0.9f).fillMaxHeight()) {
                                PreviewPanel(state.url, state.run, state.phase, !state.busy && !state.dirty, onRun, onPreviewExternal)
                            }
                        }
                    }
                }

                // Bottom Dock
                if (showBottomDock) {
                    HorizontalDivider(color = BorderSubtle)
                    Column(Modifier.fillMaxWidth().height(235.dp).background(BgSurface)) {
                        Row(
                            Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val tabs = if (rightAiVisible) listOf(DockTab.TERMINAL, DockTab.LOGS, DockTab.GIT) else DockTab.entries
                            tabs.forEach { tab ->
                                val active = dockTab == tab
                                val title = when (tab) {
                                    DockTab.LOGS -> "Log (${state.logs.size})"
                                    else -> tab.label
                                }
                                Text(
                                    title,
                                    color = if (active) AccentMintBright else TextMuted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier
                                        .clickable {
                                            dockTab = tab
                                            if (tab == DockTab.GIT && BuildConfig.GIT_RUNTIME) git.refresh(project)
                                        }
                                        .padding(vertical = 4.dp),
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            state.notice?.let {
                                Text(it, color = AccentAmber, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 260.dp))
                            }
                            Text("×", color = TextMuted, fontSize = 14.sp, modifier = Modifier.clickable(onClick = onToggleBottomDock).padding(horizontal = 4.dp))
                        }
                        HorizontalDivider(color = BorderSubtle)
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            when (dockTab) {
                                DockTab.TERMINAL -> TerminalPanel(terminal, project, showHeader = true)
                                DockTab.LOGS -> Column(Modifier.fillMaxSize().background(BgEditor)) {
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
                                        Text("Clear", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable(onClick = model::clearLogs))
                                    }
                                    SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp)) {
                                        Text(
                                            state.logs.takeLast(120).joinToString("\n").ifEmpty { "Belum ada log layanan." },
                                            color = TextSecondary,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                        )
                                    }
                                }
                                DockTab.GIT -> GitChangesPanel(
                                    project = project,
                                    model = git,
                                    editorDirty = state.dirty,
                                    onFilesChanged = model::reloadFromDisk,
                                    onOpenFile = { path ->
                                        if (!state.busy && !state.dirty) model.open(path)
                                        else model.notify("Simpan atau batalkan perubahan dulu.")
                                    },
                                )
                                DockTab.AI_CLI -> AiCliPanel(
                                    ai = ai,
                                    workspaceState = state,
                                    bridge = bridge,
                                    onApplyCode = { path, code -> model.applyFile(path, code) },
                                    onRunShell = { cmd ->
                                        terminal.ensureStarted(project)
                                        terminal.command(cmd)
                                        dockTab = DockTab.TERMINAL
                                    },
                                    agents = terminal.agents.collectAsState().value,
                                    onLaunchAgent = { agent ->
                                        terminal.launchAgent(project, agent)
                                        dockTab = DockTab.TERMINAL
                                    },
                                    onOpenExternal = onPreviewExternal,
                                    packInstaller = terminal.packInstaller,
                                    onRefreshAgents = terminal::refreshAgents,
                                    compactHeader = true,
                                )
                            }
                        }
                    }
                }
            }

            // Right AI CLI Rail (Desktop >= 1180dp)
            if (rightAiVisible) {
                VerticalDivider(color = BorderSubtle)
                Box(Modifier.width(356.dp).fillMaxHeight()) {
                    AiCliPanel(
                        ai = ai,
                        workspaceState = state,
                        bridge = bridge,
                        onApplyCode = { path, code -> model.applyFile(path, code) },
                        onRunShell = { cmd ->
                            terminal.ensureStarted(project)
                            terminal.command(cmd)
                            if (!showBottomDock) onToggleBottomDock()
                            dockTab = DockTab.TERMINAL
                        },
                        agents = terminal.agents.collectAsState().value,
                        onLaunchAgent = { agent ->
                            terminal.launchAgent(project, agent)
                            if (!showBottomDock) onToggleBottomDock()
                            dockTab = DockTab.TERMINAL
                        },
                        onOpenExternal = onPreviewExternal,
                        packInstaller = terminal.packInstaller,
                        onRefreshAgents = terminal::refreshAgents,
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorStage(
    state: WorkspaceState,
    model: WorkspaceModel,
    wordWrap: Boolean,
    onToggleWrap: () -> Unit,
    fontSize: Float,
    onFontDelta: (Float) -> Unit,
    onOpenFiles: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(BgEditor)) {
        // Open File Tabs Bar
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .background(BgSurface),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.openTabs.forEach { tabPath ->
                    val active = state.open?.path == tabPath
                    val dirty = active && state.dirty
                    Row(
                        Modifier
                            .fillMaxHeight()
                            .background(if (active) BgEditor else Color.Transparent)
                            .clickable { if (!active) model.open(tabPath) }
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (dirty) Box(Modifier.size(6.dp).background(AccentAmber, CircleShape))
                        Text(
                            tabPath.substringAfterLast('/'),
                            color = if (active) TextPrimary else TextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                        )
                        Text(
                            "×",
                            color = TextMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.clickable { model.closeTab(tabPath) }.padding(horizontal = 2.dp),
                        )
                    }
                    VerticalDivider(color = BorderSubtle, modifier = Modifier.fillMaxHeight())
                }
            }
            Row(
                Modifier.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "Wrap",
                    color = if (wordWrap) AccentMint else TextMuted,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.clickable(onClick = onToggleWrap).padding(horizontal = 4.dp),
                )
                Text("A-", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable { onFontDelta(-1f) }.padding(horizontal = 3.dp))
                Text("A+", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable { onFontDelta(1f) }.padding(horizontal = 3.dp))
                if (state.dirty) {
                    Text(
                        "Batal",
                        color = AccentCoral,
                        fontSize = 10.sp,
                        modifier = Modifier.clickable(onClick = model::discard).padding(horizontal = 4.dp),
                    )
                    Text(
                        "Simpan",
                        color = AccentMintInk,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(AccentMint)
                            .clickable(enabled = !state.busy, onClick = model::save)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
        HorizontalDivider(color = BorderSubtle)

        val file = state.open
        if (file == null) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Tidak ada file terbuka", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    OutlinedButton(onClick = onOpenFiles, shape = RoundedCornerShape(8.dp)) {
                        Text("Pilih File (${state.files.size})")
                    }
                }
            }
        } else {
            HighlightedEditor(
                path = file.path,
                text = state.draft,
                enabled = !state.busy,
                onEdit = model::edit,
                wordWrap = wordWrap,
                fontSizeSp = fontSize,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            // Tiny status bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(BgSurface)
                    .padding(horizontal = 12.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(file.path, color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${state.draft.lines().size} ln · UTF-8", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun SmallToggle(label: String, active: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Text(
        label,
        color = if (active) AccentMint else TextMuted,
        fontSize = 10.sp,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier
            .clip(shape)
            .background(if (active) AccentMintDim else BgElevated, shape)
            .border(1.dp, if (active) BorderStrong else BorderSubtle, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    )
}

@Composable
private fun SidebarBtn(label: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(BgElevated, shape)
            .border(1.dp, BorderSubtle, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (enabled) TextPrimary else TextMuted,
            fontSize = 10.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

@Composable
private fun CreateProjectDialog(importing: Boolean, onClose: () -> Unit, onCreate: (String, ProjectStack) -> Unit) {
    val choices = ProjectStack.entries.filter(ProjectStack::available)
    var selected by rememberSaveable { mutableStateOf(choices.firstOrNull()?.name) }
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = BgSurface,
        title = { Text(if (importing) "Impor proyek ZIP" else "Buat proyek baru", color = TextPrimary) },
        text = {
            Column(
                Modifier.heightIn(max = 410.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(name, { name = it.take(60) }, label = { Text("Nama proyek") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (choices.isEmpty()) Text("Build ini perlu runtime fullstack untuk membuat proyek.", color = AccentAmber, fontSize = 12.sp)
                else SectionLabel("Pilih Stack")
                choices.forEach { stack ->
                    FilterChip(selected == stack.name, { selected = stack.name }, { Text(stack.title, fontSize = 12.sp) })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { selected?.let { onCreate(name, ProjectStack.valueOf(it)) } },
                enabled = selected != null && name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
            ) { Text(if (importing) "Impor" else "Buat") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Batal") } },
    )
}

@Composable
private fun NewFileDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var path by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BgSurface,
        title = { Text("File baru", color = TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Masukkan path relatif (folder akan dibuat otomatis).", color = TextSecondary, fontSize = 12.sp)
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text("Contoh: src/utils.js") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(path.trim()) },
                enabled = path.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
            ) { Text("Buat") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
    )
}

@Composable
private fun RenameDialog(title: String, label: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var value by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BgSurface,
        title = { Text(title, color = TextPrimary) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.take(180) },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(value.trim()) },
                enabled = value.isNotBlank() && value.trim() != initial,
                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
            ) { Text("Simpan") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
    )
}

@Composable
private fun FileDialog(files: List<String>, onClose: () -> Unit, onOpen: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = BgSurface,
        title = { Text("Cari file proyek", color = TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, label = { Text("Nama file…") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                ProjectTree(files, null, query, onOpen, modifier = Modifier.heightIn(max = 340.dp))
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Tutup") } },
    )
}
