package id.narutama.webkit

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

internal data class DbTableInfo(
    val schema: String,
    val name: String,
    val type: String, // TABLE or VIEW
    val approxRows: Long,
) {
    val qualified get() = "$schema.$name"
}

internal data class DbColumnInfo(
    val name: String,
    val dataType: String,
    val nullable: Boolean,
    val defaultValue: String?,
    val isPrimaryKey: Boolean,
)

internal data class DbIndexInfo(
    val name: String,
    val definition: String,
)

internal data class DbQueryResult(
    val columns: List<String> = emptyList(),
    val rows: List<List<String?>> = emptyList(),
    val message: String = "",
    val elapsedMs: Long = 0L,
)

internal data class DbTableColumnDraft(
    val name: String,
    val type: String,
    val nullable: Boolean,
    val defaultExpr: String,
)

internal class PostgresStudio(private val app: Application, private val runtime: WorkspaceRuntime) {
    private val store = ProjectStore(app)

    fun listDatabases(project: WebProject, env: Map<String, String>): List<String> {
        val res = query(
            project, env, env["NARUTAMA_DB_NAME"].orEmpty().ifBlank { "postgres" },
            "SELECT datname FROM pg_database WHERE datistemplate = false ORDER BY datname;",
        )
        return res.rows.mapNotNull { it.firstOrNull()?.takeIf(String::isNotBlank) }
    }

    fun listTables(project: WebProject, env: Map<String, String>, database: String): List<DbTableInfo> {
        val sql = """
            SELECT t.table_schema, t.table_name,
                   CASE WHEN t.table_type = 'VIEW' THEN 'VIEW' ELSE 'TABLE' END AS kind,
                   COALESCE(s.n_live_tup, 0) AS est_rows
            FROM information_schema.tables t
            LEFT JOIN pg_stat_user_tables s
              ON s.schemaname = t.table_schema AND s.relname = t.table_name
            WHERE t.table_schema NOT IN ('pg_catalog', 'information_schema')
            ORDER BY t.table_schema, t.table_name;
        """.trimIndent()
        return query(project, env, database, sql).rows.mapNotNull { row ->
            val schema = row.getOrNull(0) ?: return@mapNotNull null
            val name = row.getOrNull(1) ?: return@mapNotNull null
            val kind = row.getOrNull(2) ?: "TABLE"
            val est = row.getOrNull(3)?.toLongOrNull() ?: 0L
            DbTableInfo(schema, name, kind, est)
        }
    }

    fun listColumns(project: WebProject, env: Map<String, String>, database: String, table: DbTableInfo): List<DbColumnInfo> {
        val sql = """
            SELECT c.column_name, c.udt_name ||
                   CASE WHEN c.character_maximum_length IS NOT NULL THEN '(' || c.character_maximum_length || ')' ELSE '' END AS dtype,
                   c.is_nullable,
                   c.column_default,
                   EXISTS (
                     SELECT 1
                     FROM information_schema.table_constraints tc
                     JOIN information_schema.key_column_usage kcu
                       ON tc.constraint_name = kcu.constraint_name
                      AND tc.table_schema = kcu.table_schema
                     WHERE tc.constraint_type = 'PRIMARY KEY'
                       AND tc.table_schema = c.table_schema
                       AND tc.table_name = c.table_name
                       AND kcu.column_name = c.column_name
                   ) AS is_pk
            FROM information_schema.columns c
            WHERE c.table_schema = ${qLit(table.schema)} AND c.table_name = ${qLit(table.name)}
            ORDER BY c.ordinal_position;
        """.trimIndent()
        return query(project, env, database, sql).rows.mapNotNull { row ->
            val name = row.getOrNull(0) ?: return@mapNotNull null
            DbColumnInfo(
                name = name,
                dataType = row.getOrNull(1).orEmpty(),
                nullable = row.getOrNull(2) == "YES",
                defaultValue = row.getOrNull(3),
                isPrimaryKey = row.getOrNull(4) == "t" || row.getOrNull(4) == "true",
            )
        }
    }

    fun listIndexes(project: WebProject, env: Map<String, String>, database: String, table: DbTableInfo): List<DbIndexInfo> {
        val sql = """
            SELECT indexname, indexdef
            FROM pg_indexes
            WHERE schemaname = ${qLit(table.schema)} AND tablename = ${qLit(table.name)}
            ORDER BY indexname;
        """.trimIndent()
        return query(project, env, database, sql).rows.mapNotNull { row ->
            val name = row.getOrNull(0) ?: return@mapNotNull null
            DbIndexInfo(name, row.getOrNull(1).orEmpty())
        }
    }

