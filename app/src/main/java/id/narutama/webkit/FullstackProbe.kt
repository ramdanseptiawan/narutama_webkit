package id.narutama.webkit

import android.content.Context
import android.system.Os
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Comparator
import java.util.concurrent.TimeUnit

internal class FullstackProbe(private val context: Context) {
    fun run(check: Check): Finding {
        val fixture = when (check) {
            Check.REACT -> Fixture(
                "/opt/narutama", "fullstack=ok gateway=ok persistence=ok",
                "Gateway Nginx, CRUD dan persistensi PostgreSQL lulus.",
            )
            Check.LARAVEL -> Fixture(
                "/opt/narutama-laravel", "laravel=ok fastcgi=ok persistence=ok",
                "PHP-FPM melalui Nginx, CRUD dan persistensi PostgreSQL lulus.",
            )
            else -> error("No fullstack lab fixture for $check")
        }
        val session = Files.createTempDirectory(context.cacheDir.toPath(), "g0-web-").toFile()
        try {
            val archive = File(session, "fixture.tar.gz")
            val root = File(session, "root")
            val log = File(session, "probe.log")
            if (!root.mkdir()) throw IOException("Folder rootfs gagal dibuat.")
            stageArchive(archive)
            invoke(
                ProcessBuilder("/system/bin/tar", "--restrict", "-xzof", archive.path, "-C", root.path),
                log, timeout = 90,
            )
            archive.delete()
            val user = Os.getuid()
            val group = Os.getgid()
            File(root, "etc/passwd").appendText("narutama:x:$user:$group:Narutama:/tmp:/bin/sh\n")
            File(root, "etc/group").appendText("narutama:x:$group:\n")
            for (name in listOf("dev", "proc")) File(root, name).mkdir()
            val sharedMemory = File(session, "shm")
            if (!sharedMemory.mkdir()) throw IOException("Folder IPC gagal dibuat.")
            val lib = File(context.applicationInfo.nativeLibraryDir)
            val runner = ProcessBuilder(
                File(lib, "libnarutama_proot.so").path,
                "--kill-on-exit", "--sysvipc", "-r", root.path, "-w", fixture.directory,
                "-b", "/dev", "-b", "/proc", "-b", "${sharedMemory.path}:/dev/shm",
                "/bin/sh", "${fixture.directory}/qa/smoke.sh",
            ).apply {
                directory(session)
                environment().clear()
                environment()["PATH"] = "/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
                environment()["HOME"] = "/tmp"
                environment()["LD_LIBRARY_PATH"] = lib.path
                environment()["PROOT_LOADER"] = File(lib, "libnarutama_proot_loader.so").path
                environment()["PROOT_TMP_DIR"] = session.path
                environment()["PROOT_DONT_SHARE_LIBANDROID_SHMEM"] = "1"
            }
            invoke(runner, log, timeout = 180)
            if (log.useLines { lines -> lines.none { it == fixture.successMarker } }) {
                throw IOException("Probe berhenti tanpa penanda CRUD dan pemulihan.")
            }
            return Finding(Verdict.PASS, fixture.summary)
        } finally {
            Files.walk(session.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
            }
        }
    }

    private data class Fixture(val directory: String, val successMarker: String, val summary: String)

    private fun stageArchive(target: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        val expected = context.assets.open("g0/react-rootfs.json").bufferedReader().use {
            JSONObject(it.readText()).getString("sha256")
        }
        context.assets.open("g0/react-rootfs.g0archive").use { input ->
            DigestInputStream(input, digest).use { checked ->
                target.outputStream().use(checked::copyTo)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != expected) throw IOException("SHA-256 rootfs tidak cocok.")
    }

    private fun invoke(command: ProcessBuilder, log: File, timeout: Long) {
        val process = command.redirectErrorStream(true).redirectOutput(log).start()
        try {
            process.outputStream.close()
            if (!process.waitFor(timeout, TimeUnit.SECONDS)) throw IOException("Probe melewati batas waktu.")
            if (process.exitValue() != 0) {
                val tail = log.useLines { it.fold(ArrayDeque<String>()) { lines, line ->
                    if (lines.size == 8) lines.removeFirst()
                    lines.addLast(line.take(240))
                    lines
                }.joinToString("\n") }
                throw IOException("Exit ${process.exitValue()} · $tail")
            }
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor(3, TimeUnit.SECONDS)
            }
        }
    }
}
