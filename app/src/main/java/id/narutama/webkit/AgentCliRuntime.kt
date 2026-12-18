package id.narutama.webkit

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.system.Os
import android.util.AtomicFile
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files

internal enum class CliAgent(
    val id: String,
    val displayName: String,
    val cliBinary: String,
    val providerName: String,
    val defaultSource: String,
    val defaultVersion: String,
    val authInstructions: String,
    val requiredLibraries: List<String>,
) {
    ANTIGRAVITY(
        id = "antigravity",
        displayName = "Google Antigravity CLI",
        cliBinary = "agy",
        providerName = "Google Account (Provider-Native)",
        defaultSource = "https://github.com/wallentx/antigravity-cli-termux",
        defaultVersion = "1.5.29",
        authInstructions = "Jalankan `agy login --no-browser` lalu ketuk banner tautan login.",
        requiredLibraries = listOf(
            "libnarutama_agent_launcher.so",
            "libnarutama_agent_agy_engine.so",
            "libnarutama_agent_glibc_ld-linux-aarch64.so.1.so",
            "libnarutama_agent_glibc_libc.so.6.so",
        ),
    ),
    CODEX(
        id = "codex",
        displayName = "OpenAI Codex CLI",
        cliBinary = "codex",
        providerName = "OpenAI (BYOA / API Key)",
        defaultSource = "https://github.com/wallentx/codex-termux",
        defaultVersion = "0.177.3",
        authInstructions = "Jalankan `codex login --device-auth`, salin kode perangkat, lalu ketuk Open.",
        requiredLibraries = listOf(
            "libnarutama_agent_launcher.so",
            "libnarutama_agent_codex.so",
        ),
    ),
    CLAUDE_CODE(
        id = "claude-code",
        displayName = "Anthropic Claude Code",
        cliBinary = "claude",
        providerName = "Anthropic (BYOA / API Key)",
        defaultSource = "https://github.com/ferrumclaudepilgrim/claude-code-android",
        defaultVersion = "2.1.346",
        authInstructions = "Jalankan `claude` lalu ikuti tautan sign-in yang muncul di terminal.",
        requiredLibraries = listOf(
            "libnarutama_agent_launcher.so",
            "libnarutama_agent_claude_engine.so",
            "libnarutama_agent_glibc_ld-linux-aarch64.so.1.so",
            "libnarutama_agent_glibc_libc.so.6.so",
        ),
    ),
    OPENCODE(
        id = "opencode",
        displayName = "OpenCode Multi-Provider",
        cliBinary = "opencode",
        providerName = "User-Selected Provider (BYOK)",
        defaultSource = "https://github.com/opencode-ai/opencode",
        defaultVersion = "0.15.0",
        authInstructions = "Jalankan `opencode` lalu atur API key provider pilihan Anda.",
        requiredLibraries = listOf(
            "libnarutama_agent_launcher.so",
            "libnarutama_agent_opencode_engine.so",
        ),
    ),
    SHELL(
        id = "shell",
        displayName = "PRoot POSIX Shell",
        cliBinary = "sh",
        providerName = "Runtime Lokal (Tanpa Akun Cloud)",
        defaultSource = "Bundled PRoot rootfs",
        defaultVersion = "bundled",
        authInstructions = "Shell lokal /bin/sh di /workspace — tidak perlu login.",
        requiredLibraries = emptyList(),
    );

    val isNativeAgent: Boolean get() = this != SHELL
}

internal enum class AgentInstallSource {
    BUNDLED,
    COMPANION_PACK,
    UNTRUSTED_COMPANION,
    NOT_INSTALLED,
}

internal data class CliAgentInfo(
    val agent: CliAgent,
    val installed: Boolean,
    val version: String,
    val sourceUrl: String,
    val runtimeStrategy: String,
    val installSource: AgentInstallSource = if (installed) AgentInstallSource.BUNDLED else AgentInstallSource.NOT_INSTALLED,
    val packSpec: CompanionPackSpec? = null,
    val canDownload: Boolean = false,
    val rejectionReason: String? = null,
)

internal class AgentCliRuntime(private val context: Context) {
    private val nativeDir: File
        get() = File(context.applicationInfo.nativeLibraryDir).canonicalFile

    private val agentHome: File
        get() = File(context.filesDir, "agent-home").apply { mkdirs() }.canonicalFile