    fun fetchRows(
        project: WebProject,
        env: Map<String, String>,
        database: String,
        table: DbTableInfo,
        filterColumn: String?,
        filterText: String,
        sortColumn: String?,
        sortAsc: Boolean,
        page: Int,
        pageSize: Int = 50,
    ): Pair<DbQueryResult, Long> {
        val target = "${qId(table.schema)}.${qId(table.name)}"
        val whereClause = if (!filterColumn.isNullOrBlank() && filterText.isNotBlank()) {
            " WHERE CAST(${qId(filterColumn)} AS TEXT) ILIKE ${qLit("%$filterText%")}"
        } else ""
        val countRes = query(project, env, database, "SELECT count(*) FROM $target$whereClause;")
        val total = countRes.rows.firstOrNull()?.firstOrNull()?.toLongOrNull() ?: 0L

        val orderClause = if (!sortColumn.isNullOrBlank()) {
            " ORDER BY ${qId(sortColumn)} ${if (sortAsc) "ASC" else "DESC"}"
        } else if (table.type == "TABLE") " ORDER BY ctid ASC" else ""

        val offset = (page.coerceAtLeast(0)) * pageSize
        val selectCols = if (table.type == "TABLE") "ctid::text AS __ctid, *" else "*"
        val res = query(project, env, database, "SELECT $selectCols FROM $target$whereClause$orderClause LIMIT $pageSize OFFSET $offset;")
        return res to total
    }

    fun insertRow(
        project: WebProject,
        env: Map<String, String>,
        database: String,
        table: DbTableInfo,
        columns: List<DbColumnInfo>,
        values: Map<String, String>,
    ): DbQueryResult {
        val entries = columns.mapNotNull { col ->
            val raw = values[col.name]
            val isAuto = col.defaultValue?.startsWith("nextval(") == true
            if (raw.isNullOrEmpty() && isAuto) return@mapNotNull null
            if (raw == null) return@mapNotNull null
            val sqlVal = if (raw.equals("NULL", ignoreCase = true) || (raw.isEmpty() && col.nullable)) "NULL" else qLit(raw)
            qId(col.name) to sqlVal
        }
        val target = "${qId(table.schema)}.${qId(table.name)}"
        val sql = if (entries.isEmpty()) "INSERT INTO $target DEFAULT VALUES;"
        else "INSERT INTO $target (${entries.joinToString(", ") { it.first }}) VALUES (${entries.joinToString(", ") { it.second }});"
        return query(project, env, database, sql)
    }

    fun updateRow(
        project: WebProject,
        env: Map<String, String>,
        database: String,
        table: DbTableInfo,
        columns: List<DbColumnInfo>,
        ctid: String?,
        originalRow: Map<String, String?>,
        values: Map<String, String>,
    ): DbQueryResult {
        val target = "${qId(table.schema)}.${qId(table.name)}"
        val sets = columns.mapNotNull { col ->
            val raw = values[col.name] ?: return@mapNotNull null
            val orig = originalRow[col.name]
            val isNullInput = raw.equals("NULL", ignoreCase = true) || (raw.isEmpty() && col.nullable && orig == null)
            if (!isNullInput && raw == orig) return@mapNotNull null
            if (isNullInput && orig == null) return@mapNotNull null
            "${qId(col.name)} = ${if (isNullInput) "NULL" else qLit(raw)}"
        }
        require(sets.isNotEmpty()) { "Tidak ada kolom yang diubah." }
        val where = rowLocator(columns, ctid, originalRow)
        return query(project, env, database, "UPDATE $target SET ${sets.joinToString(", ")} WHERE $where;")
    }

    fun deleteRow(
        project: WebProject,
        env: Map<String, String>,
        database: String,
        table: DbTableInfo,
        columns: List<DbColumnInfo>,
        ctid: String?,
        originalRow: Map<String, String?>,
    ): DbQueryResult {
        val target = "${qId(table.schema)}.${qId(table.name)}"
        val where = rowLocator(columns, ctid, originalRow)
        return query(project, env, database, "DELETE FROM $target WHERE $where;")
    }

