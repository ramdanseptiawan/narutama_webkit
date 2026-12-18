package id.narutama.webkit

import android.app.Application
import android.net.ConnectivityManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import id.narutama.webkit.terminal.VtAnsiTerminalBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal data class TerminalSessionUi(
    val key: String,
    val projectId: String,
    val projectName: String,
    val agent: CliAgent,
    val active: Boolean = false,
    val starting: Boolean = false,
    val lines: List<AnnotatedString> = emptyList(),
    val cols: Int = 100,
    val rows: Int = 32,
    val revision: Long = 0L,
)

internal data class TerminalState(
    val activeKey: String? = null,
    val sessions: Map<String, TerminalSessionUi> = emptyMap(),
) {
    val activeSession: TerminalSessionUi? get() = activeKey?.let(sessions::get)
    val active: Boolean get() = activeSession?.active == true
    val starting: Boolean get() = activeSession?.starting == true
    val projectId: String? get() = activeSession?.projectId
    val projectName: String? get() = activeSession?.projectName
}

internal class ProjectTerminal(private val app: Application) : AndroidViewModel(app) {
    private val runtime = WorkspaceRuntime(app)
    val agentRuntime = AgentCliRuntime(app)
    private val mutableAgents = MutableStateFlow(agentRuntime.listAgents())
    val agents: StateFlow<List<CliAgentInfo>> = mutableAgents.asStateFlow()
    val packInstaller = CompanionPackInstaller(app) { refreshAgents() }
    private val store = ProjectStore(app)
    private val mutable = MutableStateFlow(TerminalState())
    val state = mutable.asStateFlow()

    private class LiveSession(
        val buffer: VtAnsiTerminalBuffer = VtAnsiTerminalBuffer(100, 32),
        @Volatile var process: Process? = null,
        @Volatile var cancelled: Boolean = false,
        var cols: Int = 100,
        var rows: Int = 32,
    )

    private val live = ConcurrentHashMap<String, LiveSession>()
    private val revisionCounter = AtomicLong(0L)

    fun sessionKey(projectId: String, agent: CliAgent): String = "$projectId:${agent.id}"

    fun listAgents(): List<CliAgentInfo> = agentRuntime.listAgents()

    fun refreshAgents() {
        val updated = agentRuntime.listAgents()
        mutableAgents.value = updated
        updated.filter { it.installed }.forEach { packInstaller.clearTask(it.agent) }
    }

    fun hasAnyBundledAgent(): Boolean = agentRuntime.hasAnyBundledAgent()

    fun ensureStarted(project: WebProject, agent: CliAgent = CliAgent.SHELL) {
        val key = sessionKey(project.id, agent)
        val existing = state.value.sessions[key]
        if (existing != null && (existing.active || existing.starting)) {
            selectSession(key)
            return
        }
        start(project, agent)
    }

    fun launchAgent(project: WebProject, agent: CliAgent) {
        ensureStarted(project, agent)
    }

    fun selectSession(key: String) {
        if (state.value.sessions.containsKey(key)) {
            mutable.update { it.copy(activeKey = key) }
        }
    }

