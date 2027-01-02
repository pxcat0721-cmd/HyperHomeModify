package com.miui.home.recents

import android.app.ActivityManager
import android.app.TaskInfo
import android.content.pm.ActivityInfo
import android.content.res.Resources
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.RoundedCorner
import android.view.Surface
import android.view.SurfaceControl
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.kyant.shapes.UnevenRoundedRectangle
import com.kyant.shapes.RoundedCornerStyle
import com.miui.home.HomeApplication
import com.miui.home.model.isLauncherTablet
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val ICON_ROUNDING = 16f / 60f

internal fun windowOpacity(alpha: Float) = ((alpha - .2f) / .2f).coerceIn(0f, 1f)

internal data class WindowCorners(
    val topLeft: Float,
    val topRight: Float,
    val bottomRight: Float,
    val bottomLeft: Float,
) {
    constructor(radius: Float) : this(radius, radius, radius, radius)

    inline fun map(transform: (Float) -> Float) = WindowCorners(
        transform(topLeft), transform(topRight), transform(bottomRight), transform(bottomLeft),
    )

    inline fun combine(target: WindowCorners, velocity: WindowCorners, transform: (Float, Float, Float) -> Float) =
        WindowCorners(
            transform(topLeft, target.topLeft, velocity.topLeft),
            transform(topRight, target.topRight, velocity.topRight),
            transform(bottomRight, target.bottomRight, velocity.bottomRight),
            transform(bottomLeft, target.bottomLeft, velocity.bottomLeft),
        )

    operator fun times(scale: Float) = map { it * scale }

    fun valid() = topLeft.isFinite() && topRight.isFinite() && bottomRight.isFinite() && bottomLeft.isFinite()

    fun velocity(previous: WindowCorners, seconds: Float) = WindowCorners(
        (topLeft - previous.topLeft) / seconds, (topRight - previous.topRight) / seconds,
        (bottomRight - previous.bottomRight) / seconds, (bottomLeft - previous.bottomLeft) / seconds,
    )
}

// An off-screen or missing icon closes into the upper third of the viewport.
internal fun noSourcePose(screen: Rect, corners: WindowCorners): WindowPose {
    val halfWidth = screen.width() / 30f
    val halfHeight = screen.height() / 30f
    val x = screen.exactCenterX()
    val y = screen.top + screen.height() / 3f
    val bounds = RectF(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight)
    return WindowPose.frame(bounds, corners * (1f / 15f), 0f)
}

// SystemUI can reduce the bottom radii to fit a navigation inset. Reconstruct
// the physical outline from the panel's resource entry in its natural rotation.
private val displayUniqueId by lazy { runCatching { Display::class.java.getMethod("getUniqueId") }.getOrNull() }
private val taskDisplay by lazy { runCatching { Class.forName("android.app.TaskInfo").getField("displayId") }.getOrNull() }

internal fun HomeApplication.screenCorners(
    task: ActivityManager.RunningTaskInfo? = null, rootRotation: Int? = null,
): WindowCorners {
    val view = launcherWindow?.get()?.decorView
    val id = task?.let { runCatching { taskDisplay?.getInt(it) }.getOrNull() }?.takeIf { it >= 0 }
        ?: view?.display?.displayId ?: Display.DEFAULT_DISPLAY
    val local = view?.takeIf { it.display?.displayId == id }
    val display = local?.display ?: getSystemService(DisplayManager::class.java)?.getDisplay(id)
    fun corner(position: Int): Float {
        val value = display?.getRoundedCorner(position) ?: local?.rootWindowInsets?.getRoundedCorner(position)
        return value?.radius?.toFloat() ?: 0f
    }
    val currentRotation = display?.rotation ?: Surface.ROTATION_0
    val reported = WindowCorners(
        corner(RoundedCorner.POSITION_TOP_LEFT), corner(RoundedCorner.POSITION_TOP_RIGHT),
        corner(RoundedCorner.POSITION_BOTTOM_RIGHT), corner(RoundedCorner.POSITION_BOTTOM_LEFT),
    ).rotated((rootRotation ?: currentRotation) - currentRotation)
    if (display == null || !display.isValid) return reported
    return runCatching {
        val res = local?.resources ?: createDisplayContext(display).resources
        val unique = displayUniqueId?.invoke(display) as? String
        val ids = res.getIdentifier("config_displayUniqueIdArray", "array", "android")
        val panels = if (ids == 0) emptyArray() else res.getStringArray(ids)
        val index = panels.indexOfFirst { it == unique }
        if (index < 0 && (id != Display.DEFAULT_DISPLAY || panels.size > 1)) return reported
        val natural = res.panelRadii(index) ?: return reported
        val physical = display.supportedModes.maxByOrNull { it.physicalWidth } ?: display.mode
        val size = Point()
        @Suppress("DEPRECATION")
        display.getRealSize(size)
        val flipped = currentRotation == Surface.ROTATION_90 || currentRotation == Surface.ROTATION_270
        val width = if (flipped) size.y else size.x
        val height = if (flipped) size.x else size.y
        if (width < 1 || height < 1) return reported
        panelCorners(natural, rootRotation ?: currentRotation, width, height, physical.physicalWidth, physical.physicalHeight)
    }.getOrDefault(reported)
}

