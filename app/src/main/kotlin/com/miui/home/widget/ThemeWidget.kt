package com.miui.home.widget

import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.kyant.shapes.RoundedRectangle
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import com.miui.home.model.Item
import com.miui.home.model.parsedIntent
import com.miui.home.ui.Glass
import com.miui.home.ui.workspaceRadius
import com.miui.home.ui.Interactions
import com.miui.home.ui.LocalHomeInk
import com.miui.home.ui.LocalWorkspaceMaterial
import com.miui.home.ui.itemTitle
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text

fun Item.themePackage() = parsedIntent()?.getStringExtra("appPackage")?.takeUnless { it == "null" }

private fun Interactions.openThemeAction(item: Item, action: ThemeAction) {
    val pkg = action.packageName
    val target = action.activity?.let { ComponentName.createRelative(pkg, it) }?.let { target ->
        val info = runCatching { activity.packageManager.getActivityInfo(target, 0) }.getOrNull()
        if (info?.exported == true && info.enabled) Intent.makeMainActivity(target) else null
    }
    openWidget(item, pkg, target, animate = !action.disableMotion)
}

internal fun Item.readVariables(options: List<ThemeOption>): Map<String, String> {
    val source = parsedIntent() ?: return emptyMap()
    return buildMap {
        for (option in options) {
            val value = source.getStringExtra(option.key) ?: option.selected ?: continue
            put(option.name, value)
        }
    }
}

@Composable
fun ThemeWidget(ui: Interactions, item: Item, time: LocalDateTime, weather: Weather?, modifier: Modifier = Modifier,
    preview: Map<String, String>? = null, loading: Boolean = false, pageVisible: Boolean = true) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val owner = LocalLifecycleOwner.current
    val screen = LocalWindowInfo.current.containerSize.width
    val light = LocalHomeInk.current == androidx.compose.ui.graphics.Color.Black
    val title = itemTitle(item)
    val visible = pageVisible && if (item.onDesktop) item.cell.screen == ui.activePage else {
        ui.launcherState.workspace.items.firstOrNull { it.id == item.cell.container }?.cell?.screen == ui.activePage
    }
    // The native host is preparing the same archive. Keep the preview visible
    // and only parse a second scene if that host declines the template.
    val scene by produceState<ThemeScene?>(null, item.id, item.intent, item.attributes["product_id"], locale, loading) {
        if (loading) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { ThemeScene.load(context, item) }
                .onFailure { android.util.Log.w("HomeThemes", "Load ${item.id}: ${it.javaClass.simpleName}") }
                .getOrNull()
        }
    }
    val fields = scene?.options.orEmpty()
    DisposableEffect(ui, item.id, fields, preview == null) {
        if (preview == null && fields.isNotEmpty()) ui.themeOptions[item.id] = fields
        onDispose {
            if (preview == null && ui.themeOptions[item.id] === fields) ui.themeOptions.remove(item.id)
        }
    }
    val variables = preview ?: remember(item.intent, fields) { item.readVariables(fields) }
    val isPhotoWidget = fields.any { it.editor?.editsPhotos == true }
    val photos by produceState(emptyList<WidgetPhoto>(), item.intent, item.profile, item.widgetId, isPhotoWidget) {
        value = if (isPhotoWidget) withContext(Dispatchers.IO) {
            if (item.canUseNativeGalleryWidget(context)) emptyList() else item.widgetPhotos(context)
        } else emptyList()
    }
    BoxWithConstraints(modifier) {
        val radius = workspaceRadius(item, maxWidth, maxHeight)
        val clipShape = RoundedRectangle(radius)
        if (isPhotoWidget && photos.isNotEmpty()) {
            val lifecycle by owner.lifecycle.currentStateAsState()
            val interval = variables["varConfigRefreshInterval"]?.toLongOrNull()?.coerceAtLeast(1000L) ?: 180000L
            val active = visible && lifecycle.isAtLeast(Lifecycle.State.STARTED) && ui.customize?.widgetId != item.widgetId
            WidgetPhotos(ui, item, photos, interval, active, Modifier.fillMaxSize().clip(clipShape),
                previewIndex = if (preview != null) item.photoIndex else null)
            return@BoxWithConstraints
        }
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val hour24 = android.text.format.DateFormat.is24HourFormat(context)
        val rendering = scene
        val material = LocalWorkspaceMaterial.current
        val radiusPx = radius.value * ui.geometry.density
        val frame by produceState<ThemeFrame?>(null, rendering, time, width, height, weather, light, visible, screen,
            hour24, dark, tablet, variables, material, radiusPx, preview != null) {
            if (rendering == null) return@produceState
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val started = SystemClock.elapsedRealtime()
                while (isActive) {
                    val next = withContext(Dispatchers.Default) {
                        runCatching {
                            rendering.render(width, height, screen, LocalDateTime.now(), hour24, light, weather,
                                SystemClock.elapsedRealtime() - started, dark, tablet, variables, material, radiusPx,
                                preview != null, item.mamlLocalId)
                        }.onFailure { android.util.Log.w("HomeThemes", "Render ${item.id}: ${it.javaClass.simpleName}") }
                            .getOrNull()
                    } ?: break
                    value = next
                    if (next.delayMillis == 0L || !visible) break
                    delay(next.delayMillis)
                }
            }
        }
        val fallback by produceState<Bitmap?>(null, item.icon, rendering) {
            val data = item.icon ?: return@produceState
            value = withContext(Dispatchers.IO) {
                BitmapFactory.decodeByteArray(data, 0, data.size)
            }
        }
        val current = rememberUpdatedState(frame)
        val content = if (rendering?.clipCorners == false) Modifier else {
            Modifier.clip(RoundedRectangle(radius))
        }
        val target = if (preview != null) content.fillMaxSize() else content.fillMaxSize().pointerInput(item.id, ui) {
            detectTapGestures { point ->
                val action = current.value?.actions?.lastOrNull { it.bounds.contains(point.x, point.y) }
                if (action == null || ui.editing) ui.open(item) else ui.openThemeAction(item, action)
            }
        }.semantics {
            contentDescription = title
            onClick {
                val action = current.value?.actions?.firstOrNull()
                if (action == null || ui.editing) ui.open(item) else ui.openThemeAction(item, action)
                true
            }
        }
        if (frame?.glass == true && material.enabled) WidgetBackground(Modifier.matchParentSize(), radius)
        val picture = frame?.picture
        val image = fallback
        when {
            picture != null -> Canvas(target) { drawIntoCanvas { it.nativeCanvas.drawPicture(picture) } }
            image != null -> Image(image.asImageBitmap(), title, target)
            else -> Glass(target) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(title, color = LocalHomeInk.current)
                }
            }
        }
    }
}
