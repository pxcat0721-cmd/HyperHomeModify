package com.miui.home.ui

import android.content.res.Resources
import android.util.DisplayMetrics
import android.view.Display
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.miui.home.home
import com.miui.home.launcher.RelayTask
import com.miui.home.launcher.MirrorDesktop
import com.miui.home.model.internationalBuild
import com.miui.home.model.isLauncherTablet
import com.miui.home.model.tabletGrid
import com.miui.home.recents.RecentTask
import com.miui.home.recents.SplitStage
import com.miui.home.model.Cell
import com.miui.home.model.HOTSEAT
import com.miui.home.model.HomeState
import com.miui.home.model.Grid
import com.miui.home.model.Item
import com.miui.home.model.LayoutTune
import com.miui.home.model.Preference
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// PadConfig measures the base icon at 10 mm. The scale changes at the
// physical screen diagonal breakpoints, independently of logical density.
internal fun tabletIconPixels(ppi: Float, diagonal: Float, scale: Float, half: Boolean = false): Float {
    val factor = when {
        half -> if (diagonal < 9.8f) .8f else 1.05f
        diagonal >= 13.8f -> 1.35f
        diagonal >= 11.8f -> 1.29f
        diagonal >= 9.8f -> 1.24f
        else -> 1.05f
    }
    val preference = when {
        scale > .66f -> 1.04f
        scale < .63f -> .97f
        else -> 1f
    }
    return ppi * 10f / 25.4f * factor * preference
}

internal class TabletDisplay(physical: DisplayMetrics, mode: Display.Mode) {
    private val ppi = ((physical.xdpi + physical.ydpi) / 2f).takeIf { it.isFinite() && it > 0f }
        ?: physical.densityDpi.toFloat()
    private val diagonal = hypot(mode.physicalWidth.toFloat(), mode.physicalHeight.toFloat()) / ppi
    val small = diagonal < 8f

    fun icon(scale: Float, half: Boolean = false) = tabletIconPixels(ppi, diagonal, scale, half)
}

// MiuiWidgetUtil picks the last lower bound on the short side in launcher dp.
internal fun tabletWidgetScale(shortSide: Float): Float = when {
    shortSide >= 800f -> .7875f
    shortSide >= 754f -> .78f
    shortSide >= 711f -> .7875f
    shortSide >= 685f -> .67f
    shortSide >= 679f -> .75f
    shortSide >= 668f -> .7875f
    shortSide >= 653f -> .6125f
    shortSide >= 637f -> .7875f
    else -> 1f
}

