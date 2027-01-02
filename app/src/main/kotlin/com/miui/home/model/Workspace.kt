package com.miui.home.model

import kotlin.math.abs

const val DESKTOP = -100L
const val HOTSEAT = -101L

// Numeric values are part of the launcher.settings contract.
object ItemType {
    const val APP = 0
    const val SHORTCUT = 1
    const val FOLDER = 2
    const val WIDGET = 4
    const val GADGET = 5
    const val PROGRESS = 11
    const val DEEP_SHORTCUT = 14
    const val MAML = 19
    const val LARGE_FOLDER = 21
    const val DENSE_FOLDER = 22
    const val SERVICE_DELIVERY = 23
    const val PIN_APP = 50
    const val TALL_FOLDER = 51
    const val WIDE_FOLDER = 52
    const val FOLDER_4X2_10 = 53
    const val FOLDER_4X2_18 = 54
    const val FOLDER_2X1_10 = 55
    const val FOLDER_2X1_18 = 56
    const val WIDGET_CLOCK = 1000
    const val WIDGET_SEARCH = 1001
    const val WIDGET_PHOTO_FRAME = 1002
    const val STACK = 1003
    const val WEATHER = -1002

    val folders = FolderStyle.entries.mapTo(mutableSetOf()) { it.type }
}

// In a gadget row appWidgetId identifies the kind, not an AppWidgetHost binding.
internal enum class Gadget(val id: Int, val spanX: Int, val spanY: Int) {
    FlipClock(4, 2, 1),
    AnalogClock(5, 2, 2),
    Clock(6, 4, 2),
    NarrowClock(7, 4, 1),
    TallClock(8, 4, 3),
    Clear(12, 1, 1),
    GoogleSearch(13, 4, 1),
    PowerClear(14, 1, 1),
    Search(21, 4, 1),
    Theme(1000, 0, 0);

    val clockSize get() = if (id in 4..8) "${spanY}x$spanX" else null
    val clearButton get() = this == Clear || this == PowerClear
    val searchBar get() = this == GoogleSearch || this == Search

    companion object {
        fun from(id: Int) = entries.firstOrNull { it.id == id }
    }
}

// The desktop footprint and the number of preview slots are independent.
internal enum class FolderStyle(val type: Int, val spanX: Int, val spanY: Int, val columns: Int, val rows: Int) {
    Small(ItemType.FOLDER, 1, 1, 3, 3),
    Wide(ItemType.WIDE_FOLDER, 2, 1, 3, 1),
    Tall(ItemType.TALL_FOLDER, 1, 2, 1, 3),
    Large(ItemType.LARGE_FOLDER, 2, 2, 2, 2),
    Dense(ItemType.DENSE_FOLDER, 2, 2, 3, 3),
    Ten(ItemType.FOLDER_4X2_10, 4, 2, 5, 2),
    Eighteen(ItemType.FOLDER_4X2_18, 4, 2, 6, 3),
    TabletTen(ItemType.FOLDER_2X1_10, 2, 1, 5, 2),
    TabletEighteen(ItemType.FOLDER_2X1_18, 2, 1, 6, 3);

    fun columnsOnGrid(tablet: Boolean) = if (tablet && (this == Large || this == Dense)) 1 else spanX
    fun rowsOnGrid(tablet: Boolean) = if (tablet) 1 else spanY
    fun fits(grid: Grid, tablet: Boolean) = columnsOnGrid(tablet) <= grid.columns && rowsOnGrid(tablet) <= grid.rows

    companion object {
        fun from(type: Int) = entries.firstOrNull { it.type == type } ?: Small

        fun choices(tablet: Boolean) = if (tablet) listOf(Small, Large, Dense, TabletTen, TabletEighteen)
            else listOf(Small, Wide, Tall, Large, Dense, Ten, Eighteen)
    }
}

data class Grid(val columns: Int, val rows: Int, val dockCapacity: Int = maxOf(columns, 5)) {
    init {
        require(columns in 2..16 && rows in 2..24)
    }

    override fun toString() = "${columns}x$rows"

    companion object {
        fun parse(value: String): Grid? {
            val parts = value.lowercase().replace('×', 'x').split('x')
            if (parts.size != 2) return null
            val x = parts[0].toIntOrNull() ?: return null
            val y = parts[1].toIntOrNull() ?: return null
            return if (x in 2..16 && y in 2..24) Grid(x, y) else null
        }
    }
}

data class Cell(val screen: Long, val x: Int, val y: Int, val container: Long = DESKTOP)

