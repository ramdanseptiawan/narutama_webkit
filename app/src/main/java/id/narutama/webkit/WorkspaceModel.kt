package id.narutama.webkit

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

internal enum class RunState { STOPPED, STARTING, RUNNING, STOPPING, FAILED }

internal data class WorkspaceState(
    val projects: List<WebProject> = emptyList(),
    val project: WebProject? = null,
    val files: List<String> = emptyList(),
    val openTabs: List<String> = emptyList(),
    val open: ProjectFile? = null,
    val draft: String = "",
    val busy: Boolean = false,
    val run: RunState = RunState.STOPPED,
    val url: String? = null,
    val phase: String = "",
    val notice: String? = null,
    val logs: List<String> = emptyList(),
    val changes: String? = null,
) {
    val dirty get() = open?.content?.let { it != draft } == true
    val active get() = run in setOf(RunState.STARTING, RunState.RUNNING, RunState.STOPPING)
}

internal class WorkspaceModel(application: Application) : AndroidViewModel(application) {
    private val store = ProjectStore(application)
    private val runtime = WorkspaceRuntime(application)
    private val backups = DatabaseArchive(application, runtime)
    private val git = ProjectGit(application, runtime)
    private val mutable = MutableStateFlow(WorkspaceState(projects = store.list()))
    val state = mutable.asStateFlow()
    @Volatile private var live: WebRun? = null

    fun create(name: String, stack: ProjectStack, archive: Uri? = null) {
        if (state.value.busy || state.value.active) return
        ioAction("Menyiapkan template dan runtime…") {
            val root = runtime.prepare()
            val project = if (archive == null) store.create(name, stack, root) else {
                val input = getApplication<Application>().contentResolver.openInputStream(archive)
                    ?: throw java.io.IOException("ZIP tidak dapat dibaca.")
                input.use { store.create(name, stack, root, it) }
            }
            load(project)
        }
    }

    fun select(project: WebProject?) {
        if (state.value.busy || state.value.active || state.value.dirty) return
        if (project == null) {
            mutable.value = WorkspaceState(projects = store.list())
        } else ioAction { load(project) }
    }

    private fun load(project: WebProject) {
        val files = store.files(project)
        val path = when (project.stack) {
            ProjectStack.REACT, ProjectStack.REACT_GO, ProjectStack.FRONTEND -> "frontend/src/main.jsx"
            ProjectStack.LARAVEL -> "resources/views/notes.blade.php"
            ProjectStack.BACKEND -> "backend/server.js"
            ProjectStack.GO -> "main.go"
        }
        val initial = (files.find { it == path } ?: files.firstOrNull())?.let { store.open(project, it) }
        mutable.value = WorkspaceState(
            projects = store.list(), project = project, files = files,
            openTabs = listOfNotNull(initial?.path),
            open = initial, draft = initial?.content.orEmpty(),
        )
    }

    fun open(path: String) {
        val snapshot = state.value
        if (snapshot.busy || snapshot.dirty) return
        val project = snapshot.project ?: return
        ioAction {
            val file = store.open(project, path)
            mutable.update {
                val tabs = if (path in it.openTabs) it.openTabs else (it.openTabs + path).takeLast(8)
                it.copy(open = file, draft = file.content, openTabs = tabs)
            }
        }
    }

    fun closeTab(path: String) {
        val snapshot = state.value
        if (snapshot.busy) return
        if (snapshot.open?.path == path && snapshot.dirty) {
            notify("Simpan atau batalkan perubahan sebelum menutup tab.")
            return
        }
        val remaining = snapshot.openTabs.filterNot { it == path }
        if (snapshot.open?.path != path) {
            mutable.update { it.copy(openTabs = remaining) }
            return
        }
        val next = remaining.lastOrNull()
        val project = snapshot.project
        if (next == null || project == null) {
            mutable.update { it.copy(openTabs = remaining, open = null, draft = "") }
        } else {
            ioAction {
                val file = store.open(project, next)
                mutable.update { it.copy(openTabs = remaining, open = file, draft = file.content) }
            }
        }
    }

    fun createFile(path: String, initialContent: String = "") {
        val snapshot = state.value
        val project = snapshot.project ?: return
        if (snapshot.busy || snapshot.dirty) return
        ioAction {
            val file = store.writeOrCreate(project, path, initialContent)
            val files = store.files(project)
            mutable.update {
                val tabs = if (file.path in it.openTabs) it.openTabs else (it.openTabs + file.path).takeLast(8)
                it.copy(files = files, open = file, draft = file.content, openTabs = tabs, notice = "File ${file.path} dibuat.")
            }
        }
    }

    fun applyFile(path: String, content: String) {
        val snapshot = state.value
        val project = snapshot.project ?: return
        if (snapshot.busy) return
        ioAction {
            val file = store.writeOrCreate(project, path, content)
            val files = store.files(project)
            mutable.update {
                val tabs = if (file.path in it.openTabs) it.openTabs else (it.openTabs + file.path).takeLast(8)
                it.copy(files = files, open = file, draft = file.content, openTabs = tabs, notice = "Perubahan diterapkan ke ${file.path}.")
            }
        }
    }

