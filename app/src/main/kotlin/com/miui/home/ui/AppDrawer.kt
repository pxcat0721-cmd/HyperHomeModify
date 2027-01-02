package com.miui.home.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Process
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.miui.home.launcher.badgeKey
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import kotlin.math.roundToInt
import com.miui.home.model.*
import com.miui.home.settings.AllAppsSettingsActivity
import com.miui.home.widget.ClassicClock
import com.miui.home.widget.Weather
import com.miui.home.widget.WeatherCard
import java.time.LocalDateTime
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

@Composable
fun AppDrawer(ui: Interactions, state: HomeState, catalog: Catalog, search: Boolean, filteredBackdrop: Boolean = false) {
    CompositionLocalProvider(LocalDensity provides launcherDensity()) {
        DrawerContent(ui, state, catalog, search, filteredBackdrop)
    }
}

@Composable
private fun DrawerContent(ui: Interactions, state: HomeState, catalog: Catalog, search: Boolean, filteredBackdrop: Boolean) {
    val visible = ui.showingDrawer || search
    val appearance = state.get(Preference.DRAWER_COLOR)
    val automatic = appearance == "system"
    val opacity = if (automatic) 0f else state.get(Preference.DRAWER_ALPHA).toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
    val light = if (opacity < .5f) LocalHomeInk.current == Color.Black else appearance == "light"
    val ink = if (light) Color.Black else Color.White
    val background = if (appearance == "light" || (automatic && light)) Color(0xFFF7F7F7) else Color.Black
    val field = rememberTextFieldState()
    val query = field.text.toString().trim()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var searching by remember { mutableStateOf(search) }
    var editing by remember { mutableStateOf<DrawerCategory?>(null) }
    var selected by ui::drawerMenu
    var selectedColor by remember { mutableIntStateOf(0) }
    var revealOrigin by remember { mutableStateOf(Offset.Zero) }
    val reveal = remember { Animatable(1f) }
    val apps = remember(catalog, state.hidden, ui.workOnly) {
        val hidden = state.hidden
        catalog.entries.filter { it.key.key !in hidden && (!ui.workOnly || it.user != Process.myUserHandle()) }
            .sortedBy { it.initial == '#' }
    }
    val groups = if (!search && state.enabled(Preference.DRAWER_CATEGORIES)) drawerCategories(catalog) else emptyList()
    val categories = remember(apps, groups) {
        val keys = apps.mapTo(mutableSetOf()) { it.categoryKey }
        groups.filter { group -> group.members.any { it in keys } }
    }
    val pager = rememberPagerState { 1 + categories.size }
    val current = if (searching) 0 else pager.currentPage
    val grid = rememberLazyGridState()
    val columns = ui.geometry.drawerColumns
    val colorsEnabled = !searching && current == 0 && state.enabled(Preference.COLOR_FILTER)
    val barHeight = if (colorsEnabled) drawerFilterHeight else drawerSearchHeight
    val colors by produceState<Map<AppKey, Int>>(emptyMap(), apps, colorsEnabled) {
        if (colorsEnabled && value.keys != apps.mapTo(mutableSetOf()) { it.key }) {
            value = withContext(Dispatchers.Default) {
                val now = LocalDateTime.now()
                apps.associate { it.key to ui.home.apps.colorIndex(it, now) }
            }
        }
    }
    val filtered = remember(apps, query, searching, selectedColor, colors) {
        when {
            searching -> apps.filter { it.matches(query) }
            selectedColor == 0 -> apps
            else -> apps.filter { colors[it.key] == selectedColor }
        }
    }
    if (visible) {
        @Suppress("DEPRECATION")
        SearchWindowAdjustment(ui.activity.window, WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        DisposableEffect(ui) {
            onDispose {
                ui.drawerIndex = androidx.compose.ui.geometry.Rect.Zero
                ui.drawerScrolled = { false }
                ui.drawerMenu = null
                ui.drawerEditing = false
            }
        }
    }
    LaunchedEffect(visible, search, ui.panel) {
        if (!visible) {
            if (searching) {
                focusManager.clearFocus()
                field.clearText()
                searching = false
            }
            editing = null
            selectedColor = 0
            if (pager.currentPage != 0) pager.scrollToPage(0)
            if (grid.canScrollBackward) grid.scrollToItem(0)
        } else if (search || ui.panel == Panel.DRAWER && state.enabled(Preference.AUTO_SEARCH)) {
            searching = true
        }
    }
    LaunchedEffect(searching) { if (searching) focus.requestFocus() }
    LaunchedEffect(query, selectedColor, searching) { grid.scrollToItem(0) }
    LaunchedEffect(current, colorsEnabled) { if (!colorsEnabled) selectedColor = 0 }
    LaunchedEffect(selectedColor) {
        if (selectedColor != 0 && state.enabled(Preference.COLOR_ANIMATION)) {
            reveal.snapTo(0f)
            reveal.animateTo(1f, tween((360 * state.durationScale).roundToInt(), easing = FastOutSlowInEasing))
        } else reveal.snapTo(1f)
    }
    SideEffect { ui.drawerEditing = visible && (editing != null || searching) }
    fun stopSearch() {
        focusManager.clearFocus()
        field.clearText()
        if (search) ui.back() else searching = false
    }
    BackHandler(enabled = searching && editing == null && ui.menu == null) { stopSearch() }
    val badges by ui.home.badges.collectAsStateWithLifecycle()
    val downloads by ui.home.downloads.collectAsStateWithLifecycle()
    val newApps = remember(state.workspace, state.savedLayouts) {
        (sequenceOf(state.workspace) + state.savedLayouts.values.asSequence()).flatMap { it.items.asSequence() }
            .filter { it.isNewInstall }.mapNotNull { it.appKey() }.toSet()
    }
    val suggested = remember(apps, columns, visible) {
        val frequencies = ui.home.getSharedPreferences("app_usage", 0).all
        apps.sortedByDescending { (frequencies[it.key.key] as? Long) ?: 0L }.take(columns * 2)
    }
    fun launch(entry: AppEntry, bounds: android.graphics.Rect?) {
        ui.activity.launch(entry.item(), bounds)
        if (ui.activity.primary) ui.homePressed()
    }
    val tile: @Composable (AppEntry) -> Unit = { entry ->
        val count = if (state.enabled(Preference.BADGES)) badges[badgeKey(entry.packageName, entry.key.profile)] ?: 0 else 0
        DrawerIcon(entry, ui, ink, count, downloads[entry.packageName]?.percent, entry.key in newApps, ::launch)
    }
    if (visible) {
        val drawerInk = LocalDrawerBarInk.current
        DisposableEffect(drawerInk, light) {
            drawerInk.value = light
            onDispose { drawerInk.value = null }
        }
    }
    val metrics = ui.geometry
    val rowHeight = (metrics.rowHeight / metrics.unit).dp
    val pins = if (ui.tablet && !ui.workOnly) ui.home.mirror.pins.collectAsStateWithLifecycle().value else emptyList()
    val horizontal = (metrics.left / metrics.unit).coerceIn(0f, 28f).dp
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val searchInsets = WindowInsets.navigationBars.union(drawerImeInsets())
    val back = LocalGlassBackdrop.current
    val panel = rememberLayerBackdrop(onDrawUnderlay = { back?.let { drawLayer(it.graphicsLayer) } })
    val scrim = when {
        filteredBackdrop -> Color.Transparent
        automatic -> background.copy(alpha = .18f)
        else -> background.copy(alpha = opacity)
    }
    val categoryScroll = remember(categories) { mutableMapOf<Int, LazyGridState>() }
    Box(Modifier.fillMaxSize().background(scrim)) {
        // Editing replaces the drawer content over the same blurred wallpaper.
        val groupToEdit = editing
        if (groupToEdit != null) {
            CategoryEditor(groupToEdit, groups, catalog, drawerInk = ink) { editing = null }
            return@Box
        }
        Box(Modifier.fillMaxSize().layerBackdrop(panel)) {
            if (searching) {
                SideEffect { ui.drawerScrolled = { true } }
                val results = if (query.isEmpty()) suggested else filtered
                LazyVerticalGrid(GridCells.Fixed(columns), state = grid,
                    modifier = Modifier.fillMaxSize().systemBarsPadding().windowInsetsPadding(searchInsets).padding(bottom = 74.dp)
                        .drawerFade(grid, fadeEnd = true),
                    contentPadding = PaddingValues(start = horizontal, end = horizontal, top = 58.dp, bottom = 12.dp),
                    verticalArrangement = if (query.isEmpty()) Arrangement.Bottom else Arrangement.spacedBy(10.dp)) {
                    items(results, key = { it.key.key }) { tile(it) }
                    if (query.isNotEmpty()) {
                        items(pins.filter { it.title.contains(query, true) || it.pkg.contains(query, true) },
                            key = { it.marker }) { PhonePinTile(ui, it, ink) }
                    }
                    if (query.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(R.string.drawer_market), Modifier.fillMaxWidth().clickable {
                            val request = Uri.Builder().scheme("market").authority("search")
                                .appendQueryParameter("q", query).build()
                            ui.activity.open(Intent(Intent.ACTION_VIEW, request).setPackage("com.xiaomi.market"))
                        }.padding(18.dp), color = ink)
                    }
                }
            } else {
                HorizontalPager(pager, Modifier.fillMaxSize().statusBarsPadding().padding(top = 78.dp),
                    userScrollEnabled = ui.menu == null && categories.isNotEmpty(),
                    key = { if (it == 0) 0 else categories[it - 1].id }) { index ->
                    val group = categories.getOrNull(index - 1)
                    val content = if (index == 0) filtered else remember(group, apps) {
                        apps.filter { it.categoryKey in group?.members.orEmpty() }
                    }
                    val list = if (group == null) grid else categoryScroll.getOrPut(group.id) { LazyGridState() }
                    if (index == current) SideEffect { ui.drawerScrolled = { list.canScrollBackward } }
                    val tips = if (index == 0 && selectedColor == 0 && state.enabled(Preference.SHOW_SUGGESTIONS))
                        suggested.take(columns) else emptyList()
                    var choosing by remember { mutableStateOf(false) }
                    Box(Modifier.fillMaxSize()) {
                        LazyVerticalGrid(GridCells.Fixed(columns), state = list,
                            modifier = Modifier.fillMaxSize()
                            .drawerFade(list)
                            .graphicsLayer { alpha = if (choosing) .48f else 1f }
                            .revealFrom(revealOrigin - Offset(0f, metrics.status + 78f * metrics.unit)) { reveal.value },
                            contentPadding = PaddingValues(start = horizontal, end = horizontal, top = 10.dp,
                                bottom = barHeight + 20.dp + bottomInset),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (tips.isNotEmpty()) {
                                items(tips, key = { "tip:${it.key.key}" }) { tile(it) }
                                item(span = { GridItemSpan(maxLineSpan) }) {
                                    Box(Modifier.fillMaxWidth().height(4.dp).offset(y = (-5).dp).padding(horizontal = 16.dp)) {
                                        Spacer(Modifier.fillMaxWidth().height(.5.dp).background(ink.copy(.14f)))
                                    }
                                }
                            }
                            items(content, key = { it.key.key }) { tile(it) }
                            if (group == null && selectedColor == 0) {
                                items(pins, key = { it.marker }) { PhonePinTile(ui, it, ink) }
                            }
                            if (group != null) item {
                                val size = (metrics.icon / metrics.unit).dp
                                val artwork = if (light) "ic_edit_light_new.svg" else "ic_edit_dark_new.svg"
                                Column(Modifier.fillMaxWidth().height(rowHeight).pressScale { editing = group }
                                    .padding(top = ((rowHeight - size - 19.dp) / 2).coerceAtLeast(0.dp)),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    Illustration(artwork, Modifier.size(size), metrics.icon.roundToInt()) {
                                        val tint = if (light) Color.Gray else Color.White
                                        Box(Modifier.size(size).background(tint.copy(alpha = .3f),
                                            RoundedRectangle(size * ICON_BLOOM_RADIUS)), contentAlignment = Alignment.Center) {
                                            Icon(MiuixIcons.Symbol.Edit.toImageVector(), null, Modifier.size(size / 2), tint = Color.White)
                                        }
                                    }
                                    IconLabel(stringResource(R.string.edit), metrics.text, Modifier.padding(top = 4.dp),
                                        color = ink, shadow = false)
                                }
                            }
                        }
                        if (group == null && selectedColor == 0 && content.isNotEmpty()) {
                            DrawerIndex(ui, list, content, if (tips.isEmpty()) 0 else tips.size + 1, columns, ink,
                                state.get(Preference.DRAWER_SCROLL) == "letters") { choosing = it }
                        }
                    }
                }
            }
        }
        CompositionLocalProvider(LocalGlassBackdrop provides panel) {
            Box(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 28.dp, end = 28.dp, top = 30.dp)) {
                if (!searching) DrawerTabs(categories, pager, ink, ui.activity.primary)
                else DrawerGlass(Modifier.align(Alignment.CenterEnd).size(40.dp).pressScale(::stopSearch), 40.dp) {
                    Icon(MiuixIcons.Symbol.Close1.toImageVector(), stringResource(R.string.close),
                        Modifier.align(Alignment.Center).size(21.dp), tint = ink)
                }
            }
            if (!searching) DrawerBottomGradient(barHeight, background)
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsPadding(searchInsets)
                .padding(horizontal = 28.dp, vertical = 8.dp)) {
                if (colorsEnabled) DrawerFilters(selectedColor, ink, { color, center ->
                    revealOrigin = center
                    selectedColor = color
                }, { searching = true })
                else DrawerSearch(field, focus, ink, Modifier.fillMaxWidth(), { searching = true }) {
                    filtered.firstOrNull()?.let { launch(it, null) }
                }
            }
        }
    }
    selected?.let { entry ->
        Sheet(entry.title, { selected = null }) {
            PreferencesGroup {
                PreferenceRow(stringResource(R.string.add_to_home)) {
                    if (state.locked) ui.home.toast(R.string.locked)
                    else ui.home.layout { it.add(entry.item(), ui.activePage) }
                    selected = null
                    ui.homePressed()
                }
                PreferenceRow(stringResource(R.string.app_info)) {
                    ui.activity.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${entry.packageName}")))
                    selected = null
                }
                PreferenceRow(stringResource(R.string.hide)) {
                    ui.home.edit { it.withHiddenIcons(it.hidden + entry.key.key, catalog) }
                    selected = null
                }
                if (entry.info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0) {
                    PreferenceRow(stringResource(R.string.uninstall)) {
                        ui.activity.open(Intent(Intent.ACTION_DELETE, Uri.parse("package:${entry.packageName}")))
                        selected = null
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.DrawerIndex(
    ui: Interactions, grid: LazyGridState, entries: List<AppEntry>, start: Int, columns: Int, ink: Color,
    letters: Boolean, onTracking: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val sections = remember(entries, start) {
        val first = linkedMapOf<Char, Int>()
        entries.forEachIndexed { index, entry -> first.putIfAbsent(entry.initial, index + start) }
        buildList {
            add('#' to 0)
            // LetterScrollBar.defaultIndexItem keeps the Latin rail stable across app changes.
            for (c in 'A'..'Z') add(c to (first[c] ?: -1))
            first.filterKeys { it != '#' && it !in 'A'..'Z' }.forEach { (c, index) -> add(c to index) }
            add('…' to (first['#'] ?: -1))
        }
    }
    val current by remember(grid, sections) {
        derivedStateOf {
            val index = grid.firstVisibleItemIndex
            if (index == 0) 0 else sections.indexOfLast { it.second in 0..index }.coerceAtLeast(0)
        }
    }
    var held by remember(sections) { mutableIntStateOf(-1) }
    var pointer by remember { mutableFloatStateOf(0f) }
    val trackHeight = if (letters) Modifier.heightIn(max = (sections.size * 18).dp) else Modifier.fillMaxHeight()
    val railInset = 78.dp + with(LocalDensity.current) { ui.geometry.status.toDp() }
    Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(bottom = railInset),
        contentAlignment = Alignment.CenterEnd) {
        DisposableEffect(ui) { onDispose { ui.drawerIndex = androidx.compose.ui.geometry.Rect.Zero } }
        Box(Modifier.then(trackHeight).fillMaxHeight().width(28.dp)
            .onGloballyPositioned { ui.drawerIndex = it.boundsInRoot() }
            .pointerInput(sections, letters, columns) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    fun jump(y: Float) {
                        val height = size.height.coerceAtLeast(1).toFloat()
                        val progress = (y / height).coerceIn(0f, 1f)
                        val index = if (letters) (sections.size * progress).toInt().coerceIn(sections.indices)
                            else (progress * entries.lastIndex / columns).roundToInt()
                        pointer = y.coerceIn(0f, height)
                        if (index == held) return
                        ui.home.haptics.play(com.miui.home.HomeHaptics.Effect.SECTION)
                        held = index
                        val position = if (letters) {
                            // An empty letter lands on the next populated section, or the end.
                            val next = (index..sections.lastIndex).firstOrNull { sections[it].second >= 0 }
                            if (next == null) start + entries.lastIndex else sections[next].second
                        } else index * columns
                        scope.launch { grid.scrollToItem(position) }
                    }
                    try {
                        onTracking(letters)
                        jump(down.position.y)
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                            jump(change.position.y)
                        }
                    } finally {
                        onTracking(false)
                        held = -1
                    }
                }
            }) {
            if (letters) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    sections.forEachIndexed { index, (letter, _) ->
                        val active = if (held < 0) current == index else held == index
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Text(letter.toString(), color = if (active) Color(0xFF3482FF) else ink,
                                fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
                sections.getOrNull(held)?.let { (letter, _) ->
                    Box(Modifier.offset { IntOffset((-54).dp.roundToPx(), (pointer - 30.dp.toPx()).roundToInt()) }
                        .requiredSize(60.dp).background(Color.White, ContinuousCapsule), contentAlignment = Alignment.Center) {
                        Text(letter.toString(), color = Color(0xFF3482FF), fontSize = 26.sp)
                    }
                }
            } else Spacer(Modifier.fillMaxSize().drawBehind {
                val info = grid.layoutInfo
                val visible = info.visibleItemsInfo.size
                if (visible == 0 || visible >= info.totalItemsCount) return@drawBehind
                val height = (size.height * visible / info.totalItemsCount).coerceAtLeast(32.dp.toPx())
                val progress = grid.firstVisibleItemIndex.toFloat() / (info.totalItemsCount - visible)
                val top = (size.height - height) * progress.coerceIn(0f, 1f)
                val x = size.width * .72f
                drawLine(ink.copy(if (held < 0) .28f else .55f), Offset(x, top), Offset(x, top + height),
                    if (held < 0) 3.dp.toPx() else 5.dp.toPx(), StrokeCap.Round)
            })
        }
    }
}

@Composable
private fun DrawerIcon(
    entry: AppEntry, ui: Interactions, ink: Color, count: Int, progress: Int?, newInstall: Boolean,
    onOpen: (AppEntry, android.graphics.Rect) -> Unit
) {
    val icon = (ui.geometry.icon / ui.geometry.unit).dp
    val target = remember(entry) { DragSource(entry) }
    DisposableEffect(target) {
        ui.externalIcons.add(target)
        onDispose { ui.externalIcons.remove(target) }
    }
    fun launch() {
        val bounds = target.bounds
        onOpen(entry, android.graphics.Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt()))
    }
    val action = if (ui.activity.primary) Modifier.pressScale(::launch).semantics {
        onLongClick { ui.showDrawerMenu(target); true }
    } else Modifier.combinedClickable(onLongClick = { ui.drawerMenu = entry }, onClick = ::launch)
    val iconOnly = ui.launcherState.get(Preference.NO_WORD) == "all"
    val height = (ui.geometry.rowHeight / ui.geometry.unit).dp
    val label = if (iconOnly) 0.dp else 19.dp
    Column(Modifier.fillMaxWidth().height(height).graphicsLayer {
        val open = ui.menuAnchor?.id == -1L && ui.drawerMenuBounds == target.bounds
        alpha = if (open) 0f else 1f
    }.then(action).padding(top = ((height - icon - label) / 2).coerceAtLeast(0.dp)),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AppIcon(entry, icon, Modifier.onGloballyPositioned { target.bounds = it.boundsInRoot() },
            badge = count, progress = progress, highlight = true)
        if (!iconOnly) IconLabel(entry.title, ui.geometry.text, color = ink, newInstall = newInstall, shadow = false)
    }
}

@Composable
fun AssistantPage(ui: Interactions, catalog: Catalog, now: LocalDateTime, weather: Weather?) {
    val apps = remember(catalog) {
        listOf("com.miui.calculator", "com.android.calendar", "com.android.fileexplorer", "com.xiaomi.scanner",
            "com.android.soundrecorder", "com.miui.notes", "com.android.settings", "com.miui.securitycenter")
            .mapNotNull(catalog::first)
    }
    Column(Modifier.fillMaxSize().background(Color.Black.copy(.18f)).systemBarsPadding().verticalScroll(rememberScrollState())
        .padding(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ClassicClock(now, weather, Modifier.fillMaxWidth().height(154.dp).clickable { ui.activity.openPackage("com.android.deskclock") })
        Glass(Modifier.fillMaxWidth(), opacity = .65f) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.quick_access), fontSize = 16.sp, color = LocalHomeInk.current)
                apps.chunked(4).forEach { group ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                        group.forEach { app ->
                            Column(Modifier.width(66.dp).pressScale { ui.activity.launch(app.item(), null) },
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                AppIcon(app, 42.dp)
                                IconLabel(app.title, ui.geometry.text, Modifier.padding(top = 5.dp))
                            }
                        }
                    }
                }
            }
        }
        WeatherCard(weather, Modifier.size(156.dp).clickable { ui.activity.openPackage("com.miui.weather2") })
    }
}