class Geometry internal constructor(
    val size: IntSize,
    val density: Float,
    val status: Int,
    val navigation: Int,
    state: HomeState,
    secondary: Boolean = false,
    val unit: Float = density,
    lineHidden: Boolean = false,
    internal val relayItems: List<RelayTask> = emptyList(),
    internal val mirror: MirrorDesktop? = null,
    private val padIcon: Float? = null,
    internal val recentDock: List<RecentTask> = emptyList(),
    private val smallTablet: Boolean = false,
    internal val split: SplitStage? = null,
    private val fullIcon: Float? = padIcon,
) {
    val grid = state.workspace.grid
    val laptop = state.laptop && !secondary
    internal val tablet = !secondary && !state.simple && (laptop || padIcon != null)
    private val half = split != null && size.width > size.height
    private val usableWidth = if (half) requireNotNull(split).bounds.width() else size.width
    private val centerX = split?.bounds?.exactCenterX() ?: size.width * .5f
    internal val workspaceX = centerX - size.width * .5f
    internal val workspaceY = if (split == null) 0f else split.bounds.exactCenterY() - size.height * .5f
    internal val workspaceScale = if (half || split == null) 1f else
        min(split.bounds.width().toFloat() / size.width, split.bounds.height().toFloat() / size.height)
    val assistantIcon = tablet && state.enabled(Preference.DOCK_ASSISTANT)
    val searchIcon = tablet && !laptop && state.enabled(Preference.DOCK_SEARCH)
    private val widgetScale = (if (smallTablet) .9f else .8f) * when {
        state.iconScale > .66f -> 1.04f
        state.iconScale < .63f -> .97f
        else -> 1f
    }
    private val padSize = (padIcon ?: 60f * density).coerceAtMost(size.width.toFloat() / grid.columns * .85f)
    private val padHeader = if (laptop) 65f * unit else 0f
    private val labelMode = state.get(Preference.NO_WORD)
    val showMemoryLabel get() = labelMode != "all"
    val simple = state.simple
    val search = if (simple || tablet) "0" else state.get(Preference.SEARCH)
    val fullSearch = search == "1" || search == "4" && internationalBuild
    val capsule = search == "2" || search == "3"
    private val bar = if (fullSearch) 62 * unit else 0f
    private val indicator = if (tablet) padSize * .5f else (if (capsule) 30 else 16) * unit
    private val gestureBar = navigation <= 24f * density
    private val customLayout = !tablet && !simple && !secondary
    private val layoutTune = if (customLayout) state.layoutTune else LayoutTune.Default
    private val baseMarginBottom = if (tablet) maxOf(navigation.toFloat(), 16f * density)
        else if (gestureBar) ((16 * density).roundToInt() + (16 * unit).roundToInt()).toFloat()
        else navigation.toFloat()
    private val marginBottom = if (customLayout) (baseMarginBottom + layoutTune.bottomMarginDp * unit).coerceAtLeast(0f)
        else baseMarginBottom
    private val topOffset = if (customLayout) layoutTune.topPaddingDp * unit else 0f
    private val lineReserve = if (gestureBar && lineHidden && !tablet) 16 * unit else 0f
    private val usable = (size.height - status - marginBottom - indicator - bar - lineReserve - topOffset).coerceAtLeast(1f)
    private val side = floor(size.width * .06f)
    val drawerColumns = if (secondary) (size.width / (density * 86)).toInt().coerceIn(3, 12)
        else grid.columns.coerceIn(3, 6)
    private fun tabletCell(width: Int, layout: Grid, iconSize: Float): Float {
        val occupied = status + marginBottom + padHeader + 1.85f * iconSize
        return min((width - occupied) / layout.columns, (size.height - occupied) / layout.rows).coerceAtLeast(1f)
    }
    val cellWidth = if (secondary) min(96f * density, (size.width - side) / drawerColumns)
        else if (tablet) tabletCell(usableWidth, grid, padSize)
        else floor(min((size.width - side) / grid.columns, usable / (grid.rows + 1))).coerceAtLeast(1f)
    internal val widgetDensityScale = if (tablet) tabletWidgetScale(min(size.width, size.height) / unit) else 1f
    internal val widgetSplitScale = if (half && fullIcon != null) {
        val full = tabletCell(size.width, tabletGrid(true), fullIcon)
        (cellWidth / full).coerceAtMost(1f)
    } else 1f
    val left = (size.width - cellWidth * grid.columns) / 2f + if (half) workspaceX else 0f
    private val extra = (usable - cellWidth * (grid.rows + 1)).coerceAtLeast(0f)
    private val baseRowHeight = when {
        tablet || simple || grid.columns == 5 -> cellWidth
        extra > cellWidth * .086f * (grid.rows + 1) -> floor(cellWidth * 1.086f)
        else -> cellWidth + (extra * .20f / (grid.rows + 1)).roundToInt()
    }
    val dockHeight = if (tablet) 1.35f * padSize else baseRowHeight
    val rowHeight = if (customLayout && layoutTune.verticalSpacingDp != 0f) {
        val minRow = cellWidth * .65f
        val maxRow = ((usable - dockHeight) / grid.rows).coerceAtLeast(minRow)
        (baseRowHeight + layoutTune.verticalSpacingDp * unit).coerceIn(minRow, maxRow)
    } else baseRowHeight
    private val remaining = (usable - rowHeight * grid.rows - dockHeight).coerceAtLeast(0f)
    private val padSpace = (usable - rowHeight * grid.rows - dockHeight).coerceAtLeast(0f)
    val top = (status + topOffset + when {
        tablet -> padSpace * .6f
        simple -> (remaining / 2).roundToInt().toFloat()
        else -> (remaining.roundToInt() / 2).toFloat()
    }).coerceAtLeast(0f)
    private val dockScale = when {
        split == null -> 1f
        half -> .89f
        else -> .86f
    }
    val dockY = (split?.bounds?.bottom ?: size.height) - (if (laptop) 0f else marginBottom) - dockHeight * dockScale / 2 - bar
    internal val dockCenterX = if (split == null || half || split.stacked) centerX else {
        val appWidth = (size.width - split.bounds.width() - 8f * unit).coerceAtLeast(0f)
        val limit = size.width * (1f - dockScale) / 2f
        size.width / 2f + min(appWidth / 2f, limit) * if (split.position == 0) -1f else 1f
    }
    internal val phoneDockPlate: Rect? = if (tablet || simple || secondary || !state.dockBar) null else {
        phoneDockPlate(state.dockBarHeight, state.dockBarWidth, state.dockBarOffset)
    }

    internal fun phoneDockPlate(heightDp: Float, widthFraction: Float, offsetDp: Float): Rect {
        val height = (heightDp * unit).coerceIn(1f, size.height.toFloat().coerceAtLeast(1f))
        val width = (size.width * widthFraction)
            .coerceIn(minOf(height, size.width.toFloat().coerceAtLeast(1f)), size.width.toFloat().coerceAtLeast(1f))
        val minY = height / 2f
        val maxY = (size.height - minY).coerceAtLeast(minY)
        val centerY = (dockY - offsetDp * unit).coerceIn(minY, maxY)
        return Rect(dockCenterX - width / 2f, centerY - height / 2f, dockCenterX + width / 2f, centerY + height / 2f)
    }
    val indicatorY = if (tablet) size.height - marginBottom - dockHeight - indicator / 2 - padSpace * .08f
        else dockY - dockHeight / 2 - (indicator + remaining / 2) / 2
    val searchY = if (fullSearch) size.height - marginBottom - bar / 2 else indicatorY
    val searchBounds: Rect
        get() {
            val margin = minOf(size.width * .16f, 30f * unit)
            return Rect(margin, searchY - 19f * unit, size.width - margin, searchY + 19f * unit)
        }
    private val rawIcon = (cellWidth * (if (simple) .52f else state.iconScale) * layoutTune.iconScale)
        .coerceAtMost(cellWidth * .95f)
    val icon = floor(if (tablet) min(padSize, cellWidth * .76f) else rawIcon).coerceAtLeast(1f)
    internal val tabletFolderCell = 2f * padSize
    val text = if (simple) min(cellWidth * .18f, 20f * unit)
        else min(cellWidth * .135f, (if (tablet) 14f else 12f) * unit)
    val labelHeight = text * 1.33f
    val labelGap = unit * 3f
    val caption = labelHeight + labelGap
    val editScale = .90f
    // Keep the first row clear of the preview toolbar. A grid with more
    // space above its first row needs less translation during the same zoom.
    val editShift = (status + 80f * unit - top * editScale - size.height * (1f - editScale) / 2f)
        .coerceAtLeast(2f * unit).coerceAtMost(size.height * .05f)
    // CellScaleGetxController.getEditModePinchingPivotY interpolates from
    // the grid center to the final edit pivot while both fingers are down.
    internal val pinchPivotY = (size.height + status - marginBottom) * .25f +
        (size.height * .5f + editShift / (1f - editScale)) * .5f

    fun gridChoices(original: Grid): List<Grid> {
        val counts = if (size.width / density >= 600f) listOf(5, 6) else listOf(4, 5)
        val choices = counts.map { columns ->
            val cell = floor((size.width - side) / columns).coerceAtLeast(1f)
            val rows = (usable / (cell * 1.086f)).toInt() - 1
            Grid(columns, rows.coerceIn(4, 12))
        }
        return (choices + original).distinct().sortedBy { it.columns }
    }

    /** Match the widget's 1080-wide design before rounding either edge to a pixel. */
    fun mamlScale(x: Int, y: Int, gadget: Boolean = false): Float {
        // Pad MamlView derives the resource scale from its own display metrics.
        if (tablet) return 0f
        val standardWidth = when {
            x == 1 && y == 2 -> 186
            x == 2 && y == 3 -> 220
            x == 2 && y in 1..2 -> 440
            x == 3 && y == 2 -> 948
            x == 4 && y in 1..4 -> 948
            x == 5 && y in 2..3 -> 948
            else -> return .78f
        }
        val standardHeight = when (y) {
            1 -> if (x == 2) 160 else 186
            2 -> 440
            3 -> 720
            else -> 1000
        }
        val width = if (x == 1) rawIcon else (x - 2) * cellWidth + rowHeight + rawIcon
        val height = if (gadget) y * rowHeight - if (labelMode == "all") 0f else labelHeight
            else (y - 1) * rowHeight + rawIcon
        val base = minOf(size.width, size.height).coerceAtLeast(1) / 1080f
        return minOf(width / standardWidth, height / standardHeight).div(base).coerceIn(0f, 1f)
    }

    // The engine receives system-density dimensions. Its output is composited
    // in launcher dp, which can differ from the Android window's density.
    internal fun mamlViewport(width: Int, height: Int): IntSize {
        val ratio = density / unit
        return IntSize((width * ratio).roundToInt().coerceAtLeast(1), (height * ratio).roundToInt().coerceAtLeast(1))
    }

    // FolderIconGetxController.folderBadgeBubbleScale sizes badges inside big
    // folders relative to one eighth of a standard reference folder's short side
    // (1x1 widget slot on tablets, 2x2 large folder on phones and foldables).
    internal val folderBadgeBubbleScale: Float by lazy {
        val reference = if (tablet) {
            desktopBounds(
                Item(0L, "", type = com.miui.home.model.ItemType.WIDGET, spanX = 1, spanY = 1),
                label = false,
            )
        } else {
            desktopBounds(
                Item(0L, "", type = com.miui.home.model.ItemType.LARGE_FOLDER, spanX = 2, spanY = 2),
                label = false,
            )
        }
        val shortSide = minOf(reference.width, reference.height)
        val base = 20f * unit
        if (shortSide <= 0f || base <= 0f) 1f else (shortSide / 8f) / base
    }

    fun centerX(column: Int): Float = left + cellWidth * (column + .5f)

    fun showLabel(item: Item) = !(tablet && (item.isWidget || item.expandedFolder)) &&
        !item.isClock() && !item.isStandardWidget &&
        item.gadget?.searchBar != true && item.gadget?.clearButton != true &&
        (simple || labelMode != "all" && (!item.isWidget || labelMode != "widget_only"))

    fun cellBounds(item: Item): Rect {
        val x = left + item.cell.x * cellWidth
        val y = top + item.cell.y * rowHeight
        return Rect(x, y, x + item.spanX * cellWidth, y + item.spanY * rowHeight)
    }

    fun slotBounds(item: Item, editing: Boolean): Rect {
        val rect = desktopBounds(item, showLabel(item))
        if (!editing) return rect
        val center = Offset(size.width / 2f, size.height / 2f)
        fun transform(point: Offset) = (point - center) * editScale + center + Offset(0f, editShift)
        return Rect(transform(rect.topLeft), transform(rect.bottomRight))
    }

    fun desktopBounds(item: Item, label: Boolean): Rect {
        if (tablet) {
            val cell = cellBounds(item)
            if (item.isWidget || item.expandedFolder || item.spanX > 1 || item.spanY > 1) {
                return cell.deflate(cellWidth * (1f - widgetScale) / 2f)
            }
            return Rect(cell.center, icon / 2f)
        }
        if (simple && item.isClock()) {
            val cell = cellBounds(item)
            return Rect(cell.left + cellWidth * .31f, cell.top + 14f * unit,
                cell.right - cellWidth * .31f, cell.top + rowHeight)
        }
        if (item.gadget?.clockSize != null || item.gadget?.searchBar == true) {
            // GadgetWidgetContainer centers the entire host without adding
            // the second top inset used by normal MiuiWidget containers.
            val cell = cellBounds(item)
            val inset = ((2f * cellWidth - rowHeight - rawIcon) / 2).coerceIn(0f, cell.width / 2)
            val padding = if (labelMode == "all") 0f else labelHeight / 2
            return Rect(cell.left + inset, cell.top + padding, cell.right - inset, cell.bottom - padding)
        }
        if (item.isThemeClock && size.width / density < 600f) {
            val cell = cellBounds(item)
            val padding = ((rowHeight - rawIcon - caption) / 2f).coerceAtLeast(0f)
            val y = cell.top + padding - labelHeight / 2f
            val inset = ((2f * cellWidth - rowHeight - rawIcon) / 2f).roundToInt().coerceAtLeast(0)
            return Rect(cell.left + inset, y, cell.right - inset, y + cell.height - labelHeight - padding)
        }
        val expandedFolder = item.isFolder && (item.spanX > 1 || item.spanY > 1)
        val expandedIcon = item.isLargeIcon && (item.spanX > 1 || item.spanY > 1)
        if (item.gadget?.clearButton == true) {
            val cell = cellBounds(item)
            val title = if (showMemoryLabel) caption else 0f
            val top = cell.center.y - (icon + title) / 2
            return Rect(cell.center.x - icon / 2, top, cell.center.x + icon / 2, top + icon + title)
        }
        if (expandedFolder || expandedIcon || item.isWidget && !item.isClock()) {
            // Both hosts share horizontal insets. Standard RemoteViews own their
            // title and use the full cell down to the text baseline.
            val standard = item.isStandardWidget
            val captionSpace = if (labelMode == "all") 0f else (19f * unit).roundToInt().toFloat()
            val textSpace = (16f * unit).roundToInt().toFloat()
            val margin = if (item.spanX == 1 && !standard && !expandedIcon) cellWidth - rawIcon
                else 2f * cellWidth - rowHeight - rawIcon
            val insetX = (margin / 2).roundToInt().coerceAtLeast(0)
            val insetY = if (standard) 0 else ((rowHeight - rawIcon - captionSpace) / 2).roundToInt().coerceAtLeast(0)
            val x = left + item.cell.x * cellWidth
            val y = top + item.cell.y * rowHeight
            val reserved = if (standard) textSpace else captionSpace
            return Rect(x + insetX, y + insetY, x + item.spanX * cellWidth - insetX,
                y + max(insetY + 1f, item.spanY * rowHeight - insetY - reserved))
        }
        val width = if (item.spanX == 1) icon else item.spanX * cellWidth - (cellWidth - icon) * .78f
        val height = (item.spanY - 1) * rowHeight + icon
        val cx = left + (item.cell.x + item.spanX * .5f) * cellWidth
        val y = top + item.cell.y * rowHeight + (rowHeight - icon - if (label) caption else 0f) / 2
        return Rect(cx - width / 2, y, cx + width / 2, y + height)
    }

    private val dockActions = (if (assistantIcon) 1 else 0) + (if (searchIcon || laptop) 1 else 0)
    val dockStartIndex = -dockActions - if (mirror?.seat == 0) 1 else 0
    val divider get() = recentDock.isNotEmpty() || relayItems.isNotEmpty()
    val lastFunctionIndex get() = if (mirror?.seat == 0) -2 else -1

    fun dockEndIndex(count: Int) = count + recentDock.size + relayItems.size +
        (if (mirror != null && mirror.seat != 0) 1 else 0) + (if (laptop) 2 else 0) - 1

    private fun dockSlots(count: Int) = (dockEndIndex(count) - dockStartIndex + 1).coerceAtLeast(1)

    internal fun dockIcon(count: Int): Float {
        if (tablet) {
            val base = icon * if (laptop) .68f else dockScale
            val width = (usableWidth - 40f * unit).coerceAtLeast(1f)
            val slots = dockSlots(count) * 1.175f + .175f + if (divider) .175f else 0f
            return minOf(base, width / slots)
        }
        val slots = dockSlots(count)
        if (slots == count && count <= grid.columns) return icon
        val step = (size.width - side) / slots
        return min(icon, floor(step * if (laptop) .74f else .79f))
    }

    fun dockX(index: Int, count: Int): Float {
        val slots = dockSlots(count)
        val width = if (tablet) dockIcon(count) * 1.175f else min(cellWidth, (size.width - side) / slots)
        val spacing = if (tablet && divider) (dockIcon(count) * .175f + unit) / 2f else 0f
        val delta = if (index >= count) spacing else -spacing
        return dockCenterX + (index - dockStartIndex - (slots - 1) / 2f) * width + delta
    }

    private fun localPoint(point: Offset, editing: Boolean): Offset {
        if (!editing) return point
        val center = Offset(size.width / 2f, size.height / 2f)
        return (point - center - Offset(0f, editShift)) / editScale + center
    }

    fun itemTarget(point: Offset, page: Long, item: Item, editing: Boolean): Cell? {
        if (item.spanX > grid.columns || item.spanY > grid.rows) return null
        val local = localPoint(point, editing)
        val x = ((local.x - left) / cellWidth - item.spanX * .5f).roundToInt()
        val y = ((local.y - top + caption / 2) / rowHeight - item.spanY * .5f).roundToInt()
        return Cell(page, x.coerceIn(0, grid.columns - item.spanX), y.coerceIn(0, grid.rows - item.spanY))
    }

    fun target(point: Offset, page: Long, dockCount: Int, editing: Boolean): Cell? {
        if (!editing && point.y >= dockY - dockHeight / 2) {
            val count = (dockCount + 1).coerceAtMost(grid.dockCapacity)
            val index = (0 until count).minBy { kotlin.math.abs(point.x - dockX(it, count)) }
            return Cell(0, index, 0, HOTSEAT)
        }
        val local = localPoint(point, editing)
        val x = floor((local.x - left) / cellWidth).toInt().coerceIn(0, grid.columns - 1)
        val y = floor((local.y - top) / rowHeight).toInt()
        return if (y in 0 until grid.rows) Cell(page, x, y) else null
    }
}

