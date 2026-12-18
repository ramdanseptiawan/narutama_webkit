package id.narutama.webkit

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    private val diagnostics by viewModels<DiagnosticsModel>()
    private val workspace by viewModels<WorkspaceModel>()
    private val hosting by viewModels<HostingModel>()
    private val terminal by viewModels<ProjectTerminal>()
    private val ai by viewModels<AiCliModel>()
    private val git by viewModels<GitModel>()
    private val database by viewModels<DatabaseModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val diagState by diagnostics.state.collectAsState()
            val projectState by workspace.state.collectAsState()
            val config = LocalConfiguration.current
            val isDex = remember(config) { isDexConfiguration(config) }

            var section by rememberSaveable { mutableStateOf(AppSection.WORKSPACE) }
            var showExplorer by rememberSaveable { mutableStateOf(true) }
            var showBottomDock by rememberSaveable { mutableStateOf(true) }
            var showRightAi by rememberSaveable { mutableStateOf(true) }

            var apiFile by rememberSaveable { mutableStateOf<String?>(null) }
            val apiExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
                apiFile?.let { content -> if (uri != null) diagnostics.export(uri, content) }
                apiFile = null
            }
            var pendingExport by rememberSaveable { mutableStateOf<String?>(null) }
            val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
                val content = pendingExport
                pendingExport = null
                if (uri != null && content != null) diagnostics.export(uri, content)
            }

            val bridge = remember(workspace, terminal) {
                object : AiCliBridge {
                    override fun readFile(path: String): Result<String> = workspace.readFileForAi(path)
                    override fun runShellCommand(command: String) {
                        val project = workspace.state.value.project ?: return
                        terminal.ensureStarted(project)
                        terminal.command(command)
                    }
                }
            }

            val openExternal: (String) -> Unit = { url ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: ActivityNotFoundException) {
                    workspace.notify("Browser tidak tersedia. Salin URL preview.")
                }
            }

            NarutamaTheme {
                BoxWithConstraints(
                    Modifier
                        .fillMaxSize()
                        .background(BgCanvas)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.isCtrlPressed && !event.isAltPressed) {
                                when (event.key) {
                                    Key.S -> { workspace.save(); true }
                                    Key.B -> { showExplorer = !showExplorer; true }
                                    Key.J, Key.Grave -> { showBottomDock = !showBottomDock; true }
                                    Key.R -> {
                                        if (projectState.project != null) {
                                            if (projectState.active) { hosting.stop(); workspace.stop() }
                                            else if (!projectState.dirty && !projectState.busy) workspace.run()
                                        }
                                        true
                                    }
                                    Key.One -> { section = AppSection.WORKSPACE; true }
                                    Key.Two -> { section = AppSection.AI_CLI; true }
                                    Key.Three -> { section = AppSection.API; true }
                                    Key.Four -> { section = AppSection.DIAGNOSTICS; true }
                                    else -> false
                                }
                            } else false
                        },
                ) {
                    val windowMode = resolveWindowMode(maxWidth)
                    val content: @Composable (Modifier) -> Unit = { mod ->
                        Box(mod) {
                            when (section) {
                                AppSection.WORKSPACE -> WorkspaceScreen(
                                    state = projectState,
                                    model = workspace,
                                    hosting = hosting,
                                    terminal = terminal,
                                    ai = ai,
                                    git = git,
                                    database = database,
                                    bridge = bridge,
                                    windowMode = windowMode,
                                    isDex = isDex,
                                    showExplorer = showExplorer,
                                    onToggleExplorer = { showExplorer = !showExplorer },
                                    showBottomDock = showBottomDock,
                                    onToggleBottomDock = { showBottomDock = !showBottomDock },
                                    showRightAi = showRightAi,
                                    onToggleRightAi = { showRightAi = !showRightAi },
                                    onPreviewExternal = openExternal,
                                    onOpenAiSection = { section = AppSection.AI_CLI },
                                    onOpenApiSection = { section = AppSection.API },
                                )
                                AppSection.AI_CLI -> AiCliPanel(
                                    ai = ai,
                                    workspaceState = projectState,
                                    bridge = bridge,
                                    onApplyCode = { path, code -> workspace.applyFile(path, code) },
                                    onRunShell = { cmd ->
                                        projectState.project?.let {
                                            terminal.ensureStarted(it)
                                            terminal.command(cmd)
                                        }
                                    },
                                    onOpenProjectPicker = { section = AppSection.WORKSPACE },
                                    agents = terminal.agents.collectAsState().value,
                                    onLaunchAgent = { agent ->
                                        projectState.project?.let { terminal.launchAgent(it, agent) }
                                    },
                                    onOpenExternal = openExternal,
                                    embeddedTerminal = terminal,
                                    packInstaller = terminal.packInstaller,
                                    onRefreshAgents = terminal::refreshAgents,
                                )
                                AppSection.API -> ApiWorkbench(
                                    state = projectState,
                                    model = workspace,
                                    windowMode = windowMode,
                                    onOpenProjects = { section = AppSection.WORKSPACE },
                                    onExport = { doc ->
                                        apiFile = doc
                                        apiExporter.launch("openapi.json")
                                    },
                                )
                                AppSection.DIAGNOSTICS -> Dashboard(
                                    state = diagState,
                                    device = diagnostics.device,
                                    windowMode = windowMode,
                                    isDex = isDex,
                                    onRun = diagnostics::run,
                                    onExport = {
                                        diagState.report?.let { report ->
                                            pendingExport = report.toJson().toString(2)
                                            val profile = when {
                                                BuildConfig.G0_LARAVEL_LAB -> "fullstack-"
                                                BuildConfig.G0_REACT_LAB -> "react-"
                                                BuildConfig.G0_PROOT_LAB -> "proot-"
                                                else -> ""
                                            }
                                            exporter.launch("narutama-g0-${profile}${report.recordedAt.take(10)}.json")
                                        }
                                    },
                                    onOpenAiCli = { section = AppSection.AI_CLI },
                                )
                            }
                        }
                    }

                    if (windowMode.isRail) {
                        Row(Modifier.fillMaxSize()) {
                            ActivityRail(selected = section, onSelect = { section = it })
                            VerticalDivider(color = BorderSubtle)
                            content(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            content(Modifier.weight(1f).fillMaxWidth())
                            HorizontalDivider(color = BorderSubtle)
                            BottomNavBar(selected = section, onSelect = { section = it })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivityRail(selected: AppSection, onSelect: (AppSection) -> Unit) {
    Column(
        Modifier
            .width(58.dp)
            .fillMaxHeight()
            .background(BgSurface)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BrandMark(34.dp)
        Spacer(Modifier.height(10.dp))
        AppSection.entries.forEach { item ->
            val active = selected == item
            val shape = RoundedCornerShape(9.dp)
            Column(
                Modifier
                    .size(44.dp)
                    .clip(shape)
                    .background(if (active) AccentMintDim else Color.Transparent, shape)
                    .then(if (active) Modifier.border(1.dp, BorderStrong, shape) else Modifier)
                    .clickable { onSelect(item) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    item.glyph,
                    color = if (active) AccentMintBright else TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )
                Text(
                    item.shortLabel,
                    color = if (active) AccentMint else TextMuted,
                    fontSize = 8.sp,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Text("^S ^R", color = TextMuted, fontSize = 8.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun BottomNavBar(selected: AppSection, onSelect: (AppSection) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(60.dp)
            .background(BgSurface)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppSection.entries.forEach { item ->
            val active = selected == item
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable { onSelect(item) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val shape = RoundedCornerShape(999.dp)
                Box(
                    Modifier
                        .clip(shape)
                        .background(if (active) AccentMintDim else Color.Transparent, shape)
                        .then(if (active) Modifier.border(1.dp, BorderStrong, shape) else Modifier)
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Text(
                        item.glyph,
                        color = if (active) AccentMintBright else TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    item.label,
                    color = if (active) TextPrimary else TextMuted,
                    fontSize = 10.sp,
                    fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                )
            }
        }
    }
}
