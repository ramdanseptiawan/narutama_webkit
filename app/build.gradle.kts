import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application") version "9.0.1"
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20"
}

val baseBuild = providers.gradleProperty("baseBuild").map(String::toBoolean).getOrElse(false)
fun resolvePayload(
    property: String,
    defaultPaths: List<String>,
    marker: String? = null,
    missingMessage: String? = null,
): File? {
    val explicit = providers.gradleProperty(property).orNull
    if (explicit != null) {
        if (explicit.isBlank()) return null
        return rootProject.file(explicit).also { file ->
            val ok = if (marker != null) file.resolve(marker).isFile else file.isFile
            if (missingMessage != null) require(ok) { missingMessage }
        }
    }
    if (baseBuild) return null
    return defaultPaths.asSequence()
        .map(rootProject::file)
        .firstOrNull { file -> if (marker != null) file.resolve(marker).isFile else file.isFile }
}

val labPayload = resolvePayload(
    property = "g0Payload",
    defaultPaths = listOf("app/build/fullstack-payload", "app/build/extracted-payload", "app/build/g0-payload"),
    marker = "assets/g0/lock.json",
    missingMessage = "Run tools/prepare_g0_proot.py first.",
)
val agentPayload = resolvePayload(
    property = "agentPayload",
    defaultPaths = listOf("app/build/agent-payload"),
    marker = "assets/agents/inventory.json",
    missingMessage = "Run tools/bundle_agent_clis.py first.",
)
val hasAgentCli = agentPayload != null || labPayload?.resolve("assets/agents/inventory.json")?.isFile == true
val reactLab = labPayload?.resolve("assets/g0/react-rootfs.json")?.isFile == true
val laravelLab = reactLab && labPayload?.resolve("assets/g0/laravel-fixture")?.isFile == true
val goToolchain = resolvePayload(
    property = "goToolchain",
    defaultPaths = listOf("app/build/extracted-bins/go.g0archive"),
)
val cloudflared = resolvePayload(
    property = "cloudflaredBinary",
    defaultPaths = listOf("app/build/extracted-bins/cloudflared.g0archive"),
)
val demoSource = rootProject.layout.projectDirectory.dir("hosting/demo")
fun TaskProvider<BundleHosting>.configureHosting() = configure {
    into("hosting") {
        from(demoSource) {
            include("android-entry.mjs", "gate.mjs", "node_modules/jose/**")
        }
        if (cloudflared != null) from(cloudflared) { rename { "cloudflared.g0archive" } }
        if (goToolchain != null) from(goToolchain) { rename { "go.g0archive" } }
    }
    doFirst {
        require(demoSource.file("node_modules/jose/package.json").asFile.isFile) {
            "Run npm --prefix hosting/demo ci before building the fullstack APK."
        }
        require(cloudflared == null || cloudflared.isFile) { "cloudflaredBinary does not exist." }
    }
}