    fun deleteFile(path: String) {
        val snapshot = state.value
        val project = snapshot.project ?: return
        if (snapshot.busy) return
        if (snapshot.open?.path == path && snapshot.dirty) {
            notify("Batalkan perubahan sebelum menghapus file.")
            return
        }
        ioAction {
            store.deleteFile(project, path)
            val files = store.files(project)
            val remaining = state.value.openTabs.filterNot { it == path }
            val next = if (state.value.open?.path == path) remaining.lastOrNull()?.let { runCatching { store.open(project, it) }.getOrNull() } else state.value.open
            mutable.update {
                it.copy(
                    files = files,
                    openTabs = remaining,
                    open = next,
                    draft = next?.content.orEmpty(),
                    notice = "File $path dihapus.",
                )
            }
        }
    }

    fun renameFile(oldPath: String, newPath: String) {
        val snapshot = state.value
        val project = snapshot.project ?: return
        if (snapshot.busy || snapshot.dirty) return
        ioAction {
            val renamed = store.renameFile(project, oldPath, newPath)
            val files = store.files(project)
            val tabs = state.value.openTabs.map { if (it == oldPath) renamed else it }
            val nextOpen = if (state.value.open?.path == oldPath) store.open(project, renamed) else state.value.open
            mutable.update {
                it.copy(
                    files = files,
                    openTabs = tabs,
                    open = nextOpen,
                    draft = nextOpen?.content ?: it.draft,
                    notice = "File diganti nama menjadi $renamed.",
                )
            }
        }
    }

    fun renameProject(project: WebProject, newName: String) {
        if (state.value.busy) return
        ioAction {
            val updated = store.renameProject(project, newName)
            mutable.update {
                it.copy(
                    projects = store.list(),
                    project = if (it.project?.id == project.id) updated else it.project,
                    notice = "Proyek diganti nama menjadi ${updated.name}.",
                )
            }
        }
    }

    fun reloadFromDisk() {
        val snapshot = state.value
        val project = snapshot.project ?: return
        if (snapshot.busy || snapshot.dirty) return
        ioAction {
            val files = store.files(project)
            val tabs = state.value.openTabs.filter { it in files }
            val currentPath = state.value.open?.path
            val reopened = currentPath?.takeIf { it in files }?.let { runCatching { store.open(project, it) }.getOrNull() }
                ?: tabs.lastOrNull()?.let { runCatching { store.open(project, it) }.getOrNull() }
            mutable.update {
                it.copy(files = files, openTabs = tabs, open = reopened, draft = reopened?.content.orEmpty())
            }
        }
    }

    fun deleteProject(project: WebProject) {
        val snapshot = state.value
        if (snapshot.busy || (snapshot.project?.id == project.id && snapshot.active)) return
        ioAction("Menghapus proyek…") {
            store.deleteProject(project)
            val list = store.list()
            mutable.update {
                if (it.project?.id == project.id) WorkspaceState(projects = list, notice = "Proyek ${project.name} dihapus.")
                else it.copy(projects = list, notice = "Proyek ${project.name} dihapus.")
            }
        }
    }

    fun refreshFiles() {
        val project = state.value.project ?: return
        if (state.value.busy) return
        ioAction { mutable.update { it.copy(files = store.files(project)) } }
    }

    fun clearLogs() = mutable.update { it.copy(logs = emptyList()) }

    fun liveDatabaseEnv(): Map<String, String>? {
        val session = live ?: return null
        return if (state.value.run == RunState.RUNNING) session.database else null
    }

    fun readFileForAi(path: String): Result<String> {
        val project = state.value.project ?: return Result.failure(IllegalStateException("Tidak ada proyek aktif."))
        return runCatching { store.open(project, path).content }
    }

    fun edit(value: String) = mutable.update { it.copy(draft = value) }

    fun discard() = mutable.update { current ->
        current.copy(draft = current.open?.content.orEmpty(), notice = null)
    }

    fun save() {
        val snapshot = state.value
        val project = snapshot.project ?: return
        val file = snapshot.open ?: return
        if (snapshot.busy || !snapshot.dirty) return
        ioAction {
            store.save(project, file.path, snapshot.draft)
            mutable.update { it.copy(open = file.copy(content = snapshot.draft), notice = "File tersimpan.") }
        }
    }

    fun cloneProject(url: String, name: String, stack: ProjectStack, token: String = "") {
        if (state.value.busy || state.value.active) return
        ioAction("Meng-clone source tanpa menjalankan skrip proyek…") { load(git.clone(url, name, stack, token)) }
    }

    fun database(uri: Uri, restore: Boolean) {
        val snapshot = state.value
        val project = snapshot.project ?: return
        val session = live ?: return
        if (snapshot.run != RunState.RUNNING || snapshot.busy) return
        if (!project.stack.hasDatabase) return
        ioAction(if (restore) "Memulihkan ke database baru…" else "Membuat backup logis…") {
            if (restore) {
                backups.restore(uri, project, store.source(project), session)
                notify("Database baru terverifikasi. Stop dan Run untuk beralih. Database lama disimpan.")
            } else {
                backups.backup(uri, project, store.source(project), session)
                notify("Backup PostgreSQL tersimpan.")
            }
        }
    }

