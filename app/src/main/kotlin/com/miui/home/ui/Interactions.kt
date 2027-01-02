package com.miui.home.ui

import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import android.os.SystemClock
import com.miui.home.HomeHaptics
import android.view.MotionEvent
import androidx.compose.animation.core.spring
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.LayoutCoordinates
import com.miui.home.R
import com.miui.home.home
import com.miui.home.launcher.Launcher
import com.miui.home.launcher.installAction
import com.miui.home.model.AppEntry
import com.miui.home.model.Cell
import com.miui.home.model.MAX_STACK_WIDGETS
import com.miui.home.model.HOTSEAT
import com.miui.home.model.LAPTOP_APPS
import com.miui.home.model.packApps
import com.miui.home.model.DESKTOP
import com.miui.home.model.Workspace
import com.miui.home.model.Item
import com.miui.home.model.Preference
import com.miui.home.model.ItemType
import com.miui.home.launcher.phonePin
import com.miui.home.model.isLauncherTablet
import com.miui.home.model.appKey
import com.miui.home.recents.HomeTransitions
import com.miui.home.widget.SystemMaml
import com.miui.home.widget.themePackage
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

enum class Panel { NONE, SETTINGS, WIDGETS, PAGES, EFFECTS, DRAWER, SEARCH, SEARCH_MENU }

class DragSource(val entry: AppEntry, val shortcut: ShortcutInfo? = null, val icon: Bitmap? = null) {
    var bounds = Rect.Zero
}

data class Drag(val item: Item, val pointer: Offset, val grab: Offset, val bounds: Rect, val source: DragSource? = null) {
    val center get() = pointer - grab
}

internal data class SettlingDrop(
    val drag: Drag,
    val batch: Set<Long>,
    val hiddenIds: Set<Long>,
    val targetRect: Rect,
    val startScale: Float,
    val mergeInto: Boolean,
    val predictedDisplacement: Map<Long, Cell>,
    val folderTarget: Pair<Long, Int>? = null,
    val baselineWorkspace: Workspace,
    val expectsWorkspaceChange: Boolean,
)

/** Project a desktop slot rectangle through the edit-mode page transform into root pixels. */
internal fun desktopRectInRoot(
    slot: Rect,
    viewport: IntSize,
    scale: Float,
    shiftY: Float,
    rtl: Boolean = false,
): Rect {
    val left = if (rtl) viewport.width - slot.right else slot.left
    val right = if (rtl) viewport.width - slot.left else slot.right
    val cx = viewport.width * .5f
    val cy = viewport.height * .5f
    return Rect(
        left = cx + (left - cx) * scale,
        top = cy + (slot.top - cy) * scale + shiftY,
        right = cx + (right - cx) * scale,
        bottom = cy + (slot.bottom - cy) * scale + shiftY,
    )
}

data class DropTarget(val cell: Cell, val partner: Long? = null) {
    fun place(space: Workspace, source: Drag, selection: Set<Long>, invisible: Set<Long> = emptySet()): Workspace {
        if (source.source != null) return space.place(source.item, cell, partner != null, invisible)
        if (cell.container == HOTSEAT && partner != null) {
            val ids = if (source.item.id in selection) selection else setOf(source.item.id)
            return space.makeFolder(ids + partner, partner)
        }
        return space.moveSelection(source.item.id, selection, cell, partner != null, invisible)
    }
}

