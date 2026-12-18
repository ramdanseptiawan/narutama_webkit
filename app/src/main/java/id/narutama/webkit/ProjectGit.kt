package id.narutama.webkit

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.TimeUnit

internal enum class GitChangeType(val code: String) {
    MODIFIED("M"),
    ADDED("A"),
    DELETED("D"),
    UNTRACKED("?"),
    CONFLICTED("U"),
}

internal data class GitFileChange(
    val relativePath: String,
    val changeType: GitChangeType,
    val staged: Boolean,
)

internal data class GitStatus(
    val initialized: Boolean = false,
    val branch: String = "main",
    val aheadCount: Int = 0,
    val behindCount: Int = 0,
    val changes: List<GitFileChange> = emptyList(),
    val hasConflicts: Boolean = false,
    val isShallow: Boolean = false,
)

internal data class GitDiffHunk(
    val relativePath: String,
    val changeType: GitChangeType,
    val additions: Int,
    val deletions: Int,
    val unifiedPatch: String,
)

internal data class ParsedDiffHunk(
    val index: Int,
    val headerLine: String,
    val bodyLines: List<String>,
    val standalonePatch: String,
)

internal data class GitCommitSummary(
    val hash: String,
    val shortHash: String,
    val author: String,
    val dateIso: String,
    val subject: String,
)

internal data class GitCheckpoint(
    val refName: String,
    val commitHash: String,
    val label: String,
)

internal data class GitStashEntry(
    val index: Int,
    val ref: String,
    val message: String,
)

internal data class GitRemoteBranch(
    val remote: String,
    val name: String,
) {
    val displayName get() = "$remote/$name"
}

internal data class GitBranchesInfo(
    val current: String = "main",
    val branches: List<String> = emptyList(),
    val remoteUrl: String = "",
) {
    val hasRemotes get() = remoteUrl.isNotBlank()
}

internal data class GitSnapshot(
    val projectId: String,
    val status: GitStatus = GitStatus(),
    val diffs: List<GitDiffHunk> = emptyList(),
    val branches: GitBranchesInfo = GitBranchesInfo(),
    val commits: List<GitCommitSummary> = emptyList(),
    val stashes: List<GitStashEntry> = emptyList(),
    val checkpoints: List<GitCheckpoint> = emptyList(),
)

internal object UnifiedDiffHunkSplitter {
    fun split(unifiedDiff: String): List<ParsedDiffHunk> {
        val lines = unifiedDiff.lines()
        val firstHunkIdx = lines.indexOfFirst { it.startsWith("@@ ") }
        if (firstHunkIdx < 0) return emptyList()
        val fileHeader = lines.subList(0, firstHunkIdx).joinToString("\n")
        val hunks = mutableListOf<ParsedDiffHunk>()
        var currentHeader: String? = null
        var currentBody = mutableListOf<String>()

        fun flush() {
            val hdr = currentHeader ?: return
            val bodyCopy = currentBody.toList()
            val patch = buildString {
                append(fileHeader).append('\n')
                append(hdr)
                if (bodyCopy.isNotEmpty()) append('\n').append(bodyCopy.joinToString("\n"))
                append('\n')
            }
            hunks += ParsedDiffHunk(hunks.size, hdr, bodyCopy, patch)
        }

        for (i in firstHunkIdx until lines.size) {
            val line = lines[i]
            if (line.startsWith("@@ ")) {
                flush()
                currentHeader = line
                currentBody = mutableListOf()
            } else if (currentHeader != null) {
                currentBody += line
            }
        }
        flush()
        return hunks
    }
}

internal class ProjectGit(private val context: Context, private val runtime: WorkspaceRuntime) {
    private val store = ProjectStore(context)
    private val checkpointRef = Regex("refs/narutama/checkpoints/(\\d+-[a-z0-9-]+)")

    fun clone(url: String, name: String, stack: ProjectStack, token: String = ""): WebProject {
        check(BuildConfig.GIT_RUNTIME) { "Build ini belum memuat Git." }
        val remote = validateHttpsUrl(url)
        ProjectStore.validateName(name)
        workspace { folder ->
            val checkout = File(folder, "checkout").apply { mkdir() }
            execute(
                checkout, folder, token = token,
                args = arrayOf("clone", "--depth", "1", "--no-recurse-submodules", "--", remote.toString(), "."),
            )
            val source = File(folder, "source.zip")
            source.outputStream().use { ProjectArchive.export(checkout, it) }
            return source.inputStream().use { store.create(name, stack, runtime.prepare(), it, checkout) }
        }
    }