/** Use the same display calibration in Compose and in the remote animation runner. */
internal fun Resources.launcherUnit(mode: Display.Mode?, base: Float = displayMetrics.density): Float {
    if (mode == null) return base
    val display = displayMetrics
    val longSide = maxOf(mode.physicalHeight, mode.physicalWidth).toFloat()
    val shortSide = minOf(mode.physicalHeight, mode.physicalWidth).toFloat()
    val xdpi = minOf(display.xdpi, display.ydpi)
    val ydpi = maxOf(display.xdpi, display.ydpi)
    if (xdpi <= 0 || ydpi <= 0 || shortSide <= 0f) return base
    val width = shortSide / xdpi
    val height = longSide / ydpi
    val ppi = hypot(longSide, shortSide) / hypot(height, width)
    val scale = when {
        configuration.smallestScreenWidthDp >= 600 -> (height / 9.3f * 1.06f).coerceIn(1f, 1.15f)
        longSide / shortSide < 1.3f -> .94f
        else -> minOf(1f, width / 2.8f)
    }
    val target = (ppi * 1.1398964f * scale).roundToInt()
    val origin = DisplayMetrics.DENSITY_DEVICE_STABLE.coerceAtLeast(1)
    val density = base * target / origin
    return if (density in base * .75f..base * 1.25f) density else base
}