private fun Resources.panelRadii(index: Int): WindowCorners? {
    var hasEntry = false
    fun radius(axis: String, suffix: String): Float {
        if (index >= 0) {
            val config = getIdentifier("config_roundedCorner${axis}RadiusArray", "array", "android")
            if (config != 0) {
                val values = obtainTypedArray(config)
                try {
                    if (index < values.length()) {
                        hasEntry = true
                        return values.getDimensionPixelSize(index, 0).toFloat()
                    }
                } finally {
                    values.recycle()
                }
            }
        }
        val dimen = getIdentifier("rounded_corner_radius$suffix", "dimen", "android")
        return if (dimen == 0) 0f else getDimensionPixelSize(dimen).toFloat()
    }
    val common = radius("", "").coerceAtLeast(0f)
    val top = radius("Top", "_top").takeIf { it > 0f } ?: common
    val bottom = radius("Bottom", "_bottom").takeIf { it > 0f } ?: common
    val corners = WindowCorners(
        radius("TopLeft", "_top_left").takeIf { it > 0f } ?: top,
        radius("TopRight", "_top_right").takeIf { it > 0f } ?: top,
        radius("BottomRight", "_bottom_right").takeIf { it > 0f } ?: bottom,
        radius("BottomLeft", "_bottom_left").takeIf { it > 0f } ?: bottom,
    )
    return corners.takeIf { hasEntry || it != WindowCorners(0f) }
}

internal fun panelCorners(
    natural: WindowCorners, rotation: Int, width: Int, height: Int, physicalWidth: Int, physicalHeight: Int,
): WindowCorners {
    val ratio = minOf(width.toFloat() / physicalWidth.coerceAtLeast(1), height.toFloat() / physicalHeight.coerceAtLeast(1))
    val scaled = natural.map { (it * ratio).roundToInt().coerceIn(0, minOf(width, height) / 2).toFloat() }
    return scaled.rotated(rotation)
}

private fun WindowCorners.rotated(rotation: Int): WindowCorners {
    val (tl, tr, br, bl) = this
    return when (rotation and 3) {
        Surface.ROTATION_90 -> WindowCorners(tr, br, bl, tl)
        Surface.ROTATION_180 -> WindowCorners(br, bl, tl, tr)
        Surface.ROTATION_270 -> WindowCorners(bl, tl, tr, br)
        else -> this
    }
}

/** A task uses one radius on all four corners, proportional to its displayed width. */
internal fun WindowCorners.taskRadius(density: Float): Float =
    if (topLeft > 0f) topLeft else 28f * density

@Composable
internal fun WindowCorners.shape(): UnevenRoundedRectangle {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return with(LocalDensity.current) {
        UnevenRoundedRectangle(
            (if (rtl) topRight else topLeft).toDp(),
            (if (rtl) topLeft else topRight).toDp(),
            (if (rtl) bottomLeft else bottomRight).toDp(),
            (if (rtl) bottomRight else bottomLeft).toDp(),
            style = RoundedCornerStyle.Continuous,
        )
    }
}

internal class SurfaceCorners {
    private val radii = FloatArray(8)

    fun apply(tx: SurfaceControl.Transaction, leash: SurfaceControl, pose: WindowPose, scale: Float) {
        val corners = pose.corners * (1f / scale)
        radii[0] = corners.topLeft
        radii[1] = corners.topLeft
        radii[2] = corners.topRight
        radii[3] = corners.topRight
        radii[4] = corners.bottomRight
        radii[5] = corners.bottomRight
        radii[6] = corners.bottomLeft
        radii[7] = corners.bottomLeft
        val method = setRadii
        if (method != null) method.invoke(tx, leash, radii)
        else setRadius?.invoke(tx, leash, corners.bottomRight)
    }