    fun init(project: WebProject) = workspace { folder ->
        execute(store.source(project), folder, args = arrayOf("init", "--initial-branch=main"))
    }

    fun snapshot(project: WebProject): GitSnapshot = workspace { folder ->
        val source = store.source(project)
        if (!File(source, ".git").isDirectory) {
            return GitSnapshot(projectId = project.id, status = GitStatus(initialized = false))
        }
        val porcelain = runSafe(source, folder, "status", "--porcelain=v1", "-b", "-uall").second
        val parsed = parseStatus(porcelain, File(source, ".git/shallow").isFile)
        val rawDiff = runSafe(source, folder, "diff", "--no-ext-diff", "--no-textconv", "--").second
        val diffs = parseUnifiedDiffs(rawDiff)
        val branchLines = runSafe(source, folder, "branch", "--format=%(refname:short)").second
            .lines().map(String::trim).filter(String::isNotEmpty)
        val remoteUrl = runSafe(source, folder, "remote", "get-url", "origin").let { (code, out) ->
            if (code == 0) out.trim() else ""
        }
        val logRaw = runSafe(
            source, folder, "log", "-n", "40",
            "--pretty=format:%H%x1f%h%x1f%an%x1f%aI%x1f%s",
        ).second
        val commits = logRaw.lines().mapNotNull { line ->
            val parts = line.split('\u001F')
            if (parts.size < 5) null
            else GitCommitSummary(parts[0], parts[1], parts[2], parts[3], parts[4])
        }
        val stashRaw = runSafe(source, folder, "stash", "list", "--pretty=format:%gd%x1f%gs").second
        val stashes = stashRaw.lines().mapIndexedNotNull { idx, line ->
            val parts = line.split('\u001F')
            if (parts.size < 2) null else GitStashEntry(idx, parts[0], parts[1])
        }
        val cpRaw = runSafe(
            source, folder, "for-each-ref", "--sort=-committerdate",
            "--format=%(refname)%x1f%(objectname:short)", "refs/narutama/checkpoints",
        ).second
        val checkpoints = cpRaw.lines().mapNotNull { line ->
            val parts = line.split('\u001F')
            val ref = parts.getOrNull(0)?.trim().orEmpty()
            val match = checkpointRef.matchEntire(ref) ?: return@mapNotNull null
            GitCheckpoint(ref, parts.getOrElse(1) { "" }.trim(), match.groupValues[1])
        }
        GitSnapshot(
            projectId = project.id,
            status = parsed,
            diffs = diffs,
            branches = GitBranchesInfo(parsed.branch, branchLines, remoteUrl),
            commits = commits,
            stashes = stashes,
            checkpoints = checkpoints,
        )
    }

    fun stageAll(project: WebProject) = workspace { folder ->
        execute(store.source(project), folder, args = arrayOf("add", "-A", "--", "."))
    }

    fun unstageAll(project: WebProject) = workspace { folder ->
        val source = store.source(project)
        val hasHead = runSafe(source, folder, "rev-parse", "--verify", "HEAD").first == 0
        if (hasHead) execute(source, folder, args = arrayOf("reset", "HEAD"))
        else execute(source, folder, args = arrayOf("rm", "-r", "--cached", "."))
    }

    fun stageFile(project: WebProject, path: String) = workspace { folder ->
        execute(store.source(project), folder, args = arrayOf("add", "--", validateRelPath(path)))
    }

    fun unstageFile(project: WebProject, path: String) = workspace { folder ->
        val source = store.source(project)
        val clean = validateRelPath(path)
        val hasHead = runSafe(source, folder, "rev-parse", "--verify", "HEAD").first == 0
        if (hasHead) execute(source, folder, args = arrayOf("reset", "HEAD", "--", clean))
        else execute(source, folder, args = arrayOf("rm", "--cached", "--", clean))
    }