    fun createTable(
        project: WebProject,
        env: Map<String, String>,
        database: String,
        schema: String,
        tableName: String,
        columns: List<DbTableColumnDraft>,
    ): DbQueryResult {
        require(tableName.isNotBlank() && columns.isNotEmpty()) { "Nama tabel dan minimal satu kolom wajib diisi." }
        val defs = columns.map { col ->
            require(col.name.isNotBlank()) { "Semua kolom harus memiliki nama." }
            buildString {
                append(qId(col.name.trim())).append(' ').append(col.type.trim())
                if (!col.type.contains("PRIMARY KEY", ignoreCase = true)) {
                    if (!col.nullable) append(" NOT NULL")
                    if (col.defaultExpr.isNotBlank()) append(" DEFAULT ").append(col.defaultExpr.trim())
                }
            }
        }
        val sql = "CREATE TABLE ${qId(schema)}.${qId(tableName.trim())} (\n  ${defs.joinToString(",\n  ")}\n);"
        return query(project, env, database, sql)
    }

    fun addColumn(
        project: WebProject,
        env: Map<String, String>,
        database: String,
        table: DbTableInfo,
        col: DbTableColumnDraft,
    ): DbQueryResult {
        require(col.name.isNotBlank()) { "Nama kolom wajib diisi." }
        val sql = buildString {
            append("ALTER TABLE ").append(qId(table.schema)).append('.').append(qId(table.name))
            append(" ADD COLUMN ").append(qId(col.name.trim())).append(' ').append(col.type.trim())
            if (!col.nullable) append(" NOT NULL")
            if (col.defaultExpr.isNotBlank()) append(" DEFAULT ").append(col.defaultExpr.trim())
            append(';')
        }
        return query(project, env, database, sql)
    }

    fun dropColumn(project: WebProject, env: Map<String, String>, database: String, table: DbTableInfo, columnName: String): DbQueryResult =
        query(project, env, database, "ALTER TABLE ${qId(table.schema)}.${qId(table.name)} DROP COLUMN ${qId(columnName)};")

    fun truncateTable(project: WebProject, env: Map<String, String>, database: String, table: DbTableInfo): DbQueryResult =
        query(project, env, database, "TRUNCATE TABLE ${qId(table.schema)}.${qId(table.name)} RESTART IDENTITY;")

    fun dropTable(project: WebProject, env: Map<String, String>, database: String, table: DbTableInfo): DbQueryResult =
        query(project, env, database, "DROP ${if (table.type == "VIEW") "VIEW" else "TABLE"} ${qId(table.schema)}.${qId(table.name)};")

    fun query(project: WebProject, env: Map<String, String>, database: String, sql: String): DbQueryResult {
        val folder = Files.createTempDirectory(app.cacheDir.toPath(), "dbs-").toFile()
        val started = SystemClock.elapsedRealtime()
        try {
            val sqlFile = File(folder, "query.sql").apply { writeText(sql) }
            val outFile = File(folder, "out.csv")
            val errFile = File(folder, "err.log")
            val port = env["NARUTAMA_DB_PORT"] ?: throw IOException("Port PostgreSQL tidak tersedia.")
            val password = env["NARUTAMA_DB_ADMIN"] ?: throw IOException("Kredensial PostgreSQL tidak tersedia.")
            val dbName = database.ifBlank { env["NARUTAMA_DB_NAME"].orEmpty().ifBlank { "postgres" } }
            val cmd = runtime.guest(
                runtime.prepare(), store.source(project), folder,
                listOf("-b", "${folder.path}:/narutama"),
                "/usr/lib/postgresql/17/bin/psql",
                "-X", "--csv",
                "-P", "null=$NULL_MARKER",
                "-P", "footer=off",
                "-v", "ON_ERROR_STOP=1",
                "-h", "127.0.0.1", "-p", port, "-U", "postgres", "-d", dbName,
                "-f", "/narutama/${sqlFile.name}",
            ).redirectErrorStream(false).redirectOutput(outFile).redirectError(errFile).apply {
                environment()["PGPASSWORD"] = password
            }
            val proc = cmd.start()
            try {
                proc.outputStream.close()
                if (!proc.waitFor(30, TimeUnit.SECONDS)) {
                    throw IOException("Query melewati batas waktu (30 detik).")
                }
                val elapsed = SystemClock.elapsedRealtime() - started
                val errText = errFile.readText().replace(password, "[hidden]").trim()
                if (proc.exitValue() != 0) {
                    throw IOException(errText.ifBlank { "Query gagal (kode ${proc.exitValue()})." })
                }
                val rawOut = outFile.inputStream().bufferedReader().use { r ->
                    val buf = CharArray(512_000)
                    val n = r.read(buf).coerceAtLeast(0)
                    buf.concatToString(0, n)
                }
                if (rawOut.isBlank()) {
                    return DbQueryResult(message = errText.ifBlank { "OK (tanpa output)" }, elapsedMs = elapsed)
                }
                val trimmed = rawOut.trim()
                // Detect command tags without result set (e.g. INSERT 0 1, CREATE TABLE, UPDATE 1)
                if (!trimmed.contains(',') && !trimmed.contains('\n') && COMMAND_TAG.matches(trimmed)) {
                    return DbQueryResult(message = trimmed, elapsedMs = elapsed)
                }
                val parsed = parseCsv(rawOut)
                if (parsed.isEmpty()) return DbQueryResult(message = trimmed, elapsedMs = elapsed)
                val header = parsed.first().map { it.orEmpty() }
                val body = parsed.drop(1).filterNot { row ->
                    row.size == 1 && row[0]?.let { COMMAND_TAG.matches(it.trim()) } == true
                }
                return DbQueryResult(
                    columns = header,
                    rows = body,
                    message = "${body.size} baris · ${elapsed} ms",
                    elapsedMs = elapsed,
                )
            } finally {
                if (proc.isAlive) { proc.destroyForcibly(); proc.waitFor(2, TimeUnit.SECONDS) }
            }
        } finally {
            removeTree(folder)
        }
    }

