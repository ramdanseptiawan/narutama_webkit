package id.narutama.webkit

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

internal enum class AiProvider(
    val title: String,
    val shortTitle: String,
    val defaultModel: String,
    val defaultBaseUrl: String,
    val presets: List<String>,
    val requiresKey: Boolean,
) {
    LOCAL(
        title = "Lokal (Tanpa API Key)",
        shortTitle = "Lokal",
        defaultModel = "narutama-local-tools",
        defaultBaseUrl = "",
        presets = listOf("narutama-local-tools"),
        requiresKey = false,
    ),
    GEMINI(
        title = "Google Gemini",
        shortTitle = "Gemini",
        defaultModel = "gemini-2.5-flash",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        presets = listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash"),
        requiresKey = true,
    ),
    OPENAI(
        title = "OpenAI / Kompatibel (OpenRouter, Groq, Ollama)",
        shortTitle = "OpenAI",
        defaultModel = "gpt-4.1-mini",
        defaultBaseUrl = "https://api.openai.com/v1",
        presets = listOf("gpt-4.1-mini", "gpt-4.1", "o4-mini", "qwen2.5-coder:7b", "deepseek-chat"),
        requiresKey = true,
    ),
    ANTHROPIC(
        title = "Anthropic Claude",
        shortTitle = "Claude",
        defaultModel = "claude-sonnet-4-5",
        defaultBaseUrl = "https://api.anthropic.com/v1",
        presets = listOf("claude-sonnet-4-5", "claude-3-7-sonnet-latest", "claude-3-5-haiku-latest"),
        requiresKey = true,
    ),
}

internal data class AiConfig(
    val provider: AiProvider = AiProvider.LOCAL,
    val model: String = AiProvider.LOCAL.defaultModel,
    val baseUrl: String = AiProvider.LOCAL.defaultBaseUrl,
    val apiKey: String = "",
    val attachActiveFile: Boolean = true,
) {
    val displayLabel: String
        get() = when (provider) {
            AiProvider.LOCAL -> "Lokal · Tool Mode"
            else -> model.ifBlank { provider.defaultModel }
        }

    val isConfigured: Boolean
        get() = !provider.requiresKey || apiKey.isNotBlank() ||
            (provider == AiProvider.OPENAI && (baseUrl.contains("127.0.0.1") || baseUrl.contains("localhost")))
}

internal enum class AiRole { USER, ASSISTANT, SYSTEM, TOOL, ERROR }

internal sealed interface CliSegment {
    data class Prose(val text: String) : CliSegment
    data class Code(val language: String, val filePath: String?, val code: String) : CliSegment {
        val isShell: Boolean
            get() = language.lowercase() in setOf("sh", "bash", "shell", "zsh")
    }
}

internal data class AiMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: AiRole,
    val content: String,
    val meta: String? = null,
    val segments: List<CliSegment> = parseCliSegments(content),
)

internal data class AiCliState(
    val config: AiConfig = AiConfig(),
    val messages: List<AiMessage> = listOf(welcomeMessage()),
    val pinnedFiles: List<String> = emptyList(),
    val busy: Boolean = false,
    val history: List<String> = emptyList(),
)

internal data class AiContextSnapshot(
    val project: WebProject?,
    val runState: RunState,
    val url: String?,
    val files: List<String>,
    val activeFile: ProjectFile?,
    val draft: String,
    val logs: List<String>,
)

internal interface AiCliBridge {
    fun readFile(path: String): Result<String>
    fun runShellCommand(command: String)
}

