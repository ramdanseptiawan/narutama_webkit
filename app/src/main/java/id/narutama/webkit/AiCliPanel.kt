package id.narutama.webkit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun AiCliPanel(
    ai: AiCliModel,
    workspaceState: WorkspaceState,
    bridge: AiCliBridge,
    onApplyCode: (path: String, code: String) -> Unit,
    onRunShell: (command: String) -> Unit,
    onOpenProjectPicker: (() -> Unit)? = null,
    agents: List<CliAgentInfo> = emptyList(),
    onLaunchAgent: ((CliAgent) -> Unit)? = null,
    onOpenExternal: ((String) -> Unit)? = null,
    embeddedTerminal: ProjectTerminal? = null,
    packInstaller: CompanionPackInstaller? = null,
    onRefreshAgents: (() -> Unit)? = null,
    compactHeader: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val state by ai.state.collectAsState()
    val context = LocalContext.current
    var input by rememberSaveable { mutableStateOf("") }
    var historyIndex by remember { mutableIntStateOf(-1) }
    var configOpen by rememberSaveable { mutableStateOf(false) }
    var pendingApply by remember { mutableStateOf<Pair<String, String>?>(null) }
    var mode by rememberSaveable { mutableStateOf(if (agents.isNotEmpty() && onLaunchAgent != null) "NATIVE" else "API") }
    var showEmbeddedPty by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val snapshot = remember(workspaceState) {
        AiContextSnapshot(
            project = workspaceState.project,
            runState = workspaceState.run,
            url = workspaceState.url,
            files = workspaceState.files,
            activeFile = workspaceState.open,
            draft = workspaceState.draft,
            logs = workspaceState.logs,
        )
    }

    LaunchedEffect(state.messages.size, state.busy) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    fun submit() {
        val text = input.trim()
        if (text.isEmpty() || state.busy) return
        input = ""
        historyIndex = -1
        ai.submit(text, snapshot, bridge, onOpenConfig = { configOpen = true })
    }

    Column(modifier.fillMaxSize().background(BgCanvas)) {
        if (agents.isNotEmpty() && onLaunchAgent != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(BgSurface)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf("NATIVE" to "Native CLI", "API" to "API Chat").forEach { (id, label) ->
                    val active = mode == id
                    val shape = RoundedCornerShape(6.dp)
                    Text(
                        text = label,
                        color = if (active) AccentMintBright else TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier
                            .clip(shape)
                            .background(if (active) AccentMintDim else BgElevated, shape)
                            .border(1.dp, if (active) BorderStrong else BorderSubtle, shape)
                            .clickable { mode = id }
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (mode == "NATIVE" && showEmbeddedPty && embeddedTerminal != null) {
                    Text(
                        text = "← Agen",
                        color = AccentCyan,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .clickable { showEmbeddedPty = false }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
            }
            HorizontalDivider(color = BorderSubtle)
        }

        if (mode == "NATIVE" && agents.isNotEmpty() && onLaunchAgent != null) {
            if (showEmbeddedPty && embeddedTerminal != null && workspaceState.project != null) {
                TerminalPanel(
                    model = embeddedTerminal,
                    project = workspaceState.project,
                    showHeader = true,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            } else {
                NativeAgentsPanel(
                    agents = agents,
                    project = workspaceState.project,
                    onLaunchAgent = { agent ->
                        onLaunchAgent(agent)
                        if (embeddedTerminal != null) showEmbeddedPty = true
                    },
                    onOpenUrl = onOpenExternal,
                    onOpenProjectPicker = onOpenProjectPicker,
                    packInstaller = packInstaller,
                    onRefreshAgents = onRefreshAgents,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
            return
        }

        // Header bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(BgSurface)
                .padding(horizontal = 12.dp, vertical = if (compactHeader) 7.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!compactHeader) {
                Text(
                    ">_ AI CLI",
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )
            }
            val configured = state.config.isConfigured
            Box(Modifier.weight(1f)) {
                StatusPill(
                    label = state.config.displayLabel,
                    fg = if (configured) AccentViolet else AccentAmber,
                    bg = if (configured) AccentVioletDim else AccentAmberDim,
                    border = if (configured) AccentVioletBorder else AccentAmberBorder,
                    dot = if (configured) AccentViolet else AccentAmber,
                    onClick = { configOpen = true },
                )
            }
            Text(
                "Config",
                color = AccentCyan,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { configOpen = true }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
            Text(
                "Clear",
                color = TextMuted,
                fontSize = 11.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = ai::clear)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
        HorizontalDivider(color = BorderSubtle)

        // Context bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(BgSurface.copy(alpha = 0.7f))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val proj = workspaceState.project
            if (proj == null) {
                StatusPill(
                    label = "Tanpa proyek",
                    fg = TextMuted,
                    bg = BgElevated,
                    border = BorderSubtle,
                    onClick = onOpenProjectPicker,
                )
            } else {
                StatusPill(
                    label = proj.name,
                    fg = AccentMint,
                    bg = AccentMintDim,
                    border = BorderStrong,
                    dot = if (workspaceState.run == RunState.RUNNING) AccentMint else null,
                )
                workspaceState.open?.let { active ->
                    val on = state.config.attachActiveFile
                    StatusPill(
                        label = "ctx: ${active.path.substringAfterLast('/')}" + if (on) " ✓" else "",
                        fg = if (on) AccentCyan else TextMuted,
                        bg = if (on) AccentCyanDim else BgElevated,
                        border = if (on) AccentCyanBorder else BorderSubtle,
                        onClick = ai::toggleAttachActive,
                    )
                }
                state.pinnedFiles.forEach { pinned ->
                    StatusPill(
                        label = "+ ${pinned.substringAfterLast('/')} ×",
                        fg = TextSecondary,
                        bg = BgElevated,
                        border = BorderStrong,
                        onClick = { ai.togglePinFile(pinned) },
                    )
                }
            }
        }
        HorizontalDivider(color = BorderSubtle)

        // Transcript
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(state.messages, key = { it.id }) { msg ->
                CliMessageItem(
                    message = msg,
                    hasProject = workspaceState.project != null,
                    activePath = workspaceState.open?.path,
                    onCopy = { copyToClipboard(context, "Kode AI CLI", it) },
                    onApply = { path, code -> pendingApply = path to code },
                    onRun = { cmd ->
                        onRunShell(cmd)
                        ai.recordTool("▶ Dikirim ke Terminal PRoot: `$cmd`")
                    },
                )
            }
            if (state.busy) {
                item(key = "thinking") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(AccentVioletDim.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .border(1.dp, AccentVioletBorder, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = AccentViolet)
                        Text(
                            "Memproses dengan ${state.config.model}…",
                            color = AccentViolet,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "Batal",
                            color = AccentCoral,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable(onClick = ai::cancel).padding(4.dp),
                        )
                    }
                }
            }
        }

        // Slash quick strip
        HorizontalDivider(color = BorderSubtle)
        Row(
            Modifier
                .fillMaxWidth()
                .background(BgSurface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf("/help", "/status", "/fix", "/files", "/logs", "/read ", "/run ", "/config", "/clear").forEach { cmd ->
                val shape = RoundedCornerShape(6.dp)
                Text(
                    text = cmd.trim(),
                    color = TextSecondary,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .clip(shape)
                        .background(BgElevated, shape)
                        .border(1.dp, BorderSubtle, shape)
                        .clickable {
                            if (cmd.endsWith(" ")) {
                                input = cmd
                            } else {
                                input = cmd
                                submit()
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        // Prompt bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(BgSurface)
                .padding(start = 10.dp, end = 10.dp, bottom = 10.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it.take(4000) },
                modifier = Modifier
                    .weight(1f)
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown) {
                            when (event.key) {
                                Key.DirectionUp -> if (state.history.isNotEmpty() && (input.isEmpty() || historyIndex >= 0)) {
                                    historyIndex = (historyIndex + 1).coerceAtMost(state.history.lastIndex)
                                    input = state.history[state.history.lastIndex - historyIndex]
                                    true
                                } else false
                                Key.DirectionDown -> if (historyIndex >= 0) {
                                    historyIndex -= 1
                                    input = if (historyIndex < 0) "" else state.history[state.history.lastIndex - historyIndex]
                                    true
                                } else false
                                else -> false
                            }
                        } else false
                    },
                placeholder = {
                    Text(
                        "Tanya AI atau ketik /run…",
                        color = TextMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Text(
                        ">_",
                        color = AccentMint,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                },
                textStyle = TextStyle(color = TextPrimary, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                singleLine = true,
                enabled = !state.busy,
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = BgElevated,
                    unfocusedContainerColor = BgElevated,
                    focusedBorderColor = AccentMint,
                    unfocusedBorderColor = BorderStrong,
                    cursorColor = AccentMint,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
            )
            Button(
                onClick = ::submit,
                enabled = !state.busy && input.isNotBlank(),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
            ) {
                Text("Kirim", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (configOpen) {
        AiConfigDialog(
            ai = ai,
            current = state.config,
            onDismiss = { configOpen = false },
            onSave = { provider, model, baseUrl, key, attach ->
                ai.saveConfig(provider, model, baseUrl, key, attach)
                configOpen = false
            },
        )
    }

    pendingApply?.let { (path, code) ->
        var targetPath by remember(path) { mutableStateOf(path) }
        AlertDialog(
            onDismissRequest = { pendingApply = null },
            containerColor = BgSurface,
            title = { Text("Terapkan kode ke file?", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Isi file tujuan akan diganti (atau dibuat jika belum ada).",
                        color = TextSecondary,
                        fontSize = 12.sp,
                    )
                    OutlinedTextField(
                        value = targetPath,
                        onValueChange = { targetPath = it },
                        label = { Text("Path relatif") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    )
                    Text(
                        "${code.lines().size} baris · ${code.length} karakter",
                        color = TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val clean = targetPath.trim()
                        pendingApply = null
                        if (clean.isNotBlank()) {
                            onApplyCode(clean, code)
                            ai.recordTool("✓ Kode diterapkan ke $clean (${code.lines().size} baris)")
                        }
                    },
                    enabled = targetPath.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                ) { Text("Terapkan") }
            },
            dismissButton = {
                TextButton(onClick = { pendingApply = null }) { Text("Batal") }
            },
        )
    }
}

@Composable
private fun CliMessageItem(
    message: AiMessage,
    hasProject: Boolean,
    activePath: String?,
    onCopy: (String) -> Unit,
    onApply: (String, String) -> Unit,
    onRun: (String) -> Unit,
) {
    when (message.role) {
        AiRole.USER -> {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(BgElevated, RoundedCornerShape(10.dp))
                    .border(1.dp, BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("narutama>", color = AccentMint, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                SelectionContainer {
                    Text(message.content, color = TextPrimary, fontSize = 12.sp, lineHeight = 18.sp)
                }
            }
        }
        AiRole.SYSTEM -> {
            SelectionContainer {
                Text(
                    message.content,
                    color = TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
            }
        }
        AiRole.TOOL -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(AccentMintDim.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    .border(1.dp, BorderStrong, RoundedCornerShape(8.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                message.segments.forEach { seg ->
                    SegmentView(seg, hasProject, activePath, onCopy, onApply, onRun, textColor = AccentMintBright)
                }
            }
        }
        AiRole.ERROR -> {
            SelectionContainer {
                Text(
                    message.content,
                    color = AccentCoral,
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AccentCoralDim, RoundedCornerShape(8.dp))
                        .border(1.dp, AccentCoralBorder, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                )
            }
        }
        AiRole.ASSISTANT -> {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                message.meta?.let {
                    Text(
                        "* $it",
                        color = AccentViolet,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                message.segments.forEach { seg ->
                    SegmentView(seg, hasProject, activePath, onCopy, onApply, onRun, textColor = TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun SegmentView(
    segment: CliSegment,
    hasProject: Boolean,
    activePath: String?,
    onCopy: (String) -> Unit,
    onApply: (String, String) -> Unit,
    onRun: (String) -> Unit,
    textColor: androidx.compose.ui.graphics.Color,
) {
    when (segment) {
        is CliSegment.Prose -> SelectionContainer {
            Text(segment.text, color = textColor, fontSize = 12.sp, lineHeight = 18.sp)
        }
        is CliSegment.Code -> {
            val shape = RoundedCornerShape(9.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(BgEditor, shape)
                    .border(1.dp, BorderStrong, shape),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(BgSurface, RoundedCornerShape(topStart = 9.dp, topEnd = 9.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = segment.filePath ?: segment.language,
                        color = AccentCyan,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (segment.isShell && hasProject) {
                        StatusPill(
                            label = "Jalankan >",
                            fg = AccentCyan,
                            bg = AccentCyanDim,
                            border = AccentCyanBorder,
                            onClick = { onRun(segment.code) },
                        )
                    } else if (hasProject && (segment.filePath != null || activePath != null)) {
                        StatusPill(
                            label = "Terapkan",
                            fg = AccentMint,
                            bg = AccentMintDim,
                            border = BorderStrong,
                            onClick = { onApply(segment.filePath ?: activePath.orEmpty(), segment.code) },
                        )
                    }
                    StatusPill(
                        label = "Salin",
                        fg = TextSecondary,
                        bg = BgElevated,
                        border = BorderSubtle,
                        onClick = { onCopy(segment.code) },
                    )
                }
                HorizontalDivider(color = BorderSubtle)
                SelectionContainer {
                    Text(
                        text = segment.code,
                        color = TextPrimary,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AiConfigDialog(
    ai: AiCliModel,
    current: AiConfig,
    onDismiss: () -> Unit,
    onSave: (AiProvider, String, String, String, Boolean) -> Unit,
) {
    var provider by remember { mutableStateOf(current.provider) }
    var model by remember { mutableStateOf(current.model) }
    var baseUrl by remember { mutableStateOf(current.baseUrl) }
    var apiKey by remember { mutableStateOf(current.apiKey) }
    var attach by remember { mutableStateOf(current.attachActiveFile) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BgSurface,
        title = { Text("Pengaturan AI CLI", color = TextPrimary, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SectionLabel("Provider")
                AiProvider.entries.forEach { option ->
                    val selected = provider == option
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) AccentMintDim else BgElevated)
                            .border(1.dp, if (selected) AccentMint else BorderSubtle, RoundedCornerShape(9.dp))
                            .clickable {
                                provider = option
                                model = option.defaultModel
                                baseUrl = option.defaultBaseUrl
                                apiKey = ai.apiKeyFor(option)
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(option.title, color = if (selected) AccentMintBright else TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            Text(option.defaultModel, color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                        if (selected) Text("✓", color = AccentMint, fontWeight = FontWeight.Bold)
                    }
                }
                if (provider != AiProvider.LOCAL) {
                    SectionLabel("Model")
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        provider.presets.forEach { preset ->
                            FilterChip(
                                selected = model == preset,
                                onClick = { model = preset },
                                label = { Text(preset, fontSize = 11.sp, fontFamily = FontFamily.Monospace) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text("Nama model") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    )
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("API Key (tersimpan privat lokal)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    Text(
                        "API key hanya disimpan di penyimpanan privat perangkat dan tidak pernah diekspor dalam ZIP proyek.",
                        color = TextMuted,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Lampirkan file aktif otomatis", color = TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Switch(checked = attach, onCheckedChange = { attach = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(provider, model, baseUrl, apiKey, attach) },
                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
            ) { Text("Simpan") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Batal") }
        },
    )
}