    private fun rowLocator(columns: List<DbColumnInfo>, ctid: String?, originalRow: Map<String, String?>): String {
        val pks = columns.filter { it.isPrimaryKey }
        if (pks.isNotEmpty() && pks.all { originalRow[it.name] != null }) {
            return pks.joinToString(" AND ") { "${qId(it.name)} = ${qLit(originalRow[it.name]!!)}" }
        }
        if (!ctid.isNullOrBlank()) return "ctid = ${qLit(ctid)}::tid"
        return columns.joinToString(" AND ") { col ->
            val v = originalRow[col.name]
            if (v == null) "${qId(col.name)} IS NULL" else "${qId(col.name)} = ${qLit(v)}"
        }
    }

    companion object {
        private const val NULL_MARKER = "__NARUTAMA_SQL_NULL__"
        private val COMMAND_TAG = Regex("^(INSERT|UPDATE|DELETE|CREATE|ALTER|DROP|TRUNCATE|GRANT|REVOKE|SET|BEGIN|COMMIT|ROLLBACK|COMMENT|COPY|DO|VACUUM|ANALYZE)(\\s+.*)?$")

        fun qId(ident: String): String = "\"${ident.replace("\"", "\"\"")}\""
        fun qLit(value: String): String = "'${value.replace("'", "''")}'"

        fun toCsv(columns: List<String>, rows: List<List<String?>>): String = buildString {
            fun esc(v: String?): String {
                if (v == null) return ""
                return if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
                    "\"${v.replace("\"", "\"\"")}\""
                } else v
            }
            appendLine(columns.joinToString(",", transform = ::esc))
            rows.forEach { r -> appendLine(r.joinToString(",", transform = ::esc)) }
        }

        internal fun parseCsv(input: String): List<List<String?>> {
            val rows = mutableListOf<List<String?>>()
            var row = mutableListOf<String?>()
            val cell = StringBuilder()
            var inQuotes = false
            var i = 0
            while (i < input.length) {
                val c = input[i]
                if (inQuotes) {
                    if (c == '"') {
                        if (i + 1 < input.length && input[i + 1] == '"') {
                            cell.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        cell.append(c)
                    }
                } else {
                    when (c) {
                        '"' -> inQuotes = true
                        ',' -> {
                            row.add(cell.toString().let { if (it == NULL_MARKER) null else it })
                            cell.clear()
                        }
                        '\r' -> Unit
                        '\n' -> {
                            row.add(cell.toString().let { if (it == NULL_MARKER) null else it })
                            cell.clear()
                            rows.add(row)
                            row = mutableListOf()
                        }
                        else -> cell.append(c)
                    }
                }
                i++
            }
            if (cell.isNotEmpty() || row.isNotEmpty()) {
                row.add(cell.toString().let { if (it == NULL_MARKER) null else it })
                rows.add(row)
            }
            return rows
        }
    }
}

