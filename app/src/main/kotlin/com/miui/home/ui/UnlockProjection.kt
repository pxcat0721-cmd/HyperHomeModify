package com.miui.home.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import com.miui.home.model.Item
import com.miui.home.model.UnlockConfig
import com.miui.home.recents.SpringMotion
import kotlin.math.E
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The camera fits the entire visible page, including the dock, in one depth range. */
internal class UnlockProjection(
    metrics: Geometry,
    items: List<Item>,
    medium: Boolean,
    expandedFold: Boolean,
    rtl: Boolean,
    private val config: UnlockConfig = UnlockConfig.Default,
) {
    companion object {
        const val INDICATOR = Long.MIN_VALUE
        const val SEARCH = Long.MIN_VALUE + 1
        const val DOCK_BAR = Long.MIN_VALUE + 2
    }

    class Target(val delta: Offset, val initialZ: Float)

    private val width = metrics.size.width.toFloat()
    private val height = (metrics.size.height - 16f * metrics.density).coerceAtLeast(1f)
    val pivot = Offset(width / 2, (metrics.size.height - metrics.navigation) / 3f)
    // 120 degrees horizontal field of view. The vertical angle uses the camera
    // viewport, while the origin follows the currently visible navigation inset.
    val camera = width / (2f * sqrt(3f))
    private val targets = HashMap<Long, Target>(items.size + 2)
    var minimum = Float.POSITIVE_INFINITY
        private set
    val size get() = targets.size
    private val baseResponse = (if (medium) .45 else .60) - if (expandedFold) .05 else 0.0
    private val damping = (if (medium) .90 else .85) * config.damping.toDouble().coerceIn(.2, 2.5)
    private val response = (baseResponse * config.stiffness.toDouble().coerceIn(.2, 2.5) *
        config.rate.toDouble().coerceIn(.2, 2.5)).coerceAtLeast(.05)
    private val spring = SpringMotion(damping, response)
    private val depthGain = if (config.scale == 1f) 1f else (1f / config.scale.coerceIn(.25f, 2f)).coerceIn(.5f, 2.5f)
    val durationMillis = ((if (medium) 780L else 970L) * config.rate *
        config.stiffness.coerceAtLeast(.6f)).toLong().coerceIn(220L, 2800L)

    init {
        val columns = metrics.grid.columns * if (expandedFold) 2 else 1
        val rows = metrics.grid.rows + if (metrics.fullSearch && !expandedFold) 2 else 1
        val diagonal = hypot(columns.toDouble(), rows.toDouble()).toInt()
        fun add(id: Long, center: Offset, multiplier: Int = 4) {
            val x = if (rtl) width - center.x else center.x
            val delta = Offset(x, center.y) - pivot + Offset(config.offsetX, config.offsetY)
            val z = (-2 * multiplier * (E - 1) * (delta.getDistance() + .5) / diagonal).toFloat() * depthGain + config.offsetZ
            val edge = max(abs(delta.x), abs(delta.y) * width / height)
            minimum = minOf(minimum, -z - camera + edge / sqrt(3f))
            targets[id] = Target(Offset(delta.x.toInt().toFloat(), delta.y.toInt().toFloat()), z)
        }
        for (item in items) {
            if (item.onDesktop) add(item.id, metrics.cellBounds(item).center)
        }
        val dock = items.filter { it.inDock }.sortedBy { it.cell.x }
        dock.forEachIndexed { index, item ->
            val center = metrics.dockX(index, dock.size) - 4f * metrics.unit
            add(item.id, Offset(center, metrics.dockY))
        }
        add(INDICATOR, Offset(pivot.x, metrics.indicatorY))
        if (metrics.fullSearch) add(SEARCH, Offset(pivot.x, metrics.searchY), 3)
        metrics.phoneDockPlate?.let { add(DOCK_BAR, it.center) }
    }

    fun remaining(seconds: Float) = 1f - spring.progress(seconds)

    fun depth(id: Long): Float = targets.getValue(id).initialZ + minimum

    fun project(layer: GraphicsLayerScope, id: Long, remaining: Float, centerOffsetY: Float) {
        val target = targets[id] ?: return
        val distance = camera + (target.initialZ + minimum) * remaining
        if (distance <= 0f) {
            layer.alpha = 0f
            return
        }
        val scale = camera / distance
        val opacity = (distance / (.85f * camera)).coerceIn(0f, 1f)
        with(layer) {
            translationX = (scale - 1f) * target.delta.x
            translationY = (scale - 1f) * (target.delta.y + centerOffsetY)
            scaleX *= scale
            scaleY *= scale
            alpha *= opacity
            val blurStrength = config.iconBlurStrength.coerceAtLeast(0f)
            val maxBlur = (10f * config.scale.coerceIn(.05f, 2f) * blurStrength * density).roundToInt()
            val radius = ((1f - opacity) * maxBlur).toInt() / 3 * 3
            if (radius > 0) setHomeBlur(radius / density)
        }
    }
}
