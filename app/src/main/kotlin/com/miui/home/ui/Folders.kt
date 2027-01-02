package com.miui.home.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.capsule.ContinuousCapsule
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.launcher.badgeKey
import com.miui.home.model.*
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.symbol.toImageVector

internal class FolderLayout(
    metrics: Geometry, unit: Float, centerY: Float, items: Int, keyboard: Int,
) {
    private val height = metrics.size.height.toFloat()
    private val landscape = metrics.size.width > metrics.size.height
    private val tablet = metrics.tablet
    val columns = when {
        tablet -> 4
        landscape -> 6
        else -> 3
    }
    private val largeText = metrics.simple && !landscape
    val gridWidth = when {
        tablet -> minOf(columns * metrics.tabletFolderCell, metrics.size.width - 8f * unit)
        largeText -> metrics.size.width - 26f * unit
        else -> minOf(metrics.size.width * .765f, (if (landscape) 620f else 360f) * metrics.density)
    }.coerceAtLeast(1f)
    val stride = when {
        tablet -> metrics.tabletFolderCell
        largeText -> gridWidth / columns + 8f * unit
        else -> maxOf(metrics.cellWidth + 12f * unit, metrics.icon + metrics.caption)
    }
    val iconInset = if (tablet) (stride - metrics.icon) / 2f else 0f
    val titleHeight = when {
        tablet -> 90f
        landscape -> 50f
        else -> 64f
    } * unit
    val titleToGrid = when {
        tablet -> 45f
        landscape -> 38f
        largeText -> 67f
        else -> 59f
    } * unit
    val rows: Int
    val gridTop: Float
    val gridHeight: Float

    init {
        val totalRows = ((items + columns - 1) / columns).coerceAtLeast(1)
        val fraction = (centerY / height.coerceAtLeast(1f)).coerceIn(0f, 1f)
        if (tablet) {
            // FolderClingGetxController distributes unused height using the
            // source cell center. The extra 40 dp constrains placement only.
            val top = (if (landscape) 101f else 112f) * unit
            val bottom = metrics.status + metrics.navigation + (if (landscape) 114f else 181f) * unit
            val available = height - top - titleHeight - bottom
            val content = stride * totalRows
            val free = (available - content - 40f * unit).coerceAtLeast(0f)
            val preferred = top + free * fraction
            val header = minOf(preferred, height - keyboard - titleHeight).coerceAtLeast(top)
            gridTop = header + titleHeight + unit
            val viewport = minOf(height - gridTop - keyboard, available.coerceAtLeast(stride))
            gridHeight = minOf(content, viewport.coerceAtLeast(1f))
            rows = kotlin.math.ceil(gridHeight / stride).toInt().coerceIn(1, totalRows)
        } else {
            rows = totalRows.coerceAtMost(if (largeText) 4 else 5)
            val top = maxOf(metrics.status.toFloat(), height * .08f)
            val header = titleToGrid + (if (landscape) 34f else 53.33f) * unit
            val padding = when {
                landscape -> 88f
                largeText -> 204f
                else -> 200f
            } * unit
            val insets = metrics.navigation + if (largeText) metrics.status else 0
            val available = height - maxOf((96f * unit).roundToInt(), insets)
            val content = stride * rows
            val remaining = (height - top - content - padding).coerceAtLeast(0f)
            val bottom = minOf(available - content - padding, height - keyboard - header - metrics.caption)
            gridTop = minOf(top + remaining * fraction, bottom).coerceAtLeast(top) + header
            gridHeight = minOf(content, (height - gridTop - maxOf(metrics.navigation, keyboard)).coerceAtLeast(1f))
        }
    }
}

internal fun folderCellBounds(
    grid: Rect, index: Int, columns: Int, rowHeight: Float, side: Float, scroll: Float, rtl: Boolean,
    iconInset: Float = 0f,
): Rect {
    val column = index % columns
    val stride = grid.width / columns
    val inset = (stride * column).roundToInt() + ((stride.roundToInt() - side) * .5f).roundToInt()
    val x = if (rtl) grid.right - inset - side else grid.left + inset
    val y = grid.top + ((index / columns) * rowHeight).roundToInt() + iconInset.roundToInt() - scroll.toInt()
    return Rect(x, y, x + side, y + side)
}