    private val agentTmp: File
        get() = File(context.cacheDir, "agent-tmp").apply { mkdirs() }.canonicalFile

    private val resolverConfig: File
        get() = File(agentHome, ".narutama-resolv.conf")

    @Volatile
    private var preparedRoot: File? = null

    fun hasAnyBundledAgent(): Boolean = listAgents().any { it.agent.isNativeAgent && it.installed }

    private fun isBaseRuntimeLib(name: String): Boolean =
        name == "libnarutama_agent_launcher.so" || name.startsWith("libnarutama_agent_glibc_")

    fun hasBaseRuntimeFor(agent: CliAgent): Boolean {
        if (agent == CliAgent.SHELL) return BuildConfig.G0_REACT_LAB
        if (!BuildConfig.AI_CLI_RUNTIME) return false
        val libs = nativeDir
        return agent.requiredLibraries.filter(::isBaseRuntimeLib).all { File(libs, it).isFile }
    }

    fun isInstalled(agent: CliAgent): Boolean {
        if (agent == CliAgent.SHELL) return BuildConfig.G0_REACT_LAB
        if (!BuildConfig.AI_CLI_RUNTIME) return false
        val libs = nativeDir
        if (agent.requiredLibraries.all { File(libs, it).isFile }) return true
        if (!hasBaseRuntimeFor(agent)) return false
        val inspection = CompanionPackVerifier.inspect(context, agent) ?: return false
        if (!inspection.installed || !inspection.signatureVerified) return false
        val engineLibs = agent.requiredLibraries.filterNot(::isBaseRuntimeLib)
        return engineLibs.all { it in inspection.discoveredBinaries }
    }

    fun listAgents(): List<CliAgentInfo> {
        val inventory = loadInventory()
        val libs = nativeDir
        val inspections = CompanionPackVerifier.inspectAll(context)
        return CliAgent.entries.map { agent ->
            val meta = inventory[agent.name] ?: inventory[agent.id] ?: inventory[agent.cliBinary]
            val version = meta?.optString("version")?.takeIf(String::isNotBlank) ?: agent.defaultVersion
            val source = meta?.optString("source")?.takeIf(String::isNotBlank) ?: agent.defaultSource
            val packSpec = CompanionPackVerifier.specFor(agent)
            val inspection = inspections[agent]
            val (installed, installSource, rejection) = when {
                agent == CliAgent.SHELL -> Triple(
                    BuildConfig.G0_REACT_LAB,
                    if (BuildConfig.G0_REACT_LAB) AgentInstallSource.BUNDLED else AgentInstallSource.NOT_INSTALLED,
                    null,
                )
                BuildConfig.AI_CLI_RUNTIME && agent.requiredLibraries.all { File(libs, it).isFile } ->
                    Triple(true, AgentInstallSource.BUNDLED, null)
                inspection?.installed == true && !inspection.signatureVerified ->
                    Triple(false, AgentInstallSource.UNTRUSTED_COMPANION, inspection.rejectionReason)
                inspection?.installed == true && inspection.signatureVerified &&
                    hasBaseRuntimeFor(agent) &&
                    agent.requiredLibraries.filterNot(::isBaseRuntimeLib).all { it in inspection.discoveredBinaries } ->
                    Triple(true, AgentInstallSource.COMPANION_PACK, null)
                else -> Triple(false, AgentInstallSource.NOT_INSTALLED, null)
            }
            val canDownload = !installed && packSpec != null && hasBaseRuntimeFor(agent)
            CliAgentInfo(
                agent = agent,
                installed = installed,
                version = inspection?.versionName?.takeIf(String::isNotBlank) ?: version,
                sourceUrl = source,
                runtimeStrategy = when {
                    agent == CliAgent.SHELL -> "PRoot PTY (/workspace)"
                    installSource == AgentInstallSource.COMPANION_PACK -> "Native ARM64 PTY · Companion APK"
                    else -> "Native ARM64 PTY"
                },
                installSource = installSource,
                packSpec = packSpec,
                canDownload = canDownload,
                rejectionReason = rejection,
            )
        }
    }