    fun exportProject(uri: Uri) {
        val project = state.value.project ?: return
        if (state.value.busy) return
        ioAction("Mengekspor source…") {
            val output = getApplication<Application>().contentResolver.openOutputStream(uri)
                ?: throw java.io.IOException("Tujuan arsip tidak dapat ditulis.")
            output.use { ProjectArchive.export(store.source(project), it) }
            notify("ZIP source tersimpan.")
        }
    }

    fun run() {
        val snapshot = state.value
        val project = snapshot.project ?: return
        if (snapshot.busy || snapshot.active || snapshot.dirty || live != null) return
        mutable.update { it.copy(run = RunState.STARTING, phase = "Menyiapkan runtime", logs = emptyList(), notice = null) }
        viewModelScope.launch(Dispatchers.IO) {
            var session: WebRun? = null
            try {
                session = runtime.start(project, store.source(project), runtime.prepare())
                live = session
                val startedSession = session
                launch {
                    delay(if (project.stack.usesGo) 150_000 else 60_000)
                    if (live === startedSession && state.value.run == RunState.STARTING) {
                        mutable.update { it.copy(notice = "Run melewati batas waktu.") }
                        startedSession.stop()
                    }
                }
                val reader = session.process.inputStream.bufferedReader()
                reader.useLines { lines -> lines.forEach { line ->
                    when {
                        line == "ready=${session.token}" && state.value.run == RunState.STARTING -> {
                            mutable.update { it.copy(run = RunState.RUNNING, url = session.url, phase = "Siap") }
                            watchHealth(session)
                        }
                        line.startsWith("phase=") -> {
                            val phase = when (line.substringAfter('=')) {
                                "database" -> "Menyiapkan PostgreSQL"
                                "migration" -> "Menjalankan migrasi"
                                "application" -> "Menjalankan aplikasi"
                                "gateway" -> "Memeriksa Nginx"
                                else -> "Menyiapkan layanan"
                            }
                            mutable.update { it.copy(phase = phase) }
                        }
                        else -> mutable.update { it.copy(logs = (it.logs + session.redact(line)).takeLast(120)) }
                    }
                } }
                val exit = session.process.waitFor()
                mutable.update {
                    if (it.run == RunState.STOPPING) it.copy(run = RunState.STOPPED, url = null, phase = "")
                    else it.copy(run = RunState.FAILED, url = null, notice = it.notice ?: "Proses berhenti (kode $exit). Lihat log layanan.")
                }
            } catch (failure: Exception) {
                mutable.update { it.copy(run = RunState.FAILED, url = null, notice = failure.message ?: "Run gagal.") }
            } finally {
                session?.let {
                    it.stop()
                    runCatching { removeTree(it.temporary) }
                }
                live = null
            }
        }
    }

    private fun watchHealth(session: WebRun) {
        viewModelScope.launch(Dispatchers.IO) {
            var failures = 0
            while (live === session && state.value.run == RunState.RUNNING) {
                delay(2000)
                val healthy = runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress("127.0.0.1", session.port), 1200)
                        socket.soTimeout = 3000
                        socket.getOutputStream().write(
                            "GET / HTTP/1.1\r\nHost: 127.0.0.1:${session.port}\r\nConnection: close\r\n\r\n".encodeToByteArray(),
                        )
                        socket.getInputStream().bufferedReader().readLine()?.split(' ')?.getOrNull(1)
                            ?.toIntOrNull()?.let { it in 200..399 } == true
                    }
                }.getOrDefault(false)
                failures = if (healthy) 0 else failures + 1
                if (failures >= 3 && live === session && state.value.run == RunState.RUNNING) {
                    mutable.update { it.copy(notice = "Gateway lokal kehilangan kesiapan.") }
                    session.stop()
                    break
                }
            }
        }
    }

    fun stop() {
        if (state.value.busy) return
        val session = live ?: return
        if (state.value.run == RunState.STOPPING) return
        mutable.update { it.copy(run = RunState.STOPPING, url = null) }
        viewModelScope.launch(Dispatchers.IO) { session.stop() }
    }

    suspend fun apiSpec(project: WebProject): String? = withContext(Dispatchers.IO) {
        runCatching { store.open(project, "openapi.json").content }.getOrNull()
    }

    fun notify(message: String) = mutable.update { it.copy(notice = message) }

    private fun ioAction(message: String? = null, action: () -> Unit) {
        mutable.update { it.copy(busy = true, notice = message) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
            } catch (failure: Exception) {
                notify(failure.message ?: "Operasi gagal.")
            } finally {
                mutable.update { it.copy(busy = false) }
            }
        }
    }

    override fun onCleared() {
        runCatching { live?.process?.outputStream?.close() }
    }
}
