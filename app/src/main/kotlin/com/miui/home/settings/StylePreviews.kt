package com.miui.home.settings

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.miui.home.ui.drawContinuousRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.model.Preference
import com.miui.home.recents.RecentLayout
import com.miui.home.ui.Illustration
import com.miui.home.ui.MotionIllustration
import com.miui.home.ui.settingLabel
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Each miniature uses a 100-unit viewport so the layouts resize together. */
@Composable
internal fun StylePreviews(
    key: String,
    choices: List<String>,
    selected: String,
    backOnRight: Boolean = true,
    lineHidden: Boolean = false,
    tablet: Boolean = false,
    legacyWaterfall: Boolean = false,
    onSelect: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isNavigation = key == NAVIGATION
    val window = LocalWindowInfo.current.containerSize
    val portrait = window.height >= window.width
    val tabletRecent = tablet && key == Preference.RECENTS
    val aspect = when {
        tablet && isNavigation -> 1f / if (portrait) .6044f else .6456f
        tablet && key == Preference.MODE -> 1f / if (portrait) .6043f else .6426f
        tabletRecent -> 1f / 1.703f
        isNavigation -> 100f / 176f
        key == Preference.SEARCH -> 108f / 201f
        key == Preference.RECENTS -> 100f / 178f
        else -> 100f / 187f
    }
    val frame = RoundedRectangle(22.dp)
    val tile = RoundedRectangle(16.dp)
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val top = when {
            tablet && key == Preference.MODE -> 0.dp
            tablet && isNavigation -> 7.dp
            key == Preference.MODE || tabletRecent -> 3.dp
            key == Preference.SEARCH -> 18.dp
            else -> 12.dp
        }
        val bottom = when {
            tablet && isNavigation -> 16.dp
            tabletRecent -> 26.dp
            key == Preference.RECENTS -> 22.dp
            else -> 12.dp
        }
        val rowWidth = when {
            tabletRecent -> maxWidth - 28.dp
            tablet && maxWidth >= 600.dp -> maxWidth - 24.dp - 305.dp
            else -> minOf(maxWidth, 440.dp) - 24.dp
        }
        Row(Modifier.width(rowWidth.coerceAtLeast(0.dp)).padding(top = top, bottom = bottom)
            .selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            choices.forEach { option ->
                val active = selected == option
                val label = when (option) {
                    GESTURES -> stringResource(R.string.gesture_navigation)
                    BUTTONS -> stringResource(R.string.buttons_navigation)
                    else -> settingLabel(key, option)
                }
                Column(
                    Modifier.weight(1f).selectable(selected = active, role = Role.RadioButton, onClick = {
                        if (!active) onSelect(option)
                    }, interactionSource = null, indication = null),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.fillMaxWidth()
                        .then(if (tabletRecent) Modifier.aspectRatio(aspect) else Modifier)
                        .border(2.5.dp, if (active) colors.primary else Color.Transparent, frame)
                        .padding(6.dp)) {
                        val surface = (if (tabletRecent) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(aspect))
                            .clip(tile)
                        val animation = when {
                            tablet && option == GESTURES -> buildString {
                                append("gesture_tutorial_home_no_frame")
                                if (lineHidden) append("_gesture_line_hidden")
                                if (portrait) append("_portrait")
                                append("_pad")
                            }
                            tablet && option == "drawer" -> if (portrait) "pad_drawer_mode_animation_port" else "pad_drawer_mode_animation"
                            option == GESTURES && lineHidden -> "full_screen_without_gesture_line_anim"
                            option == GESTURES -> "full_screen_with_gesture_line_anim"
                            option == "drawer" -> "drawer_mode_support_jeejen_animation"
                            option == "elderlyMan" -> "jeejen_mode_animation"
                            else -> null
                        }
                        if (legacyWaterfall && key == Preference.RECENTS && option == "vertical") {
                            Miniature(key, option, backOnRight, surface, legacyWaterfall = true)
                        } else if (animation != null) {
                            MotionIllustration(animation, surface) {
                                if (option == "elderlyMan") {
                                    Illustration("jeejen_mode_icon.svg", surface, if (tablet) 900 else 432) {
                                        Miniature(key, option, backOnRight, surface)
                                    }
                                } else {
                                    Miniature(key, option, backOnRight, surface)
                                }
                            }
                        } else {
                            val file = when {
                                tabletRecent -> "task_stack_view_layout_style_$option.webp"
                                tablet && option == BUTTONS -> if (portrait) "gesture_tutorial_virtual_key_portrait_pad_new.svg"
                                    else "gesture_tutorial_virtual_key_pad.svg"
                                tablet && option == "desktop" -> if (portrait) "pad_desktop_mode_classic_icon_port.svg"
                                    else "pad_desktop_mode_classic_icon_land.svg"
                                key == Preference.RECENTS -> "task_stack_view_layout_style_${option}_small.webp"
                                option == BUTTONS && backOnRight -> "navigation_picker_virtual_keys.webp"
                                option == "desktop" -> "desktop_mode_classic_support_jeejen_icon.svg"
                                option == "1" -> "img_searcher_preview_classic.svg"
                                option == "2" -> "img_searcher_preview_simple.svg"
                                option == "3" -> "img_searcher_preview_x_ai.svg"
                                else -> null
                            }
                            Illustration(file, surface, if (tablet) 900 else 432) {
                                Miniature(key, option, backOnRight, surface)
                            }
                        }
                    }
                    Text(label, modifier = Modifier.padding(top = 8.dp),
                        color = if (active) colors.primary else colors.onSurface, fontSize = 16.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Miniature(
    key: String, option: String, backOnRight: Boolean, modifier: Modifier, legacyWaterfall: Boolean = false,
) {
    val previewTime = stringResource(R.string.style_preview_time)
    val gradient = remember { Brush.verticalGradient(listOf(Color(0xFF4170FF), Color(0xFF5ABAFF))) }
    val paint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            color = android.graphics.Color.WHITE
        }
    }
    val gesture = if (option == GESTURES) {
        val loop = rememberInfiniteTransition(label = "Gesture preview")
        loop.animateFloat(0f, 1f, infiniteRepeatable(tween(2750, easing = LinearEasing)), label = "Swipe")
    } else null
    Canvas(modifier.background(gradient)) {
        val factor = size.width / 100f
        withTransform({ scale(factor, factor, Offset.Zero) }) {
            when (key) {
                Preference.RECENTS -> recentStyle(option, legacyWaterfall)
                else -> miniatureHome(key, option, paint, gesture?.value ?: 0f, backOnRight, previewTime)
            }
        }
    }
}

@Composable
internal fun NavigationPositions(labels: List<Int>, selected: Int, backOnRight: Boolean, onSelect: (Int) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val frame = RoundedRectangle(22.dp)
    val tile = RoundedRectangle(17.dp)
    val blue = remember { Brush.horizontalGradient(listOf(Color(0xFFA4B9F0), Color(0xFFB2C3F5))) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        labels.forEachIndexed { index, title ->
            val active = selected == index
            Column(Modifier.fillMaxWidth().selectable(active, role = Role.RadioButton,
                interactionSource = null, indication = null, onClick = { onSelect(index) })) {
                val preview = Modifier.fillMaxWidth().height(95.dp)
                    .border(2.5.dp, if (active) colors.primary else Color.Transparent, frame)
                    .padding(6.dp).clip(tile)
                val alignment = when (index) {
                    1 -> "left"
                    2 -> "right"
                    else -> "center"
                }
                val file = if (backOnRight) "navigation_position_$alignment.webp" else null
                Illustration(file, preview) {
                    Canvas(preview.background(blue)) {
                        drawRect(Brush.radialGradient(listOf(Color(0x70EFA9C0), Color.Transparent),
                            center = Offset(size.width * .58f, -size.height * .05f), radius = size.height * 1.15f))
                        val x = when (index) {
                            1 -> .29f
                            2 -> .71f
                            else -> .50f
                        }
                        val step = if (index == 0) .202f else .178f
                        virtualKeys(Offset(size.width * x, size.height * .65f), size.width * step, 10.dp.toPx(), backOnRight)
                    }
                }
                Text(stringResource(title), Modifier.padding(start = 12.dp, top = 8.dp),
                    color = if (active) colors.primary else colors.onSurface, fontSize = 16.sp, lineHeight = 22.sp)
            }
        }
    }
}

private fun DrawScope.virtualKeys(center: Offset, gap: Float, side: Float, backOnRight: Boolean) {
    val dx = if (backOnRight) gap else -gap
    val menu = center - Offset(dx, 0f)
    val back = center + Offset(dx, 0f)
    val half = side * .5f
    val line = side * .18f
    for (row in -1..1) {
        val y = row * side * .42f
        drawLine(Color.White, menu + Offset(-half, y), menu + Offset(half, y), line, StrokeCap.Round)
    }
    drawContinuousRect(Color.White, center - Offset(half, half), Size(side, side), side * .22f, Stroke(line))
    val tip = back - Offset(side * .25f, 0f)
    drawLine(Color.White, back + Offset(side * .25f, -half), tip, line, StrokeCap.Round)
    drawLine(Color.White, tip, back + Offset(side * .25f, half), line, StrokeCap.Round)
}

internal const val NAVIGATION = "navigation"
internal const val GESTURES = "gestures"
internal const val BUTTONS = "buttons"

private fun DrawScope.tile(x: Float, y: Float, w: Float, h: Float, radius: Float, opacity: Float) {
    drawContinuousRect(Color.White.copy(alpha = opacity), Offset(x, y), Size(w, h), radius)
}

private fun DrawScope.recentStyle(style: String, legacyWaterfall: Boolean) {
    fun task(x: Float, y: Float, w: Float, h: Float, alpha: Float) {
        tile(x, y - 9f, 7.5f, 7.5f, 2f, alpha)
        tile(x, y, w, h, 5.4f, alpha)
    }
    when (style) {
        "vertical" -> {
            val height = 68.5f
            val firstColumn = if (layoutDirection == LayoutDirection.Rtl) 1 else 0
            for (column in 0..1) {
                val x = 7.5f + column * 44f
                val firstHeight = if (legacyWaterfall && column == firstColumn) {
                    height * RecentLayout.WATERFALL_HEIGHT_RATIO
                } else height
                task(x, 43.5f, 40.5f, firstHeight, .30f)
                task(x, 43.5f + firstHeight + 15.7f, 40.5f, height, .30f)
            }
        }
        "horizontal" -> for (i in -1..1) task(22f + i * 63f, 43f, 56f, 94f, .30f)
        else -> {
            task(5f, 49f, 54f, 86f, .10f)
            task(14f, 47f, 55f, 90f, .16f)
            task(33f, 45f, 56f, 94f, .30f)
        }
    }
}

private fun DrawScope.miniatureHome(
    key: String, option: String, paint: Paint, progress: Float, backOnRight: Boolean, previewTime: String,
) {
    val search = key == Preference.SEARCH
    val navigation = key == NAVIGATION
    val simple = option == "elderlyMan"
    val opacity = if (search) .075f else .23f
    val compact = search || navigation
    val top = if (compact) 59f else 70f
    val start = if (navigation) 13f else 12.5f
    val columns = if (simple) 3 else 4
    val side = if (simple) 16.8f else 13.2f
    val step = (100f - 2f * start - side) / (columns - 1)
    paint.textSize = if (navigation) 21f else 20f
    paint.alpha = if (search) 65 else 255
    drawContext.canvas.nativeCanvas.drawText(previewTime, 50f, if (compact) 42f else 35f, paint)
    if (!simple) {
        tile(start, top, 33.5f, 33.5f, 6f, opacity)
        tile(100f - 33.5f - start, top, 33.5f, 33.5f, 6f, opacity)
    }
    for (row in 0..1) for (col in 0 until columns) {
        val y = if (simple) 91f + row * 26f else top + 40f + row * 20f
        tile(start + col * step, y, side, side, side * .22f, opacity)
    }
    val dockY = when {
        simple -> 147f
        navigation -> 149f
        search && (option == "1" || option == "4") -> 137f
        else -> 162f
    }
    for (col in 0 until columns) tile(start + col * step, dockY, side, side, side * .22f, opacity)
    when {
        search && option in listOf("2", "3") -> {
            tile(34f, 140f, 32f, 15f, 7.5f, .28f)
            tile(48f, 145f, 14f, 5f, 2.5f, .62f)
            drawCircle(Color.White, 2.5f, Offset(42f, 146.5f), style = Stroke(1.2f))
            if (option == "2") drawLine(Color.White, Offset(43.7f, 148.4f), Offset(45.6f, 150.4f), 1.1f)
            else drawCircle(Color.White, 1.5f, Offset(43f, 147.5f), style = Stroke(1f))
        }
        option == "drawer" -> {
            drawLine(Color.White, Offset(47f, 153f), Offset(50f, 150f), 1.5f)
            drawLine(Color.White, Offset(50f, 150f), Offset(53f, 153f), 1.5f)
        }
        else -> {
            for (i in -1..1) drawCircle(Color.White.copy(if (i == -1) .8f else .26f), 1.2f,
                Offset(50f + i * 5.5f, dockY - 9f))
            if (search) {
                tile(13f, 161f, 74f, 11f, 6f, .22f)
                drawCircle(Color.White, 1.6f, Offset(19f, 166f), style = Stroke(.9f))
                drawLine(Color.White, Offset(20f, 167f), Offset(21.3f, 168.2f), .9f)
                drawCircle(Color.White, 1.9f, Offset(81f, 166.5f), style = Stroke(.8f))
            }
        }
    }
    if (simple || option == BUTTONS) {
        val y = if (simple) 178f else 169f
        virtualKeys(Offset(50f, y), 20f, 5f, backOnRight)
    }
    if (option == GESTURES) {
        val pull = ((progress - .22f) * 3f).coerceIn(0f, 1f)
        val exit = ((progress - .68f) * 4f).coerceIn(0f, 1f)
        val pad = pull * 12f
        val alpha = (1f - exit).coerceIn(0f, 1f)
        drawContinuousRect(Color(0xFF84B8FF).copy(alpha), Offset(pad, pad * 1.3f),
            Size(100f - 2f * pad, 176f - pad * 3.6f), pad * .7f)
        tile(34f, 169f, 32f, 1.9f, 1f, .85f)
        drawCircle(Color.White.copy(alpha * pull), 4f, Offset(50f, 170f - 59f * pull))
    }
}
