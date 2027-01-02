package com.miui.home.ui

import android.content.Intent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.miui.home.R
import com.miui.home.model.DrawerCategory
import com.miui.home.settings.AllAppsSettingsActivity
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.material.GlassStyle
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.symbol.toImageVector
import kotlin.math.hypot
import kotlin.math.max

private val filterTints = listOf(
    Color.Transparent, Color(0xFFF94D4D), Color(0xFFFFCB18), Color(0xFF3BC47F),
    Color(0xFF5594F0), Color(0xFF9B62E9), Color(0xFF505050),
)

internal val drawerFilterHeight = 56.dp
internal val drawerSearchHeight = 44.dp

// _KeyboardInsetDriverState leaves 16 dp above the keyboard instead of the
// usual 8 dp above navigation. Only add the difference to a visible IME.
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun drawerImeInsets(): WindowInsets =
    if (WindowInsets.isImeVisible) WindowInsets.ime.add(WindowInsets(bottom = 8.dp)) else WindowInsets.ime

@Composable
internal fun BoxScope.DrawerBottomGradient(barHeight: Dp, background: Color) {
    val end = background.copy(alpha = .30f)
    val inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Spacer(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(barHeight + 8.dp + inset)
        .background(Brush.verticalGradient(0f to end.copy(alpha = 0f), .8f to end, 1f to end)))
}

// Mask the scrolling content only. Fixed controls and the wallpaper stay outside the layer.
internal fun Modifier.drawerFade(
    scroll: ScrollableState,
    horizontal: Boolean = false,
    fadeEnd: Boolean = false,
): Modifier = graphicsLayer {
    compositingStrategy = if (scroll.canScrollBackward || (fadeEnd && scroll.canScrollForward)) {
        CompositingStrategy.Offscreen
    } else CompositingStrategy.Auto
}.drawWithCache {
    val extent = if (horizontal) size.width else size.height
    val length = minOf(36.dp.toPx(), extent / 2f).coerceAtLeast(1f)
    val rtl = horizontal && layoutDirection == LayoutDirection.Rtl
    val strip = if (horizontal) Size(length, size.height) else Size(size.width, length)
    val end = Offset(size.width - strip.width, size.height - strip.height)
    val colors = listOf(Color.Black, Color.Transparent)
    fun mask(from: Float, to: Float) = if (horizontal) Brush.horizontalGradient(colors, from, to)
        else Brush.verticalGradient(colors, from, to)
    val first = mask(0f, length)
    val last = if (fadeEnd || rtl) mask(extent, extent - length) else null
    onDrawWithContent {
        drawContent()
        val startFade = scroll.canScrollBackward
        val endFade = fadeEnd && scroll.canScrollForward
        val fadeFirst = if (rtl) endFade else startFade
        val fadeLast = if (rtl) startFade else endFade
        if (fadeFirst) drawRect(first, size = strip, blendMode = BlendMode.DstOut)
        if (fadeLast && last != null) drawRect(last, topLeft = end, size = strip, blendMode = BlendMode.DstOut)
    }
}

@Composable
internal fun DrawerGlass(
    modifier: Modifier, height: Dp, token: GlassStyle = editButtonGlass,
    dark: Boolean = LocalHomeInk.current == Color.White,
    content: @Composable BoxScope.() -> Unit,
) {
    WorkspaceGlass(modifier.height(height).clip(ContinuousCapsule), height / 2, ContinuousCapsule, token,
        dark = dark, content = content)
}

@Composable
internal fun DrawerTabs(
    categories: List<DrawerCategory>, pager: PagerState, ink: Color, openSettings: Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tabs = rememberLazyListState()
    val active = pager.currentPage
    LaunchedEffect(active, categories) {
        if (active == 0) tabs.animateScrollToItem(0)
        else {
            val info = tabs.layoutInfo
            val tab = info.visibleItemsInfo.firstOrNull { it.index == active }
            val width = tab?.size ?: 0
            tabs.animateScrollToItem(active, -(info.viewportSize.width - width).coerceAtLeast(0) / 2)
        }
    }
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f).drawerFade(tabs, horizontal = true, fadeEnd = true),
            state = tabs, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(categories.size + 1) { index ->
                val checked = index == active
                val label = if (index == 0) stringResource(R.string.all) else categories[index - 1].title
                val selection by animateFloatAsState(if (checked) 1f else 0f, spring(.92f, 480f), label = "Active tab")
                DrawerGlass(Modifier.selectable(checked, role = Role.Tab, onClick = {
                    scope.launch { pager.animateScrollToPage(index, animationSpec = spring(.9f, 375f)) }
                }), 40.dp, dark = ink == Color.White) {
                    Spacer(Modifier.matchParentSize().graphicsLayer { alpha = selection * .95f }
                        .background(Color(0xFF0087FF), ContinuousCapsule))
                    Text(label, Modifier.align(Alignment.Center).padding(horizontal = 14.dp),
                        fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                        color = if (checked) Color.White else ink.copy(.83f))
                }
            }
        }
        if (openSettings) {
            Spacer(Modifier.width(12.dp))
            DrawerGlass(Modifier.size(40.dp).pressScale {
                context.startActivity(Intent(context, AllAppsSettingsActivity::class.java)
                    .putExtra("is_drawer_setting", true))
            }, 40.dp, dark = ink == Color.White) {
                Icon(MiuixIcons.Symbol.Settings.toImageVector(), stringResource(R.string.drawer_settings_action),
                    Modifier.align(Alignment.Center).size(25.dp), tint = ink.copy(.86f))
            }
        }
    }
}

