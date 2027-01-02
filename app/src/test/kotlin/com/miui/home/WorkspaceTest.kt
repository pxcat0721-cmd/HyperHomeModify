package com.miui.home

import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import com.miui.home.launcher.InstallProgress
import com.miui.home.launcher.RelayDevice
import com.miui.home.launcher.RelayTask
import com.miui.home.launcher.mergeRelayTasks
import com.miui.home.launcher.MirrorDesktop
import com.miui.home.launcher.MirrorDevice
import com.miui.home.launcher.PhonePin
import com.miui.home.launcher.osmosis.LayoutTransfer
import com.miui.home.launcher.osmosis.message
import com.miui.home.model.*
import com.miui.home.recents.DockSide
import com.miui.home.recents.RecentFling
import com.miui.home.recents.RecentLayout
import com.miui.home.recents.stackOriginShift
import com.miui.home.recents.PadTaskGrid
import com.miui.home.recents.RecentCardPolicy
import com.miui.home.recents.smallWindowScale
import com.miui.home.recents.SpringMotion
import com.miui.home.recents.WallpaperSpring
import com.miui.home.recents.wallpaperZoom
import com.miui.home.recents.wallpaperPivotY
import com.miui.home.recents.wallpaperTarget
import com.miui.home.recents.WindowCorners
import com.miui.home.recents.WorkspaceSpring
import com.miui.home.recents.panelCorners
import com.miui.home.recents.scaledAround
import com.miui.home.recents.systemShadeVisible
import com.miui.home.ui.CornerResize
import com.miui.home.ui.EditZoom
import com.miui.home.ui.dampedPinchScale
import com.miui.home.ui.editProjection
import com.miui.home.ui.FolderLayout
import com.miui.home.ui.FolderMotion
import com.miui.home.ui.Geometry
import com.miui.home.ui.UnlockProjection
import com.miui.home.ui.folderCellBounds
import com.miui.home.ui.FolderSlots
import com.miui.home.ui.shortcutPressSpring
import com.miui.home.ui.shortcutPressedScale
import com.miui.home.ui.previewPressAlpha
import com.miui.home.ui.previewPressSpring
import com.miui.home.ui.stackPose
import com.miui.home.ui.StackFrame
import com.miui.home.ui.StackLayout
import com.miui.home.ui.stackStep
import androidx.compose.ui.geometry.Offset
import com.miui.home.recents.WindowPose
import com.miui.home.recents.WindowRotation
import com.miui.home.recents.WindowSample
import com.miui.home.recents.dockSide
import com.miui.home.recents.GestureTail
import com.miui.home.recents.HomeHoldMotion
import com.miui.home.recents.leavesHomeHold
import com.miui.home.recents.surfaceParameters
import com.miui.home.recents.windowOpacity
import com.miui.home.ui.dragPageTarget
import com.miui.home.recents.SwitchHistory
import com.miui.home.recents.TransitionMotion
import com.miui.home.recents.TaskFocus
import com.miui.home.recents.DividerFade
import com.miui.home.recents.SplitPlacement
import com.miui.home.recents.NavTrigger
import com.miui.home.recents.swipeTaskScale
import com.miui.home.recents.padSwipeTaskScale
import com.miui.home.recents.PadDockPull
import com.miui.home.ui.tabletIconPixels
import com.miui.home.ui.tabletWidgetScale
import com.miui.home.recents.backPull
import com.miui.home.recents.predictiveBackProgress
import com.miui.home.recents.shouldCommitBack
import com.miui.home.recents.BackMotionHistory
import com.miui.home.recents.BackRelease
import com.miui.home.widget.MamlExpression
import com.miui.home.widget.MamlSize
import com.miui.home.widget.PhotoCrop
import com.miui.home.widget.WidgetRetry
import com.miui.home.widget.acceptDrmResult
import com.miui.home.widget.decodePhotoCrops
import com.miui.home.widget.encodePhotoCrops
import com.miui.home.widget.movePhoto
import com.miui.home.widget.moveSelectedPhotoIndex
import com.miui.home.widget.preferNativeGalleryWidget
import com.miui.home.widget.DeliveryData
import com.miui.home.widget.Suggestion
import com.miui.home.widget.Keyframe
import com.miui.home.widget.interpolate
import com.miui.home.widget.mamlLocales
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class WorkspaceTest {
    @Test
    fun overlappingTransitionsShareTheHighRefreshRequestUntilTheLastOwnerReleases() {
        val signals = mutableListOf<Int>()
        val scenes = SceneCounter { id, active -> signals.add(if (active) id else -id) }
        val home = scenes.start(MotionScene.SwipeHome)
        val open = scenes.start(MotionScene.OpenIcon)
        val next = scenes.start(MotionScene.OpenIcon)
        home.close()
        home.close()
        open.close()
        assertEquals(listOf(61, 319, 1351, 321, 777, -319, -1351), signals)
        next.close()
        assertEquals(listOf(-61, -321, -777), signals.takeLast(3))
    }

    private val phone = Grid(4, 7)
    private fun item(id: Long, x: Int, y: Int = 0, page: Long = 1) =
        Item(id, "App $id", cell = Cell(page, x, y))

    private fun assertConsistent(space: Workspace) {
        val ids = space.items.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(space.defaultScreen in space.screens)
        assertEquals(space.screens.size, space.screens.distinct().size)
        val top = space.items.filter { it.onDesktop || it.inDock }
        for (entry in top) {
            assertTrue(entry.toString(), entry.fits(space.grid))
            if (entry.onDesktop) assertTrue(entry.cell.screen in space.screens)
            assertFalse(top.any { it.id != entry.id && it.overlaps(entry) })
        }
        val dock = space.children(HOTSEAT)
        assertEquals(dock.indices.toList(), dock.map { it.cell.x })
        for (child in space.items.filter { it.cell.container > 0 }) {
            val parent = top.single { it.id == child.cell.container }
            assertTrue(child.isShortcut && parent.isFolder || child.isWidget && parent.isStack)
        }
    }

    @Test
    fun emptyPagesRetainOneScreenPerTypeAndReassignTheDefault() {
        val model = Workspace(phone, listOf(7L, 10L, 12L, 18L, 19L),
            items = listOf(item(3, 0, page = 12), item(4, 0, page = 18).copy(type = ItemType.PROGRESS)),
            defaultScreen = 10L, screenMetadata = mapOf(7L to ScreenMetadata(null, QUICK_CALL_SCREEN),
                10L to ScreenMetadata("blank", 0)))
        assertFalse(model.canDeletePage(7L))
        assertFalse(model.canDeletePage(18L))
        assertTrue(model.canDeletePage(10L))
        val cleaned = model.trimPages()
        assertEquals(listOf(7L, 12L, 18L), cleaned.screens)
        assertEquals(12L, cleaned.defaultScreen)
        assertEquals(setOf(7L), cleaned.screenMetadata.keys)
        assertSame(cleaned, cleaned.trimPages())
        assertSame(cleaned, cleaned.deleteEmptyPage(12L))
        val empty = model.copy(items = emptyList()).trimPages()
        assertEquals(listOf(7L, 10L), empty.screens)
        assertFalse(empty.canDeletePage(10L))
        assertEquals(18L, cleaned.remove(setOf(3L), false).defaultScreen)
        assertEquals(model.deleteEmptyPage(10L).deleteEmptyPage(19L), cleaned)
        assertConsistent(cleaned)
    }

    @Test
    fun staleStockRowsDoNotReserveFolderCellsOrCreateOverflowPages() {
        val stale = item(1, 0).copy(type = 0x20013, spanX = 2)
        val left = item(3, 0).copy(type = ItemType.TALL_FOLDER, spanY = 2)
        val right = left.copy(id = 4, cell = Cell(1, 1, 0))
        val wide = item(5, 0, 2).copy(type = ItemType.WIDE_FOLDER, spanX = 2)
        val members = listOf(item(6, 0), item(7, 1)).map { it.copy(cell = it.cell.copy(container = left.id)) }
        val valid = listOf(left, right, wide) + members
        val stock = Workspace(Grid(2, 3), items = listOf(stale, stale.copy(id = 2, cell = wide.cell)) + valid)
        val imported = stock.removeFolderPlaceholders().arrange()
        assertEquals(valid, imported.items)
        assertEquals(listOf(1L), imported.screens)
        assertConsistent(imported)

        val legacy = stock.arrange()
        assertEquals(2, legacy.screens.size)
        val edited = legacy.copy(items = legacy.items.map { if (it.id == left.id) it.copy(title = "Renamed") else it })
        val repaired = edited.removeFolderPlaceholders(stock).trimPages()
        assertEquals(imported.screens, repaired.screens)
        assertEquals(valid.map { it.cell }, repaired.items.map { it.cell })
        assertEquals("Renamed", repaired.items.first().title)
        assertEquals(members, repaired.children(left.id))
        assertSame(repaired, repaired.removeFolderPlaceholders(stock))
        assertConsistent(repaired)
    }

    @Test
    fun folderRepairRespectsManualMovesAndUnrelatedItems() {
        val stale = item(1, 0).copy(type = 0x20013, spanX = 2)
        val small = item(2, 0).copy(type = ItemType.FOLDER)
        val tall = item(3, 1).copy(type = ItemType.TALL_FOLDER, spanY = 2)
        val widget = item(4, 0, 2).copy(type = ItemType.MAML, widgetId = 42, spanX = 2)
        val valid = listOf(small, tall, widget, item(5, 0, 1))
        val stock = Workspace(Grid(2, 3), items = listOf(stale) + valid)
        val legacy = stock.arrange()
        val recovered = legacy.removeFolderPlaceholders(stock).trimPages()
        assertEquals(valid.toSet(), recovered.items.toSet())
        assertConsistent(recovered)

        val moved = small.copy(cell = Cell(2, 1, 1))
        val edited = legacy.copy(items = legacy.items.map { if (it.id == small.id) moved else it })
        assertEquals((valid - small + moved).toSet(), edited.removeFolderPlaceholders(stock).items.toSet())
        val blocked = legacy.copy(items = legacy.items - stale + stale.copy(cell = Cell(2, 0, 2)) + item(8, 0))
        assertEquals(blocked.items.filterNot { it.id == stale.id }, blocked.removeFolderPlaceholders(stock).items)
        assertEquals(legacy.items.filterNot { it.id == stale.id }, legacy.removeFolderPlaceholders().items)
    }

    @Test
    fun stockFoldersKeepTheirRowMetadataAndOrder() {
        assertEquals(3, layoutPosition("-4", 7))
        assertEquals(0, layoutPosition("-4", 4))
        assertEquals(2, layoutPosition("2", 6))
        assertEquals(-1, layoutPosition(null, 5))
        val folder = item(82, 0).copy(type = ItemType.DENSE_FOLDER, spanX = 2, spanY = 2)
        val members = (0..12).map { n ->
            item(n + 100L, n).copy(cell = Cell(-1, n, n / 3, 82), attributes = mapOf("iconType" to "0"))
        }
        val layout = Workspace(phone, items = members.reversed() + folder).arrange()
        val pending = members[3].copy(type = ItemType.PROGRESS)
        val shortcut = members[6].copy(type = ItemType.DEEP_SHORTCUT)
        val restored = HomeState(layout.copy(items = listOf(folder, members.first(), shortcut, pending)))
        assertEquals(listOf(pending, shortcut), Catalog(emptyList()).visibleChildren(restored, folder.id))
        assertEquals(3, restored.workspace.children(folder.id).size)
        assertEquals(listOf(2, 52, 51, 21, 22, 53, 54), FolderStyle.choices(false).map { it.type })
        assertEquals(listOf(2, 21, 22, 55, 56), FolderStyle.choices(true).map { it.type })
        for (style in FolderStyle.choices(true)) {
            val resized = layout.resize(82, style.columnsOnGrid(true), style.rowsOnGrid(true), style.type)
            val saved = resized.arrange().items.single { it.isFolder }
            assertEquals(if (style.columns >= 5) 2 else 1, saved.spanX)
            assertEquals(1, saved.spanY)
            assertEquals(style.type, saved.type)
            assertEquals(members, resized.children(82))
        }
        for (style in listOf(FolderStyle.Ten, FolderStyle.Eighteen, FolderStyle.TabletTen, FolderStyle.TabletEighteen)) {
            val large = layout.resize(82, style.spanX, style.spanY, style.type)
            assertEquals(members, large.arrange().children(82))
            assertEquals(style.type, large.items.single { it.isFolder }.type)
            assertConsistent(large)
        }
        assertEquals(members, layout.children(82))
        assertEquals(layout, layout.arrange())
        val reordered = layout.move(103, Cell(-1, 8, 0, 82))
        assertEquals(103L, reordered.children(82)[8].id)
        assertEquals(members.associate { it.id to it.cell.y }, reordered.children(82).associate { it.id to it.cell.y })
        assertEquals(layout, reordered.move(103, Cell(-1, 3, 0, 82)))
        val fromAnotherPage = reordered.copy(screens = listOf(1L, 2L),
            items = reordered.items + item(24, 0, page = 2) + item(25, 1, page = 2))
        val combined = fromAnotherPage.moveSelection(24, setOf(24, 25), Cell(-1, 4, 0, 82), true)
        assertEquals(listOf(24L, 25L), combined.children(82).drop(4).take(2).map { it.id })
        assertEquals(listOf(1L), combined.screens)
        val moved = combined.moveSelection(24, setOf(24, 25), Cell(2, 1, 3), false)
        assertEquals(listOf(1L, 2L), moved.screens)
        assertEquals(reordered.children(82), moved.children(82))
        assertEquals(2, moved.items.count { it.cell.screen == 2L })
        assertConsistent(moved)
    }

    @Test
    fun convertingFoldersKeepsOtherCellsAndSearchesTheLastPageBeforeAddingOne() {
        val grid = Grid(4, 6)
        val folder = item(1, 3, 5).copy(type = ItemType.FOLDER)
        val first = (0..22).map { item(10L + it, it % 4, it / 4) }
        val last = (0..9).map { item(100L + it, it % 4, it / 4, 3) }
        val full = Workspace(grid, listOf(1L, 2L, 3L), listOf(folder) + first + last)
        fun expand(layout: Workspace) = layout.convertFolder(folder.id, FolderStyle.TabletTen, true).also {
            assertConsistent(it)
            assertEquals(layout.items.filterNot(Item::isFolder), it.items.filterNot(Item::isFolder))
        }.items.single(Item::isFolder)
        assertEquals(Cell(3, 2, 2), expand(full).cell)
        assertEquals(Cell(1, 2, 5), expand(full.copy(items = full.items - first.last())).cell)
        assertEquals(Cell(1, 2, 4), expand(full.copy(items = full.items - first.slice(18..19).toSet())).cell)
        assertEquals(Cell(4, 0, 0), expand(full.copy(items = full.items + item(60, 2, 2, 3).copy(spanX = 2, spanY = 4) +
            item(61, 0, 3, 3).copy(spanX = 2, spanY = 3))).cell)
    }

    @Test
    fun folderCreationMoveOutAndCollapsePreserveAppIdentity() {
        val space = Workspace(phone, items = listOf(item(1, 0), item(2, 1), item(3, 2)))
        val grouped = space.move(1, Cell(1, 1, 0))
        val folder = grouped.items.single { it.isFolder }
        assertEquals(listOf(2L, 1L), grouped.children(folder.id).map { it.id })
        val expanded = grouped.resize(folder.id, 2, 2, ItemType.LARGE_FOLDER)
        val three = expanded.move(3, Cell(1, 1, 0))
        assertEquals(3, three.children(folder.id).size)
        val two = three.move(1, Cell(2, 2, 3))
        assertEquals(listOf(1L, 2L), two.screens)
        val collapsed = two.remove(setOf(2L), false)
        assertFalse(collapsed.items.any { it.isFolder })
        assertEquals(folder.cell, collapsed.items.single { it.id == 3L }.cell)
        assertEquals(setOf(1L, 3L), collapsed.items.mapTo(mutableSetOf()) { it.id })
        assertConsistent(collapsed)
    }

    @Test
    fun swappingAndDockInsertionWorkWithFullPages() {
        val layout = Workspace(Grid(2, 2), items = listOf(item(1, 0), item(2, 1), item(3, 0, 1), item(4, 1, 1)))
        val swapped = layout.move(1, Cell(1, 1, 1), combine = false)
        assertEquals(Cell(1, 0, 0), swapped.items.first { it.id == 4L }.cell)
        val dock = swapped.move(1, Cell(0, 0, 0, HOTSEAT)).move(4, Cell(0, 0, 0, HOTSEAT))
        assertEquals(listOf(4L, 1L), dock.children(HOTSEAT).map { it.id })
        val reordered = dock.move(1, Cell(0, 0, 0, HOTSEAT))
        assertEquals(listOf(1L, 4L), reordered.children(HOTSEAT).map { it.id })
        assertConsistent(reordered)
    }

    @Test
    fun resizingAtAnEdgeDoesNotOverwriteWidgetsOrNearbyApps() {
        val clock = item(1, 0).copy(type = ItemType.MAML, spanX = 4, spanY = 2, widgetId = 4701)
        val widget = item(2, 3, 6).copy(type = ItemType.WIDGET, widgetId = 11)
        val original = Workspace(phone, items = listOf(clock, widget, item(3, 2, 5)))
        assertEquals(Cell(1, 0, 2), original.searchWidgetSlot())
        val blocked = original.copy(screens = listOf(1, 2), items = original.items +
            (2..4).map { row -> item(10L + row, row % phone.columns, row) })
        assertNull(blocked.searchWidgetSlot())
        val resized = original.resize(2, 2, 2)
        assertEquals(Cell(1, 2, 5), resized.items.first { it.id == 2L }.cell)
        assertEquals(resized, resized.move(2, Cell(0, 1, 0, HOTSEAT)))
        assertEquals(clock, resized.items.first { it.id == 1L })
        assertEquals(3, resized.items.size)
        val shifted = resized.move(1, Cell(1, 0, 1))
        assertEquals(Cell(1, 0, 1), shifted.items.first { it.id == 1L }.cell)
        assertConsistent(shifted)
        assertConsistent(resized)
    }

    @Test
    fun shrinkingTheGridPlacesOverflowNextToItsSourceAndKeepsIntentionalGaps() {
        val old = Workspace(Grid(5, 9), listOf(1, 2, 3), listOf(
            item(8, 4, 8), item(2, 3, 3).copy(spanX = 2, spanY = 2, type = ItemType.WIDGET),
            item(3, 2, 6), item(4, 1, 1, 2), item(5, 4, 0, 3), item(6, 0, 5, 3),
        ))
        val resized = old.changeGrid(phone)
        assertConsistent(resized)
        assertEquals(listOf(1L, 4L, 2L, 3L, 5L), resized.screens)
        val cells = resized.items.associate { it.id to it.cell }
        assertEquals(Cell(4, 0, 0), cells[2])
        assertEquals(Cell(4, 2, 0), cells[8])
        assertEquals(Cell(5, 0, 0), cells[5])
        assertEquals(Cell(1, 2, 6), cells[3])
        assertEquals(Cell(2, 1, 1), cells[4])
        val wider = resized.changeGrid(old.grid)
        assertEquals(cells, wider.items.associate { it.id to it.cell })
    }

    @Test
    fun reflowPreservesItemsAndNeverOverlapsAcrossSupportedGridSizes() {
        val seed = Random(37)
        var layout = Workspace(phone, items = (1..130).map { i ->
            val widget = i % 11 == 0
            item(i.toLong(), seed.nextInt(-1, 8), seed.nextInt(-1, 9)).copy(
                spanX = if (widget) 2 else 1, spanY = if (widget) 2 else 1,
                type = if (widget) ItemType.WIDGET else ItemType.APP
            )
        }).arrange()
        repeat(60) {
            val grid = Grid(seed.nextInt(3, 8), seed.nextInt(4, 12))
            layout = layout.changeGrid(grid)
            val entry = layout.items.random(seed)
            val target = Cell(layout.screens.random(seed), seed.nextInt(grid.columns), seed.nextInt(grid.rows))
            layout = layout.move(entry.id, target, combine = false)
            assertEquals((1L..130L).toSet(), layout.items.mapTo(hashSetOf()) { it.id })
            assertConsistent(layout)
        }
    }

    @Test
    fun iconSliderAndSystemMetadataUseTheSamePiecewisePercentage() {
        for (grid in listOf(Grid(3, 5), phone, Grid(5, 9))) {
            val state = HomeState(Workspace(grid))
            assertEquals(.5f, state.iconProgress)
            assertEquals(.52f, state.iconScaleAt(0f), .000001f)
            assertEquals(state.defaultScale, state.iconScaleAt(.5f))
            assertEquals(state.maximumScale, state.iconScaleAt(1f), .000001f)
            for (step in 0..100) {
                val progress = step / 100f
                val restored = state.setting(Preference.SCALE, state.iconScaleAt(progress).toString())!!
                assertEquals(progress, restored.iconProgress, .00001f)
            }
        }
    }

    @Test
    fun autoFillOnlyAdvancesOccupiedSlotsFollowingEachUninstall() {
        val widget = item(9, 0, 1).copy(type = ItemType.WIDGET, spanX = 2, spanY = 2)
        val grid = Workspace(phone, listOf(1, 4), listOf(
            item(1, 1), item(2, 3), widget, item(3, 3, 1), item(4, 2, 3), item(5, 3, 5),
            item(6, 2, 3, page = 4)
        ))
        val result = grid.remove(setOf(2, 4), compact = true)
        val cells = result.items.associate { it.id to it.cell }
        assertEquals(Cell(1, 1, 0), cells[1])
        assertEquals(Cell(1, 3, 0), cells[3])
        assertEquals(Cell(1, 3, 1), cells[5])
        assertEquals(Cell(4, 2, 3), cells[6])
        assertEquals(widget.cell, cells[9])
        assertEquals(grid.items.filterNot { it.id == 9L }.toSet(), grid.remove(setOf(9), true).items.toSet())
        assertConsistent(result)
    }

    @Test
    fun themeIconConversionFindsVacanciesWithoutMovingNeighbors() {
        val grid = Grid(4, 4)
        val initial = Workspace(grid, listOf(1, 2, 3), listOf(
            item(1, 2, 2), item(2, 3, 2), item(3, 2, 3),
            item(4, 0, 0).copy(type = ItemType.MAML, spanX = 4, spanY = 2),
            item(5, 0, 0, 2), item(6, 0, 0, 3),
        ))
        val first = initial.convertIconSize(setOf(1), "2x1", false, "default_large_icon_product_id", false)
        val main = first.items.first()
        assertEquals(Cell(1, 1, 2), main.cell)
        assertTrue(main.isLargeIcon)
        assertNull(main.attributes["product_id"])
        val rotated = first.convertIconSize(setOf(1), "1x2", false, "custom", false)
        assertEquals(Cell(1, 1, 2), rotated.items.first().cell)
        assertEquals("custom", rotated.items.first().attributes["product_id"])
        val full = initial.copy(items = initial.items + item(7, 0, 3) + item(8, 1, 3))
        val expanded = full.convertIconSize(setOf(1), "2x2", false, "custom", false)
        assertEquals(Cell(3, 1, 0), expanded.items.first().cell)
        assertEquals(full.items.drop(1), expanded.items.drop(1))
        val restored = expanded.convertIconSize(setOf(1), "1x1", true, null, false)
        assertEquals("-1", restored.items.first().attributes["iconType"])
        assertEquals(Cell(3, 1, 0), restored.items.first().cell)
        assertConsistent(restored)
    }

    @Test
    fun reorganizingRespectsHomeRowsSpansAndCategoryInsertionOrder() {
        val clock = item(1, 0).copy(type = ItemType.MAML, spanX = 4, spanY = 2)
        val fixed = item(2, 0, 3).copy(type = ItemType.WIDE_FOLDER, spanX = 2)
        val children = listOf(item(3, 0), item(4, 1)).map { it.copy(cell = it.cell.copy(container = fixed.id, screen = -1)) }
        val space = Workspace(phone, listOf(1, 2), listOf(clock, fixed, item(5, 2, 3), item(6, 3, 3),
            item(7, 0, 2, 2), item(8, 1, 2, 2)) + children)
        val page = space.alignScreen(1)
        assertEquals(space, page)
        val other = space.alignScreen(2, rtl = true)
        assertEquals(Cell(2, 3, 0), other.items.single { it.id == 8L }.cell)
        val packed = space.organizeAll()
        assertEquals(listOf(1L), packed.screens)
        for (i in 0..3) assertEquals(Cell(1, i, 2), packed.items.single { it.id == i + 5L }.cell)
        val grouped = space.organizeAll(mapOf(5L to "Tools", 6L to "Tools", 7L to "Tools", 8L to "Travel"))
        val folder = grouped.items.single { it.type == ItemType.FOLDER }
        assertEquals(listOf(7L, 5L, 6L), grouped.children(folder.id).map(Item::id))
        assertEquals(Cell(1, 1, 2), grouped.items.single { it.id == 8L }.cell)
        assertEquals(children, grouped.children(fixed.id))
        assertTrue(fixed in grouped.items && clock in grouped.items)
        assertConsistent(grouped)
    }

    @Test
    fun restoredShortcutsFollowTheLastAnchorAndSkipEveryCoveredCell() {
        val app = item(0, 0)
        fun restore(vararg cells: Item): Workspace {
            val layout = Workspace(phone, screens = listOf(1L, 2L, 3L), items = cells.toList())
            return layout.appendItem(app).also(::assertConsistent)
        }
        val widget = item(41, 0, 4, page = 3).copy(type = ItemType.MAML, spanX = 4, spanY = 2)
        assertEquals(Cell(3, 0, 6), restore(widget).items.last().cell)
        assertEquals(Cell(3, 3, 6), restore(widget, item(7, 2, 6, page = 3)).items.last().cell)
        assertEquals(Cell(4, 0, 0), restore(widget, item(7, 3, 6, page = 3)).items.last().cell)
        assertEquals(Cell(3, 2, 4), restore(widget.copy(spanX = 2)).items.last().cell)
    }

    @Test
    fun gadgetRowsKeepTheirKindsAndMigrateLocalWidgetsInEveryLayout() {
        val clock = Item(1, "Clock", type = 1001, spanX = 4, spanY = 2)
        val weather = Item(2, "Weather", type = 1002, spanX = 2, spanY = 2)
        val clear = Item(3, "Clear", type = 5, widgetId = 12)
        val search = Item(4, "Search", type = 5, widgetId = 21)
        val frame = Item(5, "Frame", type = 1002, widgetId = 17)
        val layout = Workspace(phone, items = listOf(clock, weather, clear, search, frame))
        val before = HomeState(layout, savedLayouts = mapOf("drawer" to layout))
        val upgraded = before.upgradeBuiltIns().remapWidgets(mapOf(6 to 800, 12 to 807))
        assertEquals(upgraded.workspace, upgraded.savedLayouts.getValue("drawer"))
        val items = upgraded.workspace.items
        assertEquals(6, items[0].widgetId)
        assertEquals("2x4", items[0].gadget?.clockSize)
        assertEquals(ItemType.WEATHER, items[1].type)
        assertEquals(listOf(clear, search, frame), items.drop(2))
        assertTrue(clear.gadget?.clearButton == true && clear.gadget?.clockSize == null)
        assertTrue(search.gadget?.searchBar == true && search.gadget?.clockSize == null)
        assertTrue(frame.isWidgetPlaceholder)
        assertEquals(upgraded, upgraded.upgradeBuiltIns())
    }

    @Test
    fun splitBackdropFinishesEarlyOnCloseAndReversesContinuously() {
        val close = DividerFade(.7f, 0f, closing = true)
        assertEquals(.7f, close.alpha(0), 0f)
        assertTrue(close.alpha(5) > 0f)
        assertEquals(0f, close.alpha(6), 0f)
        val resume = DividerFade(close.alpha(3), 1f, closing = false)
        assertEquals(close.alpha(3), resume.alpha(0), 0f)
        assertEquals(1f, resume.alpha(DividerFade.STEPS), 0f)
        assertTrue((0 until DividerFade.STEPS).all { resume.alpha(it) <= resume.alpha(it + 1) })
        val full = androidx.compose.ui.geometry.Rect(0f, 0f, 1200f, 2800f)
        val top = full.copy(bottom = 1390f)
        val bottom = full.copy(top = 1410f)
        val placement = SplitPlacement(WindowPose(600f, 950f, 600f, 1400f, 1400f / 600f, .03f, 1f), full)
        assertEquals(.5f, placement.scale, .0001f)
        assertEquals(250f, placement.screenY(top.top), 0f)
        assertEquals(955f, placement.screenY(bottom.top), 0f)
        assertEquals(1650f, placement.screenY(bottom.bottom), 0f)
        val corners = WindowCorners(72f, 74f, 80f, 78f)
        assertEquals(WindowCorners(72f, 74f, 0f, 0f), placement.radii(top, corners))
        assertEquals(WindowCorners(0f, 0f, 80f, 78f), placement.radii(bottom, corners))
        assertEquals(WindowCorners(72f, 0f, 0f, 78f), placement.radii(full.copy(right = 589f), corners))
    }

    @Test
    fun keyboardTaskSelectionFollowsIdentityAndGridDirection() {
        val ids = listOf(90, 81, 75, 24, 16)
        val last = TaskFocus(4).resolve(ids)
        val first = last.move(android.view.KeyEvent.KEYCODE_TAB, false, ids.size, 3, false)
        assertEquals(0, first.index)
        assertEquals(4, first.move(android.view.KeyEvent.KEYCODE_TAB, true, ids.size, 3, false).index)
        val down = first.move(android.view.KeyEvent.KEYCODE_DPAD_DOWN, false, ids.size, 3, false)
        assertEquals(3, down.index)
        val rtl = down.move(android.view.KeyEvent.KEYCODE_DPAD_LEFT, false, ids.size, 3, true).resolve(ids)
        assertEquals(16, rtl.taskId)
        assertEquals(2, rtl.resolve(listOf(37, 72, 16, 52)).index)
        assertEquals(37, rtl.resolve(listOf(37)).taskId)
        val left = first.move(android.view.KeyEvent.KEYCODE_DPAD_LEFT, false, ids.size, 1, false, padGrid = true)
        assertEquals(2, left.index)
        assertEquals(3, left.move(android.view.KeyEvent.KEYCODE_DPAD_DOWN, false, ids.size, 1, false, true).index)
        assertEquals(4, left.move(android.view.KeyEvent.KEYCODE_DPAD_RIGHT, false, ids.size, 1, true, true).index)
        assertEquals(last, last.move(android.view.KeyEvent.KEYCODE_DPAD_DOWN, false, ids.size, 1, false, true))
        assertEquals("VoiceAssistantScreenRecognizer", NavTrigger.LONG_PRESS.defaultAction(false, 4))
        assertEquals("VoiceAssistantVoiceInput", NavTrigger.LONG_PRESS.defaultAction(false, 5))
        assertEquals("launch_google_search", NavTrigger.LONG_PRESS.defaultAction(true, 6))
        assertEquals("VoiceAssistant", NavTrigger.DOUBLE_TAP.defaultAction(false, 5))
    }

    @Test
    fun marketIconsAndLinksRespectIndependentValidityWindows() {
        val rule = MarketIconEntry("1:4", "example.package", "icon.png", 10L, 80L, "example://start", 12L, 55L, 7L)
        assertFalse(rule.showsIcon(10L))
        assertTrue(rule.showsIcon(11L))
        assertFalse(rule.showsIcon(80L))
        assertFalse(rule.acceptsLink(12L, 10L))
        assertFalse(rule.acceptsLink(13L, 7L))
        assertTrue(rule.acceptsLink(13L, 8L))
        assertFalse(rule.acceptsLink(55L, 8L))
    }

    @Test
    fun suggestionsRespectReservedSlotsAndExcludeExistingIcons() {
        val available = ('a'..'o').map { it.toString() }.toSet()
        val excluded = setOf("d", "a")
        val data = DeliveryData(
            apps = listOf("a", "b", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k", "l").map { Suggestion(it) },
            placements = mapOf(8 to listOf(Suggestion("o")), 4 to listOf(Suggestion("missing"), Suggestion("i"))),
        )
        fun packages(data: DeliveryData, medium: Boolean) =
            data.recommendations(medium, available, excluded).map { it.packageName }
        assertEquals(listOf("b", "c", "i", "o"), packages(data, false))
        assertEquals(listOf("b", "c", "e", "i", "f", "g", "h", "o", "j", "k"), packages(data, true))
        val owner = Item(9, "Suggestions", type = 23, spanX = 4, spanY = 2)
        assertTrue(owner.isWidget && !owner.isShortcut)
        assertEquals(9, packages(data.copy(cards = listOf(owner)), true).size)
    }

    @Test
    fun stackedWidgetsRetainTheirRealHostIdsWhenRotatedAndUnpacked() {
        val items = listOf(
            item(10, 0).copy(type = ItemType.WIDGET, spanX = 2, spanY = 2, widgetId = 21),
            item(11, 2).copy(type = ItemType.WIDGET, spanX = 2, spanY = 2, widgetId = 22),
            item(12, 0, 2).copy(type = ItemType.WIDGET, spanX = 2, spanY = 2, widgetId = 23)
        )
        val stacked = Workspace(phone, items = items).move(10, Cell(1, 2, 0)).move(12, Cell(1, 2, 0))
        val group = stacked.items.single { it.isStack }
        assertEquals(listOf(23, 21, 22), stacked.children(group.id).map { it.widgetId })
        val themes = Item(44, "Clock", type = ItemType.MAML, widgetId = 21, cell = Cell(1, 1, 4))
        val remapped = HomeState(stacked, savedLayouts = mapOf("drawer" to stacked.copy(items = stacked.items + themes)))
            .remapWidgets(mapOf(21 to 31, 22 to 32, 23 to 33))
        assertEquals(listOf(33, 31, 32), remapped.workspace.children(group.id).map { it.widgetId })
        assertEquals(21, remapped.savedLayouts.getValue("drawer").items.single { it.id == 44L }.widgetId)
        assertFalse(remapped.ownsWidget(21))
        assertTrue(remapped.ownsWidget(31))
        val rows = stacked.items.encodeStackRows()
        val cards = rows.filter { it.attributes["extendContainer"] == group.id.toString() }
        assertEquals(3, cards.size)
        assertTrue(cards.all { it.cell == group.cell })
        assertEquals(listOf("2", "1", "0"), cards.map { it.attributes["sortMode"] })
        val restored = stacked.copy(items = rows.reversed().decodeStackRows()).arrange()
        assertEquals(stacked.children(group.id), restored.children(group.id))
        val selected = HomeState(stacked).selectStackWidget(group.id, 10)
        assertEquals(10L, selected.stackTop(group.id)?.id)
        val reordered = stacked.reorderStack(group.id, 12, 2)
        assertEquals(listOf(10L, 11L, 12L), reordered.children(group.id).map { it.id })
        val extracted = reordered.moveOut(10, group.cell.screen)
        assertTrue(extracted.items.single { it.id == 10L }.onDesktop)
        val cleared = selected.copy(workspace = extracted).clearMissingStackSelections()
        assertEquals(11L, cleared.stackTop(group.id)?.id)
        assertTrue(cleared.preferences.keys.none { it.startsWith("widget_stack_top_id_") })
        val edited = cleared.copy(preferences = cleared.preferences + (Preference.MEMORY to "true"))
        val undo = edited.restoreOrganization(selected)
        assertEquals(10L, undo.stackTop(group.id)?.id)
        assertTrue(undo.enabled(Preference.MEMORY))
        assertEquals(stacked, undo.workspace)
        val inserted = extracted.addToStack(group.id, items.first().copy(widgetId = 40))
        assertEquals(listOf(40, 22, 23), inserted.children(group.id).map { it.widgetId })
        assertSame(inserted, inserted.addToStack(group.id, items.first().copy(widgetId = 40)))
        assertConsistent(inserted)
        val rotated = stacked.rotateStack(group.id, 1)
        assertEquals(listOf(21, 22, 23), rotated.children(group.id).map { it.widgetId })
        assertConsistent(rotated)
        val one = rotated.removeStackMember(group.id, 10).removeStackMember(group.id, 11)
        assertEquals(23, one.children(group.id).single().widgetId)
        assertSame(one, one.removeStackMember(group.id, 11))
        val collapsed = one.finishStackEdit(group.id)
        assertEquals(group.cell, collapsed.items.single().cell)
        assertEquals(23, collapsed.items.single().widgetId)
        assertSame(collapsed, collapsed.finishStackEdit(group.id))
        val exposed = rotated.remove(setOf(10L, 11L), false)
        assertEquals(23, exposed.items.single().widgetId)
        val unpacked = rotated.unpack(group.id)
        assertEquals(setOf(21, 22, 23), unpacked.items.mapTo(hashSetOf()) { it.widgetId })
        assertConsistent(unpacked)
    }

    @Test
    fun replacementWidgetFollowsItsRowAndProfileAcrossModeChanges() {
        val old = item(8, 2, 3).copy(type = ItemType.WIDGET, widgetId = 11, provider = "pkg/.Game",
            attributes = mapOf("originWidgetId" to "11"))
        val native = old.copy(widgetId = 23, cell = Cell(1, 0, 0))
        val active = Workspace(phone, items = listOf(old))
        val bound = setOf(21, 22, 23)
        for (other in listOf(native.copy(id = 9), native.copy(profile = 10), native.copy(provider = "other/.Game"),
            native.copy(attributes = emptyMap()), native.copy(widgetId = 41))) {
            assertSame(active, active.restoreWidgetBindings(bound, listOf(other)))
        }
        val repaired = active.restoreWidgetBindings(bound, listOf(native, native.copy(id = 13, widgetId = 22)))
        assertEquals(old.copy(widgetId = 23), repaired.items.single())
        assertSame(repaired, repaired.restoreWidgetBindings(bound, listOf(native)))
    }

    @Test
    fun invalidOptionsAreRejectedAndSimpleModeRestoresThePreviousGrid() {
        val before = HomeState(Workspace(phone))
        assertNull(before.setting(Preference.GRID, "4x999"))
        assertNull(before.setting(Preference.LOCK, "yes"))
        assertNull(before.setting(Preference.SCALE, "NaN"))
        assertNull(before.setting("invalid", ""))
        val simple = before.setting(Preference.MODE, "elderlyMan")!!
        assertEquals(Grid(3, 5), simple.workspace.grid)
        val calls = requireNotNull(simple.workspace.quickCallPage)
        assertEquals(calls, simple.workspace.screens.first())
        assertNotEquals(calls, simple.workspace.defaultScreen)
        assertEquals(Cell(calls, 0, 1), simple.workspace.quickCallSlot())
        val newApp = simple.workspace.add(item(6, 0), calls)
        assertFalse(newApp.items.any { it.cell.screen == calls })
        assertConsistent(newApp)
        assertEquals(phone, simple.setting(Preference.MODE, "desktop")!!.workspace.grid)
        assertEquals(Grid(5, 8), Grid.parse("5×8"))
    }

    @Test
    fun switchingModesKeepsPlacementAndWidgetOwnershipIndependent() {
        val calendar = item(7, 2, 5).copy(type = ItemType.WIDGET, widgetId = 26, spanX = 2, spanY = 2)
        val main = HomeState(Workspace(phone, items = listOf(item(1, 3, 2), calendar)))
        val drawer = requireNotNull(main.setting(Preference.MODE, "drawer"))
        val changed = drawer.copy(workspace = drawer.workspace.remove(setOf(7L), false))
        assertTrue(changed.ownsWidget(26))
        val simple = requireNotNull(changed.setting(Preference.MODE, "elderlyMan"))
        val returned = requireNotNull(simple.setting(Preference.MODE, "desktop"))
        assertEquals(main.workspace, returned.workspace)
        assertEquals(changed.workspace, returned.setting(Preference.MODE, "drawer")?.workspace)
    }

    @Test
    fun transferReadsRowsBeforeColumnsAndIgnoresUnknownFields() {
        val bytes = message {
            writeByteArray(1, message {
                writeInt32(1, 42)
                writeInt32(2, 4)
                writeInt32(3, 7)
                writeByteArray(4, message {
                    writeInt32(1, 11)
                    writeInt32(2, 6)
                    writeInt32(3, 3)
                    writeByteArray(4, message {
                        writeByteArray(1, message { writeString(1, "android.settings") })
                    })
                })
            })
            writeString(91, "future field")
        }
        val data = LayoutTransfer.parse(bytes)
        assertEquals(phone, data.grid)
        assertEquals(Cell(1, 3, 6), data.entries.single().cell)
        assertEquals(listOf("android.settings"), data.entries.single().packages)
    }

    @Test
    fun widgetLocalesPreferRegionalStringsBeforeLanguageFallback() {
        val simplified = Locale.forLanguageTag("zh-Hans-CN")
        val traditional = Locale.forLanguageTag("zh-Hant-TW")
        assertEquals(listOf(simplified, Locale.CHINA, Locale.CHINESE), simplified.mamlLocales())
        assertEquals(listOf(traditional, Locale.TAIWAN, Locale.CHINESE), traditional.mamlLocales())
        assertEquals(listOf(Locale.US, Locale.ENGLISH), Locale.US.mamlLocales())
        assertEquals(listOf(Locale.JAPANESE), Locale.JAPANESE.mamlLocales())
    }

    @Test
    fun themeExpressionsResolveColorsArraysAndArithmetic() {
        val inputs = mapOf("view_width" to 440, "hour" to 6, "light" to 1,
            "days" to listOf("Su", "Mo", "Tu"), "index" to 1)
        fun value(expression: String) = MamlExpression(expression, inputs).evaluate()
        assertEquals("#000000", value("ifelse(#light,'#000000','#ffffff')"))
        assertEquals(250.0, value("#view_width / 2 + 5 * #hour"))
        assertEquals("Mo", value("@days[#index]"))
        assertEquals("Mo", value("\$\$days[#index]"))
        assertEquals("", value("\$missing"))
        assertEquals("assets/bg_1.png", value("'assets/bg_' + #index + '.png'"))
        assertEquals(1.0, value("#hour }= 5 ** #hour { 18"))
        assertEquals(-1.0, value("argb(255,255,255,255)"))
        assertEquals("13", value("substr('12:13',3,2)"))
        assertEquals("Wind 3", value("strReplaceAll('Wind SLOT_VAL','SLOT_VAL',3)"))
        assertEquals(listOf(1.0, 7.0, "x,y"),
            MamlExpression("#index,ifelse(#light,7,9),'x,y'", inputs).evaluateList())
        val track = listOf(Keyframe(0, 0f, "QuartEaseOut"), Keyframe(1000, 100f), Keyframe(2000, 0f))
        assertEquals(93.75f, interpolate(track, 500, false), .01f)
        assertEquals(50f, interpolate(track, 1500, false), .01f)
        assertEquals(93.75f, interpolate(track, 2500, true), .01f)
        assertEquals(0f, interpolate(track, 2500, false), .01f)
        assertThrows(IllegalArgumentException::class.java) { value("(".repeat(100)) }
    }

    @Test
    fun pausedAndInstallingPlaceholdersKeepTheirLastProgress() {
        val started = InstallProgress.next(null, 42, "Sample", "store")
        val paused = InstallProgress.next(started, -3, null, null)
        assertEquals(InstallProgress(-3, 42, "Sample", "store"), paused)
        val resumed = InstallProgress.next(paused, -2, null, "store")
        assertEquals(42, resumed?.percent)
        val downloaded = InstallProgress.next(resumed, 100, null, "store")
        assertEquals(100, downloaded?.percent)
        val installing = InstallProgress.next(downloaded, -4, null, null)
        assertEquals(100, installing?.percent)
        assertNull(InstallProgress.next(installing, -5, null, null))
        assertNull(InstallProgress.next(paused, -100, null, null))
    }

    @Test
    fun consecutiveSwitchesSurviveTaskReorderingAndExpire() {
        val history = SwitchHistory()
        history.begin(listOf(7, 6, 5), fromHome = true, now = 9000)
        assertNull(history.neighbor(rightward = false))
        assertEquals(7, history.neighbor(rightward = true))
        history.switched(7, 9500)
        history.begin(listOf(7, 6, 5), fromHome = false, now = 10000)
        assertEquals(6, history.neighbor(rightward = true))
        history.switched(6, 10500)
        history.begin(listOf(6, 7, 5), fromHome = false, now = 11000)
        assertEquals(7, history.neighbor(rightward = false))
        assertEquals(5, history.neighbor(rightward = true))
        history.begin(listOf(6, 7), fromHome = false, now = 12000)
        assertNull(history.neighbor(rightward = true))
        history.begin(listOf(6, 7), fromHome = false, now = 20000)
        assertNull(history.neighbor(rightward = false))
        assertEquals(7, history.neighbor(rightward = true))
    }

    @Test
    fun openingDragAndReverseKeepTheAppliedFrameAndVelocity() {
        val small = WindowPose(756f, 1868f, 186f, 186f, 1f, .18856f, 0f)
        val corners = WindowCorners(130f, 130f, 50f, 50f)
        val large = WindowPose(612f, 1456f, 1224f, 2912f, 2912f / 1224f,
            corners * (1f / kotlin.math.hypot(1224f, 2912f)), 1f)
        val incoming = WindowSample(small, 0f)
        val opening = TransitionMotion(true, .64f)
        val closing = TransitionMotion(false, .64f)
        for (time in listOf(.016f, .055f, .095f, .16f, .30f)) {
            val pose = opening.travel(time, incoming, large)
            val previous = opening.travel(time - .008f, incoming, large)
            val interrupted = WindowSample(pose, opening.shade(time, incoming), pose.velocity(previous, .008f))
            assertEquals(pose, closing.travel(0f, interrupted, small))
            assertEquals(small, closing.travel(closing.duration, interrupted, small))
            val next = closing.travel(.0001f, interrupted, small)
            assertTrue(kotlin.math.abs(next.width - pose.width) < 1f)
            assertTrue(next.width >= pose.width - .001f)
            val follower = SpringMotion(.92, .134)
            val target = large.copy(width = 880f, height = 2093.6f)
            assertEquals(interrupted, follower.follow(0f, interrupted, target))
            val first = follower.follow(.008f, interrupted, target)
            val split = follower.follow(.008f, first, target)
            val once = follower.follow(.016f, interrupted, target)
            assertEquals(once.pose.x, split.pose.x, .001f)
            assertEquals(once.pose.height, split.pose.height, .001f)
            assertEquals(once.velocity.height, split.velocity.height, .01f)
        }
        val params = surfaceParameters(incoming, large, 186, true, 1f)
        assertEquals(170, params.size)
        // The compositor's tileType follows the large-icon flag in the V3 constants.
        val tileType = 16 * 9 + 11 * 2 + 1
        assertEquals(2f, params[tileType], 0f)
        val widget = surfaceParameters(incoming, large, 372, true, 1f, height = 186, widget = true)
        assertEquals(0f, widget[tileType], 0f)
        assertEquals(large.cornerRatios.topLeft, params[8 * 9 + 2], .00001f)
        assertEquals(large.cornerRatios.bottomRight, params[12 * 9 + 2], .00001f)
        assertEquals(130f, large.corners.topLeft, .001f)
        assertEquals(50f, large.corners.bottomLeft, .001f)
        assertEquals(0f, windowOpacity(.2f), .0001f)
        assertEquals(.5f, windowOpacity(.3f), .0001f)
        assertEquals(1f, windowOpacity(.4f), .0001f)
    }

    @Test
    fun rotatingFlightsPreserveIconPositionAndVelocityAcrossTaskRoots() {
        val widget = WindowPose(220f, 1440f, 400f, 200f, .5f, .08f, 0f)
        val speed = WindowPose.ZERO.copy(x = 21f, y = -18f, width = 4f, height = 2f, ratio = 3f, rotation = 27f)
        val start = WindowSample(widget, .3f, speed)
        for (direction in intArrayOf(1, -1)) {
            val entry = WindowRotation(direction, false, 1080, 2400)
            val launch = entry.toDisplay(start)
            assertEquals(widget.x, launch.pose.x)
            assertEquals(widget.height, launch.pose.width)
            assertEquals(2f, launch.pose.ratio)
            assertEquals(-90f * direction, launch.pose.rotation)
            assertEquals(start, entry.toHome(launch))

            val exit = WindowRotation(direction, true, 2400, 1080)
            val target = exit.toDisplay(start)
            assertEquals(if (direction == 1) 1440f else 960f, target.pose.x)
            assertEquals(if (direction == 1) 860f else 220f, target.pose.y)
            assertEquals(-21f * direction, target.velocity.y)
            assertEquals(Offset(-14f * direction, -85f * direction), exit.offset(Offset(85f, -14f)))
            assertEquals(start, exit.toHome(target))
            val card = exit.taskCard(widget)
            assertEquals(0f, card.rotation)
            assertEquals(widget.height, card.width)
            assertEquals(widget.width, card.height)
            val bounds = exit.overviewBounds(androidx.compose.ui.geometry.Rect(20f, 1340f, 420f, 1540f))
            assertEquals(target.pose.x, bounds.center.x)
            assertEquals(target.pose.y, bounds.center.y)
            assertEquals(card.width, bounds.width)
            assertEquals(card.height, bounds.height)

            val full = WindowPose(540f, 1200f, 1080f, 2400f, 2400f / 1080f, .04f, 1f)
            val opening = TransitionMotion(true, .6f)
            val pose = opening.travel(.09f, launch, full)
            assertTrue(pose.rotation * direction in -89f..-1f)
            val closing = TransitionMotion(false, .6f)
            assertEquals(pose, closing.travel(0f, WindowSample(pose, .4f), launch.pose))
            assertEquals(launch.pose, closing.travel(closing.duration, WindowSample(pose, .4f), launch.pose))
        }
        val landscape = RecentLayout("stack", 2912f, 1224f, 3.1125f)
        val depth = landscape.depth(0f, landscape.firstPage(false, 5).toFloat(), 5)
        val left = (landscape.width - landscape.cardWidth * landscape.magnification(depth)) / 2f +
            landscape.shift(0f, 1f, depth)
        assertEquals(2321f, left, 2f)
    }

    @Test
    fun wallpaperReversalsCarryMomentumAcrossFrameRates() {
        fun replay(fps: Int): WallpaperSpring {
            val spring = WallpaperSpring()
            for (target in listOf(.3f, .44f, 1f, .3f, 1f)) {
                val position = spring.position
                val velocity = spring.velocity
                spring.aim(target, following = target == .44f)
                assertEquals(position, spring.position)
                assertEquals(velocity, spring.velocity)
                repeat(fps / 10) {
                    val old = spring.position
                    spring.advance(1f / fps)
                    assertTrue(spring.position in 0f..1f)
                    assertTrue(kotlin.math.abs(spring.position - old) < .08f)
                }
            }
            return spring
        }
        assertEquals(.4f, wallpaperPivotY(fullScreenAod = true, alwaysOn = true))
        assertEquals(.5f, wallpaperPivotY(fullScreenAod = false, alwaysOn = true))
        assertEquals(.5f, wallpaperPivotY(fullScreenAod = true, alwaysOn = false))
        assertEquals(1.197f, wallpaperTarget(1.05f, .30f, ios = false), .00001f)
        assertEquals(1.113f, wallpaperTarget(1.05f, .70f, ios = false), .00001f)
        assertEquals(1.05f, wallpaperTarget(1.05f, .30f, ios = true))
        assertEquals(.75f, wallpaperZoom(1.05f, 1f), .00001f)
        assertEquals(.3f, wallpaperZoom(1f, .3f))
        assertEquals(0f, wallpaperZoom(1.2f, .3f))
        val slow = replay(60)
        val fast = replay(120)
        assertEquals(slow.position, fast.position, .0002f)
        assertEquals(slow.velocity, fast.velocity, .0002f)
        slow.reset()
        slow.advance(.1f)
        assertTrue(slow.settled)
        assertEquals(1f, slow.position)
        assertEquals(0f, slow.velocity)
        slow.aim(.3f)
        slow.advance(.1f)
        assertTrue(slow.position < 1f)
        repeat(240) { fast.advance(1f / 120) }
        assertTrue(fast.settled)
        assertEquals(1f, fast.position)
    }

    @Test
    fun heldCardTargetsAndPageFlicksRespectTheirBoundaries() {
        assertEquals(DockSide.SPLIT, dockSide(164f, 363f, 1224f, 2912f, null))
        assertEquals(DockSide.MINI, dockSide(1039f, 358f, 1224f, 2912f, null))
        assertNull(dockSide(611f, 210f, 1224f, 2912f, null))
        assertNull(dockSide(105f, 1977f, 1224f, 2912f, DockSide.SPLIT))
        assertEquals(DockSide.MINI, dockSide(730f, 476f, 1224f, 2912f, DockSide.MINI))
        assertEquals(2, dragPageTarget(1, 1.19f, 620f, 1, 4))
        assertEquals(1, dragPageTarget(1, 1.19f, -600f, 1, 4))
        assertEquals(3, dragPageTarget(2, 2.76f, 310f, 1, 4))
        assertEquals(4, dragPageTarget(4, 4f, 1040f, 1, 4))
    }

    @Test
    fun pinchingShowsAndReversesTheEditPanelBeforeRelease() {
        val screen = androidx.compose.ui.unit.IntSize(1224, 2912)
        val metrics = Geometry(screen, 3.25f, 146, 65, HomeState(Workspace(phone)), unit = 3.1125f)
        val zoom = EditZoom()
        zoom.follow(dampedPinchScale(865f / 924f), metrics)
        assertFalse(zoom.preview)
        zoom.follow(metrics.editScale, metrics)
        assertTrue(zoom.preview)
        assertEquals(.95f, zoom.scale, .0001f)
        assertEquals(.5f, zoom.followProgress, .0001f)
        zoom.follow(dampedPinchScale(326f / 924f), metrics)
        assertEquals(.8566f, zoom.scale, .0002f)
        assertEquals(1f, zoom.followProgress)
        assertTrue(editProjection(1224f, 30f) < editProjection(2272f, 30f))
        zoom.follow(dampedPinchScale(895f / 924f), metrics)
        assertFalse(zoom.preview)
        val handoff = zoom.scale
        val shift = zoom.shift
        val shade = zoom.shade
        zoom.release()
        assertEquals(handoff, zoom.scale)
        zoom.follow(1f, metrics)
        assertEquals(handoff, zoom.scale)
        assertEquals(shift, zoom.shift)
        assertEquals(shade, zoom.shade)
        zoom.follow(dampedPinchScale(326f / 924f), metrics)
        assertEquals(.8566f, zoom.scale, .0002f)
    }

    @Test
    fun openingAnotherTaskRetainsTheClosingIconInDesktopCoordinates() {
        val workspace = WorkspaceSpring(1f, fromTask = false)
        workspace.aim(away = false)
        workspace.advance(.15f)
        val scale = workspace.scale
        val v = workspace.scaleVelocity
        val blur = workspace.blur
        val blurRate = workspace.blurVelocity
        assertTrue(scale in .85f..1f && v > 0f)
        assertTrue(blur in 0f..1f && blurRate < 0f)
        val source = WindowSample(
            WindowPose(788f, 1420f, 427f, 637f, 637f / 427f, .15f, .3f), blur,
            WindowPose.ZERO.copy(x = 1340f, y = 1650f, width = -910f, height = -1760f),
        )
        val local = source.scaledAround(540f, 1200f, 1f / scale, -v / (scale * scale))
        val projected = local.scaledAround(540f, 1200f, scale, v)
        assertEquals(source.pose.x, projected.pose.x, .001f)
        assertEquals(source.pose.height, projected.pose.height, .001f)
        assertEquals(source.velocity.x, projected.velocity.x, .001f)
        assertEquals(source.velocity.height, projected.velocity.height, .001f)
        workspace.aim(away = true)
        assertEquals(scale, workspace.scale)
        assertEquals(v, workspace.scaleVelocity)
        assertEquals(blur, workspace.blur)
        assertEquals(blurRate, workspace.blurVelocity)
        workspace.advance(.001f)
        assertTrue(workspace.scale > scale)
        assertTrue(workspace.blur < blur)
        workspace.advance(.5f)
        assertTrue(workspace.scale < scale)
        assertTrue(workspace.blur > blur)
        assertTrue(local.scaledAround(540f, 1200f, workspace.scale, workspace.scaleVelocity).pose.width < source.pose.width)
    }

    @Test
    fun legacyWaterfallCropsOnlyTheLeadingPreviewAndAdvancesItsLane() {
        val layout = RecentLayout("vertical", 1080f, 2400f, 3f, legacyWaterfall = true)
        val normal = RecentLayout("vertical", 1080f, 2400f, 3f)
        assertEquals(layout.width / 2, layout.gridStart(1) + layout.cardWidth / 2, .001f)
        assertEquals(normal.gap, layout.gridStart(2), .001f)
        val short = (layout.cardHeight * .73f).toInt().toFloat()
        val cut = layout.cardHeight - short
        assertEquals(short, layout.previewHeight(0, 2), .001f)
        assertEquals(layout.cardHeight, layout.previewHeight(0, 1), .001f)
        assertEquals(layout.cardHeight, layout.previewHeight(1, 6), .001f)
        assertEquals(layout.top(6), layout.verticalCenterY(0, 6) - (short + layout.header) / 2, .001f)
        for (index in 2..7) {
            val shift = if (index % 2 == 0) cut else 0f
            assertEquals(normal.verticalCenterY(index, 8) - shift, layout.verticalCenterY(index, 8), .001f)
        }
        assertEquals(0f, normal.waterfallInset(6), 0f)
        assertEquals(0f, RecentLayout("vertical", 2400f, 1080f, 3f, legacyWaterfall = true).waterfallInset(6), 0f)
        assertEquals(0f, RecentLayout("horizontal", 1080f, 2400f, 3f, legacyWaterfall = true).waterfallInset(6), 0f)
    }

    @Test
    fun overviewUsesTheSameCardFramesForHomeAndRunningTaskGestures() {
        val stack = RecentLayout("stack", 1224f, 2912f, 3.1125f)
        val horizontal = RecentLayout("horizontal", stack.width, stack.height, stack.unit)
        val vertical = RecentLayout("vertical", stack.width, stack.height, stack.unit)
        val ids = listOf(51, 42, 33, 24)
        assertEquals(1, stackOriginShift(ids, ids.drop(1), 1f))
        assertEquals(0, stackOriginShift(ids, ids - 42, 1f))
        assertEquals(0, stackOriginShift(ids, ids - 33, 1f))
        assertEquals(-1, stackOriginShift(ids.drop(1), ids, 0f))
        assertEquals(2, stackOriginShift(ids, ids.drop(2), 2.2f))

        fun left(layout: RecentLayout, index: Float, page: Float): Float {
            val depth = layout.depth(index, page, 6)
            val width = layout.cardWidth * layout.magnification(depth)
            return (layout.width - width) / 2 + layout.shift(index, page, depth)
        }

        for (layout in listOf(stack, horizontal)) {
            assertEquals(0, layout.firstPage(true, 6))
            assertEquals(0, layout.firstPage(false, 1))
            assertEquals(1, layout.firstPage(false, 6))
        }
        assertEquals(199f, left(stack, 0f, 0f), 1f)
        assertEquals(37f, left(stack, 1f, 0f), 1f)
        assertEquals(808f, left(stack, 0f, 1f), 1f)
        assertEquals(243f, left(stack, 1f, 1f), 1f)
        assertEquals(279f, left(horizontal, 0f, 0f), 1f)
        assertEquals(992f, left(horizontal, 0f, 1f), 1f)
        // The exit scale can pull a preloaded card across either edge of the viewport.
        for (layout in listOf(stack, horizontal)) {
            val edge = (layout.width + layout.cardWidth) / 2f
            assertTrue(layout.deckCardVisible(edge - 1f, 1f, 1f))
            val preload = edge + 40f + if (layout.stack) 18f * layout.unit else 0f
            assertFalse(layout.deckCardVisible(preload, 1f, 1f))
            assertFalse(layout.deckCardVisible(-preload, 1f, 1f))
            assertTrue(layout.deckCardVisible(preload * .92f, .92f, 1f))
        }
        assertEquals(665f, horizontal.centerY - (horizontal.cardHeight + horizontal.header) / 2, 1f)
        assertEquals(0, vertical.firstPage(false, 6))
        assertEquals(54f, vertical.gap, 1f)
        assertEquals(887f, vertical.top(6), 1f)
        assertEquals(2382f, vertical.top(6) + vertical.cardHeight + vertical.header + vertical.rowGap, 1f)
        assertTrue(vertical.top(2) > vertical.top(3))
        val slow = stack.dragPage(0f, 452f, 1058f, 8)
        assertEquals(1f, RecentFling(stack, slow, 0f, 8).target)
        val fast = stack.dragPage(0f, 465f, 949f, 8)
        val motion = RecentFling(stack, fast, 2272f, 8)
        assertEquals(2f, motion.target)
        assertEquals(fast, motion.position(0f))
        assertTrue(motion.position(.125f) in fast..motion.target)
        assertEquals(motion.target, motion.position(motion.duration))
        val flat = horizontal.dragPage(0f, 465f, 949f, 8)
        assertEquals(1f, RecentFling(horizontal, flat, 2272f, 8).target)
        assertEquals(0f, RecentFling(stack, -.22f, -2490f, 8).target)
        assertEquals(2f, RecentFling(stack, 1.93f, 8900f, 2).target)
        val keys = RecentLayout("stack", stack.width, stack.height, stack.unit, buttons = true)
        assertEquals(211f, left(keys, 0f, 0f), 1f)
        assertEquals(49f, left(keys, 1f, 0f), 1f)
        assertEquals(821f, left(keys, 0f, 1f), 1f)
        assertEquals(1412f, keys.centerY, 1f)
        val wide = RecentLayout("vertical", 2560f, 1600f, 2f)
        assertEquals(3, wide.columns)
        assertEquals(wide.width, wide.gap * 4 + wide.cardWidth * 3, .001f)

        val portrait = PadTaskGrid(2272f, 3408f, 2.85f, 82, 40, single = false)
        assertEquals(1525f, portrait.left(0), 1f)
        assertEquals(531f, portrait.imageTop(0), 1f)
        assertEquals(1741f, portrait.imageTop(1), 1f)
        assertEquals(807f, portrait.left(2), 1f)
        val landscape = PadTaskGrid(3408f, 2272f, 2.85f, 82, 40, single = false)
        assertEquals(2401f, landscape.left(0), 1f)
        assertEquals(417f, landscape.imageTop(0), 1f)
        assertEquals(1201f, landscape.imageTop(1), 1f)
        val keysPad = PadTaskGrid(2272f, 3408f, 2.85f, 82, 118, single = false)
        assertEquals(520f, keysPad.imageTop(0), 1f)
        val single = PadTaskGrid(2272f, 3408f, 2.85f, 82, 40, single = true)
        assertEquals(1089f, single.imageTop(0), 1f)
        assertEquals(1136f, single.left(0) + single.cardWidth / 2, .01f)
    }

    @Test
    fun cornersFollowTheCurrentDisplayResolutionAndRotation() {
        val corners = WindowCorners(96f, 104f, 88f, 80f)
        assertEquals(corners, panelCorners(corners, 0, 1080, 2340, 1080, 2340))
        assertEquals(WindowCorners(78f, 66f, 60f, 72f), panelCorners(corners, 1, 1080, 2400, 1440, 3200))
        assertEquals(WindowCorners(88f, 80f, 96f, 104f), panelCorners(corners, 2, 2560, 1600, 2560, 1600))
        assertEquals(WindowCorners(80f, 96f, 104f, 88f), panelCorners(corners, 3, 884, 1152, 884, 1152))
        val square = WindowCorners(0f)
        assertEquals(square, panelCorners(square, 1, 720, 720, 720, 720))
        val panel = WindowCorners(134f)
        assertEquals(panel, panelCorners(panel, 0, 1224, 2912, 1224, 2912))
        assertFalse(systemShadeVisible(268566528L))
        assertTrue(systemShadeVisible(1152921504875282432L))
        assertTrue(systemShadeVisible(2305843010555871236L))
    }

    @Test
    fun cornerResizingReversesInPlaceAndMovesTheNeighborBlock() {
        val origin = item(30, 0, 2).copy(type = ItemType.LARGE_FOLDER, spanX = 2, spanY = 2)
        val next = listOf(item(4, 2, 2), item(5, 3, 2), item(6, 2, 3), item(7, 3, 3))
        val members = (0..3).map { item(21L + it, 0).copy(cell = Cell(-1, it, 0, origin.id)) }
        val state = HomeState(Workspace(phone, items = next + origin + members))
        val size = androidx.compose.ui.unit.IntSize(1224, 2912)
        val geometry = Geometry(size, 3.25f, 146, 65, state, unit = 3.1125f)
        val gesture = CornerResize(origin, state, geometry)
        assertFalse(gesture.move(Offset(-110f, -110f)))
        assertTrue(gesture.move(Offset(-245f, -254f)))
        assertEquals(ItemType.FOLDER, gesture.preview.items.first { it.id == origin.id }.type)
        assertTrue(gesture.move(Offset.Zero))
        assertSame(state.workspace, gesture.preview)
        assertTrue(gesture.move(Offset(501f, 11f)))
        val widened = gesture.commit(state).workspace
        assertEquals(ItemType.FOLDER_4X2_10, widened.items.first { it.id == origin.id }.type)
        assertEquals(members, widened.children(origin.id))
        for (row in next) {
            assertEquals(row.cell.copy(y = row.cell.y + 2), widened.items.first { it.id == row.id }.cell)
        }
        val locked = state.setting(Preference.LOCK, "true")!!
        assertSame(locked, gesture.commit(locked))
        val moved = state.copy(workspace = state.workspace.move(30, Cell(1, 0, 4)))
        assertSame(moved, gesture.commit(moved))
        assertConsistent(widened)
    }

    @Test
    fun recentCardsFilterTheTopAndBaseIndependentlyBeforeForcingTheGestureSource() {
        val search = "com.android.quicksearchbox.SearchActivity"
        val homeSettings = "com.miui.home.settings.MiuiHomeSettingActivity"
        with(RecentCardPolicy) {
            assertTrue(hideFreeform(5, stack = true, split = false))
            assertFalse(hideFreeform(5, stack = false, split = false))
            assertFalse(hideFreeform(5, stack = true, split = true))
            assertFalse(hideFreeform(1, stack = true, split = false))
            assertTrue(smallWindowPreview(1, 5))
            assertFalse(smallWindowPreview(6, 5))
            assertFalse(smallWindowPreview(5, 1))
            assertEquals(.707107f, smallWindowScale(400, 800, 400, 800), .00001f)
            assertEquals(.36f, smallWindowScale(400, 800, 1000, 250), .00001f)
            assertFalse(acceptsActivity(search, null, tablet = false, simple = false, split = false))
            assertTrue(acceptsActivity(search, null, tablet = true, simple = false, split = false))
            assertTrue(acceptsActivity(search, null, tablet = false, simple = false, split = true))
            assertTrue(acceptsActivity(homeSettings, null, tablet = false, simple = false, split = false))
            assertFalse(acceptsActivity(homeSettings, null, tablet = false, simple = true, split = true))
            assertFalse(acceptsBase("com.android.intentresolver", "ChooserActivity"))
            assertFalse(acceptsBase("com.miui.home", "com.miui.home.launcher.Launcher"))
            assertFalse(acceptsBase("com.miui.securitycenter", "com.miui.applicationlock.AppLockActivity"))
            assertTrue(acceptsBase("com.miui.securitycenter", "com.miui.securityscan.MainEntryActivity"))
            assertTrue(excluded(7, null, 0, null, "com.miui.home"))
            assertFalse(excluded(7, 7, 0, null, "com.miui.home"))
            assertTrue(excluded(7, 9, 0x00800000, null, null))
            assertFalse(excluded(7, 7, 0x00800000, null, null))
        }
    }

    @Test
    fun unlockProjectsOnlyTheActiveCellsWithTheNavigationInsetAndSharedDepth() {
        val display = androidx.compose.ui.unit.IntSize(1224, 2912)
        val state = HomeState(Workspace(phone))
        val clock = item(1, 0).copy(type = ItemType.MAML, spanX = 4, spanY = 2)
        val folder = item(2, 2, 3).copy(type = ItemType.LARGE_FOLDER, spanX = 2, spanY = 2)
        val dock = List(4) { item(10L + it, it).copy(cell = Cell(0, it, 0, HOTSEAT)) }
        fun scene(nav: Int, hidden: Boolean = false): UnlockProjection {
            val geometry = Geometry(display, 3.25f, 146, nav, state, unit = 3.1125f, lineHidden = hidden)
            return UnlockProjection(geometry, listOf(clock, folder, item(3, 1, 5)) + dock, false, false, false)
        }
        val camera = scene(65)
        assertEquals(8, camera.size)
        assertEquals(Offset(612f, 949f), camera.pivot)
        assertEquals(353.33838f, camera.camera, .001f)
        assertEquals(533.9034f, camera.minimum, .001f)
        assertEquals(-241.90088f, camera.depth(clock.id), .001f)
        assertEquals(-430.8687f, camera.depth(folder.id), .002f)
        assertEquals(-1115.2928f, camera.depth(3), .002f)
        assertEquals(-2494.1282f, camera.depth(dock.first().id), 1f)
        assertEquals(625.6207f, scene(0, hidden = true).minimum, .002f)
        assertEquals(525.3868f, scene(153).minimum, .002f)
        assertTrue(camera.remaining(.58f) < 0f)
    }

    @Test
    fun widgetHostsReserveCaptionsAndUseTheCurrentGrid() {
        val screen = androidx.compose.ui.unit.IntSize(1224, 2912)
        val base = HomeState(Workspace(phone))
        val standard = item(4, 0).copy(type = ItemType.WIDGET)
        val provider = standard.copy(flags = MIUI_WIDGET_FLAG, spanX = 2, spanY = 2)
        fun grid(state: HomeState = base) = Geometry(screen, 3.25f, 146, 65, state, unit = 3.1125f)
        assertFalse(grid().showLabel(standard))
        assertTrue(grid().showLabel(provider))
        assertEquals(androidx.compose.ui.unit.IntSize(520, 844), grid().mamlViewport(498, 808))
        assertEquals(.991115f, grid().mamlScale(2, 3), .00001f)
        assertEquals(.998162f, grid().mamlScale(2, 2), .00001f)
        assertEquals(.997534f, grid().mamlScale(4, 2), .00001f)
        fun edges(layout: Geometry, widget: Item): List<Int> {
            val area = layout.slotBounds(widget, false)
            return listOf(area.left, area.top, area.right, area.bottom).map { it.toInt() }
        }
        assertEquals(listOf(76, 187, 287, 448), edges(grid(), standard))
        assertEquals(listOf(76, 220, 574, 717), edges(grid(), provider))
        val hidden = grid(base.setting(Preference.NO_WORD, "all")!!)
        assertFalse(hidden.showLabel(provider))
        assertEquals(listOf(76, 249, 574, 747), edges(hidden, provider))
        assertEquals(edges(grid(), standard), edges(hidden, standard))
        assertEquals(listOf(95, 238, 555, 699), edges(grid(base.setting(Preference.SCALE, ".52")!!), provider))
        assertEquals(listOf(70, 214, 580, 723), edges(grid(base.setting(Preference.SCALE, ".69")!!), provider))
        assertEquals(listOf(87, 196, 276, 436), edges(grid(base.setting(Preference.SEARCH, "1")!!), standard))
    }

    @Test
    fun shortcutAndFolderPressFollowTheSameScaleWhilePreviewTintSettlesSeparately() {
        val down = TargetBasedAnimation(shortcutPressSpring, Float.VectorConverter, 1f, shortcutPressedScale)
        val up = TargetBasedAnimation(shortcutPressSpring, Float.VectorConverter, shortcutPressedScale, 1f)
        val preview = TargetBasedAnimation(previewPressSpring, Float.VectorConverter, 0f, previewPressAlpha)
        assertEquals(.93409f, down.getValueFromNanos(100_000_000L), .0001f)
        assertEquals(.96591f, up.getValueFromNanos(100_000_000L), .0001f)
        assertEquals(.09940f, preview.getValueFromNanos(100_000_000L), .0001f)
        assertEquals(.9f, down.getValueFromNanos(down.durationNanos), 0f)
        assertEquals(1f, up.getValueFromNanos(up.durationNanos), 0f)
    }

    @Test
    fun folderPreviewKeepsItsSlotWhileTheGridAndGlassReverse() {
        val screen = androidx.compose.ui.unit.IntSize(1224, 2912)
        val metrics = Geometry(screen, 3.25f, 146, 65, HomeState(Workspace(phone)), unit = 3.1125f)
        fun placement(row: Int, count: Int, keyboard: Int = 0) =
            FolderLayout(metrics, metrics.unit, metrics.top + (row + .5f) * metrics.rowHeight, count, keyboard)
        assertEquals(786f, placement(0, 2).gridTop, 1f)
        assertEquals(1199f, placement(3, 5).gridTop, 1f)
        assertEquals(1367f, placement(6, 8).gridTop, 1f)
        assertEquals(placement(3, 13).gridTop, placement(6, 19).gridTop, .01f)
        assertEquals(718f, placement(3, 23).gridTop, 1f)
        val typing = placement(6, 2, 1200)
        assertTrue(typing.gridTop + typing.gridHeight <= screen.height - 1200f)
        val viewport = androidx.compose.ui.geometry.Rect(144f, 718f, 1080f, 2343f)
        fun slot(index: Int, scroll: Float = 0f, rtl: Boolean = false) =
            folderCellBounds(viewport, index, 3, 325f, 186f, scroll, rtl)
        assertEquals(Offset(300f, 811f), slot(0).center)
        assertEquals(Offset(612f, 811f), slot(1).center)
        assertEquals(Offset(924f, 811f), slot(0, rtl = true).center)
        assertEquals(slot(2), slot(8, scroll = 650f))
        assertEquals(186f, slot(12).width, 0f)
        val small = FolderSlots(ItemType.FOLDER, 186f, 186f, 11)
        assertEquals(9, small.visible)
        assertEquals(24.02f, small.icon(0).left, .01f)
        assertEquals(6.194f, small.icon(1).left - small.icon(0).right, .001f)
        val sheet = FolderSlots(ItemType.FOLDER, 243f, 243f, 11, iconSize = 186f)
        assertEquals(55.95f, sheet.icon(0).width, .01f)
        assertEquals(small.icon(0).left, 186f - small.icon(8).right, .001f)
        val pad = FolderSlots(ItemType.FOLDER, 195f, 195f, 20, 2.85f, tablet = true)
        assertEquals(16, pad.visible)
        assertEquals(33.6784f, pad.icon(0).width, .01f)
        assertEquals(pad.icon(0).left, pad.icon(4).left, .001f)
        assertEquals(pad.icon(0).top, 195f - pad.icon(15).bottom, .001f)
        val miniature = FolderSlots(ItemType.FOLDER, 52f, 52f, 9)
        assertEquals(2f, miniature.icon(1).left - miniature.icon(0).right, .001f)
        val padSize = androidx.compose.ui.unit.IntSize(2272, 3408)
        val padMetrics = Geometry(padSize, 2.5f, 82, 40, HomeState(Workspace(Grid(4, 6))), unit = 2.85f,
            padIcon = tabletIconPixels(400f, 10.2f, .65f))
        val center = padMetrics.top + padMetrics.rowHeight * 5.5f
        val tools = FolderLayout(padMetrics, padMetrics.unit, center, 11, 0)
        assertEquals(4, tools.columns)
        assertEquals(3, tools.rows)
        assertEquals(1562f, tools.gridWidth, 1f)
        assertEquals(1393f, tools.gridTop + tools.iconInset, 1f)
        assertEquals(2009f, FolderLayout(padMetrics, padMetrics.unit, center, 3, 0).gridTop + tools.iconInset, 1f)
        val padFolder = item(1, 3, 5).copy(type = ItemType.LARGE_FOLDER)
        assertFalse(padMetrics.showLabel(padFolder))
        assertEquals(357.75f, padMetrics.slotBounds(padFolder, false).width, .1f)
        val compact = padFolder.copy(type = ItemType.FOLDER)
        assertTrue(padMetrics.showLabel(compact))
        assertEquals(195f, padMetrics.slotBounds(compact, false).width, .1f)
        val large = FolderSlots(ItemType.LARGE_FOLDER, 480f, 480f, 23)
        assertEquals(listOf(0, 1, 3, 2, null), (0..4).map { large.previewIndex(it, 3) })
        val wide = FolderSlots(ItemType.WIDE_FOLDER, 480f, 180f, 12)
        assertEquals(listOf(0, 1, 2, null), (0..3).map { wide.previewIndex(it, 3) })
        // The prefetched row above the viewport cannot own a preview slot.
        assertNull(large.previewIndex(-3, 3))
        val ten = FolderSlots(55, 498f, 186f, 12)
        val eighteen = FolderSlots(56, 498f, 186f, 24)
        assertEquals(65.5f, ten.icon(0).width, .1f)
        assertEquals(42f, eighteen.icon(0).width, .1f)
        assertEquals(12, ten.visible)
        assertEquals(21, eighteen.visible)
        assertTrue(ten.direct(8) && !ten.direct(9))
        assertTrue(eighteen.direct(16) && !eighteen.direct(17))
        for (style in listOf(FolderStyle.Ten, FolderStyle.Eighteen)) {
            val extended = FolderSlots(style.type, 1020f, 476f, 32)
            assertEquals(style.columns * style.rows + 3, extended.visible)
            val icons = List(extended.visible) { extended.icon(it) }
            for ((index, icon) in icons.withIndex()) {
                assertTrue(icon.left >= 0 && icon.right <= 1020 && icon.top >= 0 && icon.bottom <= 476)
                assertTrue(icons.take(index).none { it.overlaps(icon) })
            }
        }
        val motion = FolderMotion()
        motion.retarget(true)
        motion.step(.116f)
        val leading = motion.position(0, 0)
        assertTrue(leading in .70f.. .76f)
        assertTrue(leading > motion.position(0, 1))
        assertTrue(motion.position(0, 1) > motion.position(4, 2))
        assertEquals(0f, motion.plateAlpha, .001f)
        assertTrue(motion.backdrop < leading)
        val title = motion.titleAlpha
        val extra = motion.extraAlpha(12, 0)
        val interrupted = FolderMotion()
        interrupted.retarget(true)
        interrupted.step(.116f)
        val follow = interrupted.predictiveClose()
        follow(.5f)
        assertEquals(leading * .5f, interrupted.titlePosition, .001f)
        assertEquals(motion.position(4, 2) * .5f, interrupted.position(4, 2), .001f)
        follow(0f)
        assertEquals(motion.backdrop, interrupted.backdrop, .001f)
        assertEquals(title, interrupted.titleAlpha, .001f)
        assertEquals(extra, interrupted.extraAlpha(12, 0), .001f)
        motion.retarget(false)
        assertEquals(title, motion.titleAlpha, .001f)
        assertEquals(extra, motion.extraAlpha(12, 0), .001f)
        assertEquals(leading, motion.position(0, 0))
        motion.step(.001f)
        assertTrue(motion.position(0, 0) >= leading)
        motion.step(.11f)
        assertEquals(0f, motion.titleAlpha, .001f)
        assertTrue(motion.plateAlpha > .4f)
        assertEquals(0f, motion.extraAlpha(12, 0), .001f)

        // Reaffirming the home target when the window retires preserves momentum.
        for (interruption in listOf(.06f, .15f, .26f)) {
            val workspace = WorkspaceSpring(1f, false)
            workspace.aim(away = false)
            workspace.advance(interruption)
            val scale = workspace.scale
            val blur = workspace.blur
            val velocity = workspace.scaleVelocity
            workspace.aim(away = false)
            assertEquals(scale, workspace.scale)
            assertEquals(velocity, workspace.scaleVelocity)
            assertEquals(blur, workspace.blur)
            assertFalse(workspace.settled)
            workspace.advance(1f / 120)
            assertTrue(workspace.scale > scale)
            assertTrue(workspace.blur < blur)
            repeat(180) { workspace.advance(1f / 120) }
            assertTrue(workspace.settled)
            assertEquals(1f, workspace.scale)
            assertEquals(0f, workspace.blur)
        }
    }

    @Test
    fun stackTracksBothAxesAndRevealsTheNextCardBeforeRelease() {
        fun pose(x: Float, y: Float, level: Int) =
            stackPose(Offset(x, y), level.toFloat(), level, 460f, 460f, 2400f, 3f)
        val upper = pose(0f, -166f, 0)
        val longer = pose(0f, -332f, 0)
        val lower = pose(0f, 166f, 0)
        assertTrue(longer.y < upper.y && longer.y > 2 * upper.y)
        assertTrue(lower.y > 0f && lower.y < -upper.y)
        assertEquals(0f, upper.blurSigma, .001f)
        assertTrue(pose(0f, 166f, 1).y < 0f)
        assertTrue(pose(0f, 166f, 1).blurSigma > 0f)
        assertTrue(pose(140f, -196f, 1).tilt > pose(-140f, -196f, 1).tilt)
        assertTrue(pose(0f, 306f, 1).tilt > pose(0f, 94f, 1).tilt)
        assertEquals(.6f, pose(0f, 0f, 2).opacity)
        assertEquals(0f, pose(0f, 0f, 3).opacity)
        val front = pose(0f, 0f, 0)
        val back = pose(0f, 0f, 2)
        val hidden = pose(0f, 0f, 3)
        val returning = front.toward(back, .5f)
        assertEquals(.8f, returning.opacity, .001f)
        assertEquals(back.blurSigma * .5f, returning.blurSigma, .001f)
        assertEquals(front, back.toward(front, 1f))
        assertEquals(0f, front.toward(hidden, 1f).opacity)
        assertEquals(.8f, StackLayout.TwoByThree.expandThreshold(false, false, false))
        assertEquals(.6f, StackLayout.FourByFour.expandThreshold(false, false, false))
        assertEquals(0, stackStep(52.7f, 294f, 160f))
        assertEquals(0, stackStep(-77f, -806f, 160f))
        assertEquals(1, stackStep(-130f, 0f, 160f))
        assertEquals(-1, stackStep(64f, 1415f, 160f))
        assertEquals(0, stackStep(-130f, 890f, 160f))
    }

    @Test
    fun interruptedStackExpansionLandsAtRestWithoutReplayingThePickup() {
        val incoming = StackFrame.expand(.08f)
        assertTrue(incoming.horizontal > incoming.vertical)
        assertEquals(0f, incoming.opacity)
        val mid = StackFrame.expand(.21f)
        assertEquals(mid, mid.collapse(0f))
        val closing = mid.collapse(.12f)
        assertTrue(closing.vertical < mid.vertical)
        assertTrue(closing.captured - closing.vertical < 1f - mid.vertical)
        assertEquals(StackFrame(captured = 0f), mid.collapse(.5f))
        assertEquals(StackFrame(captured = 0f), StackFrame.expand(.7f).collapse(.5f))
    }

    @Test
    fun widgetSelectionUsesAuthoredSizesBeforeTabletAndArchiveFallbacks() {
        assertEquals(listOf(65_000L, 185_000L, 305_000L, null),
            (0..3).map { WidgetRetry.after(it, 5_000L, authorization = false).next })
        assertNull(WidgetRetry.after(0, 5_000L, authorization = true).next)
        assertTrue(acceptDrmResult(paid = true, hasRights = true, supportsRights = true, result = "DRM_SUCCESS"))
        assertFalse(acceptDrmResult(paid = true, hasRights = true, supportsRights = true, result = "DRM_ERROR_IMEI_NOT_MATCH"))
        assertFalse(acceptDrmResult(paid = true, hasRights = true, supportsRights = true, result = "DRM_ERROR_RIGHT_OBJECT_IS_NULL"))
        assertFalse(acceptDrmResult(paid = true, hasRights = true, supportsRights = true, result = "DRM_ERROR_ASSET_NOT_MATCH"))
        assertFalse(acceptDrmResult(paid = true, hasRights = true, supportsRights = true, result = null))
        assertFalse(acceptDrmResult(paid = true, hasRights = false, supportsRights = true, result = "DRM_SUCCESS"))
        assertFalse(acceptDrmResult(paid = true, hasRights = true, supportsRights = false, result = "DRM_SUCCESS"))
        assertTrue(acceptDrmResult(paid = false, hasRights = false, supportsRights = true, result = null))
        assertTrue(acceptDrmResult(paid = false, hasRights = true, supportsRights = false, result = "DRM_ERROR_ASSET_NOT_MATCH"))
        assertTrue(acceptDrmResult(paid = false, hasRights = true, supportsRights = true, result = "DRM_SUCCESS"))
        assertTrue(acceptDrmResult(paid = false, hasRights = true, supportsRights = true, result = "DRM_ERROR_IMEI_NOT_MATCH"))
        assertTrue(acceptDrmResult(paid = false, hasRights = true, supportsRights = true, result = "DRM_ERROR_RIGHT_OBJECT_IS_NULL"))
        assertTrue(acceptDrmResult(paid = false, hasRights = true, supportsRights = true, result = null))
        assertFalse(acceptDrmResult(paid = false, hasRights = true, supportsRights = true, result = "DRM_ERROR_ASSET_NOT_MATCH"))
        assertFalse(acceptDrmResult(
            paid = false, hasRights = true, supportsRights = true,
            result = "DRM_ERROR_IMEI_NOT_MATCH", removeResults = setOf("DRM_ERROR_IMEI_NOT_MATCH"),
        ))
        assertTrue(preferNativeGalleryWidget(signatureMatches = true, providerOpenAllowed = null))
        assertTrue(preferNativeGalleryWidget(signatureMatches = true, providerOpenAllowed = false))
        assertTrue(preferNativeGalleryWidget(signatureMatches = false, providerOpenAllowed = true))
        assertFalse(preferNativeGalleryWidget(signatureMatches = false, providerOpenAllowed = false))
        assertFalse(preferNativeGalleryWidget(signatureMatches = false, providerOpenAllowed = null))

        // Per-photo widget crop math, focal zoom anchoring, persistence, and drag reorder.
        val centered = PhotoCrop().drawBounds(1000, 1000, 200f, 300f)
        assertEquals(-50f, centered.left, 0.01f)
        assertEquals(0f, centered.top, 0.01f)
        assertEquals(300f, centered.width, 0.01f)
        assertEquals(300f, centered.height, 0.01f)
        val leftAligned = PhotoCrop(1f, 1f, 0f).drawBounds(1000, 1000, 200f, 300f)
        assertEquals(0f, leftAligned.left, 0.01f)
        val rightAligned = PhotoCrop(1f, -1f, 0f).drawBounds(1000, 1000, 200f, 300f)
        assertEquals(200f, rightAligned.left + rightAligned.width, 0.01f)
        val clamped = PhotoCrop(Float.NaN, 3f, -5f).normalized()
        assertEquals(PhotoCrop(1f, 1f, -1f), clamped)

        val panned = PhotoCrop().transform(1000, 1000, 200f, 300f, 1f, 25f, 0f, 100f, 150f)
        assertEquals(1f, panned.scale, 0.001f)
        assertEquals(0.5f, panned.offsetX, 0.001f)
        assertEquals(0f, panned.offsetY, 0.001f)
        val zoomed = PhotoCrop().transform(1000, 1000, 200f, 300f, 2f, 0f, 0f, 50f, 75f)
        assertEquals(2f, zoomed.scale, 0.001f)
        val beforeBounds = PhotoCrop().drawBounds(1000, 1000, 200f, 300f)
        val afterBounds = zoomed.drawBounds(1000, 1000, 200f, 300f)
        val imgAnchorXBefore = (50f - beforeBounds.left) / beforeBounds.width
        val imgAnchorXAfter = (50f - afterBounds.left) / afterBounds.width
        val imgAnchorYBefore = (75f - beforeBounds.top) / beforeBounds.height
        val imgAnchorYAfter = (75f - afterBounds.top) / afterBounds.height
        assertEquals(imgAnchorXBefore, imgAnchorXAfter, 0.002f)
        assertEquals(imgAnchorYBefore, imgAnchorYAfter, 0.002f)
        val zoomedOut = zoomed.transform(1000, 1000, 200f, 300f, 0.1f, 0f, 0f, 100f, 150f)
        assertEquals(1f, zoomedOut.scale, 0.001f)
        assertTrue(zoomedOut.offsetX in -1f..1f && zoomedOut.offsetY in -1f..1f)

        val crops = listOf(PhotoCrop(1.75f, -0.4f, 0.6f), PhotoCrop())
        val decoded = decodePhotoCrops(encodePhotoCrops(crops), 3)
        assertEquals(3, decoded.size)
        assertEquals(1.75f, decoded[0].scale, 0.001f)
        assertEquals(-0.4f, decoded[0].offsetX, 0.001f)
        assertEquals(0.6f, decoded[0].offsetY, 0.001f)
        assertTrue(decoded[1].isDefault && decoded[2].isDefault)
        assertEquals(listOf(PhotoCrop(), PhotoCrop()), decodePhotoCrops("corrupt", 2))

        assertEquals(listOf("b", "c", "a"), listOf("a", "b", "c").movePhoto(0, 2))
        assertEquals(listOf("c", "a", "b"), listOf("a", "b", "c").movePhoto(2, 0))
        assertEquals(2, moveSelectedPhotoIndex(selected = 0, from = 0, to = 2))
        assertEquals(0, moveSelectedPhotoIndex(selected = 1, from = 0, to = 2))
        assertEquals(2, moveSelectedPhotoIndex(selected = 1, from = 2, to = 0))
        assertEquals(.78f, tabletWidgetScale(797f))
        assertEquals(.7875f, tabletWidgetScale(800f))
        assertEquals(.6125f, tabletWidgetScale(653f))
        assertEquals(1f, tabletWidgetScale(610f))
        assertEquals(165.35f, tabletIconPixels(400f, 10.2f, .65f, half = true), .01f)
        val entries = listOf("preview/widget_1x1.png", "widget_2x3", "widget_4x4", "widget_4x2", "widget_2x2")
        assertEquals("widget_2x2", MamlSize(2, 2).resolve(entries, true))
        assertEquals("widget_2x2", MamlSize(1, 1).resolve(entries, true))
        assertEquals("widget_4x2", MamlSize(2, 1).resolve(entries, true))
        assertEquals("widget_2x3", MamlSize(1, 2).resolve(entries, true))
        assertEquals("widget_2x3", MamlSize(5, 3).resolve(entries, false))
        assertNull(MamlSize(1, 1).resolve(listOf("preview/widget_1x1.png", "nested/widget_2x2"), true))
        assertEquals(MamlSize(1, 2), MamlSize(2, 3).tabletSpan)
        assertEquals(MamlSize(2, 1), MamlSize(4, 1).tabletSpan)
        assertEquals(MamlSize(2, 2), MamlSize(4, 4).tabletSpan)
        assertEquals(MamlSize(4, 2), MamlSize(8, 4).tabletSpan)
    }

    @Test
    fun padRotationPreservesWideBandsWidgetBlocksAndReadingOrder() {
        val portrait = tabletGrid(false)
        val landscape = tabletGrid(true)
        val wide = item(31, 0, 2).copy(type = ItemType.MAML, spanX = 4, spanY = 2)
        val square = item(32, 0, 4).copy(type = ItemType.WIDGET, spanX = 2, spanY = 2)
        val cells = listOf(item(1, 0), item(2, 2), item(3, 3, 1), wide, square, item(4, 2, 5))
        val layout = Workspace(portrait, items = cells)
        for (rtl in listOf(false, true)) {
            val rotated = layout.rotateTablet(landscape, rtl)
            assertConsistent(rotated)
            assertEquals(Cell(1, 0, 2), rotated.items.single { it.id == wide.id }.cell)
            assertEquals(Cell(1, 4, 0), rotated.items.single { it.id == square.id }.cell)
            val restored = rotated.rotateTablet(portrait, rtl)
            assertEquals(layout.items.associateBy(Item::id), restored.items.associateBy(Item::id))
            val icons = Workspace(portrait, items = (0..23).map { item(it + 1L, it % 4, it / 4) })
            val horizontal = icons.rotateTablet(landscape, rtl)
            assertConsistent(horizontal)
            assertEquals(icons, horizontal.rotateTablet(portrait, rtl))
        }
    }

    @Test
    fun workbenchSeparatesAllAppsFromDesktopAndRestoresThePreviousMode() {
        val grid = tabletGrid(false)
        val folder = item(5, 2, 1).copy(type = ItemType.FOLDER_2X1_10, spanX = 2)
        val members = listOf(item(6, 0), item(7, 0)).mapIndexed { index, icon ->
            icon.copy(cell = Cell(-1, index, 0, folder.id))
        }
        val dock = item(8, 0).copy(cell = Cell(0, 0, 0, HOTSEAT))
        val weather = item(9, 0, 3).copy(type = ItemType.MAML, spanX = 2, spanY = 2)
        val layout = Workspace(grid, items = listOf(item(1, 0, 1), folder, weather, dock) + members).arrange()
        val home = HomeState(layout, mapOf(Preference.MODE to "drawer"))
        val workbench = home.tabletLayout(true, grid, false)
        assertTrue(workbench.laptop)
        assertEquals(listOf(dock), workbench.workspace.items)
        val inventory = workbench.savedLayouts.getValue(LAPTOP_APPS)
        assertConsistent(inventory)
        assertEquals(LAPTOP_SCREEN, inventory.screenMetadata[inventory.defaultScreen]?.type)
        assertEquals(2, inventory.children(folder.id).size)
        assertEquals(ItemType.FOLDER, inventory.items.single { it.id == folder.id }.type)
        assertEquals(0, inventory.items.first { it.id == 1L }.cell.y)
        assertNull(workbench.setting(Preference.MODE, "desktop"))
        val updated = workbench.copy(workspace = workbench.workspace.add(weather))
        val restored = updated.tabletLayout(false, grid, false)
        assertEquals("drawer", restored.mode)
        assertEquals(layout, restored.workspace)
        assertEquals(updated, restored.tabletLayout(true, grid, false))
        val separate = Workspace(grid, screens = listOf(2, 4), items = listOf(
            weather.copy(cell = Cell(2, 0, 0)), item(17, 0).copy(cell = Cell(4, 1, 1, LAPTOP_CONTAINER)),
            dock), defaultScreen = 2, screenMetadata = mapOf(4L to ScreenMetadata(null, LAPTOP_SCREEN)))
        val stock = separate.laptopAreas(grid, false)
        assertConsistent(stock.desktop)
        assertConsistent(stock.apps)
        assertEquals(listOf(17L), stock.apps.items.map { it.id })
        assertEquals(listOf(2L), stock.desktop.screens)
        assertEquals(2, stock.desktop.items.size)
    }

    @Test
    fun relayMergesByDeviceAndAppAndHonorsMirrorVisibility() {
        val first = RelayTask(6, "one", "One", "pad", "Pad", RelayDevice.Tablet, 400)
        val second = first.copy(taskId = 8, deviceId = "other", lastActive = 200)
        val copy = first.copy(taskId = null, lastActive = 800)
        val phone = copy.copy(packageName = "two", deviceId = "phone", lastActive = 100)
        fun report(screen: Set<String> = emptySet(), prefer: Boolean = false, hidden: Set<String>? = null) =
            mergeRelayTasks(listOf(second, first), listOf(copy, phone), screen, prefer, hidden)
        assertEquals(listOf(first, second, phone), report())
        assertEquals(listOf(phone, first, second), report(prefer = true))
        assertEquals(listOf(copy, phone), report(setOf("one")))
        assertEquals(listOf(second, phone), report(hidden = setOf("pad")))
        assertTrue(report(hidden = emptySet()).isEmpty())
        assertEquals(listOf(first), mergeRelayTasks(listOf(first), emptyList(), setOf("one"), false, null))
        val pin = PhonePin.parse("pad_&mirror&_one_&mirror&_One_&mirror&_content://mirror/one")
        assertEquals("PinMarkpadone", pin?.marker)
        assertNull(PhonePin.parse("pad_&mirror&_one_&mirror&_"))
        val desktop = MirrorDesktop(listOf(MirrorDevice("pad", "Pad", false), MirrorDevice("car", "Car", true)))
        assertTrue(desktop.canLaunch("pad"))
        assertFalse(desktop.canLaunch("car"))
        assertFalse(desktop.copy(blocked = true).canLaunch("pad"))
        assertFalse(desktop.canLaunch("offline"))
    }

    @Test
    fun padDockTracksThePullAndReversesWithoutRestartingTheGesture() {
        val dock = PadDockPull(264f, 40f)
        assertEquals(384f, dock.startMovingTask)
        assertEquals(564f, dock.safeArea)
        assertFalse(dock.revealOnRelease(dock.translation(dock.hidden, 166f)))
        assertTrue(dock.revealOnRelease(dock.translation(dock.hidden, 192f)))
        assertEquals(152f, dock.translation(dock.hidden, 192f))
        assertEquals(-39.45f, dock.translation(dock.hidden, 450f), .4f)
        assertEquals(-62.5f, dock.translation(dock.hidden, 940f), .01f)
        assertEquals(110f, dock.translation(0f, -110f))
        assertFalse(dock.revealOnRelease(dock.translation(0f, -180f)))
        assertEquals(1f, padSwipeTaskScale(0f))
        assertEquals(.8f, padSwipeTaskScale(.1f), .001f)
        assertEquals(.58f, padSwipeTaskScale(.21f), .001f)
        assertEquals(.28f, padSwipeTaskScale(1f), .001f)
    }

    @Test
    fun homeHoldReleaseUsesTheFollowGapAndTheBottomSafeArea() {
        val tail = GestureTail()
        tail.reset(0)
        // Stock AppDrag enters overview even before the tail has settled when
        // a quick 720 px pull ends with 35 px of deceleration over 64 ms.
        for (t in 8..208 step 8) {
            val up = if (t <= 144) t * 5f else 720f + (t - 144) * 35f / 64f
            tail.move(t.toLong(), 0f, 2899f - up, 2912)
        }
        tail.advance(208)
        assertFalse(tail.settled())
        assertTrue(tail.releaseToOverview(755f, 250f, -tail.velocity().y / 3.1125f, 0f, false))
        assertFalse(tail.releaseToOverview(755f, 250f, 1650f, 0f, false))
        tail.reset(0)
        tail.move(400, 0f, 1982f, 2912)
        tail.advance(896)
        // A 48 px reversal is below the gap even when its last sample is fast.
        tail.updatePivot(0f, 2030f, 2912)
        assertTrue(tail.releaseToOverview(856f, 250f, -5402f, 0f, false))
        tail.updatePivot(0f, 2284f, 2912)
        assertFalse(tail.releaseToOverview(602f, 250f, -1065f, 0f, false))
        tail.advance(1256)
        assertTrue(tail.releaseToOverview(602f, 250f, 0f, 0f, false))
        assertFalse(tail.releaseToOverview(249f, 250f, 0f, 0f, false))
        assertTrue(tail.releaseToOverview(250f, 250f, 0f, 0f, false))

        // Reproduce a recorded hold right at the boundary. UP must not
        // advance a second time or replace the sampled gap with velocity.
        tail.reset(0)
        tail.updatePivot(0f, 1982f, 2912)
        tail.advance(960)
        for (y in listOf(2001f, 2038f, 2076f, 2113f)) {
            tail.updatePivot(0f, y, 2912)
            tail.advance(tail.nextSample)
        }
        tail.updatePivot(0f, 2146f, 2912)
        assertEquals(24.3f, tail.verticalGap, .2f)
        assertTrue(tail.releaseToOverview(740f, 250f, -860f, 0f, false))
        tail.updatePivot(0f, 2154f, 2912)
        assertFalse(tail.releaseToOverview(732f, 250f, -860f, 0f, false))
    }

    @Test
    fun returningToTheGestureBarRetractsTheCardBeforeFingerUp() {
        assertFalse(leavesHomeHold(200f, 0f))
        assertFalse(leavesHomeHold(150f, 30f))
        assertTrue(leavesHomeHold(150f, -60f))
        val motion = HomeHoldMotion(.15f)
        motion.aim(.32f, true)
        repeat(48) { motion.advance(1f / 120) }
        val exposed = motion.left
        assertTrue(exposed > .15f)
        motion.aim(.04f, false)
        repeat(10) { motion.advance(1f / 120) }
        val returning = motion.left
        assertTrue(returning > 0f && returning < exposed)
        motion.aim(.29f, true)
        assertEquals(returning, motion.left)
        repeat(20) { motion.advance(1f / 120) }
        assertTrue(motion.left > returning)
        motion.aim(0f, false)
        repeat(120) { motion.advance(1f / 120) }
        assertTrue(motion.settled)
        assertEquals(0f, motion.left)
        assertEquals(.5f, motion.centerY)
        assertEquals(1f, motion.scale)
        assertEquals(0f, motion.blur)
    }

    @Test
    fun motionSettlesForEveryDampingRegimeAndDirection() {
        assertEquals(0f, backPull(-10f), .0001f)
        assertEquals(.8f, backPull(88f), .0001f)
        assertEquals(.8f + 1f / 3f, backPull(360f), .0001f)
        assertFalse(shouldCommitBack(145f, 3.25f, 160))
        assertTrue(shouldCommitBack(145f, 3.25f, 60))
        assertTrue(shouldCommitBack(180f, 3.25f, 400))
        val back = BackMotionHistory()
        back.reset(0)
        back.add(156, 380f)
        back.add(180, 438f)
        back.add(236, 243f)
        assertFalse(shouldCommitBack(243f, 3.25f, 236, back.velocity()))
        back.add(340, 243f)
        assertTrue(shouldCommitBack(243f, 3.25f, 340, back.velocity()))
        assertFalse(shouldCommitBack(95f, 3.25f, 60, 1.67f))
        assertTrue(shouldCommitBack(120f, 3.25f, 50, 2.27f))
        back.reset(0)
        back.add(500, 368f)
        assertEquals(BackRelease.SIDEBAR, back.sidebarRelease(368f, 3.25f, split = true))
        back.add(558, 508f)
        assertEquals(BackRelease.BACK, back.sidebarRelease(508f, 3.25f, split = true))
        back.add(638, 278f)
        assertEquals(BackRelease.SIDEBAR, back.sidebarRelease(278f, 3.25f, split = false))
        back.add(657, 233f)
        assertEquals(BackRelease.CANCEL, back.sidebarRelease(233f, 3.25f, split = false))
        assertEquals(0f, predictiveBackProgress(-15f, 1200f), .0001f)
        assertEquals(.2f, predictiveBackProgress(240f, 1200f), .0001f)
        assertEquals(.25f, predictiveBackProgress(728f, 2912f), .0001f)
        assertEquals(1f, predictiveBackProgress(1200f, 1000f), .0001f)
        assertEquals(1f, swipeTaskScale(0f), .0001f)
        assertEquals(.7f, swipeTaskScale(.25f), .0001f)
        assertEquals(.4f, swipeTaskScale(.5f), .0001f)
        assertEquals(.2f, swipeTaskScale(1f), .0001f)
        for (step in 0..99) {
            assertTrue(swipeTaskScale(step / 100f) >= swipeTaskScale((step + 1) / 100f))
        }
        listOf(.82, 1.0, 1.1).forEach { damping ->
            val spring = SpringMotion(damping, .3)
            assertEquals(0f, spring.progress(0f), .0001f)
            assertEquals(1f, spring.progress(1f), .0001f)
        }
        listOf(true, false).forEach { opening ->
            val motion = TransitionMotion(opening, .8f)
            assertEquals(if (opening) 0f else 1f, motion.center(0f), .001f)
            assertEquals(if (opening) 1f else 0f, motion.size(motion.duration), .001f)
            for (i in 0..100) {
                val t = i * motion.duration / 100
                assertTrue(motion.alpha(t) in 0f..1f)
                assertTrue(motion.radius(t) in 0f..1f)
            }
        }
    }

    @Test
    fun iconsMatchHyperOsCornerRatioAndIrregularScaling() {
        assertEquals(com.miui.home.recents.ICON_ROUNDING, com.miui.home.ui.ICON_BLOOM_RADIUS, 0.0001f)
        val size = 100
        val empty = IntArray(size * size)
        assertNull(ThemeIcons.measureContentBounds(empty, size, size))
        assertFalse(ThemeIcons.hasOpaqueFrame(empty, size, size))

        // Full opaque square: regular, opaque frame, scales 1:1 on full mask.
        val full = IntArray(size * size) { 0xFFFFFFFF.toInt() }
        val fullBounds = ThemeIcons.measureContentBounds(full, size, size)!!
        assertEquals(ThemeIcons.ContentBounds(0, 0, size - 1, size - 1), fullBounds)
        assertTrue(ThemeIcons.isRegularShape(full, size, fullBounds))
        assertTrue(ThemeIcons.hasOpaqueFrame(full, size, size))
        assertEquals(1f, ThemeIcons.contentScaleRatio(size, size, size, fullBounds, regular = true, fullMask = true), 0.0001f)
        assertEquals(62.2f / 67f, ThemeIcons.contentScaleRatio(size, size, size, fullBounds, regular = true, fullMask = false), 0.0001f)

        // Centered circle on transparent background: irregular, non-opaque frame, scales to 47.9 / 67.
        val circle = IntArray(size * size) { idx ->
            val dx = (idx % size) - 49.5f
            val dy = (idx / size) - 49.5f
            if (dx * dx + dy * dy <= 40f * 40f) 0xFF3366FF.toInt() else 0
        }
        val circleBounds = ThemeIcons.measureContentBounds(circle, size, size)!!
        assertFalse(ThemeIcons.isRegularShape(circle, size, circleBounds))
        assertFalse(ThemeIcons.hasOpaqueFrame(circle, size, size))
        val expected = (size * (47.9f / 67f)) / maxOf(circleBounds.width, circleBounds.height)
        assertEquals(expected, ThemeIcons.contentScaleRatio(size, size, size, circleBounds, regular = false), 0.0001f)

        // Wide logo (aspect ratio > 1.25): irregular even if its own edges are solid.
        val wide = IntArray(size * size) { idx ->
            val x = idx % size
            val y = idx / size
            if (x in 10..89 && y in 30..69) 0xFF000000.toInt() else 0
        }
        val wideBounds = ThemeIcons.measureContentBounds(wide, size, size)!!
        assertFalse(ThemeIcons.isRegularShape(wide, size, wideBounds))
        assertEquals((size * (47.9f / 67f)) / 80f, ThemeIcons.contentScaleRatio(size, size, size, wideBounds, regular = false), 0.0001f)
    }

    @Test
    fun recentsSwipeAndStackDepthMatchHyperOsCurves() {
        assertEquals(0f, com.miui.home.recents.afterFrictionValue(0f, 100f), 0.0001f)
        assertEquals(100f / 3f, com.miui.home.recents.afterFrictionValue(100f, 100f), 0.0001f)
        assertEquals(-100f / 3f, com.miui.home.recents.afterFrictionValue(-100f, 100f), 0.0001f)

        val h = 1000f
        // Stack swipe up: scale = 1 + 0.5 * (dy / h), anchor shifted, alpha stays 1.
        val stackUp = com.miui.home.recents.cardSwipeTransform(-200f, h, stack = true, canLock = true)
        assertEquals(0.9f, stackUp.scale, 0.0001f)
        assertEquals(-200f + h * 0.1f * 0.5f, stackUp.translationY, 0.0001f)
        assertEquals(1f, stackUp.alpha, 0.0001f)

        // Pull down: 1/3 damping when lockable, 1/6 damping otherwise.
        assertEquals(30f, com.miui.home.recents.cardSwipeTransform(90f, h, stack = true, canLock = true).translationY, 0.0001f)
        assertEquals(15f, com.miui.home.recents.cardSwipeTransform(90f, h, stack = true, canLock = false).translationY, 0.0001f)
        assertEquals(30f, com.miui.home.recents.cardSwipeTransform(90f, h, stack = false, canLock = true).translationY, 0.0001f)
        assertEquals(15f, com.miui.home.recents.cardSwipeTransform(90f, h, stack = false, canLock = false).translationY, 0.0001f)

        // Horizontal swipe up: friction-based scale (1 - 2 * f) and linear alpha.
        val horizUp = com.miui.home.recents.cardSwipeTransform(-200f, h, stack = false, canLock = true)
        val damped = com.miui.home.recents.afterFrictionValue(0.2f, 1f)
        val expectedScale = 1f - damped * 2f
        assertEquals(expectedScale, horizUp.scale, 0.0001f)
        assertEquals(com.miui.home.recents.afterFrictionValue(-200f, h) + h * (1f - expectedScale) * 0.5f, horizUp.translationY, 0.0001f)
        assertEquals(0.8f, horizUp.alpha, 0.0001f)

        // Stack depth smoothstep alpha and shadow falloff.
        val stack = RecentLayout("stack", 1080f, 2400f, 3f)
        assertEquals(1f, stack.cardAlpha(-0.4f), 0.0001f)
        assertEquals(0.5f, stack.cardAlpha(-0.525f), 0.001f)
        assertEquals(0f, stack.cardAlpha(-0.65f), 0.0001f)
        // Mid-quarter check: t = 0.75 -> smoothstep = 0.75^2 * (3 - 1.5) = 0.84375 (not linear 0.75).
        assertEquals(0.84375f, stack.cardAlpha(-0.4625f), 0.001f)
        assertEquals(1f, stack.shadowAlpha(-0.15f, highLevel = true), 0.0001f)
        assertEquals(0f, stack.shadowAlpha(-0.28f, highLevel = true), 0.0001f)
        assertEquals(1f, stack.shadowAlpha(-0.23f, highLevel = false), 0.0001f)
        assertEquals(0.6f, stack.shadowAlpha(-0.28f, highLevel = false), 0.001f)
        assertEquals(0f, stack.shadowAlpha(-0.36f, highLevel = false), 0.0001f)
    }

    @Test
    fun overviewSettleCarriesVelocityAndOvershootsNaturally() {
        val motion = TransitionMotion(opening = true, relativeY = .5f, overview = true)
        assertEquals(0f, motion.overviewSettle(0f), 0.0001f)
        assertEquals(1f, motion.overviewSettle(motion.duration), 0.0001f)
        assertTrue(motion.overviewSettle(0.1f, initialVelocity = 3f) > motion.overviewSettle(0.1f, initialVelocity = 0f))
        assertTrue(motion.overviewSettle(0.4f, initialVelocity = 0f) > 1f)
    }

    @Test
    fun phoneDockBarRespectsPreferencesBoundsAndUnlockProjection() {
        val screen = androidx.compose.ui.unit.IntSize(1224, 2912)
        val base = HomeState(Workspace(phone))
        assertFalse(base.dockBar)
        assertNull(Geometry(screen, 3.25f, 146, 65, base, unit = 3f).phoneDockPlate)

        assertNull(base.setting(Preference.DOCK_BAR_HEIGHT, "NaN"))
        assertNull(base.setting(Preference.DOCK_BAR_HEIGHT, "10"))
        assertNull(base.setting(Preference.DOCK_BAR_WIDTH, "1.5"))
        assertNull(base.setting(Preference.DOCK_BAR_OFFSET, "-100"))

        val configured = base
            .setting(Preference.DOCK_BAR, "true")!!
            .setting(Preference.DOCK_BAR_HEIGHT, "90")!!
            .setting(Preference.DOCK_BAR_WIDTH, "0.8")!!
            .setting(Preference.DOCK_BAR_OFFSET, "12")!!
        val metrics = Geometry(screen, 3.25f, 146, 65, configured, unit = 3f)
        val plate = requireNotNull(metrics.phoneDockPlate)
        assertEquals(270f, plate.height, 0.01f)
        assertEquals(1224f * 0.8f, plate.width, 0.01f)
        assertEquals(metrics.dockY - 36f, plate.center.y, 0.01f)
        assertEquals(metrics.dockCenterX, plate.center.x, 0.01f)

        val lowered = metrics.phoneDockPlate(90f, 0.8f, -500f)
        assertEquals(screen.height.toFloat(), lowered.bottom, 0.01f)
        assertNull(Geometry(screen, 3.25f, 146, 65, configured, unit = 3f, padIcon = 180f).phoneDockPlate)
        assertNull(Geometry(screen, 3.25f, 146, 65, configured.setting(Preference.MODE, "elderlyMan")!!, unit = 3f).phoneDockPlate)

        val unlockOff = UnlockProjection(Geometry(screen, 3.25f, 146, 65, base, unit = 3f), emptyList(), false, false, false)
        val unlockOn = UnlockProjection(metrics, emptyList(), false, false, false)
        assertEquals(unlockOff.size + 1, unlockOn.size)
        assertTrue(unlockOn.depth(UnlockProjection.DOCK_BAR).isFinite())
    }

    @Test
    fun recentsEnhancementsPreserveDefaultsAndApplyCustomParameters() {
        val base = HomeState(Workspace(phone))
        assertEquals(RecentsTune.Default, base.recentsTune)
        assertNull(base.setting(Preference.RECENTS_CARD_SCALE, "NaN"))
        assertNull(base.setting(Preference.RECENTS_CARD_SCALE, "3.0"))
        assertNull(base.setting(Preference.RECENTS_SCROLL_HAPTIC, "unknown"))
        assertNull(base.setting(Preference.RECENTS_CLEAR_ALPHA, "0.0"))

        val tuned = base
            .setting(Preference.RECENTS_CARD_BLUR, "true")!!
            .setting(Preference.RECENTS_FLAT_SWIPE, "true")!!
            .setting(Preference.RECENTS_FREE_SCROLL, "true")!!
            .setting(Preference.RECENTS_CENTER_FIRST, "true")!!
            .setting(Preference.RECENTS_SCROLL_HAPTIC, "tap_light")!!
            .setting(Preference.RECENTS_CARD_SCALE, "1.1")!!
            .setting(Preference.RECENTS_CARD_SCALE_LAND, "1.2")!!
            .setting(Preference.RECENTS_CARD_SCALE_DELTA, "0.3")!!
            .setting(Preference.RECENTS_ALPHA_THRESHOLD, "0.3")!!
            .setting(Preference.RECENTS_ALPHA_RATE, "5.0")!!
            .setting(Preference.RECENTS_DIM_THRESHOLD, "0.2")!!
            .setting(Preference.RECENTS_DIM_RATE, "3.0")!!
            .setting(Preference.RECENTS_DIM_MAX, "0.8")!!
            .setting(Preference.RECENTS_SHADOW_THRESHOLD, "0.25")!!
            .setting(Preference.RECENTS_SHADOW_RATE, "4.0")!!
            .setting(Preference.RECENTS_CARD_OFFSET_Y, "20")!!
            .setting(Preference.RECENTS_HIDE_CLEAR, "true")!!
            .setting(Preference.RECENTS_HIDE_STATUS_BAR, "true")!!
            .setting(Preference.RECENTS_HIDE_STATUS_INSTANT, "true")!!

        val stockLayout = RecentLayout("stack", 1080f, 2400f, 3f)
        val customLayout = RecentLayout("stack", 1080f, 2400f, 3f, tune = tuned.recentsTune)
        val customLand = RecentLayout("stack", 2400f, 1080f, 3f, tune = tuned.recentsTune)

        // Center first card
        assertEquals(1, stockLayout.firstPage(false, 4))
        assertEquals(0, customLayout.firstPage(false, 4))

        // Scale, landscape scale, scale delta, bottom offset
        assertEquals(.7f * 1.1f, customLayout.scale, 0.0001f)
        assertEquals(.5f * 1.2f, customLand.scale, 0.0001f)
        assertEquals(1f - 0.3f * 0.5f, customLayout.magnification(-0.5f), 0.0001f)
        assertEquals(stockLayout.centerY - 60f, customLayout.centerY, 0.001f)

        // Progressive card blur off by default, ramps on background cards when enabled
        assertEquals(0f, stockLayout.cardBlurProgress(-0.4f), 0.0001f)
        assertEquals(0f, customLayout.cardBlurProgress(-0.15f), 0.0001f)
        assertTrue(customLayout.cardBlurProgress(-0.35f) > 0.5f)

        // Custom dimming and shadow falloff
        assertEquals(0.8f * ((0.4f - 0.2f) * 3f).coerceIn(0f, 1f), customLayout.cardDim(-0.4f), 0.0001f)
        assertEquals(1f - ((0.35f - 0.25f) * 4f), customLayout.shadowAlpha(-0.35f), 0.0001f)

        // Flat swipe translates without scaling
        val flat = com.miui.home.recents.cardSwipeTransform(-200f, 1000f, stack = true, flatSwipe = true)
        assertEquals(-200f, flat.translationY, 0.0001f)
        assertEquals(1f, flat.scale, 0.0001f)
        assertEquals(1f, flat.alpha, 0.0001f)

        // Stepless scrolling stays at fractional page without snapping
        val stockFling = com.miui.home.recents.RecentFling(stockLayout, 1.37f, 0f, 4)
        val freeFling = com.miui.home.recents.RecentFling(customLayout, 1.37f, 0f, 4)
        assertEquals(1f, stockFling.target, 0.0001f)
        assertEquals(1.37f, freeFling.target, 0.0001f)
    }

    @Test
    fun customDesktopLayoutPreservesDockCapacityAndAppliesSpacingScaleAndTheme() {
        val screen = androidx.compose.ui.unit.IntSize(1224, 2912)
        val dockItems = List(7) { item(20L + it, it).copy(cell = Cell(0, it, 0, HOTSEAT)) }
        val base = HomeState(Workspace(phone))
        assertEquals(LayoutTune.Default, base.layoutTune)
        assertNull(base.setting(Preference.LAYOUT_DOCK_MAX, "9"))
        assertNull(base.setting(Preference.LAYOUT_ICON_SCALE, "2.5"))
        assertNull(base.setting(Preference.LAYOUT_DARK_MODE, "amoled"))

        val expanded = base
            .setting(Preference.LAYOUT_DOCK_MAX, "7")!!
            .setting(Preference.GRID, "5x8")!!
            .setting(Preference.LAYOUT_ICON_SCALE, "1.12")!!
            .setting(Preference.LAYOUT_TOP_PADDING, "20")!!
            .setting(Preference.LAYOUT_BOTTOM_MARGIN, "18")!!
            .setting(Preference.LAYOUT_VERTICAL_SPACING, "8")!!
            .setting(Preference.LAYOUT_DARK_MODE, "dark")!!
        assertEquals(Grid(5, 8, dockCapacity = 7), expanded.workspace.grid)
        assertEquals("dark", expanded.layoutTune.darkMode)

        // Adding 7 dock items fits cleanly, and shrinking dock max relocates overflow safely.
        val populated = expanded.copy(workspace = Workspace(expanded.workspace.grid, items = dockItems))
        assertEquals(7, populated.workspace.items.count { it.inDock })
        val shrunk = populated.setting(Preference.LAYOUT_DOCK_MAX, "5")!!
        assertEquals(5, shrunk.workspace.grid.dockCapacity)
        assertEquals(5, shrunk.workspace.items.count { it.inDock })
        assertEquals(2, shrunk.workspace.items.count { it.onDesktop })
        assertConsistent(shrunk.workspace)

        // Spacing, icon scale, and crowded dock icon sizing in Geometry.
        val stockGeo = Geometry(screen, 3.25f, 146, 65, base, unit = 3f)
        val scaledGeo = Geometry(screen, 3.25f, 146, 65, base.setting(Preference.LAYOUT_ICON_SCALE, "1.15")!!, unit = 3f)
        val topGeo = Geometry(screen, 3.25f, 146, 65, base.setting(Preference.LAYOUT_TOP_PADDING, "24")!!, unit = 3f)
        val bottomGeo = Geometry(screen, 3.25f, 146, 65, base.setting(Preference.LAYOUT_BOTTOM_MARGIN, "20")!!, unit = 3f)
        val tallerRows = Geometry(screen, 3.25f, 146, 65, base.setting(Preference.LAYOUT_VERTICAL_SPACING, "10")!!, unit = 3f)
        val tighterRows = Geometry(screen, 3.25f, 146, 65, base.setting(Preference.LAYOUT_VERTICAL_SPACING, "-10")!!, unit = 3f)
        assertTrue(scaledGeo.icon > stockGeo.icon)
        assertTrue(topGeo.top > stockGeo.top)
        assertTrue(bottomGeo.dockY < stockGeo.dockY)
        assertTrue(tallerRows.rowHeight > stockGeo.rowHeight)
        assertTrue(tighterRows.rowHeight < stockGeo.rowHeight)
        assertTrue(tallerRows.top + tallerRows.rowHeight * phone.rows <= tallerRows.dockY - tallerRows.dockHeight / 2f + 1f)
        assertTrue(scaledGeo.dockIcon(7) < scaledGeo.icon)
        assertEquals(stockGeo.icon, stockGeo.dockIcon(4), 0.01f)
    }

    @Test
    fun parseReturnHomeHandoffValidatesBoundsAndSequence() {
        val valid = com.miui.home.recents.parseReturnHomeHandoff(
            enabled = true,
            taskId = 42,
            sequence = 5L,
            lastSequence = 4L,
            leftX100 = 15900,
            topX100 = 19920,
            rightX100 = 119600,
            bottomX100 = 245680,
            startWidth = 1220,
            startHeight = 2656,
        )
        assertNotNull(valid)
        assertEquals(42, valid!!.taskId)
        assertEquals(5L, valid.sequence)
        assertEquals(159f, valid.left, 0.001f)
        assertEquals(199.2f, valid.top, 0.001f)
        assertEquals(1037f / 1220f, valid.scale, 0.0001f)

        // Disabled, stale sequence, invalid task ID, and inverted/empty bounds are rejected.
        assertNull(com.miui.home.recents.parseReturnHomeHandoff(false, 42, 6L, 5L, 0, 0, 10000, 10000, 100, 100))
        assertNull(com.miui.home.recents.parseReturnHomeHandoff(true, 42, 5L, 5L, 0, 0, 10000, 10000, 100, 100))
        assertNull(com.miui.home.recents.parseReturnHomeHandoff(true, -1, 6L, 5L, 0, 0, 10000, 10000, 100, 100))
        assertNull(com.miui.home.recents.parseReturnHomeHandoff(true, 42, 6L, 5L, 5000, 0, 5000, 10000, 100, 100))
        assertNull(com.miui.home.recents.parseReturnHomeHandoff(true, 42, 6L, 5L, 0, 0, 10000, 10000, 0, 100))
    }

    @Test
    fun bigFolderBadgesShowPerAppAndFoldZoneAggregate() {
        fun children(count: Int) = (1..count).map { index ->
            Item(
                id = 99L + index,
                title = "App $index",
                intent = "com.example.app$index",
                type = ItemType.APP,
                cell = Cell(-1, index - 1, 0, 1L),
            )
        }
        val resolve: (Item) -> Pair<String, Long>? = { item -> item.intent?.let { it to item.profile } }
        val badges = mapOf(
            com.miui.home.launcher.badgeKey("com.example.app1", 0L) to 2,
            com.miui.home.launcher.badgeKey("com.example.app3", 0L) to 5,
            com.miui.home.launcher.badgeKey("com.example.app4", 0L) to 1,
            com.miui.home.launcher.badgeKey("com.example.app7", 0L) to 3,
            com.miui.home.launcher.badgeKey("com.example.app9", 0L) to 4,
            com.miui.home.launcher.badgeKey("com.example.app11", 0L) to 6,
        )

        val smallItems = children(6)
        val smallSlots = FolderSlots(ItemType.FOLDER, 180f, 180f, smallItems.size, 3f)
        assertEquals(0, smallSlots.exposedCount())
        assertNull(smallSlots.foldZoneBounds())
        val smallBadges = com.miui.home.ui.folderBadges(smallSlots, smallItems, smallItems, badges, resolve = resolve)
        assertEquals(8, smallBadges.whole)
        assertTrue(smallBadges.exposed.isEmpty())
        assertEquals(0, smallBadges.foldZone)

        val large7 = children(7)
        val large7Slots = FolderSlots(ItemType.LARGE_FOLDER, 500f, 500f, large7.size, 3f)
        assertEquals(3, large7Slots.exposedCount())
        val large7Fold = large7Slots.foldZoneBounds()
        assertNotNull(large7Fold)
        assertEquals(large7Slots.groupSize, large7Fold!!.width, 0.01f)
        assertEquals(large7Slots.groupSize, large7Fold.height, 0.01f)
        val large7Badges = com.miui.home.ui.folderBadges(large7Slots, large7, large7, badges, resolve = resolve)
        assertEquals(0, large7Badges.whole)
        assertEquals(mapOf(100L to 2, 102L to 5), large7Badges.exposed)
        assertEquals(4, large7Badges.foldZone)

        val dense12 = children(12)
        val dense12Slots = FolderSlots(ItemType.DENSE_FOLDER, 500f, 500f, dense12.size, 3f)
        assertEquals(8, dense12Slots.exposedCount())
        assertNotNull(dense12Slots.foldZoneBounds())
        val dense12Badges = com.miui.home.ui.folderBadges(dense12Slots, dense12, dense12, badges, resolve = resolve)
        assertEquals(0, dense12Badges.whole)
        assertEquals(mapOf(100L to 2, 102L to 5, 103L to 1, 106L to 3), dense12Badges.exposed)
        assertEquals(10, dense12Badges.foldZone)
    }

    @Test
    fun folderBadgeBubbleScaleMatchesOneEighthOfReferenceFolder() {
        val state = HomeState(Workspace(Grid(4, 6), listOf(1L), emptyList(), 1L))
        val metrics = Geometry(androidx.compose.ui.unit.IntSize(1224, 2912), 3.25f, 110, 64, state, unit = 3.25f)
        val sample = metrics.desktopBounds(Item(0L, "", type = ItemType.LARGE_FOLDER, spanX = 2, spanY = 2), label = false)
        val expected = (minOf(sample.width, sample.height) / 8f) / (20f * metrics.unit)
        assertEquals(expected, metrics.folderBadgeBubbleScale, 0.0001f)
        assertTrue(metrics.folderBadgeBubbleScale in 0.5f..1.2f)
    }

    @Test
    fun repairMissingIdsAssignsSequentialPositiveIds() {
        val items = listOf(
            Item(0L, "Zero", cell = Cell(1, 0, 0)),
            Item(5L, "Valid", cell = Cell(1, 1, 0)),
            Item(-2L, "Negative", cell = Cell(1, 2, 0)),
        )
        val repaired = HomeDatabase.repairMissingIds(items)
        assertEquals(listOf(6L, 5L, 7L), repaired.map { it.id })
        assertSame(repaired, HomeDatabase.repairMissingIds(repaired))
    }

    @Test
    fun navLongPressDurationMatchesOfficialThresholds() {
        assertEquals(800L, com.miui.home.recents.navLongPressDurationMs("VoiceAssistantScreenRecognizer"))
        assertEquals(300L, com.miui.home.recents.navLongPressDurationMs("VoiceAssistant"))
        assertEquals(300L, com.miui.home.recents.navLongPressDurationMs(null))
    }

    @Test
    fun iosRecentsDisablesOtherTuningsSupportsBlurTogglesAndTracksNeighborsOnSwipeHome() {
        val nonStack = HomeState(Workspace(Grid(4, 6), listOf(1L), emptyList(), 1L))
            .setting(Preference.RECENTS, "vertical")!!
            .setting(Preference.RECENTS_FLAT_SWIPE, "true")!!
            .setting(Preference.RECENTS_FREE_SCROLL, "true")!!
            .setting(Preference.RECENTS_CENTER_FIRST, "true")!!
            .setting(Preference.RECENTS_CARD_SCALE, "1.15")!!
            .setting(Preference.RECENTS_HIDE_CLEAR, "true")!!
            .setting(Preference.RECENTS_IOS_STYLE, "true")!!
            .setting(Preference.RECENTS_IOS_ICON_BLUR, "true")!!
            .setting(Preference.RECENTS_IOS_CARD_BLUR, "true")!!

        // Non-stack recents styles keep iOS recents inactive even if the toggle was previously enabled.
        assertFalse(nonStack.iosRecents)
        assertFalse(nonStack.recentsTune.iosStyle)
        assertTrue(nonStack.recentsTune.flatSwipe)
        assertFalse(nonStack.setting(Preference.RECENTS, "horizontal")!!.iosRecents)

        val base = nonStack.setting(Preference.RECENTS, "stack")!!
        val iosTune = base.recentsTune
        assertTrue(iosTune.iosStyle)
        assertTrue(iosTune.iosIconBlur)
        assertTrue(iosTune.iosCardBlur)
        assertFalse(iosTune.flatSwipe)
        assertFalse(iosTune.freeScroll)
        assertFalse(iosTune.centerFirst)
        assertEquals(1f, iosTune.cardScale, 0.0001f)
        assertFalse(iosTune.hideClear)

        // Turning iOS recents back off restores previously saved non-iOS enhancements.
        val restored = base.setting(Preference.RECENTS_IOS_STYLE, "false")!!.recentsTune
        assertFalse(restored.iosStyle)
        assertTrue(restored.flatSwipe)
        assertTrue(restored.freeScroll)
        assertTrue(restored.hideClear)

        val sharpLayout = RecentLayout(
            com.miui.home.recents.IOS_DECK_STYLE, 1200f, 2600f, 3f,
            tune = com.miui.home.model.RecentsTune(iosStyle = true, iosIconBlur = false, iosCardBlur = false),
        )
        val blurredLayout = RecentLayout(
            com.miui.home.recents.IOS_DECK_STYLE, 1200f, 2600f, 3f,
            tune = iosTune,
        )
        val frontDepth = blurredLayout.depth(1f, 1f, 4)
        val backDepth = blurredLayout.depth(3f, 1f, 4)
        assertEquals(0f, sharpLayout.iconBlurDp(backDepth), 0.0001f)
        assertEquals(0f, sharpLayout.cardBlurProgress(backDepth), 0.0001f)
        assertEquals(0f, blurredLayout.iconBlurDp(frontDepth), 0.0001f)
        assertEquals(0f, blurredLayout.cardBlurProgress(frontDepth), 0.0001f)
        assertTrue(blurredLayout.iconBlurDp(backDepth) > 0f)
        assertTrue(blurredLayout.cardBlurProgress(backDepth) > 0f)

        // Verify swipe-home tracks neighboring cards and shifts with finger offset.
        val swipe = com.miui.home.recents.IosDeckHome(blurredLayout, 1f, 4, 1f, 700f, 48f)
        assertNotNull(swipe.selected)
        assertTrue(swipe.cards.size >= 3)
        val beforeNeighborX = swipe.cards.first { it.index != swipe.selected!!.index }.pose.x
        swipe.move(horizontal = 120f, distance = 500f)
        repeat(10) { swipe.advance(0.016f) }
        val afterNeighborX = swipe.cards.first { it.index != swipe.selected!!.index }.pose.x
        assertTrue(afterNeighborX != beforeNeighborX)
        assertTrue(swipe.blurProgress > 0f)
        val releaseBlur = swipe.blurProgress
        assertTrue(swipe.release(speedX = 0f, speedUp = 4000f, pixelsPerMm = 16f))
        assertEquals(true, swipe.destinationHome)
        swipe.flyOutNeighbors(0.25f)
        assertTrue(swipe.blurProgress > releaseBlur)
        swipe.flyOutNeighbors(0.60f)
        assertTrue(swipe.blurProgress > 0.95f)
    }

    @Test
    fun customAnimationCurveClipboardWallpaperZoomUnlockAndTouchSettingsWork() {
        val sample = "AddedSeriesHomeCustomAnimationCurve2, Start ⇨100,100,100,130,122,90,155,100,100,100,159,131,186,100,182,65,154,197,0,0,0,0⇦ End"
        val parsed = com.miui.home.model.AnimationCurveConfig.parseClipboard(sample)
        assertNotNull(parsed)
        assertEquals(100, parsed!!.openCenterXDamping)
        assertEquals(130, parsed.openCenterYStiffness)
        assertEquals(122, parsed.openScaleDamping)
        assertEquals(90, parsed.openScaleStiffness)
        assertEquals(155, parsed.closeCenterXStartDamping)
        assertEquals(159, parsed.closeScaleStartDamping)
        assertEquals(131, parsed.closeScaleStartStiffness)
        assertEquals(186, parsed.closeCenterXEndDamping)
        assertEquals(182, parsed.closeCenterYEndDamping)
        assertEquals(65, parsed.closeCenterYEndStiffness)
        assertEquals(154, parsed.closeScaleEndDamping)
        assertEquals(197, parsed.closeScaleEndStiffness)
        assertEquals(sample, parsed.exportClipboard())
        assertNull(com.miui.home.model.AnimationCurveConfig.parseClipboard("invalid"))

        val base = HomeState(Workspace(Grid(4, 6), listOf(1L), emptyList(), 1L))
        val curvedState = base.applyAnimationCurve(parsed)
            .setting(Preference.ANIM_GLOBAL_RATE, "150")!!
            .setting(Preference.CURVE_OPEN_CLOSE_RATE, "120")!!
        assertEquals(1.5f, curvedState.durationScale, 0.001f)
        assertEquals(120, curvedState.animationCurve.openCloseAnimRate)

        // Verify custom curve maps SpringParamsProvider channels into both TransitionMotion and SurfaceAnimation.
        val openMotion = com.miui.home.recents.TransitionMotion(opening = true, relativeY = .5f, curve = curvedState.animationCurve)
        val closeMotion = com.miui.home.recents.TransitionMotion(opening = false, relativeY = 1f, curve = curvedState.animationCurve)
        assertTrue(openMotion.center(.12f) != openMotion.size(.12f))
        assertTrue(openMotion.size(.12f) != openMotion.radius(.12f))
        assertTrue(openMotion.duration > .55f)
        assertTrue(closeMotion.duration > .92f)

        val startPose = WindowPose(200f, 1800f, 180f, 180f, 1f, WindowCorners(.22f), 0f)
        val endPose = WindowPose(600f, 1300f, 1200f, 2600f, 2600f / 1200f, WindowCorners(.05f), 1f)
        val stockOpen = com.miui.home.recents.surfaceParameters(WindowSample(startPose, 0f), endPose, 180, opening = true, speed = 1f)
        assertEquals(1.1f, stockOpen[5], 0.0001f)
        assertEquals(.30f, stockOpen[6], 0.0001f)
        assertEquals(1.1f, stockOpen[23], 0.0001f)
        assertEquals(.30f, stockOpen[24], 0.0001f)

        val customOpen = com.miui.home.recents.surfaceParameters(
            WindowSample(startPose, 0f), endPose, 180, opening = true, speed = curvedState.durationScale,
            springs = openMotion.curveSprings,
        )
        assertEquals(1.1f, customOpen[5], 0.001f) // x damping (100%)
        assertEquals(.32f * 1.2f * 1.5f, customOpen[6], 0.001f) // x response * openCloseRate * globalRate
        assertEquals(1.1f, customOpen[23], 0.001f) // width damping (100%)
        assertEquals(.32f * 1.3f * 1.2f * 1.5f, customOpen[24], 0.001f) // width response (130%)
        assertEquals(1.1f * 1.22f, customOpen[41], 0.001f) // ratio/corner damping (122%)
        assertEquals(.32f * .90f * 1.2f * 1.5f, customOpen[42], 0.001f) // ratio/corner response (90%)

        val customClose = com.miui.home.recents.surfaceParameters(
            WindowSample(endPose, 1f), startPose, 180, opening = false, speed = 1f,
            springs = closeMotion.curveSprings,
        )
        assertEquals(.82f * 1.86f, customClose[5], 0.001f) // close end position damping (186%)
        assertEquals(.90f * 1.82f, customClose[23], 0.001f) // close end size damping (182%)
        assertEquals(.50f * .65f * 1.2f, customClose[24], 0.001f) // close end size response (65%)
        assertEquals(1.0f * 1.54f, customClose[41], 0.001f) // close end corner damping (154%)
        assertEquals(.35f * 1.97f * 1.2f, customClose[42], 0.001f) // close end corner response (197%)

        // Wallpaper zoom mapping & global disable.
        val zoom = base
            .setting(Preference.WALLPAPER_ZOOM_FOLDER, "true")!!
            .setting(Preference.WALLPAPER_ZOOM_SHORTCUT, "true")!!
            .setting(Preference.WALLPAPER_ZOOM_UNLOCK, "true")!!
            .setting(Preference.WALLPAPER_ZOOM_APP_MUL, "50")!!
            .wallpaperZoom
        assertTrue(zoom.folderZoom && zoom.shortcutZoom && zoom.unlockZoom)
        assertEquals(.65f, zoom.zoomTarget(.30f, zoom.appZoomMul), 0.001f)
        assertEquals(.90f, zoom.zoomTarget(.90f, zoom.folderZoomMul), 0.001f)
        val disabledZoom = base.setting(Preference.WALLPAPER_ZOOM_DISABLE, "true")!!.wallpaperZoom
        assertEquals(1f, disabledZoom.zoomTarget(.30f, 1.5f), 0.001f)

        // Unlock styles & companion blur modes.
        val popOut = base.applyUnlockStyle("pop_out")
            .setting(Preference.UNLOCK_WITH_BLUR, "true")!!
            .setting(Preference.UNLOCK_BLUR_STYLE, "global")!!
            .unlockConfig
        assertEquals("pop_out", popOut.style)
        assertEquals(-150f, popOut.offsetY, 0.01f)
        assertEquals(160f, popOut.offsetZ, 0.01f)
        assertEquals(1.6f, popOut.damping, 0.01f)
        assertEquals(.3f, popOut.stiffness, 0.01f)
        assertTrue(popOut.globalBlur)
        assertFalse(popOut.wallpaperBlur)

        // Icon & folder touch flags.
        val touch = base
            .setting(Preference.TOUCH_DISABLE_ICON_SCALE, "true")!!
            .setting(Preference.TOUCH_DISABLE_ICON_MASK, "true")!!
            .setting(Preference.TOUCH_DISABLE_FOLDER_SCALE, "true")!!
            .setting(Preference.TOUCH_DISABLE_FOLDER_MASK, "true")!!
            .setting(Preference.TOUCH_THIRD_PARTY_MASK_FIX, "true")!!
            .iconTouch
        assertTrue(touch.disableIconScale && touch.disableIconMask)
        assertTrue(touch.disableFolderScale && touch.disableFolderMask)
        assertTrue(touch.thirdPartyMaskFix)
    }

    @Test
    fun gestureDelayBoundsMatchStockHeightsAndRotations() {
        // HyperOS 4 (8.01.03.1675) GestureTouchableRegion::update_region_inner heights.
        assertEquals(87f, com.miui.home.recents.bottomGestureHeightPx(3f, lineHidden = false), 0.01f)
        assertEquals(75f, com.miui.home.recents.bottomGestureHeightPx(3f, lineHidden = false, tablet = true), 0.01f)
        assertEquals(60f, com.miui.home.recents.bottomGestureHeightPx(3f, lineHidden = false, splitScreen = true), 0.01f)
        assertEquals(63f, com.miui.home.recents.bottomGestureHeightPx(3f, lineHidden = true, landscape = false), 0.01f)
        assertEquals(39f, com.miui.home.recents.bottomGestureHeightPx(3f, lineHidden = true, landscape = true), 0.01f)

        // Portrait (rotation 0): full-width bottom strip in natural display coordinates.
        val rot0 = com.miui.home.recents.gestureDelayBounds(1200, 2670, android.view.Surface.ROTATION_0, 87f)!!
        assertEquals(listOf(0f, 2583f, 1200f, 2670f), rot0.toList())

        // Landscape 90° CCW (rotation 1): user's bottom maps to natural left edge [0..h, 0..naturalH].
        val rot90 = com.miui.home.recents.gestureDelayBounds(2670, 1200, android.view.Surface.ROTATION_90, 87f)!!
        assertEquals(listOf(0f, 0f, 87f, 2670f), rot90.toList())

        // Upside-down (rotation 2): user's bottom maps to natural top edge [0..naturalW, 0..h].
        val rot180 = com.miui.home.recents.gestureDelayBounds(1200, 2670, android.view.Surface.ROTATION_180, 87f)!!
        assertEquals(listOf(0f, 0f, 1200f, 87f), rot180.toList())

        // Landscape 270° (rotation 3): user's bottom maps to natural right edge [naturalW-h..naturalW, 0..naturalH].
        val rot270 = com.miui.home.recents.gestureDelayBounds(2670, 1200, android.view.Surface.ROTATION_270, 39f)!!
        assertEquals(listOf(1161f, 0f, 1200f, 2670f), rot270.toList())

        // Landscape-native tablet (2880x1800 at rotation 0, rotated to portrait 1800x2880 at rotation 90).
        val padRot0 = com.miui.home.recents.gestureDelayBounds(2880, 1800, android.view.Surface.ROTATION_0, 62.5f)!!
        assertEquals(listOf(0f, 1737.5f, 2880f, 1800f), padRot0.toList())
        val padRot90 = com.miui.home.recents.gestureDelayBounds(1800, 2880, android.view.Surface.ROTATION_90, 62.5f)!!
        assertEquals(listOf(0f, 0f, 62.5f, 1800f), padRot90.toList())

        // Degenerate bounds return null.
        assertNull(com.miui.home.recents.gestureDelayBounds(0, 2670, android.view.Surface.ROTATION_0, 87f))
        assertNull(com.miui.home.recents.gestureDelayBounds(1200, 2670, android.view.Surface.ROTATION_0, 0f))
    }

    @Test
    fun edgeStubLayoutAndVisibilityMatchHyperOs4Rules() {
        assertTrue(com.miui.home.recents.shouldAttachEdgeStubs(gestureNavigation = true, hasEdgeHold = false))
        assertTrue(com.miui.home.recents.shouldAttachEdgeStubs(gestureNavigation = false, hasEdgeHold = true))
        assertFalse(com.miui.home.recents.shouldAttachEdgeStubs(gestureNavigation = false, hasEdgeHold = false))

        for (flags in listOf(0L, 4L, 2048L, 1L shl 60, 1L shl 61)) {
            assertFalse(com.miui.home.recents.edgeStubHidden(flags, emptySet()))
            assertTrue(com.miui.home.recents.edgeStubHidden(flags or 64L, emptySet()))
            assertTrue(com.miui.home.recents.edgeStubHidden(flags, setOf("ime")))
        }

        // Standard portrait phone (1224x2912, density=3.25, statusBar=110): 21 dp wide, 2*sb .. h-29dp.
        val phonePortrait = com.miui.home.recents.edgeStubLayout(1224, 2912, 3.25f, 110)!!
        assertEquals(68, phonePortrait.width)
        assertEquals(220, phonePortrait.top)
        assertEquals(2912 - 94 - 220, phonePortrait.height)

        // Landscape phone (2912x1224): centered 60% of height (20%..80%).
        val phoneLandscape = com.miui.home.recents.edgeStubLayout(2912, 1224, 3.25f, 110)!!
        assertEquals(68, phoneLandscape.width)
        assertEquals(245, phoneLandscape.top)
        assertEquals(979 - 245, phoneLandscape.height)

        // Foldable width is 24 dp; unfolded large display in landscape uses 2*sb .. h-93dp.
        val foldPortrait = com.miui.home.recents.edgeStubLayout(1080, 2520, 3f, 96, foldable = true)!!
        assertEquals(72, foldPortrait.width)
        val foldLandscape = com.miui.home.recents.edgeStubLayout(2200, 1920, 3f, 96, foldable = true)!!
        assertEquals(72, foldLandscape.width)
        assertEquals(192, foldLandscape.top)
        assertEquals(1920 - 279 - 192, foldLandscape.height)

        // Tablet portrait (h-25dp) and landscape (h-93dp).
        val tabletPortrait = com.miui.home.recents.edgeStubLayout(1800, 2880, 2.5f, 80, tablet = true)!!
        assertEquals(53, tabletPortrait.width)
        assertEquals(160, tabletPortrait.top)
        assertEquals(2880 - 63 - 160, tabletPortrait.height)
        val tabletLandscape = com.miui.home.recents.edgeStubLayout(2880, 1800, 2.5f, 80, tablet = true)!!
        assertEquals(160, tabletLandscape.top)
        assertEquals(1800 - 233 - 160, tabletLandscape.height)

        assertNull(com.miui.home.recents.edgeStubLayout(0, 2000, 3f, 80))
    }

    @Test
    fun sidebarSplitAnimatorAndGeometryMatchStockSpecs() {
        // Rubber-band follow: anti-symmetric and asymptotically bounded by 20 dp.
        assertEquals(0f, com.miui.home.recents.sidebarRubberBand(0f, 3f), 0.0001f)
        val small = com.miui.home.recents.sidebarRubberBand(80f * 3f, 3f)
        assertEquals(20f * 3f * (1f - kotlin.math.exp(-1.0).toFloat()), small, 0.01f)
        assertEquals(-small, com.miui.home.recents.sidebarRubberBand(-80f * 3f, 3f), 0.01f)
        assertTrue(com.miui.home.recents.sidebarRubberBand(10000f, 3f) <= 20f * 3f)

        // Sidebar 3-tile metrics: 9 dp squares + 6 dp gap = 39 dp fits inside 85% of 53 dp (45.05 dp),
        // and clamps proportionally while morphing through a 30 dp circle (85% = 25.5 dp).
        val fullTiles = com.miui.home.recents.sidebarTileMetrics(53f * 3f, 1f, 3f)
        assertEquals(27f, fullTiles.sizePx, 0.01f)
        assertEquals(18f, fullTiles.gapPx, 0.01f)
        assertEquals(9f, fullTiles.radiusPx, 0.01f)
        val tightTiles = com.miui.home.recents.sidebarTileMetrics(30f * 3f, 1f, 3f)
        assertEquals(30f * 3f * 0.85f, 3f * tightTiles.sizePx + 2f * tightTiles.gapPx, 0.05f)

        // Spring animation: split settles at 24x53 dp (r=8 dp) and reversal returns to 30x30 dp (r=30 dp).
        val animator = com.miui.home.recents.SidebarSplitAnimator()
        assertTrue(animator.settled)
        assertEquals(30f, animator.capsuleWidthDp, 0.01f)
        assertEquals(30f, animator.capsuleHeightDp, 0.01f)
        assertEquals(1f, animator.teardropFactor, 0.01f)

        animator.setSplit(true)
        assertFalse(animator.settled)
        repeat(10) { animator.advance(1f / 60f) }
        assertTrue(animator.splitProgress in 0.1f..0.95f)
        assertTrue(animator.sidebarIconAlpha in 0.2f..0.9f)
        assertTrue(animator.arrowIconAlpha in 0.1f..0.8f)

        repeat(240) { animator.advance(1f / 60f) }
        assertTrue(animator.settled)
        assertEquals(24f, animator.capsuleWidthDp, 0.1f)
        assertEquals(53f, animator.capsuleHeightDp, 0.1f)
        assertEquals(8f, animator.capsuleRadiusDp, 0.1f)
        assertEquals(1f, animator.splitProgress, 0.01f)
        assertEquals(0f, animator.teardropFactor, 0.01f)
        assertEquals(0f, animator.bridgeFactor, 0.01f)
        assertEquals(1f, animator.sidebarIconScale, 0.01f)
        assertEquals(1f, animator.sidebarIconAlpha, 0.01f)
        assertEquals(0.2f, animator.arrowIconScale, 0.01f)
        assertEquals(0f, animator.arrowIconAlpha, 0.01f)

        // Reversal smoothly merges back.
        animator.setSplit(false)
        repeat(240) { animator.advance(1f / 60f) }
        assertTrue(animator.settled)
        assertEquals(30f, animator.capsuleWidthDp, 0.1f)
        assertEquals(30f, animator.capsuleHeightDp, 0.1f)
        assertEquals(30f, animator.capsuleRadiusDp, 0.1f)
        assertEquals(0f, animator.splitProgress, 0.01f)
        assertEquals(1f, animator.teardropFactor, 0.01f)
        assertEquals(1f, animator.bridgeFactor, 0.01f)
        assertEquals(0.3f, animator.sidebarIconScale, 0.01f)
        assertEquals(0f, animator.sidebarIconAlpha, 0.01f)
        assertEquals(1f, animator.arrowIconScale, 0.01f)
        assertEquals(1f, animator.arrowIconAlpha, 0.01f)
    }

    @Test
    fun intentBallStateCoordinatesHandshakeAndHandoffLifecycle() {
        val state = com.miui.home.recents.IntentBallState()
        assertFalse(state.hasSession)
        assertNull(state.confirmReady("stale"))
        assertNull(state.end(isUp = true))

        // Start session, update finger position before ball_ready, reject mismatched session.
        val s1 = state.begin(0f, 1500f, 320f, 1500f, sessionId = "sess-1")
        assertTrue(state.hasSession)
        assertFalse(state.isReady)
        state.update(0f, 1520f, 340f, 1520f)
        assertNull(state.confirmReady("wrong-session"))
        assertFalse(state.isReady)

        // Matching xiaoai_ball_ready returns latest coords and marks ready.
        val coords = state.confirmReady(s1)
        assertEquals(com.miui.home.recents.IntentBallCoords(0f, 1520f, 340f, 1520f), coords)
        assertTrue(state.isReady)
        // Coordinates freeze once handed off.
        state.update(0f, 1600f, 400f, 1600f)

        // ACTION_CANCEL after ballReady is the FLAG_SLIPPERY handoff: must NOT send cancel.
        assertNull(state.end(isUp = false))
        assertFalse(state.hasSession)
        assertFalse(state.isReady)

        // ACTION_UP after ballReady sends home_intentional_ball_up.
        val s2 = state.begin(1224f, 1400f, 900f, 1400f, sessionId = "sess-2")
        assertNotNull(state.confirmReady(s2))
        assertEquals(com.miui.home.recents.NavigationActions.INTENT_BALL_UP to s2, state.end(isUp = true))

        // Ending (UP or CANCEL) before ballReady sends home_intentional_ball_cancel.
        val s3 = state.begin(0f, 1500f, 320f, 1500f, sessionId = "sess-3")
        assertEquals(com.miui.home.recents.NavigationActions.INTENT_BALL_CANCEL to s3, state.end(isUp = true))
        val s4 = state.begin(0f, 1500f, 320f, 1500f, sessionId = "sess-4")
        assertEquals(com.miui.home.recents.NavigationActions.INTENT_BALL_CANCEL to s4, state.end(isUp = false))
    }

    @Test
    fun dropProjectionMatchesEditModePageScaleShiftAndRtl() {
        val viewport = androidx.compose.ui.unit.IntSize(1224, 2912)
        val slot = androidx.compose.ui.geometry.Rect(100f, 400f, 286f, 586f)
        assertEquals(slot, com.miui.home.ui.desktopRectInRoot(slot, viewport, 1f, 0f, rtl = false))
        val mirrored = com.miui.home.ui.desktopRectInRoot(slot, viewport, 1f, 0f, rtl = true)
        assertEquals(1224f - 286f, mirrored.left, .001f)
        assertEquals(1224f - 100f, mirrored.right, .001f)
        assertEquals(slot.top, mirrored.top, .001f)

        val scaled = com.miui.home.ui.desktopRectInRoot(slot, viewport, .85f, -120f, rtl = false)
        assertEquals(612f + (100f - 612f) * .85f, scaled.left, .001f)
        assertEquals(1456f + (400f - 1456f) * .85f - 120f, scaled.top, .001f)
        assertEquals(slot.width * .85f, scaled.width, .001f)
        assertEquals(slot.height * .85f, scaled.height, .001f)
    }

    @Test
    fun invisibleGhostItemsNeverMergeIntoFoldersOrDisplaceVisibleIcons() {
        val coolapk = item(1, 0, 0).copy(type = ItemType.DEEP_SHORTCUT)
        val ghost = item(2, 1, 0) // Unavailable APP row occupying (1, 0)
        val neighbor = item(3, 2, 0).copy(type = ItemType.DEEP_SHORTCUT)
        val base = Workspace(phone, listOf(1L), listOf(coolapk, ghost, neighbor))
        val state = HomeState(base)
        val catalog = Catalog(emptyList())
        val invisible = catalog.invisibleIds(state)
        assertTrue(ghost.id in invisible)
        assertFalse(coolapk.id in invisible)

        // Moving Coolapk onto the ghost's cell must NOT create a folder or swap the ghost back into (0, 0).
        val moved = base.move(coolapk.id, Cell(1, 1, 0), combine = true, invisible = invisible)
        assertTrue(moved.items.none { it.isFolder })
        assertEquals(Cell(1, 1, 0), moved.items.single { it.id == coolapk.id }.cell)
        assertEquals(Cell(1, 2, 0), moved.items.single { it.id == neighbor.id }.cell)

        // Extracting Coolapk from a legacy [Coolapk, Ghost] folder dissolves it; moving Coolapk back must stay a plain icon.
        val folder = Item(10, "Folder", type = ItemType.FOLDER, cell = Cell(1, 1, 0))
        val legacy = Workspace(
            phone,
            listOf(1L),
            listOf(
                folder,
                coolapk.copy(cell = Cell(-1, 0, 0, folder.id)),
                ghost.copy(cell = Cell(-1, 1, 0, folder.id)),
            ),
        )
        val legacyState = HomeState(legacy)
        assertTrue(catalog.isItemVisible(legacyState, folder))
        val extracted = legacy.move(coolapk.id, Cell(1, 0, 0), combine = true, invisible = catalog.invisibleIds(legacyState))
        assertTrue(extracted.items.none { it.isFolder })
        assertEquals(Cell(1, 1, 0), extracted.items.single { it.id == ghost.id }.cell)
        val movedBack = extracted.move(coolapk.id, Cell(1, 1, 0), combine = true, invisible = catalog.invisibleIds(HomeState(extracted)))
        assertTrue(movedBack.items.none { it.isFolder })
        assertEquals(Cell(1, 1, 0), movedBack.items.single { it.id == coolapk.id }.cell)

        // A folder whose children are all invisible is hidden itself.
        val ghostOnlyFolder = Workspace(
            phone,
            listOf(1L),
            listOf(
                folder,
                item(20, 0).copy(cell = Cell(-1, 0, 0, folder.id)),
                item(21, 1).copy(cell = Cell(-1, 1, 0, folder.id)),
            ),
        )
        assertFalse(catalog.isItemVisible(HomeState(ghostOnlyFolder), folder))

        // On a full single page, placing a visible icon over a retained ghost must not spawn an empty extra page.
        val fullVisible = (0 until phone.columns * phone.rows).map { idx ->
            item(100L + idx, idx % phone.columns, idx / phone.columns).copy(type = ItemType.DEEP_SHORTCUT)
        }
        val packed = Workspace(phone, listOf(1L), fullVisible + ghost.copy(cell = Cell(1, 0, 0)))
            .arrange(invisible = setOf(ghost.id))
        assertEquals(listOf(1L), packed.screens)
    }

    @Test
    fun recentsTransitionStateMachineRecoversFromNonTaskMergesInterruptsAndStaleOverview() {
        // Non-task merges while finishing must retry then force-finish instead of deadlocking Shell.
        assertEquals(
            com.miui.home.recents.NonTaskMergeAction.IGNORE,
            com.miui.home.recents.nonTaskMergeAction(finishing = false, retries = 0),
        )
        assertEquals(
            com.miui.home.recents.NonTaskMergeAction.RETRY_MERGE_FINISH,
            com.miui.home.recents.nonTaskMergeAction(finishing = true, retries = 0),
        )
        assertEquals(
            com.miui.home.recents.NonTaskMergeAction.RETRY_MERGE_FINISH,
            com.miui.home.recents.nonTaskMergeAction(finishing = true, retries = 1),
        )
        assertEquals(
            com.miui.home.recents.NonTaskMergeAction.FORCE_FINISH,
            com.miui.home.recents.nonTaskMergeAction(finishing = true, retries = 2),
        )

        // Shell cancel back to app must close inline overview and must not fall back to showOverview.
        val overviewGoal = com.miui.home.recents.SwipeUpTransition.Destination.OVERVIEW
        val homeGoal = com.miui.home.recents.SwipeUpTransition.Destination.HOME
        assertTrue(com.miui.home.recents.shouldCloseOverviewOnInterrupt(toHome = false, goal = overviewGoal, hadOverview = true))
        assertTrue(com.miui.home.recents.shouldCloseOverviewOnInterrupt(toHome = true, goal = homeGoal, hadOverview = true))
        assertFalse(com.miui.home.recents.shouldCloseOverviewOnInterrupt(toHome = true, goal = overviewGoal, hadOverview = true))
        assertFalse(com.miui.home.recents.shouldCloseOverviewOnInterrupt(toHome = false, goal = overviewGoal, hadOverview = false))

        assertFalse(
            com.miui.home.recents.shouldFallbackOnInterrupt(
                remote = false, wasFinishing = false, wasAttached = true, consumed = false, toHome = false, goal = overviewGoal,
            ),
        )
        assertTrue(
            com.miui.home.recents.shouldFallbackOnInterrupt(
                remote = false, wasFinishing = false, wasAttached = false, consumed = false, toHome = false, goal = overviewGoal,
            ),
        )
        assertTrue(
            com.miui.home.recents.shouldFallbackOnInterrupt(
                remote = false, wasFinishing = false, wasAttached = true, consumed = true, toHome = false, goal = overviewGoal,
            ),
        )
        assertTrue(
            com.miui.home.recents.shouldFallbackOnInterrupt(
                remote = false, wasFinishing = false, wasAttached = true, consumed = false, toHome = true, goal = overviewGoal,
            ),
        )

        // Inline overview must not be opened behind a focused external app when Launcher is transiently visible.
        assertTrue(com.miui.home.recents.shouldUseInlineOverview(homeVisible = true, overviewFocused = true, externalAppForeground = false))
        assertFalse(com.miui.home.recents.shouldUseInlineOverview(homeVisible = true, overviewFocused = false, externalAppForeground = true))
        assertFalse(com.miui.home.recents.shouldUseInlineOverview(homeVisible = false, overviewFocused = false, externalAppForeground = false))

        // External app detection distinguishes regular apps and home settings from Launcher/Recents/overlays.
        val homePkg = "com.miui.home"
        assertTrue(com.miui.home.recents.isExternalAppTask("com.miui.calculator", "com.miui.calculator.cal.CalculatorActivity", homePkg, 1, false))
        assertTrue(com.miui.home.recents.isExternalAppTask(homePkg, "com.miui.home.settings.MiuiHomeSettingActivity", homePkg, 1, false))
        assertFalse(com.miui.home.recents.isExternalAppTask(homePkg, "com.miui.home.launcher.Launcher", homePkg, 2, true))
        assertFalse(com.miui.home.recents.isExternalAppTask(homePkg, "com.miui.home.recents.RecentsActivity", homePkg, 1, false))
        assertFalse(com.miui.home.recents.isExternalAppTask("com.miui.personalassistant", "com.miui.personalassistant.Overlay", homePkg, 1, false))
        assertFalse(com.miui.home.recents.isExternalAppTask("com.android.quicksearchbox", "com.android.quicksearchbox.SearchActivity", homePkg, 1, false))
    }

    @Test
    fun photoCropNanCentroidAndInvisibleDockItemsStaySafe() {
        val crop = com.miui.home.widget.PhotoCrop(scale = 2f, offsetX = .25f, offsetY = -.25f)
        val transformed = crop.transform(1000, 1000, 400f, 400f, 1.5f, 10f, -10f, Float.NaN, Float.POSITIVE_INFINITY)
        assertTrue(transformed.scale.isFinite())
        assertTrue(transformed.offsetX.isFinite())
        assertTrue(transformed.offsetY.isFinite())

        val fullPage = (0 until phone.columns * phone.rows).map { idx ->
            item(100L + idx, idx % phone.columns, idx / phone.columns).copy(type = ItemType.DEEP_SHORTCUT)
        }
        val visibleDock = (0 until phone.dockCapacity).map { idx ->
            item(200L + idx, idx, 0).copy(type = ItemType.DEEP_SHORTCUT, cell = Cell(0, idx, 0, HOTSEAT))
        }
        val hiddenDock = item(300L, 4, 0).copy(cell = Cell(0, 4, 0, HOTSEAT))
        val arranged = Workspace(phone, listOf(1L), fullPage + visibleDock + hiddenDock)
            .arrange(invisible = setOf(hiddenDock.id))
        assertEquals(listOf(1L), arranged.screens)
        assertEquals(HOTSEAT, arranged.items.single { it.id == hiddenDock.id }.cell.container)
        assertEquals(phone.dockCapacity, arranged.items.count { it.inDock && it.id != hiddenDock.id })
    }

    @Test
    fun fillIconCornerPixelsExtendsRoundedBottomRowAcrossFullWidth() {
        val side = 64
        val pixels = IntArray(side * side)
        val radius = 16
        val leftFill = 0xFFFFFFFF.toInt()
        val rightFill = 0xFFFF8800.toInt()
        val stroke = 0xFFE0E0E0.toInt()
        for (y in 0 until side) {
            for (x in 0 until side) {
                val dx = maxOf(radius - x, x - (side - 1 - radius), 0)
                val dy = maxOf(radius - y, y - (side - 1 - radius), 0)
                val distSq = dx * dx + dy * dy
                if (distSq <= radius * radius) {
                    val onBottomBorder = y == side - 1
                    pixels[y * side + x] = if (onBottomBorder) stroke else if (x < side / 2) leftFill else rightFill
                }
            }
        }
        assertTrue(com.miui.home.ui.fillIconCornerPixels(pixels, side, side))
        // Bottom row must be fully opaque across all columns and free of the 1px border stroke.
        for (x in 0 until side) {
            val px = pixels[(side - 1) * side + x]
            assertEquals(0xFF, (px ushr 24) and 0xFF)
            assertEquals(if (x < side / 2) leftFill else rightFill, px)
        }
        // Full-bleed opaque icons are untouched (fast path returns false).
        val opaque = IntArray(side * side) { leftFill }
        assertFalse(com.miui.home.ui.fillIconCornerPixels(opaque, side, side))
    }
}