    fun discardFile(project: WebProject, path: String, untracked: Boolean) = workspace { folder ->
        val source = store.source(project)
        val clean = validateRelPath(path)
        if (untracked) {
            execute(source, folder, args = arrayOf("clean", "-fd", "--", clean))
        } else {
            runSafe(source, folder, "reset", "HEAD", "--", clean)
            execute(source, folder, args = arrayOf("checkout", "--", clean))
        }
    }

    fun applyHunk(project: WebProject, patch: String, stage: Boolean) = workspace { folder ->
        val ioDir = File(folder, "gitio").apply { mkdir() }
        File(ioDir, "patch.diff").writeText(patch)
        val args = if (stage) arrayOf("apply", "--cached", "--unidiff-zero", "/gitio/patch.diff")
        else arrayOf("apply", "--reverse", "--unidiff-zero", "/gitio/patch.diff")
        execute(store.source(project), folder, extraBinds = listOf("-b", "${ioDir.path}:/gitio"), args = args)
    }

    fun commit(project: WebProject, name: String, email: String, message: String) = workspace { folder ->
        require(name.isNotBlank() && email.matches(Regex("[^\\s@]+@[^\\s@]+")) && message.isNotBlank()) {
            "Isi nama penulis, email Git (di Config), dan pesan commit."
        }
        require(listOf(name, email, message).all { it.length <= 500 && it.none(Char::isISOControl) })
        val source = store.source(project)
        if (!File(source, ".git").isDirectory) execute(source, folder, args = arrayOf("init", "--initial-branch=main"))
        execute(
            source, folder,
            args = arrayOf(
                "-c", "user.name=$name", "-c", "user.email=$email", "-c", "commit.gpgsign=false",
                "commit", "-m", message,
            ),
        )
    }

    fun checkoutBranch(project: WebProject, branch: String, create: Boolean) = workspace { folder ->
        val clean = validateBranchName(branch)
        val args = if (create) arrayOf("checkout", "-b", clean) else arrayOf("checkout", clean)
        execute(store.source(project), folder, args = args)
    }

    fun deleteBranch(project: WebProject, branch: String) = workspace { folder ->
        execute(store.source(project), folder, args = arrayOf("branch", "-D", validateBranchName(branch)))
    }

    fun remoteBranches(project: WebProject, token: String = ""): List<GitRemoteBranch> = workspace { folder ->
        val out = execute(store.source(project), folder, token = token, args = arrayOf("ls-remote", "--heads", "origin"))
        out.lines().mapNotNull { line ->
            val ref = line.split('\t').getOrNull(1)?.trim().orEmpty()
            if (!ref.startsWith("refs/heads/")) null
            else GitRemoteBranch("origin", ref.removePrefix("refs/heads/"))
        }.sortedBy { it.name.lowercase() }
    }

    fun checkoutRemoteBranch(project: WebProject, branch: GitRemoteBranch, token: String = "") = workspace { folder ->
        val source = store.source(project)
        val clean = validateBranchName(branch.name)
        execute(source, folder, token = token, args = arrayOf("fetch", branch.remote, clean))
        execute(source, folder, args = arrayOf("checkout", "-B", clean, "FETCH_HEAD"))
    }

    fun setRemote(project: WebProject, url: String) = workspace { folder ->
        val remote = validateHttpsUrl(url).toString()
        val source = store.source(project)
        val exists = runSafe(source, folder, "remote", "get-url", "origin").first == 0
        if (exists) execute(source, folder, args = arrayOf("remote", "set-url", "origin", remote))
        else execute(source, folder, args = arrayOf("remote", "add", "origin", remote))
    }

    fun fetch(project: WebProject, token: String = "") = workspace { folder ->
        execute(store.source(project), folder, token = token, args = arrayOf("fetch", "--prune", "origin"))
    }

    fun pull(project: WebProject, token: String = "") = workspace { folder ->
        val source = store.source(project)
        val branch = currentBranch(source, folder)
        execute(source, folder, token = token, args = arrayOf("pull", "--no-rebase", "origin", branch))
    }

    fun push(project: WebProject, token: String = "") = workspace { folder ->
        val source = store.source(project)
        val branch = currentBranch(source, folder)
        execute(source, folder, token = token, args = arrayOf("push", "-u", "origin", branch))
    }

