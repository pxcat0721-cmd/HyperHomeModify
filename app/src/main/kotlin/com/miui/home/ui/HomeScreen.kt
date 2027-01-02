package com.miui.home.ui

import com.miui.home.MotionScene

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import kotlinx.coroutines.CancellationException
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.miui.home.R
import com.miui.home.BuildConfig
import com.miui.home.home
import com.miui.home.launcher.LauncherOverlayConnection
import com.miui.home.launcher.AssistantOverlay.Blur
import com.miui.home.launcher.Launcher
import com.miui.home.launcher.SecondaryDisplayLauncher
import com.miui.home.recents.SpringMotion
import com.miui.home.recents.SwitchPreviewLayer
import com.miui.home.recents.Overview
import com.miui.home.recents.OverviewMotion
import com.miui.home.recents.DockHints
import com.miui.home.model.*
import com.miui.home.widget.currentTime
import com.miui.home.widget.currentWeather
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun HomeScreen(activity: Launcher) {
    val home = activity.home
    val state by home.state.collectAsStateWithLifecycle()
    val installed by home.catalog.collectAsStateWithLifecycle()
    val failed by home.lastFailure.collectAsStateWithLifecycle()
    val data = state
    if (data == null) {
        if (failed) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Glass(Modifier.clickable { home.initialize() }) {
                Text(stringResource(R.string.load_failed) + " · " + stringResource(R.string.retry),
                    Modifier.padding(20.dp), color = LocalHomeInk.current)
            }
        }
        return
    }
    val trial = home.trial
    val ui = remember(activity, data.laptop, trial) { Interactions(activity) }
    if (trial != null && activity.primary) DisposableEffect(ui, trial) {
        trial.ui = ui
        onDispose { if (trial.ui === ui) trial.ui = null }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val available = IntSize(constraints.maxWidth, constraints.maxHeight)
        if (activity is SecondaryDisplayLauncher) {
            CompositionLocalProvider(LocalDensity provides (activity.panelDensity ?: LocalDensity.current)) {
                ui.geometry = rememberGeometry(available, data, secondary = true)
                LaunchedEffect(activity.homeEvents, activity.workEvents) {
                    ui.homePressed()
                    ui.panel = Panel.DRAWER
                    ui.drawerProgress = 1f
                    ui.workOnly = activity.intent.action == android.content.Intent.ACTION_SHOW_WORK_APPS
                }
                BackHandler {
                    if (ui.drawerMenu != null) ui.drawerMenu = null
                    else if (activity.display?.displayId == android.view.Display.DEFAULT_DISPLAY) activity.finish()
                }
                AppDrawer(ui, data, installed, search = false)
            }
        } else {
            val pickingGrid = activity.pickingGrid
            val original = data.workspace.grid
            var proposed by rememberSaveable(pickingGrid, original.toString()) { mutableStateOf(original.toString()) }
            var displayed by remember(pickingGrid, original) { mutableStateOf(original.toString()) }
            val preview = remember(pickingGrid, original) { Animatable(1f) }
            LaunchedEffect(proposed, pickingGrid) {
                if (!pickingGrid) return@LaunchedEffect
                if (displayed != proposed) {
                    preview.animateTo(0f, tween((160 * data.durationScale).roundToInt()))
                    displayed = proposed
                }
                preview.animateTo(1f, spring(.83f, 322f / (data.durationScale * data.durationScale), .0005f))
            }
            val split = if (ui.tablet && !data.laptop && !data.simple && !pickingGrid) {
                home.splitScreen.homeStage.collectAsStateWithLifecycle().value?.takeIf {
                    it.root.width() == available.width && it.root.height() == available.height
                }
            } else null
            val rtl = LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
            val shown = remember(data, displayed, pickingGrid, split, rtl, available) {
                when {
                    split != null && available.width > available.height -> {
                        val grid = tabletGrid(split.bounds.width() > split.bounds.height())
                        data.copy(workspace = data.workspace.rotateTablet(grid, rtl))
                    }
                    !pickingGrid -> data
                    else -> data.setting(Preference.GRID, displayed) ?: data
                }
            }
            val showRelay = ui.tablet && !shown.simple && !pickingGrid
            val relays = if (showRelay) visibleRelayTasks(shown, installed).take(2) else emptyList()
            val mirror = if (showRelay) home.mirror.desktop.collectAsStateWithLifecycle().value.takeIf { it.showIcon } else null
            val recentDock = if (showRelay) recentDockTasks(ui, shown, installed) else emptyList()
            val geometry = rememberGeometry(available, shown, relays = relays, mirror = mirror, recentDock = recentDock,
                split = split)
            ui.geometry = geometry
            val resize = ui.resizing
            val layout = if (resize == null || !ui.editing || resize.preview.grid != original) shown
                else shown.copy(workspace = resize.preview)
            key(ui) { WorkspaceSurface(ui, layout, installed, geometry) { preview.value } }
            if (pickingGrid) GridPicker(geometry, original, Grid.parse(proposed) ?: original,
                { proposed = it.toString() }, activity::finishGridPicker)
        }
    }
}

