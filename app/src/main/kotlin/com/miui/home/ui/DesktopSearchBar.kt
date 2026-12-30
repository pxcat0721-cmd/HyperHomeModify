package com.miui.home.ui

import android.content.Intent
import android.database.ContentObserver
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.SizeF
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.capsule.ContinuousCapsule
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.launcher.SEARCH_PACKAGE
import com.miui.home.launcher.SearchBarStyle
import com.miui.home.launcher.searchBarStyles
import com.miui.home.launcher.searchIcon
import com.miui.home.recents.freeformOptions
import com.miui.home.recents.supportsFreeform
import com.miui.home.settings.SearchSettingsActivity
import com.miui.home.widget.GOOGLE_SEARCH
import com.miui.home.widget.SELECTED_ENGINE
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun DesktopSearchBar(ui: Interactions, metrics: Geometry) {
    val unit = metrics.unit / metrics.density
    val position = Modifier.at(metrics.searchBounds, metrics)
        .graphicsLayer { ui.activity.userPresent?.project(this, UnlockProjection.SEARCH) }
    val search = stringResource(R.string.search)
    if (metrics.search == "4") {
        QuickSearchBar(ui, metrics, position)
        return
    }
    val styles = remember(ui.home) { ui.home.searchBarStyles() }
    val style by styles.collectAsStateWithLifecycle(SearchBarStyle())
    val glass = LocalWorkspaceMaterial.current.glass
    val setting = stringResource(R.string.settings)
    val action = position.semantics {
        contentDescription = search
        onLongClick(setting) { ui.searchMenu(); true }
    }.pressScale { ui.showSearch() }
    val content: @Composable BoxScope.() -> Unit = {
        val icon = Modifier.size((24f * unit).dp)
        val left = style.leftIcon.takeUnless { glass || it.isBlank() }
        val custom by produceState<Bitmap?>(null, left) {
            value = left?.let { withContext(Dispatchers.IO) { ui.home.searchIcon(it) } }
        }
        val start = Modifier.align(Alignment.CenterStart).size((49.34f * unit).dp, (38f * unit).dp)
        Box(start, contentAlignment = Alignment.Center) {
            val bitmap = custom
            if (bitmap != null) Image(bitmap.asImageBitmap(), null, icon)
            else {
                val asset = if (left == null) "icon_search_light_default.webp" else "icon_search_blue.webp"
                Illustration(asset, icon) {
                    Symbol(MiuixIcons.Symbol.Search, null, icon, tint = LocalHomeInk.current)
                }
            }
        }
        if (style.showAssistant) {
            val assistant = stringResource(R.string.search_xiaoai)
            val button = Modifier.align(Alignment.CenterEnd).size((49.34f * unit).dp, (38f * unit).dp)
                .semantics { contentDescription = assistant }
                .pressScale { ui.activity.askXiaoAi("large") }
            Box(button, contentAlignment = Alignment.Center) {
                val asset = if (!glass && style.colorAssistant) "icon_super_xiaoai_multi_color.webp"
                    else "icon_super_xiaoai_light_default.webp"
                Illustration(asset, icon) {
                    Symbol(MiuixIcons.Symbol.Ai, null, icon, tint = LocalHomeInk.current)
                }
            }
        }
    }
    val border = style.border
    val outline = when {
        border != null && style.borderWidth > 0 ->
            Modifier.border((style.borderWidth * unit).dp, Color(border), ContinuousCapsule)
        style.background == null -> Modifier.border((2f / metrics.density).dp, Color(0x1CFFFFFF), ContinuousCapsule)
        else -> Modifier
    }
    Box(action, contentAlignment = Alignment.Center) {
        // The 42 dp material surrounds the smaller semantic and touch bounds.
        val frame = Modifier.requiredSize(
            ((metrics.searchBounds.width / metrics.unit + 3f) * unit).dp, (42f * unit).dp,
        )
        if (glass) {
            WorkspaceGlass(frame.then(outline), (21f * unit).dp, ContinuousCapsule, searchBarGlass) {}
        } else {
            val tint = style.background?.let { Color(it) } ?: Color(0x14000000)
            Box(frame.background(tint, ContinuousCapsule).then(outline))
        }
        content()
    }
}

