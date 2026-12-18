package id.narutama.webkit

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal class DatabaseArchive(private val context: Context, private val runtime: WorkspaceRuntime) {
    fun backup(uri: Uri, project: WebProject, source: File, run: WebRun) = workspace { folder ->
        invoke(folder, source, run, "backup")
        val dump = File(folder, "notes.dump")
        if (dump.length() > LIMIT) throw IOException("Backup melebihi 128 MiB.")
        val metadata = JSONObject().put("version", 1).put("stack", project.stack.name)
            .put("engine", "postgresql-17").put("sha256", digest(dump)).put("createdAt", java.time.Instant.now().toString())
        val output = context.contentResolver.openOutputStream(uri) ?: throw IOException("Tujuan backup tidak dapat ditulis.")
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(metadata.toString().encodeToByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("notes.dump"))
            dump.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }

    fun restore(uri: Uri, project: WebProject, source: File, run: WebRun) = workspace { folder ->
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Backup tidak dapat dibaca.")
        val dump = File(folder, "notes.dump")
        ZipInputStream(input.buffered()).use { zip ->
            require(zip.nextEntry?.name == "manifest.json") { "Manifest backup hilang." }
            val manifest = ByteArray(8192)
            var count = 0
            while (count < manifest.size) {
                val read = zip.read(manifest, count, manifest.size - count)
                if (read < 0) break
                count += read
            }
            require(count < manifest.size) { "Manifest backup terlalu besar." }
            val meta = JSONObject(manifest.decodeToString(endIndex = count))
            require(meta.getInt("version") == 1 && meta.getString("engine") == "postgresql-17"
                && meta.getString("stack") == project.stack.name) { "Backup tidak cocok dengan stack proyek." }
            require(zip.nextEntry?.name == "notes.dump") { "Isi database backup hilang." }
            dump.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                var bytes = 0L
                while (true) {
                    val read = zip.read(buffer)
                    if (read < 0) break
                    bytes += read
                    require(bytes <= LIMIT) { "Backup melebihi 128 MiB." }
                    output.write(buffer, 0, read)
                }
            }
            require(zip.nextEntry == null && meta.getString("sha256") == digest(dump)) { "Checksum backup tidak cocok." }
        }
        val name = "restored_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        invoke(folder, source, run, "restore", name)
        val pointer = AtomicFile(File(source, ".narutama/database"))
        val stream = pointer.startWrite()
        try {
            stream.write(name.encodeToByteArray())
            pointer.finishWrite(stream)
        } catch (failure: IOException) {
            pointer.failWrite(stream)
            throw failure
        }
    }

    private fun invoke(folder: File, source: File, run: WebRun, vararg args: String) {
        context.assets.open("workspace/database.sh").use { input ->
            File(folder, "database.sh").outputStream().use(input::copyTo)
        }
        val log = File(folder, "database.log")
        val proc = runtime.guest(runtime.prepare(), source, folder, listOf("-b", "${folder.path}:/narutama"),
            "/bin/sh", "/narutama/database.sh", *args).redirectOutput(log).apply {
            environment().putAll(run.database)
        }.start()
        try {
            proc.outputStream.close()
            if (!proc.waitFor(90, TimeUnit.SECONDS) || proc.exitValue() != 0) {
                val tail = log.useLines { it.take(80).map(run::redact).joinToString("\n").takeLast(500) }
                throw IOException("Operasi PostgreSQL gagal. $tail")
            }
        } finally {
            if (proc.isAlive) { proc.destroyForcibly(); proc.waitFor(3, TimeUnit.SECONDS) }
        }
    }

    private fun digest(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun workspace(action: (File) -> Unit) {
        val folder = Files.createTempDirectory(context.cacheDir.toPath(), "db-").toFile()
        try { action(folder) } finally { removeTree(folder) }
    }

    companion object { private const val LIMIT = 128 * 1024 * 1024L }
}