    fun reset(tx: SurfaceControl.Transaction, leash: SurfaceControl) {
        radii.fill(0f)
        val method = setRadii
        if (method != null) method.invoke(tx, leash, radii)
        else setRadius?.invoke(tx, leash, 0f)
    }

    private companion object {
        val setRadii = SurfaceControl.Transaction::class.java.methods.firstOrNull {
            it.name == "setMiCornerRadii" && it.parameterTypes.contentEquals(
                arrayOf(SurfaceControl::class.java, FloatArray::class.java))
        }
        val setRadius = SurfaceControl.Transaction::class.java.methods.firstOrNull {
            it.name == "setCornerRadius" && it.parameterTypes.contentEquals(
                arrayOf(SurfaceControl::class.java, java.lang.Float.TYPE))
        }
    }
}

private val windowingMode by lazy {
    runCatching { TaskInfo::class.java.getMethod("getWindowingMode") }.getOrNull()
}

private val activityTypeMethod by lazy {
    runCatching { TaskInfo::class.java.getMethod("getActivityType") }.getOrNull()
}

internal fun TaskInfo.taskWindowingMode(): Int? =
    runCatching { windowingMode?.invoke(this) as? Int }.getOrNull()

internal fun TaskInfo.taskActivityType(): Int? =
    runCatching { activityTypeMethod?.invoke(this) as? Int }.getOrNull()

internal fun ActivityManager.RunningTaskInfo.isFullscreenTask(): Boolean =
    taskWindowingMode()?.let { it == 1 } ?: true

// The transition root keeps its starting orientation until Shell finishes.
// On entry the task buffer is already turned inside a portrait leash. On
// exit the leash is landscape and it is Home that has the fixed rotation.
internal class WindowRotation(
    val direction: Int, val landscapeRoot: Boolean, private val width: Int, private val height: Int,
) {
    private val degrees = direction * 90f
    val rootRotation = when {
        !landscapeRoot -> Surface.ROTATION_0
        direction > 0 -> Surface.ROTATION_90
        else -> Surface.ROTATION_270
    }
    val homeScreen by lazy { if (landscapeRoot) Rect(0, 0, height, width) else Rect(0, 0, width, height) }

    fun toDisplay(pose: WindowPose): WindowPose {
        if (!landscapeRoot) return pose.swapAxes().copy(rotation = pose.rotation - degrees)
        val x = if (direction > 0) pose.y else width - pose.y
        val y = if (direction > 0) height - pose.x else pose.x
        return pose.copy(x = x, y = y, rotation = pose.rotation - degrees)
    }

    fun toHome(pose: WindowPose): WindowPose {
        if (!landscapeRoot) return pose.swapAxes().copy(rotation = pose.rotation + degrees)
        val x = if (direction > 0) height - pose.y else pose.y
        val y = if (direction > 0) pose.x else width - pose.x
        return pose.copy(x = x, y = y, rotation = pose.rotation + degrees)
    }

    fun taskCard(pose: WindowPose): WindowPose {
        if (!landscapeRoot) return pose
        return toDisplay(pose).swapAxes().copy(rotation = 0f)
    }

    fun overviewBounds(home: androidx.compose.ui.geometry.Rect) =
        if (direction > 0) androidx.compose.ui.geometry.Rect(home.top, height - home.right, home.bottom, height - home.left)
        else androidx.compose.ui.geometry.Rect(width - home.bottom, home.left, width - home.top, home.right)

    private fun WindowPose.swapAxes() = copy(width = height, height = width, ratio = 1f / ratio)

    // Positions are points, velocities are vectors. A handoff must translate
    // the former but only turn the latter, including the aspect derivative.
    fun toDisplay(sample: WindowSample) = sample.copy(
        pose = toDisplay(sample.pose), velocity = velocity(sample, direction),
    )

    fun toHome(sample: WindowSample) = sample.copy(
        pose = toHome(sample.pose), velocity = velocity(sample, -direction),
    )

    private fun velocity(sample: WindowSample, turn: Int): WindowPose {
        val v = sample.velocity
        return if (landscapeRoot) v.copy(x = turn * v.y, y = -turn * v.x)
            else v.copy(width = v.height, height = v.width, ratio = -v.ratio / (sample.pose.ratio * sample.pose.ratio))
    }

    fun offset(delta: Offset) = if (landscapeRoot) Offset(direction * delta.y, -direction * delta.x) else delta

    companion object {
        private val taskType = ActivityManager.RunningTaskInfo::class.java
        private val request by lazy { runCatching { taskType.getField("mTopActivityRequestOrientation") }.getOrNull() }
        private val orientation by lazy { runCatching { taskType.getField("mTopActivityOrientation") }.getOrNull() }
        private val activity by lazy { runCatching { taskType.getField("topActivityInfo") }.getOrNull() }

        private fun requestedOrientation(task: ActivityManager.RunningTaskInfo): Int = runCatching {
            request?.getInt(task)?.takeIf { it >= 0 } ?: orientation?.getInt(task)?.takeIf { it >= 0 }
                ?: (activity?.get(task) as? ActivityInfo)?.screenOrientation
        }.getOrNull() ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        fun resolve(
            app: HomeApplication, task: ActivityManager.RunningTaskInfo?, screen: Rect, rotation: Int,
        ): WindowRotation? {
            if (task == null || screen.isEmpty || screen.width() == screen.height()) return null
            val landscape = screen.width() > screen.height()
            val turn = if (landscape) {
                when (rotation) {
                    Surface.ROTATION_270 -> -1
                    Surface.ROTATION_90 -> 1
                    else -> if (requestedOrientation(task) == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE) -1 else 1
                }
            } else when (requestedOrientation(task)) {
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE -> -1
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
                ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE -> 1
                else -> return null
            }
            val home = app.launcherWindow?.get()?.decorView
            if (home != null && home.width > home.height) return null
            if (app.isLauncherTablet() || !task.isFullscreenTask() || surfaceMatrix == null) return null
            return WindowRotation(turn, landscape, screen.width(), screen.height())
        }
    }
}

