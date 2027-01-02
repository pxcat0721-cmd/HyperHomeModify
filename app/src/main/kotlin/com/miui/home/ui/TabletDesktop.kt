package com.miui.home.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import com.kyant.capsule.ContinuousCapsule
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.model.AppEntry
import com.miui.home.model.Catalog
import com.miui.home.model.HOTSEAT
import com.miui.home.model.HomeState
import com.miui.home.model.Item
import com.miui.home.model.LAPTOP_APPS
import com.miui.home.model.Workspace
import com.miui.home.recents.SpringMotion
import com.miui.home.recents.RecentTask
import com.miui.home.recents.TaskRepository
import com.miui.home.widget.Weather
import java.time.LocalDateTime
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.HomeButton
import top.yukonga.miuix.kmp.icon.symbol.RecentTasks
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Widget
import top.yukonga.miuix.kmp.symbol.Symbol

@Composable
internal fun recentDockTasks(ui: Interactions, state: HomeState, catalog: Catalog): List<RecentTask> {
    val repository = remember(ui) { TaskRepository(ui.activity) }
    DisposableEffect(repository) { onDispose { repository.release() } }
    val overview by ui.home.overview.collectAsStateWithLifecycle()
    val split by ui.home.splitScreen.homeStage.collectAsStateWithLifecycle()
    val running by ui.home.desktopWindows.running.collectAsStateWithLifecycle()
    var recent by remember(ui) { mutableStateOf(emptyList<RecentTask>()) }
    val scope = rememberCoroutineScope()
    LifecycleStartEffect(catalog, overview, running, ui.home.overviewMotion.taskRevision) {
        val job = scope.launch {
            runCatching { repository.tasks() }.onSuccess { recent = it }
        }
        onStopOrDispose { job.cancel() }
    }
    return remember(state.workspace.items, state.hidden, state.laptop, recent, catalog, split) {
        val fixed = catalog.visibleChildren(state, HOTSEAT).mapNotNull { catalog.resolve(it)?.key }.toSet()
        val hidden = catalog.hidden(state)
        recent.filter { task ->
            val entry = task.app ?: return@filter false
            !task.contains(split?.taskId) && entry.key.key !in hidden && (entry.key !in fixed || task.panes.isNotEmpty())
        }.distinctBy { if (it.panes.isEmpty()) it.lockKey else "split:${it.id}" }
            .take(if (state.laptop) 10 else 3)
    }
}

@Composable
internal fun DesktopDock(ui: Interactions, metrics: Geometry, count: Int) {
    val home = ui.home
    val overview = home.overviewMotion
    val side = metrics.dockIcon(count)
    val plate = metrics.dockPlate(count)
    val radius = (plate.height * .31f / metrics.density).dp
    WorkspaceGlass(Modifier.at(plate, metrics), radius, RoundedRectangle(radius)) {}
    val action = metrics.lastFunctionIndex
    val last = metrics.dockEndIndex(count)
    val ink = LocalHomeInk.current
    val tone = if (ink == Color.White) "dark" else "light"
    val buttons = buildList {
        if (metrics.assistantIcon) add(metrics.dockStartIndex to "xiaoai")
        if (metrics.searchIcon) add(action to "search")
        if (metrics.laptop) {
            add(action to "allapps")
            add(last - 1 to "recents")
            add(last to "home")
        }
    }
    for ((slot, icon) in buttons) {
        val center = Offset(metrics.dockX(slot, count), metrics.dockY)
        val label = stringResource(when (icon) {
            "allapps" -> R.string.all_applications
            "xiaoai" -> R.string.search_xiaoai
            "search" -> R.string.search
            "home" -> R.string.home
            else -> R.string.recent_tasks
        })
        val modifier = Modifier.at(Rect(center, side / 2), metrics).semantics { contentDescription = label }.pressScale {
            ui.appDock?.hide()
            when (icon) {
                "xiaoai" -> ui.activity.askXiaoAi("dock")
                "search" -> ui.showSearch()
                "allapps" -> {
                    val open = ui.panel != Panel.DRAWER
                    overview.close()
                    ui.homePressed()
                    if (open) ui.panel = Panel.DRAWER
                }
                "home" -> {
                    val reenter = !overview.inline && !ui.canGoBack
                    overview.close()
                    ui.homePressed()
                    if (reenter) home.desktopWindows.returnToDesktop()
                }
                else -> {
                    ui.homePressed()
                    if (overview.inline) overview.close() else overview.show()
                }
            }
        }
        Illustration("ic_dock_${icon}_${tone}_blur.svg", modifier, side.roundToInt().coerceAtLeast(1)) {
            val symbol = when (icon) {
                "xiaoai" -> MiuixIcons.Symbol.Ai
                "search" -> MiuixIcons.Symbol.Search
                "allapps" -> MiuixIcons.Symbol.Widget
                "home" -> MiuixIcons.Symbol.HomeButton
                else -> MiuixIcons.Symbol.RecentTasks
            }
            Symbol(symbol, null, modifier.padding(8.dp), tint = ink)
        }
    }
    if (metrics.recentDock.isEmpty()) return
    val repository = remember(ui) { TaskRepository(ui.activity) }
    DisposableEffect(repository) { onDispose { repository.release() } }
    metrics.recentDock.forEachIndexed { index, task ->
        val entry = task.app ?: return@forEachIndexed
        val x = metrics.dockX(count + metrics.relayItems.size + index, count)
        val rect = Rect(Offset(x, metrics.dockY), side / 2)
        val modifier = Modifier.at(rect, metrics).semantics { contentDescription = entry.title }
            .pressScale {
                ui.appDock?.hide()
                overview.close()
                ui.homePressed()
                val launch = {
                    if (!repository.open(task)) ui.activity.launch(entry.item(), null)
                }
                if (metrics.laptop) home.desktopWindows.hideOrLaunch(entry, launch) else launch()
            }
        val pair = if (task.panes.size == 2) {
            val first = task.panes[0]
            val second = task.panes[1]
            if (first.task.app != null && second.task.app != null) {
                home.splitScreen.shortcut(first.task.app, second.task.app, first.bounds.left != second.bounds.left)
            } else null
        } else null
        val iconSize = (side / metrics.density).dp
        val target = if (task.panes.isEmpty()) modifier.dockDrag(ui.appDock, entry, x) else modifier
        AppIcon(task.panes.firstOrNull()?.task?.app ?: entry, iconSize, target, pair)
        if (metrics.laptop) RunningIndicator(ui, entry, rect, metrics)
    }
}

