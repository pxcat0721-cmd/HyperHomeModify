package com.miui.home.model

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import androidx.core.database.getBlobOrNull
import androidx.core.database.getStringOrNull
import androidx.core.database.sqlite.transaction
import java.io.File

class HomeDatabase(private val storage: Context) : SQLiteOpenHelper(storage, "open_home.db", null, VERSION) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE favorites (
                _id INTEGER PRIMARY KEY, title TEXT, intent TEXT, container INTEGER, screen INTEGER,
                cellX INTEGER, cellY INTEGER, spanX INTEGER, spanY INTEGER, itemType INTEGER,
                appWidgetId INTEGER NOT NULL DEFAULT -1, isShortcut INTEGER, iconType INTEGER,
                iconPackage TEXT, iconResource TEXT, icon BLOB, uri TEXT, displayMode INTEGER,
                launchCount TEXT, sortMode INTEGER, itemFlags INTEGER NOT NULL DEFAULT 0,
                profileId INTEGER NOT NULL DEFAULT 0, label STRING, appWidgetProvider STRING,
                originWidgetId INTEGER NOT NULL DEFAULT -1, product_id STRING,
                widgetConfigSpanX INTEGER NOT NULL DEFAULT -1, widgetConfigSpanY INTEGER NOT NULL DEFAULT -1,
                extendContainer INTEGER NOT NULL DEFAULT -1, isOnlySupportExtend INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL(
            """CREATE TABLE screens (
                _id INTEGER PRIMARY KEY, title TEXT, screenOrder INTEGER NOT NULL DEFAULT -1,
                screenType INTEGER NOT NULL DEFAULT 0
            )"""
        )
        db.execSQL("CREATE TABLE options (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
        createSavedLayouts(db)
    }

    private fun createSavedLayouts(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE saved_layouts (mode TEXT PRIMARY KEY, grid TEXT, defaultScreen INTEGER)")
        db.execSQL("CREATE TABLE saved_screens AS SELECT '' AS mode, * FROM screens WHERE 0")
        db.execSQL("CREATE TABLE saved_favorites AS SELECT '' AS mode, * FROM favorites WHERE 0")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) createSavedLayouts(db)
        if (oldVersion < 4) {
            val previous = load(db, normalize = false)
            if (previous != null) db.writeChanges(previous, previous.upgradeBuiltIns())
        }
        if (oldVersion >= 2) return
        val seed = File(storage.filesDir, "workspace.db")
        val original = if (seed.isFile) seed else {
            val grid = storage.getSharedPreferences("launcher_sharedpreference", Context.MODE_PRIVATE)
                .all["desktop_cell_count_in_db"]?.toString()?.let(Grid::parse) ?: return
            stockFile(storage.getDatabasePath("open_home.db").parentFile ?: return, grid) ?: return
        }
        if (!original.isFile) return
        val saved = load(db) ?: return
        val old = runCatching { readStock(original) }.getOrNull() ?: return
        val records = old.items.associateBy { it.id }
        for (entry in saved.workspace.items) {
            val source = records[entry.id] ?: continue
            if (entry.type != source.type || entry.profile != source.profile || entry.intent != source.intent) continue
            val values = ContentValues()
            source.attributes.forEach { (field, value) -> values.put(field, value) }
            if (entry.cell.container > 0L && entry.cell == source.cell.copy(y = 0)) {
                values.put("cellY", source.cell.y)
            }
            if (values.size() > 0) db.update("favorites", values, "_id=?", arrayOf(entry.id.toString()))
        }
    }

    // Older open_home databases used the folder's container/cellX convention for stacks.
    // Convert a whole stack in one transaction so a new member cannot share a rank with a legacy one.
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (db.isReadOnly) return
        repairInvalidFavoriteIds(db)
        val legacy = "container IN (SELECT _id FROM favorites WHERE itemType=${ItemType.STACK})"
        if (DatabaseUtils.longForQuery(db, "SELECT EXISTS(SELECT 1 FROM favorites WHERE $legacy)", null) == 0L) return
        db.transaction {
            val state = load(db) ?: return@transaction
            val members = state.workspace.items.encodeStackRows()
            for (card in members) {
                if (card.attributes["extendContainer"]?.toLongOrNull()?.let { it > 0 } != true) continue
                update("favorites", card.values(), "_id=?", arrayOf(card.id.toString()))
            }
        }
    }

    // Matches UpgraderV62: repair favorites rows with NULL or non-positive _id.
    internal fun repairInvalidFavoriteIds(db: SQLiteDatabase): Int {
        val rowIds = buildList {
            db.rawQuery("SELECT rowid FROM favorites WHERE _id IS NULL OR _id <= 0 ORDER BY rowid", null).use { cursor ->
                while (cursor.moveToNext()) add(cursor.getLong(0))
            }
        }
        if (rowIds.isEmpty()) return 0
        db.transaction {
            var next = DatabaseUtils.longForQuery(
                this, "SELECT IFNULL(MAX(_id), 0) FROM favorites", null,
            ).coerceAtLeast(0L) + 1L
            for (rowId in rowIds) {
                execSQL("UPDATE favorites SET _id = ? WHERE rowid = ?", arrayOf(next++, rowId))
            }
        }
        return rowIds.size
    }

    fun load(): HomeState? = writableDatabase.transaction { arrangedState(this, cold = true) }

    // An imported database can contain the same rank gaps as a provider batch.
    // Persist repairs atomically so subsequent edits and provider reads agree.
    fun providerState(db: SQLiteDatabase): HomeState = requireNotNull(arrangedState(db))

    private fun arrangedState(db: SQLiteDatabase, cold: Boolean = false): HomeState? {
        val raw = load(db, normalize = false) ?: return null
        val repaired = if (cold) raw.repairImportedFolders() else raw
        var arranged = repaired.workspace.arrange()
        if (cold) {
            for (item in repaired.workspace.items) if (item.isStack) arranged = arranged.finishStackEdit(item.id)
            arranged = arranged.trimPages()
        }
        val normalized = repaired.copy(workspace = arranged)
        if (normalized == raw) return raw
        db.writeChanges(raw, normalized)
        return normalized
    }

    private fun HomeState.repairImportedFolders() = updateLayouts { mode, layout ->
        if (layout.items.none { it.isFolderPlaceholder }) return@updateLayouts layout
        val stock = runCatching {
            stockFile(mode, layout.grid)?.let { readStockRows(it, layout.grid, null) }
        }.onFailure { Log.w("HomeDatabase", "Cannot recover folder positions for $mode", it) }.getOrNull()
        layout.removeFolderPlaceholders(stock).trimPages()
    }

    private fun load(db: SQLiteDatabase, normalize: Boolean = true): HomeState? {
        val preferences = buildMap {
            db.rawQuery("SELECT name, value FROM options", null).use { cursor ->
                while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1))
            }
        }.toMutableMap()
        val requested = preferences.remove(Preference.GRID)?.let(Grid::parse) ?: return null
        val customDock = preferences[Preference.LAYOUT_DOCK_MAX]?.toIntOrNull()?.takeIf { it in 4..8 } ?: 0
        val grid = gridForMode(requested, preferences[Preference.MODE], customDock)
        val defaultPage = preferences.remove(DEFAULT_SCREEN)?.toLongOrNull()
        val saved = buildMap {
            if (DatabaseUtils.longForQuery(db,
                    "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='saved_layouts'", null) > 0
            ) {
                db.rawQuery("SELECT mode,grid,defaultScreen FROM saved_layouts", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val mode = cursor.getString(0)
                        if (mode !in Preference.choices.getValue(Preference.MODE) && mode != LAPTOP && mode != LAPTOP_APPS) continue
                        val savedGrid = Grid.parse(cursor.getString(1)) ?: continue
                        put(mode, readLayout(db, gridForMode(savedGrid, mode, customDock), cursor.getLong(2), mode))
                    }
                }
            }
        }
        return HomeState(readLayout(db, grid, defaultPage, normalize = normalize), preferences, saved)
    }

    private fun gridForMode(grid: Grid, mode: String?, customDock: Int = 0): Grid {
        if (mode == "elderlyMan") return grid
        if (storage.isLauncherTablet()) {
            return grid.copy(dockCapacity = if (mode == LAPTOP || mode == LAPTOP_APPS) 13 else 9)
        }
        return if (customDock in 4..8) grid.copy(dockCapacity = customDock) else grid
    }

    // The filename retains the orientation at database creation. The saved
    // orientation describes the actual cells after a rotation.
    private fun stockGrid(file: File, mode: String, prefs: Map<String, *>): Grid? {
        val name = file.nameWithoutExtension
        val rotatable = name.startsWith("launcher_rotatable")
        val suffix = if (rotatable) name.removePrefix("launcher_rotatable") else name.removePrefix("launcher")
        val grid = Grid.parse(suffix) ?: return null
        if (!rotatable) return grid
        val key = if (mode == "elderlyMan") "elderly" else mode
        val vertical = prefs["is_vertical_data_in_db_on_${key}_mode"] as? Boolean ?: return grid
        return if (vertical == (grid.rows >= grid.columns)) grid else Grid.parse("${grid.rows}x${grid.columns}")
    }

    private fun stockFile(directory: File, grid: Grid): File? {
        val normal = File(directory, "launcher$grid.db")
        val rotated = File(directory, "launcher_rotatable${grid.rows}x${grid.columns}.db")
        val rotatable = File(directory, "launcher_rotatable$grid.db").takeIf(File::isFile) ?: rotated.takeIf(File::isFile)
        return if (storage.isLauncherTablet()) rotatable ?: normal.takeIf(File::isFile) else normal.takeIf(File::isFile) ?: rotatable
    }

    // Keep all edits in the private store so the stock launcher can still open its file.
    fun initialState(catalog: Catalog): HomeState {
        val stock = storage.getSharedPreferences("launcher_sharedpreference", Context.MODE_PRIVATE).all
        val requested = stock["desktop_cell_count_in_db"]?.toString()?.let(Grid::parse)
        val seed = File(storage.filesDir, "workspace.db")
        val selected = when {
            stock["is_all_apps_drawer_mode_enable"] == true -> "drawer"
            stock[Preference.MODE] == "elderlyMan" -> "elderlyMan"
            else -> "desktop"
        }
        val home = stock[DEFAULT_SCREEN]?.toString()?.toLongOrNull()
        val layouts = linkedMapOf<String, Workspace>()
        val root = storage.getDatabasePath("open_home.db").parentFile
        val names = Regex("launcher(?:_rotatable)?[0-9]+x[0-9]+[.]db")
        for (mode in Preference.choices.getValue(Preference.MODE)) {
            val directory = if (mode == "desktop") root else File(root, mode)
            val preferred = if (directory != null && requested != null) stockFile(directory, requested) else null
            val candidates = directory?.listFiles().orEmpty().filter { it.isFile && names.matches(it.name) }
                .sortedWith(compareByDescending<File> { it == preferred }.thenByDescending { it.lastModified() })
            val files = if (mode == selected && seed.isFile) listOf(seed) + candidates else candidates
            val layout = files.firstNotNullOfOrNull { file ->
                runCatching {
                    val grid = if (file == seed) requested else stockGrid(file, mode, stock)
                    val default = stock["${mode}_pref_default_screen"]?.toString()?.toLongOrNull() ?: home
                    readStock(file, grid?.let { gridForMode(it, mode) }, default)
                }.onFailure { Log.w("HomeDatabase", "Cannot import ${file.name}", it) }.getOrNull()
            }
            if (layout != null) layouts[mode] = layout
        }
        if (layouts.isNotEmpty()) {
            val selectedLayout = layouts.remove(selected) ?: layouts.values.first()
            val workspace = if (selected == "elderlyMan") selectedLayout.simpleLayout() else selectedLayout
            val prefs = buildMap {
                put(Preference.MODE, selected)
                stock["lock_screen_mode_sp_mirror"]?.toString()?.toBooleanStrictOrNull()?.let {
                    put(Preference.DOUBLE_TAP, it.toString())
                }
                stock["home_screen_search_bar_sp_mirror"]?.toString()?.takeIf { it in Preference.choices.getValue(Preference.SEARCH) }
                    ?.let { put(Preference.SEARCH, it) }
                stock["launcher_pulldown_gesture_sp_mirror"]?.toString()?.takeIf { it in Preference.choices.getValue(Preference.DOWN) }
                    ?.let { put(Preference.DOWN, it) }
                (stock["icon_size_scale"] ?: stock[Preference.SCALE])?.toString()?.toFloatOrNull()?.takeIf { it in 0.52f..0.72f }
                    ?.let { put(Preference.SCALE, it.toString()) }
            }
            return HomeState(workspace, prefs, layouts)
        }
        return HomeState(defaultLayout(catalog))
    }

    internal fun stockLaptopLayout(target: Grid, rtl: Boolean): LaptopAreas? {
        val directory = storage.getDatabasePath(LAPTOP)
        val prefs = storage.getSharedPreferences("launcher_sharedpreference", Context.MODE_PRIVATE)
        val vertical = prefs.all["is_vertical_data_in_db_on_laptop_mode"] as? Boolean
        val files = directory.listFiles().orEmpty().filter {
            it.isFile && it.name.matches(Regex("launcher(?:_rotatable)?[0-9]+x[0-9]+[.]db"))
        }
            .sortedByDescending { it.lastModified() }
        for (file in files) {
            val grid = vertical?.let { tabletGrid(!it, true) }
                ?: stockGrid(file, LAPTOP, prefs.all)?.let { gridForMode(it, LAPTOP) } ?: continue
            val areas = runCatching {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    require(DatabaseUtils.queryNumEntries(db, "favorites") in 1..10000)
                    val default = prefs.all["laptop_pref_default_screen"]?.toString()?.toLongOrNull()
                    readLayout(db, grid, default, normalize = false).removeFolderPlaceholders().laptopAreas(target, rtl)
                }
            }.onFailure { Log.w("HomeDatabase", "Cannot import laptop workspace", it) }.getOrNull()
            if (areas != null) return areas
        }
        return null
    }

    internal fun stockSimpleLayout(): Workspace? {
        val root = storage.getDatabasePath("open_home.db").parentFile ?: return null
        val files = File(root, "elderlyMan").listFiles().orEmpty()
            .filter { it.isFile && it.name.matches(Regex("launcher3x[0-9]+[.]db")) }
            .sortedByDescending { it.lastModified() }
        for (file in files) {
            val grid = Grid.parse(file.nameWithoutExtension.removePrefix("launcher")) ?: continue
            val layout = runCatching { readStock(file, grid) }.getOrNull() ?: continue
            if (layout.quickCallPage != null) return layout.simpleLayout()
        }
        return null
    }

    private fun stockFile(mode: String, grid: Grid): File? {
        if (mode != LAPTOP && mode !in Preference.choices.getValue(Preference.MODE)) return null
        val root = storage.getDatabasePath("open_home.db").parentFile ?: return null
        return stockFile(if (mode == "desktop") root else File(root, mode), grid)
    }

    fun stockWidgets(mode: String, grid: Grid, type: Int = ItemType.WIDGET): List<Item> {
        val file = stockFile(mode, grid) ?: return emptyList()
        return SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.query("favorites", null, "itemType=?", arrayOf(type.toString()), null, null, null).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.item()) }
            }
        }
    }

    fun readStock(file: File, grid: Grid? = null, home: Long? = null): Workspace =
        readStockRows(file, grid, home).removeFolderPlaceholders().arrange()

    private fun readStockRows(file: File, grid: Grid?, home: Long?): Workspace {
        return SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val inferred = grid ?: db.rawQuery(
                "SELECT max(cellX+spanX), max(cellY+spanY) FROM favorites " +
                    "WHERE container=-100 AND itemType IS NOT $FOLDER_PLACEHOLDER", null
            ).use {
                check(it.moveToFirst())
                Grid(it.getInt(0).coerceIn(4, 16), it.getInt(1).coerceIn(5, 24))
            }
            val count = DatabaseUtils.queryNumEntries(db, "favorites")
            require(count in 1..10000)
            readLayout(db, inferred, home, normalize = false)
        }
    }

    private fun readLayout(
        db: SQLiteDatabase, grid: Grid, home: Long?, mode: String? = null, normalize: Boolean = true
    ): Workspace {
        val prefix = if (mode == null) "" else "saved_"
        val where = if (mode == null) "" else " WHERE mode=?"
        val args = mode?.let { arrayOf(it) }
        val metadata = mutableMapOf<Long, ScreenMetadata>()
        val pages = buildList {
            db.rawQuery("SELECT * FROM ${prefix}screens$where ORDER BY screenOrder, _id", args).use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow("_id")
                val titleColumn = cursor.getColumnIndex("title")
                val typeColumn = cursor.getColumnIndex("screenType")
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val title = if (titleColumn >= 0) cursor.getStringOrNull(titleColumn) else null
                    val type = if (typeColumn >= 0) cursor.getInt(typeColumn) else 0
                    if (title != null || type != 0) metadata[id] = ScreenMetadata(title, type)
                    add(id)
                }
            }
        }
        val rawItems = buildList {
            db.rawQuery("SELECT * FROM ${prefix}favorites$where ORDER BY _id", args).use { cursor ->
                while (cursor.moveToNext()) {
                    val item = cursor.item()
                    add(if (mode == LAPTOP_APPS && item.cell.container == LAPTOP_CONTAINER)
                        item.copy(cell = item.cell.copy(container = DESKTOP)) else item)
                }
            }
        }
        val items = repairMissingIds(rawItems)
        val workspace = Workspace(grid, pages, items.decodeStackRows(), home ?: pages.firstOrNull() ?: 1L, metadata)
        return if (normalize) workspace.arrange() else workspace
    }

    private fun Cursor.item(): Item {
        fun number(key: String, fallback: Long = 0L): Long {
            val index = getColumnIndex(key)
            return if (index < 0 || isNull(index)) fallback else getLong(index)
        }
        fun text(key: String) = getColumnIndex(key).takeIf { it >= 0 }?.let(::getStringOrNull)
        return Item(
            id = number("_id"), title = text("title").orEmpty(),
            intent = text("intent"), type = number("itemType").toInt(),
            cell = Cell(number("screen"), number("cellX").toInt(), number("cellY").toInt(), number("container", DESKTOP)),
            spanX = number("spanX", 1).toInt().coerceIn(1, 16),
            spanY = number("spanY", 1).toInt().coerceIn(1, 24),
            profile = number("profileId"), widgetId = number("appWidgetId", -1).toInt(),
            provider = text("appWidgetProvider"), flags = number("itemFlags").toInt(),
            label = text("label"), icon = getColumnIndex("icon").takeIf { it >= 0 }?.let(::getBlobOrNull),
            attributes = buildMap { for (name in EXTRA_COLUMNS) text(name)?.let { put(name, it) } }
        )
    }

    private fun Item.values() = ContentValues().apply {
        put("_id", id)
        put("title", title)
        put("intent", intent)
        put("container", cell.container)
        put("screen", cell.screen)
        put("cellX", cell.x)
        put("cellY", cell.y)
        put("spanX", if (isSyncClock && spanX == 5) 4 else spanX)
        put("spanY", spanY)
        put("itemType", type)
        put("appWidgetId", widgetId)
        put("itemFlags", flags)
        put("profileId", profile)
        put("label", label)
        put("appWidgetProvider", provider)
        put("icon", icon)
        for (column in EXTRA_COLUMNS) {
            val value = attributes[column]
            when {
                value != null -> put(column, value)
                column == "isOnlySupportExtend" -> put(column, 0)
                column in REQUIRED_EXTRAS -> put(column, -1)
                else -> putNull(column)
            }
        }
    }

    private fun SQLiteDatabase.saveInactiveLayouts(previous: Map<String, Workspace>, layouts: Map<String, Workspace>) {
        for (mode in previous.keys + layouts.keys) {
            val layout = layouts[mode]
            if (previous[mode] == layout) continue
            val args = arrayOf(mode)
            delete("saved_layouts", "mode=?", args)
            delete("saved_screens", "mode=?", args)
            delete("saved_favorites", "mode=?", args)
            if (layout == null) continue
            execSQL("INSERT INTO saved_layouts(mode,grid,defaultScreen) VALUES(?,?,?)",
                arrayOf<Any>(mode, layout.grid.toString(), layout.defaultScreen))
            layout.screens.forEachIndexed { index, id ->
                val metadata = layout.screenMetadata[id]
                execSQL("INSERT INTO saved_screens(mode,_id,title,screenOrder,screenType) VALUES(?,?,?,?,?)",
                    arrayOf<Any?>(mode, id, metadata?.title, index, metadata?.type ?: 0))
            }
            for (item in layout.items.encodeStackRows()) {
                insertOrThrow("saved_favorites", null, item.values().apply {
                    put("mode", mode)
                    if (mode == LAPTOP_APPS && item.onDesktop) put("container", LAPTOP_CONTAINER)
                })
            }
        }
    }

    fun save(before: HomeState?, after: HomeState) {
        writableDatabase.transaction { writeChanges(before, after) }
    }

    private fun SQLiteDatabase.writeChanges(before: HomeState?, after: HomeState) {
        if (before?.savedLayouts != after.savedLayouts) {
            saveInactiveLayouts(before?.savedLayouts.orEmpty(), after.savedLayouts)
        }
        val prior = before?.workspace
        val current = after.workspace
        if (prior?.items != current.items) {
            val old = prior?.items.orEmpty().encodeStackRows().associateBy { it.id }.toMutableMap()
            for (item in current.items.encodeStackRows()) {
                val previous = old.remove(item.id)
                if (previous == item) continue
                if (item.isSyncClock && item.spanX == 5 && previous == item.copy(spanX = 4)) continue
                if (previous == null) insertOrThrow("favorites", null, item.values())
                else update("favorites", item.values(), "_id=?", arrayOf(item.id.toString()))
            }
            old.keys.forEach { delete("favorites", "_id=?", arrayOf(it.toString())) }
        }
        if (prior?.screens != current.screens || prior.screenMetadata != current.screenMetadata) {
            val removed = prior?.screens.orEmpty() - current.screens.toSet()
            removed.forEach { delete("screens", "_id=?", arrayOf(it.toString())) }
            current.screens.forEachIndexed { index, page ->
                val metadata = current.screenMetadata[page]
                execSQL("INSERT INTO screens(_id,title,screenOrder,screenType) VALUES(?,?,?,?) " +
                    "ON CONFLICT(_id) DO UPDATE SET screenOrder=excluded.screenOrder, " +
                    "title=excluded.title, screenType=excluded.screenType",
                    arrayOf<Any?>(page, metadata?.title, index, metadata?.type ?: 0))
            }
        }
        if (before?.preferences != after.preferences || prior?.grid != current.grid ||
            prior.defaultScreen != current.defaultScreen
        ) {
            val values = after.preferences + mapOf(
                Preference.GRID to current.grid.toString(),
                DEFAULT_SCREEN to current.defaultScreen.toString()
            )
            if (before == null) {
                delete("options", null, null)
            } else {
                for (name in before.preferences.keys) {
                    if (name !in values) delete("options", "name=?", arrayOf(name))
                }
            }
            // Grid and default screen are stored as options but removed from
            // preferences on read. Check their stored values even on older imports.
            for ((name, value) in values) {
                if (before?.preferences?.get(name) == value) continue
                execSQL("INSERT INTO options(name,value) VALUES(?,?) ON CONFLICT(name) DO UPDATE " +
                    "SET value=excluded.value WHERE options.value<>excluded.value", arrayOf(name, value))
            }
        }
    }

    fun exportSnapshot(destination: File, state: HomeState) {
        require(!destination.exists())
        SQLiteDatabase.openOrCreateDatabase(destination, null).use { output ->
            output.transaction {
                onCreate(this)
                writeChanges(null, state)
                version = VERSION
            }
        }
    }

    fun backup(destination: File) {
        require(!destination.exists())
        try {
            writableDatabase.execSQL("VACUUM INTO ?", arrayOf(destination.absolutePath))
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }

    fun readBackup(file: File, grid: Grid? = null, home: Long? = null): HomeState {
        val state = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            require(db.isDatabaseIntegrityOk)
            val own = DatabaseUtils.longForQuery(db,
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='options'", null) > 0
            if (own) {
                require(DatabaseUtils.queryNumEntries(db, "favorites") <= 10000)
                val saved = requireNotNull(load(db))
                if (db.version < 4) saved.upgradeBuiltIns() else saved
            } else null
        }
        return state?.repairImportedFolders() ?: HomeState(readStock(file, grid, home))
    }

    fun defaultLayout(catalog: Catalog): Workspace {
        val display = storage.resources.displayMetrics
        val aspect = display.heightPixels.toFloat() / display.widthPixels
        val grid = if (storage.isLauncherTablet()) {
            tabletGrid(display.widthPixels > display.heightPixels)
        } else Grid(4, when {
            aspect >= 2.25f -> 7
            aspect > 1.95f -> 6
            else -> 5
        })
        InitialWorkspace(storage, catalog, grid).load()?.let { return it }
        val items = mutableListOf<Item>()
        val available = catalog.entries.toMutableList()
        fun take(vararg names: String): AppEntry? {
            for (name in names) {
                val entry = available.firstOrNull { it.packageName == name } ?: continue
                available.remove(entry)
                return entry
            }
            return null
        }
        fun pin(entry: AppEntry?, cell: Cell) {
            if (entry != null) items.add(entry.item(items.size + 1L).copy(cell = cell))
        }
        pin(take("com.android.contacts", "com.google.android.dialer", "com.android.dialer"), Cell(0, 0, 0, HOTSEAT))
        pin(take("com.android.mms", "com.google.android.apps.messaging"), Cell(0, 1, 0, HOTSEAT))
        pin(take("com.android.browser", "com.android.chrome"), Cell(0, 2, 0, HOTSEAT))
        pin(take("com.android.camera", "com.google.android.GoogleCamera"), Cell(0, 3, 0, HOTSEAT))
        items += Item(items.size + 1L, "", type = ItemType.GADGET, widgetId = Gadget.Clock.id,
            cell = Cell(1, 0, 0), spanX = 4, spanY = 2)
        val tools = listOfNotNull(
            take("com.android.calendar", "com.google.android.calendar"), take("com.miui.notes"),
            take("com.android.fileexplorer", "com.google.android.apps.nbu.files"), take("com.android.soundrecorder"),
            take("com.android.deskclock", "com.google.android.deskclock"), take("com.miui.tsmclient"),
            take("com.android.thememanager"), take("com.duokan.phone.remotecontroller"),
            take("com.android.providers.downloads.ui"), take("com.miui.compass"), take("com.xiaomi.scanner")
        )
        if (tools.size >= 2) {
            val folderId = items.size + 1L
            items += Item(folderId, "com.miui.home:string/default_folder_title_tools",
                type = ItemType.LARGE_FOLDER, cell = Cell(1, 2, maxOf(2, grid.rows - 4)), spanX = 2, spanY = 2)
            tools.forEachIndexed { index, app -> pin(app, Cell(-1, index, 0, folderId)) }
        } else available.addAll(tools)
        if (grid.rows >= 6 && catalog.first("com.miui.weather2") != null) {
            items += Item(items.size + 1L, "", type = ItemType.WEATHER,
                cell = Cell(1, 0, grid.rows - 4), spanX = 2, spanY = 2)
        }
        listOf("com.miui.gallery", "com.xiaomi.gamecenter", "com.miui.calculator", "com.xiaomi.smarthome",
            "com.xiaomi.shop", "com.miui.voiceassist", "com.xiaomi.market", "com.android.settings")
            .forEachIndexed { index, pkg -> pin(take(pkg), Cell(1, index % 4, grid.rows - 2 + index / 4)) }
        available.forEach { pin(it, Cell(2, -1, -1)) }
        return Workspace(grid, listOf(1, 2), items).arrange()
    }

    companion object {
        private const val VERSION = 4
        const val DEFAULT_SCREEN = "desktop_pref_default_screen"

        private val REQUIRED_EXTRAS = setOf("originWidgetId", "widgetConfigSpanX", "widgetConfigSpanY", "extendContainer")

        private val EXTRA_COLUMNS = setOf(
            "isShortcut", "iconType", "iconPackage", "iconResource", "uri", "displayMode",
            "launchCount", "sortMode", "originWidgetId", "product_id", "widgetConfigSpanX",
            "widgetConfigSpanY", "extendContainer", "isOnlySupportExtend"
        )

        internal fun repairMissingIds(items: List<Item>): List<Item> {
            if (items.none { it.id <= 0L }) return items
            var next = (items.maxOfOrNull { it.id } ?: 0L).coerceAtLeast(0L) + 1L
            return items.map { item -> if (item.id <= 0L) item.copy(id = next++) else item }
        }
    }
}

