package id.narutama.webkit

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Calendar
import java.util.Date
import javax.security.auth.x500.X500Principal

internal data class PackBinaryEntry(
    /** Entry path inside the upstream .tar.gz archive (null when the download is a raw ELF binary). */
    val archiveEntry: String?,
    /** Output filename inside lib/arm64-v8a/ of the companion APK. */
    val libFileName: String,
    /** Relative destinations inside AgentCliRuntime's extracted root directory to symlink to this binary. */
    val symlinkDestinations: List<String>,
)

internal data class CompanionPackSpec(
    val agent: CliAgent,
    val packageName: String,
    val displayName: String,
    val manifestAsset: String,
    val version: String,
    val downloadUrl: String,
    val downloadSha256: String,
    val downloadSizeMb: Int,
    val installedSizeMb: Int,
    val requiredFreeBytes: Long,
    val licenseSummary: String,
    val upstreamLabel: String,
    val isTarGz: Boolean,
    val entries: List<PackBinaryEntry>,
)

internal data class CompanionPackInspection(
    val spec: CompanionPackSpec,
    val installed: Boolean,
    val signatureVerified: Boolean,
    val versionName: String? = null,
    val nativeLibraryDir: String? = null,
    val discoveredBinaries: Set<String> = emptySet(),
    val rejectionReason: String? = null,
)

internal data class LocalSigningMaterial(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
    val certSha256: String,
)

/**
 * Manages the device-local EC P-256 signing keypair in Android Keystore used to sign
 * companion AI CLI APKs built on-device. The private key never leaves the device.
 */
internal object CompanionPackKeyStore {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "narutama_webkit_companion_pack_v1"

    fun existingCertSha256(): String? = runCatching {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val cert = ks.getCertificate(ALIAS) as? X509Certificate ?: return null
        CompanionPackVerifier.sha256Hex(cert.encoded)
    }.getOrNull()

    @Synchronized
    fun getOrCreate(): LocalSigningMaterial {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val existingKey = runCatching { ks.getKey(ALIAS, null) as? PrivateKey }.getOrNull()
        val existingCert = runCatching { ks.getCertificate(ALIAS) as? X509Certificate }.getOrNull()
        if (existingKey != null && existingCert != null) {
            return LocalSigningMaterial(
                privateKey = existingKey,
                certificate = existingCert,
                certSha256 = CompanionPackVerifier.sha256Hex(existingCert.encoded),
            )
        }

        val now = Date()
        val notAfter = Calendar.getInstance().apply {
            time = now
            add(Calendar.YEAR, 30)
        }.time
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setCertificateSubject(X500Principal("CN=Narutama Web DevKit Local Pack Signer, O=Narutama"))
            .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
            .setCertificateNotBefore(now)
            .setCertificateNotAfter(notAfter)
            .build()
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER)
        kpg.initialize(spec)
        kpg.generateKeyPair()

        val key = ks.getKey(ALIAS, null) as PrivateKey
        val cert = ks.getCertificate(ALIAS) as X509Certificate
        return LocalSigningMaterial(
            privateKey = key,
            certificate = cert,
            certSha256 = CompanionPackVerifier.sha256Hex(cert.encoded),
        )
    }
}

/**
 * W^X-compliant companion pack verifier (aligned with Narutama Android DevKit ADR-020).
 *
 * Accepts a companion APK only if every signing certificate matches either:
 * 1. The main Narutama Web DevKit APK's own signing certificate, OR
 * 2. The device-local signing certificate generated in Android Keystore.
 */
internal object CompanionPackVerifier {
    private const val MIB = 1024L * 1024L