@Composable
internal fun RunningIndicator(ui: Interactions, entry: AppEntry, rect: Rect, metrics: Geometry) {
    val windows by ui.home.desktopWindows.running.collectAsStateWithLifecycle()
    if (entry.packageName to entry.userId !in windows) return
    val unit = metrics.unit
    val y = minOf(rect.bottom + unit * 3.5f, metrics.dockY + rect.height * .675f - unit * 1.5f)
    Box(Modifier.at(Rect(rect.center.x - 5 * unit, y - unit * 1.5f, rect.center.x + 5 * unit, y + unit * 1.5f), metrics)
        .background(LocalHomeInk.current, ContinuousCapsule))
}

private class AppRows(rows: Int) {
    private class Row {
        var value by mutableFloatStateOf(0f)
        var velocity = 0f
    }

    private val slots = List(rows) { Row() }

    fun progress(index: Int) = slots.getOrNull(index)?.value ?: 1f

    suspend fun move(open: Boolean, landscape: Boolean, speed: Float) {
        val response = if (landscape) .28 else .30
        val motion = SpringMotion(.95, response)
        val target = if (open) 1f else 0f
        val launch = withFrameNanos { it }
        var last = 0f
        val fresh = open && slots.all { it.value == 0f }
        do {
            val elapsed = withFrameNanos { (it - launch) / 1_000_000_000f / speed }
            for ((row, track) in slots.withIndex()) {
                val delay = if (fresh) .1f + .1f * row / slots.lastIndex.coerceAtLeast(1) else 0f
                val step = elapsed - maxOf(last, delay)
                if (step <= 0f) continue
                val position = motion.position(step, track.value, target, track.velocity)
                track.velocity = motion.velocity(step, track.value, target, track.velocity)
                track.value = position.coerceIn(0f, 1f)
            }
            last = elapsed
        } while (last < .72f)
        for (track in slots) {
            track.value = target
            track.velocity = 0f
        }
    }
}