data class Item(
    val id: Long,
    val title: String,
    val intent: String? = null,
    val type: Int = ItemType.APP,
    val cell: Cell = Cell(1, -1, -1),
    val spanX: Int = 1,
    val spanY: Int = 1,
    val profile: Long = 0,
    val widgetId: Int = -1,
    val provider: String? = null,
    val flags: Int = 0,
    val label: String? = null,
    val icon: ByteArray? = null,
    val attributes: Map<String, String> = emptyMap(),
) {
    internal val launchKey by lazy(LazyThreadSafetyMode.PUBLICATION) {
        parsedIntent()?.component?.let { AppKey(it, profile) }
    }
    val isFolder get() = type in ItemType.folders
    internal val expandedFolder get() = isFolder && type != ItemType.FOLDER
    val isLargeIcon get() = type == ItemType.APP && attributes["iconType"] == "8"
    val isAppPair get() = (type == ItemType.SHORTCUT || type == ItemType.APP) &&
        intent?.contains("app_pair_package_name=") == true
    val isNewInstall get() = type == ItemType.APP && flags and 4 != 0
    val isStack get() = type == ItemType.STACK
    val isSyncClock get() = type == ItemType.MAML && (intent?.contains("maml_clock_4x2_v3") == true ||
        attributes["product_id"] == "52b8238d-848f-4608-a0e6-28458d4b1f2c")
    internal val isThemeClock by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (!isSyncClock || !onDesktop) false else when (parsedIntent()?.getIntExtra("source", 0)) {
            0, 1011, 1021 -> true
            else -> false
        }
    }

    // The synchronized clock keeps its four-column provider configuration,
    // while the display cell occupies the full row on both phone layouts.
    internal fun onGrid(grid: Grid): Item {
        if (!onDesktop || !isSyncClock || grid.columns !in 4..5 || spanX == grid.columns) return this
        return copy(spanX = grid.columns)
    }

    val isStandardWidget get() = type == ItemType.WIDGET && flags and MIUI_WIDGET_FLAG == 0
    internal val gadget get() = if (type == ItemType.GADGET) Gadget.from(widgetId) else null
    internal val isWidgetPlaceholder get() = type in ItemType.WIDGET_CLOCK..ItemType.WIDGET_PHOTO_FRAME
    val isWidget get() = isStack || type == ItemType.WIDGET || type == ItemType.GADGET || type == ItemType.SERVICE_DELIVERY ||
        type == ItemType.MAML || isWidgetPlaceholder || type == ItemType.WEATHER
    val isShortcut get() = !isFolder && !isWidget && spanX == 1 && spanY == 1
    internal val canReorganize get() = onDesktop && spanX == 1 && spanY == 1 &&
        (isFolder || type == ItemType.APP || type == ItemType.SHORTCUT || type == ItemType.DEEP_SHORTCUT ||
            type == ItemType.PROGRESS || type == 17 || type == ItemType.PIN_APP)
    val inDock get() = cell.container == HOTSEAT
    val onDesktop get() = cell.container == DESKTOP

    fun covers(target: Cell): Boolean = cell.container == target.container &&
        cell.screen == target.screen && target.x in cell.x until cell.x + spanX &&
        target.y in cell.y until cell.y + spanY

    fun fits(grid: Grid): Boolean = when {
        inDock -> spanX == 1 && spanY == 1 && !isWidget && cell.x in 0 until grid.dockCapacity
        onDesktop -> cell.x in 0..grid.columns - spanX && cell.y in 0..grid.rows - spanY &&
            spanX > 0 && spanY > 0
        else -> false
    }

    fun overlaps(other: Item): Boolean = cell.container == other.cell.container &&
        cell.screen == other.cell.screen && cell.x < other.cell.x + other.spanX &&
        cell.y < other.cell.y + other.spanY && other.cell.x < cell.x + spanX &&
        other.cell.y < cell.y + spanY
}

internal const val MIUI_WIDGET_FLAG = 32
internal const val MAX_STACK_WIDGETS = 10

/** Native stacks store their members at the parent's cell, back to front. */
internal fun List<Item>.decodeStackRows(): List<Item> {
    val stacks = filter { it.isStack }.mapTo(mutableSetOf()) { it.id }
    if (stacks.isEmpty()) return this
    val groups = filter { it.isWidget && !it.isStack }.groupBy {
        it.attributes["extendContainer"]?.toLongOrNull()?.takeIf(stacks::contains) ?: it.cell.container
    }
    val members = mutableMapOf<Long, Item>()
    for (id in stacks) {
        val cards = groups[id] ?: continue
        val ordered = cards.sortedBy {
            if (it.cell.container == id) it.cell.x
            else cards.lastIndex - (it.attributes["sortMode"]?.toIntOrNull() ?: 0)
        }
        ordered.forEachIndexed { index, child ->
            members[child.id] = child.copy(cell = Cell(-1, index, 0, id),
                attributes = child.attributes - "extendContainer" - "sortMode")
        }
    }
    return map { members[it.id] ?: it }
}

internal fun List<Item>.encodeStackRows(): List<Item> {
    val stacks = filter { it.isStack }.associateBy { it.id }
    if (stacks.isEmpty()) return this
    val counts = groupingBy { it.cell.container }.eachCount()
    return map { card ->
        val parent = stacks[card.cell.container]
        if (parent == null || card.isStack || !card.isWidget) card else {
            val order = counts.getValue(parent.id) - 1 - card.cell.x
            card.copy(cell = parent.cell, attributes = card.attributes + mapOf(
                "extendContainer" to parent.id.toString(), "sortMode" to order.toString(),
            ))
        }
    }
}

internal const val QUICK_CALL_SCREEN = 3
data class ScreenMetadata(val title: String?, val type: Int)