    fun unshallow(project: WebProject, token: String = "") = workspace { folder ->
        execute(store.source(project), folder, token = token, args = arrayOf("fetch", "--unshallow"))
    }

    fun stashSave(project: WebProject) = workspace { folder ->
        execute(store.source(project), folder, args = arrayOf("stash", "push", "--include-untracked", "-m", "narutama-stash"))
    }

    fun stashPop(project: WebProject) = workspace { folder ->
        execute(store.source(project), folder, args = arrayOf("stash", "pop"))
    }

    fun createCheckpoint(project: WebProject, label: String = "manual"): String = workspace { folder ->
        val source = store.source(project)
        val hasHead = runSafe(source, folder, "rev-parse", "--verify", "HEAD").first == 0
        require(hasHead) { "Buat minimal satu commit sebelum membuat checkpoint." }
        val stashCommit = runSafe(source, folder, "stash", "create", "narutama-checkpoint").second.trim()
        val target = stashCommit.ifBlank {
            execute(source, folder, args = arrayOf("rev-parse", "HEAD")).trim()
        }
        val slug = label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "snap" }.take(20)
        val refName = "refs/narutama/checkpoints/${System.currentTimeMillis()}-$slug"
        execute(source, folder, args = arrayOf("update-ref", refName, target))
        refName.substringAfterLast('/')
    }

    fun recoverCheckpoint(project: WebProject, refName: String): String = workspace { folder ->
        val match = requireNotNull(checkpointRef.matchEntire(refName)) { "Ref checkpoint tidak valid." }
        val source = store.source(project)
        val commit = execute(source, folder, args = arrayOf("rev-parse", "--verify", "$refName^{commit}")).trim()
        val branch = "narutama-recovery-${match.groupValues[1]}"
        val (code, out) = runSafe(source, folder, "branch", "--no-track", branch, commit)
        if (code != 0) {
            val existing = runSafe(source, folder, "rev-parse", "--verify", "refs/heads/$branch")
            check(existing.first == 0 && existing.second.trim() == commit) {
                out.ifBlank { "Gagal membuat branch recovery." }
            }
        }
        execute(source, folder, args = arrayOf("checkout", branch))
        branch
    }

    fun resolveConflict(project: WebProject, path: String, keepOurs: Boolean) = workspace { folder ->
        val source = store.source(project)
        val clean = validateRelPath(path)
        execute(source, folder, args = arrayOf("checkout", if (keepOurs) "--ours" else "--theirs", "--", clean))
        execute(source, folder, args = arrayOf("add", "--", clean))
    }

    private fun currentBranch(source: File, folder: File): String =
        runSafe(source, folder, "rev-parse", "--abbrev-ref", "HEAD").second.trim().ifBlank { "main" }

    private fun runSafe(source: File, temp: File, vararg args: String): Pair<Int, String> =
        try { 0 to execute(source, temp, args = args) } catch (e: IOException) { 1 to e.message.orEmpty() }

    private fun execute(
        source: File,
        temp: File,
        token: String = "",
        extraBinds: List<String> = emptyList(),
        vararg args: String,
    ): String {
        check(BuildConfig.GIT_RUNTIME) { "Build ini belum memuat Git." }
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val dns = connectivity?.activeNetwork?.let { connectivity.getLinkProperties(it)?.dnsServers }.orEmpty()
        val hosts = File(temp, "resolv.conf").apply {
            writeText(dns.joinToString("\n", postfix = "\n") { "nameserver ${it.hostAddress?.substringBefore('%')}" })
        }
        val bindings = (if (dns.isEmpty()) emptyList() else listOf("-b", "${hosts.path}:/etc/resolv.conf")) + extraBinds
        val log = File(temp, "git.log")
        val command = runtime.guest(
            runtime.prepare(), source, temp, bindings,
            "/usr/bin/git", "-c", "core.hooksPath=/dev/null", "-c", "protocol.file.allow=never",
            "-c", "safe.directory=/workspace", *args,
        ).redirectOutput(log)
        command.environment().apply {
            put("GIT_CONFIG_NOSYSTEM", "1")
            put("GIT_CONFIG_GLOBAL", "/dev/null")
            put("GIT_TERMINAL_PROMPT", "0")
            if (token.isNotBlank()) {
                val encoded = Base64.encodeToString("x-access-token:$token".encodeToByteArray(), Base64.NO_WRAP)
                put("GIT_CONFIG_COUNT", "1")
                put("GIT_CONFIG_KEY_0", "http.extraheader")
                put("GIT_CONFIG_VALUE_0", "AUTHORIZATION: basic $encoded")
            }
        }
        val process = command.start()
        try {
            process.outputStream.close()
            if (!process.waitFor(70, TimeUnit.SECONDS)) throw IOException("Git melewati batas waktu.")
            val raw = log.inputStream().bufferedReader().use { reader ->
                val buffer = CharArray(64_000)
                val size = reader.read(buffer).coerceAtLeast(0)
                buffer.concatToString(0, size).trimEnd()
            }
            val value = if (token.isNotBlank()) raw.replace(token, "[hidden]") else raw
            if (process.exitValue() != 0) throw IOException(value.ifBlank { "Perintah Git gagal." })
            return value
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor(3, TimeUnit.SECONDS)
            }
        }
    }

    private inline fun <T> workspace(block: (File) -> T): T {
        val temp = Files.createTempDirectory(context.cacheDir.toPath(), "git-").toFile()
        try { return block(temp) } finally { removeTree(temp) }
    }

    companion object {
        fun validateHttpsUrl(url: String): URI {
            val remote = URI(url.trim())
            require(
                remote.scheme == "https" && !remote.host.isNullOrBlank() && remote.userInfo == null &&
                    remote.query == null && remote.fragment == null,
            ) { "Gunakan URL Git HTTPS tanpa kredensial di dalam URL." }
            return remote
        }

        private fun validateBranchName(branch: String): String {
            val clean = branch.trim()
            require(clean.isNotEmpty() && !clean.startsWith("-") && clean.matches(Regex("[A-Za-z0-9._/-]{1,120}"))) {
                "Nama branch tidak valid."
            }
            return clean
        }

        private fun validateRelPath(path: String): String {
            val clean = path.trim()
            require(clean.isNotEmpty() && !clean.startsWith("/") && !clean.contains("..") && clean.none(Char::isISOControl)) {
                "Path Git tidak valid."
            }
            return clean
        }

        private fun parseStatus(porcelain: String, isShallow: Boolean): GitStatus {
            var branch = "main"
            var ahead = 0
            var behind = 0
            val changes = mutableListOf<GitFileChange>()
            for (line in porcelain.lines()) {
                if (line.startsWith("## ")) {
                    val header = line.removePrefix("## ")
                    branch = if (header.startsWith("No commits yet on ")) header.removePrefix("No commits yet on ").trim()
                    else header.substringBefore("...").substringBefore(" ").ifBlank { "HEAD" }
                    Regex("ahead (\\d+)").find(header)?.let { ahead = it.groupValues[1].toIntOrNull() ?: 0 }
                    Regex("behind (\\d+)").find(header)?.let { behind = it.groupValues[1].toIntOrNull() ?: 0 }
                } else if (line.length >= 4) {
                    val x = line[0]
                    val y = line[1]
                    val path = line.substring(3).substringAfter(" -> ").trim()
                    if (path.isEmpty()) continue
                    if (x == 'U' || y == 'U' || (x == 'A' && y == 'A') || (x == 'D' && y == 'D')) {
                        changes += GitFileChange(path, GitChangeType.CONFLICTED, staged = false)
                    } else if (x == '?' && y == '?') {
                        changes += GitFileChange(path, GitChangeType.UNTRACKED, staged = false)
                    } else {
                        if (x != ' ') {
                            changes += GitFileChange(path, charToType(x), staged = true)
                        }
                        if (y != ' ') {
                            changes += GitFileChange(path, charToType(y), staged = false)
                        }
                    }
                }
            }
            return GitStatus(
                initialized = true,
                branch = branch,
                aheadCount = ahead,
                behindCount = behind,
                changes = changes,
                hasConflicts = changes.any { it.changeType == GitChangeType.CONFLICTED },
                isShallow = isShallow,
            )
        }

        private fun charToType(c: Char): GitChangeType = when (c) {
            'A' -> GitChangeType.ADDED
            'D' -> GitChangeType.DELETED
            'U' -> GitChangeType.CONFLICTED
            '?' -> GitChangeType.UNTRACKED
            else -> GitChangeType.MODIFIED
        }

        private fun parseUnifiedDiffs(raw: String): List<GitDiffHunk> {
            if (raw.isBlank()) return emptyList()
            val sections = raw.split(Regex("(?=^diff --git )", RegexOption.MULTILINE)).filter(String::isNotBlank)
            return sections.mapNotNull { section ->
                val header = section.lineSequence().firstOrNull() ?: return@mapNotNull null
                val path = header.substringAfter(" b/", "").trim()
                if (path.isEmpty()) return@mapNotNull null
                var add = 0
                var del = 0
                section.lineSequence().forEach { line ->
                    when {
                        line.startsWith("+") && !line.startsWith("+++") -> add++
                        line.startsWith("-") && !line.startsWith("---") -> del++
                    }
                }
                val type = when {
                    section.contains("\nnew file mode ") -> GitChangeType.ADDED
                    section.contains("\ndeleted file mode ") -> GitChangeType.DELETED
                    else -> GitChangeType.MODIFIED
                }
                GitDiffHunk(path, type, add, del, section.trimEnd())
            }
        }
    }
}