@Stable
class Interactions internal constructor(
    val activity: Launcher,
    internal val desktop: Interactions? = null,
    internal val appDock: AppDock? = null,
) {
    val home = activity.home
    internal val tablet = activity.isLauncherTablet()
    var drawerMenuBounds: Rect? = null
        private set
    internal val coordinates = mutableMapOf<Long, LayoutCoordinates>()
    internal val labels = mutableMapOf<Long, LayoutCoordinates>()
    internal val folderPreviews = mutableMapOf<Long, Map<Long, Rect>>()
    val widgetLayers = mutableStateMapOf<Long, GraphicsLayer>()
    internal val mamlHosts = mutableMapOf<Long, SystemMaml.Host>()
    internal val displayedPhotos = mutableMapOf<Pair<Long, Int>, Pair<String?, Int>>()
    var editing by mutableStateOf(false)
    internal var dismissedSparePage by mutableStateOf(false)
    internal val showsSparePage get() = draggingId != null || settlingDrop != null || editing && !dismissedSparePage
    internal val editZoom = EditZoom()
    internal val thumbnails = mutableStateMapOf<Long, Rect>()
    internal val thumbnailTarget by derivedStateOf {
        val pointer = drag?.pointer
        if (!editing || pointer == null) null else thumbnails.entries.firstOrNull { it.value.contains(pointer) }?.key
    }
    var widgetFilter by mutableStateOf<AppEntry?>(null)
    var panel by mutableStateOf(Panel.NONE)
    var previewEffect by mutableStateOf<String?>(null)
    private var openFolder by mutableStateOf<Long?>(null)
    internal var folderChangeNanos: Long? = null
        private set
    var folderId: Long?
        get() = openFolder
        set(value) {
            if (openFolder == value) return
            settlingDrop = null
            outsideFolder = false
            folderZone?.finishRename?.invoke()
            folderChangeNanos = System.nanoTime()
            if (activity.primary) home.transitions.finishIconReturns()
            openFolder = value
        }
    internal var stackPanel by mutableStateOf<StackPanel?>(null)
    internal val themeOptions = mutableStateMapOf<Long, List<com.miui.home.widget.ThemeOption>>()
    internal val stackContent = mutableMapOf<Long, @androidx.compose.runtime.Composable (StackCard) -> Unit>()
    var selected by mutableStateOf(emptySet<Long>())
    var menu by mutableStateOf<Item?>(null)
    internal var pressedId by mutableStateOf<Long?>(null)
    internal var pressedPreviewId by mutableStateOf<Long?>(null)
    internal var holdingMenu by mutableStateOf(false)
    internal var menuAnchor by mutableStateOf<Item?>(null)
    var customize by mutableStateOf<Item?>(null)
    var drag by mutableStateOf<Drag?>(null)
    internal var settlingDrop by mutableStateOf<SettlingDrop?>(null)
    internal var resizing by mutableStateOf<CornerResize?>(null)
    var pagingDrag by mutableStateOf(false)
    val draggingId by derivedStateOf { drag?.item?.id }
    internal val activeDragId get() = draggingId ?: settlingDrop?.drag?.item?.id

    internal fun isDragHidden(id: Long): Boolean {
        val active = drag
        if (active != null) {
            return active.item.id == id || (active.item.id in selected && id in selected)
        }
        val settling = settlingDrop
        return settling != null && id in settling.hiddenIds
    }

    internal fun activeDisplacement(space: Workspace): Map<Long, Cell> {
        if (drag != null) return displacement
        val settling = settlingDrop
        if (settling != null && space === settling.baselineWorkspace) return settling.predictedDisplacement
        return emptyMap()
    }
    var folderZone: FolderDropZone? = null
    internal var outsideFolder by mutableStateOf(false)
        private set
    var displacement by mutableStateOf<Map<Long, Cell>>(emptyMap())
    var mergeTarget by mutableStateOf<Long?>(null)
    fun overRemoveArea(point: Offset): Boolean = point.y < geometry.status + 42f * geometry.density &&
        abs(point.x - geometry.size.width / 2f) < 56f * geometry.density
    private var enteredFolderAt: Offset? = null
    val externalIcons = mutableSetOf<DragSource>()
    var drawerMenu by mutableStateOf<AppEntry?>(null)
    var drawerTracking by mutableStateOf(false)
    var drawerRelease by mutableIntStateOf(0)
        private set
    var drawerVelocity = 0f
    var drawerReleaseNanos: Long? = null
    var drawerEditing by mutableStateOf(false)
    var drawerProgress by mutableFloatStateOf(0f)
    val showingDrawer by derivedStateOf { drawerProgress > 0f || panel == Panel.DRAWER }
    var drawerScrolled: () -> Boolean = { false }
    internal var drawerIndex = Rect.Zero
    var workOnly by mutableStateOf(false)
    var activePage by androidx.compose.runtime.mutableLongStateOf(1L)
    internal var externalDock = false
    lateinit var geometry: Geometry
    val inModal get() = stackPanel != null || menu != null || customize != null || panel != Panel.NONE
    val canGoBack get() = drag != null || inModal || folderId != null || editing
    val launcherState get() = requireNotNull(home.state.value).let { state ->
        val apps = if (desktop != null) state.savedLayouts[LAPTOP_APPS] else null
        if (apps == null) state else state.copy(workspace = apps)
    }

    internal fun layout(transform: (Workspace) -> Workspace) {
        if (desktop == null) {
            home.layout(transform)
            return
        }
        val rtl = activity.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        home.edit { state ->
            val apps = state.savedLayouts[LAPTOP_APPS] ?: return@edit state
            if (!state.laptop || state.locked) return@edit state
            val next = transform(apps).packApps(rtl)
            state.copy(savedLayouts = state.savedLayouts + (LAPTOP_APPS to next))
        }
    }

    internal fun addToDesktop(item: Item) {
        val root = desktop ?: return
        menu = null
        val screen = root.activePage
        home.layout { workspace ->
            if (workspace.items.any { it.intent == item.intent && it.profile == item.profile }) {
                home.toast(R.string.phone_pin_exists)
                workspace
            } else workspace.add(item, screen)
        }
    }

    fun haptic() {
        home.haptics.play(HomeHaptics.Effect.HOLD)
    }

    // A graphics-layer flight can finish without another layout callback. Resolve the
    // current transform when a gesture starts, especially inside a moving folder.
    internal fun currentBounds(id: Long): Rect? {
        if (externalDock) launcherState.workspace.items.firstOrNull { it.id == id && it.inDock }
            ?.let { return workspaceBounds(it) }
        val layout = coordinates[id]
        if (layout != null && layout.isAttached) {
            val current = layout.boundsInRoot()
            if (!current.isEmpty) return current
        }
        val zone = folderZone?.takeIf { it.folder == folderId }
        return zone?.iconBounds(id, geometry.icon) ?: drawerMenuBounds?.takeIf { id == -1L }
    }

    fun bounds(id: Long): AndroidRect? = currentBounds(id)?.let {
        AndroidRect(it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt())
    }

    internal fun workspaceBounds(item: Item): Rect? {
        if (geometry.split != null && !externalDock) return currentBounds(item.id)
        val state = launcherState
        val transitions = home.transitions
        if (item.inDock) {
            val dock = home.catalog.value.visibleChildren(state, HOTSEAT)
            val index = dock.indexOf(item)
            if (index < 0) return null
            val size = geometry.dockIcon(dock.size)
            val left = (geometry.dockX(index, dock.size) - size / 2f).roundToInt().toFloat()
            val top = (geometry.dockY - size / 2f).roundToInt().toFloat()
            return Rect(left, top, left + size, top + size)
        }
        if (!item.onDesktop || item.cell.screen != activePage) return null
        val base = geometry.slotBounds(item, false)
        val x = base.left.roundToInt() + transitions.pageOrigin - transitions.scrollPixels
        val y = base.top.roundToInt().toFloat()
        return Rect(x, y, x + base.width.roundToInt(), y + base.height.roundToInt())
    }

    internal fun returnIcon(pkg: String, user: Int, component: android.content.ComponentName?): HomeTransitions.IconTarget? {
        if (editing || inModal || activity.pickingGrid || activePage < 0) return null
        val state = launcherState
        val space = state.workspace
        val catalog = home.catalog.value
        val hidden = catalog.hidden(state)
        val folder = folderId
        val zone = folderZone?.takeIf { it.folder == folder }
        val scene = home.transitions.motion
        var alias: HomeTransitions.IconTarget? = null
        for (item in space.items) {
            if (item.type != ItemType.APP || !catalog.isVisible(item, hidden)) continue
            if (folder != null && item.cell.container != folder) continue
            val parent = if (item.cell.container > 0) space.items.firstOrNull { it.id == item.cell.container } else null
            val root = parent ?: item
            if (folder == null && !root.inDock && (!root.onDesktop || root.cell.screen != activePage)) continue
            val entry = catalog.resolve(item) ?: continue
            if (entry.packageName != pkg || entry.userId != user) continue
            // Input uses the on-screen (possibly pressed or scaled) rectangle. The
            // destination must be in the untransformed grid at the end of the return.
            val slot = when {
                folder != null -> zone?.iconBounds(item.id, geometry.icon)
                parent != null -> {
                    val local = folderPreviews[parent.id]?.get(item.id) ?: continue
                    workspaceBounds(parent)?.let { local.translate(it.topLeft) }
                }
                else -> workspaceBounds(item)
            } ?: continue
            if (slot.isEmpty || slot.left < 0 || slot.right > geometry.size.width ||
                slot.top < 0 || slot.bottom > geometry.size.height) continue
            val rect = AndroidRect(slot.left.roundToInt(), slot.top.roundToInt(), slot.right.roundToInt(), slot.bottom.roundToInt())
            val originX = scene.scrollPixels
            val originY = zone?.offset?.toInt() ?: 0
            val target = HomeTransitions.IconTarget(rect, item.id, root.inDock || zone != null, entry = entry) {
                when {
                    zone != null -> Offset(0f, (originY - zone.offset.toInt()).toFloat())
                    root.inDock -> Offset.Zero
                    else -> Offset(originX - scene.scrollPixels, 0f)
                }
            }
            if (component == null || entry.key.component == component) return target
            if (alias == null) alias = target
        }
        return alias
    }

    internal fun showStack(stack: Item, editing: Boolean, captured: Map<Long, StackPose> = emptyMap()) {
        menu = null
        stackPanel = StackPanel(stack.id, editing, captured)
    }

    fun extractWidget(stack: Item, member: Item) {
        menu = null
        home.layout { space ->
            val current = space.items.firstOrNull { it.id == member.id && it.cell.container == stack.id }
            if (current == null) space else space.moveOut(current.id, stack.cell.screen)
        }
    }

    fun homePressed() {
        stackPanel?.close()
        menu = null
        customize = null
        drag = null
        settlingDrop = null
        resizing = null
        folderId = null
        drawerMenu = null
        drawerTracking = false
        drawerVelocity = 0f
        drawerReleaseNanos = null
        drawerEditing = false
        panel = Panel.NONE
        widgetFilter = null
        selected = emptySet()
        editing = false
        workOnly = false
    }

    fun back() {
        when {
            resizing != null -> resizing = null
            drag != null -> drag = null
            settlingDrop != null -> settlingDrop = null
            customize != null -> customize = null
            stackPanel != null -> stackPanel?.close()
            menu != null -> menu = null
            drawerMenu != null -> drawerMenu = null
            panel != Panel.NONE -> panel = Panel.NONE
            folderZone?.finishRename != null -> folderZone?.finishRename?.invoke()
            folderId != null -> folderId = null
            else -> {
                selected = emptySet()
                editing = false
            }
        }
    }

    fun edit(keepFolder: Boolean = false) {
        if (desktop != null) return
        if (activePage < 0L || launcherState.simple && com.miui.home.BuildConfig.FLAVOR == "system") return
        if (launcherState.locked) home.toast(R.string.locked)
        else {
            if (!keepFolder) folderId = null
            menu = null
            editing = true
        }
    }

    fun select(item: Item) {
        home.haptics.play(HomeHaptics.Effect.SELECT)
        selected = if (item.id in selected) selected - item.id else selected + item.id
    }

    fun open(item: Item) {
        appDock?.let { return it.open(item) }
        when {
            editing && item.isShortcut -> select(item)
            item.isFolder -> folderId = item.id
            editing && item.isStack -> showStack(item, true)
            editing && item.isWidget -> customize = item
            item.isStack -> showStack(item, false)
            item.type == ItemType.PROGRESS -> home.installAction(item, remove = false)
            item.isClock() -> openWidget(item, "com.android.deskclock")
            item.isWeather() -> openWidget(item, "com.miui.weather2")
            item.type == ItemType.MAML -> openWidget(item, item.themePackage())
            else -> {
                desktop?.homePressed()
                activity.launch(item, bounds(item.id))
            }
        }
    }

    internal fun openWidget(item: Item, pkg: String?, intent: android.content.Intent? = null, animate: Boolean = true) {
        val target = intent ?: pkg?.let(activity.packageManager::getLaunchIntentForPackage)
        if (target == null) {
            home.toast(R.string.not_available)
            return
        }
        val host = activity.widgetLaunch
        if (animate && host != null) host.open(item, target) else activity.open(target)
    }

    fun remove(ids: Set<Long>) {
        if (launcherState.locked) return
        val pins = if (launcherState.drawer) emptyList() else launcherState.workspace.items
            .filter { it.id in ids }.mapNotNull { it.phonePin() }
        launcherState.workspace.items.filter { it.type == ItemType.PROGRESS && it.id in ids }
            .forEach { home.installAction(it, remove = true) }
        if (pins.isEmpty()) layout { it.remove(ids, false) } else home.mirror.remove(pins, ids)
        selected = emptySet()
        menu = null
        customize = null
    }

    fun longPress(item: Item?) {
        if (launcherState.simple && (item != null || com.miui.home.BuildConfig.FLAVOR == "system")) {
            if (item != null && !item.isWidget) haptic()
            return
        }
        if (item == null) home.haptics.play(HomeHaptics.Effect.EDIT) else haptic()
        if (item != null) {
            if (!editing) {
                if (launcherState.locked && (item.isFolder || item.isWidget)) home.toast(R.string.locked)
                else {
                    menu = item
                    menuAnchor = item
                }
            }
        } else if (!editing) edit(keepFolder = true)
    }

    fun beginExternalDrag(source: DragSource, down: Offset, current: Offset) {
        if (launcherState.locked) return
        val rect = source.bounds
        homePressed()
        drawerProgress = 0f
        val icon = if (source.shortcut == null) rect else {
            val radius = geometry.icon * .5f
            Rect(down.x - radius, down.y - radius, down.x + radius, down.y + radius)
        }
        settlingDrop = null
        drag = Drag(source.entry.item(-1), current, down - icon.center, icon, source)
        enteredFolderAt = null
    }

    fun showDrawerMenu(source: DragSource) {
        if (!activity.primary) {
            drawerMenu = source.entry
            return
        }
        val item = source.entry.item(-1L)
        drawerMenuBounds = source.bounds
        menuAnchor = item
        menu = item
    }

    fun trackDrawer(fraction: Float) {
        drawerTracking = true
        drawerProgress = fraction.coerceIn(0f, 1f)
    }

    fun settleDrawer(open: Boolean, velocity: Float, releaseNanos: Long?) {
        drawerRelease++
        drawerReleaseNanos = releaseNanos
        drawerVelocity = velocity
        drawerTracking = false
        panel = if (open) Panel.DRAWER else Panel.NONE
        if (!open) workOnly = false
    }

    fun beginDrag(item: Item, down: Offset, current: Offset) {
        if (launcherState.locked || launcherState.simple && item.isWidget) return
        val rect = currentBounds(item.id) ?: return
        menu = null
        menuAnchor = null
        settlingDrop = null
        drag = Drag(item, current, down - rect.center, rect)
        enteredFolderAt = null
        outsideFolder = false
    }

    fun dragTo(point: Offset) {
        val current = drag?.copy(pointer = point) ?: return
        drag = current
        val zone = folderZone?.takeIf { it.folder == folderId } ?: return
        val entry = enteredFolderAt
        if (entry != null && (entry - point).getDistance() < geometry.icon / 2) return
        enteredFolderAt = null
        outsideFolder = !zone.bounds.isEmpty &&
            !zone.bounds.inflate(geometry.icon * .4f).contains(zone.localPoint(current.center))
    }

    fun dropTarget(page: Long = activePage): DropTarget? {
        val current = drag ?: return null
        if (thumbnailTarget != null) return null
        val item = current.item
        val point = current.center
        val open = folderId
        if (open != null) {
            val zone = folderZone?.takeIf { it.folder == open }
            return DropTarget(Cell(-1, zone?.rank(point, item) ?: Int.MAX_VALUE, 0, open), open)
        }
        if (overRemoveArea(point)) return null
        val state = launcherState
        val space = state.workspace
        val catalog = home.catalog.value
        val hidden = catalog.hidden(state)
        val dockCount = space.items.count { it.inDock && it.id != item.id && catalog.isItemVisible(state, it, hidden) }
        val hovered = geometry.target(point, page, dockCount, editing) ?: return null
        val calls = space.quickCallPage
        if (calls != null && (item.cell.screen == calls || hovered.screen == calls)) {
            if (item.cell.screen != calls || hovered.screen != calls || hovered.y == 0) return null
            return DropTarget(hovered, null)
        }
        val hit = if (hovered.container == HOTSEAT) {
            space.items.firstOrNull {
                it.inDock && it.id != item.id && catalog.isItemVisible(state, it, hidden) &&
                    currentBounds(it.id)?.contains(point) == true
            }
        } else space.items.firstOrNull {
            it.id != item.id && catalog.isItemVisible(state, it, hidden) && it.covers(hovered)
        }
        // Use the original grid slot for hit testing while other icons make room.
        if (hit != null) {
            val rect = if (hit.inDock) currentBounds(hit.id) else geometry.slotBounds(hit, editing)
            val inside = rect != null && rect.contains(point)
            if (item.isShortcut && inside && hit.isFolder) return DropTarget(Cell(-1, Int.MAX_VALUE, 0, hit.id), hit.id)
            if (item.isShortcut && hit.isShortcut && !(hit.inDock && item.inDock) && inside &&
                (point - rect.center).getDistance() < geometry.icon * .33f
            ) return DropTarget(hit.cell, hit.id)
            if (item.isWidget && hit.isWidget && rect != null && !item.isStack &&
                item.spanX == hit.spanX && item.spanY == hit.spanY && (item.spanX > 1 || item.spanY > 1) &&
                (!hit.isStack || space.children(hit.id).size < MAX_STACK_WIDGETS)
            ) {
                val bounds = Rect(point - Offset(rect.width, rect.height) / 2f, rect.size)
                val overlap = rect.intersect(bounds)
                if (!overlap.isEmpty && overlap.width * overlap.height >= rect.width * rect.height * .40f) {
                    return DropTarget(hit.cell, hit.id)
                }
            }
        }
        if (hovered.container == HOTSEAT || item.isShortcut) return DropTarget(hovered)
        return geometry.itemTarget(point, page, item, editing)?.let { DropTarget(it) }
    }

    fun preview(target: DropTarget) {
        val source = drag ?: return
        if (target.partner != null) {
            mergeTarget = target.partner
            displacement = emptyMap()
            return
        }
        val state = launcherState
        val layout = state.workspace
        val invisible = home.catalog.value.invisibleIds(state)
        val moved = target.place(layout, source, selected, invisible)
        val positions = moved.items.associate { it.id to it.cell }
        displacement = buildMap {
            for (item in layout.items) {
                if (!item.onDesktop || item.id == source.item.id || item.id in invisible) continue
                val next = positions[item.id] ?: continue
                if (next.container == DESKTOP && next.screen == item.cell.screen && next != item.cell) put(item.id, next)
            }
        }
        mergeTarget = null
    }

    fun enterFolder(id: Long) {
        val current = drag ?: return
        if (folderId != null || current.item.cell.container == id || dropTarget()?.cell?.container != id) return
        enteredFolderAt = current.pointer
        folderId = id
        haptic()
    }

    internal fun cancelDrag() {
        val last = drag ?: return
        val batch = selected
        val hiddenIds = if (last.source != null) emptySet()
            else if (last.item.id in batch) batch else setOf(last.item.id)
        val scale = if (overRemoveArea(last.center)) .81f else 1.08f
        val space = launcherState.workspace
        settlingDrop = SettlingDrop(
            drag = last,
            batch = batch,
            hiddenIds = hiddenIds,
            targetRect = last.bounds,
            startScale = scale,
            mergeInto = false,
            predictedDisplacement = emptyMap(),
            baselineWorkspace = space,
            expectsWorkspaceChange = false,
        )
        drag = null
    }

    private fun screenRectFor(item: Item, space: Workspace, rtl: Boolean): Rect {
        if (item.inDock) {
            val catalog = home.catalog.value
            val state = launcherState.copy(workspace = space)
            val dock = catalog.visibleChildren(state, HOTSEAT)
            val index = dock.indexOfFirst { it.id == item.id }
            if (index >= 0) {
                val side = geometry.dockIcon(dock.size)
                val cx = geometry.dockX(index, dock.size)
                val raw = Rect(cx - side / 2f, geometry.dockY - side / 2f, cx + side / 2f, geometry.dockY + side / 2f)
                return desktopRectInRoot(raw, geometry.size, 1f, 0f, rtl)
            }
        }
        val slot = geometry.desktopBounds(item, geometry.showLabel(item))
        val scale = if (desktop == null) editZoom.scale else 1f
        val shift = if (desktop == null) editZoom.shift else 0f
        return desktopRectInRoot(slot, geometry.size, scale, shift, rtl)
    }

    fun drop(page: Long = activePage) {
        com.miui.home.MotionScene.Drop.start().use { commitDrop(page) }
    }

    private fun commitDrop(page: Long) {
        val last = drag ?: return
        val wasOutside = outsideFolder
        if (wasOutside) folderId = null
        val batch = selected
        val target = dropTarget(page)
        val screen = thumbnailTarget
        val startScale = if (overRemoveArea(last.center)) .81f else 1.08f
        if (desktop == null && screen != null && last.source == null) {
            drag = null
            settlingDrop = null
            val ids = if (last.item.id in batch) batch else setOf(last.item.id)
            home.scope.launch {
                val next = home.change { state ->
                    if (state.locked) state else state.copy(workspace = state.workspace.moveToScreen(ids, screen))
                }
                if (screen in next.workspace.screens) home.openPage.value = screen
            }
            selected = emptySet()
            return
        }
        if (target == null) {
            if (desktop == null && folderId == null && overRemoveArea(last.center) && !last.item.isFolder && last.source == null) {
                drag = null
                settlingDrop = null
                remove(if (last.item.id in batch) batch else setOf(last.item.id))
            } else {
                cancelDrag()
            }
            return
        }
        val state = launcherState
        val currentSpace = state.workspace
        val invisible = home.catalog.value.invisibleIds(state)
        val rtl = activity.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val hiddenIds = if (last.source != null) emptySet()
            else if (last.item.id in batch) batch else setOf(last.item.id)
        val openFolderId = folderId
        val insideOpenFolder = openFolderId != null && target.cell.container == openFolderId
        val shortcut = last.source?.shortcut

        val predicted = when {
            state.locked -> currentSpace
            desktop != null && target.cell.container == HOTSEAT -> currentSpace
            shortcut != null -> currentSpace
            else -> target.place(currentSpace, last, batch, invisible)
        }
        val movedPositions = predicted.items.associate { it.id to it.cell }
        val predictedDisplacement = if (target.partner != null && !insideOpenFolder) emptyMap() else buildMap {
            for (item in currentSpace.items) {
                if (!item.onDesktop || item.id in hiddenIds || item.id in invisible) continue
                val next = movedPositions[item.id] ?: continue
                if (next.container == DESKTOP && next.screen == item.cell.screen && next != item.cell) put(item.id, next)
            }
        }
        val folderSlotIndex = if (insideOpenFolder) {
            folderZone?.takeIf { it.folder == openFolderId }?.index(last.center, last.item)
        } else null
        val mergeInto = !insideOpenFolder && target.partner != null && last.item.isShortcut
        val placedItem = when {
            last.source != null -> {
                val oldIds = currentSpace.items.mapTo(hashSetOf()) { it.id }
                predicted.items.lastOrNull { it.id !in oldIds && !it.isFolder }
            }
            else -> predicted.items.firstOrNull { it.id == last.item.id }
        }
        val partnerItem = target.partner?.let { id -> currentSpace.items.firstOrNull { it.id == id } }
        val targetRect = when {
            insideOpenFolder && folderSlotIndex != null ->
                folderZone?.takeIf { it.folder == openFolderId }?.slotBoundsInRoot(folderSlotIndex, geometry.icon)
                    ?: last.bounds
            !insideOpenFolder && target.partner != null ->
                currentBounds(target.partner) ?: partnerItem?.let { screenRectFor(it, currentSpace, rtl) } ?: last.bounds
            placedItem != null && (placedItem.onDesktop || placedItem.inDock) ->
                screenRectFor(placedItem, predicted, rtl)
            shortcut != null && target.cell.container == DESKTOP ->
                screenRectFor(last.item.copy(cell = target.cell), currentSpace, rtl)
            shortcut != null && target.cell.container == HOTSEAT -> {
                val previewSpace = currentSpace.place(last.item, target.cell, false, invisible)
                val oldIds = currentSpace.items.mapTo(hashSetOf()) { it.id }
                val previewItem = previewSpace.items.lastOrNull { it.inDock && it.id !in oldIds }
                previewItem?.let { screenRectFor(it, previewSpace, rtl) } ?: last.bounds
            }
            else -> last.bounds
        }
        val expectsChange = !state.locked && (shortcut != null || predicted != currentSpace)
        settlingDrop = SettlingDrop(
            drag = last,
            batch = batch,
            hiddenIds = hiddenIds,
            targetRect = targetRect,
            startScale = startScale,
            mergeInto = mergeInto,
            predictedDisplacement = predictedDisplacement,
            folderTarget = if (openFolderId != null && folderSlotIndex != null) openFolderId to folderSlotIndex else null,
            baselineWorkspace = currentSpace,
            expectsWorkspaceChange = expectsChange,
        )
        drag = null

        if (desktop != null) {
            if (target.cell.container == HOTSEAT) {
                if (!last.item.isFolder) home.layout { workspace ->
                    if (workspace.items.any { it.inDock && it.intent == last.item.intent && it.profile == last.item.profile }) workspace
                    else workspace.place(last.item, target.cell, false, invisible)
                }
            } else layout { target.place(it, last, batch, invisible) }
            return
        }
        val newPage = target.cell.screen.takeIf {
            target.cell.container == DESKTOP && it == currentSpace.nextScreen
        }
        if (shortcut != null) home.pinnedShortcuts.place(shortcut, target.cell, target.partner != null)
        else if (target.partner != null && last.item.isWidget) {
            home.edit { current ->
                if (current.locked) return@edit current
                val currentInvisible = home.catalog.value.invisibleIds(current)
                val layout = target.place(current.workspace, last, batch, currentInvisible)
                val member = layout.items.firstOrNull { it.id == last.item.id } ?: return@edit current
                current.copy(workspace = layout).selectStackWidget(member.cell.container, member.id)
            }
        } else home.layout { target.place(it, last, batch, invisible) }
        if (newPage != null) home.scope.launch {
            if (newPage in home.load().workspace.screens) home.openPage.value = newPage
        }
        selected = emptySet()
    }

    fun showSearch() {
        if (appDock == null) activity.search.open() else activity.search.openFromDock()
    }

    fun searchMenu() {
        home.transitions.finishIconReturns()
        haptic()
        panel = Panel.SEARCH_MENU
    }

    fun swipe(up: Boolean) {
        if (editing || inModal || folderId != null) return
        if (desktop != null) {
            if (!up) desktop.homePressed()
            return
        }
        val state = launcherState
        if (state.simple) {
            if (!up) activity.showNotifications()
            return
        }
        if (up && (state.drawer || state.laptop)) {
            workOnly = false
            panel = Panel.DRAWER
            return
        }
        when (state.get(if (up) Preference.UP else Preference.DOWN)) {
            "global_search", "pull_down_global_search" -> showSearch()
            "notification_bar" -> activity.showNotifications()
            "content_center" -> if (!activity.open(android.content.Intent("com.miui.newhome.MAIN_FEED")
                    .setPackage("com.miui.newhome"))) home.toast(R.string.not_available)
        }
    }

    fun hit(point: Offset): Item? {
        val folder = folderId
        if (folder != null) {
            val zone = folderZone?.takeIf { it.folder == folder } ?: return null
            if (!zone.bounds.contains(zone.localPoint(point))) return null
        }
        val state = launcherState
        val catalog = home.catalog.value
        val hidden = catalog.hidden(state)
        return state.workspace.items.lastOrNull { item ->
            val current = if (folder != null) item.cell.container == folder
                else (item.inDock && !editing) || item.onDesktop && item.cell.screen == activePage
            current && catalog.isItemVisible(state, item, hidden) &&
                (currentBounds(item.id)?.contains(point) == true ||
                    labels[item.id]?.takeIf { it.isAttached }?.boundsInRoot()?.contains(point) == true ||
                    item.isStack && item.onDesktop && !editing && geometry.cellBounds(item).contains(point))
        }
    }

    // Only directly launchable preview icons register their own coordinates.
    internal fun folderTapTarget(folder: Item, point: Offset): Item {
        if (!folder.expandedFolder || editing) return folder
        return launcherState.workspace.items.firstOrNull {
            it.cell.container == folder.id &&
                coordinates[it.id]?.takeIf(LayoutCoordinates::isAttached)?.boundsInRoot()?.contains(point) == true
        } ?: folder
    }
}