class FolderDropZone(
    val folder: Long,
    val columns: Int,
    val rowHeight: Float,
    private val children: List<Item>,
    private val rtl: Boolean,
    private val iconInset: Float,
) {
    var finishRename by mutableStateOf<(() -> Unit)?>(null)
    var surface: LayoutCoordinates? = null

    fun localPoint(point: Offset): Offset {
        val local = surface?.takeIf { it.isAttached } ?: return point
        return local.localPositionOf(local.findRootCoordinates(), point)
    }

    var bounds by mutableStateOf(Rect.Zero)
        private set

    fun placeGrid(grid: LayoutCoordinates) {
        val root = surface?.takeIf { it.isAttached } ?: return
        bounds = root.localBoundingBoxOf(grid, clipBounds = false)
    }

    fun iconBounds(id: Long, icon: Float): Rect? {
        val index = children.indexOfFirst { it.id == id }
        if (index < 0 || bounds.isEmpty) return null
        val slot = folderCellBounds(bounds, index, columns, rowHeight, icon, offset, rtl, iconInset)
        return slot.takeIf { bounds.contains(it.center) }
    }

    fun slotBoundsInRoot(index: Int, icon: Float): Rect? {
        if (index < 0 || bounds.isEmpty) return null
        val slot = folderCellBounds(bounds, index, columns, rowHeight, icon, offset, rtl, iconInset)
        val local = surface?.takeIf { it.isAttached } ?: return slot
        return Rect(local.localToRoot(slot.topLeft), local.localToRoot(slot.bottomRight))
    }
    var offset by mutableFloatStateOf(0f)
        private set
    private val maxScroll get() = (((children.size + columns - 1) / columns) * rowHeight - bounds.height).coerceAtLeast(0f)
    val scroll = ScrollableState { delta ->
        val previous = offset
        offset = (offset + delta).coerceIn(0f, maxScroll)
        offset - previous
    }

    private fun cellIndex(local: Offset): Int {
        val distance = if (rtl) bounds.right - local.x else local.x - bounds.left
        val x = (distance * columns / bounds.width).toInt().coerceIn(0, columns - 1)
        val y = ((local.y - bounds.top + offset) / rowHeight).toInt()
        return y * columns + x
    }

    fun populated(point: Offset): Boolean {
        val local = localPoint(point)
        return bounds.contains(local) && cellIndex(local) in children.indices
    }

    fun index(point: Offset, item: Item): Int {
        if (bounds.isEmpty) return children.size
        val limit = if (item.cell.container == folder) children.lastIndex else children.size
        return cellIndex(localPoint(point)).coerceIn(0, limit.coerceAtLeast(0))
    }

    fun rank(point: Offset, item: Item) =
        children.getOrNull(index(point, item))?.cell?.x ?: Int.MAX_VALUE

    fun scrollAt(point: Offset?): Int {
        if (point == null || bounds.isEmpty) return 0
        val y = localPoint(point).y
        return when {
            y < bounds.top + rowHeight * .35f && offset > 0f -> -1
            y > bounds.bottom - rowHeight * .35f && offset < maxScroll -> 1
            else -> 0
        }
    }
}

@Composable
internal fun FolderShade(motion: FolderMotion) {
    val shade = if (LocalHomeInk.current == Color.Black) Color(0xFF353535) else Color.Black
    Spacer(Modifier.fillMaxSize().drawBehind { drawRect(shade.copy(alpha = .085f * motion.backdrop)) })
}

