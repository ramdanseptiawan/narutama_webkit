package id.narutama.webkit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class DbTab(val label: String) {
    DATA("Data"),
    STRUCTURE("Structure"),
    QUERY("SQL Query"),
}

private val PG_TYPES = listOf(
    "SERIAL PRIMARY KEY",
    "BIGSERIAL PRIMARY KEY",
    "TEXT",
    "VARCHAR(255)",
    "INTEGER",
    "BIGINT",
    "BOOLEAN",
    "NUMERIC",
    "TIMESTAMPTZ",
    "DATE",
    "JSONB",
    "UUID",
)

@Composable
internal fun DatabasePanel(
    project: WebProject,
    runState: RunState,
    dbEnv: Map<String, String>?,
    model: DatabaseModel,
    wide: Boolean,
    canRun: Boolean,
    onRunProject: () -> Unit,
    onBackupDb: () -> Unit,
    onRestoreDb: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val supportsPostgres = project.stack.hasDatabase
    if (!supportsPostgres) {
        Box(modifier.fillMaxSize().background(BgCanvas).padding(24.dp), contentAlignment = Alignment.Center) {
            SurfaceCard(Modifier.widthIn(max = 420.dp).fillMaxWidth()) {
                SectionLabel("Database Manager")
                Text("Stack ini tidak memakai PostgreSQL", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Database Manager (PostgreSQL 17 · gaya Navicat) tersedia untuk template React, React + Go, Express Backend, dan Laravel.",
                    color = TextSecondary, fontSize = 12.sp, lineHeight = 18.sp,
                )
            }
        }
        return
    }

    if (runState != RunState.RUNNING || dbEnv == null) {
        Box(modifier.fillMaxSize().background(BgCanvas).padding(24.dp), contentAlignment = Alignment.Center) {
            SurfaceCard(Modifier.widthIn(max = 420.dp).fillMaxWidth(), padding = 18.dp) {
                SectionLabel("Database Manager · PostgreSQL 17")
                Text(
                    if (runState == RunState.STARTING) "Menyiapkan PostgreSQL…" else "PostgreSQL belum berjalan",
                    color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Jalankan proyek (Run) untuk menyalakan PostgreSQL 17 lokal dan membuka browser tabel, editor data CRUD, desainer skema, serta konsol SQL.",
                    color = TextSecondary, fontSize = 12.sp, lineHeight = 18.sp,
                )
                if (runState == RunState.STARTING) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = AccentMint, trackColor = BorderSubtle)
                } else {
                    Button(
                        onClick = onRunProject,
                        enabled = canRun,
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                    ) { Text("Run Proyek", fontWeight = FontWeight.SemiBold) }
                }
            }
        }
        return
    }

    val ui by model.state.collectAsState()
    val context = LocalContext.current
    var tab by rememberSaveable(project.id) { mutableStateOf(DbTab.DATA) }
    var selectedRowIndex by remember(ui.selectedTable?.qualified, ui.page, ui.grid) { mutableStateOf<Int?>(null) }
    var filterDraft by remember(ui.selectedTable?.qualified) { mutableStateOf(ui.filterText) }
    var sqlText by rememberSaveable(project.id) { mutableStateOf("SELECT * FROM public.notes ORDER BY id DESC LIMIT 50;") }

    var createTableOpen by remember { mutableStateOf(false) }
    var addColOpen by remember { mutableStateOf(false) }
    var insertRowOpen by remember { mutableStateOf(false) }
    var editRowOpen by remember { mutableStateOf(false) }
    var confirmDeleteRow by remember { mutableStateOf(false) }
    var confirmTruncate by remember { mutableStateOf(false) }
    var confirmDropTable by remember { mutableStateOf(false) }
    var dropColumnTarget by remember { mutableStateOf<String?>(null) }
    var dbMenuOpen by remember { mutableStateOf(false) }
    var tablePickerOpen by remember { mutableStateOf(false) }
    var filterColMenuOpen by remember { mutableStateOf(false) }

    val port = dbEnv["NARUTAMA_DB_PORT"].orEmpty()
    LaunchedEffect(project.id, port) {
        if (ui.database.isBlank() || ui.tables.isEmpty()) {
            model.connect(project, dbEnv)
        }
    }

    // Separate __ctid helper column from display columns
    val hasCtid = ui.grid.columns.firstOrNull() == "__ctid"
    val displayCols = if (hasCtid) ui.grid.columns.drop(1) else ui.grid.columns
    val displayRows = if (hasCtid) ui.grid.rows.map { it.drop(1) } else ui.grid.rows
    val selectedCtid = selectedRowIndex?.let { idx -> if (hasCtid) ui.grid.rows.getOrNull(idx)?.firstOrNull() else null }
    val selectedRowMap = selectedRowIndex?.let { idx ->
        displayRows.getOrNull(idx)?.let { row -> displayCols.mapIndexed { i, c -> c to row.getOrNull(i) }.toMap() }
    }

    Column(modifier.fillMaxSize().background(BgCanvas)) {
        // Top Navicat-style connection bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(BgSurface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusPill(
                label = "PG17 :$port",
                fg = AccentMint,
                bg = AccentMintDim,
                border = BorderStrong,
                dot = AccentMint,
            )
            Box {
                StatusPill(
                    label = "db: ${ui.database.ifBlank { "…" }} v",
                    fg = AccentCyan,
                    bg = AccentCyanDim,
                    border = AccentCyanBorder,
                    onClick = { dbMenuOpen = true },
                )
                DropdownMenu(dbMenuOpen, { dbMenuOpen = false }) {
                    ui.databases.forEach { db ->
                        DropdownMenuItem(
                            text = { Text(if (db == ui.database) "● $db" else db, fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                            onClick = { dbMenuOpen = false; model.selectDatabase(project, dbEnv, db) },
                        )
                    }
                }
            }
            if (!wide) {
                Box {
                    StatusPill(
                        label = "tbl: ${ui.selectedTable?.name ?: "Pilih"} v",
                        fg = TextPrimary,
                        bg = BgElevated,
                        border = BorderStrong,
                        onClick = { tablePickerOpen = true },
                    )
                    DropdownMenu(tablePickerOpen, { tablePickerOpen = false }) {
                        ui.tables.forEach { t ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "[${t.type.first()}] ${t.name} (${t.approxRows})",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                    )
                                },
                                onClick = {
                                    tablePickerOpen = false
                                    model.loadTable(project, dbEnv, t, resetPage = true)
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("+ Tabel baru…", color = AccentMint, fontSize = 12.sp) },
                            onClick = { tablePickerOpen = false; createTableOpen = true },
                        )
                    }
                }
            }
            DbBtn("+ Table") { createTableOpen = true }
            DbBtn("Backup") { onBackupDb() }
            DbBtn("Restore") { onRestoreDb() }
            DbBtn("R", enabled = !ui.busy) { model.connect(project, dbEnv) }
        }
        HorizontalDivider(color = BorderSubtle)

        if (ui.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = AccentMint, trackColor = BorderSubtle)
        }
        ui.error?.let {
            Text(
                it,
                color = AccentCoral,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AccentCoralDim.copy(alpha = 0.7f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        ui.notice?.let {
            Text(
                it,
                color = AccentMint,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AccentMintDim.copy(alpha = 0.5f))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }

        Row(Modifier.weight(1f).fillMaxWidth()) {
            // Left Object Navigator (DeX / Wide)
            if (wide) {
                Column(Modifier.width(216.dp).fillMaxHeight().background(BgSurface)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SectionLabel("Tables (${ui.tables.size})", modifier = Modifier.weight(1f))
                        Text("+", color = AccentMint, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { createTableOpen = true }.padding(horizontal = 4.dp))
                    }
                    HorizontalDivider(color = BorderSubtle)
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(ui.tables, key = { it.qualified }) { t ->
                            val selected = ui.selectedTable?.qualified == t.qualified
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (selected) AccentMintDim else Color.Transparent)
                                    .clickable { model.loadTable(project, dbEnv, t, resetPage = true) }
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    if (t.type == "VIEW") "V" else "T",
                                    color = if (t.type == "VIEW") AccentViolet else AccentCyan,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                )
                                Text(
                                    t.name,
                                    color = if (selected) AccentMintBright else TextPrimary,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    t.approxRows.toString(),
                                    color = TextMuted,
                                    fontSize = 9.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
                VerticalDivider(color = BorderSubtle)
            }

            // Right Main Workspace: Data | Structure | SQL Query
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(BgSurface)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DbTab.entries.forEach { item ->
                        val active = tab == item
                        DbBtn(item.label, active = active) {
                            tab = item
                            if (item == DbTab.QUERY && ui.selectedTable != null && sqlText.startsWith("SELECT * FROM public.notes")) {
                                sqlText = "SELECT * FROM ${ui.selectedTable!!.qualified} LIMIT 50;"
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    ui.selectedTable?.let {
                        Text(it.qualified, color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                HorizontalDivider(color = BorderSubtle)

                when (tab) {
                    DbTab.DATA -> {
                        val table = ui.selectedTable
                        if (table == null) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Pilih atau buat tabel untuk melihat data.", color = TextMuted, fontSize = 12.sp)
                            }
                        } else {
                            // CRUD Toolbar
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(BgSurface.copy(alpha = 0.7f))
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val editable = table.type == "TABLE"
                                DbBtn("+ Row", active = true, enabled = editable && !ui.busy) { insertRowOpen = true }
                                DbBtn("Edit", enabled = editable && !ui.busy && selectedRowMap != null) { editRowOpen = true }
                                DbBtn("Delete", danger = true, enabled = editable && !ui.busy && selectedRowMap != null) { confirmDeleteRow = true }
                                DbBtn("CSV", enabled = displayCols.isNotEmpty()) {
                                    copyToClipboard(context, "${table.name}.csv", PostgresStudio.toCsv(displayCols, displayRows))
                                }
                                DbBtn("Truncate", danger = true, enabled = editable && !ui.busy) { confirmTruncate = true }
                                DbBtn("Drop", danger = true, enabled = !ui.busy) { confirmDropTable = true }
                                DbBtn("Refresh", enabled = !ui.busy) { model.loadTable(project, dbEnv, table) }
                            }
                            HorizontalDivider(color = BorderSubtle)

                            // Filter bar
                            Row(
                                Modifier.fillMaxWidth().background(BgSurface).padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box {
                                    DbBtn("${ui.filterColumn ?: "Kolom"} v") { filterColMenuOpen = true }
                                    DropdownMenu(filterColMenuOpen, { filterColMenuOpen = false }) {
                                        ui.columns.forEach { col ->
                                            DropdownMenuItem(
                                                text = { Text(col.name, fontFamily = FontFamily.Monospace, fontSize = 11.sp) },
                                                onClick = {
                                                    filterColMenuOpen = false
                                                    model.loadTable(project, dbEnv, table, page = 0, filterColumn = col.name, filterText = filterDraft)
                                                },
                                            )
                                        }
                                    }
                                }
                                OutlinedTextField(
                                    value = filterDraft,
                                    onValueChange = { filterDraft = it },
                                    placeholder = { Text("Filter nilai (ILIKE)…", fontSize = 11.sp, color = TextMuted) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                    textStyle = TextStyle(fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = TextPrimary),
                                    shape = RoundedCornerShape(7.dp),
                                )
                                DbBtn("Cari", enabled = !ui.busy) {
                                    model.loadTable(project, dbEnv, table, page = 0, filterColumn = ui.filterColumn, filterText = filterDraft)
                                }
                                if (ui.filterText.isNotBlank() || filterDraft.isNotBlank()) {
                                    DbBtn("Reset", enabled = !ui.busy) {
                                        filterDraft = ""
                                        model.loadTable(project, dbEnv, table, page = 0, filterColumn = ui.filterColumn, filterText = "")
                                    }
                                }
                            }
                            HorizontalDivider(color = BorderSubtle)

                            // Spreadsheet Data Grid
                            DataGrid(
                                columns = displayCols,
                                pkColumns = ui.columns.filter { it.isPrimaryKey }.map { it.name }.toSet(),
                                rows = displayRows,
                                selectedIndex = selectedRowIndex,
                                sortColumn = ui.sortColumn,
                                sortAsc = ui.sortAsc,
                                onSort = { col ->
                                    val asc = if (ui.sortColumn == col) !ui.sortAsc else true
                                    model.loadTable(project, dbEnv, table, page = 0, sortColumn = col, sortAsc = asc)
                                },
                                onSelectRow = { idx -> selectedRowIndex = if (selectedRowIndex == idx) null else idx },
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )

                            // Pagination footer
                            HorizontalDivider(color = BorderSubtle)
                            val totalPages = ((ui.totalRows + 49) / 50).coerceAtLeast(1)
                            Row(
                                Modifier.fillMaxWidth().background(BgSurface).padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                DbBtn("< Prev", enabled = !ui.busy && ui.page > 0) {
                                    model.loadTable(project, dbEnv, table, page = ui.page - 1)
                                }
                                Text(
                                    "Hal ${ui.page + 1} / $totalPages · ${ui.totalRows} baris",
                                    color = TextSecondary,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.weight(1f),
                                )
                                DbBtn("Next >", enabled = !ui.busy && (ui.page + 1) < totalPages) {
                                    model.loadTable(project, dbEnv, table, page = ui.page + 1)
                                }
                            }
                        }
                    }

                    DbTab.STRUCTURE -> {
                        val table = ui.selectedTable
                        if (table == null) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Pilih tabel untuk melihat strukturnya.", color = TextMuted, fontSize = 12.sp)
                            }
                        } else {
                            LazyColumn(
                                Modifier.weight(1f).fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                item {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        SectionLabel("Kolom (${ui.columns.size})", modifier = Modifier.weight(1f))
                                        if (table.type == "TABLE") {
                                            DbBtn("+ Add Column", active = true) { addColOpen = true }
                                        }
                                    }
                                }
                                items(ui.columns, key = { it.name }) { col ->
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .background(BgSurface, RoundedCornerShape(8.dp))
                                            .border(1.dp, BorderSubtle, RoundedCornerShape(8.dp))
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(col.name, color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                                                if (col.isPrimaryKey) StatusPill("PK", AccentAmber, AccentAmberDim, AccentAmberBorder)
                                            }
                                            Text(
                                                "${col.dataType} · ${if (col.nullable) "NULL" else "NOT NULL"}" +
                                                    (col.defaultValue?.let { " · default: $it" }.orEmpty()),
                                                color = TextSecondary,
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                            )
                                        }
                                        if (table.type == "TABLE" && !col.isPrimaryKey) {
                                            Text(
                                                "×",
                                                color = AccentCoral,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.clickable { dropColumnTarget = col.name }.padding(horizontal = 4.dp),
                                            )
                                        }
                                    }
                                }
                                item { SectionLabel("Indexes (${ui.indexes.size})", modifier = Modifier.padding(top = 6.dp)) }
                                items(ui.indexes, key = { it.name }) { idx ->
                                    SurfaceCard(Modifier.fillMaxWidth(), padding = 10.dp, spacing = 4.dp) {
                                        Text(idx.name, color = AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                                        SelectionContainer {
                                            Text(idx.definition, color = TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    DbTab.QUERY -> {
                        Column(Modifier.weight(1f).fillMaxWidth()) {
                            // Snippet strip
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .background(BgSurface)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val tbl = ui.selectedTable?.qualified ?: "public.notes"
                                val snippets = listOf(
                                    "SELECT *" to "SELECT * FROM $tbl LIMIT 50;",
                                    "COUNT" to "SELECT count(*) FROM $tbl;",
                                    "Tables" to "SELECT table_schema, table_name, table_type FROM information_schema.tables WHERE table_schema NOT IN ('pg_catalog','information_schema');",
                                    "DB Size" to "SELECT pg_database.datname, pg_size_pretty(pg_database_size(pg_database.datname)) AS size FROM pg_database WHERE datistemplate = false;",
                                )
                                snippets.forEach { (label, code) ->
                                    DbBtn(label) { sqlText = code }
                                }
                            }
                            OutlinedTextField(
                                value = sqlText,
                                onValueChange = { sqlText = it },
                                modifier = Modifier.fillMaxWidth().height(130.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TextPrimary),
                                placeholder = { Text("Tulis query SQL PostgreSQL…", color = TextMuted) },
                                shape = RoundedCornerShape(8.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = BgEditor,
                                    unfocusedContainerColor = BgEditor,
                                    focusedBorderColor = AccentMint,
                                    unfocusedBorderColor = BorderSubtle,
                                ),
                            )
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = { model.runSql(project, dbEnv, sqlText) },
                                    enabled = !ui.busy && sqlText.isNotBlank(),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
                                ) { Text("Run SQL  >", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                ui.sqlResult?.let { res ->
                                    Text(res.message, color = TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                    if (res.columns.isNotEmpty()) {
                                        DbBtn("Copy CSV") {
                                            copyToClipboard(context, "query.csv", PostgresStudio.toCsv(res.columns, res.rows))
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = BorderSubtle)
                            val res = ui.sqlResult
                            if (res != null && res.columns.isNotEmpty()) {
                                DataGrid(
                                    columns = res.columns,
                                    pkColumns = emptySet(),
                                    rows = res.rows,
                                    selectedIndex = null,
                                    sortColumn = null,
                                    sortAsc = true,
                                    onSort = null,
                                    onSelectRow = null,
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                )
                            } else {
                                Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                    Text(
                                        res?.message ?: "Tekan Run SQL untuk mengeksekusi query.",
                                        color = if (res != null) AccentMint else TextMuted,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                            if (ui.sqlHistory.isNotEmpty()) {
                                HorizontalDivider(color = BorderSubtle)
                                Row(
                                    Modifier.fillMaxWidth().background(BgSurface).horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 5.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("Hist:", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                    ui.sqlHistory.take(8).forEach { q ->
                                        DbBtn(q.replace('\n', ' ').take(28)) { sqlText = q }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialogs
    if (insertRowOpen && ui.selectedTable != null) {
        RowEditorDialog(
            title = "Insert Row · ${ui.selectedTable!!.name}",
            columns = ui.columns,
            initial = emptyMap(),
            onDismiss = { insertRowOpen = false },
            onSave = { vals ->
                insertRowOpen = false
                model.insertRow(project, dbEnv, vals)
            },
        )
    }
    if (editRowOpen && ui.selectedTable != null && selectedRowMap != null) {
        RowEditorDialog(
            title = "Edit Row · ${ui.selectedTable!!.name}",
            columns = ui.columns,
            initial = selectedRowMap.mapValues { it.value ?: "" },
            onDismiss = { editRowOpen = false },
            onSave = { vals ->
                editRowOpen = false
                model.updateRow(project, dbEnv, selectedCtid, selectedRowMap, vals)
            },
        )
    }
    if (confirmDeleteRow && selectedRowMap != null) {
        AlertDialog(
            onDismissRequest = { confirmDeleteRow = false },
            containerColor = BgSurface,
            title = { Text("Hapus baris terpilih?", color = TextPrimary) },
            text = { Text("Baris yang dipilih akan dihapus permanen dari tabel ${ui.selectedTable?.name}.", color = TextSecondary) },
            confirmButton = {
                Button(
                    onClick = { confirmDeleteRow = false; model.deleteRow(project, dbEnv, selectedCtid, selectedRowMap) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
                ) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteRow = false }) { Text("Batal") } },
        )
    }
    if (confirmTruncate && ui.selectedTable != null) {
        AlertDialog(
            onDismissRequest = { confirmTruncate = false },
            containerColor = BgSurface,
            title = { Text("Kosongkan tabel ${ui.selectedTable!!.name}?", color = TextPrimary) },
            text = { Text("Seluruh baris pada tabel ini akan dihapus (TRUNCATE ... RESTART IDENTITY).", color = TextSecondary) },
            confirmButton = {
                Button(
                    onClick = { confirmTruncate = false; model.truncateTable(project, dbEnv) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
                ) { Text("Truncate") }
            },
            dismissButton = { TextButton(onClick = { confirmTruncate = false }) { Text("Batal") } },
        )
    }
    if (confirmDropTable && ui.selectedTable != null) {
        AlertDialog(
            onDismissRequest = { confirmDropTable = false },
            containerColor = BgSurface,
            title = { Text("Drop ${ui.selectedTable!!.name}?", color = TextPrimary) },
            text = { Text("Tabel/view beserta seluruh datanya akan dihapus permanen.", color = TextSecondary) },
            confirmButton = {
                Button(
                    onClick = { confirmDropTable = false; model.dropTable(project, dbEnv) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
                ) { Text("Drop") }
            },
            dismissButton = { TextButton(onClick = { confirmDropTable = false }) { Text("Batal") } },
        )
    }
    dropColumnTarget?.let { colName ->
        AlertDialog(
            onDismissRequest = { dropColumnTarget = null },
            containerColor = BgSurface,
            title = { Text("Hapus kolom '$colName'?", color = TextPrimary) },
            text = { Text("Semua data pada kolom '$colName' akan hilang.", color = TextSecondary) },
            confirmButton = {
                Button(
                    onClick = { dropColumnTarget = null; model.dropColumn(project, dbEnv, colName) },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentCoralDim, contentColor = AccentCoral),
                ) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { dropColumnTarget = null }) { Text("Batal") } },
        )
    }
    if (createTableOpen) {
        CreateTableDialog(
            onDismiss = { createTableOpen = false },
            onCreate = { name, cols ->
                createTableOpen = false
                model.createTable(project, dbEnv, name, cols)
            },
        )
    }
    if (addColOpen) {
        AddColumnDialog(
            onDismiss = { addColOpen = false },
            onAdd = { col ->
                addColOpen = false
                model.addColumn(project, dbEnv, col)
            },
        )
    }
}

@Composable
private fun DataGrid(
    columns: List<String>,
    pkColumns: Set<String>,
    rows: List<List<String?>>,
    selectedIndex: Int?,
    sortColumn: String?,
    sortAsc: Boolean,
    onSort: ((String) -> Unit)?,
    onSelectRow: ((Int) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val hScroll = rememberScrollState()
    val colWidth = 150.dp
    Column(modifier.background(BgEditor)) {
        // Header row
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(hScroll)
                .background(BgSurface),
        ) {
            Box(Modifier.width(42.dp).padding(vertical = 8.dp, horizontal = 6.dp)) {
                Text("#", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
            columns.forEach { col ->
                val isPk = col in pkColumns
                val sortMark = if (sortColumn == col) (if (sortAsc) " ↑" else " ↓") else ""
                Row(
                    Modifier
                        .width(colWidth)
                        .then(if (onSort != null) Modifier.clickable { onSort(col) } else Modifier)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isPk) Text("PK", color = AccentAmber, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Text(
                        col + sortMark,
                        color = if (sortColumn == col) AccentMint else TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        HorizontalDivider(color = BorderStrong)

        if (rows.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("(0 baris)", color = TextMuted, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                itemsIndexed(rows) { index, row ->
                    val selected = selectedIndex == index
                    val bg = when {
                        selected -> AccentMintDim
                        index % 2 == 1 -> BgSurface.copy(alpha = 0.45f)
                        else -> Color.Transparent
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(hScroll)
                            .background(bg)
                            .then(if (onSelectRow != null) Modifier.clickable { onSelectRow(index) } else Modifier),
                    ) {
                        Box(Modifier.width(42.dp).padding(vertical = 7.dp, horizontal = 6.dp)) {
                            Text("${index + 1}", color = TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                        columns.indices.forEach { cIdx ->
                            val value = row.getOrNull(cIdx)
                            Box(Modifier.width(colWidth).padding(horizontal = 8.dp, vertical = 7.dp)) {
                                Text(
                                    text = value ?: "NULL",
                                    color = if (value == null) TextMuted else TextPrimary,
                                    fontStyle = if (value == null) FontStyle.Italic else FontStyle.Normal,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = BorderSubtle.copy(alpha = 0.5f))
                }
            }
        }
    }
}

@Composable
private fun RowEditorDialog(
    title: String,
    columns: List<DbColumnInfo>,
    initial: Map<String, String>,
    onDismiss: () -> Unit,
    onSave: (Map<String, String>) -> Unit,
) {
    val values = remember { mutableStateMapOf<String, String>().apply { putAll(initial) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BgSurface,
        title = { Text(title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                columns.forEach { col ->
                    val auto = col.defaultValue?.startsWith("nextval(") == true
                    OutlinedTextField(
                        value = values[col.name].orEmpty(),
                        onValueChange = { values[col.name] = it },
                        label = {
                            Text("${col.name} (${col.dataType})" + if (auto) " · auto" else if (col.nullable) " · null" else "")
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(values.toMap()) },
                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
            ) { Text("Simpan") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
    )
}

@Composable
private fun CreateTableDialog(onDismiss: () -> Unit, onCreate: (String, List<DbTableColumnDraft>) -> Unit) {
    var tableName by remember { mutableStateOf("") }
    var cols by remember {
        mutableStateOf(
            listOf(
                DbTableColumnDraft("id", "SERIAL PRIMARY KEY", nullable = false, defaultExpr = ""),
                DbTableColumnDraft("name", "TEXT", nullable = false, defaultExpr = ""),
                DbTableColumnDraft("created_at", "TIMESTAMPTZ", nullable = false, defaultExpr = "now()"),
            ),
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BgSurface,
        title = { Text("Buat Tabel Baru (public)", color = TextPrimary) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(tableName, { tableName = it }, label = { Text("Nama tabel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                SectionLabel("Kolom")
                cols.forEachIndexed { idx, col ->
                    var typeMenu by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = col.name,
                            onValueChange = { v -> cols = cols.toMutableList().apply { set(idx, col.copy(name = v)) } },
                            placeholder = { Text("nama", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                        )
                        Box {
                            DbBtn(col.type.take(12) + " v") { typeMenu = true }
                            DropdownMenu(typeMenu, { typeMenu = false }) {
                                PG_TYPES.forEach { t ->
                                    DropdownMenuItem(
                                        text = { Text(t, fontFamily = FontFamily.Monospace, fontSize = 11.sp) },
                                        onClick = { typeMenu = false; cols = cols.toMutableList().apply { set(idx, col.copy(type = t)) } },
                                    )
                                }
                            }
                        }
                        if (cols.size > 1) {
                            Text("×", color = AccentCoral, fontSize = 16.sp, modifier = Modifier.clickable { cols = cols.filterIndexed { i, _ -> i != idx } })
                        }
                    }
                }
                DbBtn("+ Tambah kolom") { cols = cols + DbTableColumnDraft("", "TEXT", nullable = true, defaultExpr = "") }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(tableName.trim(), cols) },
                enabled = tableName.isNotBlank() && cols.all { it.name.isNotBlank() },
                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
            ) { Text("Buat Tabel") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
    )
}

@Composable
private fun AddColumnDialog(onDismiss: () -> Unit, onAdd: (DbTableColumnDraft) -> Unit) {
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("TEXT") }
    var nullable by remember { mutableStateOf(true) }
    var def by remember { mutableStateOf("") }
    var typeMenu by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BgSurface,
        title = { Text("Tambah Kolom", color = TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Nama kolom") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Box {
                    OutlinedButton(onClick = { typeMenu = true }, modifier = Modifier.fillMaxWidth()) { Text("Tipe: $type", fontFamily = FontFamily.Monospace) }
                    DropdownMenu(typeMenu, { typeMenu = false }) {
                        PG_TYPES.filterNot { it.contains("PRIMARY KEY") }.forEach { t ->
                            DropdownMenuItem(text = { Text(t, fontFamily = FontFamily.Monospace) }, onClick = { type = t; typeMenu = false })
                        }
                    }
                }
                OutlinedTextField(def, { def = it }, label = { Text("Default (opsional, mis. '' / now())") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Izinkan NULL", color = TextSecondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Switch(checked = nullable, onCheckedChange = { nullable = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onAdd(DbTableColumnDraft(name.trim(), type, nullable, def.trim())) },
                enabled = name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = AccentMint, contentColor = AccentMintInk),
            ) { Text("Tambah") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
    )
}

@Composable
private fun DbBtn(
    label: String,
    active: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    val fg = when {
        !enabled -> TextMuted.copy(alpha = 0.45f)
        danger -> AccentCoral
        active -> AccentMintBright
        else -> TextPrimary
    }
    val bg = when {
        danger && enabled -> AccentCoralDim
        active -> AccentMintDim
        else -> BgElevated
    }
    val border = when {
        danger && enabled -> AccentCoralBorder
        active -> BorderStrong
        else -> BorderSubtle
    }
    Text(
        text = label,
        color = fg,
        fontSize = 10.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, border, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}
