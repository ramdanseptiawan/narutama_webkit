package id.narutama.webkit

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.AtomicFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant

internal enum class Verdict { PASS, FAIL, UNTESTED }

internal enum class Check(val title: String, val description: String) {
    EXEC("Executable bawaan", "Eksekusi ARM64 dari paket APK dengan UID aplikasi."),
    WRITABLE("Batas eksekusi Android", "Verifikasi kebijakan eksekusi pada folder privat yang dapat ditulis."),
    PTY("PTY & proses anak", "Uji terminal, resize 80×24 → 120×36, dan sinyal dari Ctrl+C."),
    STORAGE("Penyimpanan privat", "Tulis ulang file secara atomik lalu baca kembali isinya."),
    IPV4("Loopback IPv4", "Uji 127.0.0.1, bentrok port, dan penutupan setelah Stop."),
    IPV6("Loopback IPv6", "Uji ::1, bentrok port, dan penutupan setelah Stop."),
    PROOT("PRoot · smoke test Debian", "Uji shell, proses anak, dan symlink dengan fixture Debian ARM64."),
    REACT("React, Express, PostgreSQL & Nginx", "Uji satu origin, CRUD, dan data setelah proses dimulai ulang."),
    LARAVEL("Laravel, PHP-FPM & PostgreSQL", "Memerlukan runtime, dependensi dan uji CRUD di perangkat."),
    HOSTING("Hosting & siklus hidup", "Memerlukan uji LAN, Tailscale, Tunnel, dan layar mati."),
    ;

    val available: Boolean
        get() = when (this) {
            PROOT -> BuildConfig.G0_PROOT_LAB
            REACT -> BuildConfig.G0_REACT_LAB
            LARAVEL -> BuildConfig.G0_LARAVEL_LAB
            else -> ordinal <= IPV6.ordinal
        }
}

internal data class Finding(
    val verdict: Verdict,
    val detail: String,
    val elapsedMs: Long? = null,
)

internal data class Device(
    val model: String,
    val os: String,
    val sdk: Int,
    val target: Int,
    val abis: List<String>,
    val build: String,
    val emulator: Boolean,
    val hardware: String,
    val fingerprint: String,
) {
    companion object {
        fun current(context: Context) = Device(
            "${Build.MANUFACTURER} ${Build.MODEL}",
            Build.VERSION.RELEASE,
            Build.VERSION.SDK_INT,
            context.applicationInfo.targetSdkVersion,
            Build.SUPPORTED_ABIS.toList(),
            "${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE})",
            Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk"),
            Build.HARDWARE,
            Build.FINGERPRINT,
        )
    }
}

internal data class Report(
    val device: Device,
    val recordedAt: String,
    val findings: Map<Check, Finding>,
) {
    fun toJson() = JSONObject().apply {
        put("schema", 1)
        put("recordedAt", recordedAt)
        put("device", JSONObject().apply {
            put("model", device.model)
            put("os", device.os)
            put("sdk", device.sdk)
            put("target", device.target)
            put("abis", JSONArray(device.abis))
            put("build", device.build)
            put("emulator", device.emulator)
            put("hardware", device.hardware)
            put("fingerprint", device.fingerprint)
        })
        put("checks", JSONArray(Check.entries.map { check ->
            val finding = findings[check] ?: Finding(Verdict.UNTESTED, check.description)
            JSONObject().apply {
                put("id", check.name)
                put("verdict", finding.verdict.name)
                put("detail", finding.detail)
                put("elapsedMs", finding.elapsedMs ?: JSONObject.NULL)
            }
        }))
    }

    companion object {
        fun decode(raw: String): Report {
            val json = JSONObject(raw)
            require(json.getInt("schema") == 1)
            val info = json.getJSONObject("device")
            val abis = info.getJSONArray("abis")
            val checks = json.getJSONArray("checks")
            val device = Device(
                info.getString("model"), info.getString("os"), info.getInt("sdk"),
                info.getInt("target"), List(abis.length(), abis::getString),
                info.getString("build"), info.getBoolean("emulator"),
                info.getString("hardware"), info.getString("fingerprint"),
            )
            val findings = buildMap {
                repeat(checks.length()) { index ->
                    val item = checks.getJSONObject(index)
                    put(
                        Check.valueOf(item.getString("id")),
                        Finding(
                            Verdict.valueOf(item.getString("verdict")), item.getString("detail"),
                            if (item.isNull("elapsedMs")) null else item.getLong("elapsedMs"),
                        ),
                    )
                }
            }
            return Report(device, json.getString("recordedAt"), findings)
        }
    }
}

internal data class DiagnosticsState(
    val loading: Boolean = true,
    val running: Boolean = false,
    val current: Check? = null,
    val results: Map<Check, Finding> = emptyMap(),
    val report: Report? = null,
    val message: String? = null,
)

internal class DiagnosticsModel(application: Application) : AndroidViewModel(application) {
    private val store = AtomicFile(File(application.filesDir, "g0-report.json"))
    private val runner = ProbeRunner(application)
    val device = Device.current(application)

    private val mutableState = MutableStateFlow(DiagnosticsState())
    val state = mutableState.asStateFlow()

    fun showMessage(message: String) {
        mutableState.update { it.copy(message = message) }
    }

    init {
        viewModelScope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching { store.readFully().decodeToString() }
            }
            val report = raw.getOrNull()?.let { runCatching { Report.decode(it) }.getOrNull() }
                ?.takeIf { it.device == device }
            mutableState.value = DiagnosticsState(
                loading = false, report = report, results = report?.findings.orEmpty(),
                message = if (raw.isSuccess && report == null) "Jalankan ulang diagnostik untuk build ini." else null,
            )
        }
    }

    fun run() {
        if (state.value.loading || state.value.running) return
        mutableState.value = DiagnosticsState(loading = false, running = true)
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                val results = linkedMapOf<Check, Finding>()
                for (check in Check.entries.filter(Check::available)) {
                    mutableState.update { it.copy(current = check) }
                    val start = SystemClock.elapsedRealtime()
                    val finding = try {
                        runner.run(check)
                    } catch (error: IOException) {
                        Finding(Verdict.FAIL, error.message ?: "Operasi I/O gagal.")
                    }
                    results[check] = finding.copy(elapsedMs = SystemClock.elapsedRealtime() - start)
                    mutableState.update { it.copy(results = results.toMap()) }
                }
                Report(device, Instant.now().toString(), results.toMap())
            }
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = store.startWrite()
                    try {
                        stream.write(report.toJson().toString(2).encodeToByteArray())
                        store.finishWrite(stream)
                    } catch (error: IOException) {
                        store.failWrite(stream)
                        throw error
                    }
                }.isSuccess
            }
            mutableState.value = DiagnosticsState(
                loading = false, results = report.findings, report = report,
                message = if (saved) null else "Laporan gagal disimpan. Ekspor hasil sebelum menutup aplikasi.",
            )
        }
    }

    fun export(uri: Uri, content: String) {
        viewModelScope.launch {
            val exported = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = getApplication<Application>().contentResolver.openOutputStream(uri)
                        ?: throw IOException("Dokumen tujuan tidak dapat ditulis.")
                    stream.use { it.write(content.encodeToByteArray()) }
                }.isSuccess
            }
            mutableState.update {
                it.copy(message = if (exported) "Laporan diekspor." else "Ekspor gagal.")
            }
        }
    }
}
