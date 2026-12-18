package id.narutama.webkit

import android.content.Context
import android.system.ErrnoException
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.ConnectException
import java.util.concurrent.TimeUnit

internal class ProbeRunner(private val context: Context) {
    private val executable = File(context.applicationInfo.nativeLibraryDir, "libnarutama_probe.so")

    fun run(check: Check): Finding = when (check) {
        Check.EXEC -> command("exec").toFinding()
        Check.WRITABLE -> writablePolicy()
        Check.PTY -> command("pty").toFinding()
        Check.STORAGE -> storage()
        Check.IPV4 -> loopback("127.0.0.1", "listen4")
        Check.IPV6 -> loopback("::1", "listen6")
        Check.PROOT -> prootFixture()
        Check.REACT, Check.LARAVEL -> FullstackProbe(context).run(check)
        else -> Finding(Verdict.UNTESTED, check.description)
    }

    private fun start(path: File, vararg args: String) =
        ProcessBuilder(listOf(path.path, android.os.Process.myPid().toString()) + args)
            .directory(context.filesDir)
            .redirectErrorStream(true)
            .start()

    private fun command(vararg args: String): Exit = start(executable, *args).useProcess { process ->
        process.outputStream.close()
        finish(process)
    }

    private fun finish(process: Process): Exit {
        if (!process.waitFor(7, TimeUnit.SECONDS)) throw IOException("Probe berhenti karena batas waktu.")
        val buffer = ByteArray(512)
        val count = process.inputStream.read(buffer).coerceAtLeast(0)
        val detail = buffer.decodeToString(endIndex = count).trim()
        return Exit(process.exitValue(), detail)
    }

    private fun writablePolicy(): Finding {
        val candidate = File.createTempFile("g0-exec-", ".bin", context.filesDir)
        try {
            executable.inputStream().use { input -> candidate.outputStream().use { input.copyTo(it) } }
            if (!candidate.setExecutable(true, true)) throw IOException("chmod pada fixture gagal.")
            return try {
                val result = start(candidate, "exec").useProcess(::finish)
                Finding(Verdict.FAIL, "Folder writable menerima eksekusi. Exit ${result.code}.")
            } catch (error: IOException) {
                val denied = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<ErrnoException>().any { it.errno == OsConstants.EACCES } ||
                    error.message.orEmpty().contains("error=13")
                if (!denied) throw error
                Finding(Verdict.PASS, "execve ditolak dengan EACCES (13).")
            }
        } finally {
            candidate.delete()
        }
    }

    private fun storage(): Finding {
        val folder = File(context.filesDir, "g0-storage")
        if (!folder.mkdir() && !folder.isDirectory) throw IOException("Folder probe tidak dapat dibuat.")
        val path = File(folder, "fixture.txt")
        val file = AtomicFile(path)
        try {
            repeat(2) { revision ->
                val value = "Narutama — revisi ${revision + 1}".encodeToByteArray()
                val output = file.startWrite()
                try {
                    output.write(value)
                    output.fd.sync()
                    file.finishWrite(output)
                } catch (error: IOException) {
                    file.failWrite(output)
                    throw error
                }
                if (!value.contentEquals(file.readFully())) throw IOException("Isi file berubah setelah ditulis.")
            }
            val mib = folder.usableSpace / (1024 * 1024)
            return Finding(Verdict.PASS, "Dua revisi UTF-8 tersimpan. Ruang bebas ${mib} MiB.")
        } finally {
            file.delete()
        }
    }

    private fun loopback(host: String, mode: String): Finding =
        start(executable, mode, "0").useProcess { process ->
            val ready = process.inputStream.bufferedReader().readLine().orEmpty()
            val port = ready.removePrefix("port=").toIntOrNull()
                ?.takeIf { it in 1..65535 } ?: throw IOException("Listener gagal: ${ready.take(240)}")
            val address = InetSocketAddress(InetAddress.getByName(host), port)
            validateReply(address)
            val duplicate = command(mode, port.toString())
            if (duplicate.code != 3 || duplicate.detail != "address_in_use") {
                throw IOException("Port aktif tidak menolak listener kedua. Exit ${duplicate.code}.")
            }
            validateReply(address)

            process.outputStream.close()
            if (!process.waitFor(2, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw IOException("Listener gagal berhenti setelah kanal kontrol ditutup.")
            }
            try {
                Socket().use { it.connect(address, 1000) }
                throw IOException("Port masih menerima koneksi setelah Stop.")
            } catch (_: ConnectException) {
                Finding(Verdict.PASS, "Port ${port}: koneksi lokal berhasil, bentrok ditolak, port tertutup.")
            }
        }

    private fun validateReply(address: InetSocketAddress) {
        Socket().use { socket ->
            socket.connect(address, 1000)
            socket.soTimeout = 1000
            if (socket.getInputStream().bufferedReader().readLine() != "narutama-loopback") {
                throw IOException("Respons loopback tidak sesuai.")
            }
        }
    }

    private fun prootFixture(): Finding {
        val libraries = File(context.applicationInfo.nativeLibraryDir)
        val root = File(context.filesDir, "g0-proot-fixture")
        val bin = File(root, "bin")
        if (root.exists() && !root.deleteRecursively()) throw IOException("Fixture lama tidak dapat dibersihkan.")
        if (!bin.mkdirs()) throw IOException("Folder fixture PRoot gagal dibuat.")
        try {
            val busybox = File(bin, "busybox")
            context.assets.open("g0/busybox").use { input ->
                busybox.outputStream().use { output -> input.copyTo(output) }
            }
            if (!busybox.setExecutable(true, true)) throw IOException("Izin fixture PRoot gagal disiapkan.")

            val commands = """
                set -eu
                /bin/busybox true
                /bin/busybox ln -s busybox /bin/true
                /bin/true
                printf 'shell=ok child=ok symlink=ok\n'
            """.trimIndent()
            val process = ProcessBuilder(
                File(libraries, "libnarutama_proot.so").path, "--kill-on-exit",
                "-r", root.path, "-w", "/", "/bin/busybox", "sh", "-c", commands,
            ).directory(context.filesDir).redirectErrorStream(true).apply {
                environment().clear()
                environment()["PATH"] = "/bin"
                environment()["LD_LIBRARY_PATH"] = libraries.path
                environment()["PROOT_LOADER"] = File(libraries, "libnarutama_proot_loader.so").path
                environment()["PROOT_TMP_DIR"] = root.path
            }.start()
            return process.useProcess {
                it.outputStream.close()
                val result = finish(it)
                if (result.code == 0 && !result.detail.contains("shell=ok child=ok symlink=ok")) {
                    Finding(Verdict.FAIL, "Shell berhenti tanpa menghasilkan penanda fixture.")
                } else result.toFinding()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private inline fun <T> Process.useProcess(action: (Process) -> T): T {
        try {
            return action(this)
        } finally {
            if (isAlive) {
                destroyForcibly()
                waitFor(2, TimeUnit.SECONDS)
            }
            inputStream.close()
            outputStream.close()
            errorStream.close()
        }
    }

    private data class Exit(val code: Int, val detail: String) {
        fun toFinding() = Finding(
            if (code == 0) Verdict.PASS else Verdict.FAIL,
            "Exit ${code} · ${detail.ifEmpty { "Tanpa keluaran." }}",
        )
    }
}