    val CATALOG: List<CompanionPackSpec> = listOf(
        CompanionPackSpec(
            agent = CliAgent.ANTIGRAVITY,
            packageName = "id.narutama.webkit.pack.agy",
            displayName = "Google Antigravity CLI",
            manifestAsset = "agent-packs/agy-manifest.xml",
            version = "1.5.29",
            downloadUrl = "https://github.com/wallentx/antigravity-cli-termux/releases/download/v1.5.29/antigravity-termux-standalone.tar.gz",
            downloadSha256 = "350dc84a72654bf22cf3c1448fb1c365c12017e0d127b008bb8cfd308c98b84c",
            downloadSizeMb = 115,
            installedSizeMb = 304,
            requiredFreeBytes = 780 * MIB,
            licenseSummary = "Google Antigravity Terms / kemasan Termux upstream (tidak di-host oleh Narutama).",
            upstreamLabel = "github.com/wallentx/antigravity-cli-termux",
            isTarGz = true,
            entries = listOf(
                PackBinaryEntry(
                    archiveEntry = "agy.va39",
                    libFileName = "libnarutama_agent_agy_engine.so",
                    symlinkDestinations = listOf("agents/antigravity/agy.va39"),
                ),
            ),
        ),
        CompanionPackSpec(
            agent = CliAgent.CODEX,
            packageName = "id.narutama.webkit.pack.codex",
            displayName = "OpenAI Codex CLI",
            manifestAsset = "agent-packs/codex-manifest.xml",
            version = "0.177.3",
            downloadUrl = "https://github.com/wallentx/codex-termux/releases/download/rust-v0.177.3-termux/codex-aarch64-linux-android.tar.gz",
            downloadSha256 = "450bbef834b6f196f9bd720b2335976e2b59173dbc1b92f53b1401ec9b524f0d",
            downloadSizeMb = 200,
            installedSizeMb = 570,
            requiredFreeBytes = 1350 * MIB,
            licenseSummary = "Apache-2.0 / kemasan Termux upstream (termasuk codex-code-mode-host).",
            upstreamLabel = "github.com/wallentx/codex-termux",
            isTarGz = true,
            entries = listOf(
                PackBinaryEntry(
                    archiveEntry = "./bin/codex",
                    libFileName = "libnarutama_agent_codex.so",
                    symlinkDestinations = listOf("agents/codex/bin/codex"),
                ),
                PackBinaryEntry(
                    archiveEntry = "./bin/codex-code-mode-host",
                    libFileName = "libnarutama_agent_codex_code_mode_host.so",
                    symlinkDestinations = listOf(
                        "agents/codex/bin/codex-code-mode-host",
                        "bin/codex-code-mode-host",
                    ),
                ),
            ),
        ),
        CompanionPackSpec(
            agent = CliAgent.CLAUDE_CODE,
            packageName = "id.narutama.webkit.pack.claude",
            displayName = "Anthropic Claude Code",
            manifestAsset = "agent-packs/claude-manifest.xml",
            version = "2.1.346",
            downloadUrl = "https://downloads.claude.ai/claude-code-releases/2.1.346/linux-arm64/claude",
            downloadSha256 = "da5e5a2b886c5d1322ceaeb7f187007f7fb43bed5420e570d8de7f136d2f9efb",
            downloadSizeMb = 313,
            installedSizeMb = 313,
            requiredFreeBytes = 820 * MIB,
            licenseSummary = "Anthropic Commercial Terms — diunduh langsung dari downloads.claude.ai.",
            upstreamLabel = "downloads.claude.ai (via claude-code-android)",
            isTarGz = false,
            entries = listOf(
                PackBinaryEntry(
                    archiveEntry = null,
                    libFileName = "libnarutama_agent_claude_engine.so",
                    symlinkDestinations = listOf("agents/claude/claude"),
                ),
            ),
        ),
    )

    private val byAgent: Map<CliAgent, CompanionPackSpec> = CATALOG.associateBy { it.agent }

    fun specFor(agent: CliAgent): CompanionPackSpec? = byAgent[agent]

    fun inspect(context: Context, agent: CliAgent): CompanionPackInspection? {
        val spec = specFor(agent) ?: return null
        val pm = context.packageManager
        val trustedDigests = buildTrustedDigestSet(pm, context.packageName)
        return inspectSpec(pm, spec, trustedDigests)
    }

    fun inspectAll(context: Context): Map<CliAgent, CompanionPackInspection> {
        val pm = context.packageManager
        val trustedDigests = buildTrustedDigestSet(pm, context.packageName)
        return CATALOG.associate { spec -> spec.agent to inspectSpec(pm, spec, trustedDigests) }
    }

    private fun buildTrustedDigestSet(pm: PackageManager, hostPackage: String): Set<String> = buildSet {
        addAll(readSigningCertSha256Set(pm, hostPackage))
        CompanionPackKeyStore.existingCertSha256()?.let(::add)
    }

    private fun inspectSpec(
        pm: PackageManager,
        spec: CompanionPackSpec,
        trustedDigests: Set<String>,
    ): CompanionPackInspection {
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(
                    spec.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(spec.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }
        }.getOrNull() ?: return CompanionPackInspection(
            spec = spec,
            installed = false,
            signatureVerified = false,
        )

        val packDigests = extractSigningDigests(pkgInfo)
        val verified = trustedDigests.isNotEmpty() &&
            packDigests.isNotEmpty() &&
            packDigests.all { it in trustedDigests }
        if (!verified) {
            return CompanionPackInspection(
                spec = spec,
                installed = true,
                signatureVerified = false,
                versionName = pkgInfo.versionName,
                rejectionReason = "Tanda tangan APK companion tidak cocok dengan kunci lokal/utama — ditolak demi keamanan W^X.",
            )
        }

        val nativeDir = pkgInfo.applicationInfo?.nativeLibraryDir
        val binaries = if (!nativeDir.isNullOrBlank()) {
            File(nativeDir)
                .listFiles()
                ?.filter { it.isFile && it.name.startsWith("libnarutama_") && it.name.endsWith(".so") }
                ?.mapTo(mutableSetOf()) { it.name }
                .orEmpty()
        } else {
            emptySet()
        }

        return CompanionPackInspection(
            spec = spec,
            installed = true,
            signatureVerified = true,
            versionName = pkgInfo.versionName,
            nativeLibraryDir = nativeDir,
            discoveredBinaries = binaries,
        )
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun readSigningCertSha256Set(pm: PackageManager, packageName: String): Set<String> {
        val info = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }
        }.getOrNull() ?: return emptySet()
        return extractSigningDigests(info)
    }

    private fun extractSigningDigests(pkgInfo: PackageInfo): Set<String> {
        val signingInfo = pkgInfo.signingInfo ?: return emptySet()
        val signers = if (signingInfo.hasMultipleSigners()) {
            signingInfo.apkContentsSigners
        } else {
            signingInfo.signingCertificateHistory
        } ?: return emptySet()
        return signers.map { sha256Hex(it.toByteArray()) }.toSet()
    }
}