@Composable
fun Modifier.itemBounds(state: Interactions, item: Item, label: Boolean = false): Modifier {
    // Labels accept the same gestures, but window transitions and menus always use the icon.
    val target = if (label) state.labels else state.coordinates
    val latest = remember(state, item.id, label) { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(state, item.id, label) {
        onDispose {
            if (target[item.id] === latest[0]) target.remove(item.id)
        }
    }
    // Parent scrolling and scale change root bounds every frame. The coordinates
    // already track both transforms, so resolve them only for input and handoffs.
    return onPlaced {
        latest[0] = it
        target[item.id] = it
    }
}

/** A second pointer scrolls the workspace while the original pointer keeps the grab offset. */
private class DragPager(
    private val state: Interactions,
    private val pager: PagerState,
    private val firstPage: Int,
    private val direction: Float,
    private val scope: CoroutineScope,
) {
    private var pointer: PointerId? = null
    private var start = Offset.Zero
    private var lastX = 0f
    private val velocity = VelocityTracker()
    private var scrolling = false
    private var animation: Job? = null
    private var destination: Int? = null
    private var origin = pager.currentPage
    private val position get() = pager.currentPage + pager.currentPageOffsetFraction

    fun update(others: List<PointerInputChange>, slop: Float) {
        for (change in others) change.consume()
        val active = pointer
        if (active == null) {
            val next = others.firstOrNull { it.pressed } ?: return
            pointer = next.id
            start = next.position
            lastX = start.x
            velocity.resetTracking()
            velocity.addPosition(next.uptimeMillis, start)
            origin = destination ?: pager.currentPage
            state.pagingDrag = true
            return
        }
        val change = others.firstOrNull { it.id == active }
        if (change == null || !change.pressed) {
            settle()
            return
        }
        velocity.addPosition(change.uptimeMillis, change.position)
        val delta = change.position - start
        if (!scrolling) {
            if (abs(delta.x) <= slop || abs(delta.x) < abs(delta.y)) return
            scrolling = true
            animation?.cancel()
            destination = null
        }
        val width = pager.layoutInfo.pageSize.coerceAtLeast(1)
        val maxPage = pager.pageCount - 1
        val remaining = (lastX - change.position.x) * direction
        pager.dispatchRawDelta(remaining.coerceIn((firstPage - position) * width, (maxPage - position) * width))
        lastX = change.position.x
    }

    private fun settle() {
        pointer = null
        if (!scrolling) {
            state.pagingDrag = animation?.isActive == true
            return
        }
        scrolling = false
        val speed = -direction * velocity.calculateVelocity().x
        val to = dragPageTarget(origin, position, speed / state.geometry.density, firstPage, pager.pageCount - 1)
        scrollTo(to)
    }

    private fun scrollTo(to: Int) {
        animation?.cancel()
        destination = to
        animation = scope.launch {
            try {
                pager.animateScrollToPage(to, animationSpec = spring(.9f, 420f))
            } finally {
                if (animation === coroutineContext[Job] && pointer == null) {
                    state.pagingDrag = false
                    destination = null
                }
            }
        }
    }

    fun dropPage(): Long {
        if (pointer != null) settle()
        // The drop can precede the SideEffect that publishes the newly visible page.
        val page = destination ?: pager.currentPage
        val space = state.launcherState.workspace
        return space.screens.getOrNull(page - firstPage) ?: space.nextScreen
    }
}

internal fun dragPageTarget(origin: Int, position: Float, speedDp: Float, first: Int, last: Int): Int {
    val nearest = position.roundToInt()
    val target = when {
        speedDp > 480f -> maxOf(origin + 1, nearest)
        speedDp < -480f -> minOf(origin - 1, nearest)
        else -> nearest
    }
    return target.coerceIn(first, last)
}

// Observe the initial pass so a press can turn into a drag without giving the
// pager, embedded widget, and shortcut menu conflicting ownership of the stream.
/** CellScaleGetxController uses a signed cubic resistance on the span ratio. */
internal fun dampedPinchScale(zoom: Float): Float {
    val distance = abs(zoom - 1f).coerceAtMost(1f)
    val resisted = distance * (1f - distance + distance * distance / 3f)
    return 1f + kotlin.math.sign(zoom - 1f) * .9f * resisted
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun Modifier.homeGestures(
    state: Interactions, pager: PagerState, firstPage: Int, direction: Float, scope: CoroutineScope,
): Modifier = pointerInput(state, pager, firstPage, direction) {
    val slop = viewConfiguration.touchSlop
    val assistantSlop = minOf(slop, 5.dp.roundToPx().toFloat())
    var lastTap = 0L
    var lastPoint = Offset.Zero
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val start = down.position
        if (state.drawerEditing) return@awaitEachGesture
        val inDrawer = state.showingDrawer || state.panel == Panel.SEARCH
        if (inDrawer && state.launcherState.laptop) return@awaitEachGesture
        if (inDrawer && state.drawerIndex.contains(start)) return@awaitEachGesture
        val source = if (inDrawer || state.menu != null) state.externalIcons.lastOrNull { it.bounds.contains(start) } else null
        val shortcut = source?.shortcut != null
        if (state.folderZone?.finishRename != null || state.menu != null && !shortcut) return@awaitEachGesture
        if (state.inModal && !inDrawer && !shortcut || state.activePage < 0 || state.drawerMenu != null) return@awaitEachGesture
        val corner = if (inDrawer || shortcut) null else state.cornerAt(start)
        if (corner != null) {
            resizeItem(state, corner, down, direction)
            return@awaitEachGesture
        }
        val item = if (inDrawer || shortcut) null else state.hit(start)
        val closingFolder = item?.takeIf {
            it.isFolder && state.folderId == null && state.folderZone != null && !pager.isScrollInProgress
        }
        if (state.launcherState.simple && item?.isClock() == true) return@awaitEachGesture
        val metrics = state.geometry
        val searchBar = !inDrawer && !state.canGoBack && metrics.fullSearch && metrics.searchBounds.contains(start) &&
            (metrics.search == "1" || state.home.quickSearchWidgets.binding.value?.info?.provider?.packageName ==
                com.miui.home.widget.GOOGLE_SEARCH)
        val assistant = state.activity.assistant
        val canOpenAssistant = firstPage == 0 && state.activity.primary && assistant.ready &&
            state.launcherState.enabled(Preference.ASSISTANT) && !state.canGoBack && !state.showingDrawer &&
            !state.home.overview.value && !pager.canScrollBackward && !pager.isScrollInProgress &&
            start.y < metrics.size.height - metrics.navigation
        var assistantDrag = false
        if (state.editing && (start.y > metrics.size.height * .84f || start.y < metrics.status + 68.dp.toPx())) {
            return@awaitEachGesture
        }
        var zoom = 1f
        var horizontal = false
        var vertical = false
        var moved = false
        var multi = false
        var released = false
        var point = start
        val configured = viewConfiguration.longPressTimeoutMillis
        val timeout = when {
            shortcut || searchBar -> configured
            item == null && source == null -> maxOf(600L, configured)
            else -> maxOf(300L, configured)
        }
        val deadline = down.uptimeMillis + timeout
        // The folder owns the long press even when a preview icon receives the tap.
        val press = item?.takeUnless { closingFolder != null }
        val finished = try {
            state.pressedId = press?.id
            if (press?.expandedFolder == true) {
                state.pressedPreviewId = state.folderTapTarget(press, start).id.takeUnless { it == press.id }
            }
            withTimeoutOrNull((deadline - SystemClock.uptimeMillis()).coerceAtLeast(1L)) {
                while (!released && !moved) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    point = change.position
                    released = !change.pressed
                    if (event.changes.count { it.pressed } > 1) {
                        multi = true
                        zoom *= event.calculateZoom()
                        event.changes.forEach { it.consume() }
                        moved = true
                    } else {
                        val delta = point - start
                        if (canOpenAssistant && !multi && !released && delta.x * direction > assistantSlop &&
                            abs(delta.x) > abs(delta.y)) {
                            assistantDrag = assistant.startScroll()
                            if (assistantDrag) change.consume()
                        }
                        if (assistantDrag || delta.getDistance() > slop) {
                            moved = true
                            vertical = abs(delta.y) > abs(delta.x) && state.folderId == null
                            horizontal = !vertical
                        }
                    }
                }
                true
            }
        } finally {
            state.pressedId = null
            state.pressedPreviewId = null
        }
        if (assistantDrag) {
            val initial = if (assistant.overlap) .5f else 0f
            try {
                while (!released) {
                    val distance = (point.x - start.x) * direction - assistantSlop
                    assistant.scroll(initial + distance / metrics.size.width)
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    point = change.position
                    released = !change.pressed
                }
            } finally {
                // Release at pointer-up, before a pager fling can erase the pane's velocity.
                assistant.endScroll()
            }
            return@awaitEachGesture
        }
        if (multi) {
            if (inDrawer || shortcut || state.folderId != null || state.desktop != null || state.launcherState.simple ||
                state.activity.isInMultiWindowMode || state.home.overview.value || assistant.active) return@awaitEachGesture
            val editing = state.editing
            var maximum = 1f
            var inward = false
            var readyToEdit = false
            state.home.transitions.finishIconReturns()
            try {
                while (currentEvent.changes.count { it.pressed } > 1) {
                    if (currentEvent.changes.count { it.pressed } != 2) return@awaitEachGesture
                    maximum = maxOf(maximum, zoom)
                    val ratio = if (!editing && maximum - zoom > .01f) zoom / maximum else zoom
                    val scale = dampedPinchScale(ratio)
                    if (scale < 1f) inward = true
                    if (scale > 1.1f) {
                        if (editing) state.homePressed()
                        else if (!inward) state.activity.showHiddenApps()
                        return@awaitEachGesture
                    }
                    val next = !editing && scale <= metrics.editScale
                    if (next && !readyToEdit && !state.launcherState.locked) {
                        state.home.haptics.play(HomeHaptics.Effect.EDIT)
                    }
                    readyToEdit = next
                    // The threshold uses the full damped span. Only the rendered
                    // grid halves the displacement, in updateEditScale.
                    if (!editing) state.editZoom.follow(scale.coerceAtMost(1f), metrics)
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.motionEvent?.actionMasked == MotionEvent.ACTION_CANCEL) return@awaitEachGesture
                    zoom *= event.calculateZoom()
                    event.changes.forEach { it.consume() }
                }
                if (readyToEdit) state.edit()
            } finally {
                state.editZoom.release()
            }
            return@awaitEachGesture
        }
        if (!moved && released && !inDrawer && !shortcut &&
            currentEvent.motionEvent?.actionMasked == MotionEvent.ACTION_UP) {
            val last = currentEvent.changes.firstOrNull { it.id == down.id }
            // FolderCling.handleTapBlank ignores the unused padding of a
            // populated cell. Empty slots still dismiss the folder.
            val zone = state.folderZone
            if (item == null && zone != null && state.folderId == zone.folder && zone.populated(point)) {
                last?.consume()
                return@awaitEachGesture
            }
            if (last != null && last.uptimeMillis >= deadline) {
                last.consume()
                if (searchBar) state.searchMenu() else state.longPress(item)
                return@awaitEachGesture
            }
            if (last != null && closingFolder != null && state.folderId == null && !pager.isScrollInProgress &&
                state.hit(point)?.id == closingFolder.id) {
                last.consume()
                state.open(state.folderTapTarget(closingFolder, point))
                return@awaitEachGesture
            }
        }
        if (finished == null && !released) {
            if (searchBar) {
                state.searchMenu()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
                return@awaitEachGesture
            }
            if (shortcut) state.haptic()
            else if (inDrawer) {
                if (source == null) return@awaitEachGesture
                state.showDrawerMenu(source)
                state.haptic()
            } else state.longPress(item)
            state.holdingMenu = state.menu != null
            val pageDrag = DragPager(state, pager, firstPage, direction, scope)
            val originalPage = state.activePage
            var displaced = false
            if (item != null && (state.editing || state.launcherState.simple)) state.beginDrag(item, start, point)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.motionEvent?.actionMasked == MotionEvent.ACTION_CANCEL) break
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    point = change.position
                    change.consume()
                    val others = event.changes.filterNot { it.id == down.id }
                    displaced = displaced || (point - start).getDistance() > slop * 1.4f
                    if (state.drag == null && (displaced || others.any { it.pressed })) {
                        if (source != null) state.beginExternalDrag(source, start, point)
                        else if (item != null) state.beginDrag(item, start, point)
                    }
                    if (state.drag != null && state.folderId == null) pageDrag.update(others, slop)
                    state.dragTo(point)
                    if (!change.pressed) {
                        released = true
                        val page = pageDrag.dropPage()
                        if (displaced || page != originalPage) state.drop(page)
                        else if (state.drag != null) state.cancelDrag()
                        break
                    }
                }
            } finally {
                if (!released && state.menu == item) state.menu = null
                state.holdingMenu = false
                if (state.drag != null) state.cancelDrag()
                state.pagingDrag = false
                state.displacement = emptyMap()
                state.mergeTarget = null
            }
        } else if (inDrawer || shortcut) {
            if (state.panel == Panel.SEARCH || !vertical || state.drawerScrolled() ||
                point.y <= start.y && state.drawerProgress >= 1f) return@awaitEachGesture
            val swipe = DrawerSwipe(start.y, down.uptimeMillis, state.drawerProgress, metrics)
            currentEvent.changes.firstOrNull { it.id == down.id }?.let { swipe.update(state, it) }
            try {
                while (!released) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    point = change.position
                    released = !change.pressed
                    change.consume()
                    swipe.update(state, change)
                }
            } finally {
                swipe.settle(state, released)
            }
        } else if (moved && !state.editing && state.folderId == null && !item.isHostedWidget()) {
            if (vertical || horizontal && start.x < 48.dp.toPx()) {
                val canPullShade = vertical && state.activity.display?.displayId == android.view.Display.DEFAULT_DISPLAY &&
                    (state.launcherState.simple || state.launcherState.get(Preference.DOWN) == "notification_bar") &&
                    start.y < metrics.size.height - metrics.navigation
                val canOpenDrawer = vertical && state.desktop == null &&
                    (state.launcherState.drawer || state.launcherState.laptop) && point.y < start.y
                val swipe = if (canOpenDrawer) DrawerSwipe(start.y, down.uptimeMillis, state.drawerProgress, metrics) else null
                if (swipe != null) {
                    currentEvent.changes.firstOrNull { it.id == down.id }?.let { swipe.update(state, it) }
                }
                var forwarded = false
                try {
                    while (!released) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.motionEvent?.actionMasked == MotionEvent.ACTION_CANCEL) return@awaitEachGesture
                        val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        point = change.position
                        released = !change.pressed
                        if (!vertical) continue
                        change.consume()
                        if (swipe != null) {
                            swipe.update(state, change)
                            continue
                        }
                        if (!forwarded && canPullShade && !released && event.changes.size == 1 &&
                            point.y - start.y > maxOf(slop * 2f, abs(point.x - start.x))) {
                            forwarded = state.activity.beginShadePull()
                        }
                    }
                } finally {
                    swipe?.settle(state, released)
                }
                val delta = point - start
                if (!canOpenDrawer && !forwarded && vertical && abs(delta.y) > 48.dp.toPx()) state.swipe(delta.y < 0)
            }
        } else if (!moved && released && item == null && state.folderId == null && !state.editing) {
            if (down.uptimeMillis - lastTap < viewConfiguration.doubleTapTimeoutMillis &&
                (start - lastPoint).getDistance() < 36.dp.toPx() && state.launcherState.enabled(Preference.DOUBLE_TAP)
            ) {
                state.activity.lockScreen()
                lastTap = 0L
            } else {
                lastTap = down.uptimeMillis
                lastPoint = start
            }
        }
    }
}

