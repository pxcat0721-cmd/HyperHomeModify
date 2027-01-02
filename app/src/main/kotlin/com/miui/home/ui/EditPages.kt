package com.miui.home.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.model.*
import com.miui.home.widget.ClassicClock
import com.miui.home.widget.currentTime
import com.miui.home.widget.themePackage
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.symbol.toImageVector

@Composable
internal fun EditThumbnails(ui: Interactions, state: HomeState, catalog: Catalog, onPick: (Long) -> Unit) {
    val space = state.workspace
    val pages = remember(space.screens, ui.showsSparePage) {
        if (ui.showsSparePage) space.screens + space.nextScreen else space.screens
    }
    val list = rememberLazyListState()
    val active = ui.activePage
    LaunchedEffect(active, pages) {
        val index = pages.indexOf(active)
        if (index < 0) return@LaunchedEffect
        val visible = list.layoutInfo.visibleItemsInfo
        if (visible.none { it.index == index }) list.animateScrollToItem((index - 2).coerceAtLeast(0))
    }
    LazyRow(Modifier.fillMaxWidth().height(108.dp), state = list,
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        items(pages, key = { it }) { page ->
            val selected = page == active
            val hovered = ui.thumbnailTarget == page
            val line = if (selected || hovered) Color.White else Color.Transparent
            val scale by animateFloatAsState(if (hovered) 1.08f else 1f, spring(.85f, 500f))
            val description = stringResource(R.string.edit_page, pages.indexOf(page) + 1)
            DisposableEffect(ui, page) { onDispose { ui.thumbnails.remove(page) } }
            Box(Modifier.size(62.dp, 96.dp).graphicsLayer {
                scaleX = scale
                scaleY = scale
            }.onGloballyPositioned { ui.thumbnails[page] = it.boundsInRoot() }
                .semantics { contentDescription = description; this.selected = selected }
                .border(2.dp, line, RoundedRectangle(10.dp))
                .clip(RoundedRectangle(10.dp)).background(Color.White.copy(if (selected) .28f else .17f))
                .clickable { onPick(page) }.padding(5.dp)) {
                PageContents(ui, state, catalog, page, Modifier.fillMaxSize()) { onPick(page) }
            }
        }
    }
}

@Composable
private fun PageContents(
    ui: Interactions, state: HomeState, catalog: Catalog, page: Long, modifier: Modifier, onPick: () -> Unit,
) {
    val space = state.workspace
    val entries = remember(space, state.hidden, catalog, page) {
        val hidden = catalog.hidden(state)
        space.items.filter { it.onDesktop && it.cell.screen == page && catalog.isItemVisible(state, it, hidden) }
    }
    BoxWithConstraints(modifier) {
        val dx = maxWidth / space.grid.columns
        val dy = maxHeight / space.grid.rows
        val icon = minOf(dx, dy) * .72f
        for (item in entries) key(item.id) {
            val left = dx * item.cell.x + (dx - icon) / 2
            val top = dy * item.cell.y + (dy - icon) / 2
            val width = dx * (item.spanX - 1) + icon
            val height = dy * (item.spanY - 1) + icon
            val position = Modifier.offset(left, top)
            val block = position.size(width, height)
            when {
                item.isFolder -> {
                    val children = rememberVisibleChildren(state, catalog, item.id)
                    FolderIcon(item, children, catalog, width, height, ui.geometry, position, onOpen = onPick)
                }
                item.isWidget && ui.widgetLayers.containsKey(item.id) -> FloatingWidget(ui, item, block)
                item.isClock() -> ClassicClock(currentTime(), null, block)
                item.isWidget -> {
                    val front = if (item.isStack) state.stackTop(item.id) ?: item else item
                    val app = (front.themePackage() ?: front.packageName())?.let(catalog::first)
                    Box(block.background(Color.White.copy(.32f), RoundedRectangle(minOf(width, height) * .16f)),
                        contentAlignment = Alignment.Center) {
                        if (front.icon != null) AppIcon(app, minOf(width, height), item = front)
                        else if (app != null) AppIcon(app, minOf(width, height) * .65f)
                    }
                }
                else -> AppIcon(catalog.resolve(item), minOf(width, height), position, item)
            }
        }
    }
}