    fun start(project: WebProject, agent: CliAgent = CliAgent.SHELL) {
        val key = sessionKey(project.id, agent)
        val existing = state.value.sessions[key]
        if (existing != null && (existing.active || existing.starting)) {
            selectSession(key)
            return
        }

        val handle = LiveSession()
        live[key] = handle
        val banner = if (agent == CliAgent.SHELL) {
            "\u001B[32mNarutama PRoot Shell\u001B[0m · ${project.name}\r\nMenyiapkan PTY /workspace…\r\n"
        } else {
            "\u001B[36m${agent.displayName}\u001B[0m (${agent.cliBinary}) · ${project.name}\r\nMenyiapkan Native ARM64 PTY…\r\n"
        }
        synchronized(handle.buffer) {
            handle.buffer.feedBytes(banner.encodeToByteArray())
        }
        val initialLines = synchronized(handle.buffer) { handle.buffer.snapshotAnnotatedLines() }
        mutable.update { cur ->
            val ui = TerminalSessionUi(
                key = key,
                projectId = project.id,
                projectName = project.name,
                agent = agent,
                active = true,
                starting = true,
                lines = initialLines,
                cols = handle.cols,
                rows = handle.rows,
                revision = revisionCounter.incrementAndGet(),
            )
            cur.copy(activeKey = key, sessions = cur.sessions + (key to ui))
        }

        viewModelScope.launch(Dispatchers.IO) {
            var temporary: File? = null
            try {
                val command = if (agent == CliAgent.SHELL) {
                    val root = runtime.prepare()
                    val session = Files.createTempDirectory(app.cacheDir.toPath(), "pty-").toFile()
                    temporary = session
                    val connectivity = app.getSystemService(ConnectivityManager::class.java)
                    val dns = connectivity?.activeNetwork?.let { connectivity.getLinkProperties(it)?.dnsServers }.orEmpty()
                    val binds = if (dns.isNotEmpty()) {
                        val resolv = File(session, "resolv.conf").apply {
                            writeText(dns.joinToString("\n", postfix = "\n") { "nameserver ${it.hostAddress?.substringBefore('%')}" })
                        }
                        listOf("-b", "${resolv.path}:/etc/resolv.conf")
                    } else emptyList()

                    runtime.guest(root, store.source(project), session, binds, "/bin/sh", "-i").apply {
                        environment()["PATH"] = "/opt/go/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
                        environment()["TERM"] = "xterm-256color"
                        environment()["COLORTERM"] = "truecolor"
                        environment()["PS1"] = "narutama $ "
                    }
                } else {
                    val fallbackCa = findProotCaCerts()
                    agentRuntime.command(agent, store.source(project), fallbackCa)
                }

                command.command(
                    listOf(
                        File(app.applicationInfo.nativeLibraryDir, "libnarutama_probe.so").path,
                        android.os.Process.myPid().toString(), "terminal",
                    ) + command.command(),
                )
                if (handle.cancelled) return@launch
                val pty = command.start()
                handle.process = pty
                updateSession(key) { it.copy(starting = false) }
                sendResize(handle, handle.rows, handle.cols)
                if (handle.cancelled) {
                    runCatching { pty.outputStream.close() }
                }

                val buf = ByteArray(4096)
                pty.inputStream.use { stream ->
                    while (true) {
                        val read = stream.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        val chunk = buf.copyOf(read)
                        val (replies, snapshot) = synchronized(handle.buffer) {
                            val r = handle.buffer.feedBytes(chunk)
                            r to handle.buffer.snapshotAnnotatedLines()
                        }
                        if (replies.isNotEmpty()) {
                            writeData(handle, replies)
                        }
                        updateSession(key) {
                            it.copy(lines = snapshot, revision = revisionCounter.incrementAndGet())
                        }
                    }
                }
                val code = pty.waitFor()
                if (!handle.cancelled) {
                    appendNotice(key, handle, "\r\n\u001B[90m[${agent.cliBinary} selesai · kode $code]\u001B[0m\r\n")
                }
            } catch (failure: Exception) {
                appendNotice(key, handle, "\r\n\u001B[31m[error] ${failure.message.orEmpty()}\u001B[0m\r\n")
            } finally {
                handle.process?.let { if (it.isAlive) it.destroy() }
                handle.process = null
                temporary?.let { runCatching { removeTree(it) } }
                updateSession(key) { it.copy(active = false, starting = false) }
            }
        }
    }

    private fun findProotCaCerts(): File? {
        val base = File(app.noBackupFilesDir, "workspace-runtime")
        if (!base.isDirectory) return null
        return base.listFiles().orEmpty()
            .asSequence()
            .filter { it.isDirectory && File(it, "verified").isFile }
            .map { File(it, "root/etc/ssl/certs/ca-certificates.crt") }
            .firstOrNull(File::isFile)
    }