internal data class DbUiState(
    val database: String = "",
    val databases: List<String> = emptyList(),
    val tables: List<DbTableInfo> = emptyList(),
    val selectedTable: DbTableInfo? = null,
    val columns: List<DbColumnInfo> = emptyList(),
    val indexes: List<DbIndexInfo> = emptyList(),
    val grid: DbQueryResult = DbQueryResult(),
    val totalRows: Long = 0L,
    val page: Int = 0,
    val sortColumn: String? = null,
    val sortAsc: Boolean = true,
    val filterColumn: String? = null,
    val filterText: String = "",
    val sqlResult: DbQueryResult? = null,
    val sqlHistory: List<String> = emptyList(),
    val busy: Boolean = false,
    val notice: String? = null,
    val error: String? = null,
)

internal class DatabaseModel(application: Application) : AndroidViewModel(application) {
    private val studio = PostgresStudio(application, WorkspaceRuntime(application))
    private val mutable = MutableStateFlow(DbUiState())
    val state = mutable.asStateFlow()

    fun reset() { mutable.value = DbUiState() }

    fun connect(project: WebProject, env: Map<String, String>) {
        if (state.value.busy) return
        val initialDb = state.value.database.ifBlank { env["NARUTAMA_DB_NAME"].orEmpty().ifBlank { "catatan" } }
        mutable.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                val (dbs, tables) = withContext(Dispatchers.IO) {
                    val list = runCatching { studio.listDatabases(project, env) }.getOrDefault(listOf(initialDb))
                    val active = if (initialDb in list) initialDb else list.firstOrNull() ?: initialDb
                    list to studio.listTables(project, env, active)
                }
                val activeDb = if (initialDb in dbs) initialDb else dbs.firstOrNull() ?: initialDb
                val keep = state.value.selectedTable?.takeIf { prev -> tables.any { it.qualified == prev.qualified } }
                    ?: tables.firstOrNull()
                mutable.update {
                    it.copy(database = activeDb, databases = dbs, tables = tables, selectedTable = keep, busy = false)
                }
                if (keep != null) loadTable(project, env, keep, resetPage = true)
            } catch (e: Exception) {
                mutable.update { it.copy(busy = false, error = e.message ?: "Gagal terhubung ke PostgreSQL.") }
            }
        }
    }

    fun selectDatabase(project: WebProject, env: Map<String, String>, db: String) {
        mutable.update { it.copy(database = db, selectedTable = null, columns = emptyList(), indexes = emptyList(), grid = DbQueryResult()) }
        connect(project, env)
    }

    fun loadTable(
        project: WebProject,
        env: Map<String, String>,
        table: DbTableInfo,
        resetPage: Boolean = false,
        page: Int = if (resetPage) 0 else state.value.page,
        sortColumn: String? = if (resetPage) null else state.value.sortColumn,
        sortAsc: Boolean = if (resetPage) true else state.value.sortAsc,
        filterColumn: String? = if (resetPage) null else state.value.filterColumn,
        filterText: String = if (resetPage) "" else state.value.filterText,
    ) {
        val db = state.value.database.ifBlank { env["NARUTAMA_DB_NAME"].orEmpty().ifBlank { "catatan" } }
        mutable.update {
            it.copy(
                selectedTable = table, page = page, sortColumn = sortColumn, sortAsc = sortAsc,
                filterColumn = filterColumn, filterText = filterText, busy = true, error = null,
            )
        }
        viewModelScope.launch {
            try {
                val (cols, idxs, dataPair) = withContext(Dispatchers.IO) {
                    val c = studio.listColumns(project, env, db, table)
                    val ix = studio.listIndexes(project, env, db, table)
                    val d = studio.fetchRows(project, env, db, table, filterColumn, filterText, sortColumn, sortAsc, page)
                    Triple(c, ix, d)
                }
                mutable.update {
                    it.copy(
                        columns = cols, indexes = idxs,
                        grid = dataPair.first, totalRows = dataPair.second,
                        filterColumn = filterColumn ?: cols.firstOrNull()?.name,
                        busy = false,
                    )
                }
            } catch (e: Exception) {
                mutable.update { it.copy(busy = false, error = e.message ?: "Gagal memuat tabel.") }
            }
        }
    }

    fun insertRow(project: WebProject, env: Map<String, String>, values: Map<String, String>) {
        val s = state.value
        val table = s.selectedTable ?: return
        runMutation(project, env, "Baris ditambahkan.") {
            studio.insertRow(project, env, s.database, table, s.columns, values)
        }
    }

    fun updateRow(project: WebProject, env: Map<String, String>, ctid: String?, original: Map<String, String?>, values: Map<String, String>) {
        val s = state.value
        val table = s.selectedTable ?: return
        runMutation(project, env, "Baris diperbarui.") {
            studio.updateRow(project, env, s.database, table, s.columns, ctid, original, values)
        }
    }

    fun deleteRow(project: WebProject, env: Map<String, String>, ctid: String?, original: Map<String, String?>) {
        val s = state.value
        val table = s.selectedTable ?: return
        runMutation(project, env, "Baris dihapus.") {
            studio.deleteRow(project, env, s.database, table, s.columns, ctid, original)
        }
    }

    fun createTable(project: WebProject, env: Map<String, String>, name: String, cols: List<DbTableColumnDraft>) {
        val db = state.value.database
        runSchemaOp(project, env, "Tabel $name dibuat.") {
            studio.createTable(project, env, db, "public", name, cols)
        }
    }

    fun addColumn(project: WebProject, env: Map<String, String>, col: DbTableColumnDraft) {
        val s = state.value
        val table = s.selectedTable ?: return
        runMutation(project, env, "Kolom ${col.name} ditambahkan.") {
            studio.addColumn(project, env, s.database, table, col)
        }
    }

    fun dropColumn(project: WebProject, env: Map<String, String>, columnName: String) {
        val s = state.value
        val table = s.selectedTable ?: return
        runMutation(project, env, "Kolom $columnName dihapus.") {
            studio.dropColumn(project, env, s.database, table, columnName)
        }
    }

    fun truncateTable(project: WebProject, env: Map<String, String>) {
        val s = state.value
        val table = s.selectedTable ?: return
        runMutation(project, env, "Tabel ${table.name} dikosongkan.") {
            studio.truncateTable(project, env, s.database, table)
        }
    }

    fun dropTable(project: WebProject, env: Map<String, String>) {
        val s = state.value
        val table = s.selectedTable ?: return
        runSchemaOp(project, env, "Tabel ${table.name} dihapus.") {
            studio.dropTable(project, env, s.database, table)
        }
    }

    fun runSql(project: WebProject, env: Map<String, String>, sql: String) {
        val clean = sql.trim()
        if (clean.isEmpty() || state.value.busy) return
        val db = state.value.database.ifBlank { env["NARUTAMA_DB_NAME"].orEmpty().ifBlank { "catatan" } }
        mutable.update {
            it.copy(
                busy = true, error = null, notice = null,
                sqlHistory = (listOf(clean) + it.sqlHistory.filterNot { h -> h == clean }).take(20),
            )
        }
        viewModelScope.launch {
            try {
                val res = withContext(Dispatchers.IO) { studio.query(project, env, db, clean) }
                mutable.update { it.copy(sqlResult = res, busy = false, notice = res.message) }
                if (clean.uppercase().let { it.startsWith("CREATE") || it.startsWith("DROP") || it.startsWith("ALTER") }) {
                    val tables = withContext(Dispatchers.IO) { runCatching { studio.listTables(project, env, db) }.getOrNull() }
                    if (tables != null) mutable.update { it.copy(tables = tables) }
                }
            } catch (e: Exception) {
                mutable.update { it.copy(busy = false, error = e.message ?: "Query gagal.") }
            }
        }
    }

    private fun runMutation(project: WebProject, env: Map<String, String>, okMsg: String, block: () -> Unit) {
        if (state.value.busy) return
        val table = state.value.selectedTable ?: return
        mutable.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                mutable.update { it.copy(busy = false, notice = okMsg) }
                loadTable(project, env, table)
            } catch (e: Exception) {
                mutable.update { it.copy(busy = false, error = e.message ?: "Operasi gagal.") }
            }
        }
    }

    private fun runSchemaOp(project: WebProject, env: Map<String, String>, okMsg: String, block: () -> Unit) {
        if (state.value.busy) return
        mutable.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                mutable.update { it.copy(busy = false, notice = okMsg) }
                connect(project, env)
            } catch (e: Exception) {
                mutable.update { it.copy(busy = false, error = e.message ?: "Operasi skema gagal.") }
            }
        }
    }
}
