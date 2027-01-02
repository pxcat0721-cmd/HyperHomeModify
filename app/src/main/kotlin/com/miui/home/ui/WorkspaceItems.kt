package com.miui.home.ui

import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.pager.PagerState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.capsule.ContinuousCapsule
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.launcher.badgeKey
import com.miui.home.model.*
import com.miui.home.widget.*
import java.time.LocalDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Menu
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.symbol.Symbol
import kotlin.math.roundToInt
import kotlin.math.abs

@Composable
internal fun rememberVisibleChildren(state: HomeState, catalog: Catalog, container: Long) =
    remember(state.workspace.items, state.hidden, catalog, container) {
        catalog.visibleChildren(state, container)
    }

@Composable
fun HomePage(
    ui: Interactions, state: HomeState, catalog: Catalog, page: Long, metrics: Geometry,
    now: LocalDateTime, weather: Weather?, expandedFolder: Long?,
    entrance: (androidx.compose.ui.graphics.GraphicsLayerScope.(Item, Rect) -> Unit)? = null,
) {
    val space = state.workspace
    val items = remember(space.items, page, state.hidden, catalog) {
        val hidden = catalog.hidden(state)
        space.items.filter {
            it.onDesktop && it.cell.screen == page && catalog.isItemVisible(state, it, hidden)
        }
    }
    if (state.simple && page == space.quickCallPage) QuickCallActions(ui, space, metrics)
    if (ui.editing) EmptyCells(items, metrics)
    val badges by ui.home.badges.collectAsStateWithLifecycle()
    val downloads by ui.home.downloads.collectAsStateWithLifecycle()
    val badgeEnabled = state.enabled(Preference.BADGES)
    val activeDisplacement = ui.activeDisplacement(space)
    for (item in items) key(item.id) {
        val showTitle = metrics.showLabel(item)
        val dragHidden = ui.isDragHidden(item.id)
        val slot = activeDisplacement[item.id]?.let { item.copy(cell = it) } ?: item
        val destination = metrics.desktopBounds(slot, showTitle)
        val resize = ui.resizing?.takeIf { it.source.id == item.id }
        val rect = if (ui.activity.pickingGrid) {
            destination
        } else if (ui.editing && (item.isFolder || item.isWidget)) {
            animateRectAsState(
                destination,
                if (dragHidden) snap() else spring(.85f, 510f),
                label = "Item bounds",
            ).value
        } else {
            val coordinates by animateOffsetAsState(
                destination.topLeft,
                if (dragHidden) snap() else spring(.85f, 510f),
                label = "Icon placement",
            )
            Rect(coordinates, destination.size)
        }
        val merging = ui.mergeTarget == item.id
        val lift by animateFloatAsState(if (merging) 1.1f else 1f, spring(.8f, 490f), label = "Merge target")
        val entry = remember(catalog, item) { catalog.resolve(item) }
        val download = if (item.type == ItemType.PROGRESS || item.type == ItemType.APP) {
            val pkg = remember(item, entry) { entry?.packageName ?: item.packageName() }
            downloads[pkg]
        } else null
        val front = if (item.isStack) state.stackTop(item.id) ?: item else item
        val title = if (download != null && item.type == ItemType.PROGRESS) {
            when (download.status) {
                -1 -> stringResource(R.string.download_pending)
                -2 -> stringResource(R.string.downloading)
                -3 -> stringResource(R.string.download_paused)
                -4, 100 -> stringResource(R.string.installing)
                else -> download.title ?: item.title
            }
        } else if (item.isStack) {
            widgetTitle(front, catalog)
        } else if (front.type == ItemType.WIDGET) {
            val widgets = ui.activity.widgets
            if (showTitle) remember(front, widgets.revision) { widgets.title(front) }
            else itemTitle(front, entry)
        } else itemTitle(front, entry)
        val expanded = expandedFolder == item.id
        val hidden = ui.stackPanel?.id == item.id || dragHidden || ui.menuAnchor?.id == item.id
        val faded = hidden || expanded
        val width = (rect.width / metrics.density).dp
        val height = (rect.height / metrics.density).dp
        if (merging) {
            val ring = rect.inflate(5f * metrics.density)
            Box(Modifier.at(ring, metrics).background(LocalHomeInk.current.copy(.18f),
                RoundedRectangle(minOf(width, height) * .30f)))
        }
        val placement = if (item.isStack) rect.translate(-metrics.cellBounds(item).topLeft) else rect
        val touch = state.iconTouch
        // FolmeScale wraps the entire cell, while the touch mask belongs to the artwork.
        val pressed = !item.isWidget && ui.isPressed(item)
        val scalePressed = pressed && !(if (item.isFolder) touch.disableFolderScale else touch.disableIconScale)
        val press = if (!item.isWidget) shortcutScale(scalePressed) else null
        val cellCenter = metrics.cellBounds(item).center.y
        val modifier = Modifier.at(placement, metrics).itemBounds(ui, item).graphicsLayer {
            val motion = ui.home.transitions.motion
            val covered = if (item.isWidget || item.isAppPair) motion.coversWidget(item.id)
                else item.type == ItemType.APP && motion.coversIcon(entry?.packageName, item.id)
            alpha = if (faded || covered) 0f else 1f
            val stretch = resize?.stretch ?: Offset.Zero
            transformOrigin = if (resize == null) TransformOrigin.Center else TransformOrigin(0f, 0f)
            val scale = press?.value ?: 1f
            scaleX = lift * (1f + stretch.x) * scale
            scaleY = lift * (1f + stretch.y) * scale
            translationY = (cellCenter - rect.center.y) * (1f - scale)
            if (entrance != null) entrance(item, rect)
            else ui.activity.userPresent?.project(this, item.id, rect.center.y - cellCenter)
        }
            .semantics {
                contentDescription = title
                onLongClick { ui.longPress(item); true }
            }
        when {
            item.isFolder -> {
                val children = rememberVisibleChildren(state, catalog, item.id)
                FolderIcon(item, children, catalog, (destination.width / metrics.density).dp,
                    (destination.height / metrics.density).dp, metrics, modifier,
                    ui, if (badgeEnabled) badges else emptyMap()) { ui.open(item) }
            }
            item.isStack -> WidgetStack(ui, item, front, width, height, now, weather, modifier.captureWidget(ui, item))
            item.isWidget -> WidgetSurface(ui, item, width, height, now, weather, modifier.captureWidget(ui, item))
            else -> {
                val source = if (item.isLargeIcon || item.isAppPair) modifier.captureWidget(ui, item) else modifier
                val count = if (badgeEnabled && entry != null) badges[badgeKey(entry.packageName, item.profile)] ?: 0 else 0
                val tap = source.shortcutTap(ui, item, pressed && !touch.disableIconMask)
                AppIcon(entry, width, tap, item, count, download?.percent)
            }
        }
        if (showTitle && !faded && resize == null) {
            val textWidth = metrics.cellWidth * item.spanX - 8f
            val position = Modifier.offset {
                IntOffset((rect.center.x - textWidth / 2).roundToInt(), (rect.bottom + metrics.labelGap).roundToInt())
            }.width((textWidth / metrics.density).dp).graphicsLayer {
                val center = rect.bottom + metrics.labelGap + size.height / 2f
                if (press != null) {
                    scaleX = press.value
                    scaleY = scaleX
                    translationY = (cellCenter - center) * (1f - scaleY)
                }
                if (entrance != null) {
                    transformOrigin = TransformOrigin(.5f, (rect.center.y - rect.bottom - metrics.labelGap) / size.height.coerceAtLeast(1f))
                    entrance(item, rect)
                } else ui.activity.userPresent?.project(this, item.id, center - cellCenter)
            }
            IconLabel(title, metrics.text,
                position.itemBounds(ui, item, label = true).clickable(interactionSource = null, indication = null) {
                    ui.open(item)
                }.semantics { onLongClick { ui.longPress(item); true } }, newInstall = item.isNewInstall)
        }
        if (ui.editing && !faded) {
            // Keep RemoteViews and MAML controls out of the edit-mode pointer stream.
            if (item.isWidget) Box(Modifier.at(rect, metrics)
                .clickable(interactionSource = null, indication = null) { ui.open(item) })
            EditHandle(ui, item, rect, metrics)
        }
    }
}