    private fun appendNotice(key: String, handle: LiveSession, text: String) {
        val snapshot = synchronized(handle.buffer) {
            handle.buffer.feedBytes(text.encodeToByteArray())
            handle.buffer.snapshotAnnotatedLines()
        }
        updateSession(key) { it.copy(lines = snapshot, revision = revisionCounter.incrementAndGet()) }
    }

    private fun updateSession(key: String, transform: (TerminalSessionUi) -> TerminalSessionUi) {
        mutable.update { cur ->
            val target = cur.sessions[key] ?: return@update cur
            cur.copy(sessions = cur.sessions + (key to transform(target)))
        }
    }

    fun restart(project: WebProject, agent: CliAgent = state.value.activeSession?.agent ?: CliAgent.SHELL) {
        val key = sessionKey(project.id, agent)
        stopSession(key)
        updateSession(key) { it.copy(active = false, starting = false) }
        start(project, agent)
    }

    fun closeSession(key: String) {
        stopSession(key)
        live.remove(key)
        mutable.update { cur ->
            val remaining = cur.sessions - key
            val nextActive = if (cur.activeKey == key) remaining.keys.lastOrNull() else cur.activeKey
            cur.copy(activeKey = nextActive, sessions = remaining)
        }
    }

    fun clear() {
        val key = state.value.activeKey ?: return
        val handle = live[key] ?: return
        val snapshot = synchronized(handle.buffer) {
            handle.buffer.feedBytes("\u001B[2J\u001B[H".encodeToByteArray())
            handle.buffer.snapshotAnnotatedLines()
        }
        updateSession(key) { it.copy(lines = snapshot, revision = revisionCounter.incrementAndGet()) }
    }

    fun command(command: String) {
        val clean = command.trimEnd('\r', '\n')
        sendBytes((clean + "\r").encodeToByteArray())
    }

    fun sendBytes(data: ByteArray) {
        val key = state.value.activeKey ?: return
        val handle = live[key] ?: return
        if (data.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            writeData(handle, data)
        }
    }

    fun interrupt() = sendBytes(byteArrayOf(3))
    fun eof() = sendBytes(byteArrayOf(4))

    fun resize(rows: Int, columns: Int) {
        val safeRows = rows.coerceIn(8, 150)
        val safeCols = columns.coerceIn(20, 300)
        val key = state.value.activeKey ?: return
        val handle = live[key] ?: return
        if (handle.rows == safeRows && handle.cols == safeCols) return
        handle.rows = safeRows
        handle.cols = safeCols
        synchronized(handle.buffer) {
            handle.buffer.resize(safeCols, safeRows)
        }
        updateSession(key) { it.copy(rows = safeRows, cols = safeCols) }
        viewModelScope.launch(Dispatchers.IO) {
            sendResize(handle, safeRows, safeCols)
        }
    }

    private fun writeData(handle: LiveSession, data: ByteArray) {
        val target = handle.process ?: return
        synchronized(target) {
            runCatching {
                val out = DataOutputStream(target.outputStream)
                var offset = 0
                while (offset < data.size) {
                    val len = minOf(4096, data.size - offset)
                    out.writeByte('D'.code)
                    out.writeShort(len)
                    out.write(data, offset, len)
                    offset += len
                }
                out.flush()
            }
        }
    }

    private fun sendResize(handle: LiveSession, rows: Int, cols: Int) {
        val target = handle.process ?: return
        synchronized(target) {
            runCatching {
                DataOutputStream(target.outputStream).apply {
                    writeByte('R'.code)
                    writeShort(rows)
                    writeShort(cols)
                    flush()
                }
            }
        }
    }

    private fun stopSession(key: String) {
        val handle = live[key] ?: return
        handle.cancelled = true
        runCatching { handle.process?.outputStream?.close() }
    }

    fun stop() {
        live.keys.toList().forEach(::stopSession)
    }

    override fun onCleared() {
        packInstaller.dispose()
        stop()
    }
}
