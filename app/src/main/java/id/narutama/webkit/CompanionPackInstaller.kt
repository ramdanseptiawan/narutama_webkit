package id.narutama.webkit

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.android.apksig.ApkSigner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal enum class PackStage {
    IDLE,
    DOWNLOADING,
    VERIFYING,
    EXTRACTING,
    PACKAGING,
    SIGNING,
    AWAITING_INSTALL,
    INSTALLED,
    ERROR,
}

internal data class PackTaskState(
    val stage: PackStage = PackStage.IDLE,
    /** 0f..1f when determinate (e.g. downloading), null when indeterminate. */
    val progress: Float? = null,
    val detail: String = "",
    val error: String? = null,
    val pendingConfirmIntent: Intent? = null,
) {
    val isBusy: Boolean
        get() = stage in setOf(
            PackStage.DOWNLOADING,
            PackStage.VERIFYING,
            PackStage.EXTRACTING,
            PackStage.PACKAGING,
            PackStage.SIGNING,
            PackStage.AWAITING_INSTALL,
        )
}

/**
 * Manifest-registered receiver for Android [PackageInstaller] session results.
 */
class CompanionInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val agentId = intent.getStringExtra(CompanionPackInstaller.EXTRA_AGENT_ID) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val confirmIntent = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && confirmIntent != null) {
            val launch = Intent(confirmIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            CompanionPackInstaller.dispatchResult(agentId, status, message, launch)
            runCatching { context.startActivity(launch) }
                .onFailure { Log.w(TAG, "Gagal membuka dialog installer secara otomatis", it) }
            return
        }

        CompanionPackInstaller.dispatchResult(agentId, status, message, null)
    }

    companion object {
        private const val TAG = "NarutamaPackReceiver"
    }
}

/**
 * On-device companion APK builder & installer (Opsi 1):
 * 1. Streams the pinned upstream binary/tarball over HTTPS.
 * 2. Verifies SHA-256 against the pinned digest.
 * 3. Extracts required ARM64 ELF binaries (if .tar.gz) & verifies 16 KB LOAD alignment.
 * 4. Packages them into a 16 KB-aligned uncompressed APK with a pre-compiled binary manifest.
 * 5. Signs the APK locally with APK Signature Scheme v2 + v3 via Android Keystore & apksig.
 * 6. Commits the APK to Android's [PackageInstaller] so the OS installs & extracts it into
 *    read-only nativeLibraryDir (100% compliant with SELinux W^X on Android 10–17).
 */