android {
    namespace = "id.narutama.webkit"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "id.narutama.webkit"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = when {
            laravelLab -> "0.1.0-g0-fullstack-lab"
            reactLab -> "0.1.0-g0-react-lab"
            labPayload != null -> "0.1.0-g0-proot-lab"
            else -> "0.1.0-g0"
        }
        buildConfigField("boolean", "G0_PROOT_LAB", (labPayload != null).toString())
        buildConfigField("boolean", "G0_REACT_LAB", reactLab.toString())
        buildConfigField("boolean", "G0_LARAVEL_LAB", laravelLab.toString())
        buildConfigField("boolean", "GIT_RUNTIME", (reactLab && labPayload?.resolve("assets/g0/git-fixture")?.isFile == true).toString())
        buildConfigField("boolean", "GO_RUNTIME", (reactLab && goToolchain != null).toString())
        buildConfigField("boolean", "DEMO_CONNECTOR", (reactLab && cloudflared != null).toString())
        buildConfigField("boolean", "AI_CLI_RUNTIME", hasAgentCli.toString())

        ndk.abiFilters.add("arm64-v8a")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging.jniLibs.useLegacyPackaging = true
    androidResources.noCompress.add("g0archive")

    if (labPayload != null) {
        sourceSets.getByName("main") {
            assets.directories.add(labPayload.resolve("assets").path)
            jniLibs.directories.add(labPayload.resolve("jniLibs").path)
        }
        packaging.jniLibs.keepDebugSymbols.addAll(
            setOf("**/libnarutama_proot*.so", "**/libtalloc_2.so", "**/libandroid-shmem.so"),
        )
    }
    if (agentPayload != null) {
        sourceSets.getByName("main") {
            assets.directories.add(agentPayload.resolve("assets").path)
            jniLibs.directories.add(agentPayload.resolve("jniLibs").path)
        }
    }
    if (hasAgentCli) {
        packaging.jniLibs.keepDebugSymbols.add("**/libnarutama_agent_*.so")
    }

    buildTypes {
        release {
            // Optional local signing for the G0 APK. Omit credentials for an unsigned build.
            val keystore = providers.environmentVariable("NARUTAMA_KEYSTORE").orNull
            if (keystore != null) {
                signingConfig = signingConfigs.create("candidate") {
                    storeFile = rootProject.file(keystore)
                    storePassword = providers.environmentVariable("NARUTAMA_STORE_PASSWORD").get()
                    keyAlias = providers.environmentVariable("NARUTAMA_KEY_ALIAS").get()
                    keyPassword = providers.environmentVariable("NARUTAMA_KEY_PASSWORD").get()
                }
            }
        }
    }
}

abstract class BundleHosting : Sync() {
    @get:OutputDirectory
    abstract val generated: DirectoryProperty

    init {
        into(generated)
    }
}

abstract class BuildProbe @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val source: RegularFileProperty

    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Internal
    abstract val ndk: DirectoryProperty

    @get:OutputDirectory
    abstract val libraries: DirectoryProperty

    @TaskAction
    fun compile() {
        val hostToolchain = ndk.get().dir("toolchains/llvm/prebuilt").asFile
            .listFiles().orEmpty().single { it.isDirectory }
        val compiler = hostToolchain.resolve("bin/clang")
        val driver = if (System.getProperty("os.name").startsWith("Windows")) {
            compiler.resolveSibling("clang.exe")
        } else compiler
        val output = libraries.get().file("arm64-v8a/libnarutama_probe.so").asFile
        output.parentFile.mkdirs()
        exec.exec {
            commandLine(
                driver, "--target=aarch64-linux-android29", "-std=c17", "-O2",
                "-Wall", "-Wextra", "-Werror", "-fPIE", "-pie", "-Wl,-z,max-page-size=16384",
                source.get().asFile, "-o", output,
            )
        }
    }
}

androidComponents.onVariants { variant ->
    val capitalizedName = variant.name.replaceFirstChar { it.uppercaseChar() }
    if (reactLab) {
        val assets = tasks.register<BundleHosting>("bundle${capitalizedName}Hosting")
        assets.configureHosting()
        variant.sources.assets?.addGeneratedSourceDirectory(assets, BundleHosting::generated)
    }
    val buildProbe = tasks.register<BuildProbe>("build${capitalizedName}Probe") {
        source.set(layout.projectDirectory.file("src/main/cpp/probe.c"))
        ndkVersion.set(requireNotNull(android.ndkVersion))
        ndk.set(androidComponents.sdkComponents.ndkDirectory)
    }
    variant.sources.jniLibs?.addGeneratedSourceDirectory(buildProbe, BuildProbe::libraries)
}

dependencies {
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.10.0")
    implementation("androidx.compose.foundation:foundation-android:1.10.6")
    implementation("androidx.compose.ui:ui-android:1.10.6")
    implementation("androidx.compose.material3:material3-android:1.4.0")
    implementation("io.github.rosemoe:editor:0.24.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.android.tools.build:apksig:9.0.1")
}