@Composable
private fun WorkspaceSurface(
    ui: Interactions, state: HomeState, catalog: Catalog, metrics: Geometry, previewAmount: () -> Float,
) {
    val activity = ui.activity
    val space = state.workspace
    val predictions = activity.primary && space.items.any(state::predicts)
    DisposableEffect(activity, predictions) {
        val service = ui.home.folderPredictions
        if (predictions) service.activate()
        onDispose { if (predictions) service.release() }
    }
    val assistant = state.enabled(Preference.ASSISTANT) && activity.primary
    val overlay = activity.assistant.takeIf { assistant && it.ready }
    // Only the local fallback occupies a page. The system pane has its own
    // drag detector and spring, and never changes the workspace page.
    val offset = if (assistant && overlay == null) 1 else 0
    val overlayMode = overlay?.blurMode ?: Blur.NONE
    val overlap = overlay?.overlap == true
    val translateOverlay = !overlap && overlayMode == Blur.NONE
    val direction = if (LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl) -1f else 1f
    val defaultPage = offset + space.screens.indexOf(space.defaultScreen).coerceAtLeast(0)
    val count = space.screens.size + offset + if (ui.showsSparePage) 1 else 0
    val pager = rememberPagerState(initialPage = defaultPage) { count }
    val fling = remember(pager, metrics.unit) { WorkspaceFling(pager, metrics.unit) }
    val page = space.screens.getOrNull(pager.currentPage - offset) ?: if (pager.currentPage < offset) -1L else space.nextScreen
    val scope = rememberCoroutineScope()
    val duration = (320 * state.durationScale).roundToInt()
    val folder = space.items.firstOrNull { it.id == ui.folderId && it.isFolder }
    if (ui.home.trial != null) {
        LaunchedEffect(state.mode) {
            ui.home.trial?.stage("configured.default.${state.mode}")
        }
        LaunchedEffect(page) { ui.home.trial?.stage("page.$page") }
        LaunchedEffect(folder?.id) { ui.home.trial?.stage("folder.${folder?.id ?: 0L}") }
        LaunchedEffect(ui.editing) { ui.home.trial?.stage("editing.${ui.editing}") }
        LaunchedEffect(ui.showingDrawer) { ui.home.trial?.stage("drawer.${ui.showingDrawer}") }
        LaunchedEffect(ui.stackPanel != null) { ui.home.trial?.stage("stackPanel.${ui.stackPanel != null}") }
        LaunchedEffect(ui.menu?.id) { ui.home.trial?.stage("menu.${ui.menu?.id ?: 0L}") }
        LaunchedEffect(ui.home.overviewMotion.inline) {
            ui.home.trial?.stage("overview.${ui.home.overviewMotion.inline}")
        }
    }
    if (activity.primary && folder != null) {
        DisposableEffect(ui.home) {
            ui.home.wallpaperMotion.folder(true)
            onDispose { ui.home.wallpaperMotion.folder(false) }
        }
    }
    var presentedFolder by remember { mutableStateOf<Item?>(null) }
    val folderMotion = remember { FolderMotion() }
    LaunchedEffect(folder?.id, state.wallpaperZoom.folderZoom, state.wallpaperZoom.disabled) {
        if (activity.primary && (folder != null || presentedFolder != null || state.wallpaperZoom.disabled)) {
            ui.home.wallpaperMotion.animateFolder(folder != null)
        }
    }
    var menuZoomed by remember { mutableStateOf(false) }
    LaunchedEffect(ui.menu != null, folder != null, state.wallpaperZoom.shortcutZoom, state.wallpaperZoom.disabled) {
        if (!activity.primary) return@LaunchedEffect
        val open = ui.menu != null
        if (open) {
            if (state.wallpaperZoom.shortcutZoom && !state.wallpaperZoom.disabled && folder == null) {
                menuZoomed = true
                ui.home.wallpaperMotion.animateShortcut(open = true, folderOpen = false)
            }
        } else if (menuZoomed) {
            menuZoomed = false
            ui.home.wallpaperMotion.animateShortcut(open = false, folderOpen = folder != null)
        }
    }
    LaunchedEffect(folder?.id, folderMotion) {
        if (folder != null) {
            presentedFolder = folder
            if (!folderMotion.expanded) folderMotion.play(true, state.durationScale, ui.folderChangeNanos)
        } else if (presentedFolder != null) {
            folderMotion.play(false, state.durationScale, ui.folderChangeNanos)
            presentedFolder = null
        }
    }
    val showingFolder = folder ?: presentedFolder
    var pagingFromFolder by remember { mutableStateOf(false) }
    val closingFolder = folder == null && presentedFolder != null
    LaunchedEffect(folder?.id, presentedFolder?.id, pager, overlay) {
        if (folder != null || presentedFolder == null) return@LaunchedEffect
        snapshotFlow { pager.isScrollInProgress || (overlay?.progress ?: 0f) > 0f }.first { it }
        // Keep the same scrollable through the fling. The closing folder follows
        // its page until the last frame, even if the pointer changes direction.
        if (ui.folderId == null) {
            pagingFromFolder = pager.isScrollInProgress
            if (overlay?.active == true) {
                folderMotion.seek(0f)
                presentedFolder = null
            }
        }
    }
    LaunchedEffect(pagingFromFolder, pager) {
        if (pagingFromFolder) {
            snapshotFlow { pager.isScrollInProgress }.first { !it }
            pagingFromFolder = false
        }
    }
    val stackPanel = ui.stackPanel
    LaunchedEffect(space.items) {
        ui.stackContent.keys.retainAll(space.items.filter { it.cell.container > 0 && it.isWidget }.map { it.id }.toSet())
    }
    LaunchedEffect(activity.focusLostEvents) {
        if (activity.focusLostEvents > 0 && ui.menu != null) {
            ui.menu = null
        }
    }
    LaunchedEffect(ui.menu) {
        if (ui.menu == null && ui.menuAnchor != null) {
            if (ui.customize == null && ui.stackPanel == null && ui.drag == null) {
                delay((450 * state.durationScale).toLong())
            }
            ui.menuAnchor = null
        }
    }
    val menuOpen = ui.menu != null || ui.customize?.isFolder == true || ui.panel == Panel.SEARCH || stackPanel?.closing == false
    val response = when {
        ui.menu != null -> .33f
        menuOpen -> .4f
        else -> .45f
    } * state.durationScale
    val menuBlur by animateFloatAsState(if (menuOpen) 1f else 0f,
        spring(.95f, 39.47842f / (response * response)), label = "Shortcut blur")
    val layer = activity.home.transitions.motion
    val overview = activity.home.overviewMotion
    val drag = overview.drag
    val iosRecents = !metrics.tablet && state.iosRecents
    val deckSwipe = overview.deckHome
    // A paused launcher can resume with an unfinished exit spring. Only an explicit
    // dismissal to Home owns that tail. Launching a card retires the deck immediately.
    val retireDeck = !overview.inline && !overview.exitingToHome && drag == null && !(iosRecents && deckSwipe != null)
    val overviewSpeed = state.durationScale.coerceAtLeast(.01f)
    val entered by animateFloatAsState(if (overview.inline) 1f else 0f,
        when {
            drag != null || retireDeck || (iosRecents && deckSwipe != null) -> androidx.compose.animation.core.snap()
            iosRecents -> {
                val response = if (overview.inline) com.miui.home.recents.IOS_CRITICALLY_DAMPED_RESPONSE.toFloat() else .45f
                val damping = if (overview.inline) 1f else .95f
                spring(damping, 39.47842f / (response * response * overviewSpeed * overviewSpeed))
            }
            else -> spring(
                com.miui.home.recents.RecentLayout.VERTICAL_ENTER_DAMPING,
                com.miui.home.recents.RecentLayout.VERTICAL_ENTER_STIFFNESS / (overviewSpeed * overviewSpeed),
            )
        })
    val overviewProgress by remember(overview, iosRecents) {
        derivedStateOf {
            val active = overview.drag
            val activeSwipe = overview.deckHome
            when {
                iosRecents && activeSwipe != null -> (1f - activeSwipe.blurProgress).coerceIn(0f, 1f)
                iosRecents && overview.inline && active != null -> 1f
                !overview.inline && !overview.exitingToHome -> overview.homePull
                overview.inline && active != null && active.fromHome ->
                    maxOf(overview.homePull, active.settling.coerceIn(0f, 1f))
                overview.inline && active != null ->
                    maxOf(active.settling.coerceIn(0f, 1f), active.neighborOpacity * .74f)
                else -> maxOf(entered, overview.homePull)
            }
        }
    }
    val showTasks by remember(overview, iosRecents) {
        derivedStateOf {
            overview.inline || overview.drag != null || (iosRecents && overview.deckHome != null) || overviewProgress > .003f
        }
    }
    if (showTasks && !overview.inline && overview.exitingToHome) {
        DisposableEffect(overview) {
            val scene = MotionScene.OverviewToHome.start()
            onDispose { scene.close() }
        }
    }
    LaunchedEffect(overview.inline) {
        if (overview.inline) MotionScene.OverviewResponse.start().use { withFrameNanos { } }
    }
    LaunchedEffect(ui.draggingId) {
        if (ui.draggingId != null) MotionScene.DragStart.start().use { withFrameNanos { } }
    }
    val backgroundBlur = {
        maxOf(layer.blur, overviewProgress.coerceIn(0f, 1f), activity.userPresent?.globalBlurProgress ?: 0f)
    }
    val overviewDock = metrics.tablet && (state.laptop ||
        !ui.home.navigationActions.options.collectAsStateWithLifecycle().value.buttons)
    val stackBlur = { stackPanel?.frame?.background ?: 0f }
    val automatic = state.laptop || state.get(Preference.DRAWER_COLOR) == "system"
    val menuEffect = { maxOf(menuBlur, if (automatic) ui.drawerProgress else 0f).coerceIn(0f, 1f) }
    val foregroundBlur = { maxOf(folderMotion.backdrop, menuEffect()) }
    val blur by remember(layer, ui, automatic) {
        derivedStateOf {
            foregroundBlur() > .002f || backgroundBlur() > .002f || (activity.userPresent?.wallpaperBlurDp ?: 0f) > .05f
        }
    }
    LaunchedEffect(ui.panel, ui.drawerTracking, ui.drawerRelease) {
        if (ui.drawerTracking) return@LaunchedEffect
        val release = ui.drawerRelease
        val panel = ui.panel
        val target = if (panel == Panel.DRAWER) 1f else 0f
        val start = ui.drawerProgress
        val velocity = ui.drawerVelocity
        val releasedAt = ui.drawerReleaseNanos ?: System.nanoTime()
        ui.drawerVelocity = 0f
        ui.drawerReleaseNanos = null
        if (target == start) return@LaunchedEffect
        val response = if (!state.laptop) .35 else if (metrics.size.width > metrics.size.height) .28 else .30
        val motion = SpringMotion(.95, response * state.durationScale)
        do {
            val t = withFrameNanos { (it - releasedAt).coerceAtLeast(0L) / 1_000_000_000f }
            if (ui.drawerTracking || release != ui.drawerRelease || panel != ui.panel) return@LaunchedEffect
            val value = motion.position(t, start, target, velocity)
            ui.drawerProgress = value.coerceIn(0f, 1f)
            ui.drawerVelocity = motion.velocity(t, start, target, velocity)
        } while (abs(target - value) > .0005f && t < .65f * state.durationScale)
        ui.drawerVelocity = 0f
        ui.drawerProgress = target
    }
    val gridPreview = activity.pickingGrid
    LaunchedEffect(ui.editing, ui.draggingId, ui.settlingDrop, gridPreview, space) {
        if (!ui.editing) ui.dismissedSparePage = false
        if (ui.editing || ui.draggingId != null || ui.settlingDrop != null || gridPreview || !activity.primary) return@LaunchedEffect
        if (space.screens.none(space::canDeletePage)) return@LaunchedEffect
        // Let a provider finish inserting the items of a newly created page.
        delay(500L)
        ui.home.edit { current ->
            if (current.workspace != space) current else current.copy(workspace = space.trimPages())
        }
    }
    val zoom = ui.editZoom
    val showEditPanel = ui.editing || (zoom.preview && !state.locked)
    val externalDock = !gridPreview && !showEditPanel && ui.panel !in setOf(Panel.SETTINGS, Panel.EFFECTS, Panel.WIDGETS) &&
        floatingPadDock(ui, state, catalog, metrics, pager, direction)
    LaunchedEffect(gridPreview) { if (gridPreview) ui.homePressed() }
    val editing = ui.editing || gridPreview
    LaunchedEffect(zoom, zoom.releases, editing, metrics, state.durationScale) {
        zoom.settle(editing, metrics, state.durationScale)
    }
    val now = currentTime()
    val weather = currentWeather()
    val homeCount = activity.homeEvents
    val searchCount = activity.searchEvents
    val workCount = activity.workEvents
    val editCount = activity.editEvents
    if (activity.primary) {
        val surface = com.miui.home.recents.LauncherSurfaceState(
            drawer = ui.showingDrawer,
            folder = ui.folderId != null,
            editing = editing,
            homeSurface = ui.canGoBack || gridPreview || overlay?.active == true,
        )
        LaunchedEffect(surface) { ui.home.backHook.updateSurfaceState(surface) }
    }
    if (state.laptop && activity.primary) {
        DisposableEffect(activity) {
            ui.home.desktopWindows.observe(true)
            onDispose { ui.home.desktopWindows.observe(false) }
        }
        val covered = showTasks || ui.showingDrawer || ui.folderId != null ||
            ui.panel == Panel.WIDGETS || ui.panel == Panel.SEARCH || ui.editing
        LaunchedEffect(covered) { ui.home.desktopWindows.cover(covered) }
        LaunchedEffect(space.grid) {
            if (ui.showingDrawer) ui.homePressed()
        }
    }

    val normal = activity.primary && !gridPreview && !showTasks && !ui.canGoBack &&
        overlay?.active != true && !pager.isScrollInProgress && page in space.screens
    val previewable = normal && page == space.defaultScreen
    DisposableEffect(activity, previewable) {
        if (previewable) ui.home.previewWindow = java.lang.ref.WeakReference(activity.window)
        onDispose {
            if (ui.home.previewWindow?.get() === activity.window) ui.home.previewWindow = null
        }
    }
    SideEffect {
        ui.activePage = page
        activity.userPresent?.workspace(metrics, page, normal && showingFolder == null)
        activity.assistantWidgets.geometry = metrics
        activity.assistantWidgets.editing = ui.editing
        if (activity.primary && page in space.screens) ui.home.activeScreen.value = page
    }
    DisposableEffect(activity, assistant, LocalWorkspaceMaterial.current) {
        if (assistant) activity.assistant.bind()
        onDispose { activity.assistant.release() }
    }
    DisposableEffect(ui, activity) {
        val lookup = ui::returnIcon
        val transitions = ui.home.transitions
        if (activity.primary) {
            transitions.locateIcon = lookup
            val widgets = com.miui.home.launcher.WidgetLaunch(ui)
            activity.widgetLaunch = widgets
            transitions.locateWidget = widgets::destination
            transitions.locatePair = widgets::pairDestination
            transitions.onReturnKey = { key ->
                if (ui.folderId != null) {
                    if (key == android.view.KeyEvent.KEYCODE_HOME) ui.homePressed() else ui.back()
                }
            }
        }
        onDispose {
            if (transitions.locateIcon === lookup) {
                transitions.locateIcon = null
                activity.widgetLaunch?.cancel()
                activity.widgetLaunch = null
                transitions.locateWidget = null
                transitions.locatePair = null
                transitions.onReturnKey = null
            }
        }
    }
    LaunchedEffect(activity, pager, offset, space.screens.size, direction, metrics.size) {
        if (!activity.primary) return@LaunchedEffect
        val screens = space.screens.size
        snapshotFlow { pager.currentPage - offset + pager.currentPageOffsetFraction }.collect { pagePosition ->
            val stride = metrics.size.width * direction
            ui.home.transitions.workspaceScrolled(pagePosition * stride, (pager.currentPage - offset) * stride)
            val horizontal = if (direction < 0) screens - 1 - pagePosition else pagePosition
            ui.home.wallpaperMotion.scroll(horizontal, screens)
        }
    }
    LaunchedEffect(space.defaultScreen, state.mode) {
        pager.scrollToPage(defaultPage.coerceIn(0, count - 1))
    }
    val requestedPage by ui.home.openPage.collectAsStateWithLifecycle()
    LaunchedEffect(requestedPage, space.screens) {
        if (!activity.primary) return@LaunchedEffect
        val screen = requestedPage ?: return@LaunchedEffect
        val index = space.screens.indexOf(screen)
        if (index >= 0) {
            pager.scrollToPage(index + offset)
            ui.home.openPage.compareAndSet(screen, null)
        }
    }
    LaunchedEffect(activity.pickerEditing) {
        if (activity.pickerEditing && !state.locked) ui.editing = true
    }
    LaunchedEffect(activity) {
        if (activity.primary) ui.home.organizer.preparing.collect {
            ui.home.transitions.finishIconReturns()
            ui.homePressed()
        }
    }
    LaunchedEffect(homeCount) {
        if (homeCount > 0) {
            val wasOpen = ui.canGoBack
            ui.homePressed()
            if (!wasOpen) pager.animateScrollToPage(defaultPage, animationSpec = tween(duration))
        }
    }
    LaunchedEffect(searchCount) { if (searchCount > 0) ui.panel = Panel.SEARCH }
    LaunchedEffect(workCount) {
        if (workCount > 0) {
            ui.workOnly = workCount > 0
            ui.panel = Panel.DRAWER
        }
    }
    LaunchedEffect(editCount) { if (editCount > 0) ui.edit() }
    LaunchedEffect(activity.classicPickerEvents) {
        if (activity.classicPickerEvents > 0 && !state.locked) {
            ui.edit()
            ui.panel = Panel.WIDGETS
        }
    }
    LaunchedEffect(folder, ui.folderId) { if (folder == null) ui.folderId = null }
    LaunchedEffect(state.locked) { if (state.locked && ui.editing) ui.homePressed() }
    val showDock by remember(pager, offset) {
        derivedStateOf {
            offset == 0 || pager.currentPage != 0 || pager.isScrollInProgress || pager.currentPageOffsetFraction > 0f
        }
    }
    val windowBlur = blur && BuildConfig.FLAVOR != "system"
    DisposableEffect(windowBlur, metrics.density) {
        val window = activity.window
        val flag = android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        if (windowBlur) {
            window.addFlags(flag)
            window.attributes = window.attributes.apply { blurBehindRadius = (68 * metrics.density).roundToInt() }
        }
        onDispose { if (windowBlur) window.clearFlags(flag) }
    }
    val target by remember(ui, space, metrics) {
        derivedStateOf { if (ui.folderId == null && !ui.pagingDrag) ui.dropTarget() else null }
    }
    LaunchedEffect(target, ui.draggingId, space) {
        val placement = target
        if (placement == null || ui.draggingId == null) {
            ui.mergeTarget = null
            ui.displacement = emptyMap()
            return@LaunchedEffect
        }
        if (placement.partner != ui.mergeTarget) ui.mergeTarget = null
        delay(if (placement.partner == null) 145L else 110L)
        ui.preview(placement)
        if (placement.cell.container > 0) {
            delay(410)
            ui.enterFolder(placement.cell.container)
        }
    }
    val edge by remember(ui, metrics, direction) {
        derivedStateOf {
            val x = ui.drag?.pointer?.x
            when {
                x == null || ui.pagingDrag || ui.folderId != null || ui.thumbnailTarget != null -> 0
                x < metrics.size.width * .055f -> -direction.toInt()
                x > metrics.size.width * .945f -> direction.toInt()
                else -> 0
            }
        }
    }
    LaunchedEffect(edge, pager.settledPage, count) {
        if (edge != 0) {
            delay(450)
            val dest = pager.currentPage + edge
            if (dest in offset until count) pager.animateScrollToPage(dest, animationSpec = tween(duration))
        }
    }
    BackHandler {
        if (activity.search.active) activity.search.close()
        else if (overlay != null && overlay.progress > 0f) overlay.close()
        else if (ui.canGoBack) ui.back()
        else if (pager.currentPage != defaultPage) scope.launch { pager.animateScrollToPage(defaultPage) }
        else if (!activity.isDefaultHome()) activity.moveTaskToBack(true)
    }

    PredictiveBackHandler(enabled = folder != null && !ui.inModal && ui.draggingId == null &&
        ui.folderZone?.finishRename == null) { events ->
        val follow = folderMotion.predictiveClose()
        val owner = ui.folderChangeNanos
        try {
            var started = false
            events.collect {
                if (!started && it.progress > 0f) {
                    started = true
                    if (activity.primary) ui.home.transitions.finishIconReturns()
                }
                if (ui.folderChangeNanos == owner) {
                    follow(it.progress)
                }
            }
            if (ui.folderChangeNanos == owner) ui.back()
        } catch (cancelled: CancellationException) {
            scope.launch {
                if (folder != null && ui.folderId == folder.id && ui.folderChangeNanos == owner) {
                    folderMotion.play(true, state.durationScale)
                }
            }
            throw cancelled
        }
    }

    val wallpaper = LocalGlassBackdrop.current
    val wallpaperState by ui.home.wallpaperPalette.colors.collectAsStateWithLifecycle()
    // The wallpaper service keeps texBlur at 76 for its blur effect. Scene
    // animations only own the additional blur above this resting level.
    val restingBlur = if (activity.primary && wallpaperState.blurred) 76f / metrics.density else 0f
    var nativeBlur by remember { mutableStateOf(sceneBlurSupported) }
    val sceneBlur = nativeBlur && activity.primary && overlay?.active != true &&
        LocalWorkspaceMaterial.current.enabled && !ui.home.wallpaperMotion.keyguardOwnsWallpaper
    if (sceneBlur && ui.home.trial == null) {
        val view = LocalView.current
        DisposableEffect(view) {
            val enabled = passWallpaperThrough(view, true)
            if (!enabled) nativeBlur = false
            onDispose { if (enabled) passWallpaperThrough(view, false) }
        }
    }
    val folderFilter = sceneBlur && showingFolder != null
    val drawerFilter = sceneBlur && automatic && !state.laptop && ui.panel != Panel.SEARCH
    val folderFallback = { if (folderFilter) 0f else folderMotion.backdrop }
    val wallpaperRadius = {
        val menu = if (ui.menuAnchor != null) 18f else 46f
        val menuProgress = if (drawerFilter) menuBlur else menuEffect()
        val overlayBlur = maxOf(60f * maxOf(folderFallback(), stackBlur()), menu * menuProgress)
        val unlockWallpaperBlur = activity.userPresent?.wallpaperBlurDp ?: 0f
        val transition = if (sceneBlur) 0f else 42f * backgroundBlur()
        val requested = maxOf(overlayBlur, unlockWallpaperBlur, transition)
        // At rest the wallpaper service already renders its own effect.
        if (requested > 0f || BuildConfig.FLAVOR != "system") maxOf(restingBlur, requested) else 0f
    }
    val wallpaperLayer = wallpaper?.graphicsLayer
    if (!(activity.primary && ui.home.wallpaperMotion.keyguardOwnsWallpaper)) {
        if (wallpaperLayer != null && !ui.home.wallpaperMotion.scrolling) {
            WallpaperSample(wallpaperLayer, wallpaperRadius, { ui.home.wallpaperMotion.pivotY }) {
                ui.home.wallpaperMotion.scale
            }
        } else if (restingBlur > 0f || blur || stackPanel != null) {
            WallpaperBlurLayer(0.dp, Modifier.fillMaxSize(), wallpaperRadius)
        }
    }
    val iconSize = (metrics.icon / metrics.density).dp
    val workspaceBackdrop = if (ui.menuAnchor != null && wallpaper != null && canRecordWorkspace) {
        rememberLayerBackdrop(onDrawUnderlay = { drawLayer(wallpaper.graphicsLayer) })
    } else null
    LaunchedEffect(pager.isScrollInProgress, ui.settlingDrop) {
        if (pager.isScrollInProgress) {
            val settling = ui.settlingDrop
            if (settling != null && (!settling.expectsWorkspaceChange || space !== settling.baselineWorkspace)) {
                ui.settlingDrop = null
            }
        }
    }
    val menuSample = workspaceBackdrop?.let { Modifier.layerBackdrop(it) } ?: Modifier
    val gestures = if (gridPreview) Modifier else Modifier.homeGestures(ui, pager, offset, direction, scope)
    val resize = if (metrics.tablet) {
        val snap = metrics.split?.resizing == true
        val motion = if (snap) androidx.compose.animation.core.snap<Float>() else spring<Float>(.92f, 390f)
        val scale = animateFloatAsState(metrics.workspaceScale, motion, label = "Split scale")
        val x = animateFloatAsState(metrics.workspaceX, motion, label = "Split X")
        val y = animateFloatAsState(metrics.workspaceY, motion, label = "Split Y")
        Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scaleX
            translationX = if (size.width > size.height) 0f else x.value
            translationY = y.value
        }
    } else Modifier
    // The glass plate is a separate Android view above the pager. Route
    // this drag through their common parent until its fling has settled.
    // Inserting a second pointer handler during a folder drag cancels the
    // original pointer stream, including the UP that commits the drop.
    val routePageDrag = ui.draggingId == null && (closingFolder || pagingFromFolder)
    val handoff = if (routePageDrag) Modifier.then(fling.observe()).scrollable(
        pager, Orientation.Horizontal, reverseDirection = direction > 0f, flingBehavior = fling,
    ) else Modifier
    val sceneScale = { minOf(layer.scale, overview.homeScale, 1f - .05f * overviewProgress.coerceIn(0f, 1f)) }
    // A folder samples the desktop behind it. Keep its filter in window
    // coordinates and transform the two content layers independently.
    val fixedBackdrop = showingFolder != null || showEditPanel
    Box(Modifier.fillMaxSize().then(gestures).then(handoff).graphicsLayer {
        val progress = if (sceneBlur) 0f else backgroundBlur()
        setHomeBlur(22f * progress)
        alpha = (1f - .55f * progress) * (activity.userPresent?.opacity ?: 1f)
        scaleX = if (fixedBackdrop) 1f else sceneScale()
        scaleY = scaleX
    }.sceneSource(sceneBlur) { !folderFilter && backgroundBlur() >= .25f }) {
        val editDim = if (LocalWorkspaceMaterial.current.glass) .20f else .13f
        Spacer(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black.copy(editDim * zoom.shade)) })
        Box(Modifier.fillMaxSize().then(menuSample).graphicsLayer {
            val foreground = if (ui.menuAnchor != null) 16f else 19f
            setHomeBlur(maxOf(44f * folderFallback(), 49f * stackBlur(), foreground * menuEffect()))
            val progress = overlay?.progress ?: 0f
            val dim = when {
                overlap -> .8f * (progress - .5f).coerceAtLeast(0f)
                overlayMode == Blur.BLACK -> progress
                else -> 0f
            }
            val home = 1f - ui.drawerProgress
            alpha = if (ui.panel == Panel.PAGES) 0f else
                (1f - .10f * folderMotion.backdrop) * (1f - dim) * home * home * home
            translationX = if (translateOverlay) direction * progress * size.width else 0f
            val overlayScale = if (overlayMode == Blur.BLACK) 1f - .1f * progress else 1f
            // ScreenLayerGetXController maps the desktop track from .95 to 1.
            val folderScale = if (metrics.tablet && !metrics.laptop) 1f - .05f * folderMotion.backdrop else 1f
            scaleX = overlayScale * folderScale * if (fixedBackdrop) sceneScale() else 1f
            scaleY = scaleX
        }) {
            val effect = ui.previewEffect ?: state.get(Preference.EFFECT)
            val sliding = effect == "slide"
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize().then(resize).then(fling.observe()),
                userScrollEnabled = !routePageDrag && !ui.inModal && ui.draggingId == null && ui.resizing == null &&
                    folder == null && overlay?.active != true,
                // Retain the last neighbor across reversals without creating
                // every offscreen widget. Other effects can project outside a page.
                beyondViewportPageCount = if (sliding) minOf(2, count) else 1,
                flingBehavior = fling,
                key = { index -> if (index < offset) -1L else space.screens.getOrNull(index - offset) ?: space.nextScreen }
            ) { index ->
                // The first pixel of a swipe adds a new prefetch page two
                // screens away. Keep its heavy subtree out of that input frame.
                if (sliding && !pager.pageReady(index)) {
                    Spacer(Modifier.fillMaxSize())
                    return@HorizontalPager
                }
                // Keep adjacent pages composed for the first drag frame. A fully hidden page
                // still incurs HWUI layer work if its glass display lists reach the renderer.
                val pageContent = if (sliding) remember(pager, index) {
                    val visible = derivedStateOf { abs(pager.currentPage - index + pager.currentPageOffsetFraction) < 1f }
                    Modifier.drawWithContent { if (visible.value) drawContent() }
                } else Modifier
                if (index < offset) {
                    AssistantPage(ui, catalog, now, weather)
                } else {
                    val id = space.screens.getOrNull(index - offset) ?: space.nextScreen
                    Box(Modifier.fillMaxSize().graphicsLayer {
                        if (!overlap && (overlayMode == Blur.VIEW || overlayMode == Blur.WINDOW)) {
                            alpha = 1f - .10f * (overlay?.progress ?: 0f)
                        }
                        val visibility = if (gridPreview) previewAmount() else 1f
                        alpha *= visibility.coerceIn(0f, 1f)
                        scaleX = zoom.scale * (.95f + .05f * visibility)
                        scaleY = scaleX
                        translationY = zoom.shift
                    }.pageEffect(pager, index, effect, metrics, direction)
                        .then(pageContent)) {
                        HomePage(ui, state, catalog, id, metrics, now, weather, showingFolder?.id)
                        if (gridPreview) Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null) {})
                    }
                }
            }
            if (activity.primary) layer.ReturningIcons(catalog, space, iconSize, aboveDock = false)
            if (showDock && !(state.laptop && ui.showingDrawer) && !(metrics.tablet && overview.inline)) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val visible = if (offset != 0) 1f - pager.assistantProgress() else 1f
                    alpha = if (metrics.tablet && !metrics.laptop) visible * (1f - folderMotion.backdrop) else visible
                }) {
                    if (!gridPreview && !externalDock) {
                        EditLayer(!showEditPanel, metrics, state.durationScale, dockZoom = zoom) {
                            Hotseat(ui, state, catalog, metrics, showingFolder?.id)
                        }
                    }
                    if (metrics.tablet) {
                        Box(Modifier.fillMaxSize().then(resize).offset { IntOffset(
                            if (metrics.size.width > metrics.size.height) metrics.workspaceX.roundToInt() else 0, 0) }) {
                            Indicator(ui, state, metrics, pager, offset)
                        }
                    } else Indicator(ui, state, metrics, pager, offset)
                }
            }
        }

        if (showingFolder != null) {
            if (folderFilter) {
                SceneBlurLayer(Modifier.fillMaxSize(), { folderMotion.backdrop }, SceneFilter.FolderAndDrawer, metrics.unit) {
                    nativeBlur = false
                }
            } else FolderShade(folderMotion)
            key(showingFolder.id) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    setHomeBlur(19f * menuBlur)
                    scaleX = zoom.scale * sceneScale()
                    scaleY = scaleX
                }) {
                    FolderSurface(ui, showingFolder, state, catalog, metrics, folderMotion)
                }
            }
        }
        EditLayer(showEditPanel && ui.panel != Panel.PAGES, metrics, state.durationScale) {
            EditControls(ui, state, catalog) { id ->
                if (ui.folderId != null) return@EditControls
                val index = if (id == space.nextScreen) space.screens.size else space.screens.indexOf(id)
                if (index >= 0 && index + offset < pager.pageCount) {
                    scope.launch { pager.animateScrollToPage(index + offset, animationSpec = spring(.93f, 350f)) }
                }
            }
        }
        // Build the first visible grid after Home has settled, outside the
        // input frame that starts a swipe. The hidden pager draws no pixels.
        var prepared by remember(state.drawer) { mutableStateOf(false) }
        LaunchedEffect(state.drawer) {
            if (state.drawer) {
                delay(550)
                prepared = true
            }
        }
        val search = ui.panel == Panel.SEARCH
        val activeDrawer = ui.showingDrawer || search
        if (state.laptop && ui.showingDrawer && !ui.workOnly && !search) {
            if (sceneBlur) {
                SceneBlurLayer(Modifier.fillMaxSize(), { ui.drawerProgress }, SceneFilter.Workbench, metrics.unit) { nativeBlur = false }
            } else {
                Spacer(Modifier.fillMaxSize().drawBehind {
                    drawRect(Color(0xFF828282).copy(alpha = ui.drawerProgress * .20f))
                })
            }
            LaptopApps(ui, state, catalog, metrics, now, weather)
            if (!externalDock) Hotseat(ui, state, catalog, metrics, null)
        } else if (activeDrawer || prepared) {
            if (drawerFilter && activeDrawer) {
                SceneBlurLayer(Modifier.fillMaxSize(), { ui.drawerProgress }, SceneFilter.FolderAndDrawer, metrics.unit) {
                    nativeBlur = false
                }
            }
            val semantics = if (activeDrawer) Modifier else Modifier.clearAndSetSemantics {}
            Box(Modifier.fillMaxSize().then(semantics).graphicsLayer {
                val progress = if (search) 1f else ui.drawerProgress
                alpha = if (progress > 0f) 1f else 0f
                translationY = (1f - progress) * size.height
                setHomeBlur(19f * menuBlur)
            }) {
                AppDrawer(ui, state, catalog, search, drawerFilter)
            }
        }
        if (ui.panel == Panel.SETTINGS || ui.panel == Panel.EFFECTS) {
            QuickSettings(ui, state, pager, offset)
        }
        if (ui.panel == Panel.WIDGETS) WidgetPicker(ui, state)
        if (ui.panel == Panel.PAGES) PagePicker(ui, state, catalog) { id ->
            val index = space.screens.indexOf(id)
            if (index >= 0) scope.launch { pager.animateScrollToPage(index + offset) }
        }
        if (ui.panel == Panel.SEARCH_MENU) SearchBarMenu(ui, metrics)
        ui.menuAnchor?.let { item ->
            key(item.id, item.intent, item.title) {
                CompositionLocalProvider(LocalGlassBackdrop provides (workspaceBackdrop ?: wallpaper)) {
                    ShortcutMenu(ui, item, catalog)
                }
            }
        }
        if (stackPanel != null) ExpandedStack(ui, stackPanel, state, catalog, now, weather)
        ui.customize?.let { item ->
            val fields = ui.themeOptions[item.id]
            if (item.isWeather() || item.type == ItemType.MAML && !fields.isNullOrEmpty()) {
                ThemeWidgetEditor(ui, item, fields.orEmpty(), now, weather)
            } else CustomizeItem(ui, item, catalog)
        }
        if (ui.drag != null || ui.settlingDrop != null) DragSurface(ui, catalog)
        if (activity.primary) layer.ReturningIcons(catalog, space, iconSize, aboveDock = true)
    }
    if (activity.primary) {
        if (sceneBlur) SceneBlurLayer(Modifier.fillMaxSize(), backgroundBlur) { nativeBlur = false }
        else Spacer(Modifier.fillMaxSize().drawBehind {
            val shade = layer.blur * (1f - overviewProgress.coerceIn(0f, 1f))
            if (shade > 0f) drawRect(Color.Black.copy(alpha = .18f * shade))
        })
        Spacer(Modifier.fillMaxSize().drawBehind {
            val unlockDim = activity.userPresent?.globalDimAlpha ?: 0f
            if (unlockDim > 0f) drawRect(Color.Black.copy(alpha = unlockDim))
        })
        layer.IconOverlay(catalog, iconSize)
        if (showTasks) {
            val pane = remember(overlay) {
                activity.search.takeIf { it.active } ?: overlay?.takeIf { it.active }
            }
            val cards: @Composable () -> Unit = {
                activity.Overview(state, 0, drag, { overviewProgress }, sceneBlur) { overview.close() }
            }
            if (pane == null) cards()
            else OverlayOverview(pane, overview, { overviewProgress }, cards)
            if (overviewDock && !externalDock && overview.inline) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = overviewProgress.coerceIn(0f, 1f) }) {
                    Hotseat(ui, state, catalog, metrics, null)
                }
            }
        }
        overview.dock?.let { DockHints(it) }
        SwitchPreviewLayer(ui.home, state)
    }
}