internal class CompanionPackInstaller(
    private val appContext: Context,
    private val onInventoryChanged: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<CliAgent, Job>()
    private val mutableTasks = MutableStateFlow<Map<CliAgent, PackTaskState>>(emptyMap())
    val tasks: StateFlow<Map<CliAgent, PackTaskState>> = mutableTasks.asStateFlow()

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addInterceptor { chain ->
            val req = chain.request()
            if (!req.url.isHttps) {
                throw SecurityException("Unduhan AI CLI hanya diizinkan melalui HTTPS.")
            }
            chain.proceed(req)
        }
        .build()

    init {
        listeners.add(::handleInstallStatus)
    }

    fun dispose() {
        listeners.remove(::handleInstallStatus)
        jobs.values.forEach { it.cancel() }
        jobs.clear()
    }

    fun canRequestInstalls(): Boolean = appContext.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun requestUninstall(context: Context, agent: CliAgent) {
        val spec = CompanionPackVerifier.specFor(agent) ?: return
        val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:${spec.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        clearTask(agent)
    }

    fun clearTask(agent: CliAgent) {
        mutableTasks.update { it - agent }
    }

    fun cancel(agent: CliAgent) {
        jobs.remove(agent)?.cancel()
        runCatching { workDir(agent).deleteRecursively() }
        clearTask(agent)
    }

    fun startInstall(agent: CliAgent) {
        val spec = CompanionPackVerifier.specFor(agent) ?: return
        if (jobs[agent]?.isActive == true) return
        if (!canRequestInstalls()) {
            update(agent, PackTaskState(
                stage = PackStage.ERROR,
                error = "Aktifkan izin \"Install unknown apps\" untuk Narutama Web DevKit terlebih dahulu.",
            ))
            return
        }

        val job = scope.launch {
            val dir = workDir(agent)
            try {
                dir.deleteRecursively()
                dir.mkdirs()

                val usable = appContext.cacheDir.usableSpace
                if (usable < spec.requiredFreeBytes) {
                    val needMb = (spec.requiredFreeBytes / MIB).toInt()
                    val haveMb = (usable / MIB).toInt()
                    error("Ruang penyimpanan sementara tidak cukup (butuh ~${needMb} MB, tersedia ${haveMb} MB).")
                }

                // 1. Download & hash
                val downloaded = File(dir, "upstream.part")
                val actualSha = downloadWithSha256(spec, downloaded)

                // 2. Verify SHA-256
                update(agent, PackTaskState(PackStage.VERIFYING, detail = "Memverifikasi SHA-256…"))
                if (!actualSha.equals(spec.downloadSha256, ignoreCase = true)) {
                    error("Checksum SHA-256 tidak cocok! Unduhan dibatalkan demi keamanan.")
                }

                // 3. Extract ELF binaries (or move raw binary) & verify 16 KB alignment
                val extractedDir = File(dir, "extracted").apply { mkdirs() }
                val stagedLibs = LinkedHashMap<String, File>()
                if (spec.isTarGz) {
                    update(agent, PackTaskState(PackStage.EXTRACTING, detail = "Mengekstrak arsip .tar.gz…"))
                    extractTarGzEntries(spec, downloaded, extractedDir, stagedLibs)
                } else {
                    val entry = spec.entries.single()
                    val target = File(extractedDir, entry.libFileName)
                    if (!downloaded.renameTo(target)) {
                        downloaded.copyTo(target, overwrite = true)
                    }
                    stagedLibs[entry.libFileName] = target
                }
                downloaded.delete()

                for ((name, file) in stagedLibs) {
                    update(agent, PackTaskState(PackStage.VERIFYING, detail = "Memeriksa ELF 16 KB: $name"))
                    verifyElf16Kb(file)
                }

                // 4. Build 16 KB-aligned unsigned APK
                val unsignedApk = File(dir, "unsigned.apk")
                val manifestBytes = appContext.assets.open(spec.manifestAsset).use { it.readBytes() }
                buildAlignedApk(agent, manifestBytes, stagedLibs, unsignedApk)
                extractedDir.deleteRecursively()

                // 5. Sign APK locally with Android Keystore + apksig (v2 + v3)
                update(agent, PackTaskState(PackStage.SIGNING, detail = "Menandatangani APK di perangkat…"))
                val signing = CompanionPackKeyStore.getOrCreate()
                val signedApk = File(dir, "signed.apk")
                val signerConfig = ApkSigner.SignerConfig.Builder(
                    "narutama",
                    signing.privateKey,
                    listOf(signing.certificate),
                ).build()
                ApkSigner.Builder(listOf(signerConfig))
                    .setInputApk(unsignedApk)
                    .setOutputApk(signedApk)
                    .setV1SigningEnabled(false)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .setMinSdkVersion(29)
                    .build()
                    .sign()
                unsignedApk.delete()

                // 6. Commit to PackageInstaller
                update(agent, PackTaskState(PackStage.AWAITING_INSTALL, detail = "Menyiapkan installer Android…"))
                commitToPackageInstaller(spec, signedApk)
                signedApk.delete()
                dir.deleteRecursively()

                update(agent, PackTaskState(
                    stage = PackStage.AWAITING_INSTALL,
                    detail = "Menunggu konfirmasi popup Install Android…",
                ))
            } catch (cancelled: CancellationException) {
                dir.deleteRecursively()
                clearTask(agent)
                throw cancelled
            } catch (failure: Throwable) {
                Log.e(TAG, "Gagal memasang companion pack ${spec.packageName}", failure)
                dir.deleteRecursively()
                update(agent, PackTaskState(
                    stage = PackStage.ERROR,
                    error = failure.message?.takeIf(String::isNotBlank) ?: failure.javaClass.simpleName,
                ))
            } finally {
                jobs.remove(agent)
            }
        }
        jobs[agent] = job
    }

    private fun handleInstallStatus(agentId: String, status: Int, message: String, confirm: Intent?) {
        val agent = CliAgent.entries.firstOrNull { it.id == agentId } ?: return
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                update(agent, PackTaskState(
                    stage = PackStage.AWAITING_INSTALL,
                    detail = "Ketuk Install pada dialog Android.",
                    pendingConfirmIntent = confirm,
                ))
            }
            PackageInstaller.STATUS_SUCCESS -> {
                update(agent, PackTaskState(stage = PackStage.INSTALLED, detail = "Terpasang!"))
                onInventoryChanged()
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                clearTask(agent)
                onInventoryChanged()
            }
            else -> {
                val reason = message.ifBlank { "Kode status installer: $status" }
                update(agent, PackTaskState(stage = PackStage.ERROR, error = "Instalasi gagal: $reason"))
                onInventoryChanged()
            }
        }
    }

    private suspend fun downloadWithSha256(spec: CompanionPackSpec, destination: File): String {
        val request = Request.Builder()
            .url(spec.downloadUrl)
            .header("User-Agent", "Narutama-Web-DevKit/1.0")
            .build()
        val call = http.newCall(request)
        val job = currentCoroutineContext()[Job]
        val handle = job?.invokeOnCompletion { if (it != null) call.cancel() }
        try {
            update(spec.agent, PackTaskState(PackStage.DOWNLOADING, progress = 0f, detail = "Menghubungkan ke upstream…"))
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    error("Unduhan gagal (HTTP ${response.code}).")
                }
                val body = response.body ?: error("Respons server kosong.")
                val total = body.contentLength().takeIf { it > 0L }
                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(BUFFER_SIZE)
                var downloaded = 0L
                var lastEmit = 0L
                body.byteStream().use { input ->
                    BufferedOutputStream(destination.outputStream(), BUFFER_SIZE).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buf)
                            if (read < 0) break
                            if (read == 0) continue
                            output.write(buf, 0, read)
                            digest.update(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 200L) {
                                lastEmit = now
                                val progress = total?.let { (downloaded.toFloat() / it).coerceIn(0f, 1f) }
                                val dlMb = downloaded / MIB
                                val detail = if (total != null) {
                                    "Mengunduh… $dlMb MB / ${total / MIB} MB"
                                } else {
                                    "Mengunduh… $dlMb MB"
                                }
                                update(spec.agent, PackTaskState(PackStage.DOWNLOADING, progress, detail))
                            }
                        }
                    }
                }
                return digest.digest().joinToString("") { "%02x".format(it) }
            }
        } finally {
            handle?.dispose()
        }
    }

    private suspend fun extractTarGzEntries(
        spec: CompanionPackSpec,
        archive: File,
        extractedDir: File,
        outLibs: MutableMap<String, File>,
    ) {
        val wanted = spec.entries.associateBy { normalizeTarPath(it.archiveEntry!!) }
        val header = ByteArray(512)
        val buf = ByteArray(BUFFER_SIZE)
        var pendingLongName: String? = null

        GZIPInputStream(BufferedInputStream(archive.inputStream(), BUFFER_SIZE), BUFFER_SIZE).use { tar ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val headerRead = readFullyOrEof(tar, header)
                if (headerRead == 0 || header.all { it == 0.toByte() }) break
                if (headerRead < 512) throw EOFException("Header tar terpotong.")

                val typeFlag = header[156].toInt().toChar()
                val size = parseTarOctal(header, 124, 12)
                val rawName = pendingLongName ?: readTarName(header)
                pendingLongName = null

                if (typeFlag == 'L') {
                    val nameBytes = ByteArray(size.toInt())
                    readFullyStrict(tar, nameBytes)
                    pendingLongName = nameBytes.decodeToString().trimEnd('\u0000')
                    skipTarPadding(tar, size)
                    continue
                }

                val isRegular = typeFlag == '0' || typeFlag == '\u0000'
                val normalized = normalizeTarPath(rawName)
                val targetEntry = if (isRegular) wanted[normalized] else null

                if (targetEntry != null) {
                    val outFile = File(extractedDir, targetEntry.libFileName)
                    var remaining = size
                    BufferedOutputStream(outFile.outputStream(), BUFFER_SIZE).use { output ->
                        while (remaining > 0L) {
                            currentCoroutineContext().ensureActive()
                            val chunk = minOf(remaining, buf.size.toLong()).toInt()
                            val read = tar.read(buf, 0, chunk)
                            if (read < 0) throw EOFException("Isi tar terpotong untuk $rawName.")
                            output.write(buf, 0, read)
                            remaining -= read
                        }
                    }
                    outLibs[targetEntry.libFileName] = outFile
                } else {
                    skipFully(tar, size)
                }
                skipTarPadding(tar, size)

                if (outLibs.size == wanted.size) break
            }
        }

        val missing = wanted.values.filter { it.libFileName !in outLibs }
        if (missing.isNotEmpty()) {
            error("Binary tidak ditemukan dalam arsip: ${missing.joinToString { it.libFileName }}")
        }
    }

    private suspend fun buildAlignedApk(
        agent: CliAgent,
        manifestBytes: ByteArray,
        stagedLibs: Map<String, File>,
        outputApk: File,
    ) {
        update(agent, PackTaskState(PackStage.PACKAGING, detail = "Membuat APK 16 KB aligned…"))
        val counting = CountingOutputStream(BufferedOutputStream(outputApk.outputStream(), BUFFER_SIZE))
        ZipOutputStream(counting).use { zos ->
            zos.setLevel(0)
            // 1. AndroidManifest.xml (4-byte aligned, STORED)
            writeStoredAlignedBytes(zos, counting, "AndroidManifest.xml", manifestBytes, alignment = 4)

            // 2. lib/arm64-v8a/*.so (16 KB aligned, STORED)
            val totalFiles = stagedLibs.size
            stagedLibs.entries.forEachIndexed { idx, (libName, file) ->
                currentCoroutineContext().ensureActive()
                update(agent, PackTaskState(
                    stage = PackStage.PACKAGING,
                    progress = idx.toFloat() / totalFiles,
                    detail = "Memaketkan $libName (${file.length() / MIB} MB)…",
                ))
                val entryName = "lib/arm64-v8a/$libName"
                val crc = computeCrc32(file)
                writeStoredAlignedFile(zos, counting, entryName, file, crc, alignment = PAGE_SIZE)
                file.delete()
            }
        }
    }

    private fun writeStoredAlignedBytes(
        zos: ZipOutputStream,
        counting: CountingOutputStream,
        name: String,
        bytes: ByteArray,
        alignment: Int,
    ) {
        val crc = CRC32().apply { update(bytes) }.value
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc
            time = 0L
            extra = alignmentPadding(counting.count, name.toByteArray(Charsets.UTF_8).size, alignment)
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private suspend fun writeStoredAlignedFile(
        zos: ZipOutputStream,
        counting: CountingOutputStream,
        name: String,
        file: File,
        crc: Long,
        alignment: Int,
    ) {
        val length = file.length()
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = length
            compressedSize = length
            this.crc = crc
            time = 0L
            extra = alignmentPadding(counting.count, name.toByteArray(Charsets.UTF_8).size, alignment)
        }
        zos.putNextEntry(entry)
        val buf = ByteArray(BUFFER_SIZE)
        BufferedInputStream(file.inputStream(), BUFFER_SIZE).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buf)
                if (read < 0) break
                zos.write(buf, 0, read)
            }
        }
        zos.closeEntry()
    }

    private fun alignmentPadding(currentOffset: Long, nameByteLen: Int, alignment: Int): ByteArray? {
        val dataStart = currentOffset + 30L + nameByteLen
        val remainder = (dataStart % alignment).toInt()
        val pad = if (remainder == 0) 0 else alignment - remainder
        return if (pad > 0) ByteArray(pad) else null
    }

    private suspend fun computeCrc32(file: File): Long {
        val crc = CRC32()
        val buf = ByteArray(BUFFER_SIZE)
        BufferedInputStream(file.inputStream(), BUFFER_SIZE).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buf)
                if (read < 0) break
                crc.update(buf, 0, read)
            }
        }
        return crc.value
    }

    private fun verifyElf16Kb(file: File) {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 64) error("${file.name}: file terlalu kecil untuk ELF ARM64.")
            val ehdr = ByteArray(64)
            raf.readFully(ehdr)
            if (ehdr[0] != 0x7f.toByte() || ehdr[1] != 'E'.code.toByte() ||
                ehdr[2] != 'L'.code.toByte() || ehdr[3] != 'F'.code.toByte() ||
                ehdr[4] != 2.toByte() || ehdr[5] != 1.toByte()
            ) {
                error("${file.name}: bukan ELF 64-bit little-endian.")
            }
            val headerBuf = ByteBuffer.wrap(ehdr).order(ByteOrder.LITTLE_ENDIAN)
            val machine = headerBuf.getShort(18).toInt() and 0xFFFF
            if (machine != 183) error("${file.name}: bukan arsitektur ARM64 (e_machine=$machine).")
            val phoff = headerBuf.getLong(32)
            val phentsize = headerBuf.getShort(54).toInt() and 0xFFFF
            val phnum = headerBuf.getShort(56).toInt() and 0xFFFF
            val phdr = ByteArray(phentsize)
            var loads = 0
            for (i in 0 until phnum) {
                raf.seek(phoff + i.toLong() * phentsize)
                raf.readFully(phdr)
                val pBuf = ByteBuffer.wrap(phdr).order(ByteOrder.LITTLE_ENDIAN)
                val type = pBuf.getInt(0)
                if (type == 1) {
                    loads++
                    val offset = pBuf.getLong(8)
                    val vaddr = pBuf.getLong(16)
                    val align = pBuf.getLong(48)
                    if (align < PAGE_SIZE || (offset - vaddr) % PAGE_SIZE != 0L) {
                        error("${file.name}: segmen PT_LOAD tidak 16 KB aligned.")
                    }
                }
            }
            if (loads == 0) error("${file.name}: tidak memiliki segmen PT_LOAD.")
        }
    }

    private suspend fun commitToPackageInstaller(spec: CompanionPackSpec, signedApk: File) {
        val installer = appContext.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(spec.packageName)
            setSize(signedApk.length())
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        var committed = false
        installer.openSession(sessionId).use { session ->
            try {
                session.openWrite("base.apk", 0L, signedApk.length()).use { out ->
                    val buf = ByteArray(BUFFER_SIZE)
                    BufferedInputStream(signedApk.inputStream(), BUFFER_SIZE).use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                        }
                    }
                    session.fsync(out)
                }
                val callbackIntent = Intent(appContext, CompanionInstallReceiver::class.java).apply {
                    action = "$ACTION_INSTALL_PREFIX.${spec.agent.id}"
                    putExtra(EXTRA_AGENT_ID, spec.agent.id)
                    putExtra(EXTRA_PACKAGE_NAME, spec.packageName)
                }
                val pending = PendingIntent.getBroadcast(
                    appContext,
                    spec.agent.ordinal + 4100,
                    callbackIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pending.intentSender)
                committed = true
            } finally {
                if (!committed) session.abandon()
            }
        }
    }

    private fun workDir(agent: CliAgent): File = File(appContext.cacheDir, "agent-pack-work/${agent.id}")

    private fun update(agent: CliAgent, state: PackTaskState) {
        mutableTasks.update { it + (agent to state) }
    }

    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var count: Long = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }
    }

    companion object {
        private const val TAG = "NarutamaPackInstaller"
        private const val MIB = 1024L * 1024L
        private const val PAGE_SIZE = 16 * 1024
        private const val BUFFER_SIZE = 256 * 1024
        private const val ACTION_INSTALL_PREFIX = "id.narutama.webkit.action.COMPANION_INSTALL"
        const val EXTRA_AGENT_ID = "agent_id"
        const val EXTRA_PACKAGE_NAME = "package_name"

        private val listeners = ConcurrentHashMap.newKeySet<(String, Int, String, Intent?) -> Unit>()

        fun dispatchResult(agentId: String, status: Int, message: String, confirm: Intent?) {
            listeners.forEach { it(agentId, status, message, confirm) }
        }

        private fun normalizeTarPath(path: String): String =
            path.removePrefix("./").trimStart('/')

        private fun readTarName(header: ByteArray): String {
            val name = cString(header, 0, 100)
            val prefix = cString(header, 345, 155)
            return if (prefix.isNotEmpty()) "$prefix/$name" else name
        }

        private fun cString(bytes: ByteArray, offset: Int, maxLen: Int): String {
            var end = offset
            val limit = offset + maxLen
            while (end < limit && bytes[end] != 0.toByte()) end++
            return bytes.copyOfRange(offset, end).decodeToString()
        }

        private fun parseTarOctal(bytes: ByteArray, offset: Int, length: Int): Long {
            val raw = cString(bytes, offset, length).trim()
            if (raw.isEmpty()) return 0L
            return raw.toLong(8)
        }

        private fun readFullyOrEof(input: InputStream, dst: ByteArray): Int {
            var total = 0
            while (total < dst.size) {
                val read = input.read(dst, total, dst.size - total)
                if (read < 0) return total
                total += read
            }
            return total
        }

        private fun readFullyStrict(input: InputStream, dst: ByteArray) {
            if (readFullyOrEof(input, dst) != dst.size) throw EOFException("Stream tar terpotong.")
        }

        private fun skipFully(input: InputStream, count: Long) {
            var remaining = count
            val scratch = ByteArray(8192)
            while (remaining > 0L) {
                val skipped = input.skip(remaining)
                if (skipped > 0L) {
                    remaining -= skipped
                } else {
                    val read = input.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                    if (read < 0) throw EOFException("Stream tar terpotong saat skip.")
                    remaining -= read
                }
            }
        }

        private fun skipTarPadding(input: InputStream, size: Long) {
            val rem = (size % 512L)
            if (rem != 0L) skipFully(input, 512L - rem)
        }
    }
}
