package com.miui.home.settings

import android.app.WallpaperManager
import android.os.Process
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.home
import com.miui.home.model.Catalog
import com.miui.home.model.HOTSEAT
import com.miui.home.model.HomeState
import com.miui.home.model.Preference
import com.miui.home.ui.AppIcon
import com.miui.home.ui.Geometry
import com.miui.home.ui.LocalHomeInk
import com.miui.home.ui.LocalWorkspaceMaterial
import com.miui.home.ui.PreferencesGroup
import com.miui.home.ui.usesDarkText
import com.miui.home.ui.wallpaperImage
import com.miui.home.ui.workspaceGlassToken
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import kotlin.math.roundToInt

private fun progressOf(value: Float, min: Float, max: Float) = ((value - min) / (max - min)).coerceIn(0f, 1f)

private fun valueOf(progress: Float, min: Float, max: Float) = min + progress.coerceIn(0f, 1f) * (max - min)

@Composable
internal fun SettingsScreen.DockSettings(state: HomeState, catalog: Catalog) {
    val enabled = state.dockBar
    var height by remember(state.dockBarHeight) { mutableFloatStateOf(state.dockBarHeight) }
    var width by remember(state.dockBarWidth) { mutableFloatStateOf(state.dockBarWidth) }
    var offset by remember(state.dockBarOffset) { mutableFloatStateOf(state.dockBarOffset) }
    val context = LocalContext.current
    val density = LocalDensity.current
    val screen = LocalWindowInfo.current.containerSize
    val rawDensity = context.resources.displayMetrics.density
    val unit = density.density
    val status = WindowInsets.statusBarsIgnoringVisibility.getTop(density)
    val navigation = WindowInsets.navigationBars.getBottom(density)
    val lineHidden = home.navigationActions.options.collectAsStateWithLifecycle().value.hidden
    val metrics = remember(screen, rawDensity, unit, status, navigation, lineHidden, state.workspace.grid, state.preferences) {
        Geometry(screen, rawDensity, status, navigation, state, unit = unit, lineHidden = lineHidden)
    }
    val material by home.widgetMaterials.material.collectAsStateWithLifecycle()
    val contrast by home.wallpaperPalette.colors.collectAsStateWithLifecycle()
    val darkText = when (state.get(Preference.LAYOUT_DARK_MODE)) {
        "dark" -> false
        "light" -> true
        else -> contrast.darkText ?: remember(context) {
            context.getSystemService(WallpaperManager::class.java)?.usesDarkText() == true
        }
    }
    val wallpaper = wallpaperImage()
    val entries = remember(catalog, state.workspace.items, state.hidden) {
        val hotseat = catalog.visibleChildren(state, HOTSEAT).mapNotNull { item ->
            catalog.resolve(item)?.let { item to it }
        }
        if (hotseat.isNotEmpty()) hotseat.take(5)
        else catalog.entries.filter { it.user == Process.myUserHandle() && it.key.key !in state.hidden }
            .take(4).map { it.item() to it }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val previewBackdrop = rememberLayerBackdrop()
        BoxWithConstraints(
            Modifier.fillMaxWidth().height(196.dp).clip(RoundedRectangle(20.dp)),
        ) {
            val boxWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val boxHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            val scale = boxWidthPx / screen.width.coerceAtLeast(1)
            val cropTop = screen.height - boxHeightPx / scale
            Box(
                Modifier.fillMaxSize().layerBackdrop(previewBackdrop)
                    .background(Brush.verticalGradient(listOf(Color(0xFF436DFF), Color(0xFF5BBBFA))))
                    .drawBehind {
                        val image = wallpaper ?: return@drawBehind
                        val fullScale = maxOf(
                            screen.width.toFloat() / image.width,
                            screen.height.toFloat() / image.height,
                        )
                        val dstW = (image.width * fullScale * scale).roundToInt().coerceAtLeast(1)
                        val dstH = (image.height * fullScale * scale).roundToInt().coerceAtLeast(1)
                        val dstX = ((screen.width - image.width * fullScale) / 2f * scale).roundToInt()
                        val dstY = (((screen.height - image.height * fullScale) / 2f - cropTop) * scale).roundToInt()
                        drawImage(image, dstOffset = IntOffset(dstX, dstY), dstSize = IntSize(dstW, dstH))
                    },
            )
            if (enabled) {
                val plate = metrics.phoneDockPlate(height, width, offset)
                val plateLeft = (plate.left * scale).roundToInt()
                val plateTop = ((plate.top - cropTop) * scale).roundToInt()
                val plateW = (plate.width * scale / density.density).dp
                val plateH = (plate.height * scale / density.density).dp
                val radius = plateH * .31f
                Spacer(
                    Modifier.offset { IntOffset(plateLeft, plateTop) }
                        .size(plateW, plateH)
                        .glassPanel(
                            backdrop = previewBackdrop,
                            shape = GlassShape(radius),
                            style = workspaceGlassToken(darkText),
                            shadow = null,
                        ),
                )
            }
            val count = entries.size.coerceAtLeast(1)
            val iconPx = metrics.dockIcon(count) * scale
            val iconDp = (iconPx / density.density).dp
            val iconTop = ((metrics.dockY - cropTop) * scale - iconPx / 2f).roundToInt()
            CompositionLocalProvider(
                LocalHomeInk provides if (darkText) Color.Black else Color.White,
                LocalWorkspaceMaterial provides material,
            ) {
                entries.forEachIndexed { index, (item, entry) ->
                    val iconLeft = (metrics.dockX(index, count) * scale - iconPx / 2f).roundToInt()
                    AppIcon(entry, iconDp, Modifier.offset { IntOffset(iconLeft, iconTop) }, item = item)
                }
            }
        }

        PreferencesGroup {
            SwitchPreference(
                title = stringResource(R.string.dock_bar),
                summary = stringResource(R.string.dock_bar_summary),
                checked = enabled,
                onCheckedChange = { home.set(Preference.DOCK_BAR, it.toString()) },
            )
        }

        AnimatedVisibility(enabled) {
            PreferencesGroup {
                val heightDp = height.roundToInt()
                SliderPreference(
                    title = stringResource(R.string.dock_bar_height),
                    summary = stringResource(R.string.dock_bar_dp, heightDp),
                    value = progressOf(height, Preference.DOCK_HEIGHT_MIN, Preference.DOCK_HEIGHT_MAX),
                    onValueChange = {
                        height = valueOf(it, Preference.DOCK_HEIGHT_MIN, Preference.DOCK_HEIGHT_MAX).roundToInt().toFloat()
                    },
                    keyPoints = listOf(progressOf(Preference.DOCK_HEIGHT_DEFAULT, Preference.DOCK_HEIGHT_MIN, Preference.DOCK_HEIGHT_MAX)),
                    magnetThreshold = .05f,
                    showKeyPoints = true,
                    bottomAction = { Spacer(Modifier.height(8.dp)) },
                    onValueChangeFinished = { home.set(Preference.DOCK_BAR_HEIGHT, height.roundToInt().toString()) },
                )
                val widthPercent = (width * 100f).roundToInt()
                SliderPreference(
                    title = stringResource(R.string.dock_bar_width),
                    summary = stringResource(R.string.usage_percent, widthPercent),
                    value = progressOf(width, Preference.DOCK_WIDTH_MIN, Preference.DOCK_WIDTH_MAX),
                    onValueChange = {
                        width = (valueOf(it, Preference.DOCK_WIDTH_MIN, Preference.DOCK_WIDTH_MAX) * 100f).roundToInt() / 100f
                    },
                    keyPoints = listOf(progressOf(Preference.DOCK_WIDTH_DEFAULT, Preference.DOCK_WIDTH_MIN, Preference.DOCK_WIDTH_MAX)),
                    magnetThreshold = .05f,
                    showKeyPoints = true,
                    bottomAction = { Spacer(Modifier.height(8.dp)) },
                    onValueChangeFinished = { home.set(Preference.DOCK_BAR_WIDTH, ((width * 100f).roundToInt() / 100f).toString()) },
                )
                val offsetDp = offset.roundToInt()
                val offsetLabel = if (offsetDp > 0) stringResource(R.string.dock_bar_offset_positive, offsetDp)
                    else stringResource(R.string.dock_bar_dp, offsetDp)
                SliderPreference(
                    title = stringResource(R.string.dock_bar_position),
                    summary = offsetLabel,
                    value = progressOf(offset, Preference.DOCK_OFFSET_MIN, Preference.DOCK_OFFSET_MAX),
                    onValueChange = {
                        offset = valueOf(it, Preference.DOCK_OFFSET_MIN, Preference.DOCK_OFFSET_MAX).roundToInt().toFloat()
                    },
                    keyPoints = listOf(progressOf(Preference.DOCK_OFFSET_DEFAULT, Preference.DOCK_OFFSET_MIN, Preference.DOCK_OFFSET_MAX)),
                    magnetThreshold = .05f,
                    showKeyPoints = true,
                    bottomAction = { Spacer(Modifier.height(8.dp)) },
                    onValueChangeFinished = { home.set(Preference.DOCK_BAR_OFFSET, offset.roundToInt().toString()) },
                )
            }
        }
    }
}
