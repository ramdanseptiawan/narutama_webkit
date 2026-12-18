package id.narutama.webkit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.narutama.webkit.terminal.NarutamaTerminalView

@Composable
internal fun TerminalPanel(
    model: ProjectTerminal,
    project: WebProject?,
    showHeader: Boolean = true,
    onOpenFileReference: ((rawPath: String, line: Int, column: Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val state by model.state.collectAsState()
    val projectSessions = remember(state.sessions, project?.id) {
        if (project == null) emptyList()
        else state.sessions.values.filter { it.projectId == project.id }
    }
    val active = state.activeSession?.takeIf { it.projectId == project?.id }
        ?: projectSessions.lastOrNull()

    LaunchedEffect(project?.id) {
        if (project != null) {
            val existing = state.sessions.values.firstOrNull { it.projectId == project.id }
            if (existing != null) {
                model.selectSession(existing.key)
            } else {
                model.ensureStarted(project, CliAgent.SHELL)
            }
        }
    }

    Column(modifier.fillMaxSize().background(BgEditor)) {
        if (showHeader) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(BgSurface)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (projectSessions.isNotEmpty()) {
                    Row(
                        Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        projectSessions.forEach { session ->
                            val selected = session.key == active?.key
                            val shape = RoundedCornerShape(6.dp)
                            val dotColor = when {
                                session.starting -> AccentAmber
                                session.active -> if (session.agent.isNativeAgent) AccentCyan else AccentMint
                                else -> TextMuted
                            }
                            Row(
                                Modifier
                                    .clip(shape)
                                    .background(if (selected) BgElevated else Color.Transparent, shape)
                                    .border(1.dp, if (selected) BorderStrong else BorderSubtle, shape)
                                    .clickable { model.selectSession(session.key) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(dotColor),
                                )
                                Text(
                                    text = session.agent.cliBinary,
                                    color = if (selected) TextPrimary else TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    fontFamily = FontFamily.Monospace,
                                )
                                if (projectSessions.size > 1) {
                                    Text(
                                        text = "×",
                                        color = TextMuted,
                                        fontSize = 11.sp,
                                        modifier = Modifier
                                            .clickable { model.closeSession(session.key) }
                                            .padding(start = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    StatusPill(
                        label = when {
                            project == null -> "Tidak ada proyek"
                            active?.starting == true -> "Memulai PTY…"
                            active?.active == true -> "${active.agent.cliBinary} PTY"
                            else -> "Berhenti"
                        },
                        fg = if (active?.active == true) AccentMint else TextMuted,
                        bg = if (active?.active == true) AccentMintDim else BgElevated,
                        border = if (active?.active == true) BorderStrong else BorderSubtle,
                        dot = if (active?.active == true) AccentMint else null,
                    )
                    Spacer(Modifier.weight(1f))
                }

                if (project != null) {
                    TermAction("Clear") { model.clear() }
                    TermAction(if (active?.active == true) "Restart" else "Mulai") {
                        model.restart(project, active?.agent ?: CliAgent.SHELL)
                    }
                }
            }
            HorizontalDivider(color = BorderSubtle)
        }

        if (project == null) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Anda perlu buka project terlebih dahulu untuk membuka shell PRoot atau AI CLI PTY.",
                    color = TextMuted,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                )
            }
            return
        }

        val session = active
        if (session == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Menyiapkan sesi terminal…", color = TextMuted, fontSize = 12.sp)
            }
            return
        }

        key(session.key) {
            NarutamaTerminalView(
                lines = session.lines,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                fontSizeSp = 12,
                showAccessoryBar = true,
                onSendBytes = model::sendBytes,
                onResizeGrid = { cols, rows -> model.resize(rows, cols) },
                onOpenFileReference = onOpenFileReference,
            )
        }
    }
}

@Composable
private fun TermAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text = label,
        color = if (enabled) TextSecondary else TextMuted,
        fontSize = 10.sp,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 3.dp),
    )
}
