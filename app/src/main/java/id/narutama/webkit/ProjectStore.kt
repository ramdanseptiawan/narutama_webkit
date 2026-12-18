package id.narutama.webkit

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.UUID

internal enum class ProjectStack(val key: String, val title: String, val seed: String) {
    REACT("react", "React · Express · PostgreSQL", "opt/narutama"),
    REACT_GO("react-go", "React · Go · PostgreSQL", "opt/narutama"),
    LARAVEL("laravel", "Laravel · PostgreSQL", "opt/narutama-laravel"),
    FRONTEND("frontend", "Frontend · React", "opt/narutama"),
    BACKEND("backend", "Backend · Express · PostgreSQL", "opt/narutama"),
    GO("go", "Backend · Go", "opt/narutama");

    val available get() = when (this) {
        LARAVEL -> BuildConfig.G0_LARAVEL_LAB
        REACT_GO, GO -> BuildConfig.GO_RUNTIME
        else -> BuildConfig.G0_REACT_LAB
    }
    val usesGo get() = this == GO || this == REACT_GO
    val hasDatabase get() = this in setOf(REACT, REACT_GO, BACKEND, LARAVEL)
    val supportsSnapshot get() = this in setOf(REACT, REACT_GO, FRONTEND)
    val hasApi get() = this in setOf(REACT, REACT_GO, BACKEND, GO)
}

internal data class WebProject(val id: String, val name: String, val stack: ProjectStack, val imported: Boolean = false)
internal data class ProjectFile(val path: String, val content: String)

internal class ProjectStore(private val context: Context) {
    private val projects = File(context.filesDir, "projects").apply { mkdirs() }

    fun list(): List<WebProject> = projects.listFiles().orEmpty().mapNotNull { folder ->
        runCatching {
            val id = UUID.fromString(folder.name).toString()
            val info = JSONObject(File(folder, "project.json").readText())
            WebProject(id, info.getString("name"), ProjectStack.valueOf(info.getString("stack")), info.optBoolean("imported"))
        }.getOrNull()
    }.sortedBy { it.name.lowercase() }

    fun folder(project: WebProject): File = File(projects, UUID.fromString(project.id).toString())
    fun source(project: WebProject): File = File(folder(project), "src")