@Composable
internal fun FolderSurface(ui: Interactions, folder: Item, state: HomeState, catalog: Catalog, metrics: Geometry,
    motion: FolderMotion) {
    val children = rememberVisibleChildren(state, catalog, folder.id)
    val source = remember(folder.id, metrics.size) {
        val slot = if (ui.editing) null else ui.workspaceBounds(folder)
        (slot ?: ui.currentBounds(folder.id))?.takeIf { !it.isEmpty && it.center.x in 0f..metrics.size.width.toFloat() }
    }
    val workspace = ui.home.transitions.motion
    val originScroll = remember(folder.id, source) { workspace.scrollPixels }
    fun sourceShift() = if (folder.inDock) 0f else originScroll - workspace.scrollPixels
    val slots = remember(source, folder.type, children.size, metrics.unit, metrics.tablet, metrics.icon) {
        source?.let { FolderSlots(folder.type, it.width, it.height, children.size, metrics.unit, metrics.tablet, metrics.icon) }
    }
    val centerY = if (folder.inDock) metrics.dockY
        else metrics.top + (folder.cell.y + folder.spanY / 2f) * metrics.rowHeight
    val unit = metrics.unit
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
    val layout = remember(metrics, unit, centerY, children.size, keyboard) {
        FolderLayout(metrics, unit, centerY, children.size, keyboard)
    }
    val columns = layout.columns
    val side = (metrics.icon / metrics.density).dp
    val title = itemTitle(folder)
    val rowHeight = (layout.stride / metrics.density).dp
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val zone = remember(folder.id, columns, layout.stride, layout.iconInset, children, rtl) {
        FolderDropZone(folder.id, columns, layout.stride, children, rtl, layout.iconInset)
    }
    DisposableEffect(ui, zone) {
        ui.folderZone = zone
        onDispose { if (ui.folderZone === zone) ui.folderZone = null }
    }
    LaunchedEffect(zone) {
        if (!ui.activity.primary) return@LaunchedEffect
        snapshotFlow { zone.scroll.isScrollInProgress }.collect { scrolling ->
            if (scrolling && ui.folderId == folder.id) ui.home.transitions.finishIconReturns()
        }
    }
    val scroll by remember(ui, zone) { derivedStateOf { zone.scrollAt(ui.drag?.center) } }
    LaunchedEffect(scroll, zone, ui.folderId) {
        if (scroll == 0 || folder.id != ui.folderId) return@LaunchedEffect
        while (zone.scroll.scrollBy(scroll * zone.rowHeight * .06f) != 0f) delay(16L)
    }
    val settlingSlot = ui.settlingDrop?.takeIf {
        it.folderTarget?.first == folder.id && state.workspace === it.baselineWorkspace
    }
    val position by remember(ui, zone, settlingSlot) {
        derivedStateOf {
            ui.drag?.let { zone.index(it.center, it.item) } ?: settlingSlot?.folderTarget?.second
        }
    }
    val moving = ui.activeDragId
    LaunchedEffect(ui.draggingId, ui.outsideFolder, ui.folderId) {
        val dragging = ui.draggingId ?: return@LaunchedEffect
        if (ui.folderId != folder.id || !ui.outsideFolder) return@LaunchedEffect
        // FolderCling gives a drag entering an auto-opened folder a longer grace period.
        delay(if (ui.drag?.item?.cell?.container == folder.id) 500L else 2000L)
        if (ui.draggingId == dragging && ui.folderId == folder.id && ui.outsideFolder) ui.folderId = null
    }
    val preview = remember(children, position, moving, ui.folderId, settlingSlot) {
        val index = position
        val incoming = ui.drag?.item ?: settlingSlot?.drag?.item
        if (index == null || incoming == null || !incoming.isShortcut || folder.id != ui.folderId) children
        else children.filterNot { it.id == incoming.id }.toMutableList().apply { add(index.coerceAtMost(this.size), incoming) }
    }
    val badges by ui.home.badges.collectAsStateWithLifecycle()
    val downloads by ui.home.downloads.collectAsStateWithLifecycle()
    val rows = layout.rows
    val gridHeight = (layout.gridHeight / metrics.density).dp
    val folders = remember(state.workspace) {
        state.workspace.items.filter { it.isFolder }.sortedWith(
            compareBy<Item> { if (it.inDock) Int.MAX_VALUE else state.workspace.screens.indexOf(it.cell.screen) }
                .thenBy { it.cell.y }.thenBy { it.cell.x }
        )
    }
    val contentWidth = (layout.gridWidth / metrics.density).dp
    val ordered = folderPreview(folder, children, catalog)
    val scrolling = preview.size > columns * rows || rowHeight * rows > gridHeight
    val gridAlpha by animateFloatAsState(if (zone.finishRename == null) 1f else .30f, label = "Renaming")
    val stationary by remember(zone) { derivedStateOf { zone.offset == 0f } }
    val closing = folder.id != ui.folderId
    val folding = closing || !motion.expanded
    // A scrolled grid folds the visible rows into the preview, cross-fading
    // their artwork with the actual preview icons at the same positions.
    val topRow = remember(zone, closing) {
        if (closing) (zone.offset / zone.rowHeight).roundToInt() else 0
    }
    val traveling = source != null && slots != null && moving == null && (stationary || folding) && children.isNotEmpty()
    val labelMode = state.get(Preference.NO_WORD)
    val cell: @Composable (Int, Item, Modifier) -> Unit = { index, item, placement ->
        val entry = remember(catalog, item) { catalog.resolve(item) }
        val visibleIndex = index - topRow * columns
        val row = visibleIndex / columns
        val column = index % columns
        val slot = slots?.previewIndex(visibleIndex, columns)
        val miniature = slot != null && slot == slots.lastSlot && slots.grouped
        val previewIcon = slot?.let(ordered::getOrNull)
        val swap = miniature || previewIcon != null && previewIcon.id != item.id
        // The grid and the preview can have different orders. Share the physical
        // slot and cross-fade its two artworks instead of crossing their paths.
        val origin = remember(source, slots, slot, rtl) {
            if (source == null || slots == null || slots.lastSlot < 0) null else {
                val indexInPreview = slot ?: slots.lastSlot
                val first = slots.icon(indexInPreview)
                val last = if (indexInPreview == slots.lastSlot && slots.grouped) slots.icon(slots.visible - 1) else first
                val dx = if (rtl) source.right - last.right else source.left + first.left
                val width = if (indexInPreview == slots.lastSlot && slots.grouped) slots.groupSize else first.width
                Rect(dx, source.top + first.top, dx + width, source.top + first.top + width)
            }
        }
        val badge = if (state.enabled(Preference.BADGES) && entry != null)
            badges[badgeKey(entry.packageName, item.profile)] ?: 0 else 0
        Column(placement.height(rowHeight).graphicsLayer {
            val cell = zone.bounds
            if (item.id == moving || ui.menuAnchor?.id == item.id || cell.isEmpty || visibleIndex < 0) {
                alpha = 0f
                return@graphicsLayer
            }
            if (traveling && origin != null) {
                val progress = motion.position(row, column)
                val target = folderCellBounds(cell, index, columns, zone.rowHeight, metrics.icon, zone.offset, rtl,
                    layout.iconInset).center
                val remaining = 1f - progress
                translationX = (origin.center.x + sourceShift() - target.x) * remaining
                translationY = (origin.center.y - target.y) * remaining
                transformOrigin = TransformOrigin(.5f, (layout.iconInset + metrics.icon * .5f) / size.height.coerceAtLeast(1f))
                val startSize = if (slot == null) slots.icon(slots.lastSlot).width else origin.width
                scaleX = progress + startSize / metrics.icon * remaining
                scaleY = scaleX
                alpha = if (slot == null) motion.extraAlpha(visibleIndex, column) else 1f
            } else {
                alpha = if (moving != null) 1f else motion.labelAlpha
            }
        }, horizontalAlignment = Alignment.CenterHorizontally) {
            if (layout.iconInset > 0f) Spacer(Modifier.height((layout.iconInset / metrics.density).dp))
            val bounds = if (!closing && item.cell.container == folder.id) Modifier.itemBounds(ui, item) else Modifier
            val action = if (closing) Modifier else Modifier.shortcutPress(ui, item).semantics {
                onLongClick { ui.longPress(item); true }
            }
            Box(Modifier.size(side)) {
                if (traveling && swap && previewIcon != null) {
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - motion.artworkMix }) {
                        if (miniature) {
                            val group = requireNotNull(slots)
                            val start = group.icon(group.lastSlot).topLeft
                            for (i in group.lastSlot until group.visible) {
                                val mini = group.icon(i)
                                val offset = (mini.topLeft - start) / group.groupSize
                                val app = ordered[i]
                                AppIcon(catalog.resolve(app), side * (mini.width / group.groupSize),
                                    Modifier.offset(side * offset.x, side * offset.y), app)
                            }
                        } else AppIcon(catalog.resolve(previewIcon), side, item = previewIcon)
                    }
                }
                val fadeBadge = traveling && (slot == null || swap || slots.small)
                AppIcon(entry, side, bounds.graphicsLayer {
                    alpha = when {
                        ui.home.transitions.motion.coversIcon(entry?.packageName, item.id) -> 0f
                        traveling && swap -> motion.artworkMix
                        else -> 1f
                    }
                }.then(action), item, badge, downloads[entry?.packageName]?.percent,
                    badgeAlpha = if (fadeBadge) ({ motion.artworkMix }) else null)
                if (ui.editing && !closing) {
                    EditHandle(ui, item, Rect(0f, 0f, metrics.icon, metrics.icon), metrics)
                }
            }
            if (state.simple || labelMode != "all") {
                val caption = if (closing || item.cell.container != folder.id) Modifier else {
                    Modifier.itemBounds(ui, item, label = true).clickable(interactionSource = null, indication = null) {
                        ui.open(item)
                    }.semantics { onLongClick { ui.longPress(item); true } }
                }
                IconLabel(itemTitle(item, entry), metrics.text, caption.widthIn(max = contentWidth / columns - 12.dp)
                    .graphicsLayer { alpha = motion.labelAlpha }.padding(top = 3.dp), newInstall = item.isNewInstall)
            }
        }
    }
    // Let the next tap reach the desktop as soon as closing begins.
    val input = if (closing) Modifier else Modifier
        .clickable(interactionSource = null, indication = null) {
            val finish = zone.finishRename
            if (finish != null) finish() else ui.folderId = null
        }
        .pointerInput(folders, folder.id) {
            var drag = 0f
            detectHorizontalDragGestures(onDragStart = { drag = 0f }, onDragEnd = {
                if (ui.drag == null && kotlin.math.abs(drag) > 48.dp.toPx()) {
                    val next = folders.indexOf(folder) + if (drag < 0) 1 else -1
                    folders.getOrNull(next)?.let { ui.folderId = it.id }
                }
            }) { _, amount -> drag += amount }
        }
    Box(Modifier.fillMaxSize().onPlaced { zone.surface = it }.then(input), contentAlignment = Alignment.Center) {
        if (source != null && slots != null && moving == null) {
            val plate = Modifier.align(Alignment.TopStart).at(source, metrics).graphicsLayer {
                val fraction = motion.plate
                val zoneBounds = zone.bounds
                alpha = motion.plateAlpha
                if (!zoneBounds.isEmpty) {
                    val targetWidth = zoneBounds.width + 26.dp.toPx()
                    val targetHeight = zoneBounds.height + 64.dp.toPx()
                    scaleX = 1f + (targetWidth / source.width - 1f) * fraction
                    scaleY = 1f + (targetHeight / source.height - 1f) * fraction
                    translationX = (zoneBounds.center.x - source.center.x) * fraction + sourceShift() * (1f - fraction)
                    translationY = (zoneBounds.center.y - 22.dp.toPx() - source.center.y) * fraction
                }
            }
            val radius = workspaceRadius(folder, (source.width / metrics.density).dp, (source.height / metrics.density).dp)
            WorkspaceGlass(plate, radius, compactFolder = slots.small) {}
        }
        val header = layout.titleToGrid + layout.titleHeight / 2f
        val inset = when {
            state.simple -> (18f * unit / metrics.density).dp
            metrics.tablet -> ((contentWidth / columns - side) / 2 - (6f * unit / metrics.density).dp).coerceAtLeast(0.dp)
            else -> (contentWidth / columns - side) / 2
        }
        if (moving != null && !closing) {
            Box(Modifier.align(Alignment.TopCenter)
                .offset { IntOffset(0, (layout.gridTop - header).roundToInt()) }
                .width(contentWidth + 8.dp).height(gridHeight + (header / metrics.density).dp)
                .border(1.dp, Color.White.copy(alpha = .32f), RoundedRectangle(18.dp)))
        }
        val editable = ui.editing
        val margin = if (editable) minOf(4.dp, inset) else 0.dp
        Column(Modifier.align(Alignment.TopCenter).width(contentWidth)
            .offset { IntOffset(0, (layout.gridTop - header).roundToInt()) }) {
            FolderHeader(ui, zone, title, editable, closing, inset - margin,
                Modifier.fillMaxWidth().padding(horizontal = margin)
                    .height((layout.titleHeight / metrics.density).dp).graphicsLayer {
                        val amount = motion.titlePosition
                        val target = zone.bounds
                        val remaining = 1f - amount
                        alpha = motion.titleAlpha
                        if (source != null && !target.isEmpty) {
                            translationX = (source.left + sourceShift() - target.left) * remaining
                            translationY = (source.top - target.top + layout.titleToGrid) * remaining
                        }
                        scaleX = 1f - .47f * remaining
                        scaleY = scaleX
                        transformOrigin = TransformOrigin(0f, 1f)
                    })
            // MessageDecorationBox extends above the icon. Reserve that part
            // of the viewport while keeping the grid origin and scroll limits.
            val topInset = when {
                metrics.tablet -> 0.dp
                ui.editing -> 8.dp
                else -> (6f * unit / metrics.density).dp
            }
            Spacer(Modifier.height((((header - layout.titleHeight) / metrics.density).dp - topInset).coerceAtLeast(0.dp)))
            val gridBounds = Modifier.fillMaxWidth().onGloballyPositioned(zone::placeGrid)
            // Keep the same cells through the handoff. A second grid would
            // remount all the icons on the first frame of the closing spring.
            val firstRow by remember(zone) {
                derivedStateOf { ((zone.offset / zone.rowHeight).toInt() - 1).coerceAtLeast(0) }
            }
            val stride = contentWidth / columns
            val scrollInput = if (closing) Modifier else Modifier.scrollable(
                zone.scroll, Orientation.Vertical, enabled = scrolling && moving == null, reverseDirection = true,
            )
            Box(Modifier.graphicsLayer {
                // Keep the grid clipped as soon as a scroll takes over the opening flight.
                clip = !folding || !closing && zone.offset > 0f || !traveling
                alpha = gridAlpha
            }.padding(top = topInset).then(gridBounds).height(gridHeight).then(scrollInput)) {
                // The grid is unclipped during the flight. Transparent rows
                // outside its viewport still receive clicks if composed here.
                val inFlight = folding && traveling && (closing || stationary)
                val first = (if (inFlight) topRow else firstRow) * columns
                val visibleRows = if (inFlight) rows else rows + 2
                val last = minOf(preview.size, first + visibleRows * columns)
                for (index in first until last) {
                    val item = preview[index]
                    key(item.id) {
                        val placement = Modifier.offset {
                            IntOffset(
                                (stride * (index % columns)).roundToPx(),
                                (rowHeight * (index / columns)).roundToPx() - zone.offset.toInt(),
                            )
                        }.width(stride)
                        cell(index, item, placement)
                    }
                }
            }
        }
        if (!closing && zone.finishRename != null) {
            Box(Modifier.width(contentWidth).height(gridHeight).align(Alignment.TopCenter)
                .offset { IntOffset(0, layout.gridTop.roundToInt()) }
                .clickable(interactionSource = null, indication = null) { zone.finishRename?.invoke() })
        }
    }
}

