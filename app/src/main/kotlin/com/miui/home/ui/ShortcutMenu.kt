package com.miui.home.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.recents.supportsFreeform
import com.miui.home.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.glass.glassShadow
import top.yukonga.miuix.kmp.material.EdgeLightSource
import top.yukonga.miuix.kmp.material.EdgeStroke
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.edgeStroke
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Widget
import top.yukonga.miuix.kmp.icon.symbol.Replace
import top.yukonga.miuix.kmp.icon.symbol.IcSmallWindow
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Backup
import top.yukonga.miuix.kmp.icon.symbol.Remove2
import top.yukonga.miuix.kmp.icon.symbol.Remove1
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

@Composable
fun ShortcutMenu(ui: Interactions, item: Item, catalog: Catalog) {
    val metrics = ui.geometry
    val rect = remember(ui, item.id, metrics.size) { ui.currentBounds(item.id) } ?: return
    val entry = remember(catalog, item) { catalog.resolve(item) }
    val apps = ui.home.apps
    val state = ui.launcherState
    val isApp = item.type == ItemType.APP && entry != null
    val fromDrawer = item.id == -1L && ui.showingDrawer
    val tablet = androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp >= 600
    val floating by produceState(false, entry, tablet, item) {
        if (isApp && tablet && !state.laptop && item.secondPackage() == null) {
            value = withContext(Dispatchers.IO) { supportsFreeform(ui.activity, entry.packageName) }
        }
    }
    val widgets by produceState(false, entry, state.locked) {
        if (isApp && !fromDrawer && !state.locked) value = withContext(Dispatchers.IO) {
            ui.activity.widgets.offersWidgets(entry)
        }
    }
    val canEditIcon = !fromDrawer && !state.laptop && supportsIconEditor(ui, item, entry)
    val shortcutData by produceState<List<Pair<android.content.pm.ShortcutInfo, Bitmap?>>>(emptyList(), entry) {
        if (isApp) value = withContext(Dispatchers.IO) {
            apps.shortcuts(entry).map { it to apps.shortcutIcon(it) }
        }
    }
    val content = if (item.isStack) state.stackTop(item.id) ?: item else item
    val configurable by produceState(false, content, ui.activity.widgets.revision) {
        if (content.type == ItemType.WIDGET) value = withContext(Dispatchers.IO) {
            ui.activity.widgets.editable(content)
        }
    }
    val editable = configurable || content.type == ItemType.SERVICE_DELIVERY || content.type == ItemType.MAML && (content.isWeather() ||
        !ui.themeOptions[content.id].isNullOrEmpty() || content.parsedIntent()?.getBooleanExtra("mamlEditable", false) == true)
    val replace = remember(item) { ui.activity.assistantWidgets.canReplace(item) }
    val uninstaller = isApp && !state.locked && (fromDrawer || !state.drawer &&
        entry.info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0)
    val rowCount = when {
        item.isStack -> if (editable) 5 else 4
        item.isFolder -> 2
        item.isWidget -> 1 + listOf(editable, replace).count { it }
        else -> shortcutData.size + listOf(floating, widgets).count { it }
    }

    val visible = ui.menu != null
    val transition = remember { Animatable(0f) }
    val clarity = remember { Animatable(0f) }
    LaunchedEffect(visible) {
        val response = .33f * state.durationScale
        launch {
            clarity.animateTo(if (visible) 1f else 0f,
                tween((200 * state.durationScale).roundToInt(), easing = LinearEasing))
        }
        transition.animateTo(if (visible) 1f else 0f,
            spring(.82f, 39.47842f / (response * response), visibilityThreshold = .002f))
    }
    val held = visible && ui.holdingMenu
    val lifted = remember { Animatable(if (held) shortcutPressedScale else 1f) }
    LaunchedEffect(held) {
        val response = (if (held) .10f else .44f) * state.durationScale
        lifted.animateTo(if (held) 1.1f else 1f, spring(.90f, 39.47842f / (response * response)))
    }
    val anchor = Modifier.at(rect, metrics).graphicsLayer {
        scaleX = lifted.value
        scaleY = scaleX
    }
    val overlay = if (ui.menu == null) Modifier else Modifier.clickable(interactionSource = null, indication = null) {
        ui.menu = null
    }
    Box(Modifier.fillMaxSize().then(overlay)) {
        when {
            item.isFolder -> {
                val members = rememberVisibleChildren(state, catalog, item.id)
                FolderIcon(item, members, catalog, (rect.width / metrics.density).dp,
                    (rect.height / metrics.density).dp, metrics, anchor) { ui.menu = null }
            }
            item.isWidget || item.isLargeIcon && item.onDesktop -> FloatingWidget(ui, item, anchor)
            else -> AppIcon(entry, (rect.width / metrics.density).dp, anchor, item)
        }

        if (!visible && clarity.value <= 0f) return@Box
        val density = metrics.unit
        val fontScale = LocalDensity.current.fontScale.coerceIn(.9f, 1.25f)
        val text = rememberTextMeasurer()
        val menuDensity = Density(density, fontScale)
        val widest = remember(shortcutData, text, menuDensity) {
            shortcutData.maxOfOrNull { (shortcut) -> text.measure(shortcut.shortLabel.toString(),
                TextStyle(fontSize = 16.sp), maxLines = 1, density = menuDensity).size.width / density } ?: 0f
        }
        val width = minOf(maxOf(200f, widest + 80f), metrics.size.width * .75f / density).dp
        val side = minOf(24 * density, ((metrics.size.width - width.value * density) / 2f).coerceAtLeast(0f))
        val leftAligned = rect.center.x <= metrics.size.width * .5f
        val x = if (leftAligned) rect.left else rect.right - width.value * density
        val left = x.coerceIn(side, maxOf(side, metrics.size.width - width.value * density - side))
        val above = rect.top - metrics.status
        val below = metrics.size.height - metrics.navigation - rect.bottom
        val header = !item.isFolder && !item.isWidget
        val margin = when {
            item.isStack -> 32.74f
            !header -> 16f
            rowCount == 0 -> 60f
            else -> 66f
        }
        val estimate = margin + rowCount * 44
        val placeBelow = if (item.isStack) below > above else above < (estimate + 8) * density && below > above
        val available = ((if (placeBelow) below else above) / density - 8f).coerceAtLeast(50f).dp
        val surface = MiuixTheme.colorScheme.background
        val ink = if (surface.red > .5f) Color.Black else Color(0xE6FFFFFF)
        CompositionLocalProvider(LocalDensity provides menuDensity) {
            // Position from measured height so multi-line shortcut labels cannot move the anchor.
            ShortcutPlate(Modifier.offset { IntOffset(left.roundToInt(), 0) }.width(width).heightIn(max = available)
                .graphicsLayer {
                    val progress = transition.value.coerceAtLeast(0f)
                    translationY = if (placeBelow) rect.bottom + 8.dp.toPx() else rect.top - size.height - 8.dp.toPx()
                    transformOrigin = TransformOrigin(
                        if (leftAligned) 0f else 1f,
                        if (placeBelow) 0f else 1f,
                    )
                    // The plate expands from a short strip at the icon-facing corner.
                    scaleX = .15f + .85f * progress
                    scaleY = scaleX * (progress + (1f - progress) * .2f * size.width / size.height.coerceAtLeast(1f))
                    alpha = clarity.value
                    val blur = 40f * (1f - clarity.value).coerceIn(0f, 1f)
                    if (blur > 0f) {
                        // Leave the full three-sigma fringe outside the measured glass plate.
                        outsets = LayerOutsets((blur * 1.732051f + 2f / density).dp)
                        setHomeBlur(blur)
                    }
                }.pointerInput(visible) {
                    if (!visible) awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }, light = surface.red > .5f) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    when {
                        item.isStack -> StackMenu(ui, item, content, editable, ink)
                        item.isFolder -> {
                            Spacer(Modifier.height(8.dp))
                            MenuRow(R.string.open_app, MiuixIcons.Symbol.Folder.toImageVector(), ink) {
                                ui.menu = null
                                ui.open(item)
                            }
                            MenuRow(R.string.edit, MiuixIcons.Symbol.Edit.toImageVector(), ink) {
                                ui.menu = null
                                ui.customize = item
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        item.isWidget -> {
                            Spacer(Modifier.height(8.dp))
                            if (editable) MenuRow(R.string.edit, MiuixIcons.Symbol.Edit.toImageVector(), ink) {
                                ui.editWidget(item)
                            }
                            if (replace) MenuRow(R.string.replace_widget, MiuixIcons.Symbol.Replace.toImageVector(), ink) {
                                ui.menu = null
                                if (!ui.activity.assistantWidgets.replace(item)) ui.home.toast(R.string.not_available)
                            }
                            MenuRow(R.string.remove, MiuixIcons.Symbol.Remove2.toImageVector(), ink) {
                                ui.remove(setOf(item.id))
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        else -> {
                            val actions = buildList {
                                fun action(label: Int, icon: ImageVector, onClick: () -> Unit) {
                                    add(MenuAction(label, icon, onClick))
                                }
                                if (ui.desktop != null && !state.locked) {
                                    action(R.string.add_to_home, MiuixIcons.Symbol.Add.toImageVector()) { ui.addToDesktop(item) }
                                }
                                if (canEditIcon && entry != null) action(R.string.edit_icon, MiuixIcons.Symbol.Edit.toImageVector()) {
                                    ui.menu = null
                                    if (!ui.openIconEditor(item, entry)) ui.customize = item
                                }
                                if (entry != null) action(R.string.app_info, MiuixIcons.Symbol.Info.toImageVector()) {
                                    ui.menu = null
                                    runCatching { apps.details(entry, ui.bounds(item.id)) }.onFailure { ui.home.toast(R.string.not_available) }
                                }
                                if (uninstaller) action(R.string.uninstall, MiuixIcons.Symbol.Delete.toImageVector()) {
                                    ui.menu = null
                                    ui.activity.open(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", entry.packageName, null)))
                                } else if ((item.type != ItemType.APP || state.drawer) && !state.locked) {
                                    action(R.string.remove, MiuixIcons.Symbol.Delete.toImageVector()) { ui.remove(setOf(item.id)) }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            if (actions.size == 1) {
                                val action = actions.single()
                                MenuRow(action.label, action.icon, ink, action.onClick)
                            } else {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(44.dp)) {
                                    actions.forEach { action ->
                                        key(action.label) {
                                            Box(Modifier.weight(1f).fillMaxHeight().menuPress(ink, action.onClick),
                                                contentAlignment = Alignment.Center) {
                                                MenuIcon(action.label, action.icon, ink, stringResource(action.label))
                                            }
                                        }
                                    }
                                }
                            }
                            if (rowCount > 0) {
                                Box(Modifier.height(6.dp).padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                                    Spacer(Modifier.fillMaxWidth().height(.74.dp).background(ink.copy(.1f)))
                                }
                            }
                            if (widgets && entry != null) MenuRow(R.string.show_widgets, MiuixIcons.Symbol.Widget.toImageVector(), ink) {
                                ui.menu = null
                                val host = ui.desktop ?: ui
                                if (ui.desktop != null) host.homePressed()
                                if (!ui.activity.assistantWidgets.openPicker(entry.packageName, entry.title)) {
                                    host.folderId = null
                                    host.widgetFilter = entry
                                    host.panel = Panel.WIDGETS
                                }
                            }
                            if (floating) MenuRow(R.string.floating_window, MiuixIcons.Symbol.IcSmallWindow.toImageVector(), ink) {
                                ui.menu = null
                                ui.activity.launch(item, ui.bounds(item.id), floating = true)
                            }
                            shortcutData.forEach { (shortcut, image) ->
                                val source = remember(entry, shortcut, image) { entry?.let { DragSource(it, shortcut, image) } }
                                DisposableEffect(source) {
                                    if (source != null) ui.externalIcons.add(source)
                                    onDispose { if (source != null) ui.externalIcons.remove(source) }
                                }
                                MenuOption(ink, Modifier.onGloballyPositioned { source?.bounds = it.boundsInRoot() }, onClick = {
                                    ui.menu = null
                                    if (fromDrawer) ui.homePressed()
                                    runCatching { apps.launchShortcut(shortcut, ui.bounds(item.id)) }
                                        .onFailure { ui.home.toast(R.string.not_available) }
                                }) {
                                    if (image != null) Image(image.asImageBitmap(), null, Modifier.size(24.dp))
                                    Text(shortcut.shortLabel.toString(), color = ink, fontSize = 16.sp,
                                        lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                }
            }
        }
    }
}

private val menuStroke = EdgeStroke(
    width = 1.2.dp,
    bevel = 1.2.dp,
    color = Color.White.copy(alpha = .1f),
    primary = EdgeLightSource(.2f, .5f, 0f, intensity = .7f),
    secondary = EdgeLightSource(.8f, .9f, 0f, intensity = .7f),
)

@Composable
private fun ShortcutPlate(modifier: Modifier, light: Boolean, content: @Composable BoxScope.() -> Unit) {
    val radius = 24.dp
    val shape = RoundedRectangle(radius)
    val glassShape = remember { GlassShape(radius) }
    val base = LocalViewConfiguration.current
    // Keep 44 dp targets out of the divider and the plate's outer padding.
    val config = remember(base) {
        object : ViewConfiguration by base {
            override val minimumTouchTargetSize = DpSize.Zero
        }
    }
    Box(modifier.glassShadow(glassShape).clip(shape)) {
        ClassicBlurLayer(Modifier.matchParentSize().edgeStroke(glassShape, menuStroke).smoothMask(shape),
            radius, ClassicBlur.Popup, !light) {
            Glass(Modifier.matchParentSize(), radius, shape, opacity = .77f, light = light,
                blur = ClassicBlur.Popup.blur, stroke = menuStroke) {}
        }
        CompositionLocalProvider(LocalViewConfiguration provides config) { content() }
    }
}

internal fun Interactions.editWidget(item: Item) {
    menu = null
    if (item.type == ItemType.SERVICE_DELIVERY) {
        val uri = android.net.Uri.parse("aireco://com.miui.personalassistant/service/aireco/setting/ui/RecommendationActivity")
            .buildUpon().appendQueryParameter("from", activity.getString(R.string.edit)).build()
        val edit = android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
            .setPackage("com.miui.personalassistant").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!activity.open(edit)) home.toast(R.string.not_available)
    } else if (item.type == ItemType.MAML) {
        activity.assistantWidgets.editTheme(item) {
            if (item.isWeather() || !themeOptions[item.id].isNullOrEmpty()) customize = item
            else home.toast(R.string.not_available)
        }
    } else activity.widgets.reconfigure(item)
}

@Composable
private fun StackMenu(ui: Interactions, stack: Item, front: Item, editable: Boolean, ink: Color) {
    Column(Modifier.padding(vertical = 8.dp)) {
        if (editable) MenuRow(R.string.edit_widget, MiuixIcons.Symbol.Edit.toImageVector(), ink) {
            ui.editWidget(front)
        }
        MenuRow(R.string.extract_widget, MiuixIcons.Symbol.Remove1.toImageVector(), ink) {
            ui.extractWidget(stack, front)
        }
        Spacer(Modifier.padding(horizontal = 22.dp, vertical = 8.dp).fillMaxWidth().height(.74.dp).background(ink.copy(.1f)))
        MenuRow(R.string.expand_stack, MiuixIcons.Symbol.Backup.toImageVector(), ink) { ui.showStack(stack, false) }
        MenuRow(R.string.edit_stack, MiuixIcons.Symbol.Edit.toImageVector(), ink) { ui.showStack(stack, true) }
        MenuRow(R.string.remove_stack, MiuixIcons.Symbol.Remove2.toImageVector(), ink) { ui.remove(setOf(stack.id)) }
    }
}

private class MenuAction(val label: Int, val icon: ImageVector, val onClick: () -> Unit)

@Composable
private fun Modifier.menuPress(ink: Color, onClick: () -> Unit): Modifier {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val fill = if (pressed) ink.copy(alpha = 31f / 255f) else Color.Transparent
    return clip(RoundedRectangle(16.dp)).background(fill)
        .clickable(interactionSource = interactions, indication = null, onClick = onClick)
}

@Composable
private fun MenuOption(
    ink: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 44.dp)
        .then(modifier).menuPress(ink, onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        content = content)
}

@Composable
internal fun MenuRow(label: Int, icon: ImageVector, ink: Color, onClick: () -> Unit) {
    MenuOption(ink, onClick = onClick) {
        MenuIcon(label, icon, ink)
        Text(stringResource(label), color = ink, fontSize = 16.sp, lineHeight = 20.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MenuIcon(label: Int, fallback: ImageVector, ink: Color, description: String? = null) {
    val name = when (label) {
        R.string.app_info -> "app_details_icon"
        R.string.edit, R.string.edit_icon, R.string.edit_widget, R.string.edit_stack -> "edit_icon"
        R.string.open_app -> "open_folder_icon"
        R.string.remove, R.string.remove_stack -> "remove_icon"
        R.string.uninstall -> "uninstall_icon"
        R.string.show_widgets -> "add_widget"
        R.string.add_to_home -> "add_workspace_icon"
        R.string.extract_widget -> "shift_out_icon"
        R.string.expand_stack -> "expand_icon"
        R.string.replace_widget -> "replace_icon"
        R.string.floating_window -> "small_window_icon"
        else -> null
    }
    val image = launcherIllustration(name?.let { "shortcut_menu_$it.webp" })
    if (image != null) {
        Image(image.asImageBitmap(), description, Modifier.size(24.dp), colorFilter = ColorFilter.tint(ink))
    } else Icon(fallback, description, Modifier.size(24.dp), tint = ink)
}

@Composable
fun CustomizeItem(ui: Interactions, item: Item, catalog: Catalog) {
    if (item.isFolder) {
        FolderEditor(ui, item, catalog)
        return
    }
    val initialTitle = itemTitle(item, catalog.resolve(item))
    val nameEditor = rememberTextFieldState(initialTitle)
    val name = nameEditor.text.toString()
    val title = when {
        item.isWidget -> R.string.resize_widget
        else -> R.string.edit_icon
    }
    var columns by remember(item) { mutableIntStateOf(item.spanX) }
    var rows by remember(item) { mutableIntStateOf(item.spanY) }
    val colors = MiuixTheme.colorScheme
    val grid = ui.launcherState.workspace.grid
    Sheet(stringResource(title), ui::back) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!item.isWidget) {
                BasicTextField(nameEditor,
                    Modifier.fillMaxWidth().background(colors.surface, RoundedRectangle(18.dp)).padding(16.dp),
                    inputTransformation = InputTransformation.maxLengthTrim(80),
                    textStyle = TextStyle(fontSize = 18.sp, color = colors.onSurface), lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Done))
            }
            if (item.type == ItemType.APP && item.onDesktop) {
                val entry = catalog.resolve(item)
                if (entry != null) LargeIconSettings(ui, item, entry)
            }
            if (item.isStack) PreferencesGroup {
                ui.launcherState.workspace.children(item.id).forEach { member ->
                    PreferenceRow(itemTitle(member), stringResource(R.string.remove), false) {
                        ui.remove(setOf(member.id))
                    }
                }
                PreferenceRow(stringResource(R.string.unstack), arrow = false) {
                    ui.layout { it.unpack(item.id) }
                    ui.customize = null
                }
            }
            if (item.type == ItemType.WIDGET) {
                val widgets = ui.activity.widgets
                val provider = remember(item, widgets.revision) { widgets.info(item) }
                if (provider?.configure != null &&
                    provider.widgetFeatures and android.appwidget.AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE != 0
                ) PreferencesGroup {
                    PreferenceRow(stringResource(R.string.widget_configure)) {
                        ui.customize = null
                        widgets.reconfigure(item)
                    }
                }
            }
            if (item.isWidget) PreferencesGroup {
                Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    SizeButtons(columns, grid.columns) { columns = it }
                    Text(stringResource(R.string.size_separator), fontSize = 20.sp, color = colors.onSurface)
                    SizeButtons(rows, grid.rows) { rows = it }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(stringResource(R.string.cancel), ui::back, Modifier.weight(1f))
                TextButton(stringResource(R.string.done), {
                    ui.home.edit { state ->
                        if (state.locked) return@edit state
                        var updated = state.workspace
                        if (name != initialTitle) updated = updated.rename(item.id, name)
                        if (columns != item.spanX || rows != item.spanY) {
                            updated = updated.resize(item.id, columns, rows)
                        }
                        state.copy(workspace = updated)
                    }
                    ui.customize = null
                }, Modifier.weight(1f), enabled = name.isNotBlank() || item.isWidget)
            }
        }
    }
}

private fun AppEntry.iconRequest() = android.os.Bundle().apply {
    putString("packageName", packageName)
    putString("activityName", key.component.className)
}

@Composable
private fun supportsIconEditor(ui: Interactions, item: Item, entry: AppEntry?): Boolean {
    if (entry == null || item.type != ItemType.APP || ui.launcherState.locked || item.secondPackage() != null) return false
    if (item.isLargeIcon) return true
    val available by produceState(false, entry) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val provider = Uri.parse("content://com.android.thememanager.theme_provider")
                ui.activity.contentResolver.call(provider, "support_largeicon", null, entry.iconRequest())
                    ?.getBoolean("support_largeicon") == true
            }.getOrDefault(false)
        }
    }
    return available
}

private fun Interactions.openIconEditor(item: Item, entry: AppEntry): Boolean {
    val request = Intent("miui.intent.action.THEME_PICK_LARGEICON")
        .addCategory(Intent.CATEGORY_DEFAULT)
        .setPackage("com.android.thememanager")
        .putExtras(entry.iconRequest())
        .putExtra("isDualApp", entry.user != android.os.Process.myUserHandle())
        .putExtra("isDefault", item.attributes["iconType"] != "8")
        .putExtra("launcherModel", launcherState.mode)
    return activity.open(request)
}

@Composable
private fun LargeIconSettings(ui: Interactions, item: Item, entry: AppEntry) {
    if (supportsIconEditor(ui, item, entry)) PreferencesGroup {
        PreferenceRow(stringResource(R.string.large_icon), "${item.spanX} × ${item.spanY}") {
            if (ui.openIconEditor(item, entry)) ui.customize = null else ui.home.toast(R.string.not_available)
        }
    }
}

@Composable
private fun SizeButtons(value: Int, max: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.size_decrease), Modifier.clickable(enabled = value > 1) { onChange(value - 1) }.padding(14.dp), fontSize = 24.sp)
        Text(value.toString(), fontSize = 18.sp)
        Text(stringResource(R.string.size_increase), Modifier.clickable(enabled = value < max) { onChange(value + 1) }.padding(14.dp), fontSize = 24.sp)
    }
}