// HyperOS load_and_bind_workspace sends these unbound rows to mark_deletes.
// Their low bits match MAML, but they must not reserve desktop cells.
private const val FOLDER_PLACEHOLDER = 0x20013
private val Item.isFolderPlaceholder get() = onDesktop && type == FOLDER_PLACEHOLDER &&
    widgetId < 0 && intent.isNullOrEmpty() && provider.isNullOrEmpty()

internal fun Workspace.removeFolderPlaceholders(stock: Workspace? = null): Workspace {
    val stale = items.filter { it.isFolderPlaceholder }
    if (stale.isEmpty()) return this
    val remaining = items.filterNot { it.isFolderPlaceholder }.toMutableList()
    if (stock != null && stock.grid == grid) {
        // Replay the old import. Only undo a displacement if the same folder is
        // still at its automatic destination. Never replace its current contents.
        val ids = stale.mapTo(hashSetOf()) { it.id }
        val blockers = stock.items.filter { it.id in ids && it.isFolderPlaceholder }
        val legacy = stock.arrange().items.associateBy { it.id }
        val originals = stock.items.associateBy { it.id }
        val moves = mutableMapOf<Int, Item>()
        for (index in remaining.indices) {
            val current = remaining[index]
            if (!current.isFolder || !current.onDesktop) continue
            val original = originals[current.id] ?: continue
            if (!original.onDesktop || original.cell.screen !in screens || !original.fits(grid) ||
                current.type != original.type || current.profile != original.profile ||
                current.spanX != original.spanX || current.spanY != original.spanY ||
                current.cell != legacy[current.id]?.cell || current.cell == original.cell ||
                blockers.none { it.overlaps(original) }) continue
            moves[index] = current.copy(cell = original.cell)
        }
        // A displaced folder may be blocking another one. Retry only after a cell was freed.
        do {
            val moved = moves.entries.removeAll { (index, target) ->
                val free = remaining.none { it.id != target.id && it.overlaps(target) }
                if (free) remaining[index] = target
                free
            }
        } while (moved && moves.isNotEmpty())
    }
    return copy(items = remaining)
}
