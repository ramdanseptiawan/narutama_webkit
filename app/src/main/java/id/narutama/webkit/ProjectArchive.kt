package id.narutama.webkit

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal object ProjectArchive {
    private const val MAX_FILES = 4000
    private const val MAX_BYTES = 64 * 1024 * 1024L
    private val localDirectories = setOf(".git", ".narutama", "node_modules", "vendor", "dist", "storage", ".gradle")

    fun export(root: File, output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            var bytes = 0L
            var files = 0
            fun visit(directory: File) {
                for (entry in directory.listFiles().orEmpty().sortedBy { it.name }) {
                    if (Files.isSymbolicLink(entry.toPath())) continue
                    val path = entry.relativeTo(root).invariantSeparatorsPath
                    if (!allowed(path)) continue
                    if (entry.isDirectory) visit(entry)
                    else if (Files.isRegularFile(entry.toPath(), NOFOLLOW_LINKS)) {
                        bytes += entry.length()
                        if (++files > MAX_FILES || bytes > MAX_BYTES) throw IOException("Source terlalu besar untuk arsip.")
                        zip.putNextEntry(ZipEntry(path))
                        entry.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            visit(root)
        }
    }

    fun importInto(staging: File, input: InputStream) {
        var bytes = 0L
        var entries = 0
        val paths = mutableSetOf<String>()
        ZipInputStream(input.buffered()).use { zip ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                val path = entry.name.removeSuffix("/")
                if (++entries > MAX_FILES || !allowed(path) || !paths.add(path)) {
                    throw IOException("Arsip berisi path yang tidak didukung atau duplikat.")
                }
                val file = File(staging, path)
                if (entry.isDirectory) {
                    if (!file.isDirectory && !file.mkdirs()) throw IOException("Folder arsip bentrok.")
                } else {
                    val parent = requireNotNull(file.parentFile)
                    if (file.exists() || (!parent.isDirectory && !parent.mkdirs())) {
                        throw IOException("File arsip bentrok.")
                    }
                    file.outputStream().use { out ->
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            bytes += count
                            if (bytes > MAX_BYTES) throw IOException("Ukuran ekstraksi melampaui 64 MB.")
                            out.write(buffer, 0, count)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        if (entries == 0) throw IOException("Arsip ZIP kosong.")
    }

    private fun allowed(path: String): Boolean {
        if (path.length !in 1..400 || path.any { it == '\\' || it.isISOControl() || it == ':' }) return false
        val parts = path.split('/')
        return parts.none { part ->
            part.isEmpty() || part == "." || part == ".." || part in localDirectories ||
                part == ".env" || (part.startsWith(".env.") && part != ".env.example")
        } && !path.startsWith("bootstrap/cache/")
    }
}
