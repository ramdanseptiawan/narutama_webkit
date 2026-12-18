package id.narutama.webkit

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun GitCloneDialog(onDismiss: () -> Unit, onClone: (String, String, ProjectStack, String) -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    val choices = ProjectStack.entries.filter(ProjectStack::available)
    var stack by rememberSaveable { mutableStateOf(choices.firstOrNull()?.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BgSurface,
        title = { Text("Clone proyek Git", color = TextPrimary) },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(url, { url = it }, label = { Text("URL Git HTTPS") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(name, { name = it.take(60) }, label = { Text("Nama proyek") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    token, { token = it },
                    label = { Text("HTTPS PAT Token (opsional, repo privat)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Text("Token hanya dikirim lewat header HTTP sekali pakai dan tidak disimpan di .git/config.", color = TextMuted, fontSize = 10.sp)
                SectionLabel("Template Runtime", modifier = Modifier.padding(top = 4.dp))
                choices.forEach { option ->
                    FilterChip(stack == option.name, { stack = option.name }, { Text(option.title, fontSize = 12.sp) })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { stack?.let { onClone(url.trim(), name.trim(), ProjectStack.valueOf(it), token.trim()) } },
                enabled = stack != null && url.trim().startsWith("https://") && name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
            ) { Text("Clone") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GitChangesPanel(
    project: WebProject,
    model: GitModel,
    editorDirty: Boolean,
    onFilesChanged: () -> Unit,
    onOpenFile: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui by model.state.collectAsState()
    val snapshot = ui.snapshot?.takeIf { it.projectId == project.id }
    val status = snapshot?.status

    var commitMessage by rememberSaveable(project.id) { mutableStateOf("") }
    var showHistory by rememberSaveable(project.id) { mutableStateOf(false) }
    var branchMenuOpen by remember { mutableStateOf(false) }
    var newBranchOpen by remember { mutableStateOf(false) }
    var remoteBranchesOpen by remember { mutableStateOf(false) }
    var configOpen by remember { mutableStateOf(false) }
    var reviewCommitOpen by remember { mutableStateOf(false) }
    var discardTarget by remember { mutableStateOf<GitFileChange?>(null) }
    var deleteBranchTarget by remember { mutableStateOf<String?>(null) }
    var expandedDiffs by remember(project.id) { mutableStateOf(setOf<String>()) }

    LaunchedEffect(project.id) {
        if (BuildConfig.GIT_RUNTIME && !ui.busy) {
            model.refresh(project)
        }
    }

    if (!BuildConfig.GIT_RUNTIME) {
        Box(modifier.fillMaxSize().background(BgCanvas).padding(24.dp), contentAlignment = Alignment.Center) {
            Text("Runtime Git belum tersedia pada build ini.", color = TextMuted, fontSize = 12.sp)
        }
        return
    }

    Column(modifier.fillMaxSize().background(BgCanvas)) {
        if (ui.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = AccentMint, trackColor = BorderSubtle)
        }

        if (status == null) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(ui.error ?: "Memuat status Git…", color = if (ui.error != null) AccentCoral else TextSecondary, fontSize = 12.sp)
                    OutlinedButton(onClick = { model.refresh(project) }, enabled = !ui.busy, shape = RoundedCornerShape(8.dp)) {
                        Text("Muat Ulang")
                    }
                }
            }
            return
        }

        if (!status.initialized) {
            Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                SurfaceCard(Modifier.widthIn(max = 420.dp).fillMaxWidth(), padding = 18.dp) {
                    SectionLabel("Manajemen Git")
                    Text("Repositori belum diinisialisasi", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Inisialisasi repositori Git lokal (branch main) untuk melacak perubahan, branch, stash, checkpoint, diff, dan sync remote.",
                        color = TextSecondary, fontSize = 12.sp, lineHeight = 18.sp,
                    )
                    Button(
                        onClick = { model.init(project) },
                        enabled = !ui.busy,
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                    ) { Text("Inisialisasi Git (main)", fontWeight = FontWeight.SemiBold) }
                }
            }
            return
        }

        val changes = status.changes
        val staged = changes.filter { it.staged }
        val branches = snapshot.branches

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header & Controls Card
            item(key = "header") {
                SurfaceCard(Modifier.fillMaxWidth(), padding = 12.dp, spacing = 8.dp) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box {
                            StatusPill(
                                label = "br: ${branches.current} v",
                                fg = AccentViolet,
                                bg = AccentVioletDim,
                                border = AccentVioletBorder,
                                onClick = { branchMenuOpen = true },
                            )
                            DropdownMenu(branchMenuOpen, { branchMenuOpen = false }) {
                                if (branches.hasRemotes) {
                                    DropdownMenuItem(
                                        text = { Text("Remote branches…", fontSize = 12.sp) },
                                        onClick = {
                                            branchMenuOpen = false
                                            remoteBranchesOpen = true
                                            model.loadRemoteBranches(project)
                                        },
                                    )
                                }
                                branches.branches.forEach { br ->
                                    DropdownMenuItem(
                                        text = {
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    if (br == branches.current) "● $br" else br,
                                                    color = if (br == branches.current) AccentMint else TextPrimary,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 12.sp,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                if (br != branches.current) {
                                                    Text(
                                                        "×",
                                                        color = AccentCoral,
                                                        fontSize = 14.sp,
                                                        modifier = Modifier.clickable {
                                                            branchMenuOpen = false
                                                            deleteBranchTarget = br
                                                        }.padding(horizontal = 6.dp),
                                                    )
                                                }
                                            }
                                        },
                                        onClick = {
                                            branchMenuOpen = false
                                            if (br != branches.current) {
                                                model.checkoutBranch(project, br, create = false, onFilesChanged = onFilesChanged)
                                            }
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("+ Branch baru…", color = AccentMint, fontSize = 12.sp) },
                                    onClick = { branchMenuOpen = false; newBranchOpen = true },
                                )
                            }
                        }

                        Text(
                            "${staged.size}/${changes.size} staged",
                            color = TextSecondary,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (status.aheadCount > 0 || status.behindCount > 0) {
                            StatusPill("↑${status.aheadCount} ↓${status.behindCount}", AccentCyan, AccentCyanDim, AccentCyanBorder)
                        }
                        GitSmallBtn(if (showHistory) "Changes" else "History", active = showHistory) { showHistory = !showHistory }
                        GitSmallBtn("Config") { configOpen = true }
                        GitSmallBtn("R", enabled = !ui.busy) { model.refresh(project) }
                    }

                    // Action strip
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        GitSmallBtn("Stage All", enabled = !ui.busy && changes.isNotEmpty()) { model.stageAll(project) }
                        if (staged.isNotEmpty()) {
                            GitSmallBtn("Unstage All", enabled = !ui.busy) { model.unstageAll(project) }
                        }
                        if (branches.hasRemotes) {
                            GitSmallBtn("Fetch", enabled = !ui.busy) { model.fetch(project) }
                            GitSmallBtn("Pull", enabled = !ui.busy && !editorDirty) { model.pull(project, onFilesChanged) }
                            GitSmallBtn("Push", enabled = !ui.busy) { model.push(project) }
                        } else {
                            GitSmallBtn("+ Remote", enabled = !ui.busy) { configOpen = true }
                        }
                        GitSmallBtn("Stash", enabled = !ui.busy && changes.isNotEmpty() && !editorDirty) {
                            model.stashSave(project, onFilesChanged)
                        }
                        if (snapshot.stashes.isNotEmpty()) {
                            GitSmallBtn("Pop (${snapshot.stashes.size})", enabled = !ui.busy && !editorDirty) {
                                model.stashPop(project, onFilesChanged)
                            }
                        }
                        if (status.isShallow && branches.hasRemotes) {
                            GitSmallBtn("Unshallow", enabled = !ui.busy) { model.unshallow(project) }
                        }
                    }

                    // Checkpoints strip (from narutama-android-devkit)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusPill(
                            label = "+ Checkpoint",
                            fg = AccentCyan,
                            bg = AccentCyanDim,
                            border = AccentCyanBorder,
                            onClick = { if (!ui.busy) model.createCheckpoint(project) },
                        )
                        snapshot.checkpoints.firstOrNull()?.let { latest ->
                            StatusPill(
                                label = "Recover · ${latest.label}",
                                fg = AccentAmber,
                                bg = AccentAmberDim,
                                border = AccentAmberBorder,
                                onClick = { if (!ui.busy && !editorDirty) model.recoverCheckpoint(project, latest.refName, onFilesChanged) },
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }

                    if (status.hasConflicts) {
                        Text(
                            "Konflik merge terdeteksi. Pilih Ours / Theirs pada file di bawah atau selesaikan di editor.",
                            color = AccentCoral,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(AccentCoralDim, RoundedCornerShape(7.dp))
                                .border(1.dp, AccentCoralBorder, RoundedCornerShape(7.dp))
                                .padding(8.dp),
                        )
                    }

                    ui.error?.let {
                        Text(it, color = AccentCoral, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                    ui.notice?.let {
                        Text(it, color = AccentMint, fontSize = 11.sp)
                    }
                    if (editorDirty) {
                        Text("Ada perubahan editor belum disimpan. Simpan dulu sebelum commit/pull/stash.", color = AccentAmber, fontSize = 10.sp)
                    }

                    // Commit bar
                    if (!showHistory) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = commitMessage,
                                onValueChange = { commitMessage = it.take(300) },
                                placeholder = { Text("Pesan commit (tidak auto-push)…", fontSize = 11.sp, color = TextMuted) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                textStyle = TextStyle(fontSize = 12.sp, color = TextPrimary),
                                shape = RoundedCornerShape(8.dp),
                            )
                            Button(
                                onClick = {
                                    if (ui.authorName.isBlank() || ui.authorEmail.isBlank()) configOpen = true
                                    else reviewCommitOpen = true
                                },
                                enabled = !ui.busy && !editorDirty && commitMessage.isNotBlank() && staged.isNotEmpty(),
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                            ) { Text("Commit", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                        }
                    }
                }
            }

            if (showHistory) {
                if (snapshot.commits.isEmpty()) {
                    item(key = "no-commits") {
                        SurfaceCard(Modifier.fillMaxWidth()) {
                            Text("Belum ada riwayat commit", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("Stage file dan buat commit pertama Anda.", color = TextMuted, fontSize = 11.sp)
                        }
                    }
                } else {
                    items(snapshot.commits, key = { it.hash }) { commit ->
                        SurfaceCard(Modifier.fillMaxWidth(), padding = 10.dp, spacing = 4.dp) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(commit.subject, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                StatusPill(commit.shortHash, AccentCyan, AccentCyanDim, AccentCyanBorder)
                            }
                            Text("${commit.author} · ${commit.dateIso.take(10)}", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            } else {
                // Changed Files list
                if (changes.isNotEmpty()) {
                    item(key = "changed-files") {
                        SurfaceCard(Modifier.fillMaxWidth(), padding = 10.dp, spacing = 6.dp) {
                            SectionLabel("File Berubah (${changes.size})")
                            changes.forEach { change ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    StatusPill(
                                        label = change.changeType.code,
                                        fg = when {
                                            change.changeType == GitChangeType.CONFLICTED -> AccentCoral
                                            change.staged -> AccentMint
                                            else -> AccentAmber
                                        },
                                        bg = when {
                                            change.changeType == GitChangeType.CONFLICTED -> AccentCoralDim
                                            change.staged -> AccentMintDim
                                            else -> AccentAmberDim
                                        },
                                    )
                                    Text(
                                        change.relativePath,
                                        color = TextPrimary,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).clickable { onOpenFile(change.relativePath) },
                                    )
                                    GitSmallBtn(
                                        label = if (change.staged) "Staged" else "Stage",
                                        active = change.staged,
                                        enabled = !ui.busy,
                                    ) {
                                        if (change.staged) model.unstageFile(project, change.relativePath)
                                        else model.stageFile(project, change.relativePath)
                                    }
                                    if (change.changeType == GitChangeType.CONFLICTED) {
                                        GitSmallBtn("Ours", enabled = !ui.busy) { model.resolveConflict(project, change.relativePath, true, onFilesChanged) }
                                        GitSmallBtn("Theirs", enabled = !ui.busy) { model.resolveConflict(project, change.relativePath, false, onFilesChanged) }
                                    }
                                    Text(
                                        "×",
                                        color = AccentCoral,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .clickable(enabled = !ui.busy && !editorDirty) { discardTarget = change }
                                            .padding(horizontal = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    item(key = "clean") {
                        SurfaceCard(Modifier.fillMaxWidth()) {
                            Text("Working tree bersih", color = AccentMint, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("Perubahan dari Editor kode atau AI CLI akan muncul di sini untuk ditinjau & di-commit.", color = TextMuted, fontSize = 11.sp)
                        }
                    }
                }

                // Unified Diff Viewer with per-hunk Accept / Discard
                items(snapshot.diffs, key = { it.relativePath }) { diff ->
                    val parsedHunks = remember(diff.unifiedPatch) { UnifiedDiffHunkSplitter.split(diff.unifiedPatch) }
                    val isExpanded = diff.relativePath in expandedDiffs
                    SurfaceCard(Modifier.fillMaxWidth(), padding = 10.dp, spacing = 6.dp) {
                        Row(
                            Modifier.fillMaxWidth().clickable { onOpenFile(diff.relativePath) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "[${diff.changeType.code}] ${diff.relativePath}",
                                color = TextPrimary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text("+${diff.additions}", color = AccentMint, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            Text("-${diff.deletions}", color = AccentCoral, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                        if (parsedHunks.isNotEmpty()) {
                            parsedHunks.forEach { hunk ->
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(BgEditor, RoundedCornerShape(7.dp))
                                        .border(1.dp, BorderSubtle, RoundedCornerShape(7.dp))
                                        .padding(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            hunk.headerLine,
                                            color = AccentViolet,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        GitSmallBtn("Accept", active = true, enabled = !ui.busy) {
                                            model.acceptHunk(project, hunk.standalonePatch)
                                        }
                                        GitSmallBtn("Discard", enabled = !ui.busy && !editorDirty) {
                                            model.discardHunk(project, hunk.standalonePatch, onFilesChanged)
                                        }
                                    }
                                    val lines = if (isExpanded) hunk.bodyLines else hunk.bodyLines.take(30)
                                    lines.forEach { line ->
                                        val (fg, bg) = when {
                                            line.startsWith("+") -> AccentMint to AccentMintDim.copy(alpha = 0.4f)
                                            line.startsWith("-") -> AccentCoral to AccentCoralDim.copy(alpha = 0.4f)
                                            else -> TextSecondary to Color.Transparent
                                        }
                                        Text(
                                            line,
                                            color = fg,
                                            fontSize = 10.5.sp,
                                            lineHeight = 15.sp,
                                            fontFamily = FontFamily.Monospace,
                                            modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 3.dp),
                                        )
                                    }
                                }
                            }
                            if (!isExpanded && diff.unifiedPatch.lines().size > 40) {
                                Text(
                                    "Tampilkan semua diff…",
                                    color = AccentCyan,
                                    fontSize = 11.sp,
                                    modifier = Modifier.clickable { expandedDiffs = expandedDiffs + diff.relativePath },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialogs
    if (reviewCommitOpen && status != null) {
        val staged = status.changes.filter { it.staged }
        AlertDialog(
            onDismissRequest = { reviewCommitOpen = false },
            containerColor = BgSurface,
            title = { Text("Commit ${staged.size} file staged?", color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Pesan: ${commitMessage.trim()}", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Text("Penulis: ${ui.authorName} <${ui.authorEmail}>", color = TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    HorizontalDivider(color = BorderSubtle)
                    LazyColumn(Modifier.heightIn(max = 200.dp)) {
                        items(staged) { ch ->
                            Text("[${ch.changeType.code}] ${ch.relativePath}", color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val msg = commitMessage.trim()
                        reviewCommitOpen = false
                        commitMessage = ""
                        model.commit(project, msg)
                    },
                    enabled = staged.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                ) { Text("Commit") }
            },
            dismissButton = { TextButton(onClick = { reviewCommitOpen = false }) { Text("Batal") } },
        )
    }

    discardTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { discardTarget = null },
            containerColor = BgSurface,
            title = { Text("Batalkan perubahan?", color = TextPrimary) },
            text = {
                Text(
                    if (target.changeType == GitChangeType.UNTRACKED) "File baru '${target.relativePath}' akan dihapus permanen."
                    else "Edit yang belum di-commit pada '${target.relativePath}' akan dikembalikan.",
                    color = TextSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = { discardTarget = null; model.discardFile(project, target, onFilesChanged) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
                ) { Text("Discard") }
            },
            dismissButton = { TextButton(onClick = { discardTarget = null }) { Text("Batal") } },
        )
    }

    deleteBranchTarget?.let { br ->
        AlertDialog(
            onDismissRequest = { deleteBranchTarget = null },
            containerColor = BgSurface,
            title = { Text("Hapus branch '$br'?", color = TextPrimary) },
            text = { Text("Branch lokal '$br' akan dihapus permanen (git branch -D).", color = TextSecondary) },
            confirmButton = {
                Button(
                    onClick = { deleteBranchTarget = null; model.deleteBranch(project, br) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
                ) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { deleteBranchTarget = null }) { Text("Batal") } },
        )
    }

    if (newBranchOpen) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newBranchOpen = false },
            containerColor = BgSurface,
            title = { Text("Buat & pindah branch", color = TextPrimary) },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text("Nama branch (mis. feat/login)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                Button(
                    onClick = {
                        val target = name.trim()
                        newBranchOpen = false
                        model.checkoutBranch(project, target, create = true, onFilesChanged = onFilesChanged)
                    },
                    enabled = name.isNotBlank() && !editorDirty,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                ) { Text("Buat") }
            },
            dismissButton = { TextButton(onClick = { newBranchOpen = false }) { Text("Batal") } },
        )
    }

    if (remoteBranchesOpen) {
        AlertDialog(
            onDismissRequest = { remoteBranchesOpen = false },
            containerColor = BgSurface,
            title = { Text("Remote branches (origin)", color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (ui.remoteBranchesLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentMint)
                    LazyColumn(Modifier.heightIn(max = 260.dp)) {
                        if (!ui.remoteBranchesLoading && ui.remoteBranches.isEmpty()) {
                            item { Text("Tidak ada remote branch ditemukan.", color = TextMuted, fontSize = 12.sp) }
                        }
                        items(ui.remoteBranches, key = { it.displayName }) { rb ->
                            DropdownMenuItem(
                                text = { Text(rb.displayName, fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                                onClick = {
                                    remoteBranchesOpen = false
                                    model.checkoutRemoteBranch(project, rb, onFilesChanged)
                                },
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { remoteBranchesOpen = false }) { Text("Tutup") } },
            dismissButton = { TextButton(onClick = { model.loadRemoteBranches(project) }, enabled = !ui.remoteBranchesLoading) { Text("Refresh") } },
        )
    }

    if (configOpen) {
        var name by remember { mutableStateOf(ui.authorName) }
        var email by remember { mutableStateOf(ui.authorEmail) }
        var remote by remember { mutableStateOf(snapshot?.branches?.remoteUrl.orEmpty()) }
        var token by remember { mutableStateOf(ui.httpsToken) }
        AlertDialog(
            onDismissRequest = { configOpen = false },
            containerColor = BgSurface,
            title = { Text("Pengaturan Git", color = TextPrimary) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Nama penulis commit") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(email, { email = it }, label = { Text("Email Git") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(remote, { remote = it }, label = { Text("Remote origin URL (HTTPS)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        token, { token = it },
                        label = { Text("HTTPS PAT Token (opsional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    Text("Nama, email, dan token disimpan privat di perangkat; token dikirim lewat header HTTP sekali pakai saat sync.", color = TextMuted, fontSize = 10.sp)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        configOpen = false
                        model.saveSettings(project, name, email, token, remote)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                ) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { configOpen = false }) { Text("Batal") } },
        )
    }
}

@Composable
private fun GitSmallBtn(label: String, active: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Text(
        text = label,
        color = when {
            !enabled -> TextMuted.copy(alpha = 0.45f)
            active -> AccentMintBright
            else -> TextPrimary
        },
        fontSize = 10.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .clip(shape)
            .background(if (active) AccentMintDim else BgElevated, shape)
            .border(1.dp, if (active) BorderStrong else BorderSubtle, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}
