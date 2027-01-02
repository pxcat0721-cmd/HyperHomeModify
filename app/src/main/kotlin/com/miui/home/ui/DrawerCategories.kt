package com.miui.home.ui

import android.util.Log
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.input.clearText
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.kyant.capsule.ContinuousCapsule
import com.miui.home.model.AppEntry
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.shapes.RoundedRectangle
import com.miui.home.HomeApplication
import com.miui.home.R
import com.miui.home.home
import com.miui.home.model.Catalog
import com.miui.home.model.DrawerCategory
import com.miui.home.model.DrawerCategories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Menu
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.SubtractSetCircleBottom
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

@Composable
fun drawerCategories(catalog: Catalog): List<DrawerCategory> {
    val store = LocalContext.current.home.categories
    val version by store.revision.collectAsStateWithLifecycle()
    val groups by produceState<List<DrawerCategory>>(emptyList(), catalog, version) {
        value = withContext(Dispatchers.IO) {
            runCatching { store.categories(catalog) }
                .onFailure { Log.w("HomeCategories", "Could not load app categories", it) }.getOrDefault(emptyList())
        }
    }
    return groups
}

private fun HomeApplication.changeCategories(edit: DrawerCategories.() -> Unit) {
    scope.launch {
        runCatching { categories.edit() }.onFailure {
            Log.w("HomeCategories", "Unable to update app categories", it)
            withContext(Dispatchers.Main) { toast(R.string.save_failed) }
        }
    }
}