    private fun loadInventory(): Map<String, JSONObject> {
        if (!BuildConfig.AI_CLI_RUNTIME) return emptyMap()
        return runCatching {
            val raw = context.assets.open("agents/inventory.json").bufferedReader().use { it.readText() }
            val json = JSONObject(raw)
            buildMap {
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    json.optJSONObject(key)?.let { put(key, it) }
                }
            }
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun prepare(): File {
        check(BuildConfig.AI_CLI_RUNTIME) {
            "AI CLI native belum dibundel di APK ini. Jalankan tools/bundle_agent_clis.py lalu bangun ulang dengan -PagentPayload=..."
        }
        require("arm64-v8a" in Build.SUPPORTED_ABIS) { "AI CLI native memerlukan perangkat ARM64 (arm64-v8a)." }

        val version = runCatching {
            context.assets.open("agents/version").bufferedReader().use { it.readText().trim() }
        }.getOrDefault("").ifBlank { "default" }
        val safeVersion = if (version.matches(SHA256_HEX)) version else "default"

        val base = File(context.filesDir, "agent-cli").apply { mkdirs() }.canonicalFile
        val root = File(base, safeVersion)
        val ready = File(root, ".ready")
        val libs = nativeDir

        preparedRoot?.let { existing ->
            if (existing == root && ready.isFile && File(root, "bin").isDirectory) {
                syncNativeLinks(root, libs)
                ensureDnsTracked(context.applicationContext, resolverConfig)
                return root
            }
        }

        if (!ready.isFile) {
            root.mkdirs()
            val agentsDir = File(root, "agents").apply { mkdirs() }
            copyAssetTree("agents", agentsDir)
            File(agentsDir, "codex/codex-resources").mkdirs()
            File(agentsDir, "codex/codex-path").mkdirs()
            // Ensure nsswitch.conf exists even if omitted from older payloads
            val nsswitch = File(agentsDir, "glibc/nsswitch.conf")
            if (!nsswitch.isFile) {
                nsswitch.parentFile?.mkdirs()
                nsswitch.writeText("hosts: files dns\n")
            }
        }

        syncNativeLinks(root, libs)
        ensureDnsTracked(context.applicationContext, resolverConfig)
        ready.writeText(safeVersion)

        // Clean older extracted agent versions
        base.listFiles().orEmpty().forEach { entry ->
            if (entry != root && entry.isDirectory && entry.name.matches(SHA256_HEX)) {
                runCatching { removeTree(entry) }
            }
        }

        preparedRoot = root
        return root
    }

    private fun copyAssetTree(assetPath: String, destination: File) {
        val children = context.assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            destination.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            }
        } else {
            destination.mkdirs()
            for (child in children) {
                copyAssetTree("$assetPath/$child", File(destination, child))
            }
        }
    }

    private fun syncNativeLinks(root: File, libs: File) {
        val rootPath = root.toPath().normalize()
        fun linkSafe(destination: String, source: File) {
            require(!destination.startsWith('/') && '\\' !in destination) { "Path agent tidak valid: $destination" }
            val target = rootPath.resolve(destination).normalize()
            require(target.startsWith(rootPath) && target != rootPath) { "Path keluar dari root agent: $destination" }
            target.parent?.let { Files.createDirectories(it) }
            val existing = runCatching {
                if (Files.isSymbolicLink(target)) Files.readSymbolicLink(target).toString() else null
            }.getOrNull()
            if (existing != source.path) {
                Files.deleteIfExists(target)
                Os.symlink(source.path, target.toString())
            }
        }

        context.assets.open("agents/native.tsv").bufferedReader().useLines { lines ->
            lines.filter(String::isNotBlank).forEach { line ->
                val parts = line.split('\t', limit = 3)
                if (parts.size < 3) return@forEach
                val (kind, destination, packagedFile) = parts
                if (kind != "exec") return@forEach
                require(packagedFile.matches(PACKAGED_SO)) { "Nama library tidak valid: $packagedFile" }
                val source = File(libs, packagedFile)
                if (!source.isFile) return@forEach
                linkSafe(destination, source)
            }
        }

        // Link verified companion APK binaries (W^X compliant read-only nativeLibraryDir)
        CompanionPackVerifier.inspectAll(context).values.forEach { inspection ->
            val packDir = inspection.nativeLibraryDir ?: return@forEach
            if (!inspection.installed || !inspection.signatureVerified) return@forEach
            inspection.spec.entries.forEach { entry ->
                // Bundled main-APK binary takes precedence if both exist
                if (File(libs, entry.libFileName).isFile) return@forEach
                val source = File(packDir, entry.libFileName)
                if (!source.isFile) return@forEach
                entry.symlinkDestinations.forEach { dest -> linkSafe(dest, source) }
            }
        }
    }

    fun command(agent: CliAgent, projectDir: File, fallbackCaCerts: File? = null): ProcessBuilder {
        require(agent.isNativeAgent) { "Gunakan WorkspaceRuntime untuk PRoot shell." }
        check(isInstalled(agent)) {
            "${agent.displayName} (${agent.cliBinary}) belum dibundel di APK ini."
        }
        val root = prepare()
        val binary = File(root, "bin/${agent.cliBinary}")
        check(binary.exists()) { "Launcher ${agent.cliBinary} tidak ditemukan di ${binary.path}." }

        val cwd = projectDir.apply { mkdirs() }.canonicalFile
        val home = agentHome
        val tmp = agentTmp
        val binDir = File(root, "bin")
        val caCerts = File(root, "agents/ca-certificates.crt").takeIf(File::isFile)
            ?: fallbackCaCerts?.takeIf(File::isFile)

        return ProcessBuilder(listOf(binary.path))
            .directory(cwd)
            .redirectErrorStream(true)
            .apply {
                val env = environment()
                env.keys.retainAll(ANDROID_PROCESS_VARS)
                env["HOME"] = home.path
                env["TMPDIR"] = tmp.path
                env["PWD"] = cwd.path
                env["PATH"] = "${binDir.path}:/system/bin"
                env["LD_LIBRARY_PATH"] = nativeDir.path
                env["NARUTAMA_BUNDLED_TOOLS"] = binDir.path
                env["NARUTAMA_RESOLV_CONF"] = resolverConfig.path
                env["OPENSSL_CONF"] = "/dev/null"
                env["TERM"] = "xterm-256color"
                env["COLORTERM"] = "truecolor"
                if (caCerts != null) {
                    env["SSL_CERT_FILE"] = caCerts.path
                    env["NODE_EXTRA_CA_CERTS"] = caCerts.path
                    env["GIT_SSL_CAINFO"] = caCerts.path
                }
            }
    }

    companion object {
        private const val TAG = "NarutamaAgentCli"
        private val SHA256_HEX = Regex("[0-9a-f]{64}")
        private val PACKAGED_SO = Regex("lib[A-Za-z0-9_.+-]+\\.so")
        private val ANDROID_PROCESS_VARS = setOf(
            "ANDROID_ROOT", "ANDROID_DATA", "ANDROID_ART_ROOT", "ANDROID_I18N_ROOT",
            "ANDROID_RUNTIME_ROOT", "ANDROID_TZDATA_ROOT", "BOOTCLASSPATH",
            "DEX2OATBOOTCLASSPATH", "SYSTEMSERVERCLASSPATH",
        )

        @Volatile
        private var dnsCallbackRegistered = false

        @Synchronized
        private fun ensureDnsTracked(appContext: Context, resolverFile: File) {
            resolverFile.parentFile?.mkdirs()
            val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
            fun writeDns(properties: LinkProperties?) {
                val servers = properties?.dnsServers.orEmpty()
                    .mapNotNull { it.hostAddress?.substringBefore('%') }
                    .filter(String::isNotBlank)
                val entries = if (servers.isNotEmpty()) servers else if (!resolverFile.isFile) listOf("1.1.1.1", "8.8.8.8") else return
                val atomic = AtomicFile(resolverFile)
                val out = atomic.startWrite()
                try {
                    entries.forEach { out.write("nameserver $it\n".toByteArray(Charsets.US_ASCII)) }
                    atomic.finishWrite(out)
                } catch (e: IOException) {
                    atomic.failWrite(out)
                    throw e
                }
            }
            runCatching { writeDns(connectivity?.activeNetwork?.let(connectivity::getLinkProperties)) }
                .onFailure { Log.w(TAG, "Gagal menulis resolv.conf untuk AI CLI", it) }

            if (dnsCallbackRegistered || connectivity == null) return
            runCatching {
                connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                        runCatching { writeDns(linkProperties) }
                            .onFailure { Log.w(TAG, "Gagal memperbarui resolv.conf", it) }
                    }
                })
                dnsCallbackRegistered = true
            }
        }
    }
}