@Composable
private fun Modifier.captureWidget(ui: Interactions, item: Item): Modifier {
    val layer = rememberGraphicsLayer()
    DisposableEffect(ui, item.id, layer) {
        ui.widgetLayers[item.id] = layer
        onDispose { if (ui.widgetLayers[item.id] === layer) ui.widgetLayers.remove(item.id) }
    }
    return drawWithContent {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
    }
}

@Composable
fun FloatingWidget(ui: Interactions, item: Item, modifier: Modifier) {
    val layer = ui.widgetLayers[item.id]
    var saved by remember(item.id) { mutableStateOf<ImageBitmap?>(null) }
    val dragging = ui.isDragHidden(item.id)
    LaunchedEffect(dragging, item.id) {
        // The pager disposes the source layer once a second page has passed.
        // Hold one copy for the duration of a multi-finger move.
        if (dragging && layer != null && !layer.isReleased && layer.size.width > 0 && layer.size.height > 0) {
            saved = runCatching { layer.toImageBitmap() }.getOrNull()
        }
    }
    val fallback = saved
    if (layer != null && !layer.isReleased) Canvas(modifier) {
        if (!layer.isReleased) {
            val sx = size.width / layer.size.width.coerceAtLeast(1)
            val sy = size.height / layer.size.height.coerceAtLeast(1)
            scale(sx, sy, pivot = Offset.Zero) { drawLayer(layer) }
        }
    } else if (fallback != null) {
        Image(fallback, null, modifier, contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
    } else Glass(modifier) {
        Text(itemTitle(item), Modifier.align(Alignment.Center), color = LocalHomeInk.current)
    }
}

@Composable
internal fun widgetTitle(member: Item, catalog: Catalog): String {
    val appName = remember(member.intent, member.provider, catalog) {
        val name = member.parsedIntent()?.getStringExtra("appName")
        val pkg = member.themePackage() ?: member.provider?.substringBefore('/')
        name?.takeIf { it.isNotBlank() } ?: pkg?.let(catalog::first)?.title
    }
    return appName ?: itemTitle(member)
}

@Composable
internal fun WidgetSurface(
    ui: Interactions, item: Item, width: Dp, height: Dp, now: LocalDateTime, weather: Weather?, modifier: Modifier,
    visible: Boolean = true,
) {
    when {
        ui.home.trial != null -> ui.home.trial?.Widget(ui, item, modifier, visible)
        ui.launcherState.simple && item.isClock() -> SimpleClock(now, weather, modifier, ui.activity::openPackage)
        item.gadget?.clearButton == true -> MemoryGadget(ui, item, modifier)
        item.gadget?.searchBar == true -> SearchGadget(ui, item, modifier)
        item.type == ItemType.SERVICE_DELIVERY -> SuggestionWidget(ui, item, now, weather, modifier)
        item.type == ItemType.MAML || item.gadget?.clockSize != null || item.gadget == Gadget.Theme -> {
            SystemMamlWidget(ui, item, modifier, pageVisible = visible) { surface, loading ->
                if (item.gadget == Gadget.FlipClock) {
                    // Legacy "flip" archives have no MAML scene. Keep the clock's touch target.
                    Spacer(surface.pressScale { ui.open(item) })
                } else if (item.gadget == null || !loading) {
                    ThemeSurface(ui, item, now, weather, surface, loading, visible)
                }
            }
        }
        item.type == ItemType.WIDGET -> {
            val page = if (item.onDesktop) item.cell.screen else {
                ui.launcherState.workspace.items.firstOrNull { it.id == item.cell.container }?.cell?.screen
            }
            HostedWidget(item, ui.activity.widgets, width, height, modifier, visible && page == ui.activePage && !ui.editing,
                geometry = ui.geometry)
        }
        else -> ThemeSurface(ui, item, now, weather, modifier)
    }
}

@Composable
private fun ThemeSurface(
    ui: Interactions, item: Item, now: LocalDateTime, weather: Weather?, modifier: Modifier,
    loading: Boolean = false, visible: Boolean = true,
) {
    val tap = modifier.pressScale { ui.open(item) }
    when {
        item.isClock() -> {
            val compact = remember(item.intent) { item.parsedIntent()?.getIntExtra("source", 0) == 1016 }
            ClassicClock(now, weather, tap, if (ui.editing) null else ui.activity::openPackage, compact)
        }
        item.isWeather() -> {
            val location = remember(item.intent) {
                item.parsedIntent()?.getStringExtra(LOCATION_KEY)?.takeIf { it.isNotBlank() }
            }
            WeatherCard(if (location == null) weather else currentWeather(location), tap)
        }
        else -> ThemeWidget(ui, item, now, weather, modifier, loading = loading, pageVisible = visible)
    }
}

// Both ShortCutCommonMixin and FolderIconGetxController use FolmeScale's default spring.
internal const val shortcutPressedScale = .90f
internal val shortcutPressSpring = spring<Float>(.90f, 39.47842f / (.30f * .30f), .003f)
internal const val previewPressAlpha = .18f
internal val previewPressSpring = spring<Float>(.95f, 39.47842f / (.35f * .35f), .75f / 256f)
internal val shortcutPressTint = Color(0x2E000000)
internal val shortcutPressMask by lazy { ColorFilter.tint(shortcutPressTint, BlendMode.SrcAtop) }

@Composable
internal fun Interactions.isPressed(item: Item) = remember(this, item.id) {
    derivedStateOf { pressedId == item.id }
}.value

@Composable
private fun shortcutScale(pressed: Boolean): State<Float> {
    val target = if (pressed) shortcutPressedScale else 1f
    return animateFloatAsState(target, shortcutPressSpring, label = "Shortcut press")
}

@Composable
internal fun Modifier.shortcutPress(ui: Interactions, item: Item): Modifier {
    val touch = ui.launcherState.iconTouch
    val pressed = ui.isPressed(item)
    return shortcutTap(ui, item, pressed && !touch.disableIconMask, shortcutScale(pressed && !touch.disableIconScale))
}

private fun Modifier.shortcutTap(ui: Interactions, item: Item, pressed: Boolean, scale: State<Float>? = null): Modifier =
    graphicsLayer {
        scaleX = scale?.value ?: 1f
        scaleY = scaleX
        if (pressed) outsets = LayerOutsets(8.dp)
        colorFilter = if (pressed) shortcutPressMask else null
    }.clickable(interactionSource = null, indication = null) { ui.open(item) }

@Composable
fun Modifier.pressScale(onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) .89f else 1f, spring(.76f, 760f))
    return graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = interaction, indication = null, onClick = onClick)
}