private class DrawerSwipe(
    private val startY: Float, time: Long, private val initial: Float, metrics: Geometry,
) {
    private val distance = metrics.size.height.coerceAtLeast(1).toFloat()
    private val slop = 5f * metrics.unit
    private val minimumFling = 300f * metrics.unit / distance
    private val tracker = VelocityTracker().apply { addPosition(time, Offset(0f, startY)) }
    private var releasedAt: Long? = null
    private var lastY = startY
    private var lastMoveTime = time
    private var speed = 0f

    private fun sample(time: Long, position: Offset) {
        if (lastY == position.y) return
        lastY = position.y
        lastMoveTime = time
        tracker.addPosition(time, position)
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    fun update(ui: Interactions, change: PointerInputChange) {
        if (change.pressed) {
            for (point in change.historical) sample(point.uptimeMillis, point.position)
            sample(change.uptimeMillis, change.position)
            val delta = startY - change.position.y
            val offset = delta - delta.coerceIn(-slop, slop)
            ui.trackDrawer(initial + offset / distance)
        } else {
            releasedAt = change.uptimeMillis * 1_000_000L
            speed = if (change.uptimeMillis - lastMoveTime >= 60L) 0f
                else (-tracker.calculateVelocity().y / distance).coerceIn(-5f, 5f)
        }
    }

    fun settle(ui: Interactions, released: Boolean) {
        val open = when {
            !released -> initial > .5f
            abs(speed) > minimumFling -> speed > 0f
            else -> ui.drawerProgress >= .5f
        }

        ui.settleDrawer(open, if (released) speed else 0f, releasedAt)
    }
}


private fun Item?.isHostedWidget() = this?.type == ItemType.WIDGET || this?.type == ItemType.SERVICE_DELIVERY ||
    this?.isStack == true
