package id.narutama.webkit

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

internal enum class HostingMode(val label: String) {
    LAN("LAN"), TAILSCALE("Tailscale"), CLOUDFLARE("Cloudflare Access")
}

internal data class HostingNetwork(val network: Network, val ip: Inet4Address)
internal data class CloudflareInput(val hostname: String, val team: String, val audience: String,
    val identities: List<String>, val token: String, val minutes: Int)

internal data class HostingState(
    val mode: HostingMode? = null,
    val building: Boolean = false,
    val ip: String? = null,
    val port: Int? = null,
    val url: String? = null,
    val testUrl: String? = null,
    val testedAt: Long? = null,
    val deadline: Long? = null,
    val note: String? = null,
) {
    val active get() = mode != null
    val hostPort get() = if (ip != null && port != null) "$ip:$port" else null
}

internal class HostingModel(private val app: Application) : AndroidViewModel(app) {
    private val runtime = WorkspaceRuntime(app)
    private val store = ProjectStore(app)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val mutable = MutableStateFlow(HostingState())
    val state = mutable.asStateFlow()
    @Volatile private var process: Process? = null
    @Volatile private var cancelled = false

    fun network(mode: HostingMode): HostingNetwork? {
        val transports = when (mode) {
            HostingMode.LAN -> setOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET)
            HostingMode.TAILSCALE -> setOf(NetworkCapabilities.TRANSPORT_VPN)
            else -> return null
        }
        return connectivity.allNetworks.asSequence().flatMap { net ->
            val caps = connectivity.getNetworkCapabilities(net) ?: return@flatMap emptySequence()
            if (transports.none(caps::hasTransport)) return@flatMap emptySequence()
            connectivity.getLinkProperties(net)?.linkAddresses.orEmpty().asSequence().mapNotNull { link ->
                val address = link.address as? Inet4Address ?: return@mapNotNull null
                val first = address.address[0].toInt() and 255
                val second = address.address[1].toInt() and 255
                val valid = if (mode == HostingMode.LAN) address.isSiteLocalAddress
                    else first == 100 && second in 64..127
                if (valid) HostingNetwork(net, address) else null
            }
        }.firstOrNull()
    }

    fun start(project: WebProject, mode: HostingMode, upstreamUrl: String?, cloud: CloudflareInput? = null) {
        if (state.value.active) return
        val upstreamPort = upstreamUrl?.let { raw ->
            runCatching { Uri.parse(raw) }.getOrNull()
                ?.takeIf { it.scheme == "http" && it.host == "127.0.0.1" && it.port in 1..65535 }
                ?.port
        }
        if (upstreamPort == null) {
            mutable.value = HostingState(note = "Jalankan proyek (Run) terlebih dahulu sebelum berbagi.")
            return
        }
        val iface = network(mode)
        if (mode != HostingMode.CLOUDFLARE && iface == null) {
            mutable.value = HostingState(note = "Alamat ${mode.label} belum tersedia. Sambungkan jaringan lalu coba lagi.")
            return
        }
        if (mode == HostingMode.CLOUDFLARE && (!BuildConfig.DEMO_CONNECTOR || cloud == null || !validCloud(cloud))) {
            mutable.value = HostingState(note = "Hostname, Access AUD, daftar email, atau token connector belum valid.")
            return
        }
        cancelled = false
        mutable.value = HostingState(
            mode = mode,
            building = true,
            ip = iface?.ip?.hostAddress,
            note = "Membuka proxy ${mode.label} ke server lokal…",
        )
        HostingNotification.onStopRequested = ::stop
        try {
            app.startForegroundService(Intent(app, HostingNotification::class.java))
        } catch (_: IllegalStateException) {
            mutable.value = HostingState(note = "Buka aplikasi saat memulai hosting.")
            HostingNotification.onStopRequested = null
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            var temporary: File? = null
            try {
                val root = runtime.prepare()
                val source = store.source(project)
                val session = Files.createTempDirectory(app.cacheDir.toPath(), "share-").toFile()
                temporary = session
                val includeCloudflared = mode == HostingMode.CLOUDFLARE
                copyAssets("hosting", File(session, "hosting")) { name ->
                    name != "go.g0archive" && (includeCloudflared || name != "cloudflared.g0archive")
                }
                if (cancelled) return@launch
                val bindings = listOf("-b", "${session.path}:/narutama")
                if (iface != null && network(mode) != iface) throw IOException("Jaringan berubah saat menyiapkan proxy.")
                val code = UUID.randomUUID().toString().replace("-", "")
                val ip = iface?.ip?.hostAddress.orEmpty()
                val port = if (iface == null) 8787 else ServerSocket(0, 1, iface.ip).use { it.localPort }
                val config = JSONObject()
                    .put("mode", mode.name.lowercase())
                    .put("address", ip)
                    .put("port", port)
                    .put("upstreamPort", upstreamPort)
                    .put("code", code)
                var processBindings = bindings
                if (cloud != null) {
                    config.put("hostname", cloud.hostname).put("team", cloud.team).put("audience", cloud.audience)
                        .put("identities", JSONArray(cloud.identities)).put("ttlMinutes", cloud.minutes)
                    val connector = File(session, "cloudflared")
                    File(session, "hosting/cloudflared.g0archive").renameTo(connector)
                    val digest = connector.inputStream().use { input ->
                        val md = MessageDigest.getInstance("SHA-256")
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val size = input.read(buffer)
                            if (size < 0) break
                            md.update(buffer, 0, size)
                        }
                        md.digest().joinToString("") { "%02x".format(it) }
                    }
                    require(digest == "4dcab96c353485a9b7f3919c2762f2875560553469460c821a696b6f16e2d947") {
                        "Hash connector Cloudflare tidak cocok."
                    }
                    connector.setExecutable(true, true)
                    val dns = connectivity.activeNetwork?.let { connectivity.getLinkProperties(it)?.dnsServers }.orEmpty()
                    if (dns.isNotEmpty()) {
                        val resolv = File(session, "resolv.conf").apply {
                            writeText(dns.joinToString("\n", postfix = "\n") { "nameserver ${it.hostAddress?.substringBefore('%')}" })
                        }
                        processBindings = bindings + listOf("-b", "${resolv.path}:/etc/resolv.conf")
                    }
                }
                File(session, "share.json").writeText(config.toString())
                val server = runtime.guest(root, source, session, processBindings, "node", "/narutama/hosting/android-entry.mjs").start()
                process = server
                if (cancelled) server.outputStream.close()
                else if (cloud != null) {
                    server.outputStream.write((cloud.token + "\n").encodeToByteArray())
                    server.outputStream.flush()
                }
                val expires = android.os.SystemClock.elapsedRealtime() + (cloud?.minutes ?: 30) * 60_000L
                launch {
                    delay(15_000)
                    if (!cancelled && process === server && state.value.building) {
                        mutable.update { it.copy(note = "Listener hosting gagal menjadi siap.") }
                        server.destroy()
                    }
                }
                launch {
                    while (server.isAlive && !cancelled) {
                        delay(1000)
                        if (android.os.SystemClock.elapsedRealtime() >= expires ||
                            (iface != null && network(mode) != iface)) {
                            if (!cancelled) {
                                mutable.update { it.copy(note = "Sesi berakhir atau alamat jaringan berubah.") }
                                stop()
                            }
                            break
                        }
                    }
                }
                var errorLine: String? = null
                server.inputStream.bufferedReader().useLines { lines -> lines.forEach { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) Log.d("HostingModel", trimmed.take(240))
                    if (trimmed == "share=ready" && !cancelled) {
                        val address = "http://$ip:$port"
                        val summary = "Sudah bisa diakses di $ip:$port"
                        runCatching {
                            app.startService(
                                Intent(app, HostingNotification::class.java)
                                    .putExtra(HostingNotification.EXTRA_TEXT, summary),
                            )
                        }
                        mutable.update {
                            it.copy(
                                building = false,
                                ip = ip,
                                port = port,
                                url = address,
                                testUrl = "$address/verify/$code",
                                deadline = expires,
                                note = summary,
                            )
                        }
                    } else if (trimmed == "connector=start" && !cancelled) {
                        val host = cloud?.hostname.orEmpty()
                        val summary = "Connector dimulai. Akses di https://$host"
                        runCatching {
                            app.startService(
                                Intent(app, HostingNotification::class.java)
                                    .putExtra(HostingNotification.EXTRA_TEXT, summary),
                            )
                        }
                        mutable.update {
                            it.copy(
                                building = false,
                                url = "https://$host",
                                deadline = expires,
                                note = "Connector dimulai. Verifikasi URL dan Access dari perangkat klien.",
                            )
                        }
                    } else if (trimmed == "verify=ok") {
                        mutable.update {
                            it.copy(
                                testedAt = System.currentTimeMillis(),
                                note = "Terkoneksi! Kode uji diterima di $ip:$port.",
                            )
                        }
                    } else if (errorLine == null && trimmed.length in 1..200 &&
                        !trimmed.startsWith("Node.js v") && !trimmed.startsWith("at ")) {
                        if (trimmed.contains("Error", ignoreCase = true) ||
                            trimmed.contains("gagal", ignoreCase = true) ||
                            trimmed.contains("EACCES") || trimmed.contains("EADDR")) {
                            errorLine = trimmed
                        }
                    }
                } }
                server.waitFor()
                if (!cancelled && state.value.url != null) {
                    mutable.update { it.copy(note = "Listener hosting sudah berhenti.") }
                } else if (!cancelled && state.value.url == null) {
                    val detail = errorLine
                    if (detail != null) {
                        mutable.update { it.copy(note = "Hosting gagal: $detail") }
                    } else if (state.value.building) {
                        mutable.update { it.copy(note = "Listener hosting berhenti sebelum siap.") }
                    }
                }
            } catch (failure: Exception) {
                if (!cancelled) mutable.update { it.copy(note = failure.message ?: "Hosting gagal dimulai.") }
            } finally {
                process?.let { if (it.isAlive) it.destroy() }
                process = null
                temporary?.let { runCatching { removeTree(it) } }
                app.stopService(Intent(app, HostingNotification::class.java))
                HostingNotification.onStopRequested = null
                mutable.update { HostingState(note = it.note) }
            }
        }
    }

    fun stop() {
        if (!state.value.active || cancelled) return
        cancelled = true
        mutable.update { it.copy(ip = null, port = null, url = null, testUrl = null, note = "Menghentikan akses…") }
        process?.let { current ->
            runCatching { current.outputStream.close() }
            viewModelScope.launch(Dispatchers.IO) {
                if (!current.waitFor(3, TimeUnit.SECONDS)) current.destroyForcibly()
            }
        }
    }

    private fun copyAssets(path: String, destination: File, filter: (String) -> Boolean = { true }) {
        val children = app.assets.list(path).orEmpty()
        if (children.isEmpty()) {
            app.assets.open(path).use { input -> destination.outputStream().use(input::copyTo) }
        } else {
            destination.mkdirs()
            children.filter(filter).forEach { name -> copyAssets("$path/$name", File(destination, name), filter) }
        }
    }

    private fun validCloud(value: CloudflareInput) =
        value.hostname.matches(Regex("(?=.{1,253}$)([a-zA-Z0-9-]+\\.)+[a-zA-Z][a-zA-Z0-9-]+")) &&
            value.team.matches(Regex("[a-z0-9][a-z0-9-]{0,62}")) &&
            value.audience.matches(Regex("[a-fA-F0-9]{64}")) &&
            value.identities.isNotEmpty() &&
            value.identities.all { it.matches(Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) } &&
            value.token.matches(Regex("[A-Za-z0-9_=+/-]{20,8192}")) && value.minutes in listOf(15, 30, 60)

    override fun onCleared() { stop() }
}