@Composable
private fun EmptyCells(items: List<Item>, geometry: Geometry) {
    val ink = LocalHomeInk.current
    val page = items.firstOrNull()?.cell?.screen ?: 0
    for (y in 0 until geometry.grid.rows) {
        for (x in 0 until geometry.grid.columns) {
            val cell = Cell(page, x, y)
            if (items.any { it.covers(cell) }) continue
            val rect = geometry.desktopBounds(Item(0, "", cell = cell), true)
            Box(Modifier.at(rect, geometry).border(1.4.dp, ink.copy(.065f), RoundedRectangle(14.dp)))
        }
    }
}

@Composable
internal fun EditHandle(ui: Interactions, item: Item, rect: Rect, metrics: Geometry) {
    val d = metrics.density
    val selected = item.id in ui.selected
    val position = Modifier.offset {
        val top = if (item.isClock()) 21f else 7f
        IntOffset((rect.right - 13f * d).roundToInt(), (rect.top - top * d).roundToInt())
    }
    if (item.isWidget || item.isShortcut) {
        val color = when {
            item.isWidget -> Color(0xFFFF3B30)
            selected -> Color(0xFF3388FF)
            else -> Color.Black.copy(.15f)
        }
        Canvas(position.size(21.dp).background(color, ContinuousCapsule).border(1.5.dp, Color.White, ContinuousCapsule)
            .clickable { if (item.isWidget) ui.remove(setOf(item.id)) else ui.select(item) }) {
            if (item.isWidget) drawLine(Color.White, Offset(size.width * .29f, center.y),
                Offset(size.width * .71f, center.y), 2.dp.toPx(), StrokeCap.Round)
            else if (selected) {
                val mid = Offset(size.width * .42f, size.height * .68f)
                drawLine(Color.White, Offset(size.width * .25f, center.y), mid, 1.6.dp.toPx(), StrokeCap.Round)
                drawLine(Color.White, mid, Offset(size.width * .75f, size.height * .35f), 1.6.dp.toPx(), StrokeCap.Round)
            }
        }
    }
    val canResize = item.type == ItemType.WIDGET && remember(item, ui.activity.widgets.revision) {
        (ui.activity.widgets.info(item)?.resizeMode ?: 0) != 0
    }
    if (item.isFolder && !ui.tablet || canResize) {
        val name = stringResource(R.string.resize)
        val resize = ui.resizing?.takeIf { it.source.id == item.id }
        Canvas(Modifier.offset {
            val pull = resize?.stretch ?: Offset.Zero
            IntOffset((rect.right + rect.width * pull.x - 22 * d).roundToInt(),
                (rect.bottom + rect.height * pull.y - 22 * d).roundToInt())
        }.size(25.dp).semantics {
            contentDescription = name
            onClick { ui.customize = item; true }
        }) {
            drawArc(Color.White, 0f, 90f, false, style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 5.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

@Composable
fun Hotseat(ui: Interactions, state: HomeState, catalog: Catalog, metrics: Geometry, expandedFolder: Long?) {
    val dock = rememberVisibleChildren(state, catalog, HOTSEAT)
    if (metrics.tablet) DesktopDock(ui, metrics, dock.size)
    else metrics.phoneDockPlate?.let { plate ->
        val radius = (plate.height * .31f / metrics.density).dp
        WorkspaceGlass(
            Modifier.at(plate, metrics).graphicsLayer {
                ui.activity.userPresent?.project(this, UnlockProjection.DOCK_BAR)
            },
            radius,
            RoundedRectangle(radius),
        ) {}
    }
    if (metrics.divider || metrics.mirror != null) RelayDock(ui, catalog, metrics, dock.size)
    val badges by ui.home.badges.collectAsStateWithLifecycle()
    val downloads by ui.home.downloads.collectAsStateWithLifecycle()
    dock.forEachIndexed { index, item ->
        key(item.id) {
            val entry = catalog.resolve(item)
            val cx = metrics.dockX(index, dock.size)
            val size = metrics.dockIcon(dock.size)
            val rect = Rect(cx - size / 2, metrics.dockY - size / 2, cx + size / 2, metrics.dockY + size / 2)
            val side = (size / metrics.density).dp
            val title = itemTitle(item, entry)
            val touch = state.iconTouch
            val dragHidden = ui.isDragHidden(item.id)
            val press = if (item.isFolder) shortcutScale(ui.isPressed(item) && !touch.disableFolderScale) else null
            val modifier = Modifier.at(rect, metrics).itemBounds(ui, item)
                .graphicsLayer {
                    scaleX = press?.value ?: 1f
                    scaleY = scaleX
                    val covered = ui.home.transitions.motion.coversIcon(entry?.packageName, item.id)
                    alpha = if (covered || dragHidden || ui.menuAnchor?.id == item.id || expandedFolder == item.id) 0f else 1f
                    ui.activity.userPresent?.project(this, item.id)
                }
                .semantics { contentDescription = title; onLongClick { ui.longPress(item); true } }
            if (metrics.laptop && entry != null) RunningIndicator(ui, entry, rect, metrics)
            if (item.isFolder) FolderIcon(item, rememberVisibleChildren(state, catalog, item.id), catalog, side, side,
                metrics, modifier, ui, if (state.enabled(Preference.BADGES)) badges else emptyMap()) { ui.open(item) }
            else AppIcon(entry, side, modifier.shortcutPress(ui, item)
                .dockDrag(ui.appDock, entry?.takeIf { item.type == ItemType.APP && !item.isAppPair }, cx), item,
                badge = if (state.enabled(Preference.BADGES) && entry != null) badges[badgeKey(entry.packageName, item.profile)] ?: 0 else 0,
                progress = downloads[entry?.packageName ?: item.packageName()]?.percent)
        }
    }
}

@Composable
fun Indicator(ui: Interactions, state: HomeState, metrics: Geometry, pager: PagerState, pageOffset: Int) {
    var paging by remember { mutableStateOf(false) }
    LaunchedEffect(pager.isScrollInProgress, ui.pagingDrag) {
        if (pager.isScrollInProgress || ui.pagingDrag) paging = true
        else if (paging) {
            delay(465)
            paging = false
        }
    }
    val edit = ui.editing || ui.activity.pickingGrid
    val y = if (edit) metrics.size.height * .826f else metrics.indicatorY
    val ink = LocalHomeInk.current
    val count = state.workspace.screens.size + if (ui.showsSparePage) 1 else 0
    val assistant = !metrics.tablet && ui.activity.primary && state.enabled(Preference.ASSISTANT) && !edit
    if (metrics.fullSearch && !edit) DesktopSearchBar(ui, metrics)
    val showDots = if (state.simple) paging || ui.draggingId != null else edit || !metrics.capsule || paging
    val reveal by animateFloatAsState(if (showDots) 1f else 0f, spring(.96f, 620f), label = "Page indicator")
    val height = (30 * metrics.unit / metrics.density).dp
    Box(Modifier.fillMaxWidth().offset { IntOffset(0, (y - 15 * metrics.unit).roundToInt()) }
        .height(height).graphicsLayer {
            if (!edit && ui.editZoom.followProgress > 0f) {
                scaleX = editProjection(size.width, 60f * .3f * ui.editZoom.followProgress)
                scaleY = scaleX
                translationY = (y - metrics.size.height * .5f) * (scaleX - 1f)
            }
            ui.activity.userPresent?.project(this, UnlockProjection.INDICATOR)
        },
        contentAlignment = Alignment.Center) {
        if (metrics.capsule && !edit && reveal < .999f) {
            Box(Modifier.graphicsLayer {
                alpha = 1f - reveal
                scaleX = 1f - .18f * reveal
                scaleY = scaleX
            }) { SearchCapsule(ui, metrics) }
        }
        if (showDots || reveal > .001f) Row(
            Modifier.graphicsLayer {
                alpha = reveal
                scaleX = .84f + .16f * reveal
                scaleY = scaleX
            }.clickable(enabled = showDots && ui.desktop == null && !state.simple && !ui.activity.pickingGrid,
                interactionSource = null, indication = null) {
                ui.panel = Panel.PAGES
            }.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val first = if (assistant) -1 else 0
            for (index in first until count) {
                Box(Modifier.size(16.dp).graphicsLayer {
                    val page = pager.currentPage - pageOffset + pager.currentPageOffsetFraction
                    val selected = (1f - abs(page - index)).coerceIn(0f, 1f)
                    alpha = .33f + .67f * selected
                }, contentAlignment = Alignment.Center) {
                    if (index < 0) Symbol(MiuixIcons.Symbol.Menu, null, Modifier.size(10.dp), tint = ink)
                    else Box(Modifier.size(6.5.dp).background(ink, ContinuousCapsule))
                }
            }
        }
    }
}

@Composable
private fun SearchCapsule(ui: Interactions, metrics: Geometry) {
    val ink = LocalHomeInk.current
    val unit = metrics.unit / metrics.density
    val assistant = metrics.search == "3"
    val label = stringResource(if (assistant) R.string.search_xiaoai else R.string.search)
    val action = Modifier.size(((if (assistant) 73f else 61f) * unit).dp, (30f * unit).dp).pressScale {
        if (assistant) ui.activity.askXiaoAi("small") else ui.showSearch()
    }
    WorkspaceGlass(action, (15f * unit).dp, ContinuousCapsule, classic = ClassicBlur.Indicator) {
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((3 * unit).dp)) {
            if (assistant) AssistantMark(Modifier.size((15f * unit).dp), ink)
            else {
                val suffix = if (ink == Color.Black) "_dark" else ""
                val icon = Modifier.size((14f * unit).dp)
                Illustration("search_indicator_icon$suffix.webp", icon) {
                    Symbol(MiuixIcons.Symbol.Search, null, icon, weight = 540f, tint = ink)
                }
            }
            Text(label, color = ink, fontSize = (12f * unit).sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Normal, maxLines = 1)
        }
    }
}

@Composable
private fun AssistantMark(modifier: Modifier, ink: Color) {
    val suffix = if (ink == Color.Black) "_dark" else ""
    Illustration("super_xiaoai_indicator_icon$suffix.webp", modifier) {
        Symbol(MiuixIcons.Symbol.Ai, null, modifier, tint = ink)
    }
}

@Composable
fun DragSurface(ui: Interactions, catalog: Catalog) {
    val active = ui.drag
    val settling = if (active == null) ui.settlingDrop else null
    val drag = active ?: settling?.drag ?: return
    val item = drag.item
    val width = with(LocalDensity.current) { drag.bounds.width.toDp() }
    val height = with(LocalDensity.current) { drag.bounds.height.toDp() }
    val removing = active != null && ui.overRemoveArea(active.center)
    val dragScale by animateFloatAsState(if (removing) .81f else 1.08f, spring(.79f, 490f), label = "Dragged item")
    val settleProgress = remember(settling) { Animatable(0f) }
    val speed = ui.launcherState.durationScale.coerceAtLeast(.01f)
    if (settling != null) {
        LaunchedEffect(settling) {
            settleProgress.animateTo(
                1f,
                spring(dampingRatio = .86f, stiffness = 520f / (speed * speed)),
            )
            if (settling.expectsWorkspaceChange && ui.launcherState.workspace === settling.baselineWorkspace) {
                withTimeoutOrNull(450L) {
                    ui.home.state.first { next ->
                        val current = if (ui.desktop != null) next?.savedLayouts?.get(LAPTOP_APPS) else next?.workspace
                        current !== settling.baselineWorkspace
                    }
                }
            }
            // Allow two frames with dragHidden == true so HomePage snaps its animated slot before reveal.
            withFrameNanos { }
            withFrameNanos { }
            if (ui.settlingDrop === settling) ui.settlingDrop = null
        }
    }
    val position = Modifier.graphicsLayer {
        val w = drag.bounds.width.coerceAtLeast(1f)
        val h = drag.bounds.height.coerceAtLeast(1f)
        if (active != null) {
            translationX = active.center.x - w * .5f
            translationY = active.center.y - h * .5f
            scaleX = dragScale
            scaleY = dragScale
            alpha = 1f
        } else if (settling != null) {
            val p = settleProgress.value
            val dest = settling.targetRect
            val cx = drag.center.x + (dest.center.x - drag.center.x) * p
            val cy = drag.center.y + (dest.center.y - drag.center.y) * p
            val endScaleX = if (settling.mergeInto) .55f else dest.width / w
            val endScaleY = if (settling.mergeInto) .55f else dest.height / h
            translationX = cx - w * .5f
            translationY = cy - h * .5f
            scaleX = settling.startScale + (endScaleX - settling.startScale) * p
            scaleY = settling.startScale + (endScaleY - settling.startScale) * p
            alpha = if (settling.mergeInto) (1f - ((p - .55f) / .45f).coerceIn(0f, 1f)) else 1f
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        if (active != null && !ui.editing && !item.isFolder) {
            Box(Modifier.fillMaxWidth().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
                val color = if (removing) Color(0xFFEE3D36) else Color.White
                Glass(Modifier.padding(top = 16.dp).size(78.dp, 34.dp), 17.dp, ContinuousCapsule) {
                    Symbol(MiuixIcons.Symbol.Delete, stringResource(if (drag.source == null) R.string.remove else R.string.cancel),
                        Modifier.align(Alignment.Center).size(22.dp), tint = color)
                }
            }
        }
        val batch = settling?.batch ?: ui.selected
        if (item.id in batch && batch.size > 1) {
            val stack = remember(batch, item.id) {
                ui.launcherState.workspace.items.filter { it.id in batch && it.id != item.id }.take(2)
            }
            stack.asReversed().forEachIndexed { index, extra ->
                val offset = 5.dp * (stack.size - index)
                AppIcon(catalog.resolve(extra), width, position.offset(offset, -offset).alpha(.85f), extra)
            }
        }
        when {
            item.isFolder -> FolderIcon(item, rememberVisibleChildren(ui.launcherState, catalog, item.id), catalog, width, height,
                ui.geometry, position) {}
            item.isWidget -> FloatingWidget(ui, item, position.size(width, height))
            drag.source?.icon != null -> Image(drag.source.icon.asImageBitmap(), null, position.size(width))
            else -> AppIcon(catalog.resolve(item), width, position, item)
        }
        if (item.id in batch && batch.size > 1) {
            Box(position.offset(width - 12.dp, (-12).dp).size(24.dp).background(Color(0xFF3287FF), ContinuousCapsule),
                contentAlignment = Alignment.Center) {
                Text(batch.size.toString(), color = Color.White, fontSize = 13.sp)
            }
        }
    }
}