internal data class GitUiState(
    val snapshot: GitSnapshot? = null,
    val busy: Boolean = false,
    val notice: String? = null,
    val error: String? = null,
    val authorName: String = "",
    val authorEmail: String = "",
    val httpsToken: String = "",
    val remoteBranches: List<GitRemoteBranch> = emptyList(),
    val remoteBranchesLoading: Boolean = false,
)

internal class GitModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("narutama_git", Context.MODE_PRIVATE)
    private val git = ProjectGit(application, WorkspaceRuntime(application))
    private val mutable = MutableStateFlow(
        GitUiState(
            authorName = prefs.getString("author_name", "").orEmpty(),
            authorEmail = prefs.getString("author_email", "").orEmpty(),
            httpsToken = prefs.getString("https_token", "").orEmpty(),
        ),
    )
    val state = mutable.asStateFlow()

    fun saveSettings(project: WebProject?, name: String, email: String, token: String, remoteUrl: String) {
        val cleanName = name.trim()
        val cleanEmail = email.trim()
        val cleanToken = token.trim()
        prefs.edit()
            .putString("author_name", cleanName)
            .putString("author_email", cleanEmail)
            .putString("https_token", cleanToken)
            .apply()
        mutable.update { it.copy(authorName = cleanName, authorEmail = cleanEmail, httpsToken = cleanToken, notice = "Pengaturan Git tersimpan.", error = null) }
        if (project != null && remoteUrl.isNotBlank() && state.value.snapshot?.status?.initialized == true) {
            runOp(project, "Remote origin diperbarui.") { git.setRemote(project, remoteUrl) }
        }
    }

    fun refresh(project: WebProject) {
        if (!BuildConfig.GIT_RUNTIME || state.value.busy) return
        mutable.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { git.snapshot(project) } }
                .onSuccess { snap -> mutable.update { it.copy(snapshot = snap, busy = false) } }
                .onFailure { err -> mutable.update { it.copy(busy = false, error = err.message ?: "Gagal memuat status Git.") } }
        }
    }

    fun clear() = mutable.update { it.copy(snapshot = null, notice = null, error = null, remoteBranches = emptyList()) }

    fun init(project: WebProject) = runOp(project, "Repositori Git diinisialisasi (main).") { git.init(project) }
    fun stageAll(project: WebProject) = runOp(project, "Semua perubahan di-stage.") { git.stageAll(project) }
    fun unstageAll(project: WebProject) = runOp(project, "Semua perubahan di-unstage.") { git.unstageAll(project) }
    fun stageFile(project: WebProject, path: String) = runOp(project) { git.stageFile(project, path) }
    fun unstageFile(project: WebProject, path: String) = runOp(project) { git.unstageFile(project, path) }
    fun discardFile(project: WebProject, change: GitFileChange, onFilesChanged: () -> Unit) =
        runOp(project, "Perubahan pada ${change.relativePath} dibatalkan.", onFilesChanged) {
            git.discardFile(project, change.relativePath, change.changeType == GitChangeType.UNTRACKED)
        }

    fun acceptHunk(project: WebProject, patch: String) = runOp(project, "Hunk di-stage.") { git.applyHunk(project, patch, stage = true) }
    fun discardHunk(project: WebProject, patch: String, onFilesChanged: () -> Unit) =
        runOp(project, "Hunk dibatalkan.", onFilesChanged) { git.applyHunk(project, patch, stage = false) }

    fun commit(project: WebProject, message: String) {
        val s = state.value
        runOp(project, "Commit lokal tersimpan.") { git.commit(project, s.authorName, s.authorEmail, message) }
    }

    fun checkoutBranch(project: WebProject, branch: String, create: Boolean, onFilesChanged: () -> Unit) =
        runOp(project, if (create) "Branch $branch dibuat & aktif." else "Beralih ke branch $branch.", onFilesChanged) {
            git.checkoutBranch(project, branch, create)
        }

    fun deleteBranch(project: WebProject, branch: String) =
        runOp(project, "Branch $branch dihapus.") { git.deleteBranch(project, branch) }

    fun loadRemoteBranches(project: WebProject) {
        if (!BuildConfig.GIT_RUNTIME || state.value.remoteBranchesLoading) return
        val token = state.value.httpsToken
        mutable.update { it.copy(remoteBranchesLoading = true, error = null) }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { git.remoteBranches(project, token) } }
                .onSuccess { list -> mutable.update { it.copy(remoteBranches = list, remoteBranchesLoading = false) } }
                .onFailure { err -> mutable.update { it.copy(remoteBranchesLoading = false, error = err.message ?: "Gagal memuat remote branch.") } }
        }
    }

    fun checkoutRemoteBranch(project: WebProject, branch: GitRemoteBranch, onFilesChanged: () -> Unit) =
        runOp(project, "Beralih ke ${branch.displayName}.", onFilesChanged) {
            git.checkoutRemoteBranch(project, branch, state.value.httpsToken)
        }

    fun fetch(project: WebProject) = runOp(project, "Fetch selesai.") { git.fetch(project, state.value.httpsToken) }
    fun pull(project: WebProject, onFilesChanged: () -> Unit) =
        runOp(project, "Pull selesai.", onFilesChanged) { git.pull(project, state.value.httpsToken) }

    fun push(project: WebProject) = runOp(project, "Push berhasil ke origin.") { git.push(project, state.value.httpsToken) }
    fun unshallow(project: WebProject) = runOp(project, "Riwayat penuh (unshallow) selesai.") { git.unshallow(project, state.value.httpsToken) }
    fun stashSave(project: WebProject, onFilesChanged: () -> Unit) =
        runOp(project, "Perubahan disimpan ke stash.", onFilesChanged) { git.stashSave(project) }

    fun stashPop(project: WebProject, onFilesChanged: () -> Unit) =
        runOp(project, "Stash dikembalikan.", onFilesChanged) { git.stashPop(project) }

    fun createCheckpoint(project: WebProject) =
        runOp(project, "Checkpoint tersimpan.") { git.createCheckpoint(project, "snap") }

    fun recoverCheckpoint(project: WebProject, refName: String, onFilesChanged: () -> Unit) =
        runOp(project, "Branch recovery dibuat & aktif.", onFilesChanged) { git.recoverCheckpoint(project, refName) }

    fun resolveConflict(project: WebProject, path: String, keepOurs: Boolean, onFilesChanged: () -> Unit) =
        runOp(project, "Konflik $path diselesaikan (${if (keepOurs) "Ours" else "Theirs"}).", onFilesChanged) {
            git.resolveConflict(project, path, keepOurs)
        }

    private fun runOp(project: WebProject, successMsg: String? = null, after: (() -> Unit)? = null, block: () -> Unit) {
        if (!BuildConfig.GIT_RUNTIME || state.value.busy) return
        mutable.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                val snap = withContext(Dispatchers.IO) {
                    block()
                    git.snapshot(project)
                }
                mutable.update { it.copy(snapshot = snap, busy = false, notice = successMsg) }
                after?.invoke()
            } catch (e: Exception) {
                val snap = runCatching { withContext(Dispatchers.IO) { git.snapshot(project) } }.getOrNull()
                mutable.update { it.copy(snapshot = snap ?: it.snapshot, busy = false, error = e.message ?: "Operasi Git gagal.") }
            }
        }
    }
}