@Composable
internal fun launcherDensity(): Density {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val base = LocalDensity.current
    val mode = context.display.mode
    return remember(context, mode, config, base) {
        Density(context.resources.launcherUnit(mode, base.density), base.fontScale)
    }
}

@Composable
internal fun rememberGeometry(
    size: IntSize, state: HomeState, secondary: Boolean = false, relays: List<RelayTask> = emptyList(),
    mirror: MirrorDesktop? = null,
    recentDock: List<RecentTask> = emptyList(),
    split: SplitStage? = null,
): Geometry {
    val density = LocalDensity.current
    val status = WindowInsets.statusBarsIgnoringVisibility.getTop(density)
    val navigation = WindowInsets.navigationBars.getBottom(density)
    val unit = launcherDensity().density
    val context = LocalContext.current
    val actions by context.home.navigationActions.options.collectAsStateWithLifecycle()
    val lineHidden = !secondary && actions.hidden
    val tablet = remember(context) { context.isLauncherTablet() }
    // A stack selection is persisted in preferences on every swipe. Only
    // geometry inputs should replace the grid and restart its dependent effects.
    val prefs = state.preferences
    return remember(
        size, density, unit, status, navigation, lineHidden,
        state.workspace.grid, state.mode, prefs[Preference.SCALE], prefs[Preference.NO_WORD],
        prefs[Preference.SEARCH], prefs[Preference.DOCK_ASSISTANT], prefs[Preference.DOCK_SEARCH],
        prefs[Preference.DOCK_BAR], prefs[Preference.DOCK_BAR_HEIGHT], prefs[Preference.DOCK_BAR_WIDTH],
        prefs[Preference.DOCK_BAR_OFFSET], prefs[Preference.LAYOUT_DOCK_MAX], prefs[Preference.LAYOUT_ICON_SCALE],
        prefs[Preference.LAYOUT_TOP_PADDING], prefs[Preference.LAYOUT_BOTTOM_MARGIN], prefs[Preference.LAYOUT_VERTICAL_SPACING],
        secondary, relays, mirror, tablet, recentDock, split,
    ) {
        val half = split != null && size.width > size.height
        val pad = if (tablet) TabletDisplay(context.resources.displayMetrics, context.display.mode) else null
        Geometry(size, density.density, status, navigation, state, secondary, unit, lineHidden,
            relays, mirror, pad?.icon(state.iconScale, half), recentDock, pad?.small == true, split,
            pad?.icon(state.iconScale))
    }
}