@Composable
internal fun LaptopApps(
    host: Interactions, state: HomeState, catalog: Catalog, metrics: Geometry, now: LocalDateTime, weather: Weather?,
) {
    val apps = state.savedLayouts[LAPTOP_APPS] ?: return
    val ui = remember(host) { Interactions(host.activity, host) }
    ui.geometry = metrics
    val field = rememberTextFieldState()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val query = field.text.toString().trim()
    val hidden = catalog.hidden(state)
    val results = remember(catalog, query, hidden) {
        if (query.isBlank()) emptyList()
        else catalog.entries.filter { it.key.key !in hidden && it.matches(query) }
    }
    val space = remember(apps, results, query) {
        if (query.isEmpty()) apps else {
            val entries = results.mapIndexed { index, entry -> entry.item(-2L - index) }
            Workspace(apps.grid, items = entries).arrange()
        }
    }
    val active = remember(state, space) { state.copy(workspace = space) }
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { space.screens.size + if (ui.draggingId != null) 1 else 0 }
    var folderPage by remember { mutableStateOf<Long?>(null) }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val open = host.panel == Panel.DRAWER
    val rows = remember(metrics.grid) { AppRows(metrics.grid.rows) }
    val dockCount = rememberVisibleChildren(state, catalog, HOTSEAT).size
    val launch = Offset(metrics.dockX(metrics.lastFunctionIndex, dockCount), metrics.dockY)
    val folder = space.items.firstOrNull { it.isFolder && it.id == ui.folderId }
    var visibleFolder by remember { mutableStateOf<Item?>(null) }
    val motion = remember { FolderMotion() }
    val dragTarget by remember(ui) { derivedStateOf { ui.dropTarget() } }
    SideEffect {
        ui.activePage = space.screens.getOrNull(pager.currentPage) ?: space.nextScreen
    }
    LaunchedEffect(folder?.id) {
        if (folder != null) visibleFolder = folder
        if (visibleFolder != null) motion.play(folder != null, state.durationScale, ui.folderChangeNanos)
        if (folder == null) visibleFolder = null
    }
    LaunchedEffect(open, rows) {
        if (!open) {
            focusManager.clearFocus()
            ui.homePressed()
        }
        rows.move(open, metrics.size.width > metrics.size.height, state.durationScale)
    }
    LaunchedEffect(query) {
        if (query.isNotEmpty() || pager.currentPage >= space.screens.size) pager.scrollToPage(0)
    }
    LaunchedEffect(folderPage, space.screens) {
        val target = folderPage ?: return@LaunchedEffect
        val index = space.screens.indexOf(target)
        if (index >= 0) {
            pager.animateScrollToPage(index)
            folderPage = null
        }
    }
    LaunchedEffect(ui.menu) {
        if (ui.menu == null) {
            if (ui.menuAnchor != null && ui.drag == null) delay(350)
            ui.menuAnchor = null
        }
    }
    LaunchedEffect(dragTarget, ui.draggingId) {
        val target = dragTarget
        if (target == null || ui.draggingId == null) {
            ui.mergeTarget = null
            ui.displacement = emptyMap()
        } else {
            delay(if (target.partner == null) 145 else 110)
            ui.preview(target)
            if (target.cell.container > 0) {
                delay(410)
                ui.enterFolder(target.cell.container)
            }
        }
    }
    BackHandler(open) {
        when {
            ui.canGoBack -> ui.back()
            query.isNotEmpty() -> { field.clearText(); focusManager.clearFocus() }
            else -> host.homePressed()
        }
    }
    val gestures = if (query.isEmpty() && open) Modifier.homeGestures(ui, pager, 0, direction, scope) else Modifier
    Box(Modifier.fillMaxSize().then(gestures)) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val blur = maxOf(motion.backdrop, if (ui.menu != null) 1f else 0f)
            setHomeBlur(44f * blur)
            alpha = 1f - blur * .1f
        }) {
            HorizontalPager(
                state = pager, modifier = Modifier.fillMaxSize(),
                userScrollEnabled = ui.drag == null && ui.folderId == null && !ui.inModal,
                key = { space.screens.getOrNull(it) ?: space.nextScreen },
            ) { index ->
                val id = space.screens.getOrNull(index) ?: space.nextScreen
                Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null) {
                    if (query.isNotEmpty()) field.clearText() else host.homePressed()
                }) {
                    HomePage(ui, active, catalog, id, metrics, now, weather, visibleFolder?.id) { item, rect ->
                        val progress = rows.progress(item.cell.y)
                        val delta = launch - rect.center
                        translationX = delta.x * (1f - progress)
                        translationY = delta.y * (1f - progress)
                        scaleX *= progress
                        scaleY *= progress
                        alpha *= progress
                    }
                }
            }
            val ink = LocalHomeInk.current
            if (query.isNotEmpty() && results.isEmpty()) {
                top.yukonga.miuix.kmp.basic.Text(stringResource(R.string.no_results), Modifier.align(Alignment.Center), color = ink)
            }
            val searchY = maxOf(metrics.status, ((metrics.top + metrics.status - 44f * metrics.unit) / 2f).roundToInt())
            CompositionLocalProvider(LocalDensity provides launcherDensity()) {
                DrawerSearch(field, focus, Color.White,
                    Modifier.align(Alignment.TopCenter).offset { IntOffset(0, searchY) }
                        .widthIn(max = 368.dp).fillMaxWidth().padding(horizontal = 12.dp).graphicsLayer {
                            alpha = host.drawerProgress
                        }, {}, laptop = true) {
                    results.firstOrNull()?.let { ui.open(it.item()) }
                }
            }
            if (space.screens.size > 1) Indicator(ui, active, metrics, pager, 0)
        }
        visibleFolder?.let {
            FolderShade(motion)
            FolderSurface(ui, it, active, catalog, metrics, motion)
        }
        ui.menuAnchor?.let { key(it.id) { ShortcutMenu(ui, it, catalog) } }
        ui.customize?.takeIf { it.isFolder }?.let { item ->
            FolderEditor(ui, item, catalog) { folderPage = it }
        }
        if (ui.drag != null || ui.settlingDrop != null) DragSurface(ui, catalog)
    }
}