@Composable
fun CategoryList(groups: List<DrawerCategory>, catalog: Catalog, open: (DrawerCategory) -> Unit) {
    val app = LocalContext.current.home
    val items = remember(catalog, groups) {
        val keys = catalog.entries.mapTo(mutableSetOf()) { it.categoryKey }
        groups.filter { group -> group.members.any { it in keys } }
    }
    val colors = MiuixTheme.colorScheme
    var dragged by remember(items) { mutableIntStateOf(-1) }
    var position by remember(items) { mutableIntStateOf(-1) }
    var offset by remember(items) { mutableFloatStateOf(0f) }
    val rowHeight = 53.dp
    val up = stringResource(R.string.move_up)
    val down = stringResource(R.string.move_down)
    fun move(from: Int, to: Int) {
        if (from == to || to !in items.indices || from !in items.indices) return
        val ids = items.map { it.id }.toMutableList()
        ids.add(to, ids.removeAt(from))
        app.changeCategories { reorder(ids) }
    }
    PreferencesGroup {
        items.forEachIndexed { index, group ->
            key(group.id) {
                val shift by animateFloatAsState(when {
                    dragged == -1 -> 0f
                    index in (dragged + 1)..position -> -1f
                    index in position until dragged -> 1f
                    else -> 0f
                }, label = "Category position")
                val active = index == dragged
                Row(Modifier.fillMaxWidth().height(rowHeight).zIndex(if (active) 1f else 0f)
                    .graphicsLayer {
                        translationY = if (active) offset else shift * size.height
                        if (active) shadowElevation = 4.dp.toPx()
                    }.background(colors.background).semantics {
                        customActions = buildList {
                            if (index > 0) add(CustomAccessibilityAction(up) { move(index, index - 1); true })
                            if (index < items.lastIndex) add(CustomAccessibilityAction(down) { move(index, index + 1); true })
                        }
                    }, verticalAlignment = Alignment.CenterVertically) {
                    Icon(MiuixIcons.Symbol.Menu.toImageVector(), stringResource(R.string.sort_category),
                        Modifier.size(56.dp, 50.dp).pointerInput(items, index) {
                            val height = rowHeight.toPx()
                            detectVerticalDragGestures(
                                onDragStart = { dragged = index; position = index; offset = 0f },
                                onDragCancel = { dragged = -1 },
                                onDragEnd = { move(index, position); dragged = -1 }
                            ) { change, distance ->
                                change.consume()
                                offset = (offset + distance).coerceIn(-index * height, (items.lastIndex - index) * height)
                                position = index + (offset / height).roundToInt()
                            }
                        }.padding(15.dp), tint = colors.onBackground.copy(.45f))
                    Text(group.title, modifier = Modifier.weight(1f), color = colors.onBackground, fontSize = 16.sp, maxLines = 1)
                    val description = stringResource(R.string.drawer_remove_category, group.title)
                    Box(Modifier.size(58.dp, 48.dp).semantics { contentDescription = description }
                        .clickable { open(group) }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size(23.dp).background(Color(0xFFFF253A), ContinuousCapsule),
                            contentAlignment = Alignment.Center) {
                            Icon(MiuixIcons.Symbol.SubtractSetCircleBottom.toImageVector(), null,
                                Modifier.requiredSize(30.dp), tint = Color.White)
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(56.dp).clickable { open(DrawerCategory(0, "", emptySet())) }
            .padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
            Text(stringResource(R.string.drawer_category_create), color = colors.primary, fontSize = 16.sp)
        }
    }
}

@Composable
fun ResetCategories(reset: () -> Unit) {
    Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.size(62.dp, 64.dp).pressScale(reset),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(MiuixIcons.Symbol.Reset.toImageVector(), null, Modifier.size(23.dp), tint = MiuixTheme.colorScheme.onSurface)
            Text(stringResource(R.string.reset_categories), fontSize = 11.sp)
        }
    }
}

@Composable
fun CategoryConfirmation(group: DrawerCategory?, onConfirm: () -> Unit, close: () -> Unit) {
    val app = LocalContext.current.home
    val reset = group?.id == -1
    GlassDialog(onDismissRequest = close, show = group != null, backdrop = LocalPanelBackdrop.current,
        title = stringResource(if (reset) R.string.reset_categories else R.string.drawer_category_delete_title)) {
        Text(stringResource(if (reset) R.string.drawer_reset_summary else R.string.drawer_category_delete_body),
            Modifier.padding(bottom = 20.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassDialogButton(close, Modifier.weight(1f)) { Text(stringResource(R.string.cancel)) }
            GlassDialogButton({
                if (group != null) app.changeCategories { if (reset) reset() else remove(group.id) }
                onConfirm()
                close()
            }, Modifier.weight(1f), role = GlassDialogButtonRole.Primary) {
                Text(stringResource(if (reset) R.string.confirm else R.string.drawer_group_delete))
            }
        }
    }
}

@Composable
fun CategoryEditor(
    original: DrawerCategory, groups: List<DrawerCategory>, catalog: Catalog,
    drawerInk: Color? = null, close: () -> Unit,
) {
    val app = LocalContext.current.home
    val colors = MiuixTheme.colorScheme
    val fromDrawer = drawerInk != null
    val ink = drawerInk ?: colors.onSurface
    val name = rememberTextFieldState(original.title)
    val filter = rememberTextFieldState()
    val focus = remember { FocusRequester() }
    val title = name.text.toString().trim()
    var selected by remember(original) { mutableStateOf(original.members) }
    var deleting by remember { mutableStateOf(false) }
    val duplicate = groups.any { it.id != original.id && it.title.equals(title, true) }
    val entries = remember(catalog, app.state.value?.hidden) {
        val hidden = app.state.value?.hidden.orEmpty()
        catalog.entries.filterNot { it.key.key in hidden }.sortedBy { it.initial == '#' }
    }
    val query = filter.text.toString().trim()
    val (chosen, available) = remember(entries, selected, query) {
        entries.filter { it.matches(query) }.partition { it.categoryKey in selected }
    }
    val label = stringResource(R.string.drawer_category_create)
    val groupName = stringResource(R.string.category_name)
    val error = stringResource(R.string.category_exists)
    val minimum = stringResource(R.string.drawer_group_min, 1)
    fun save() {
        when {
            selected.isEmpty() && original.id > 0 -> deleting = true
            title.isBlank() || duplicate || selected.isEmpty() -> {
                val hint = if (title.isBlank()) groupName else if (duplicate) error else minimum
                android.widget.Toast.makeText(app, hint, android.widget.Toast.LENGTH_SHORT).show()
            }
            else -> {
                val update = original.copy(title = title, members = selected)
                app.changeCategories { save(update) }
                close()
            }
        }
    }
    BackHandler(enabled = !deleting) { close() }
    val surface = if (fromDrawer) Modifier.windowInsetsPadding(
        WindowInsets.systemBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    ) else Modifier.background(colors.surface).systemBarsPadding()
    Column(Modifier.fillMaxSize().then(surface).clickable(interactionSource = null, indication = null) {}
        .windowInsetsPadding(if (fromDrawer) drawerImeInsets() else WindowInsets.ime)) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(56.dp), contentAlignment = Alignment.Center) {
            Icon(MiuixIcons.Symbol.Close1.toImageVector(), stringResource(R.string.cancel),
                Modifier.align(Alignment.CenterStart).size(48.dp).pressScale(close).padding(12.dp), tint = ink)
            Text(label, fontSize = if (fromDrawer) 20.sp else 18.sp, color = ink, fontWeight = FontWeight.Medium)
            Icon(MiuixIcons.Symbol.Ok.toImageVector(), stringResource(R.string.confirm),
                Modifier.align(Alignment.CenterEnd).size(48.dp).pressScale(::save).padding(12.dp), tint = ink)
        }
        BasicTextField(name, Modifier.fillMaxWidth().padding(horizontal = 12.dp).background(ink.copy(if (fromDrawer) .12f else .055f),
            RoundedRectangle(14.dp)).padding(horizontal = 16.dp, vertical = if (fromDrawer) 17.dp else 13.dp),
            lineLimits = TextFieldLineLimits.SingleLine, inputTransformation = InputTransformation.maxLengthTrim(32),
            textStyle = TextStyle(color = ink, fontSize = 16.sp),
            decorator = { field ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        if (name.text.isEmpty()) Text(groupName, color = ink.copy(.45f))
                        field()
                    }
                    if (name.text.isNotEmpty()) {
                        Icon(MiuixIcons.Symbol.Close1.toImageVector(), stringResource(R.string.clear),
                            Modifier.size(21.dp).clickable { name.clearText() }.padding(3.dp), tint = ink.copy(.46f))
                    }
                }
            })
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().weight(1f)) {
            val grid = rememberLazyGridState()
            val wallpaper = LocalGlassBackdrop.current
            val panel = if (fromDrawer) rememberLayerBackdrop {
                wallpaper?.let { drawLayer(it.graphicsLayer) }
            } else null
            val gridSurface = if (panel != null) Modifier.layerBackdrop(panel).drawerFade(grid)
                else Modifier.padding(horizontal = 12.dp).clip(RoundedRectangle(18.dp)).background(colors.background)
            val padding = if (fromDrawer) PaddingValues(
                start = 32.dp, end = 32.dp, top = 32.dp,
                bottom = 72.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            ) else PaddingValues(horizontal = 16.dp, vertical = 8.dp)
            LazyVerticalGrid(GridCells.Adaptive(76.dp), state = grid, modifier = Modifier.fillMaxSize().then(gridSurface),
                contentPadding = padding) {
                items(chosen, key = { it.key.key }) { entry ->
                    CategoryApp(entry, ink, true, fromDrawer) { selected = selected - entry.categoryKey }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(stringResource(R.string.drawer_group_unselected), Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                        fontSize = 13.sp, color = ink.copy(.58f))
                }
                items(available, key = { it.key.key }) { entry ->
                    CategoryApp(entry, ink, false, fromDrawer) { selected = selected + entry.categoryKey }
                }
            }
            if (panel != null) CompositionLocalProvider(LocalGlassBackdrop provides panel) {
                DrawerBottomGradient(drawerSearchHeight, if (ink == Color.White) Color.Black else Color.White)
                DrawerSearch(filter, focus, ink, Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .navigationBarsPadding().padding(horizontal = 28.dp, vertical = 8.dp), focused = {}, submit = {})
            }
        }
    }
    if (deleting) CategoryConfirmation(original, onConfirm = close) { deleting = false }
}

@Composable
private fun CategoryApp(entry: AppEntry, ink: Color, checked: Boolean, fromDrawer: Boolean, action: () -> Unit) {
    val selected = if (checked) Color(0xFF3482FF) else ink.copy(.16f)
    val size = if (fromDrawer) 60.dp else 57.dp
    Column(Modifier.height(105.dp).fillMaxWidth().toggleable(checked) { action() }.padding(top = if (fromDrawer) 13.dp else 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size)) {
            AppIcon(entry, size, highlight = fromDrawer)
            Box(Modifier.align(Alignment.TopEnd).offset(7.dp, (-5).dp).size(21.dp).background(selected, ContinuousCapsule),
                contentAlignment = Alignment.Center) {
                if (checked) Icon(MiuixIcons.Symbol.Ok.toImageVector(), null, Modifier.size(16.dp), tint = Color.White)
            }
        }
        Text(entry.title, Modifier.padding(top = 3.dp), fontSize = 12.sp, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
