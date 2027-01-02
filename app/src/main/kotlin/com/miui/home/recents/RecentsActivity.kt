package com.miui.home.recents

import com.miui.home.MotionScene

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import com.miui.home.ui.enableWallpaperEdges
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.drawWithContent
import com.miui.home.model.toIconBitmap
import com.miui.home.ui.IconImage
import com.miui.home.ui.RelayBanner
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.Job
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import com.kyant.capsule.ContinuousCapsule
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.HomeHaptics
import com.miui.home.home
import com.miui.home.model.AppEntry
import com.miui.home.model.HomeState
import com.miui.home.model.isLauncherTablet
import com.miui.home.launcher.Launcher
import com.miui.home.model.Preference
import com.miui.home.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.abs
import kotlin.math.roundToInt

class RecentsActivity : ComponentActivity() {
    private var generation by mutableIntStateOf(0)

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        display?.displayId == android.view.Display.DEFAULT_DISPLAY && home.recentsKeyboard.onKeyEvent(event) ||
            super.dispatchKeyEvent(event)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableWallpaperEdges()
        window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        window.attributes = window.attributes.apply { blurBehindRadius = (64 * resources.displayMetrics.density).toInt() }
        home.overview.value = true
        setContent {
            HomeTheme {
                val state by home.state.collectAsStateWithLifecycle()
                val visible by home.overview.collectAsStateWithLifecycle()
                LaunchedEffect(visible) { if (!visible) finish() }
                val entering = remember { Animatable(0f) }
                val speed = (state?.durationScale ?: 1f).coerceAtLeast(.01f)
                LaunchedEffect(Unit) {
                    entering.animateTo(
                        1f,
                        spring(RecentLayout.VERTICAL_ENTER_DAMPING, RecentLayout.VERTICAL_ENTER_STIFFNESS / (speed * speed)),
                    )
                }
                state?.let { Overview(it, generation, null, { entering.value }, false, ::finish) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        home.recentsResumed = true
        home.overview.value = true
        home.wallpaperMotion.animateTo(WallpaperMotion.OVERVIEW)
        generation++
    }

    override fun onPause() {
        home.recentsResumed = false
        super.onPause()
    }

    override fun onStop() {
        home.recentsResumed = false
        home.recentsKeyboard.cancel()
        if (!home.overviewMotion.inline) home.overview.value = false
        super.onStop()
        if (!isChangingConfigurations) finish()
    }

}

private fun ComponentActivity.pinPair(first: AppEntry, second: AppEntry, onFinish: () -> Unit) {
    val horizontal = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val item = home.splitScreen.shortcut(first, second, horizontal)
    home.scope.launch {
        val saved = runCatching {
            home.change { state ->
                if (state.locked || state.workspace.items.any { it.intent == item.intent }) return@change state
                state.copy(workspace = state.workspace.add(item, home.activeScreen.value))
            }
        }.getOrNull()
        val page = saved?.workspace?.items?.find { it.intent == item.intent }?.cell?.screen
        withContext(Dispatchers.Main) {
            when {
                saved?.locked == true -> home.toast(R.string.locked)
                page == null -> home.toast(R.string.save_failed)
                else -> {
                    home.openPage.value = page
                    startActivity(Intent(this@pinPair, Launcher::class.java)
                        .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    onFinish()
                }
            }
        }
    }
}

private val LocalOverviewRotation = staticCompositionLocalOf<WindowRotation?> { null }

@Composable
internal fun ComponentActivity.Overview(
    state: HomeState,
    generation: Int,
    drag: OverviewDrag?,
    progress: () -> Float,
    sceneBlur: Boolean,
    onFinish: () -> Unit,
) {
    val rotation = when {
        this !is Launcher -> null
        drag != null -> drag.rotation
        else -> home.overviewMotion.rotation
    }
    CompositionLocalProvider(LocalDensity provides launcherDensity(), LocalOverviewRotation provides rotation) {
        OverviewContent(state, generation, drag, progress, sceneBlur, onFinish)
    }
}

// Home stays portrait while a landscape app hands off to overview. Measure
// the entire carousel in task coordinates so drawing and touch agree.
private fun Modifier.overviewOrientation(rotation: WindowRotation?): Modifier {
    if (rotation == null) return this
    return layout { measurable, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val child = measurable.measure(Constraints.fixed(height, width))
        layout(width, height) {
            child.placeWithLayer((width - height) / 2, (height - width) / 2) {
                rotationZ = rotation.direction * 90f
            }
        }
    }
}

@Composable
private fun ComponentActivity.OverviewContent(
    state: HomeState,
    generation: Int,
    drag: OverviewDrag?,
    progress: () -> Float,
    sceneBlur: Boolean,
    onFinish: () -> Unit,
) {
    val repository = remember(this) { TaskRepository(this) }
    DisposableEffect(repository) { onDispose { repository.release() } }
    val host = home.overviewMotion
    val embedded = this is Launcher
    val visit = if (embedded) host.entryGeneration else generation
    val currentVisit by rememberUpdatedState(visit)
    fun ownsOverview() = if (embedded) host.inline && host.entryGeneration == visit else currentVisit == visit
    val tablet = remember(home) { home.isLauncherTablet() }
    val splitStage = if (tablet) home.splitScreen.homeStage.collectAsStateWithLifecycle().value else null
    val visible = !embedded || host.inline
    val tune = remember(state.preferences) { state.recentsTune }
    val warmUi by remember(visible, drag) {
        derivedStateOf { visible || (drag?.neighborOpacity ?: 0f) > .1f }
    }
    val hideStatus by remember(visible, drag, tune.hideStatusBar, tune.hideStatusBarInstant) {
        derivedStateOf {
            tune.hideStatusBar && when {
                visible -> true
                tune.hideStatusBarInstant -> drag != null
                else -> (drag?.neighborOpacity ?: 0f) > .1f
            }
        }
    }
    if (hideStatus) {
        LifecycleStartEffect(Unit) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            val status = WindowInsetsCompat.Type.statusBars()
            val manager = getSystemService("statusbar")
            // During a transient launch the foreground app still controls window insets.
            val disable = runCatching {
                val type = requireNotNull(manager).javaClass
                val flags = listOf("DISABLE_CLOCK", "DISABLE_SYSTEM_INFO", "DISABLE_NOTIFICATION_ICONS")
                    .fold(0) { mask, name -> mask or type.getField(name).getInt(null) }
                type.getMethod("disable", Integer.TYPE).also { it.invoke(manager, flags) }
            }.getOrNull()
            if (disable == null) bars.hide(status)
            onStopOrDispose {
                if (disable == null) bars.show(status)
                else {
                    runCatching { disable.invoke(manager, 0) }.onFailure { bars.show(status) }
                }
            }
        }
    }
    val catalog by home.catalog.collectAsStateWithLifecycle()
    var tasks by remember { mutableStateOf(drag?.initialTasks) }
    var leaving by remember(visit) { mutableStateOf(emptySet<Int>()) }
    var cleaning by remember(visit) { mutableStateOf(false) }
    var draggedCard by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    val cleanProgress = remember(visit) { Animatable(0f) }
    var selected by remember { mutableStateOf<SelectedTask?>(null) }
    var focusTask by remember { mutableStateOf<Int?>(null) }
    val carouselAnimation = remember { mutableStateOf<Job?>(null) }
    var pairing by remember { mutableStateOf<RecentTask?>(null) }
    val blurred = state.entries(Preference.BLURRED)
    val scope = rememberCoroutineScope()
    val iosPhone = !tablet && state.iosRecents
    val style = if (iosPhone) IOS_DECK_STYLE else state.get(Preference.RECENTS)
    val durationScale = state.durationScale.coerceAtLeast(.01f)
    val source = if (embedded && drag == null) host.sourceId else drag?.taskId
    val navigation by home.navigationActions.options.collectAsStateWithLifecycle()

    LaunchedEffect(generation, catalog, source, splitStage?.taskId, style) {
        val entries = repository.tasks(source)
        tasks = if (source == null || entries.firstOrNull()?.contains(source) == true) entries
            else entries.sortedByDescending { it.contains(source) }
    }
    SideEffect { drag?.taskCount = tasks.orEmpty().size }
    if (!visible && drag != null && !drag.fromHome && !drag.prepareCards) return

    suspend fun dismiss(task: RecentTask): Boolean {
        val removed = withContext(Dispatchers.IO) {
            runCatching { repository.dismiss(task) }.getOrDefault(false)
        }
        val remaining = if (!removed && task.panes.isNotEmpty()) repository.tasks(source)
            else tasks.orEmpty().filterNot { removed && it.id == task.id }
        if (!ownsOverview()) return removed
        if (!removed) home.toast(R.string.task_remove_failed)
        tasks = remaining
        if (tablet && removed) host.tasksChanged()
        if (remaining.isEmpty()) onFinish()
        return removed
    }
    fun open(entry: RecentTask, bounds: Rect? = null) {
        // _TaskWidgetState._stopHorizontalScrollForLaunch freezes the tapped frame.
        carouselAnimation.value?.cancel()
        carouselAnimation.value = null
        home.recentsKeyboard.cancel()
        if (splitStage != null && entry.panes.isEmpty() && entry.id >= 0) {
            if (entry.dockable && home.splitScreen.start(entry.id, first = splitStage.position == 0)) {
                onFinish()
            } else {
                scope.launch {
                    if (!entry.dockable) {
                        home.toast(R.string.unsupported_split)
                        home.splitScreen.exitBeforeLaunch()
                    }
                    if (repository.open(entry)) onFinish() else home.toast(R.string.not_available)
                }
            }
            return
        }
        if (entry.panes.isEmpty() && embedded && home.transitions.gestures?.reopenCard(entry.id) == true) return
        val options = bounds?.takeIf { entry.panes.isEmpty() }?.let { home.transitions.taskOptions(it)?.toBundle() }
        val opened = repository.open(entry, options) || (options != null && repository.open(entry))
        if (!opened) home.toast(R.string.not_available)
        else if (!embedded) onFinish()
    }
    fun protect(entry: RecentTask) {
        scope.launch {
            val result = runCatching { repository.protect(entry, !entry.locked(state), tasks.orEmpty()) }.getOrDefault(false)
            if (!result) home.toast(R.string.permission_required)
            tasks = repository.tasks(source)
        }
    }
    fun details(entry: RecentTask) {
        carouselAnimation.value?.cancel()
        if (!repository.showDetails(entry)) home.toast(R.string.not_available)
    }
    BackHandler(enabled = visible) {
        val running = tasks?.firstOrNull { it.contains(source) }
        if (running == null) onFinish() else open(running)
    }
    val background = Modifier.fillMaxSize().drawBehind {
        if (sceneBlur) return@drawBehind
        val shade = if (drag == null || drag.fromHome) progress()
            else maxOf(drag.settling, drag.neighborOpacity * .74f)
        val dimAlpha = if (iosPhone) IOS_SWITCHER_DIMMING_ALPHA else .34f
        drawRect(Color.Black.copy(alpha = dimAlpha * shade.coerceIn(0f, 1f)))
    }
    val backdrop = if (visible) background.combinedClickable(
        interactionSource = null, indication = null, onClick = onFinish
    ) else background
    val pane = if (splitStage == null) Modifier else with(LocalDensity.current) {
        val root = splitStage.root
        val free = splitStage.bounds
        Modifier.absolutePadding((free.left - root.left).toDp(), (free.top - root.top).toDp(),
            (root.right - free.right).toDp(), (root.bottom - free.bottom).toDp())
    }
    BoxWithConstraints(Modifier.overviewOrientation(LocalOverviewRotation.current).then(backdrop).then(pane),
        contentAlignment = Alignment.Center) {
        val loaded = tasks ?: return@BoxWithConstraints
        val entries = remember(loaded, splitStage) {
            val occupied = splitStage?.taskId
            if (occupied == null) loaded else loaded.flatMap { entry ->
                if (entry.contains(occupied)) entry.panes.map { it.task }.filterNot { it.id == occupied }
                else listOf(entry)
            }.distinctBy { it.id }
        }
        val pageHeight = maxHeight
        val density = LocalDensity.current
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val statusBar = WindowInsets.statusBarsIgnoringVisibility.getTop(density)
        val navigationBar = WindowInsets.navigationBarsIgnoringVisibility.getBottom(density)
        val pad = if (tablet) remember(width, height, density, statusBar, navigationBar, entries.size == 1) {
            PadTaskGrid(width, height, density.density, statusBar, navigationBar, entries.size == 1)
        } else null
        val waterfall = !isInMultiWindowMode && state.enabled(Preference.LEGACY_WATERFALL)
        val layout = remember(style, constraints, density, navigation.buttons, pad, tune, waterfall) {
            RecentLayout(style, width, height, density.density, navigation.buttons, pad, tune, waterfall)
        }
        val radius = remember(home, LocalConfiguration.current, layout, tune.cardRadiusDp, density) {
            when {
                pad != null -> pad.radius / layout.scale
                tune.cardRadiusDp > 0f -> tune.cardRadiusDp * density.density / layout.scale
                else -> home.screenCorners().taskRadius(resources.displayMetrics.density)
            }
        }
        val corners = remember(layout, radius) { TaskCorners(radius * layout.scale) }
        AnimatedVisibility(
            visible = entries.isEmpty() && visible,
            enter = fadeIn(tween((220 * durationScale).roundToInt())) + scaleIn(
                initialScale = .92f,
                animationSpec = spring(.86f, 385f / (durationScale * durationScale)),
            ),
            exit = fadeOut(tween((160 * durationScale).roundToInt())) + scaleOut(targetScale = .92f),
        ) {
            Text(stringResource(R.string.no_recents), color = Color.White)
        }
        val vertical = layout.vertical
        val keyboard = home.recentsKeyboard
        val keyboardFocus = keyboard.focus
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        if (visible && keyboardFocus != null && tasks != null) {
            LaunchedEffect(entries, keyboardFocus, vertical, rtl, layout.columns, pad) {
                if (entries.isEmpty()) {
                    keyboard.cancel()
                    onFinish()
                    return@LaunchedEffect
                }
                keyboard.update(entries.map { it.id }, if (vertical) layout.columns else 1, rtl, pad != null)
                if (keyboardFocus.launch) {
                    val target = keyboard.focus?.taskId
                    entries.firstOrNull { it.id == target }?.let { open(it) }
                }
            }
        }
        val cards = Modifier.fillMaxSize().graphicsLayer {
            val amount = if (drag == null) progress() else 1f
            val clamped = amount.coerceIn(0f, 1f)
            val dock = host.dock
            // Prepare snapshots offscreen until the app gesture actually enters overview.
            if (!visible && drag?.fromHome == false && !drag.held) {
                alpha = 0f
                return@graphicsLayer
            }
            if (layout.iosDeck) {
                alpha = 1f - (selected?.progress?.value ?: 0f)
                return@graphicsLayer
            }
            val opacity = clamped * (1f - home.transitions.motion.taskExpansion) * if (dock?.selected != null) 0f else 1f
            alpha = (opacity * (1f - (selected?.progress?.value ?: 0f))).coerceIn(0f, 1f)
            val baseScale = if (vertical) 1f else .92f
            scaleX = (baseScale + (1f - baseScale) * amount).coerceAtLeast(.01f)
            scaleY = scaleX
        }
        val inset = layout.waterfallInset(entries.size)
        val fillStiffness = RecentLayout.FILL_STIFFNESS / (durationScale * durationScale)
        val lifts = if (layout.iosDeck) remember(layout) { mutableStateMapOf<Int, Float>() } else null
        val onDragProgress: (Int, Float) -> Unit = { id, fraction ->
            draggedCard = when {
                fraction > .001f -> id to fraction
                draggedCard?.first == id -> null
                else -> draggedCard
            }
        }
        val sourcePosition = remember(generation, source) { arrayOfNulls<LayoutCoordinates>(1) }
        val drawTask: @Composable (RecentTask, Int, Modifier, () -> Float) -> Unit = { entry, index, modifier, depth ->
            val locked = entry.locked(state)
            val neighborFade = {
                val active = draggedCard
                if (active == null || active.first == entry.id) 1f
                else (1f - active.second * 2f).coerceIn(0f, 1f)
            }
            val cleaningModifier = if (entry.contains(source)) {
                modifier.onPlaced { sourcePosition[0] = it }
            } else if (!cleaning || entry.id !in leaving) modifier else modifier.graphicsLayer {
                val t = cleanProgress.value.coerceIn(0f, 1f)
                if (vertical) {
                    translationY = -t * size.height * .22f
                    val scale = 1f - .16f * t
                    scaleX = scale
                    scaleY = scale
                } else {
                    val pose = cardSwipeTransform(-t * size.height * 1.1f, size.height, layout.stack,
                        canLock = false, flatSwipe = layout.tune.flatSwipe)
                    translationY = pose.translationY
                    scaleX = pose.scale
                    scaleY = pose.scale
                }
                alpha *= (1f - t).coerceIn(0f, 1f)
            }
            val targetHeight = layout.previewHeight(index, entries.size)
            val previewHeight = if (inset == 0f) targetHeight else animateFloatAsState(
                targetHeight, spring(RecentLayout.FILL_DAMPING, fillStiffness), label = "Waterfall crop",
            ).value
            val cardHeight = with(density) { previewHeight.toDp() }
            TaskCard(repository, entry, index, locked, entry.blurred(blurred), cardHeight,
                if (selected?.task?.id == entry.id) cleaningModifier.graphicsLayer { alpha = 0f } else cleaningModifier,
                { open(entry, it) }, ::details, {
                    focusTask = null
                    selected = it
                }, scope, { dismiss(entry) },
                { protect(entry) }, depth, layout, corners, visible && !cleaning,
                splitStage != null && !entry.dockable, lifts, durationScale, neighborFade, onDragProgress) { departing ->
                leaving = if (departing) leaving + entry.id else leaving - entry.id
            }
        }
        val verticalEnter = remember { Animatable(if (drag != null) 1f else 0f) }
        if (vertical && drag == null) {
            LaunchedEffect(generation, durationScale) {
                verticalEnter.animateTo(
                    1f,
                    spring(
                        RecentLayout.VERTICAL_ENTER_DAMPING,
                        RecentLayout.VERTICAL_ENTER_STIFFNESS / (durationScale * durationScale),
                    ),
                )
            }
        }
        val itemFadeIn = remember(durationScale) { tween<Float>((220 * durationScale).roundToInt()) }
        val itemPlacement = remember(durationScale) {
            spring<androidx.compose.ui.unit.IntOffset>(
                RecentLayout.FILL_DAMPING,
                fillStiffness,
            )
        }
        val grid = if (vertical || pad != null) rememberLazyGridState() else null
        val hostView = LocalView.current
        if (grid != null && tune.scrollHaptic != "0") {
            LaunchedEffect(grid, tune.scrollHaptic) {
                var previous = grid.firstVisibleItemIndex
                snapshotFlow { grid.firstVisibleItemIndex }.collect { current ->
                    if (current != previous && grid.isScrollInProgress) {
                        home.haptics.playScroll(hostView, tune.scrollHaptic)
                    }
                    previous = current
                }
            }
        }
        // Only consumed scroll moves the thumbnail. Include flings, exclude overscroll.
        val gridCards = if (grid == null) cards else cards.nestedScroll(remember(host) {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    val preview = host.drag ?: return Offset.Zero
                    if (host.inline && !preview.fromHome) preview.gridOffset += consumed
                    return Offset.Zero
                }
            }
        })
        val trial = home.trial
        if (grid != null && trial != null) {
            // A new drag can take over a fling without ending the scroll scene.
            LaunchedEffect(grid, trial) {
                grid.interactionSource.interactions.collect {
                    if (it is DragInteraction.Start) trial.stage("grid.drag")
                }
            }
        }
        if (grid?.isScrollInProgress == true) {
            DisposableEffect(grid) {
                val scene = MotionScene.OverviewScroll.start()
                onDispose { scene.close() }
            }
        }
        if (grid != null && !visible && drag == null) {
            LaunchedEffect(grid) { grid.stopScroll() }
        }
        if (grid != null) LaunchedEffect(keyboardFocus?.taskId) {
            val index = entries.indexOfFirst { it.id == keyboardFocus?.taskId }
            if (index >= 0 && grid.layoutInfo.visibleItemsInfo.none { it.index == index }) grid.animateScrollToItem(index)
        }
        if (pad != null && grid != null) {
            val cardWidth = with(density) { pad.cardWidth.toDp() }
            LazyHorizontalGrid(
                rows = GridCells.Fixed(pad.rows), modifier = gridCards, state = grid, reverseLayout = true,
                userScrollEnabled = visible && !cleaning,
                contentPadding = with(density) {
                    PaddingValues(start = pad.start.toDp(), end = pad.end.toDp(),
                        top = pad.top.toDp(), bottom = pad.bottom.toDp())
                },
                horizontalArrangement = Arrangement.spacedBy(with(density) { pad.gap.toDp() }, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(with(density) { pad.rowGap.toDp() }),
            ) {
                itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                    val modifier = Modifier.width(cardWidth).animateItem(fadeInSpec = itemFadeIn, placementSpec = itemPlacement)
                    val moving = if (drag == null) modifier else modifier.graphicsLayer {
                        val x = pad.left(index) + pad.cardWidth / 2
                        val y = pad.imageTop(index) + (pad.cardHeight - pad.header) / 2
                        enterOverview(layout, drag, index, rtl, if (rtl) pad.width - x else x, y)
                    }
                    drawTask(entry, index, moving) { 0f }
                }
            }
        } else if (grid != null) {
            val gap = with(density) { layout.gap.toDp() }
            val start = layout.gridStart(entries.size)
            val edge = with(density) { start.toDp() }
            val columns = if (entries.size == 1) 1 else layout.columns
            // Advance the next row to the short card's bottom. The other lanes
            // reserve that inset above each card, restoring the normal row stride.
            val rowGap = with(density) { (layout.rowGap - inset).toDp() }
            LazyVerticalGrid(GridCells.Fixed(columns), modifier = gridCards, state = grid,
                userScrollEnabled = visible && !cleaning,
                contentPadding = PaddingValues(
                    start = edge,
                    end = edge,
                    top = with(density) { layout.top(entries.size).toDp() },
                    bottom = with(density) { layout.bottom(entries.size).toDp() },
                ),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(rowGap)) {
                itemsIndexed(entries, key = { _, entry -> entry.id }) { index, entry ->
                    val item = Modifier.fillMaxWidth().animateItem(fadeInSpec = itemFadeIn, placementSpec = itemPlacement)
                    val base = if (inset == 0f) item else {
                        // animateItem moves the row. Animate the lane change with the same spring.
                        val target = layout.laneInset(index, entries.size)
                        val offset by animateFloatAsState(
                            target, spring(RecentLayout.FILL_DAMPING, fillStiffness), label = "Waterfall lane",
                        )
                        item.layout { measurable, constraints ->
                            val card = measurable.measure(constraints)
                            layout(card.width, card.height + target.roundToInt()) {
                                card.place(0, offset.roundToInt())
                            }
                        }
                    }
                    val moving = if (drag == null && index < 6) {
                        // Stock _TaskWidgetState._enterSpringDescription: damping=0.86, response=0.35s.
                        base.graphicsLayer {
                            val t = verticalEnter.value
                            translationY = (1f - t) * (26f + (index % 4) * 10f) * density.density
                        }
                    } else if (drag == null) base else base.graphicsLayer {
                        val column = index % layout.columns
                        val origin = start + column * (layout.cardWidth + layout.gap) + layout.cardWidth / 2
                        val centerX = if (rtl) layout.width - origin else origin
                        val centerY = layout.verticalCenterY(index, entries.size)
                        enterOverview(layout, drag, index, rtl, centerX, centerY)
                    }
                    drawTask(entry, index, moving) { 0f }
                }
            }
        } else {
            // A cold launcher may receive UP before the task query completes. Choose the
            // page from the loaded list and retain it through removals and the exit fade.
            val startPage = remember(generation, layout, source, tune.centerFirst) {
                layout.firstPage(embedded && source == null, entries.size)
            }
            val initialPage = if (embedded && !visible && drag != null) 0 else startPage
            RecentCarousel(entries, layout, initialPage, keyboardFocus?.taskId ?: focusTask, drag, visible && !cleaning, carouselAnimation,
                home, embedded && selected == null, corners.radius, leaving, durationScale, cards, progress, lifts,
                onScrollTick = { home.haptics.playScroll(hostView, tune.scrollHaptic) },
                content = drawTask)
        }
        if (selected == null && (visible || warmUi && !tablet)) {
            val reveal = Modifier.graphicsLayer {
                alpha = if (visible) (drag?.settling ?: progress()).coerceIn(0f, 1f) else 0f
            }
            val clear: () -> Unit = {
                if (!cleaning) {
                    home.haptics.play(HomeHaptics.Effect.CLEAR)
                    val plan = OneKeyClean(entries, source, state.entries(Preference.PROTECTED), packageName)
                    if (plan.taskIds.isNotEmpty()) {
                        val sourceVisible = sourcePosition[0]?.takeIf { it.isAttached }?.let {
                            !it.findRootCoordinates().localBoundingBoxOf(it).isEmpty
                        } == true
                        val targetIds = plan.targets.mapTo(mutableSetOf()) { it.id }
                        cleaning = true
                        draggedCard = null
                        leaving = leaving + targetIds
                        scope.launch {
                            val scene = MotionScene.ClearTasks.start()
                            try {
                                val cleanup = async(Dispatchers.IO) {
                                    repository.clearAll(plan, splitStage != null)
                                }
                                cleanProgress.snapTo(0f)
                                cleanProgress.animateTo(
                                    1f,
                                    spring(.87f, 540f / (durationScale * durationScale)),
                                )
                                cleanup.await()
                                if (!ownsOverview()) return@launch
                                // The service queues cleanup and may retain protected or visible tasks.
                                val remaining = repository.tasks(source)
                                if (!ownsOverview()) return@launch
                                tasks = remaining
                                if (tablet) host.tasksChanged()
                                // dismissAllTaskViews resumes only the original, still-visible task.
                                val resume = remaining.firstOrNull { it.contains(source) }
                                if (splitStage == null && sourceVisible && resume != null) {
                                    open(resume)
                                } else if (splitStage == null || remaining.isEmpty()) {
                                    onFinish()
                                }
                            } finally {
                                scene.close()
                                leaving = leaving - targetIds
                                cleanProgress.snapTo(0f)
                                cleaning = false
                            }
                        }
                    }
                }
            }
            if (tablet) {
                PadOverviewButtons(repository, Modifier.align(Alignment.TopCenter).then(reveal), splitStage == null, clear)
            } else {
                if (visible && !isInMultiWindowMode && pairing == null && display?.displayId == 0) {
                    RelayBanner(state, catalog, grid, Modifier.align(Alignment.TopStart).then(reveal))
                }
                if (state.enabled(Preference.MEMORY)) {
                    MemoryInfo(generation, Modifier.align(Alignment.TopEnd).then(reveal))
                }
                if (!iosPhone && !tune.hideClear) {
                    ClearTasks(
                        Modifier.align(Alignment.BottomCenter).then(reveal).graphicsLayer { alpha *= tune.clearAlpha },
                        visible,
                        tune.clearBottomDp.dp,
                        clear,
                    )
                }
            }
        }
        pairing?.let { first ->
            Sheet(stringResource(R.string.split_screen), { pairing = null }) {
                val candidates = entries.filter { it.id >= 0 && it.panes.isEmpty() && it.packageName != first.packageName }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = pageHeight * .55f)) {
                    items(candidates, key = { it.id }) { other ->
                        Row(Modifier.fillMaxWidth().pressScale {
                            if (home.splitScreen.pair(first.id, other.id)) {
                                pairing = null
                            } else home.toast(R.string.not_available)
                        }.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            other.app?.let { AppIcon(it, 36.dp) }
                            Text(other.title, modifier = Modifier.weight(1f), fontSize = 16.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            if (first.app != null && other.app != null && !state.locked) {
                                Icon(MiuixIcons.Symbol.Add.toImageVector(), stringResource(R.string.pin_pair, first.title, other.title),
                                    Modifier.size(44.dp).pressScale {
                                        pairing = null
                                        pinPair(first.app, other.app, onFinish)
                                    }.padding(10.dp), tint = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
        selected?.let { selection ->
            val task = selection.task
            val split = task.id >= 0 && task.panes.isEmpty() && home.splitScreen.available &&
                entries.any { it.id >= 0 && it.panes.isEmpty() && it.packageName != task.packageName }
            TaskActions(selection, repository, task.blurred(blurred), task.locked(state), split, radius,
                stack = layout.stack, durationScale = durationScale,
                onFocus = { focusTask = task.id }, onClose = { selected = null }) { action ->
                selected = null
                when (action) {
                    TaskAction.LOCK, TaskAction.UNLOCK -> protect(task)
                    TaskAction.CIRCULATE -> if (!repository.circulate(task)) home.toast(R.string.not_available)
                    TaskAction.SPLIT -> {
                        if (android.os.Build.VERSION.SDK_INT >= 37) pairing = task
                        else if (!home.splitScreen.start(task.id)) home.toast(R.string.not_available)
                    }
                    TaskAction.WINDOW -> {
                        if (repository.windowed(task)) onFinish() else home.toast(R.string.not_available)
                    }
                    TaskAction.INFO -> details(task)
                }
            }
        }
    }
}

@Composable
private fun ComponentActivity.TaskCard(repository: TaskRepository, task: RecentTask, index: Int, locked: Boolean, blurred: Boolean, height: Dp, modifier: Modifier,
    open: (Rect) -> Unit, details: (RecentTask) -> Unit, options: (SelectedTask) -> Unit,
    overviewScope: CoroutineScope, dismiss: suspend () -> Boolean, lock: () -> Unit,
    depth: () -> Float, layout: RecentLayout, corners: TaskCorners, interactive: Boolean,
    unsupported: Boolean, lifts: MutableMap<Int, Float>?, durationScale: Float, neighborHeaderAlpha: () -> Float,
    onDragProgress: (Int, Float) -> Unit, onLeaving: (Boolean) -> Unit) {
    val verticalGrid = layout.vertical
    val iosDeck = layout.iosDeck
    val motion = home.overviewMotion
    val running = task.contains(motion.drag?.taskId)
    val capture = running && motion.inline
    var preview by remember(repository, task.id, task.panes, task.windowingMode) { mutableStateOf(repository.cachedSnapshot(task)) }
    LaunchedEffect(repository, task.id, task.panes, task.windowingMode, running, capture) {
        if (capture || !running && preview == null) {
            repository.snapshot(task, captureRunning = capture)?.let { preview = it }
        }
    }
    val coordinatesRef = remember(task.id) { arrayOfNulls<LayoutCoordinates>(1) }
    val rotation = LocalOverviewRotation.current
    fun cardBounds(): Rect? {
        val position = coordinatesRef[0]?.takeIf { it.isAttached } ?: return null
        return position.findRootCoordinates().localBoundingBoxOf(position, clipBounds = false)
    }
    fun menuBounds(): Rect? {
        val bounds = cardBounds() ?: return null
        return rotation?.overviewBounds(bounds) ?: bounds
    }
    val privacy = stringResource(R.string.hide_preview)
    var displacement by remember(task.id) { mutableFloatStateOf(0f) }
    var cardExtent by remember(task.id) { mutableFloatStateOf(1f) }
    var leaving by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val velocity = remember(task.id) { VelocityTracker() }
    var killDistance by remember(task.id) { mutableFloatStateOf(0f) }
    var tracking by remember(task.id) { mutableStateOf(false) }
    val paging = if (iosDeck) remember(layout) { iosDeckPagingSpring(layout.width / layout.unit) } else null
    val interaction = remember(task.id) { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (!iosDeck && pressed && interactive && !leaving) .95f else 1f,
        animationSpec = spring(.86f, 385f / (durationScale * durationScale)),
        label = "Task press",
    )
    DisposableEffect(lifts, task.id) {
        onDispose {
            lifts?.remove(task.id)
            onDragProgress(task.id, 0f)
        }
    }
    fun place(value: Float) {
        displacement = value
        if (lifts != null && !locked) {
            if (value >= 0f) lifts.remove(task.id)
            else lifts[task.id] = (-value / killDistance.coerceAtLeast(1f)).coerceAtMost(1f)
        }
    }
    fun startDrag() {
        restoring?.cancel()
        motion.takeCards()
        velocity.resetTracking()
        if (iosDeck) {
            tracking = true
            killDistance = layout.centerY / layout.magnification(depth()) + layout.cardHeight * .5f
        }
    }
    fun reportDrag(value: Float) {
        val fraction = if (cardExtent > 1f) (abs(value) / cardExtent).coerceIn(0f, 1f) else 0f
        onDragProgress(task.id, fraction)
    }
    fun updateDisplacement(delta: Float, threshold: Float) {
        val previous = displacement
        displacement += delta
        reportDrag(displacement)
        if (abs(previous) < threshold && abs(displacement) >= threshold) {
            home.haptics.play(HomeHaptics.Effect.LIGHT)
        }
    }
    fun restore(speed: Float = 0f) {
        restoring?.cancel()
        tracking = false
        restoring = scope.launch {
            val spec = paging ?: spring(.85f, 510f / (durationScale * durationScale))
            animate(displacement, 0f, speed, spec) { value, _ ->
                place(value)
                if (!iosDeck) reportDrag(value)
            }
            if (!iosDeck) onDragProgress(task.id, 0f)
        }
    }
    fun glideOut(target: Float, speed: Float) {
        if (leaving) return
        leaving = true
        tracking = false
        if (!iosDeck) onLeaving(true)
        // Scrolling a departing cell out of the lazy grid must not cancel its dismissal.
        overviewScope.launch {
            val scene = MotionScene.DismissTask.start()
            var removed = false
            try {
                val exit = Animatable(displacement)
                if (target < 0f) exit.updateBounds(lowerBound = target)
                else exit.updateBounds(upperBound = target)
                val carry = if (target * speed > 0f) speed else 0f
                val exitSpec = paging ?: spring(.87f, 540f / (durationScale * durationScale))
                exit.animateTo(if (iosDeck) target else target * 1.25f, exitSpec, initialVelocity = carry) {
                    place(value)
                    if (!iosDeck) reportDrag(value)
                }
                removed = dismiss()
            } finally {
                scene.close()
                if (!iosDeck) onDragProgress(task.id, 0f)
                if (!iosDeck) onLeaving(false)
                if (!removed) {
                    leaving = false
                    restore()
                }
            }
        }
    }
    val position = modifier.graphicsLayer {
        compositingStrategy = CompositingStrategy.ModulateAlpha
        cardExtent = (if (verticalGrid) size.width else size.height).coerceAtLeast(1f)
        if (verticalGrid) {
            val amount = if (locked) afterFrictionValue(displacement, size.width) else displacement
            translationX = amount
            alpha = (1f - abs(amount) / size.width).coerceIn(0f, 1f)
        } else if (iosDeck) {
            translationY = displacement
        } else {
            val pose = cardSwipeTransform(displacement, size.height, layout.stack,
                canLock = task.id >= 0, flatSwipe = layout.tune.flatSwipe)
            translationY = pose.translationY
            scaleX = pose.scale
            scaleY = pose.scale
            // Fade out only during the final off-screen tail of a stack dismiss.
            alpha = if (layout.stack && leaving && displacement < -size.height) {
                (1f + (displacement + size.height) / (size.height * .25f)).coerceIn(0f, 1f)
            } else pose.alpha
        }
    }
    val card = if (!interactive) position else position.pointerInput(locked, task.id, layout, leaving) {
        if (leaving) return@pointerInput
        var rawOffset = 0f
        var lastMove = 0L
        // VelocityTracker retains the last moving samples while the finger is stationary.
        fun releaseSpeed(): Float {
            if (SystemClock.uptimeMillis() - lastMove > 60L) return 0f
            val speed = velocity.calculateVelocity()
            return if (verticalGrid) speed.x else speed.y
        }
        if (verticalGrid) {
            detectHorizontalDragGestures(
                onDragStart = { startDrag() },
                onDragCancel = { restore() },
                onDragEnd = {
                    val speed = releaseSpeed()
                    if (abs(displacement) > 60.dp.toPx() && !locked) {
                        glideOut(if (displacement < 0) -size.width.toFloat() else size.width.toFloat(), speed)
                    } else restore(speed)
                }
            ) { change, amount ->
                change.consume()
                lastMove = change.uptimeMillis
                updateDisplacement(if (locked) amount * .24f else amount, 60.dp.toPx())
                velocity.addPosition(change.uptimeMillis, Offset(displacement, 0f))
            }
        } else detectVerticalDragGestures(
            onDragStart = {
                startDrag()
                rawOffset = when {
                    !iosDeck -> displacement
                    displacement > 0f -> iosRubberBandTravel(displacement, layout.cardHeight)
                    locked -> -iosRubberBandTravel(-displacement, layout.cardHeight)
                    else -> displacement
                }
                lastMove = SystemClock.uptimeMillis()
            },
            onDragCancel = { restore() },
            onDragEnd = {
                val speed = releaseSpeed()
                val remove = if (iosDeck) {
                    iosDeckDismisses(-displacement, -speed, killDistance, layout.unit * layout.scale)
                } else displacement < -68.dp.toPx()
                if (remove && !locked) {
                    glideOut(if (iosDeck) -killDistance else -size.height.toFloat(), speed)
                } else {
                    if (!iosDeck && displacement > 65.dp.toPx()) lock()
                    restore(speed)
                }
            }
        ) { change, amount ->
            change.consume()
            lastMove = change.uptimeMillis
            if (iosDeck) {
                rawOffset += amount
                val offset = when {
                    rawOffset > 0f -> iosRubberBand(rawOffset, layout.cardHeight)
                    locked -> -iosRubberBand(-rawOffset, layout.cardHeight)
                    else -> rawOffset.coerceAtLeast(-killDistance)
                }
                place(offset)
            } else {
                updateDisplacement(if (locked && amount < 0f) amount * .24f else amount,
                    if (displacement < 0f) 68.dp.toPx() else 65.dp.toPx())
            }
            velocity.addPosition(change.uptimeMillis, Offset(0f, displacement))
        }
    }
    val highlighted = iosDeck && (pressed || tracking)
    val titleVisibility = if (iosDeck) animateFloatAsState(
        if (tracking || leaving) 0f else 1f,
        spring(1f, IOS_DECK_KILL_STIFFNESS),
        label = "Card title visibility",
    ) else null
    val touchScale = if (iosDeck) animateFloatAsState(
        targetValue = if (highlighted) IOS_DECK_TOUCHED_SCALE else 1f,
        animationSpec = spring(IOS_DECK_TOUCH_DAMPING, IOS_DECK_TOUCH_STIFFNESS),
        label = "IosCardTouchScale",
    ) else null
    val cardLayer = if (touchScale != null) card.graphicsLayer {
        scaleX = touchScale.value
        scaleY = touchScale.value
    } else card
    Column(cardLayer) {
        val tablet = layout.pad != null
        val headerHeight = with(LocalDensity.current) { layout.header.toDp() }
        val iconSize = when {
            tablet -> 32.dp
            iosDeck -> layout.headerIcon.dp
            else -> 28.dp
        }
        val iconGap = if (iosDeck) IOS_DECK_ICON_LABEL_GAP_DP.dp else 6.dp
        val headerBottom = if (iosDeck) IOS_DECK_HEADER_SNAPSHOT_GAP_DP.dp else 5.dp
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val centerHeader = !tablet && !iosDeck && layout.tune.titleCenter
        val titleShift = if (tablet || iosDeck) 0f else layout.tune.titlePaddingDp
        val leading = when {
            centerHeader -> 0.dp
            iosDeck -> layout.headerInset.dp
            tablet -> 5.dp
            else -> 6.dp
        }
        fun Modifier.detailsClick(entry: RecentTask): Modifier {
            if (!interactive || leaving || tracking) return this
            return clickable(interactionSource = null, indication = null) { details(entry) }
        }
        val header = if (task.panes.isEmpty()) Modifier.detailsClick(task) else Modifier
        Row(
            header.fillMaxWidth().height(headerHeight)
                .padding(start = leading, top = if (iosDeck) headerBottom else 0.dp, bottom = headerBottom)
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                    if (iosDeck) {
                        val reveal = motion.drag?.settling?.let { (it * 2f).coerceIn(0f, 1f) } ?: 1f
                        alpha = reveal * iosDeckHeaderOpacity(depth()) * (motion.deckHome?.headerAlpha ?: 1f) *
                            (1f - home.transitions.motion.taskExpansion) *
                            (titleVisibility?.value ?: 1f)
                    } else {
                        translationX = titleShift * density * if (rtl) -1f else 1f
                        val distance = ((-depth() - .35f) * 6f).coerceIn(0f, 1f)
                        val reveal = motion.drag?.settling?.let { (it * 1.6f - .1f).coerceIn(0f, 1f) } ?: 1f
                        alpha = reveal * (1f - distance) * neighborHeaderAlpha()
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (centerHeader) Arrangement.spacedBy(iconGap, Alignment.CenterHorizontally)
                else Arrangement.spacedBy(iconGap),
        ) {
            val iconBlur = { layout.iconBlurDp(depth()) }
            if (task.panes.isEmpty()) TaskHeaderIcon(task, iconBlur, iconSize)
            else for (pane in task.panes) key(pane.task.id) {
                Box(Modifier.detailsClick(pane.task)) { TaskHeaderIcon(pane.task, iconBlur, iconSize) }
            }
            val fade = Modifier.graphicsLayer { alpha = layout.titleAlpha(depth(), index) }
            if (task.panes.isEmpty()) Text(
                task.title,
                color = Color.White,
                fontSize = when {
                    iosDeck -> 15.sp
                    tablet -> 14.sp
                    else -> 13.sp
                },
                fontWeight = if (iosDeck) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, false).then(fade),
            )
            AnimatedVisibility(
                visible = locked,
                enter = fadeIn(tween((160 * durationScale).roundToInt())) + scaleIn(
                    initialScale = .6f,
                    animationSpec = spring(.8f, 450f / (durationScale * durationScale)),
                ),
                exit = fadeOut(tween((120 * durationScale).roundToInt())) + scaleOut(targetScale = .6f),
            ) {
                Icon(MiuixIcons.Symbol.Lock.toImageVector(), null, Modifier.size(14.dp).then(fade), tint = Color.White)
            }
        }
        val shadow = if (iosDeck) {
            val cardShape = WindowCorners(corners.radius).shape()
            Modifier.dropShadow(cardShape) {
                radius = (if (highlighted) IOS_DECK_TOUCHED_SHADOW_RADIUS_DP else IOS_DECK_SHADOW_RADIUS_DP).dp.toPx()
                color = Color.Black
                alpha = if (highlighted) IOS_DECK_TOUCHED_SHADOW_ALPHA else IOS_DECK_SHADOW_ALPHA
                offset = if (highlighted) Offset(0f, 25.dp.toPx()) else Offset.Zero
            }
        } else Modifier
        val radiusDp = with(LocalDensity.current) { corners.radius.toDp() }
        val image = Modifier.fillMaxWidth().height(height).onPlaced { coordinatesRef[0] = it }.then(shadow).graphicsLayer {
            alpha = when {
                home.transitions.motion.openingTask == task.id -> 0f
                running && motion.drag?.gridWindowMoving == true -> 0f
                iosDeck && running -> (((motion.drag?.settling ?: 1f) - .92f) * 12.5f).coerceIn(0f, 1f)
                else -> 1f
            }
            if (!iosDeck) {
                scaleX = pressScale
                scaleY = pressScale
                if (layout.stack) {
                    val stackShadow = layout.shadowAlpha(depth())
                    shadowElevation = if (stackShadow > 0f) 18f * density * stackShadow else 0f
                    shape = RoundedRectangle(radiusDp)
                    ambientShadowColor = Color.Black.copy(alpha = .28f * stackShadow)
                    spotShadowColor = Color.Black.copy(alpha = .42f * stackShadow)
                }
            }
        }
        val actions = if (!interactive || leaving) image else image.semantics {
            customActions = listOf(CustomAccessibilityAction(privacy) {
                home.edit { state -> state.toggleEntry(Preference.BLURRED, task.packageName) }
                true
            })
        }.combinedClickable(
            interactionSource = interaction, indication = null,
            onLongClick = { menuBounds()?.let { options(SelectedTask(task, it, preview, ::menuBounds)) } },
            onClick = { cardBounds()?.let(open) },
        )
        val focus = if (home.recentsKeyboard.focus?.taskId == task.id) {
            val radius = with(LocalDensity.current) { corners.radius.toDp() }
            Modifier.border(3.dp, Color.White.copy(.5f), RoundedRectangle(radius))
        } else Modifier
        val dimAmount: () -> Float = if (iosDeck) {
            { iosDeckDimming(index, depth()) * (motion.deckHome?.stacked ?: 1f) }
        } else {
            { layout.cardDim(depth()) }
        }
        val blurEnabled = layout.stack && (if (iosDeck) layout.tune.iosCardBlur else layout.tune.cardBlur)
        val blurAmount = { layout.cardBlurProgress(depth()) * 12f }
        if (unsupported) {
            Box(actions.then(focus), contentAlignment = Alignment.TopCenter) {
                TaskImage(task, preview, blurred, corners, Modifier.fillMaxSize(), depth, dimAmount, blurEnabled, blurAmount, iosDeck)
                Text(stringResource(R.string.task_no_split), color = Color.White, fontSize = 12.sp,
                    modifier = Modifier.padding(8.dp).background(Color.Black.copy(.32f), ContinuousCapsule)
                        .padding(horizontal = 10.dp, vertical = 7.dp))
            }
        } else TaskImage(task, preview, blurred, corners, actions.then(focus), depth, dimAmount, blurEnabled, blurAmount, iosDeck)
    }
}

@Composable
private fun ComponentActivity.PadOverviewButtons(
    repository: TaskRepository,
    modifier: Modifier,
    showDevices: Boolean,
    onClear: () -> Unit,
) {
    val devices by produceState<Intent?>(null, repository, showDevices) {
        value = if (showDevices) repository.deviceWorld() else null
    }
    val clear = stringResource(R.string.clear_all)
    val world = stringResource(R.string.circulate_task)
    Row(modifier.fillMaxWidth().padding(horizontal = 40.dp).padding(top = 42.dp),
        verticalAlignment = Alignment.CenterVertically) {
        devices?.let { target ->
            WorkspaceGlass(Modifier.size(98.dp, 44.dp).semantics { contentDescription = world }.pressScale {
                runCatching { startActivity(target) }.onFailure { home.toast(R.string.not_available) }
            }, 22.dp, ContinuousCapsule, recentsGlass) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val icon = Modifier.size(28.dp, 24.dp)
                    Illustration("recents/ic_task_world_circulate.svg", icon, 104) {
                        TaskActionIcon(TaskAction.CIRCULATE, icon)
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        WorkspaceGlass(Modifier.height(44.dp).semantics { contentDescription = clear }.pressScale(onClear),
            22.dp, ContinuousCapsule, recentsGlass) {
            Row(Modifier.fillMaxHeight().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val broom = launcherIllustration("recents/recent_clear_broom_icon.svg", 84)
                if (broom != null) {
                    Image(broom.asImageBitmap(), null, Modifier.size(20.dp),
                        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color.White))
                } else Icon(MiuixIcons.Symbol.Close1.toImageVector(), null, Modifier.size(20.dp), tint = Color.White)
                Text(stringResource(R.string.pad_clear_all), fontSize = 14.sp, color = Color.White, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ClearTasks(modifier: Modifier, visible: Boolean, bottomPadding: Dp = 16.dp, onClear: () -> Unit) {
    val label = stringResource(R.string.clear_all)
    val glass = LocalWorkspaceMaterial.current.glass
    val dark = glass || isHomeDarkTheme()
    val variant = if (dark) "night" else "day"
    val name = if (glass) "icon_recents_clear_all" else "btn_clear_all"
    // Warm the glass and artwork during hold without a live click target.
    val action = if (visible) Modifier.semantics { contentDescription = label }.pressScale(onClear) else Modifier
    val inset = if (LocalOverviewRotation.current == null) Modifier.navigationBarsPadding() else Modifier.padding(bottom = 8.dp)
    val extraBottom = (bottomPadding - 16.dp).coerceAtLeast(0.dp)
    val innerBottom = minOf(bottomPadding, 16.dp)
    val button = modifier.then(inset).padding(bottom = extraBottom).size(92.dp).then(action)
    Box(button.padding(bottom = innerBottom), contentAlignment = Alignment.Center) {
        val icon: @Composable () -> Unit = {
            Illustration("3.0x/${name}_$variant.webp", Modifier.size(if (glass) 23.dp else 62.dp)) {
                Icon(MiuixIcons.Symbol.Close1.toImageVector(), null, Modifier.size(23.dp),
                    tint = if (dark) Color.White else Color.Black)
            }
        }
        if (glass) {
            WorkspaceGlass(Modifier.size(52.dp), 26.dp, ContinuousCapsule, recentsGlass) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { icon() }
            }
        } else icon()
    }
}

@Composable
private fun ComponentActivity.MemoryInfo(generation: Int, modifier: Modifier) {
    val memory by produceState<RecentMemory?>(null, generation) {
        value = withContext(Dispatchers.IO) { recentMemory() }
    }
    val data = memory ?: return
    val ink = Color.White.copy(alpha = .8f)
    Row(
        modifier.windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
            .padding(end = 16.dp).height(59.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(stringResource(R.string.memory_usage, data.free), color = ink, fontSize = 12.sp, maxLines = 1)
        Spacer(Modifier.width(1.dp).height(12.dp).background(ink))
        val label = if (data.extra > 0) stringResource(R.string.memory_extended, data.total, data.extra)
            else stringResource(R.string.memory_total, data.total)
        Text(label, color = ink, fontSize = 12.sp, maxLines = 1)
    }
}

internal class RecentMemory(val free: Float, val total: Float, val extra: Float) {
    val usedMiB = ((total + extra - free) * 1024f).toInt().coerceAtLeast(0)
    val percent = (usedMiB * 100f / ((total + extra) * 1024f).coerceAtLeast(1f)).toInt().coerceIn(0, 100)
}

internal fun Context.recentMemory(): RecentMemory {
    val gib = 1_073_741_824f
    val fallback by lazy { ActivityManager.MemoryInfo().also { getSystemService<ActivityManager>()!!.getMemoryInfo(it) } }
    val hardware = runCatching { Class.forName("miui.util.HardwareInfo") }.getOrNull()
    fun bytes(method: String) = runCatching { (hardware?.getMethod(method)?.invoke(null) as? Number)?.toLong() }
        .getOrNull()?.takeIf { it > 0 }
    val physical = bytes("getTotalPhysicalMemory") ?: fallback.totalMem
    val free = bytes("getFreeMemory") ?: fallback.availMem
    val extended = Settings.Global.getInt(contentResolver, "isExternalRamOn", 0) == 1
    val extra = if (extended) {
        bytes("getExtendedMemoryExtraSize")?.let { it / gib } ?: runCatching {
            val value = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                .invoke(null, "persist.miui.extm.bdsize") as String
            value.toFloat() / 1024f
        }.getOrDefault(0f)
    } else 0f
    val extraFree = if (extended) bytes("getExtendedMemoryExtraFree") ?: 0L else 0L
    return RecentMemory((free + extraFree) / gib, physical / gib, extra)
}

@Composable
private fun TaskHeaderIcon(task: RecentTask, iconBlurDp: () -> Float, size: Dp) {
    // Leave the blur kernel transparent space on every side of the icon.
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Box(Modifier.requiredSize(size + 28.dp).graphicsLayer {
            setHomeBlur(iconBlurDp())
        }.padding(14.dp)) {
            if (task.app != null) AppIcon(task.app, size) else {
                val context = LocalContext.current
                val image by produceState<Bitmap?>(null, task.component, task.userId) {
                    value = withContext(Dispatchers.IO) {
                        runCatching {
                            val pm = context.packageManager
                            val launcher = context.getSystemService(android.content.pm.LauncherApps::class.java)
                            val user = android.os.UserHandle.getUserHandleForUid(task.userId * 100000)
                            val info = launcher.getApplicationInfo(task.packageName, 0, user)
                            info.loadIcon(pm).toIconBitmap()
                        }.getOrNull()
                    }
                }
                image?.let { IconImage(it, 7.dp, Modifier.fillMaxSize(), bloom = false) }
            }
        }
    }
}

// ClipRSuperellipse samples one corner for the whole deck. A full path clip
// otherwise requires new screen-sized masks as each card is scaled and moved.
internal class TaskCorners(val radius: Float) {
    val mask: BitmapShader by lazy(LazyThreadSafetyMode.NONE) {
        val side = (radius * 2).roundToInt().coerceAtLeast(1) + 1
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ALPHA_8)
        val path = continuousPath(Size(side * 2f, side * 2f), radius)
        Canvas(bitmap).drawPath(path.asAndroidPath(), Paint(Paint.ANTI_ALIAS_FLAG))
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }
    }
}

private const val TASK_SNAPSHOT = """
uniform shader snapshot;
uniform shader corner;
uniform float2 bounds;
uniform half brightness;
layout(color) uniform half4 background;

half4 main(float2 p) {
    half4 color = snapshot.eval(p);
    half mask = corner.eval(min(p, bounds - p)).a;
    half3 rgb = color.rgb + background.rgb * (1.0 - color.a);
    return half4(rgb * brightness, 1.0) * mask;
}
"""

private const val TASK_SNAPSHOT_UNCLIPPED = """
uniform shader snapshot;
uniform half brightness;
layout(color) uniform half4 background;

half4 main(float2 p) {
    half4 color = snapshot.eval(p);
    half3 rgb = color.rgb + background.rgb * (1.0 - color.a);
    return half4(rgb * brightness, 1.0);
}
"""

// TaskThumbnail rotates an old snapshot into the current display orientation
// before cropping. Keep the hardware bitmap intact across orientation changes.
private fun TaskPreview.shader(size: Size, displayRotation: Int, upright: Boolean = false): BitmapShader {
    val landscape = size.width > size.height
    val turn = if (freeform || upright || rotation == null || landscape == (bitmap.width > bitmap.height)) 0 else {
        val delta = (rotation - displayRotation) and 3
        when (delta) {
            1 -> 90
            3 -> -90
            else -> 0
        }
    }
    val width = if (turn == 0) bitmap.width else bitmap.height
    val height = if (turn == 0) bitmap.height else bitmap.width
    val scale = maxOf(size.width / width, size.height / height)
    val crop = Matrix().apply {
        if (turn != 0) {
            setRotate(turn.toFloat())
            if (turn == 90) postTranslate(width.toFloat(), 0f) else postTranslate(0f, height.toFloat())
        }
        postScale(scale, scale)
        postTranslate((size.width - width * scale) / 2f, 0f)
    }
    return BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        setLocalMatrix(crop)
    }
}

@Composable
internal fun TaskPreviewImage(frame: TaskPreview, title: String?, blurred: Boolean, upright: Boolean = false) {
    val rotation = LocalOverviewRotation.current?.rootRotation ?: LocalView.current.display?.rotation ?: 0
    val content = Modifier.fillMaxSize().semantics { if (title != null) contentDescription = title }
    val image = if (frame.freeform) {
        content.layout { measurable, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val bitmap = frame.bitmap
            val scale = smallWindowScale(width, height, bitmap.width, bitmap.height)
            val child = measurable.measure(Constraints.fixed(
                (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1),
            ))
            layout(width, height) { child.place((width - child.width) / 2, (height - child.height) / 2) }
        }.clip(WindowCorners(with(LocalDensity.current) { 18.dp.toPx() }).shape())
    } else content
    Spacer(image.homeBlur(if (blurred) 34.dp else 0.dp).drawWithCache {
        val fill = ShaderBrush(frame.shader(size, rotation, upright))
        onDrawBehind { drawRect(fill) }
    })
}

@Composable
internal fun TaskImage(
    task: RecentTask, frame: TaskPreview?, blurred: Boolean, corners: TaskCorners,
    modifier: Modifier, depth: () -> Float = { 0f },
    dimAmount: () -> Float = { .5f * ((-depth() - .23f) * 2.5f).coerceIn(0f, 1f) },
    progressiveBlur: Boolean = false,
    blurRadiusDp: () -> Float = { 0f },
    iosDeck: Boolean = false,
) {
    val background = if (isHomeDarkTheme()) Color(0xFF26262A) else Color(0xFFF7F7F8)
    val surface = if (frame != null) modifier.semantics { contentDescription = task.title } else modifier
    if (frame != null && !blurred && !frame.freeform) {
        val rotation = LocalOverviewRotation.current?.rootRotation ?: LocalView.current.display?.rotation ?: 0
        if (progressiveBlur) {
            Box(surface.clip(WindowCorners(corners.radius).shape()).background(background)) {
                val shader = remember { RuntimeShader(TASK_SNAPSHOT_UNCLIPPED) }
                Spacer(Modifier.fillMaxSize().graphicsLayer { setHomeBlur(blurRadiusDp()) }.drawWithCache {
                    shader.setInputShader("snapshot", frame.shader(size, rotation))
                    shader.setColorUniform("background", background.toArgb())
                    val fill = ShaderBrush(shader)
                    onDrawBehind {
                        shader.setFloatUniform("brightness", 1f - dimAmount())
                        drawRect(fill)
                    }
                })
            }
            return
        }
        val shader = remember { RuntimeShader(TASK_SNAPSHOT) }
        Spacer(surface.drawWithCache {
            shader.setInputShader("snapshot", frame.shader(size, rotation))
            shader.setInputShader("corner", corners.mask)
            shader.setFloatUniform("bounds", size.width, size.height)
            shader.setColorUniform("background", background.toArgb())
            val fill = ShaderBrush(shader)
            onDrawBehind {
                shader.setFloatUniform("brightness", 1f - dimAmount())
                drawRect(fill)
            }
        })
        return
    }
    val backdrop = when {
        frame?.freeform != true -> Modifier.background(background)
        !iosDeck -> Modifier.background(Color(0x33FFFFFF))
        LocalWorkspaceMaterial.current.enabled -> remember { Modifier.iosFreeformBackdrop() }
        else -> Modifier.background(background)
    }
    Box(surface.clip(WindowCorners(corners.radius).shape()).drawWithContent {
        drawContent()
        val amount = dimAmount()
        if (amount > 0f) drawRect(Color.Black.copy(alpha = amount))
    }.then(backdrop), contentAlignment = Alignment.Center) {
        val innerBlur = if (progressiveBlur && !blurred) Modifier.graphicsLayer { setHomeBlur(blurRadiusDp()) } else Modifier
        if (frame != null) {
            TaskPreviewImage(frame, null, blurred)
            if (!blurred) return@Box
            // Stock task_view_blur_icon.png is 109x114 px at 3x (~36.3x38 dp).
            val shield = Modifier.size(36.33.dp, 38.dp)
            Illustration("recents/task_view_blur_icon.png", shield) {
                PrivacyShieldFallback(shield)
            }
        } else task.app?.let { AppIcon(it, 58.dp, innerBlur) }
    }
}

@Composable
private fun PrivacyShieldFallback(modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width
        val h = size.height
        val gap = w * .045f
        val left = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * .5f - gap, h * .04f)
            lineTo(w * .08f, h * .24f)
            lineTo(w * .08f, h * .76f)
            lineTo(w * .5f - gap, h * .96f)
            close()
        }
        val right = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * .5f + gap, h * .04f)
            lineTo(w * .92f, h * .24f)
            lineTo(w * .92f, h * .76f)
            lineTo(w * .5f + gap, h * .96f)
            close()
        }
        val tint = androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color.White.copy(alpha = .58f), Color.White.copy(alpha = .36f)),
        )
        drawPath(left, tint)
        drawPath(right, tint)
    }
}