@Composable
fun PagePicker(ui: Interactions, state: HomeState, catalog: Catalog, onPick: (Long) -> Unit) {
    val space = state.workspace
    val ink = LocalHomeInk.current
    val grid = rememberLazyGridState()
    val columns = if (ui.geometry.size.width / ui.geometry.density >= 600f) 3 else 2
    var origin by remember { mutableStateOf<Long?>(null) }
    var delta by remember { mutableStateOf(Offset.Zero) }
    var target by remember { mutableIntStateOf(-1) }
    val display = remember(space.screens, origin, target) {
        val moved = origin
        if (moved == null || target !in space.screens.indices) space.screens
        else space.reorderScreen(moved, target).screens
    }
    fun select(id: Long) {
        if (state.locked) return
        ui.home.layout { if (id in it.screens) it.copy(defaultScreen = id) else it }
        ui.panel = Panel.NONE
        onPick(id)
    }
    Column(Modifier.fillMaxSize().background(Color.Black.copy(.13f))
        .clickable(interactionSource = null, indication = null, onClick = ui::back).systemBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) {
            Icon(MiuixIcons.Symbol.ChevronBackward.toImageVector(), stringResource(R.string.back),
                Modifier.align(Alignment.CenterStart).padding(start = 10.dp).size(44.dp)
                    .clickable(onClick = ui::back).padding(10.dp), tint = ink)
            Text(stringResource(R.string.set_home_page), color = ink, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        }
        LazyVerticalGrid(GridCells.Fixed(columns), state = grid, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 34.dp, end = 34.dp, top = 8.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp)) {
            itemsIndexed(display, key = { _, id -> id }) { _, id ->
                val active = id == space.defaultScreen
                val dragging = origin == id
                val position = if (dragging) Modifier else Modifier.animateItem()
                Box(position.zIndex(if (dragging) 2f else 0f).fillMaxWidth().aspectRatio(.55f)
                    .graphicsLayer {
                        if (dragging) {
                            translationX = delta.x
                            translationY = delta.y
                            scaleX = 1.04f
                            scaleY = scaleX
                        }
                    }.pointerInput(id, space.screens, state.locked) {
                        if (state.locked) return@pointerInput
                        var start = Offset.Zero
                        var movement = Offset.Zero
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                ui.haptic()
                                origin = id
                                target = space.screens.indexOf(id)
                                val cell = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
                                start = if (cell == null) Offset.Zero else Offset(cell.offset.x.toFloat(), cell.offset.y.toFloat())
                                movement = Offset.Zero
                                delta = Offset.Zero
                            },
                            onDragCancel = { origin = null; target = -1 },
                            onDragEnd = {
                                val index = target
                                origin = null
                                target = -1
                                if (index >= 0 && index != space.screens.indexOf(id)) {
                                    ui.home.layout { it.reorderScreen(id, index) }
                                }
                            },
                        ) { change, distance ->
                            change.consume()
                            movement += distance
                            val cell = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
                            val point = start + movement
                            val center = point + Offset(size.width / 2f, size.height / 2f)
                            val destination = grid.layoutInfo.visibleItemsInfo.firstOrNull {
                                center.x in it.offset.x.toFloat()..(it.offset.x + it.size.width).toFloat() &&
                                    center.y in it.offset.y.toFloat()..(it.offset.y + it.size.height).toFloat()
                            }
                            if (destination != null) target = destination.index
                            delta = if (cell == null) movement else point - Offset(cell.offset.x.toFloat(), cell.offset.y.toFloat())
                        }
                    }.clip(RoundedRectangle(22.dp)).clickable { select(id) }) {
                    Glass(Modifier.fillMaxSize(), radius = 22.dp, opacity = .24f, light = true, blur = 28.dp) {
                        PageContents(ui, state, catalog, id, Modifier.fillMaxSize().padding(
                            start = 13.dp, end = 13.dp, top = 11.dp, bottom = 29.dp)) { select(id) }
                        if (!state.locked && space.canDeletePage(id)) {
                            Icon(MiuixIcons.Symbol.Delete.toImageVector(), stringResource(R.string.delete_empty_page),
                                Modifier.align(Alignment.Center).size(48.dp)
                                    .clickable { ui.home.layout { it.deleteEmptyPage(id) } }.padding(11.dp), tint = ink)
                        } else if (active) {
                            Icon(MiuixIcons.Symbol.HomeScreen.toImageVector(), stringResource(R.string.default_page),
                                Modifier.align(Alignment.BottomCenter).padding(bottom = 7.dp).size(16.dp), tint = Color.White)
                        }
                    }
                }
            }
        }
    }
}
