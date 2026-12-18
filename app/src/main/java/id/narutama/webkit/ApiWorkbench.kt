package id.narutama.webkit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.Proxy
import java.util.concurrent.TimeUnit

private data class ApiOperation(
    val method: String,
    val path: String,
    val summary: String,
    val example: String,
    val responses: String,
)

private data class ApiResponseView(
    val code: Int?,
    val elapsedMs: Long,
    val headers: String,
    val body: String,
    val error: String? = null,
)

private class ProjectApiClient {
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .followRedirects(false).followSslRedirects(false).callTimeout(8, TimeUnit.SECONDS).build()

    fun request(base: String, method: String, path: String, content: String): ApiResponseView {
        val origin = base.toHttpUrl()
        require(origin.host == "127.0.0.1" && origin.scheme == "http")
        require(path.startsWith('/') && !path.startsWith("//") && path.none { it.isISOControl() || it == '\\' }) {
            "Masukkan path relatif, misalnya /api/notes."
        }
        val url = origin.resolve(path) ?: throw IllegalArgumentException("Path tidak valid.")
        require(
            url.host == origin.host && url.port == origin.port && url.scheme == origin.scheme &&
                url.username.isEmpty() && url.password.isEmpty() && url.fragment == null,
        ) { "Request harus tetap di proyek lokal." }
        val body = when (method) {
            "POST", "PATCH", "PUT" -> {
                require(content.encodeToByteArray().size <= 16_384) { "Request JSON maksimal 16 KB." }
                if (content.isNotBlank()) {
                    require(runCatching { JSONObject(content) }.isSuccess || runCatching { JSONArray(content) }.isSuccess) {
                        "Body harus berupa objek atau array JSON."
                    }
                }
                content.toRequestBody("application/json; charset=utf-8".toMediaType())
            }
            else -> null
        }
        val start = android.os.SystemClock.elapsedRealtime()
        val request = Request.Builder().url(url).method(method, body).header("Accept", "application/json").build()
        return client.newCall(request).execute().use { result ->
            val data = result.peekBody(32_768L).string()
            val formatted = runCatching { JSONObject(data).toString(2) }
                .recoverCatching { JSONArray(data).toString(2) }.getOrDefault(data)
            ApiResponseView(
                code = result.code,
                elapsedMs = android.os.SystemClock.elapsedRealtime() - start,
                headers = result.headers.names().joinToString("\n") { "$it: ${result.header(it)}" },
                body = formatted,
            )
        }
    }
}