@Composable
private fun FolderHeader(
    ui: Interactions, zone: FolderDropZone, title: String, editable: Boolean, closing: Boolean,
    padding: Dp, modifier: Modifier,
) {
    val ink = LocalHomeInk.current
    val size = (32f * ui.geometry.unit / ui.geometry.density).sp
    val style = TextStyle(fontSize = size, fontWeight = FontWeight.Medium, color = ink)
    if (!editable || closing) {
        Box(modifier.padding(start = padding), contentAlignment = Alignment.CenterStart) {
            Text(title, style = style, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = if (closing) Modifier else Modifier.pointerInput(Unit) { detectTapGestures() }.semantics {
                    onLongClick { ui.longPress(null); true }
                })
        }
        return
    }
    val input = rememberTextFieldState(title)
    val request = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val focused = zone.finishRename != null
    val shape = RoundedRectangle(20.dp)
    val outline = if (focused) Modifier.border(1.6.dp, ink.copy(.55f), shape) else Modifier
    val button = 28.dp
    val inset = minOf(padding, 16.dp)
    Row(modifier.background(ink.copy(.085f), shape).then(outline).padding(start = padding, end = inset),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            state = input,
            modifier = Modifier.weight(1f).focusRequester(request).onFocusChanged { status ->
                if (status.isFocused) {
                    zone.finishRename = { focus.clearFocus() }
                } else if (zone.finishRename != null) {
                    zone.finishRename = null
                    val next = input.text.toString().trim()
                    if (next.isBlank()) input.edit { replace(0, length, title) }
                    else if (next != title) ui.layout { it.rename(zone.folder, next) }
                }
            }.then(if (focused) Modifier else Modifier.pointerInput(request) {
                detectTapGestures { request.requestFocus() }
            }),
            textStyle = style,
            cursorBrush = SolidColor(Color(0xFF3482FF)),
            lineLimits = TextFieldLineLimits.SingleLine,
            inputTransformation = InputTransformation.maxLengthTrim(80),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            onKeyboardAction = { focus.clearFocus() },
        )
        if (focused && input.text.isNotEmpty()) {
            Icon(MiuixIcons.Symbol.Close1.toImageVector(), stringResource(R.string.clear),
                Modifier.size(button).background(ink.copy(.2f), ContinuousCapsule).pressScale {
                    input.edit { replace(0, length, "") }
                }.padding(7.dp), tint = ink)
        }
    }
}