private val surfaceMatrix by lazy {
    val f = java.lang.Float.TYPE
    runCatching {
        SurfaceControl.Transaction::class.java.getMethod("setMatrix", SurfaceControl::class.java, f, f, f, f)
    }.getOrNull()
}

/** All bounds and radii in a WindowPose are in display space, before the leash transform. */
internal class WindowSurface(private val screen: Rect, private val iconExtension: Boolean = false) {
    private val crop = Rect()
    private val corners = SurfaceCorners()

    fun place(tx: SurfaceControl.Transaction, leash: SurfaceControl, pose: WindowPose, centered: Boolean = false) {
        val fitWidth = pose.width / screen.width()
        val scale = (if (iconExtension) fitWidth else max(fitWidth, pose.height / screen.height())).coerceAtLeast(.01f)
        crop.set(0, 0, (pose.width / scale).roundToInt().coerceAtLeast(1), (pose.height / scale).roundToInt().coerceAtLeast(1))
        if (centered || (pose.rotation != 0f && !iconExtension)) {
            crop.offsetTo((screen.width() - crop.width()) / 2, (screen.height() - crop.height()) / 2)
        }
        if (pose.rotation != 0f) {
            val radians = Math.toRadians(pose.rotation.toDouble())
            val c = cos(radians).toFloat() * scale
            val s = sin(radians).toFloat() * scale
            val cx = crop.exactCenterX()
            val cy = crop.exactCenterY()
            surfaceMatrix?.invoke(tx, leash, c, s, -s, c)
            tx.setPosition(leash, pose.x - c * cx + s * cy, pose.y - s * cx - c * cy)
        } else {
            tx.setPosition(leash, pose.x - pose.width / 2f - crop.left * scale, pose.y - pose.height / 2f - crop.top * scale)
                .setScale(leash, scale, scale)
        }
        tx.setCrop(leash, crop).setAlpha(leash, pose.alpha)
        corners.apply(tx, leash, pose, scale)
    }

    fun reset(tx: SurfaceControl.Transaction, leash: SurfaceControl) {
        tx.setScale(leash, 1f, 1f).setAlpha(leash, 1f)
            .setPosition(leash, screen.left.toFloat(), screen.top.toFloat()).setCrop(leash, null)
        corners.reset(tx, leash)
    }
}