    fun create(name: String, stack: ProjectStack, runtime: File, archive: InputStream? = null, checkout: File? = null): WebProject {
        validateName(name)
        require(stack.available) { "Runtime template belum tersedia pada build ini." }
        val project = WebProject(UUID.randomUUID().toString(), name.trim(), stack, imported = archive != null)
        val destination = folder(project)
        val staged = Files.createTempDirectory(projects.toPath(), ".new-").toFile()
        try {
            val seed = File(runtime, stack.seed).toPath()
            val target = File(staged, "src").toPath()
            Files.walk(seed).use { paths ->
                paths.forEach { entry ->
                    val relative = seed.relativize(entry)
                    val top = relative.firstOrNull()?.toString()
                    if (top in setOf("qa", ".env", ".git") ||
                        (stack in setOf(ProjectStack.FRONTEND, ProjectStack.GO, ProjectStack.REACT_GO) && top == "backend") ||
                        (stack in setOf(ProjectStack.BACKEND, ProjectStack.GO) && top == "frontend")) return@forEach
                    val result = target.resolve(relative)
                    if (Files.isDirectory(entry, NOFOLLOW_LINKS)) Files.createDirectories(result)
                    else Files.copy(entry, result, NOFOLLOW_LINKS, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
                }
            }
            if (stack == ProjectStack.FRONTEND) {
                context.assets.open("workspace/frontend/main.jsx").use { input ->
                    File(target.toFile(), "frontend/src/main.jsx").outputStream().use(input::copyTo)
                }
            }
            if (stack == ProjectStack.GO) {
                for (name in listOf("main.go", "go.mod")) {
                    context.assets.open("workspace/go/$name").use { input ->
                        File(target.toFile(), name).outputStream().use(input::copyTo)
                    }
                }
            }
            if (stack == ProjectStack.REACT_GO) {
                copyAssetTree("workspace/react-go/backend", File(target.toFile(), "backend"))
            }
            if (stack == ProjectStack.LARAVEL) {
                copyAssetTree("workspace/laravel", target.toFile())
            }
            if (stack.hasApi) {
                context.assets.open("workspace/openapi.json").use { input ->
                    File(target.toFile(), "openapi.json").outputStream().use(input::copyTo)
                }
            }
            if (archive != null) {
                val unpacked = File(staged, "import").apply { mkdir() }
                ProjectArchive.importInto(unpacked, archive)
                val root = unpacked.toPath()
                val pinned = when (stack) {
                    ProjectStack.REACT -> setOf("frontend/package-lock.json", "frontend/package.json", "backend/package-lock.json", "backend/package.json")
                    ProjectStack.REACT_GO -> setOf("frontend/package-lock.json", "frontend/package.json", "backend/go.mod", "backend/go.sum")
                    ProjectStack.FRONTEND -> setOf("frontend/package-lock.json", "frontend/package.json")
                    ProjectStack.BACKEND -> setOf("backend/package-lock.json", "backend/package.json")
                    ProjectStack.LARAVEL -> setOf("composer.lock", "composer.json")
                    ProjectStack.GO -> setOf("go.mod")
                }
                if (pinned.none { Files.isRegularFile(root.resolve(it), NOFOLLOW_LINKS) }) {
                    throw IOException("ZIP tidak cocok dengan root template yang dipilih.")
                }
                Files.walk(root).use { assets ->
                    assets.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.forEach { file ->
                        val relative = root.relativize(file)
                        val destination = target.resolve(relative)
                        if (relative.toString() in pinned) {
                            if (!Files.readAllBytes(file).contentEquals(Files.readAllBytes(destination))) {
                                throw IOException("Dependensi ZIP berbeda dari template runtime.")
                            }
                        } else {
                            var current = target
                            relative.forEach { part ->
                                current = current.resolve(part)
                                if (Files.isSymbolicLink(current)) throw IOException("Impor menolak jalur symlink.")
                            }
                            Files.createDirectories(destination.parent)
                            Files.copy(file, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                        }
                    }
                }
                removeTree(unpacked)
            }
            if (checkout != null) {
                val from = File(checkout, ".git").toPath()
                require(Files.isDirectory(from, NOFOLLOW_LINKS)) { "Metadata clone tidak tersedia." }
                Files.walk(from).use { paths ->
                    paths.forEach { entry ->
                        val destination = target.resolve(".git").resolve(from.relativize(entry))
                        if (Files.isDirectory(entry, NOFOLLOW_LINKS)) Files.createDirectories(destination)
                        else {
                            require(Files.isRegularFile(entry, NOFOLLOW_LINKS)) { "Metadata Git tidak valid." }
                            Files.copy(entry, destination)
                        }
                    }
                }
            }
            val ignores = File(target.toFile(), ".gitignore")
            ignores.appendText("\n.narutama/\n.env\n.env.*\n!.env.example\nnode_modules/\nvendor/\ndist/\nstorage/\nbootstrap/cache/\n")
            File(staged, "project.json").writeText(JSONObject().put("name", project.name).put("stack", stack.name)
                .put("imported", project.imported).toString())
            Files.move(staged.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            return project
        } finally {
            removeTree(staged)
        }
    }

    fun files(project: WebProject): List<String> {
        val root = source(project).toPath()
        val result = mutableListOf<String>()
        fun visit(directory: File) {
            for (entry in directory.listFiles().orEmpty()) {
                if (excluded(entry.name) || Files.isSymbolicLink(entry.toPath())) continue
                if (entry.isDirectory) visit(entry)
                else if (entry.isFile && editable(entry.name) && entry.length() <= MAX_EDIT_BYTES) {
                    result.add(root.relativize(entry.toPath()).toString())
                }
            }
        }
        visit(root.toFile())
        return result.sorted()
    }

    fun open(project: WebProject, path: String): ProjectFile {
        val file = resolve(project, path)
        if (file.length() > MAX_EDIT_BYTES) throw IOException("File melebihi batas editor.")
        val content = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(file.readBytes())).toString()
        return ProjectFile(path, content)
    }

    fun save(project: WebProject, path: String, content: String) {
        val bytes = content.encodeToByteArray()
        require(bytes.size <= MAX_EDIT_BYTES) { "File melebihi batas editor." }
        val file = AtomicFile(resolve(project, path))
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (failure: IOException) {
            file.failWrite(output)
            throw failure
        }
    }

    fun writeOrCreate(project: WebProject, path: String, content: String): ProjectFile {
        val clean = path.trim().removePrefix("./").removePrefix("/")
        val bytes = content.encodeToByteArray()
        require(bytes.size <= MAX_EDIT_BYTES) { "File melebihi batas editor." }
        val target = resolveForWrite(project, clean)
        target.parentFile?.mkdirs()
        val file = AtomicFile(target)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (failure: IOException) {
            file.failWrite(output)
            throw failure
        }
        return ProjectFile(clean, content)
    }

    fun deleteFile(project: WebProject, path: String) {
        val file = resolve(project, path)
        if (!file.delete()) throw IOException("Gagal menghapus file.")
    }

    fun renameFile(project: WebProject, oldPath: String, newPath: String): String {
        val cleanNew = newPath.trim().removePrefix("./").removePrefix("/")
        val src = resolve(project, oldPath)
        val dst = resolveForWrite(project, cleanNew)
        require(!dst.exists()) { "File tujuan sudah ada: $cleanNew" }
        dst.parentFile?.mkdirs()
        if (!src.renameTo(dst)) throw IOException("Gagal mengganti nama file.")
        return cleanNew
    }

    fun renameProject(project: WebProject, newName: String): WebProject {
        validateName(newName)
        val clean = newName.trim()
        val meta = File(folder(project), "project.json")
        val atomic = AtomicFile(meta)
        val out = atomic.startWrite()
        try {
            val json = JSONObject().put("name", clean).put("stack", project.stack.name).put("imported", project.imported)
            out.write(json.toString().encodeToByteArray())
            atomic.finishWrite(out)
        } catch (e: IOException) {
            atomic.failWrite(out)
            throw e
        }
        return project.copy(name = clean)
    }

    fun deleteProject(project: WebProject) {
        removeTree(folder(project))
    }

    private fun resolveForWrite(project: WebProject, path: String): File {
        val relative = java.nio.file.Paths.get(path)
        require(path.isNotBlank() && !relative.isAbsolute && relative.none {
            val s = it.toString()
            s in setOf(".", "..") || excluded(s) || s.any(Char::isISOControl)
        }) { "Path file tidak valid." }
        val root = source(project).toPath()
        var current = root
        relative.forEach {
            current = current.resolve(it)
            require(!Files.isSymbolicLink(current)) { "Editor menolak symlink." }
        }
        require(editable(current.fileName.toString())) { "Ekstensi file tidak didukung editor." }
        return current.toFile()
    }

    private fun resolve(project: WebProject, path: String): File {
        val relative = java.nio.file.Paths.get(path)
        require(!relative.isAbsolute && relative.none { it.toString() in setOf(".", "..") || excluded(it.toString()) })
        val root = source(project).toPath()
        var current = root
        relative.forEach {
            current = current.resolve(it)
            require(!Files.isSymbolicLink(current)) { "Editor menolak symlink." }
        }
        require(editable(current.fileName.toString()) && Files.isRegularFile(current, NOFOLLOW_LINKS))
        return current.toFile()
    }

    private fun copyAssetTree(assetPath: String, destination: File) {
        val children = context.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            destination.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                destination.outputStream().use(input::copyTo)
            }
        } else {
            destination.mkdirs()
            for (child in children) {
                copyAssetTree("$assetPath/$child", File(destination, child))
            }
        }
    }

    private fun excluded(name: String) = name.startsWith(".") || name in setOf("node_modules", "vendor", "dist", "storage", "bootstrap")
    private fun editable(name: String) = name.substringAfterLast('.', "").lowercase() in
        setOf("js", "jsx", "mjs", "cjs", "ts", "tsx", "css", "html", "php", "json", "yml", "yaml", "sql", "md", "txt", "conf", "go", "mod", "sh", "xml", "svg", "toml")

    companion object {
        private const val MAX_EDIT_BYTES = 512 * 1024

        fun validateName(name: String) {
            require(name.trim().length in 1..60 && name.none(Char::isISOControl)) {
                "Nama proyek harus berisi 1–60 karakter."
            }
        }
    }
}

internal fun removeTree(folder: File) {
    if (!folder.exists()) return
    Files.walk(folder.toPath()).use { paths ->
        paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
    }
}