internal class AiCliModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("narutama_ai_cli", Context.MODE_PRIVATE)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val mutable = MutableStateFlow(AiCliState(config = loadConfig()))
    val state = mutable.asStateFlow()

    private var activeJob: Job? = null
    @Volatile private var activeCall: Call? = null

    private fun loadConfig(): AiConfig {
        val provider = runCatching {
            AiProvider.valueOf(prefs.getString("provider", AiProvider.LOCAL.name) ?: AiProvider.LOCAL.name)
        }.getOrDefault(AiProvider.LOCAL)
        return AiConfig(
            provider = provider,
            model = prefs.getString("model", provider.defaultModel).orEmpty().ifBlank { provider.defaultModel },
            baseUrl = prefs.getString("base_url", provider.defaultBaseUrl).orEmpty(),
            apiKey = prefs.getString("api_key_${provider.name}", "").orEmpty(),
            attachActiveFile = prefs.getBoolean("attach_active", true),
        )
    }

    fun apiKeyFor(provider: AiProvider): String =
        prefs.getString("api_key_${provider.name}", "").orEmpty()

    fun saveConfig(provider: AiProvider, model: String, baseUrl: String, apiKey: String, attachActiveFile: Boolean) {
        val cleanModel = model.trim().ifBlank { provider.defaultModel }
        val cleanUrl = baseUrl.trim().ifBlank { provider.defaultBaseUrl }
        val cleanKey = apiKey.trim()
        prefs.edit()
            .putString("provider", provider.name)
            .putString("model", cleanModel)
            .putString("base_url", cleanUrl)
            .putString("api_key_${provider.name}", cleanKey)
            .putBoolean("attach_active", attachActiveFile)
            .apply()
        val updated = AiConfig(provider, cleanModel, cleanUrl, cleanKey, attachActiveFile)
        mutable.update {
            it.copy(
                config = updated,
                messages = it.messages + AiMessage(
                    role = AiRole.SYSTEM,
                    content = "Provider diperbarui: ${provider.shortTitle} · $cleanModel" +
                        if (!updated.isConfigured) " (API key belum diisi)" else "",
                ),
            )
        }
    }

    fun toggleAttachActive() {
        val next = !state.value.config.attachActiveFile
        prefs.edit().putBoolean("attach_active", next).apply()
        mutable.update { it.copy(config = it.config.copy(attachActiveFile = next)) }
    }

    fun togglePinFile(path: String) {
        mutable.update { current ->
            val next = if (path in current.pinnedFiles) current.pinnedFiles - path else (current.pinnedFiles + path).takeLast(5)
            current.copy(pinnedFiles = next)
        }
    }

    fun clear() {
        cancel()
        mutable.update { it.copy(messages = listOf(welcomeMessage()), busy = false) }
    }

    fun cancel() {
        activeCall?.cancel()
        activeCall = null
        activeJob?.cancel()
        activeJob = null
        mutable.update { it.copy(busy = false) }
    }

    fun recordTool(message: String, ok: Boolean = true) {
        mutable.update {
            it.copy(
                messages = it.messages + AiMessage(
                    role = if (ok) AiRole.TOOL else AiRole.ERROR,
                    content = message,
                ),
            )
        }
    }

    fun submit(rawInput: String, context: AiContextSnapshot, bridge: AiCliBridge, onOpenConfig: () -> Unit) {
        val input = rawInput.trim()
        if (input.isEmpty() || state.value.busy) return
        mutable.update {
            it.copy(
                history = (it.history.filterNot { h -> h == input } + input).takeLast(40),
                messages = it.messages + AiMessage(role = AiRole.USER, content = input),
            )
        }
        if (input.startsWith("/")) {
            handleSlash(input, context, bridge, onOpenConfig)
            return
        }
        val config = state.value.config
        if (config.provider == AiProvider.LOCAL || !config.isConfigured) {
            respondLocal(input, context, missingKey = config.provider != AiProvider.LOCAL && !config.isConfigured)
            return
        }
        sendToProvider(input, context, bridge, config)
    }

    private fun handleSlash(input: String, ctx: AiContextSnapshot, bridge: AiCliBridge, onOpenConfig: () -> Unit) {
        val parts = input.split(Regex("\\s+"), limit = 2)
        val cmd = parts[0].lowercase()
        val arg = parts.getOrNull(1)?.trim().orEmpty()
        when (cmd) {
            "/help" -> appendSystem(
                "Perintah Narutama AI CLI:\n" +
                    "• /help           — Tampilkan panduan ini\n" +
                    "• /status         — Ringkasan proyek, runtime & URL preview\n" +
                    "• /files          — Daftar file proyek yang dapat diedit\n" +
                    "• /read <path>    — Baca file dan lampirkan ke konteks AI\n" +
                    "• /unpin <path>   — Lepas file dari konteks AI\n" +
                    "• /run <cmd>      — Jalankan perintah langsung di Terminal PRoot\n" +
                    "• /logs           — Tampilkan 25 baris log layanan terakhir\n" +
                    "• /fix            — Analisis error/log terakhir dengan AI\n" +
                    "• /model <nama>   — Ganti model cepat\n" +
                    "• /config         — Buka pengaturan provider & API key\n" +
                    "• /clear          — Bersihkan riwayat sesi",
            )
            "/clear" -> clear()
            "/config", "/provider" -> {
                appendSystem("Membuka pengaturan provider AI CLI…")
                onOpenConfig()
            }
            "/model" -> {
                if (arg.isBlank()) appendSystem("Model aktif: ${state.value.config.model}. Contoh: /model gemini-2.5-pro")
                else {
                    val c = state.value.config
                    saveConfig(c.provider, arg, c.baseUrl, c.apiKey, c.attachActiveFile)
                }
            }
            "/status" -> {
                val p = ctx.project
                val cfg = state.value.config
                val body = if (p == null) {
                    "Belum ada proyek terbuka.\nProvider: ${cfg.provider.shortTitle} (${cfg.model})"
                } else {
                    "Proyek: ${p.name}\nStack: ${p.stack.title}\nStatus: ${ctx.runState.name}\n" +
                        "URL: ${ctx.url ?: "-"}\nFile: ${ctx.files.size} (aktif: ${ctx.activeFile?.path ?: "-"})\n" +
                        "Konteks terlampir: ${state.value.pinnedFiles.ifEmpty { listOf("hanya file aktif") }.joinToString(", ")}\n" +
                        "Provider: ${cfg.provider.shortTitle} (${cfg.model})"
                }
                appendTool(body)
            }
            "/files" -> {
                if (ctx.project == null) appendSystem("Pilih proyek terlebih dahulu.")
                else if (ctx.files.isEmpty()) appendSystem("Tidak ada file yang terdeteksi.")
                else {
                    val list = ctx.files.take(60).joinToString("\n") { "  $it" }
                    val more = if (ctx.files.size > 60) "\n  … +${ctx.files.size - 60} file lainnya" else ""
                    appendTool("File proyek (${ctx.files.size}):\n$list$more")
                }
            }
            "/read" -> {
                if (arg.isBlank()) appendSystem("Gunakan: /read <path/file>")
                else if (ctx.project == null) appendSystem("Pilih proyek terlebih dahulu.")
                else {
                    bridge.readFile(arg).fold(
                        onSuccess = { content ->
                            if (arg !in state.value.pinnedFiles) togglePinFile(arg)
                            val preview = content.take(2400) + if (content.length > 2400) "\n… (${content.length} karakter)" else ""
                            appendTool("✓ $arg dilampirkan ke konteks:\n```${arg.substringAfterLast('.', "")}:$arg\n$preview\n```")
                        },
                        onFailure = { recordTool("Gagal membaca $arg: ${it.message}", ok = false) },
                    )
                }
            }
            "/unpin" -> {
                if (arg.isBlank()) mutable.update { it.copy(pinnedFiles = emptyList()) }
                else mutable.update { it.copy(pinnedFiles = it.pinnedFiles - arg) }
                appendSystem("Konteks file diperbarui.")
            }
            "/run" -> {
                if (arg.isBlank()) appendSystem("Gunakan: /run <perintah shell>")
                else if (ctx.project == null) appendSystem("Pilih proyek terlebih dahulu untuk menjalankan shell PRoot.")
                else {
                    bridge.runShellCommand(arg)
                    appendTool("▶ Dikirim ke Terminal PRoot: `$arg`")
                }
            }
            "/logs" -> {
                val tail = ctx.logs.takeLast(25).joinToString("\n")
                if (tail.isBlank()) appendSystem("Belum ada log layanan.")
                else appendTool("Log terakhir (${ctx.logs.size} total):\n```text\n$tail\n```")
            }
            "/fix" -> {
                val logTail = ctx.logs.takeLast(40).joinToString("\n")
                val prompt = buildString {
                    append("Tolong analisis masalah pada proyek ini dan berikan perbaikan konkret.")
                    if (arg.isNotBlank()) append(" Fokus: $arg")
                    if (logTail.isNotBlank()) append("\n\nLog terakhir:\n$logTail")
                    else append("\n\n(Belum ada log error; periksa file aktif untuk potensi bug.)")
                }
                val cfg = state.value.config
                if (cfg.provider == AiProvider.LOCAL || !cfg.isConfigured) {
                    respondLocal(prompt, ctx, missingKey = cfg.provider != AiProvider.LOCAL)
                } else {
                    sendToProvider(prompt, ctx, bridge, cfg)
                }
            }
            else -> appendSystem("Perintah `$cmd` tidak dikenal. Ketik `/help` untuk daftar perintah.")
        }
    }

    private fun respondLocal(input: String, ctx: AiContextSnapshot, missingKey: Boolean) {
        val hint = if (missingKey) {
            "API key untuk **${state.value.config.provider.shortTitle}** belum diisi.\n" +
                "Ketik `/config` atau klik tombol **Config** di kanan atas untuk memasukkan API key (atau gunakan Ollama lokal `http://127.0.0.1:11434/v1`).\n\n"
        } else {
            "Mode **Lokal** aktif (tanpa koneksi LLM eksternal).\n" +
                "Ketik `/config` untuk menghubungkan Gemini, OpenAI, Claude, OpenRouter, Groq, atau Ollama lokal.\n\n"
        }
        val lower = input.lowercase()
        val extra = when {
            "health" in lower && ctx.project != null -> {
                val url = ctx.url ?: "http://127.0.0.1:8080"
                "Untuk cek cepat layanan lokal dari shell:\n```sh\ncurl -i -s $url/ | head -n 20\n```"
            }
            "install" in lower || "npm" in lower ->
                "Untuk menjalankan perintah npm/node langsung di proyek:\n```sh\nnpm --version && node -v\n```"
            "git" in lower ->
                "Periksa status Git proyek langsung:\n```sh\ngit status --short\n```"
            "log" in lower || "error" in lower -> {
                val tail = ctx.logs.takeLast(12).joinToString("\n")
                if (tail.isBlank()) "Belum ada log. Jalankan proyek terlebih dahulu lalu ketik `/logs`."
                else "Cuplikan log terakhir:\n```text\n$tail\n```"
            }
            else -> "Perintah cepat yang bisa langsung dijalankan sekarang:\n" +
                "• `/status` — cek status proyek & runtime\n" +
                "• `/files` — lihat file proyek\n" +
                "• `/read <path>` — baca file\n" +
                "• `/run <cmd>` — jalankan perintah di PRoot PTY\n" +
                "• `/logs` — lihat log server\n" +
                "• `/config` — hubungkan API key Gemini / OpenAI / Claude"
        }
        mutable.update {
            it.copy(
                messages = it.messages + AiMessage(
                    role = AiRole.ASSISTANT,
                    content = hint + extra,
                    meta = "LOKAL · TOOL MODE",
                ),
            )
        }
    }

    private fun sendToProvider(prompt: String, ctx: AiContextSnapshot, bridge: AiCliBridge, config: AiConfig) {
        mutable.update { it.copy(busy = true) }
        val started = SystemClock.elapsedRealtime()
        activeJob = viewModelScope.launch {
            try {
                val reply = withContext(Dispatchers.IO) {
                    val systemPrompt = buildSystemPrompt(ctx, bridge, config)
                    val historyMsgs = state.value.messages
                        .filter { it.role == AiRole.USER || it.role == AiRole.ASSISTANT }
                        .takeLast(10)
                    when (config.provider) {
                        AiProvider.GEMINI -> callGemini(config, systemPrompt, historyMsgs, prompt)
                        AiProvider.OPENAI -> callOpenAi(config, systemPrompt, historyMsgs, prompt)
                        AiProvider.ANTHROPIC -> callAnthropic(config, systemPrompt, historyMsgs, prompt)
                        AiProvider.LOCAL -> ""
                    }
                }
                val elapsed = (SystemClock.elapsedRealtime() - started) / 1000.0
                mutable.update {
                    it.copy(
                        busy = false,
                        messages = it.messages + AiMessage(
                            role = AiRole.ASSISTANT,
                            content = reply.ifBlank { "(Respons kosong dari model.)" },
                            meta = "${config.provider.shortTitle.uppercase()} · ${config.model} · ${"%.1f".format(elapsed)}s",
                        ),
                    )
                }
            } catch (_: CancellationException) {
                mutable.update {
                    it.copy(
                        busy = false,
                        messages = it.messages + AiMessage(role = AiRole.SYSTEM, content = "Permintaan dibatalkan."),
                    )
                }
            } catch (e: Exception) {
                mutable.update {
                    it.copy(
                        busy = false,
                        messages = it.messages + AiMessage(
                            role = AiRole.ERROR,
                            content = "Gagal menghubungi ${config.provider.shortTitle}: ${e.message ?: "Kesalahan jaringan."}",
                        ),
                    )
                }
            } finally {
                activeCall = null
            }
        }
    }

    private fun buildSystemPrompt(ctx: AiContextSnapshot, bridge: AiCliBridge, config: AiConfig): String = buildString {
        appendLine("Kamu adalah Narutama AI CLI, asisten coding ringkas yang tertanam langsung di Narutama Web DevKit (Android ARM64 / Samsung DeX, runtime PRoot tanpa root).")
        appendLine("Jawab dalam Bahasa Indonesia yang jelas dan langsung ke inti, kecuali kode.")
        appendLine("Jika menyarankan perubahan penuh pada sebuah file, tulis fence markdown dengan format ```<ext>:<path/relatif> (contoh: ```js:backend/server.js) agar pengguna dapat langsung menekan tombol Terapkan.")
        appendLine("Jika menyarankan perintah shell untuk dijalankan di PRoot PTY, gunakan fence ```sh.")
        val project = ctx.project
        if (project != null) {
            appendLine("\nProyek aktif: ${project.name} (${project.stack.title})")
            appendLine("Status runtime: ${ctx.runState.name}, URL: ${ctx.url ?: "belum berjalan"}")
            if (ctx.files.isNotEmpty()) {
                appendLine("Daftar file (${ctx.files.size}): ${ctx.files.take(40).joinToString(", ")}")
            }
            if (config.attachActiveFile && ctx.activeFile != null) {
                appendLine("\nFile sedang dibuka (${ctx.activeFile.path}):")
                appendLine("```\n${ctx.draft.take(8000)}\n```")
            }
            state.value.pinnedFiles
                .filter { it != ctx.activeFile?.path }
                .take(3)
                .forEach { path ->
                    bridge.readFile(path).getOrNull()?.let { text ->
                        appendLine("\nFile terlampir ($path):")
                        appendLine("```\n${text.take(6000)}\n```")
                    }
                }
            if (ctx.logs.isNotEmpty()) {
                appendLine("\nLog layanan terakhir:")
                appendLine(ctx.logs.takeLast(15).joinToString("\n"))
            }
        }
    }

    private fun callGemini(config: AiConfig, system: String, history: List<AiMessage>, latest: String): String {
        val base = config.baseUrl.ifBlank { AiProvider.GEMINI.defaultBaseUrl }.trimEnd('/')
        val url = "$base/models/${config.model}:generateContent?key=${config.apiKey}"
        val contents = JSONArray()
        history.dropLast(1).forEach { msg ->
            contents.put(
                JSONObject()
                    .put("role", if (msg.role == AiRole.USER) "user" else "model")
                    .put("parts", JSONArray().put(JSONObject().put("text", msg.content))),
            )
        }
        contents.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", latest))),
        )
        val payload = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        val body = execute(req)
        val json = JSONObject(body)
        val candidates = json.optJSONArray("candidates") ?: throw IOException(json.optJSONObject("error")?.optString("message") ?: "Respons Gemini tidak valid.")
        val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        return buildString {
            for (i in 0 until parts.length()) {
                append(parts.optJSONObject(i)?.optString("text").orEmpty())
            }
        }
    }

    private fun callOpenAi(config: AiConfig, system: String, history: List<AiMessage>, latest: String): String {
        val base = config.baseUrl.ifBlank { AiProvider.OPENAI.defaultBaseUrl }.trimEnd('/')
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        history.dropLast(1).forEach { msg ->
            messages.put(JSONObject().put("role", if (msg.role == AiRole.USER) "user" else "assistant").put("content", msg.content))
        }
        messages.put(JSONObject().put("role", "user").put("content", latest))
        val payload = JSONObject()
            .put("model", config.model)
            .put("messages", messages)
        val builder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
        if (config.apiKey.isNotBlank()) builder.header("Authorization", "Bearer ${config.apiKey}")
        val body = execute(builder.build())
        val json = JSONObject(body)
        return json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
    }

    private fun callAnthropic(config: AiConfig, system: String, history: List<AiMessage>, latest: String): String {
        val base = config.baseUrl.ifBlank { AiProvider.ANTHROPIC.defaultBaseUrl }.trimEnd('/')
        val url = if (base.endsWith("/messages")) base else "$base/messages"
        val messages = JSONArray()
        history.dropLast(1).forEach { msg ->
            messages.put(JSONObject().put("role", if (msg.role == AiRole.USER) "user" else "assistant").put("content", msg.content))
        }
        messages.put(JSONObject().put("role", "user").put("content", latest))
        val payload = JSONObject()
            .put("model", config.model)
            .put("max_tokens", 2048)
            .put("system", system)
            .put("messages", messages)
        val req = Request.Builder()
            .url(url)
            .header("x-api-key", config.apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        val body = execute(req)
        val json = JSONObject(body)
        val content = json.optJSONArray("content") ?: return ""
        return buildString {
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i)
                if (item?.optString("type") == "text") append(item.optString("text"))
            }
        }
    }

    private fun execute(request: Request): String {
        val call = client.newCall(request)
        activeCall = call
        call.execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val msg = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }.getOrNull()
                throw IOException("HTTP ${response.code}${if (!msg.isNullOrBlank()) " — $msg" else ""}")
            }
            return raw
        }
    }

    private fun appendSystem(text: String) {
        mutable.update { it.copy(messages = it.messages + AiMessage(role = AiRole.SYSTEM, content = text)) }
    }

    private fun appendTool(text: String) {
        mutable.update { it.copy(messages = it.messages + AiMessage(role = AiRole.TOOL, content = text)) }
    }

    override fun onCleared() {
        cancel()
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}