// Search and Personal Assistant own separate focusable windows above the workspace.
// Keep the same task carousel above it until the exit animation completes.
@Composable
private fun OverlayOverview(
    pane: LauncherOverlayConnection, overview: OverviewMotion, progress: () -> Float, cards: @Composable () -> Unit,
) {
    var presented by remember { mutableStateOf(false) }
    if (!presented && !overview.inline && overview.homePull < 1f) return
    SideEffect { presented = true }
    Dialog(
        onDismissRequest = { overview.close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val home = LocalContext.current.home
        val dialogFocused = LocalWindowInfo.current.isWindowFocused
        DisposableEffect(home, dialogFocused) {
            home.overviewWindowFocused = dialogFocused
            onDispose { home.overviewWindowFocused = false }
        }
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        val blurWindow = window?.takeIf { it.windowManager.isCrossWindowBlurEnabled }
        val radius = with(LocalDensity.current) { 64.dp.toPx() }
        DisposableEffect(window, blurWindow, pane) {
            window?.apply {
                setDimAmount(0f)
                setWindowAnimations(0)
                isNavigationBarContrastEnforced = false
                WindowCompat.getInsetsController(this, decorView).isAppearanceLightNavigationBars = false
            }
            blurWindow?.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            onDispose { if (blurWindow == null) pane.setOverviewProgress(0f) }
        }
        LaunchedEffect(pane, blurWindow, radius) {
            snapshotFlow { progress().coerceIn(0f, 1f) }.collect { amount ->
                if (blurWindow == null) pane.setOverviewProgress(amount)
                else blurWindow.attributes = blurWindow.attributes.apply {
                    blurBehindRadius = (radius * amount).roundToInt()
                }
            }
        }
        cards()
    }
}

fun Launcher.isDefaultHome(): Boolean =
    getSystemService(android.app.role.RoleManager::class.java)?.isRoleHeld(android.app.role.RoleManager.ROLE_HOME) == true

private fun PagerState.assistantProgress() = (1f - currentPage - currentPageOffsetFraction).coerceIn(0f, 1f)

@Composable
private fun PagerState.pageReady(index: Int): Boolean {
    var mounted by remember(this, index) { mutableStateOf(false) }
    if (mounted) return true
    val ready by remember(this, index) {
        derivedStateOf {
            val distance = abs(currentPage - index + currentPageOffsetFraction)
            distance < 1f || !isScrollInProgress && distance <= 1f
        }
    }
    if (ready) SideEffect { mounted = true }
    return ready
}

private fun Modifier.pageEffect(
    pager: PagerState, page: Int, effect: String, metrics: Geometry, direction: Float,
): Modifier {
    if (effect == "slide") return this
    return graphicsLayer {
        val fraction = (pager.currentPage - page + pager.currentPageOffsetFraction).coerceIn(-1f, 1f)
        val distance = abs(fraction)
        val offset = fraction * direction
        val center = .5f + (metrics.status - metrics.navigation * .5f) / (2f * size.height.coerceAtLeast(1f))
        // Android's camera projects 72 screen pixels per unit of lens distance.
        val projection = 1400f * metrics.unit
        when (effect) {
            "fade" -> alpha = 1f - distance
            "carousel" -> {
                transformOrigin = TransformOrigin(.5f, 1f - 26f * metrics.unit / size.height.coerceAtLeast(1f))
                rotationZ = -offset * 30f
            }
            "stack" -> if (fraction > 0f) {
                transformOrigin = TransformOrigin(.5f, center)
                translationX = offset * size.width
                scaleX = 1f - .4f * distance
                scaleY = scaleX
                alpha = 1f - distance
            }
            "cube" -> {
                cameraDistance = projection / 72f
                transformOrigin = TransformOrigin(if (offset > 0f) 1f else 0f, center)
                rotationY = -offset * 90f
            }
            "page", "rotate" -> {
                val turning = effect == "page"
                val scale = if (turning) 1f + .3f * fraction else 1f
                val angle = Math.toRadians((-offset * if (turning) 45.0 else 90.0))
                val shift = (if (turning) fraction - .3f * distance else fraction) * direction * size.width
                // The launcher projects the translation together with the page.
                // RenderNode applies translation afterwards, so fold the extra
                // horizontal component into the rotated basis before projecting.
                val depth = kotlin.math.sin(angle).toFloat() * scale
                cameraDistance = projection / 72f
                val horizontal = kotlin.math.cos(angle).toFloat() * scale - depth * shift / projection
                transformOrigin = TransformOrigin(.5f, center)
                translationX = shift
                rotationY = Math.toDegrees(kotlin.math.atan2(depth, horizontal).toDouble()).toFloat()
                scaleX = kotlin.math.hypot(horizontal, depth)
                scaleY = scale
                alpha = 1f - distance
            }
        }
    }
}

fun Modifier.at(rect: Rect, metrics: Geometry): Modifier =
    offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
        .size((rect.width / metrics.density).dp, (rect.height / metrics.density).dp)