data class Workspace(
    val grid: Grid,
    val screens: List<Long> = listOf(1L),
    val items: List<Item> = emptyList(),
    val defaultScreen: Long = screens.first(),
    val screenMetadata: Map<Long, ScreenMetadata> = emptyMap(),
) {
    val nextId get() = (items.maxOfOrNull { it.id } ?: 0L) + 1
    val nextScreen get() = (screens.maxOrNull() ?: 0L) + 1
    val quickCallPage get() = screens.firstOrNull { screenMetadata[it]?.type == QUICK_CALL_SCREEN }

    fun quickCallSlot(): Cell? {
        val page = quickCallPage ?: return null
        for (y in 1 until grid.rows) {
            for (x in 0 until grid.columns) {
                val cell = Cell(page, x, y)
                if (items.none { it.covers(cell) }) return cell
            }
        }
        return null
    }

    internal fun simpleLayout(): Workspace {
        val calls = quickCallPage
        if (calls != null) {
            val home = screens.firstOrNull { it != calls } ?: return this
            return if (defaultScreen == calls) copy(defaultScreen = home) else this
        }
        val grid = Grid(3, 5)
        val quick = nextScreen
        val clock = Item(nextId, "", type = ItemType.GADGET, widgetId = Gadget.Clock.id,
            cell = Cell(defaultScreen, 0, 0), spanX = grid.columns, spanY = 2)
        val shortcuts = items.filterNot(Item::isWidget)
            .map { item ->
                when {
                    item.inDock && item.cell.x >= grid.columns -> item.copy(cell = Cell(defaultScreen, -1, -1))
                    item.isFolder -> item.copy(type = ItemType.FOLDER, spanX = 1, spanY = 1)
                    else -> item
                }
            }
        return copy(grid = grid, screens = listOf(quick) + screens, items = listOf(clock) + shortcuts,
            screenMetadata = screenMetadata + (quick to ScreenMetadata(null, QUICK_CALL_SCREEN)))
            .arrange(compact = true).trimPages()
    }

    fun children(folder: Long) = items.filter { it.cell.container == folder }.sortedBy { it.cell.x }

    /** Adopt an edited stock instance only for a unique, unconfigured copy
     * of the same template. Keep its current cell, stack rank and row ID.
     */
    internal fun restoreMamlBindings(stock: List<Item>, configured: (Item) -> Boolean): Workspace {
        fun Item.template(): Triple<Long, String, Pair<Int, Int>>? {
            if (type != ItemType.MAML || widgetId <= 0) return null
            val product = attributes["product_id"]?.takeIf { it.isNotBlank() } ?: return null
            val x = attributes["widgetConfigSpanX"]?.toIntOrNull()?.takeIf { it > 0 } ?: spanX
            val y = attributes["widgetConfigSpanY"]?.toIntOrNull()?.takeIf { it > 0 } ?: spanY
            return Triple(profile, product, x to y)
        }
        val candidates = stock.groupBy { it.template() }
        val local = items.groupingBy { it.template() }.eachCount()
        val restored = items.map { item ->
            val key = item.template() ?: return@map item
            if (local[key] != 1 || item.attributes["uri"] != null || item.intent?.contains("open_home.config.") == true) {
                return@map item
            }
            val original = candidates[key]?.singleOrNull() ?: return@map item
            if (original.widgetId == item.widgetId || configured(item) || !configured(original)) return@map item
            val attrs = item.attributes + original.attributes.filterKeys { it == "uri" || it == "originWidgetId" }
            item.copy(widgetId = original.widgetId, attributes = attrs)
        }
        return if (restored == items) this else copy(items = restored)
    }

    private fun update(item: Item) = copy(items = items.map { if (it.id == item.id) item else it })

    // A launcher-mode switch can rebind a provider under a fresh host ID.
    // Match its original row, never a different instance of the same widget.
    internal fun restoreWidgetBindings(bound: Set<Int>, replacements: List<Item>): Workspace {
        if (replacements.isEmpty()) return this
        fun Item.origin() = attributes["originWidgetId"]?.toIntOrNull()?.takeIf { it > 0 } ?: widgetId
        val live = replacements.associateBy { it.id }
        val occupied = items.filter { it.type == ItemType.WIDGET && it.widgetId in bound }
            .mapTo(mutableSetOf()) { it.widgetId }
        val restored = items.map { old ->
            if (old.type != ItemType.WIDGET || old.widgetId <= 0 || old.widgetId in bound) return@map old
            val replacement = live[old.id] ?: return@map old
            if (replacement.type != ItemType.WIDGET || replacement.widgetId !in bound ||
                old.profile != replacement.profile || old.provider == null || old.provider != replacement.provider ||
                old.origin() != replacement.origin() || !occupied.add(replacement.widgetId)) return@map old
            old.copy(widgetId = replacement.widgetId)
        }
        return if (restored == items) this else copy(items = restored)
    }

    fun rename(id: Long, title: String): Workspace {
        val original = items.find { it.id == id } ?: return this
        val text = title.trim().take(80)
        if (text.isBlank()) return this
        return update(original.copy(title = text, label = text))
    }

    fun add(item: Item, preferred: Long = defaultScreen): Workspace {
        val page = if (preferred == quickCallPage) defaultScreen else preferred
        val newItem = item.copy(id = nextId, cell = Cell(page, -1, -1))
        return copy(items = items + newItem).arrange()
    }

    internal fun searchWidgetSlot(): Cell? {
        val first = screens.firstOrNull { it != quickCallPage } ?: return null
        return vacantCell(first, grid.columns, 1, items.filter { it.onDesktop }, null)
    }

    /** Restored shortcuts follow the last item's anchor in reading order, skipping its occupied cells. */
    internal fun appendItem(item: Item): Workspace {
        val page = screens.lastOrNull { it != quickCallPage } ?: defaultScreen
        val desktop = items.filter { it.onDesktop && it.cell.screen == page }
        val anchor = desktop.maxOfOrNull { it.cell.y * grid.columns + it.cell.x } ?: -1
        val slot = vacantCell(page, item.spanX, item.spanY, desktop, null, anchor + 1)
        val target = slot ?: Cell(nextScreen, 0, 0)
        val pages = if (slot == null) screens + target.screen else screens
        return copy(screens = pages, items = items + item.copy(id = nextId, cell = target))
    }

    fun remove(ids: Set<Long>, compact: Boolean): Workspace {
        if (ids.isEmpty()) return this
        val remaining = items.filterNot { it.id in ids || it.cell.container in ids }
        if (remaining.size == items.size) return this
        val reduced = copy(items = remaining).collapseFolders()
        if (!compact) return reduced.arrange().trimPages()
        // Uninstall auto-fill advances only the occupied single-cell slots
        // following a deletion. Intentional gaps and all other pages stay put.
        val holes = items.filter { it.id in ids && it.onDesktop && it.spanX == 1 && it.spanY == 1 }
            .groupBy { it.cell.screen }
        if (holes.isEmpty()) return reduced.arrange().trimPages()
        val rank = compareBy<Item> { it.cell.y }.thenBy { it.cell.x }
        val moved = mutableMapOf<Long, Item>()
        for ((page, deleted) in holes) {
            val singles = reduced.items.filter {
                it.onDesktop && it.cell.screen == page && it.spanX == 1 && it.spanY == 1
            }.sortedWith(rank)
            val slots = (singles + deleted).sortedWith(rank)
            singles.forEachIndexed { index, item ->
                if (slots[index].cell != item.cell) moved[item.id] = item.copy(cell = slots[index].cell)
            }
        }
        return reduced.copy(items = reduced.items.map { moved[it.id] ?: it }).arrange().trimPages()
    }

    fun alignScreen(screen: Long, rtl: Boolean = false): Workspace {
        if (screen !in screens || screen == quickCallPage) return this
        return reorganize(listOf(screen), null, rtl, currentOnly = true)
    }

    internal fun organizeAll(categories: Map<Long, String>? = null, rtl: Boolean = false): Workspace {
        val start = screens.indexOf(defaultScreen).coerceAtLeast(0)
        val order = screens.drop(start) + screens.take(start).asReversed()
        return reorganize(order.filterNot { it == quickCallPage }, categories, rtl, currentOnly = false)
    }

    private fun reorganize(
        pages: List<Long>, categories: Map<Long, String>?, rtl: Boolean, currentOnly: Boolean,
    ): Workspace {
        val movable = items.filter { it.canReorganize && it.cell.screen in pages }
            .sortedWith(compareBy<Item> { pages.indexOf(it.cell.screen) }.thenBy { it.cell.y }
                .thenBy { if (rtl) -it.cell.x else it.cell.x })
        if (movable.isEmpty()) return this
        // The current-screen command leaves any empty rows above the first icon on HOME.
        val startRow = if (currentOnly && pages.first() == defaultScreen) {
            items.filter { it.onDesktop && it.cell.screen == defaultScreen && it.spanX == 1 && it.spanY == 1 }
                .minOf { it.cell.y }
        } else 0
        val ids = movable.mapTo(hashSetOf()) { it.id }
        val fixed = items.filterNot { it.id in ids || categories != null && it.cell.container in ids }
        val contents = mutableListOf<Item>()
        val icons = if (categories == null) movable else groupIcons(movable, categories, contents)
        val columns = if (rtl) grid.columns - 1 downTo 0 else 0 until grid.columns
        val destinations = if (currentOnly) pages else screens.dropWhile { it != defaultScreen }.filterNot { it == quickCallPage }
        val output = screens.toMutableList()
        val free = sequence {
            for (page in destinations) {
                val occupied = fixed.filter { it.onDesktop && it.cell.screen == page }
                for (y in startRow until grid.rows) for (x in columns) {
                    val cell = Cell(page, x, y)
                    if (occupied.none { it.covers(cell) }) yield(cell)
                }
            }
            while (!currentOnly) {
                val page = output.max() + 1
                output += page
                for (y in 0 until grid.rows) for (x in columns) yield(Cell(page, x, y))
            }
        }.iterator()
        val updated = (fixed + contents).associateByTo(linkedMapOf()) { it.id }
        for (icon in icons) {
            if (!free.hasNext()) return this
            updated[icon.id] = icon.copy(cell = free.next())
        }
        val ordered = items.mapNotNull { updated.remove(it.id) } + updated.values
        val result = copy(screens = output, items = ordered)
        return if (currentOnly) result else result.trimPages()
    }

    private fun groupIcons(icons: List<Item>, names: Map<Long, String>, members: MutableList<Item>): List<Item> {
        val folders = linkedMapOf<String, Item>()
        val grouped = mutableMapOf<Long, MutableList<Item>>()
        val result = mutableListOf<Item>()
        var id = nextId
        // Existing folders have priority over new categories. Only the current
        // set of movable icons participates, so large folders keep their contents.
        for (item in icons.filter { it.isFolder }) {
            val folder = folders.getOrPut(item.title) { item.also { result += it } }
            grouped.getOrPut(folder.id) { mutableListOf() }.addAll(children(item.id))
        }
        for (icon in icons.filterNot { it.isFolder }.sortedBy { it.type != ItemType.APP }) {
            val name = names[icon.id]
            if (name == null) {
                result += icon
                continue
            }
            val folder = folders.getOrPut(name) {
                Item(id++, name, type = ItemType.FOLDER).also { result += it }
            }
            val group = grouped.getOrPut(folder.id) { mutableListOf() }
            // FolderInfoModel inserts a shortcut at its previous column, clamped to the list.
            group.add(icon.cell.x.coerceIn(0, group.size), icon)
        }
        return result.map { icon ->
            val group = grouped[icon.id] ?: return@map icon
            if (group.size == 1) return@map group.single()
            group.forEachIndexed { rank, member ->
                members += member.copy(cell = Cell(-1, rank, member.cell.y, icon.id))
            }
            icon
        }
    }

    fun moveOut(id: Long, screen: Long): Workspace {
        val item = items.firstOrNull { it.id == id && it.cell.container > 0 } ?: return this
        val parent = items.firstOrNull { it.id == item.cell.container } ?: return this
        if (!(parent.isFolder && item.isShortcut || parent.isStack && item.isWidget)) return this
        val page = screen.takeIf { it in screens } ?: defaultScreen
        return update(item.copy(cell = Cell(page, -1, -1))).collapseFolders().arrange().trimPages()
    }

    fun unpack(folder: Long): Workspace {
        val parent = items.firstOrNull { it.id == folder && (it.isFolder || it.isStack) } ?: return this
        val members = children(folder)
        val other = items.filterNot { it.id == folder || it.cell.container == folder }
        val unpacked = members.mapIndexed { index, item ->
            val dest = if (index == 0) parent.cell else Cell(parent.cell.screen, -1, -1)
            item.copy(cell = dest)
        }
        return copy(items = other + unpacked).arrange().trimPages()
    }

    // The theme picker moves only the icons being converted. It never pushes a
    // neighboring app or widget to make room for a larger footprint.
    internal fun convertIconSize(ids: Set<Long>, shape: String, restore: Boolean, product: String?, rtl: Boolean): Workspace {
        if (shape !in setOf("1x1", "2x1", "1x2", "2x2") || ids.isEmpty()) return this
        val width = shape[0].digitToInt()
        val height = shape[2].digitToInt()
        val pending = mutableListOf<Item>()
        val relocated = mutableMapOf<Long, Item>()
        val occupied = items.filter { it.onDesktop }.associateByTo(mutableMapOf()) { it.id }
        val pages = screens.toMutableList()
        val columns = if (rtl) grid.columns - width downTo 0 else 0..grid.columns - width
        fun available(icon: Item, cell: Cell): Boolean {
            val candidate = icon.copy(cell = cell)
            return candidate.fits(grid) && occupied.values.none { it.overlaps(candidate) }
        }
        fun firstFree(page: Long, icon: Item): Cell? {
            for (y in 0..grid.rows - height) for (x in columns) {
                val cell = Cell(page, x, y)
                if (available(icon, cell)) return cell
            }
            return null
        }
        fun put(icon: Item, cell: Cell) {
            val placed = icon.copy(cell = cell)
            occupied[icon.id] = placed
            relocated[icon.id] = placed
        }
        for (item in items) {
            if (item.id !in ids || !item.onDesktop || item.type != ItemType.APP) continue
            val properties = item.attributes.toMutableMap()
            properties["iconType"] = if (restore) "-1" else "8"
            if (restore || product.isNullOrEmpty() || product == "default_large_icon_product_id") {
                properties.remove("product_id")
            } else properties["product_id"] = product
            val icon = item.copy(spanX = width, spanY = height, attributes = properties)
            occupied.remove(item.id)
            val cell = item.cell
            val left = cell.copy(x = cell.x - 1)
            val up = cell.copy(y = cell.y - 1)
            val candidates = when {
                item.spanX < width && item.spanY == height -> listOf(cell, left)
                item.spanX == width && item.spanY < height -> listOf(cell, up)
                item.spanX == 1 && item.spanY == 1 && shape == "2x2" ->
                    listOf(cell, left, left.copy(y = up.y), up)
                item.spanX == 2 && item.spanY == 1 && shape == "1x2" ->
                    listOf(cell, cell.copy(x = cell.x + 1), up.copy(x = cell.x + 1), up)
                item.spanX == 1 && item.spanY == 2 && shape == "2x1" ->
                    listOf(cell, cell.copy(y = cell.y + 1), left.copy(y = cell.y + 1), left)
                else -> listOf(cell)
            }
            val target = candidates.firstOrNull { available(icon, it) } ?: firstFree(cell.screen, icon)
            if (target != null) put(icon, target) else pending += icon
        }
        var last = pages.lastOrNull { page -> page != quickCallPage && items.any { it.onDesktop && it.cell.screen == page } }
            ?: defaultScreen
        for (icon in pending) {
            val cell = firstFree(last, icon) ?: run {
                last = pages.max() + 1L
                pages += last
                Cell(last, columns.first, 0)
            }
            put(icon, cell)
        }
        return copy(screens = pages, items = items.map { relocated[it.id] ?: it })
    }

    // FolderIconConvertSizeUtil tries the four corners before searching the
    // current and last screens. A menu conversion never pushes other items.
    internal fun convertFolder(id: Long, style: FolderStyle, tablet: Boolean): Workspace {
        val source = items.firstOrNull { it.id == id && it.isFolder && it.onDesktop } ?: return this
        if (source.type == style.type || !style.fits(grid, tablet)) return this
        val width = style.columnsOnGrid(tablet)
        val height = style.rowsOnGrid(tablet)
        val folder = source.copy(type = style.type, spanX = width, spanY = height)
        val fixed = items.filter { it.onDesktop && it.id != id }
        val cell = source.cell
        val corners = listOf(cell, cell.copy(x = cell.x - 1), cell.copy(x = cell.x - 1, y = cell.y - 1),
            cell.copy(y = cell.y - 1))
        val target = corners.firstOrNull { position ->
            val candidate = folder.copy(cell = position)
            candidate.fits(grid) && fixed.none(candidate::overlaps)
        } ?: vacantCell(cell.screen, width, height, fixed, null)
            ?: screens.last().takeIf { it != cell.screen }?.let { vacantCell(it, width, height, fixed, null) }
            ?: Cell(nextScreen, 0, 0)
        val placed = update(folder.copy(cell = target))
        return if (target.screen in screens) placed else placed.copy(screens = screens + target.screen)
    }

    fun resize(id: Long, width: Int, height: Int, type: Int? = null): Workspace {
        val original = items.firstOrNull { it.id == id && it.onDesktop } ?: return this
        if (width !in 1..grid.columns || height !in 1..grid.rows) return this
        val updated = original.copy(
            type = type ?: original.type,
            spanX = width,
            spanY = height,
            cell = original.cell.copy(
                x = original.cell.x.coerceIn(0, grid.columns - width),
                y = original.cell.y.coerceIn(0, grid.rows - height)
            )
        )
        val rest = items.filterNot { it.id == id }.map { child ->
            if (original.isStack && child.cell.container == id) child.copy(spanX = width, spanY = height)
            else child
        }
        val neighbors = if (original.isFolder) pushForFolder(original, updated, rest) else rest
        return copy(items = listOf(updated) + neighbors).arrange()
    }

    private fun pushForFolder(source: Item, folder: Item, neighbors: List<Item>): List<Item> {
        val moving = neighbors.filter(folder::overlaps)
        if (moving.isEmpty()) return neighbors
        val fixed = neighbors.filterNot(folder::overlaps)
        val right = folder.cell.x + folder.spanX - moving.minOf { it.cell.x }
        val down = folder.cell.y + folder.spanY - moving.minOf { it.cell.y }
        val left = folder.cell.x - moving.maxOf { it.cell.x + it.spanX }
        val up = folder.cell.y - moving.maxOf { it.cell.y + it.spanY }
        val shifts = if (folder.spanX > source.spanX) listOf(right to 0, 0 to down, 0 to up, left to 0)
            else listOf(0 to down, right to 0, left to 0, 0 to up)
        for ((dx, dy) in shifts) {
            val moved = moving.map { it.copy(cell = it.cell.copy(x = it.cell.x + dx, y = it.cell.y + dy)) }
            if (moved.all { item -> item.fits(grid) && fixed.none(item::overlaps) }) return fixed + moved
        }
        // If the group cannot travel together, arrange the displaced items
        // independently, keeping all non-overlapping cells reserved.
        return neighbors
    }

    fun place(item: Item, target: Cell, combine: Boolean, invisible: Set<Long> = emptySet()): Workspace {
        if (!item.isShortcut) return this
        val incoming = item.copy(id = nextId, cell = Cell(-1, -1, -1))
        val draft = copy(items = items + incoming)
        val partner = if (target.container == HOTSEAT && combine) {
            items.find { it.id !in invisible && it.covers(target) && it.isShortcut }
        } else null
        val updated = if (partner != null) draft.makeFolder(setOf(partner.id, incoming.id), partner.id)
            else draft.move(incoming.id, target, combine, invisible)
        return if (updated === draft || updated.items.any { it.id == incoming.id && it.cell == incoming.cell }) this else updated
    }

    fun move(id: Long, target: Cell, combine: Boolean = true, invisible: Set<Long> = emptySet()): Workspace {
        val from = items.firstOrNull { it.id == id } ?: return this
        if (target.container > 0) return putInFolder(from, target.container, target.x)
        if (from.cell == target) return this
        if (target.container == HOTSEAT) return moveToDock(from, target.x, invisible)
        if (target.container != DESKTOP || target.screen !in screens && target.screen != nextScreen) return this
        val moved = from.copy(cell = target.copy(
            x = target.x.coerceIn(0, grid.columns - from.spanX),
            y = target.y.coerceIn(0, grid.rows - from.spanY)
        ))
        val hit = items.firstOrNull { it.id != id && it.id !in invisible && it.covers(target) }
        if (combine && from.isWidget && hit != null && hit.isWidget && !from.isStack &&
            from.spanX == hit.spanX && from.spanY == hit.spanY
        ) return stack(from, hit)
        if (combine && from.isShortcut && hit != null) {
            if (hit.isFolder) return putInFolder(from, hit.id)
            if (hit.isShortcut) return makeFolder(setOf(hit.id, from.id), hit.id)
        }
        val others = items.filterNot { it.id == id }.map { item ->
            if (item == hit && from.cell.container <= 0 && item.spanX == from.spanX &&
                item.spanY == from.spanY && (!from.inDock || !item.isWidget)
            ) item.copy(cell = from.cell) else item
        }
        val pages = if (target.screen in screens) screens else screens + target.screen
        return copy(screens = pages, items = listOf(moved) + others)
            .collapseFolders().arrange(invisible = invisible).trimPages()
    }

    private fun stack(incoming: Item, target: Item): Workspace {
        val members = if (target.isStack) children(target.id) else listOf(target)
        if (members.size >= MAX_STACK_WIDGETS || incoming.spanX == 1 && incoming.spanY == 1) return this
        val parent = if (target.isStack) target else Item(
            nextId, "", type = ItemType.STACK, cell = target.cell, spanX = target.spanX, spanY = target.spanY
        )
        val rest = items.filterNot { it.id == target.id || it.id == incoming.id || it.cell.container == parent.id }
        val stack = (listOf(incoming) + members).mapIndexed { rank, item ->
            item.copy(cell = Cell(-1, rank, 0, parent.id))
        }
        return copy(items = rest + parent + stack).arrange().trimPages()
    }

    fun addToStack(stackId: Long, member: Item): Workspace {
        val stack = items.firstOrNull { it.id == stackId && it.isStack } ?: return this
        if (!member.isWidget || member.isStack || member.spanX != stack.spanX || member.spanY != stack.spanY) return this
        if (member.widgetId > 0 && items.any { it.type == member.type && it.widgetId == member.widgetId }) return this
        return stack(member.copy(id = nextId), stack)
    }

    fun removeStackMember(id: Long, member: Long): Workspace {
        if (items.none { it.isStack && it.id == id }) return this
        val cards = children(id)
        if (cards.none { it.id == member }) return this
        if (cards.size == 1) return remove(setOf(id), false)
        return copy(items = items.filterNot { it.id == member }).arrange()
    }

    // A single remaining card is still editable until the panel closes.
    // Also finish interrupted edits on cold restore.
    fun finishStackEdit(id: Long): Workspace {
        val parent = items.firstOrNull { it.id == id && it.isStack } ?: return this
        val only = children(id).singleOrNull() ?: return this
        val others = items.filterNot { it.id == parent.id || it.id == only.id }
        return copy(items = others + only.copy(cell = parent.cell))
    }

    fun reorderStack(id: Long, widget: Long, index: Int): Workspace {
        if (items.none { it.id == id && it.isStack }) return this
        val order = children(id).toMutableList()
        val from = order.indexOfFirst { it.id == widget }
        if (from < 0 || index !in order.indices || from == index) return this
        order.add(index, order.removeAt(from))
        val ranked = order.mapIndexed { rank, item -> item.copy(cell = item.cell.copy(x = rank)) }
        return copy(items = items.filterNot { it.cell.container == id } + ranked)
    }

    fun rotateStack(id: Long, step: Int): Workspace {
        if (items.none { it.id == id && it.isStack }) return this
        val current = children(id)
        if (current.size < 2) return this
        val rotated = current.mapIndexed { index, item ->
            item.copy(cell = item.cell.copy(x = (index - step).mod(current.size)))
        }
        return copy(items = items.filterNot { it.cell.container == id } + rotated)
    }

    private fun moveToDock(from: Item, x: Int, invisible: Set<Long> = emptySet()): Workspace {
        if (from.isWidget || from.spanX != 1 || from.spanY != 1) return this
        val allDock = children(HOTSEAT).filterNot { it.id == from.id }
        val visibleDock = allDock.filterNot { it.id in invisible }.toMutableList()
        val hiddenDock = allDock.filter { it.id in invisible }
        if (visibleDock.size >= grid.dockCapacity) return this
        visibleDock.add(x.coerceIn(0, visibleDock.size), from)
        val dock = visibleDock + hiddenDock
        val others = items.filterNot { it.inDock || it.id == from.id }
        return copy(items = others + dock.mapIndexed { index, item ->
            item.copy(cell = Cell(0, index, 0, HOTSEAT))
        }).collapseFolders().arrange(invisible = invisible).trimPages()
    }

    private fun putInFolder(from: Item, folder: Long, position: Int = Int.MAX_VALUE): Workspace {
        if (!from.isShortcut || items.none { it.id == folder && it.isFolder }) return this
        val members = children(folder).filterNot { it.id == from.id }.toMutableList()
        val index = position.coerceIn(0, members.size)
        if (from.cell.container == folder && from.cell.x == index) return this
        val member = if (from.cell.container == folder) from else from.copy(cell = Cell(-1, index, 0, folder))
        members.add(index, member)
        val rest = items.filterNot { it.id == from.id || it.cell.container == folder }
        return copy(items = rest + members.mapIndexed { rank, item ->
            item.copy(cell = item.cell.copy(x = rank))
        }).collapseFolders().arrange().trimPages()
    }

    fun moveSelection(
        id: Long,
        selected: Set<Long>,
        target: Cell,
        combine: Boolean,
        invisible: Set<Long> = emptySet(),
    ): Workspace {
        if (id !in selected || selected.size < 2 || target.container == HOTSEAT) return move(id, target, combine, invisible)
        val start = items.find { it.id == id && it.isShortcut } ?: return move(id, target, combine, invisible)
        val others = selected - id
        val batch = items.filter { it.id in others && it.isShortcut }
        if (batch.isEmpty()) return move(id, target, combine, invisible)
        val hovered = items.find { it.id !in invisible && it.covers(target) }
        if (hovered?.id in selected) return this
        val destination = when {
            target.container > 0 -> target.container
            combine && hovered?.isFolder == true -> hovered.id
            combine && hovered?.isShortcut == true -> return makeFolder(selected + hovered.id, hovered.id)
            else -> null
        }
        if (destination != null) {
            if (items.none { it.id == destination && it.isFolder }) return this
            val incoming = listOf(start) + batch
            val members = children(destination).filterNot { it.id in selected }.toMutableList()
            val position = if (target.container > 0) target.x.coerceIn(0, members.size) else members.size
            members.addAll(position, incoming)
            val rest = items.filterNot { it.cell.container == destination || it in incoming }
            return copy(items = rest + members.mapIndexed { rank, item ->
                val y = if (item.cell.container == destination) item.cell.y else 0
                item.copy(cell = Cell(-1, rank, y, destination))
            }).collapseFolders().arrange(invisible = invisible).trimPages()
        }
        if (target.container != DESKTOP || target.screen !in screens && target.screen != nextScreen) return this
        val staged = copy(items = items.filterNot { it in batch })
        val moved = staged.move(id, target, combine = false, invisible = invisible)
        val overflow = batch.map { it.copy(cell = Cell(target.screen, -1, -1)) }
        return moved.copy(items = moved.items + overflow).arrange(invisible = invisible).trimPages()
    }

    fun moveToScreen(ids: Set<Long>, destination: Long): Workspace {
        if (destination !in screens && destination != nextScreen) return this
        val moving = items.filter { it.id in ids && (it.onDesktop || it.isShortcut) && it.cell.screen != destination }
        if (moving.isEmpty()) return this
        val pages = if (destination in screens) screens else screens + destination
        val moved = moving.map { it.copy(cell = Cell(destination, -1, -1)) }
        return copy(screens = pages, items = items - moving.toSet() + moved)
            .collapseFolders().arrange().trimPages()
    }

    fun groupSelection(ids: Set<Long>, page: Long): Workspace {
        val selected = items.filter { it.id in ids && it.isShortcut }
        val anchor = selected.firstOrNull { it.onDesktop && it.cell.screen == page }
            ?: selected.firstOrNull { it.onDesktop }
        if (anchor != null) return makeFolder(ids, anchor.id)
        if (selected.size < 2 || page !in screens) return this
        return createFolder(selected, Cell(page, -1, -1))
    }

    fun makeFolder(ids: Set<Long>, anchorId: Long = ids.firstOrNull() ?: -1): Workspace {
        val anchor = items.find { it.id == anchorId && it.cell.container < 0 } ?: return this
        val selected = items.filter { it.id in ids && it.isShortcut }.sortedBy { it.id != anchorId }
        if (selected.size < 2 || anchor !in selected) return this
        return createFolder(selected, anchor.cell)
    }

    private fun createFolder(selected: List<Item>, cell: Cell): Workspace {
        val folder = Item(nextId, "", type = ItemType.FOLDER, cell = cell)
        val members = selected.mapIndexed { index, item ->
            item.copy(cell = Cell(-1, index, 0, folder.id))
        }
        val rest = items.filterNot { it in selected }
        return copy(items = rest + folder + members).collapseFolders().arrange().trimPages()
    }

    fun changeGrid(newGrid: Grid): Workspace {
        if (grid == newGrid) return this
        val resized = copy(grid = newGrid, items = items.map { it.onGrid(newGrid) })
        val overflow = resized.items.filter { it.onDesktop && !it.fits(newGrid) }.groupBy { it.cell.screen }
        if (overflow.isEmpty()) return resized.arrange().trimPages()

        // Overflow belongs to its source page. Fill new pages immediately
        // after that page in reading order, leaving intentional gaps in place.
        val pages = mutableListOf<Long>()
        val relocated = mutableMapOf<Long, Item>()
        var next = nextScreen
        for (source in screens) {
            pages += source
            val displaced = overflow[source] ?: continue
            val extra = mutableListOf<Long>()
            val placed = mutableListOf<Item>()
            for (item in displaced.sortedWith(compareBy<Item> { it.cell.y }.thenBy { it.cell.x })) {
                val width = item.spanX.coerceAtMost(newGrid.columns)
                val height = item.spanY.coerceAtMost(newGrid.rows)
                val cell = extra.firstNotNullOfOrNull { page ->
                    resized.vacantCell(page, width, height, placed, null)
                } ?: Cell(next++, 0, 0).also { extra += it.screen }
                val moved = item.copy(cell = cell, spanX = width, spanY = height)
                relocated[item.id] = moved
                placed += moved
            }
            pages += extra
        }
        return resized.copy(screens = pages, items = resized.items.map { relocated[it.id] ?: it })
            .arrange().trimPages()
    }

    fun reorderScreen(id: Long, index: Int): Workspace {
        if (id !in screens || index !in screens.indices) return this
        val pages = screens.toMutableList()
        pages.remove(id)
        pages.add(index, id)
        return copy(screens = pages)
    }

    private fun pageType(id: Long) = screenMetadata[id]?.type ?: 0

    internal fun canDeletePage(id: Long): Boolean {
        if (id !in screens || items.any { it.onDesktop && it.cell.screen == id }) return false
        val type = pageType(id)
        return type != QUICK_CALL_SCREEN && screens.any { it != id && pageType(it) == type }
    }

    internal fun deleteEmptyPage(id: Long): Workspace =
        if (canDeletePage(id)) keepPages(screens - id) else this

    // A default page may be deleted. Keep one page per screen type and
    // promote the first ordinary page, as Workspace.onDefaultScreenDelete does.
    internal fun trimPages(): Workspace {
        if (screens.size <= 1) return this
        val retained = items.filter { it.onDesktop }.mapTo(mutableSetOf()) { it.cell.screen }
        for ((type, pages) in screens.groupBy(::pageType)) {
            if (type == QUICK_CALL_SCREEN) retained.addAll(pages)
            else if (pages.none(retained::contains)) retained += defaultScreen.takeIf { it in pages } ?: pages.first()
        }
        return keepPages(screens.filter(retained::contains))
    }

    private fun keepPages(retained: List<Long>): Workspace {
        if (retained.size == screens.size) return this
        val home = defaultScreen.takeIf { it in retained }
            ?: retained.firstOrNull { pageType(it) == pageType(defaultScreen) }
            ?: retained.first()
        return copy(screens = retained, defaultScreen = home, screenMetadata = screenMetadata.filterKeys { it in retained })
    }

    private fun collapseFolders(): Workspace {
        val contents = items.groupBy { it.cell.container }
        val small = items.filter { (it.isFolder || it.isStack) && contents[it.id].orEmpty().size < 2 }
        if (small.isEmpty()) return this
        val ids = small.mapTo(mutableSetOf()) { it.id }
        val remaining = items.filterNot { it.id in ids || it.cell.container in ids }
        val singles = small.mapNotNull { folder ->
            contents[folder.id]?.singleOrNull()?.copy(cell = folder.cell)
        }
        return copy(items = remaining + singles)
    }

    // Reserve valid rectangles before relocating conflicts, so an overflow never
    // displaces an unrelated item on a later page.
    fun arrange(compact: Boolean = false, invisible: Set<Long> = emptySet()): Workspace {
        val pages = screens.distinct().ifEmpty { listOf(1L) }.toMutableList()
        val folders = items.filter { it.isFolder }.mapTo(mutableSetOf()) { it.id }
        val stacks = items.filter { it.isStack }.mapTo(mutableSetOf()) { it.id }
        val placed = mutableListOf<Item>()
        val pending = mutableListOf<Item>()
        val dock = mutableListOf<Item>()
        val members = mutableListOf<Item>()
        val baseCandidates = when {
            compact -> items.sortedWith(compareBy<Item> { pages.indexOf(it.cell.screen) }
                .thenBy { it.cell.y }.thenBy { it.cell.x })
            grid.columns == 5 && items.any { it.onDesktop && it.isSyncClock && it.spanX == 4 } ->
                items.sortedBy { it.onDesktop && it.isSyncClock }
            else -> items
        }
        // Always place visible items before hidden/unavailable rows so a retained ghost
        // entry never displaces a visible icon or steals a dock slot.
        val candidates = if (invisible.isEmpty()) baseCandidates else baseCandidates.sortedBy { it.id in invisible }

        for (original in candidates) {
            val item = original.onGrid(grid)
            when {
                item.cell.container in folders && item.isShortcut -> members += item
                item.cell.container in stacks && item.isWidget && !item.isStack -> members += item
                // Tablet ranks include the leading function icons. Normalize the ranks
                // before deciding whether the last app fits the dock.
                item.inDock && item.spanX == 1 && item.spanY == 1 && !item.isWidget &&
                    (item.id in invisible || dock.count { it.id !in invisible } < grid.dockCapacity) -> dock += item
                item.onDesktop && item.cell.screen in pages && item.fits(grid) &&
                    (!compact || item.spanX > 1 || item.spanY > 1 || item.isWidget) &&
                    placed.none { it.overlaps(item) } -> placed += item
                else -> pending += item
            }
        }

        for (item in pending) {
            val width = item.spanX.coerceIn(1, grid.columns)
            val height = item.spanY.coerceIn(1, grid.rows)
            var candidate: Cell? = null
            if (item.isSyncClock && width == grid.columns && item.onDesktop && item.cell.x >= 0) {
                // A clock that gained a column cannot displace an icon already
                // occupying it. Append after the last row, including widgets.
                val last = pages.last()
                val row = placed.filter { it.cell.screen == last }.maxOfOrNull { it.cell.y + it.spanY } ?: 0
                if (row + height <= grid.rows) candidate = Cell(last, 0, row)
            } else {
                val start = pages.indexOf(item.cell.screen).coerceAtLeast(0)
                for (page in pages.drop(start)) {
                    if (screenMetadata[page]?.type == QUICK_CALL_SCREEN) continue
                    candidate = vacantCell(page, width, height, placed, if (compact) null else item.cell)
                    if (candidate != null) break
                }
            }
            if (candidate == null) {
                if (item.id in invisible && item.onDesktop && item.cell.screen in pages && item.fits(grid)) {
                    // Never spawn a blank page just to house a retained invisible row.
                    candidate = item.cell
                } else {
                    val page = pages.max() + 1
                    pages += page
                    candidate = Cell(page, 0, 0)
                }
            }
            placed += item.copy(cell = candidate, spanX = width, spanY = height)
        }

        dock.sortedBy { it.cell.x }.forEachIndexed { index, item ->
            placed += item.copy(cell = Cell(0, index, 0, HOTSEAT))
        }
        members.groupBy { it.cell.container }.forEach { (id, children) ->
            children.sortedBy { it.cell.x }.forEachIndexed { index, item ->
                placed += item.copy(cell = item.cell.copy(x = index, container = id))
            }
        }
        return copy(screens = pages, items = placed, defaultScreen = defaultScreen.takeIf { it in pages } ?: pages.first())
    }

    private fun vacantCell(
        page: Long, width: Int, height: Int, placed: List<Item>, origin: Cell?, firstSlot: Int = 0,
    ): Cell? {
        val occupied = BooleanArray(grid.columns * grid.rows)
        for (item in placed) {
            if (item.cell.screen != page) continue
            for (y in item.cell.y until item.cell.y + item.spanY) {
                for (x in item.cell.x until item.cell.x + item.spanX) {
                    occupied[y * grid.columns + x] = true
                }
            }
        }
        var best: Cell? = null
        var distance = Int.MAX_VALUE
        for (y in 0..grid.rows - height) {
            for (x in 0..grid.columns - width) {
                if (y * grid.columns + x < firstSlot) continue
                if ((y until y + height).any { row ->
                        (x until x + width).any { col -> occupied[row * grid.columns + col] }
                    }) continue
                if (origin == null || origin.x < 0 || origin.screen != page) return Cell(page, x, y)
                val score = abs(x - origin.x) + abs(y - origin.y)
                if (score < distance) {
                    distance = score
                    best = Cell(page, x, y)
                }
            }
        }
        return best
    }
}