private fun welcomeMessage() = AiMessage(
    role = AiRole.SYSTEM,
    content = "Narutama AI CLI siap · berjalan langsung di dalam aplikasi (tanpa aplikasi lain).\n" +
        "Ketik pertanyaan coding, `/help` untuk perintah cepat, `/run <cmd>` untuk shell PRoot, atau `/config` untuk menghubungkan Gemini / OpenAI / Claude / Ollama.",
)

internal fun parseCliSegments(raw: String): List<CliSegment> {
    val result = mutableListOf<CliSegment>()
    val regex = Regex("```([^\\n`]*)\\n([\\s\\S]*?)```")
    var cursor = 0
    for (match in regex.findAll(raw)) {
        if (match.range.first > cursor) {
            val prose = raw.substring(cursor, match.range.first).trim()
            if (prose.isNotEmpty()) result.add(CliSegment.Prose(prose))
        }
        val header = match.groupValues[1].trim()
        val code = match.groupValues[2].trimEnd()
        val (lang, path) = if (':' in header) {
            val idx = header.indexOf(':')
            header.substring(0, idx).trim() to header.substring(idx + 1).trim().ifBlank { null }
        } else {
            header to null
        }
        result.add(CliSegment.Code(lang.ifBlank { "text" }, path, code))
        cursor = match.range.last + 1
    }
    if (cursor < raw.length) {
        val tail = raw.substring(cursor).trim()
        if (tail.isNotEmpty()) result.add(CliSegment.Prose(tail))
    }
    if (result.isEmpty() && raw.isNotBlank()) result.add(CliSegment.Prose(raw))
    return result
}