@Composable
internal fun ApiWorkbench(
    state: WorkspaceState,
    model: WorkspaceModel,
    windowMode: WindowMode,
    onOpenProjects: () -> Unit,
    onExport: (String) -> Unit,
) {
    val project = state.project
    val context = LocalContext.current

    Column(Modifier.fillMaxSize().background(BgCanvas)) {
        // Header
        Row(
            Modifier
                .fillMaxWidth()
                .background(BgSurface)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("API Workbench", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    project?.let { "${it.name} · OpenAPI 3.1" } ?: "Belum ada proyek dipilih",
                    color = TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            if (state.url != null) {
                StatusPill(state.url.removePrefix("http://"), AccentMint, AccentMintDim, BorderStrong, dot = AccentMint)
            } else if (project != null) {
                StatusPill("Server berhenti", TextMuted, BgElevated, BorderSubtle)
            }
        }
        HorizontalDivider(color = BorderSubtle)

        if (project == null) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Pilih proyek terlebih dahulu", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Dokumentasi OpenAPI dan penguji request lokal terhubung ke proyek yang sedang dibuka.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                    )
                    Button(
                        onClick = onOpenProjects,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                    ) { Text("Buka Daftar Proyek") }
                }
            }
            return
        }

        var document by remember(project.id) { mutableStateOf<String?>(null) }
        LaunchedEffect(project.id) { document = model.apiSpec(project) }
        val operations = remember(document) {
            runCatching {
                val paths = JSONObject(document.orEmpty()).getJSONObject("paths")
                paths.keys().asSequence().flatMap { path ->
                    val entry = paths.getJSONObject(path)
                    entry.keys().asSequence().filter { it in setOf("get", "post", "patch", "put", "delete", "head") }.map { key ->
                        val definition = entry.getJSONObject(key)
                        val example = definition.optJSONObject("requestBody")?.optJSONObject("content")
                            ?.optJSONObject("application/json")?.opt("example")?.toString().orEmpty()
                        val responses = definition.optJSONObject("responses")
                        ApiOperation(
                            key.uppercase(), path, definition.optString("summary"), example,
                            responses?.keys()?.asSequence()?.joinToString(" · ") { code ->
                                "$code ${responses.optJSONObject(code)?.optString("description").orEmpty()}"
                            }.orEmpty(),
                        )
                    }
                }.toList()
            }.getOrDefault(emptyList())
        }

        var method by rememberSaveable(project.id) { mutableStateOf("GET") }
        var path by rememberSaveable(project.id) { mutableStateOf(if (project.stack.hasApi) "/api/notes" else "/") }
        var body by rememberSaveable(project.id) { mutableStateOf("") }
        var response by remember(project.id) { mutableStateOf<ApiResponseView?>(null) }
        var showHeaders by remember { mutableStateOf(false) }
        var loading by remember { mutableStateOf(false) }
        var picker by remember { mutableStateOf(false) }
        val client = remember { ProjectApiClient() }
        val scope = rememberCoroutineScope()

        fun sendRequest() {
            val base = state.url ?: return
            val m = method
            val p = path
            val b = body
            loading = true
            scope.launch {
                response = withContext(Dispatchers.IO) {
                    runCatching { client.request(base, m, p, b) }
                        .getOrElse { ApiResponseView(null, 0, "", "", it.message ?: "Request gagal.") }
                }
                loading = false
            }
        }

        val endpointsPane: @Composable (Modifier) -> Unit = { mod ->
            Column(mod.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    SectionLabel("Endpoints (${operations.size})", modifier = Modifier.weight(1f))
                    if (document != null) {
                        Text(
                            "Ekspor JSON",
                            color = AccentCyan,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.clickable { document?.let(onExport) }.padding(4.dp),
                        )
                    }
                }
                if (operations.isEmpty()) {
                    SurfaceCard(Modifier.fillMaxWidth()) {
                        Text(
                            "Tambahkan openapi.json ke root proyek untuk menampilkan daftar endpoint otomatis.",
                            color = TextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                } else {
                    operations.forEach { op ->
                        val active = method == op.method && path == op.path.replace("{id}", "1")
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) BgHover else BgSurface)
                                .border(1.dp, if (active) AccentMint else BorderSubtle, RoundedCornerShape(10.dp))
                                .clickable {
                                    method = op.method
                                    path = op.path.replace("{id}", "1")
                                    body = op.example
                                }
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MethodBadge(op.method)
                                Text(
                                    op.path,
                                    color = TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (op.summary.isNotBlank()) Text(op.summary, color = TextSecondary, fontSize = 11.sp)
                            if (op.responses.isNotBlank()) Text(op.responses, color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }

        val runnerPane: @Composable (Modifier) -> Unit = { mod ->
            Column(mod.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionLabel("Request Lokal")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box {
                        OutlinedButton(
                            onClick = { picker = true },
                            shape = RoundedCornerShape(9.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                        ) {
                            Text("$method v", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        DropdownMenu(picker, { picker = false }) {
                            listOf("GET", "POST", "PATCH", "PUT", "DELETE", "HEAD").forEach {
                                DropdownMenuItem(text = { Text(it, fontFamily = FontFamily.Monospace) }, onClick = { method = it; picker = false })
                            }
                        }
                    }
                    OutlinedTextField(
                        value = path,
                        onValueChange = { path = it },
                        label = { Text("Path relatif") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                        shape = RoundedCornerShape(9.dp),
                    )
                }
                if (method in setOf("POST", "PUT", "PATCH")) {
                    OutlinedTextField(
                        value = body,
                        onValueChange = { body = it },
                        label = { Text("Body JSON") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 4,
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                        shape = RoundedCornerShape(9.dp),
                    )
                }
                Button(
                    onClick = ::sendRequest,
                    enabled = state.url != null && !loading && path.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(9.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                ) {
                    Text(if (loading) "Mengirim…" else "Kirim Request  ->", fontWeight = FontWeight.SemiBold)
                }
                if (state.url == null) {
                    Text("Jalankan proyek dari tab Proyek untuk mengirim request lokal.", color = TextMuted, fontSize = 12.sp)
                }

                response?.let { res ->
                    SurfaceCard(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val ok = res.code != null && res.code in 200..299
                            val codeLabel = res.code?.let { "HTTP $it" } ?: "ERROR"
                            StatusPill(
                                label = codeLabel,
                                fg = if (ok) AccentMint else AccentCoral,
                                bg = if (ok) AccentMintDim else AccentCoralDim,
                                border = if (ok) BorderStrong else AccentCoralBorder,
                                dot = if (ok) AccentMint else AccentCoral,
                            )
                            if (res.code != null) {
                                Text("${res.elapsedMs} ms", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                            }
                            Spacer(Modifier.weight(1f))
                            if (res.headers.isNotBlank()) {
                                Text(
                                    if (showHeaders) "Body" else "Headers",
                                    color = TextSecondary,
                                    fontSize = 11.sp,
                                    modifier = Modifier.clickable { showHeaders = !showHeaders }.padding(4.dp),
                                )
                            }
                            Text(
                                "Salin",
                                color = AccentCyan,
                                fontSize = 11.sp,
                                modifier = Modifier.clickable {
                                    copyToClipboard(context, "Respons API", res.error ?: if (showHeaders) res.headers else res.body)
                                }.padding(4.dp),
                            )
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .background(BgEditor, RoundedCornerShape(8.dp))
                                .border(1.dp, BorderSubtle, RoundedCornerShape(8.dp))
                                .horizontalScroll(rememberScrollState())
                                .padding(12.dp),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = res.error ?: (if (showHeaders) res.headers else res.body).ifBlank { "(Body kosong)" },
                                    color = if (res.error != null) AccentCoral else TextPrimary,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 17.sp,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (windowMode.isWide) {
            Row(Modifier.fillMaxSize()) {
                endpointsPane(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState()))
                VerticalDivider(color = BorderSubtle)
                runnerPane(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()))
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                endpointsPane(Modifier.fillMaxWidth())
                HorizontalDivider(color = BorderSubtle)
                runnerPane(Modifier.fillMaxWidth())
            }
        }
    }
}