@Composable
internal fun DrawerSearch(
    field: TextFieldState, focus: FocusRequester, ink: Color, modifier: Modifier,
    focused: () -> Unit, laptop: Boolean = false, submit: () -> Unit,
) {
    val hint = stringResource(R.string.drawer_local_search)
    val input: @Composable () -> Unit = {
        Row(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null) { focus.requestFocus() }
            .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (laptop) 8.dp else 10.dp)) {
            if (laptop) {
                val icon = launcherIllustration("icon_search_blue.webp")
                val tint = ink.copy(alpha = .5f)
                if (icon == null) Icon(MiuixIcons.Symbol.Search.toImageVector(), null, Modifier.size(24.dp), tint = tint)
                else Icon(icon.asImageBitmap(), null, Modifier.size(24.dp), tint = tint)
            } else Icon(MiuixIcons.Symbol.Search.toImageVector(), null, Modifier.size(24.dp), tint = ink)
            BasicTextField(field, Modifier.weight(1f).focusRequester(focus).onFocusChanged { if (it.isFocused) focused() },
                lineLimits = TextFieldLineLimits.SingleLine, textStyle = TextStyle(fontSize = 16.sp, color = ink),
                cursorBrush = SolidColor(ink), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { submit() }, decorator = { content ->
                    Box {
                        if (field.text.isEmpty()) Text(hint, fontSize = 16.sp, color = ink.copy(if (laptop) .30f else .88f))
                        content()
                    }
                })
            if (field.text.isNotEmpty()) Icon(MiuixIcons.Symbol.Close1.toImageVector(),
                stringResource(R.string.drawer_search_clear), Modifier.size(21.dp).clickable { field.clearText() }, tint = ink)
        }
    }
    if (laptop) {
        Box(modifier.height(44.dp).background(ink.copy(.12f), ContinuousCapsule)) { input() }
    } else DrawerGlass(modifier, drawerSearchHeight, searchBarGlass, dark = ink == Color.White) {
        input()
    }
}

@Composable
internal fun DrawerFilters(
    selected: Int, ink: Color, onSelect: (Int, Offset) -> Unit, search: () -> Unit,
) {
    val names = listOf(R.string.all, R.string.drawer_red, R.string.drawer_yellow, R.string.drawer_green,
        R.string.drawer_blue, R.string.drawer_purple, R.string.drawer_black)
    val scroll = rememberLazyListState()
    LaunchedEffect(selected) {
        if (selected > 0) {
            val half = scroll.layoutInfo.viewportSize.width / 2
            val step = scroll.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0
            scroll.animateScrollToItem(selected, step / 2 - half)
        }
    }
    Row(Modifier.fillMaxWidth().height(drawerFilterHeight), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DrawerGlass(Modifier.weight(1f), drawerFilterHeight, searchBarGlass, dark = ink == Color.White) {
            LazyRow(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                items(filterTints.size) { index ->
                    val chosen = selected == index
                    val label = stringResource(names[index])
                    var center by remember { mutableStateOf(Offset.Zero) }
                    Box(Modifier.width(48.dp).fillMaxHeight().onGloballyPositioned { center = it.boundsInRoot().center }
                        .semantics { contentDescription = label }
                        .selectable(chosen, role = Role.RadioButton, onClick = { onSelect(if (chosen) 0 else index, center) }),
                        contentAlignment = Alignment.Center) {
                        val amount by animateFloatAsState(if (chosen) 1f else 0f, spring(.85f, 500f), label = "Filter")
                        Canvas(Modifier.size(40.dp)) {
                            drawCircle(Color.White.copy(.93f * amount), radius = size.width / 2f * amount)
                            if (index == 0) {
                                for (i in 0 until 6) {
                                    drawCircle(filterTints[i + 1], 2.dp.toPx(), Offset(
                                        size.width / 2 + (i % 3 - 1) * 6.dp.toPx(),
                                        size.height / 2 + (i / 3 - .5f) * 6.dp.toPx()))
                                }
                            } else drawCircle(filterTints[index], 4.dp.toPx())
                        }
                    }
                }
            }
        }
        DrawerGlass(Modifier.size(drawerFilterHeight).pressScale(search), drawerFilterHeight, searchBarGlass,
            dark = ink == Color.White) {
            Icon(MiuixIcons.Symbol.Search.toImageVector(), stringResource(R.string.search),
                Modifier.align(Alignment.Center).size(28.dp), tint = ink)
        }
    }
}

internal fun Modifier.revealFrom(point: Offset, fraction: () -> Float): Modifier = drawWithContent {
    val amount = fraction()
    if (amount >= 1f) {
        drawContent()
    } else if (amount > 0f) {
        val radius = hypot(max(point.x, size.width - point.x), max(point.y, size.height - point.y)) * amount
        val shape = Path().apply { addOval(Rect(point, radius)) }
        clipPath(shape) { this@drawWithContent.drawContent() }
    }
}