@Composable
private fun QuickSearchBar(ui: Interactions, metrics: Geometry, position: Modifier) {
    val widgets = ui.home.quickSearchWidgets
    val host = widgets.host
    val current by widgets.binding.collectAsStateWithLifecycle()
    var generation by remember { mutableIntStateOf(0) }
    LifecycleStartEffect(host) {
        val resolver = ui.home.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { generation++ }
        }
        resolver.registerContentObserver(Settings.Secure.getUriFor(SELECTED_ENGINE), false, observer)
        val listening = runCatching { host.attach() }.isSuccess
        generation++
        onStopOrDispose {
            resolver.unregisterContentObserver(observer)
            if (listening) host.detach()
        }
    }
    LaunchedEffect(widgets, generation, host.revision) {
        if (generation > 0) withContext(Dispatchers.IO) {
            runCatching { widgets.refresh() }
                .onFailure { android.util.Log.w("HomeSearch", "Search widget unavailable", it) }
        }
    }
    val binding = current
    if (binding == null) {
        val unit = metrics.unit / metrics.density
        WorkspaceGlass(position.pressScale { ui.activity.openPackage(GOOGLE_SEARCH) },
            (19f * unit).dp, ContinuousCapsule) {
            Symbol(MiuixIcons.Symbol.Search, stringResource(R.string.search),
                Modifier.align(Alignment.Center).size((24 * unit).dp), tint = LocalHomeInk.current)
        }
        return
    }
    val edit = stringResource(R.string.edit)
    val dimensions = SizeF(metrics.searchBounds.width / metrics.density, metrics.searchBounds.height / metrics.density)
    key(binding.id) {
        AndroidView(
            modifier = position.semantics {
                if (binding.info.provider.packageName == GOOGLE_SEARCH) {
                    onLongClick(edit) { ui.searchMenu(); true }
                }
            },
            factory = { context ->
                host.createView(context, binding.id, binding.info).apply { setPadding(0, 0, 0, 0) }
            },
            update = { view ->
                if (view.tag != dimensions) {
                    view.updateAppWidgetSize(Bundle(), listOf(dimensions))
                    view.tag = dimensions
                }
            },
        )
    }
}

private fun Interactions.customizeSearchWidget() {
    back()
    val intent = Intent().setClassName(
        GOOGLE_SEARCH, "com.google.android.apps.search.googleapp.searchwidget.settings.customization.WidgetCustomizationActivity",
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (supportsFreeform(activity, GOOGLE_SEARCH)) {
        val opened = runCatching { activity.startActivity(intent, freeformOptions(activity).toBundle()) }.isSuccess
        if (opened) return
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    if (!activity.open(intent)) home.toast(R.string.not_available)
}

@Composable
internal fun SearchBarMenu(ui: Interactions, metrics: Geometry) {
    val unit = metrics.unit / metrics.density
    val appear = remember { Animatable(0f) }
    LaunchedEffect(metrics.search) {
        if (!metrics.fullSearch) ui.back() else appear.animateTo(1f, tween(200))
    }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = appear.value }
        .background(Color(0x80000000)).clickable(interactionSource = null, indication = null) { ui.back() }) {
        if (metrics.search == "4") {
            Glass(Modifier.align(Alignment.TopCenter)
                .offset { IntOffset(0, (metrics.searchY - 91 * metrics.unit).roundToInt()) }
                .width((178f * unit).dp), (16f * unit).dp, opacity = .9f) {
                MenuRow(R.string.edit, MiuixIcons.Symbol.Edit.toImageVector(), MiuixTheme.colorScheme.onSurface) {
                    ui.customizeSearchWidget()
                }
            }
            return@Box
        }
        val dark = isHomeDarkTheme()
        val fill = if (dark) Color(0xFF242424) else Color.White
        val ink = if (dark) Color.White else Color(0xFF666666)
        Box(Modifier.align(Alignment.TopCenter)
            .offset { IntOffset(0, (metrics.searchY - 96 * metrics.unit).roundToInt()) }
            .graphicsLayer {
                transformOrigin = TransformOrigin(.5f, 1f)
                scaleX = .85f + .15f * appear.value
                scaleY = scaleX
            }) {
            Canvas(Modifier.align(Alignment.TopCenter).offset(y = (49f * unit).dp).size((28f * unit).dp, (10f * unit).dp)) {
                val point = Path().apply {
                    val u = size.width / 28f
                    moveTo(0f, .9f * u)
                    cubicTo(3f * u, .9f * u, 4f * u, 1.1f * u, 6f * u, 3f * u)
                    lineTo(13f * u, 9f * u)
                    quadraticTo(14f * u, 10f * u, 15f * u, 9f * u)
                    lineTo(22f * u, 3f * u)
                    cubicTo(24f * u, 1.1f * u, 25f * u, .9f * u, 28f * u, .9f * u)
                    close()
                }
                drawPath(point, fill)
            }
            Box(Modifier.size((86f * unit).dp, (50f * unit).dp)
                .background(fill, RoundedRectangle((12f * unit).dp))
                .clickable(interactionSource = null, indication = null) {
                    ui.back()
                    val intent = Intent("android.search.action.SEARCH_SETTINGS").setPackage(SEARCH_PACKAGE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    if (!ui.activity.open(intent)) ui.activity.open(Intent(ui.activity, SearchSettingsActivity::class.java))
                }, contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.settings), fontSize = (14f * unit).sp, color = ink)
            }
        }
    }
}
