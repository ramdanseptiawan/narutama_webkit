package id.narutama.webkit

import android.content.Context
import android.system.Os
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.DigestInputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class WorkspaceRuntime(private val context: Context) {
    private val directory = File(context.noBackupFilesDir, "workspace-runtime").apply { mkdirs() }

    @Synchronized
    fun prepare(): File {
        check(BuildConfig.G0_REACT_LAB) { "Pasang build yang memuat runtime fullstack." }
        val expected = context.assets.open("g0/react-rootfs.json").bufferedReader().use {
            JSONObject(it.readText()).getString("sha256")
        }
        require(expected.matches(Regex("[a-f0-9]{64}")))
        val installed = File(directory, expected.take(20))
        val root = File(installed, "root")
        if (File(installed, "verified").takeIf(File::isFile)?.readText() == expected) return root
        require(directory.usableSpace >= 1_500_000_000L) { "Runtime memerlukan 1,5 GB ruang kosong saat pemasangan." }
        val staging = Files.createTempDirectory(directory.toPath(), ".install-").toFile()
        try {
            val archive = File(staging, "image.gz")
            val digest = MessageDigest.getInstance("SHA-256")
            context.assets.open("g0/react-rootfs.g0archive").use { input ->
                DigestInputStream(input, digest).use { checked -> archive.outputStream().use(checked::copyTo) }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != expected) {
                throw IOException("SHA-256 runtime tidak cocok.")
            }
            val unpacked = File(staging, "root").apply { mkdir() }
            val log = File(staging, "unpack.log")
            val tar = ProcessBuilder("/system/bin/tar", "--restrict", "-xzof", archive.path, "-C", unpacked.path)
                .redirectErrorStream(true).redirectOutput(log).start()
            try {
                if (!tar.waitFor(120, TimeUnit.SECONDS) || tar.exitValue() != 0) {
                    throw IOException("Ekstraksi runtime gagal. ${log.useLines { it.firstOrNull().orEmpty().take(160) }}")
                }
            } finally {
                if (tar.isAlive) {
                    tar.destroyForcibly()
                    tar.waitFor(3, TimeUnit.SECONDS)
                }
            }
            archive.delete()
            log.delete()
            val user = Os.getuid()
            val group = Os.getgid()
            File(unpacked, "etc/passwd").appendText("narutama:x:$user:$group:Narutama:/tmp:/bin/sh\n")
            File(unpacked, "etc/group").appendText("narutama:x:$group:\n")
            listOf("dev", "proc", "workspace", "narutama", "demo").forEach { File(unpacked, it).mkdir() }
            File(staging, "verified").writeText(expected)
            Files.move(staging.toPath(), installed.toPath(), ATOMIC_MOVE)
            return root
        } finally {
            removeTree(staging)
        }
    }

    @Synchronized
    fun prepareGo(root: File) {
        val target = File(root, "opt/go")
        if (File(target, "bin/go").isFile) return
        val staging = Files.createTempDirectory(directory.toPath(), ".go-").toFile()
        try {
            val archive = File(staging, "release.gz")
            val digest = MessageDigest.getInstance("SHA-256")
            context.assets.open("hosting/go.g0archive").use { input ->
                DigestInputStream(input, digest).use { checked -> archive.outputStream().use(checked::copyTo) }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } ==
                "6c2f29b458b5add0835f18b776f69c8881a6d88428f1484a6da55755e620757e") { "SHA-256 Go tidak cocok." }
            val log = File(staging, "tar.log")
            val tar = ProcessBuilder("/system/bin/tar", "--restrict", "-xzof", archive.path, "-C", staging.path)
                .redirectErrorStream(true).redirectOutput(log).start()
            try {
                if (!tar.waitFor(90, TimeUnit.SECONDS) || tar.exitValue() != 0) throw IOException("Ekstraksi Go gagal.")
            } finally {
                if (tar.isAlive) { tar.destroyForcibly(); tar.waitFor(3, TimeUnit.SECONDS) }
            }
            Files.move(File(staging, "go").toPath(), target.toPath(), ATOMIC_MOVE)
        } finally {
            removeTree(staging)
        }
    }

    fun start(project: WebProject, source: File, root: File): WebRun {
        if (project.stack.usesGo) prepareGo(root)
        val private = File(source, ".narutama").apply { mkdirs() }
        val credentials = credentials(private)
        val session = Files.createTempDirectory(context.cacheDir.toPath(), "webr-").toFile()
        val script = File(session, "run.sh")
        context.assets.open("workspace/run.sh").use { input -> script.outputStream().use(input::copyTo) }
        val sockets = List(4) { ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) }
        val (gateway, api, web, db) = sockets.map(ServerSocket::getLocalPort)
        val databaseName = AtomicFile(File(private, "database")).let { pointer ->
            if (pointer.baseFile.isFile) pointer.readFully().decodeToString() else "catatan"
        }
        require(databaseName.matches(Regex("catatan|restored_[a-f0-9]{16}")))
        val token = UUID.randomUUID().toString()
        val command = guest(root, source, session, listOf("-b", "${session.path}:/narutama"), "/bin/sh", "/narutama/run.sh")
        command.environment().apply {
            put("NARUTAMA_STACK", project.stack.key)
            put("NARUTAMA_GATEWAY_PORT", gateway.toString())
            put("NARUTAMA_API_PORT", api.toString())
            put("NARUTAMA_WEB_PORT", web.toString())
            put("NARUTAMA_DB_PORT", db.toString())
            put("NARUTAMA_DB_NAME", databaseName)
            put("NARUTAMA_RUN_TOKEN", token)
            for (key in credentials.keys()) put("NARUTAMA_$key", credentials.getString(key))
        }
        try {
            sockets.forEach(ServerSocket::close)
            return WebRun(
                command.start(), session, gateway, token,
                credentials.keys().asSequence().map(credentials::getString).toList(),
                command.environment().filterKeys { it.startsWith("NARUTAMA_DB_") },
            )
        } catch (failure: Exception) {
            removeTree(session)
            throw failure
        } finally {
            sockets.forEach { runCatching { it.close() } }
        }
    }

    fun guest(root: File, source: File, session: File, binds: List<String>, vararg command: String): ProcessBuilder {
        val shared = File(session, "shm").apply { mkdirs() }
        val libraries = File(context.applicationInfo.nativeLibraryDir)
        return ProcessBuilder(
            listOf(
                File(libraries, "libnarutama_proot.so").path, "--kill-on-exit", "--sysvipc",
                "-r", root.path, "-w", "/workspace",
                "-b", "/dev", "-b", "/proc", "-b", "${shared.path}:/dev/shm",
                "-b", "${source.path}:/workspace",
            ) + binds + command,
        ).directory(session).redirectErrorStream(true).apply {
            environment().clear()
            environment()["PATH"] = "/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
            environment()["HOME"] = "/tmp"
            environment()["LD_LIBRARY_PATH"] = libraries.path
            environment()["PROOT_LOADER"] = File(libraries, "libnarutama_proot_loader.so").path
            environment()["PROOT_TMP_DIR"] = session.path
            environment()["PROOT_DONT_SHARE_LIBANDROID_SHMEM"] = "1"
        }
    }

    private fun credentials(folder: File): JSONObject {
        val file = AtomicFile(File(folder, "secret.json"))
        if (file.baseFile.exists()) return JSONObject(file.readFully().decodeToString())
        check(!File(folder, "postgres/PG_VERSION").exists()) { "Kredensial database proyek tidak tersedia." }
        val random = SecureRandom()
        fun secret(flags: Int) = Base64.encodeToString(ByteArray(32).also(random::nextBytes), flags or Base64.NO_WRAP)
        val value = JSONObject()
        for (key in listOf("DB_ADMIN", "DB_MIGRATE", "DB_API")) {
            value.put(key, secret(Base64.URL_SAFE or Base64.NO_PADDING))
        }
        value.put("APP_KEY", "base64:${secret(Base64.DEFAULT)}")
        val stream = file.startWrite()
        try {
            stream.write(value.toString().encodeToByteArray())
            file.finishWrite(stream)
        } catch (failure: IOException) {
            file.failWrite(stream)
            throw failure
        }
        return value
    }
}

internal class WebRun(
    val process: Process,
    val temporary: File,
    val port: Int,
    val token: String,
    private val secrets: List<String>,
    internal val database: Map<String, String>,
) {
    val url get() = "http://127.0.0.1:$port"
    fun redact(line: String): String {
        var clean = line
        secrets.forEach { clean = clean.replace(it, "[hidden]") }
        return clean.take(600)
    }

    fun stop() {
        runCatching { process.outputStream.close() }
        if (!process.waitFor(16, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(3, TimeUnit.SECONDS)
        }
    }
}
