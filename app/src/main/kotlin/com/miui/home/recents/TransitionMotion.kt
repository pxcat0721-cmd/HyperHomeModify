package com.miui.home.recents

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.util.VelocityTracker
import com.miui.home.model.AnimationCurveConfig
import com.miui.home.model.RecentsTune
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

private fun friction(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * (1f - t + t * t / 3f)
}

internal fun afterFrictionValue(value: Float, maxValue: Float): Float {
    if (maxValue <= 0f || value == 0f) return 0f
    val direction = if (value >= 0f) 1f else -1f
    val t = (abs(value) / maxValue).coerceIn(0f, 1f)
    return direction * (t - t * t + t * t * t / 3f) * maxValue
}

internal data class CardSwipePose(
    val translationY: Float,
    val scale: Float,
    val alpha: Float,
)

/** Matches SwipeTransform.computeVerticalSwipeTransformForStack and computeVerticalSwipeTransform. */
internal fun cardSwipeTransform(
    dy: Float,
    cardHeight: Float,
    stack: Boolean,
    canLock: Boolean = true,
    flatSwipe: Boolean = false,
): CardSwipePose {
    val height = cardHeight.coerceAtLeast(1f)
    if (dy >= 0f) {
        val divisor = if (canLock) 3f else 6f
        return CardSwipePose(translationY = dy / divisor, scale = 1f, alpha = 1f)
    }
    if (flatSwipe) {
        return CardSwipePose(translationY = dy, scale = 1f, alpha = 1f)
    }
    val progress = dy / height
    return if (stack) {
        val scale = (1f + .5f * progress).coerceIn(.01f, 1f)
        val anchorShift = height * (1f - scale) * .5f
        CardSwipePose(translationY = dy + anchorShift, scale = scale, alpha = 1f)
    } else {
        val damped = afterFrictionValue(-progress, 1f)
        val scale = (1f - damped * 2f).coerceIn(0f, 1f)
        val anchorShift = height * (1f - scale) * .5f
        val translation = afterFrictionValue(dy, height) + anchorShift
        val alpha = (1f + progress).coerceIn(0f, 1f)
        CardSwipePose(translationY = translation, scale = scale, alpha = alpha)
    }
}

internal fun backPull(distanceDp: Float): Float {
    val amount = distanceDp.coerceAtLeast(0f) / 110f
    if (amount <= .8f) return amount
    return .8f + friction((amount - .8f) / 2f)
}

/** GestureStubViewWindow measures the signed horizontal travel in the last 80 ms. */
internal class BackMotionHistory {
    private val windowMs = 80
    private val times = LongArray(windowMs + 1)
    private val heights = FloatArray(times.size)
    private val offsets = FloatArray(times.size)
    private var first = 0
    private var last = 0

    fun reset(time: Long, y: Float = 0f) {
        first = 0
        last = 0
        times[0] = time
        heights[0] = y
        offsets[0] = 0f
    }

    fun add(time: Long, inward: Float, y: Float = 0f) {
        if (time < times[last]) return
        if (time > times[last]) {
            while (first != last && time - times[first] > windowMs) first = (first + 1) % times.size
            if (time - times[last] > windowMs) first = last
            else last = (last + 1) % times.size
        }
        times[last] = time
        heights[last] = y
        offsets[last] = inward
    }

    fun velocity(): Float? = if (first == last) null else
        (offsets[last] - offsets[first]) / (times[last] - times[first])

    // Once the sidebar has separated, stock uses the two-axis speed to
    // distinguish a final kick from a stationary sidebar release.
    fun sidebarRelease(distance: Float, density: Float, split: Boolean): BackRelease {
        val vx = velocity()
        if (vx != null) {
            val vy = (heights[last] - heights[first]) / (times[last] - times[first])
            if (kotlin.math.hypot(vx, vy) >= 1f) {
                if (vx > 0f && distance > 55f * density) return BackRelease.BACK
                if (vx <= 0f) return if (distance < 78f * density) BackRelease.CANCEL else BackRelease.SIDEBAR
            }
        }
        if (split) return BackRelease.SIDEBAR
        return if (distance > 55f * density) BackRelease.BACK else BackRelease.CANCEL
    }
}

internal enum class BackRelease { BACK, CANCEL, SIDEBAR }

internal fun shouldCommitBack(distance: Float, density: Float, timeMillis: Long, velocity: Float? = null): Boolean {
    val crossed = distance > 55f * density
    val finish = crossed || distance >= 20f && distance / timeMillis.coerceAtLeast(1L) > 2f
    if (!finish || velocity == null) return finish
    return if (abs(velocity) >= 1f) velocity > 0f else crossed
}

// MiuiBackGestureHook dispatches explicit shell progress against the full
// display width, even when the system tracker uses a nonlinear threshold.
internal fun predictiveBackProgress(distance: Float, width: Float): Float =
    (distance / width.coerceAtLeast(1f)).coerceIn(0f, 1f)

// The first half of a vertical drag scales the task linearly. Beyond that
// point the cubic resistance keeps the task's aspect ratio and finger anchor.
internal fun swipeTaskScale(progress: Float): Float {
    val distance = 2f * progress.coerceIn(0f, 1f)
    if (distance <= 1f) return 1f - .6f * distance
    return 1f - .6f * (1f + friction(distance - 1f))
}

internal fun padSwipeTaskScale(progress: Float): Float {
    val distance = progress.coerceAtLeast(0f) / .3f
    val eased = if (distance < .7f) distance else .7f + 1.5f * friction((distance - .7f) / 1.5f)
    return 1f - .6f * eased
}

/** Native dock offsets are measured from the lower edge, before density conversion. */
internal class PadDockPull(val height: Float, val margin: Float) {
    val extent = height + margin
    val hidden = extent + margin
    val startMovingTask = height + 120f
    val safeArea = height + 300f

    fun translation(start: Float, distance: Float): Float {
        val y = start - distance
        if (y >= 0f) return minOf(y, hidden)
        val overshoot = 3f * 125f
        return -overshoot * .5f * friction(-y / overshoot)
    }

    fun revealOnRelease(translation: Float) = translation < hidden * .5f
}

// Exact spring solution. Response is the undamped
// period, so position at time t is independent of the display refresh rate.
internal class SpringMotion(damping: Double, response: Double) {
    private val frequency = 2.0 * PI / response
    private val decay = frequency * damping
    private val discriminant = decay * decay - frequency * frequency
    private val rate = sqrt(kotlin.math.abs(discriminant))

    fun impulse(seconds: Float): Float {
        val t = seconds.toDouble()
        val impulse = when {
            rate < 1e-5 -> t * exp(-decay * t)
            discriminant < 0 -> exp(-decay * t) * sin(rate * t) / rate
            else -> (exp((-decay + rate) * t) - exp((-decay - rate) * t)) / (2 * rate)
        }
        return impulse.toFloat()
    }

    fun position(seconds: Float, start: Float, end: Float, velocity: Float): Float =
        start + (end - start) * progress(seconds) + velocity * impulse(seconds)

    fun velocity(seconds: Float, start: Float, end: Float, velocity: Float): Float {
        val impulse = impulse(seconds)
        val spring = (frequency * frequency * impulse).toFloat()
        val drag = (2 * decay * impulse).toFloat()
        return (end - start) * spring + velocity * (1f - progress(seconds) - drag)
    }

    /** Integrate one drag frame with the new finger position as the moving equilibrium. */
    fun follow(seconds: Float, sample: WindowSample, target: WindowPose): WindowSample {
        if (seconds <= 0f) return sample
        val origin = sample.pose
        val speed = sample.velocity
        val p = progress(seconds)
        val q = impulse(seconds)
        val spring = (frequency * frequency * q).toFloat()
        val damping = 1f - p - (2 * decay * q).toFloat()
        fun value(from: Float, to: Float, v: Float) = from + (to - from) * p + v * q
        fun velocity(from: Float, to: Float, v: Float) = (to - from) * spring + v * damping
        val width = value(origin.width, target.width, speed.width).coerceAtLeast(1f)
        val height = value(origin.height, target.height, speed.height).coerceAtLeast(1f)
        val alpha = value(origin.alpha, target.alpha, speed.alpha).coerceIn(0f, 1f)
        val pose = WindowPose(
            value(origin.x, target.x, speed.x), value(origin.y, target.y, speed.y),
            width, height, height / width,
            origin.cornerRatios.combine(target.cornerRatios, speed.cornerRatios) { from, to, v ->
                value(from, to, v).coerceIn(0f, .5f)
            }, alpha, value(origin.rotation, target.rotation, speed.rotation),
        )
        val vx = velocity(origin.width, target.width, speed.width)
        val vy = velocity(origin.height, target.height, speed.height)
        val motion = WindowPose(
            velocity(origin.x, target.x, speed.x), velocity(origin.y, target.y, speed.y),
            vx, vy, (vy - pose.ratio * vx) / width,
            origin.cornerRatios.combine(target.cornerRatios, speed.cornerRatios, ::velocity),
            if (alpha == 1f) 0f else velocity(origin.alpha, target.alpha, speed.alpha),
            velocity(origin.rotation, target.rotation, speed.rotation),
        )
        val blur = value(sample.blur, 1f, sample.blurVelocity).coerceIn(0f, 1f)
        return WindowSample(pose, blur, motion, if (blur == 1f) 0f else velocity(sample.blur, 1f, sample.blurVelocity))
    }

    fun progress(seconds: Float): Float {
        val t = seconds.toDouble()
        val remaining = when {
            rate < 1e-5 -> exp(-decay * t) * (1 + decay * t)
            discriminant < 0 -> exp(-decay * t) * (cos(rate * t) + decay / rate * sin(rate * t))
            else -> {
                val slow = decay - rate
                val fast = decay + rate
                (fast * exp(-slow * t) - slow * exp(-fast * t)) / (fast - slow)
            }
        }
        return (1.0 - remaining).toFloat()
    }
}

/** A change of destination keeps both the last applied position and its derivative. */
internal class SpringValue(initial: Float) {
    var position = initial
        private set
    var velocity = 0f
        private set
    private var target = initial
    private lateinit var spring: SpringMotion
    val settled get() = position == target && velocity == 0f

    fun aim(value: Float, motion: SpringMotion) {
        target = value.coerceIn(0f, 1f)
        spring = motion
    }

    fun snap(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        position = clamped
        target = clamped
        velocity = 0f
    }

    fun advance(seconds: Float) {
        if (seconds <= 0f || settled) return
        val next = spring.position(seconds, position, target, velocity)
        val speed = spring.velocity(seconds, position, target, velocity)
        if (kotlin.math.abs(next - target) < .0003f && kotlin.math.abs(speed) < .006f) {
            position = target
            velocity = 0f
        } else {
            position = next.coerceIn(0f, 1f)
            velocity = if (position == next) speed else 0f
        }
    }
}

// GestureModeHomeWidget tests the current point against the display edge.
// The horizontal distance is signed: a rightward swipe can still switch apps.
internal fun leavesHomeHold(bottomDistance: Float, dx: Float) = bottomDistance < 200f && dx < 30f

/** The preview and the workspace blur have separate Folme tracks. Retarget
 * their live values so the same pointer can reverse a slide-out. */
internal class HomeHoldMotion(
    private val inset: Float,
    private val ios: Boolean = false,
) {
    private val horizontal = SpringValue(0f)
    private val vertical = SpringValue(.5f)
    private val zoom = SpringValue(if (ios) .8f else 1f)
    private val background = SpringValue(0f)
    var holding = false
        private set
    val left get() = horizontal.position
    val centerY get() = vertical.position
    val scale get() = zoom.position
    val blur get() = background.position
    val settled get() = horizontal.settled && vertical.settled && zoom.settled && background.settled

    fun aim(fraction: Float, held: Boolean, startX: Float = .5f, x: Float = startX) {
        holding = held
        if (ios) {
            val scale = if (held) iosGestureCardScale(fraction, fromHome = true) else .8f
            val trailingEdge = .5f + (x - startX) - (.5f + inset) * scale
            horizontal.aim(if (held) trailingEdge else 0f, flyIn)
            vertical.aim(if (held) iosGestureCardCenter(fraction, fromHome = true) else .5f, flyIn)
            zoom.aim(scale, flyIn)
            background.aim(if (held) 1f else 0f, iosShade)
            return
        }
        val scale = if (held) swipeTaskScale(fraction) else 1f
        // DragMath.calcFolmeForHome lengthens the response as the card grows.
        val spring = if (held) SpringMotion(.90, .20 + .05 * scale) else slideOut
        val y = 1f - .85f * fraction - scale / 2
        val taskLeft = maxOf((1f - scale) * .5f, x - startX * scale)
        horizontal.aim(if (held) taskLeft + inset else 0f, spring)
        vertical.aim(if (held) .5f + (y - .5f) * fraction else .5f, spring)
        zoom.aim(scale, spring)
        background.aim(if (held) 1f else 0f, shade)
    }

    fun advance(seconds: Float) {
        horizontal.advance(seconds)
        vertical.advance(seconds)
        zoom.advance(seconds)
        background.advance(seconds)
    }

    private companion object {
        val slideOut = SpringMotion(.80, .40)
        val shade = SpringMotion(.90, .30)
        val flyIn = SpringMotion(.845, .30)
        val iosShade = SpringMotion(IOS_BACKDROP_BLUR_DAMPING, IOS_BACKDROP_BLUR_RESPONSE)
    }
}

internal class WallpaperSpring {
    private val returning = SpringMotion(1.05, .70)
    private val opening = SpringMotion(1.05, .60)
    private val dragging = SpringMotion(.95, .30)
    private var zoom = SpringValue(1f)

    fun reset(position: Float = 1f) {
        zoom = SpringValue(position)
    }
    val position get() = zoom.position
    val velocity get() = zoom.velocity
    val settled get() = zoom.settled

    fun aim(target: Float, following: Boolean = false, damping: Double? = null, response: Double? = null) {
        val motion = when {
            following -> dragging
            damping != null && response != null -> SpringMotion(damping.coerceIn(.2, 3.0), response.coerceAtLeast(.04))
            target == 1f -> returning
            else -> opening
        }
        zoom.aim(target, motion)
    }

    fun snap(target: Float) = zoom.snap(target)

    fun advance(seconds: Float) = zoom.advance(seconds)
}

/** The workspace has a single scale and blur, even if several icons are returning. */
internal class WorkspaceSpring(initialBlur: Float, fromTask: Boolean) {
    private val depth = SpringValue(if (fromTask) 1f / 3f else initialBlur)
    private val haze = SpringValue(if (fromTask) 1f else initialBlur)
    val scale get() = 1f - .15f * depth.position
    val scaleVelocity get() = -.15f * depth.velocity
    val blur get() = haze.position
    val blurVelocity get() = haze.velocity
    val settled get() = depth.settled && haze.settled

    fun aim(away: Boolean, overview: Boolean = false) {
        val target = if (away) 1f else 0f
        if (overview) depth.aim(1f / 3f, overviewScale)
        else depth.aim(target, appScale)
        haze.aim(target, if (away) blurIn else blurOut)
    }

    fun advance(seconds: Float) {
        depth.advance(seconds)
        haze.advance(seconds)
    }

    private companion object {
        val appScale = SpringMotion(1.2, .50)
        val overviewScale = SpringMotion(1.0, .50)
        val blurIn = SpringMotion(.95, .30)
        val blurOut = SpringMotion(.95, .45)
    }
}

internal data class CurveSprings(
    val positionDamping: Float,
    val positionResponse: Float,
    val sizeDamping: Float,
    val sizeResponse: Float,
    val cornerDamping: Float,
    val cornerResponse: Float,
    val alphaResponse: Float,
)

/** Maps AddedSeriesHomeCustomAnimationCurve2's 18 parameters to HyperOS SpringParamsProvider channels. */
internal fun resolveCurveSprings(opening: Boolean, relativeY: Float, curve: AnimationCurveConfig): CurveSprings {
    val y = relativeY.toDouble().coerceIn(0.0, 1.0)
    val rate = curve.openCloseRateFactor.toDouble().coerceIn(.2, 2.5)
    fun ratio(percent: Int) = (percent / 100.0).coerceIn(.1, 3.0)
    fun lerp(start: Double, end: Double, fraction: Double) = start + (end - start) * fraction
    fun clampDamping(value: Double) = value.toFloat().coerceIn(.15f, 3.5f)
    fun clampResponse(value: Double) = value.toFloat().coerceIn(.04f, 3.0f)
    return if (opening) {
        CurveSprings(
            positionDamping = clampDamping(1.1 * ratio(curve.openCenterXDamping)),
            positionResponse = clampResponse(.32 * ratio(curve.openCenterXStiffness) * rate),
            sizeDamping = clampDamping(1.1 * ratio(curve.openCenterYDamping)),
            sizeResponse = clampResponse(.32 * ratio(curve.openCenterYStiffness) * rate),
            cornerDamping = clampDamping(1.1 * ratio(curve.openScaleDamping)),
            cornerResponse = clampResponse(.32 * ratio(curve.openScaleStiffness) * rate),
            alphaResponse = clampResponse(.30 * rate),
        )
    } else {
        CurveSprings(
            positionDamping = clampDamping(lerp(.95 * ratio(curve.closeCenterXStartDamping), .82 * ratio(curve.closeCenterXEndDamping), y)),
            positionResponse = clampResponse(lerp(.45 * ratio(curve.closeCenterXStartStiffness), .50 * ratio(curve.closeCenterXEndStiffness), y) * rate),
            sizeDamping = clampDamping(lerp(.90 * ratio(curve.closeCenterYStartDamping), .90 * ratio(curve.closeCenterYEndDamping), y)),
            sizeResponse = clampResponse(lerp(.45 * ratio(curve.closeCenterYStartStiffness), .50 * ratio(curve.closeCenterYEndStiffness), y) * rate),
            cornerDamping = clampDamping(lerp(1.0 * ratio(curve.closeScaleStartDamping), 1.0 * ratio(curve.closeScaleEndDamping), y)),
            cornerResponse = clampResponse(lerp(.375 * ratio(curve.closeScaleStartStiffness), .35 * ratio(curve.closeScaleEndStiffness), y) * rate),
            alphaResponse = clampResponse(.45 * rate),
        )
    }
}

internal class TransitionMotion(
    private val opening: Boolean,
    relativeY: Float,
    private val overview: Boolean = false,
    private val island: Boolean = false,
    private val ios: Boolean = false,
    fromTask: Boolean = false,
    cardReturn: Boolean = false,
    curve: AnimationCurveConfig = AnimationCurveConfig.Default,
) {
    private val deckLaunch = ios && opening && fromTask && !overview && !island
    private val gestureReturn = ios && opening && cardReturn && !overview && !island
    private val useCustomCurve = !ios && !overview && curve.hasCustomCurve
    private val y = relativeY.toDouble().coerceIn(0.0, 1.0)
    private val response = .45 + .05 * y
    private val curveRate = curve.openCloseRateFactor.toDouble().coerceIn(.2, 2.5)
    internal val curveSprings: CurveSprings? = if (useCustomCurve) resolveCurveSprings(opening, relativeY, curve) else null
    private val center = if (ios) when {
        deckLaunch || gestureReturn -> SpringMotion(IOS_CRITICALLY_DAMPED_DAMPING, IOS_CRITICALLY_DAMPED_RESPONSE)
        overview -> SpringMotion(IOS_OVERVIEW_DAMPING, IOS_OVERVIEW_RESPONSE)
        opening -> SpringMotion(1.0, .24)
        else -> SpringMotion(iosClosePositionDamping(y), iosClosePositionResponse(y))
    } else if (curveSprings != null) {
        SpringMotion(curveSprings.positionDamping.toDouble(), curveSprings.positionResponse.toDouble())
    } else when {
        overview -> SpringMotion(.88, .36)
        opening -> SpringMotion(1.1, .30)
        else -> SpringMotion(.95 - .13 * y, response)
    }
    private val dimension = if (ios) when {
        overview || opening -> center
        else -> SpringMotion(IOS_CLOSE_SCALE_DAMPING, IOS_CLOSE_SCALE_RESPONSE)
    } else if (curveSprings != null) {
        SpringMotion(curveSprings.sizeDamping.toDouble(), curveSprings.sizeResponse.toDouble())
    } else if (opening) center else SpringMotion(.9, response)
    private val rounding = if (ios) when {
        overview -> dimension
        opening -> center
        else -> SpringMotion(IOS_CLOSE_LAYOUT_DAMPING, iosCloseLayoutResponse(y))
    } else if (curveSprings != null) {
        SpringMotion(curveSprings.cornerDamping.toDouble(), curveSprings.cornerResponse.toDouble())
    } else if (opening) center else SpringMotion(1.0, .375 - .025 * y)
    private val opacity = if (ios) {
        if (opening) SpringMotion(1.0, .24) else SpringMotion(1.0, .42)
    } else if (curveSprings != null) {
        SpringMotion(1.0, curveSprings.alphaResponse.toDouble())
    } else if (opening) SpringMotion(1.0, .30) else SpringMotion(1.0, .45)
    private val background = if (ios) {
        SpringMotion(IOS_BACKDROP_BLUR_DAMPING, IOS_BACKDROP_BLUR_RESPONSE)
    } else SpringMotion(.95, ((if (opening) .30 else .45) * if (useCustomCurve) curveRate else 1.0).coerceIn(.04, 3.0))
    private val rotation get() = if (opening) openRotation else closeRotation
    private val baseDuration = when {
        deckLaunch || gestureReturn -> .56f
        overview -> if (ios) .78f else .79f
        opening -> if (ios) .48f else .55f
        island -> .82f
        else -> if (ios) .88f else .92f
    }
    private val curveDurationScale = if (useCustomCurve) {
        val responseBoost = if (opening) {
            maxOf(curve.openCenterXStiffness, curve.openCenterYStiffness, curve.openScaleStiffness) / 100f
        } else {
            maxOf(
                curve.closeCenterXStartStiffness, curve.closeCenterXEndStiffness,
                curve.closeCenterYStartStiffness, curve.closeCenterYEndStiffness,
                curve.closeScaleStartStiffness, curve.closeScaleEndStiffness,
            ) / 100f
        }
        val dampingBoost = if (opening) {
            maxOf(curve.openCenterXDamping, curve.openCenterYDamping, curve.openScaleDamping) / 100f
        } else {
            maxOf(
                curve.closeCenterXStartDamping, curve.closeCenterXEndDamping,
                curve.closeCenterYStartDamping, curve.closeCenterYEndDamping,
                curve.closeScaleStartDamping, curve.closeScaleEndDamping,
            ) / 100f
        }
        (curve.openCloseRateFactor * responseBoost.coerceAtLeast(1f) * dampingBoost.coerceAtLeast(1f)).coerceIn(.35f, 4.0f)
    } else 1f
    val duration = baseDuration * curveDurationScale

    fun center(t: Float) = amount(center, t)
    fun size(t: Float) = amount(dimension, t).coerceIn(0f, 1f)
    fun radius(t: Float) = amount(rounding, t).coerceIn(0f, 1f)
    fun overviewSettle(t: Float, initialVelocity: Float = 0f): Float =
        if (t >= duration) 1f else center.position(t, 0f, 1f, initialVelocity)
    fun alpha(t: Float): Float {
        val progress = amount(opacity, t)
        return when {
            opening -> progress.coerceIn(0f, 1f)
            island -> if (progress < .04f) 0f else progress
            else -> (progress * 1.48f - .12f).coerceIn(0f, 1f)
        }
    }

    fun travel(seconds: Float, from: WindowSample, to: WindowPose, speed: Float = 1f): WindowPose {
        if (seconds >= duration) return to
        if (seconds <= 0f) return from.pose
        val origin = from.pose
        val motion = from.velocity
        val scaleTime = dimension.impulse(seconds) * speed
        val moveTime = center.impulse(seconds) * speed
        fun progress(value: Float) = if (opening) value else 1f - value
        val position = progress(center(seconds))
        val scale = progress(size(seconds))
        val roundingProgress = progress(radius(seconds))
        val opacityProgress = progress(alpha(seconds))
        val width = origin.width + (to.width - origin.width) * scale + motion.width * scaleTime
        val height = origin.height + (to.height - origin.height) * scale + motion.height * scaleTime
        val aspect = origin.ratio + (to.ratio - origin.ratio) * roundingProgress +
            motion.ratio * rounding.impulse(seconds) * speed
        // The aspect spring constrains the rectangle independently of width
        // and height. The app and its icon therefore share one silhouette.
        val ratio = aspect.coerceIn(.08f, 12f)
        val boxWidth = width.coerceIn(1f, maxOf(origin.width, to.width) * 1.12f)
        val boxHeight = height.coerceIn(1f, maxOf(origin.height, to.height) * 1.12f)
        val w = minOf(boxWidth, boxHeight / ratio).coerceAtLeast(1f)
        val h = minOf(boxHeight, boxWidth * ratio).coerceAtLeast(1f)
        val cornerTime = rounding.impulse(seconds) * speed
        val corners = origin.cornerRatios.combine(to.cornerRatios, motion.cornerRatios) { start, end, v ->
            (start + (end - start) * roundingProgress + v * cornerTime).coerceIn(0f, .5f)
        }
        val alpha = origin.alpha + (to.alpha - origin.alpha) * opacityProgress +
            motion.alpha * opacity.impulse(seconds) * speed
        val angle = if (origin.rotation == to.rotation && motion.rotation == 0f) to.rotation else {
            rotation.position(seconds, origin.rotation, to.rotation, motion.rotation * speed)
        }
        return WindowPose(
            origin.x + (to.x - origin.x) * position + motion.x * moveTime,
            origin.y + (to.y - origin.y) * position + motion.y * moveTime,
            w, h, h / w, corners, alpha.coerceIn(0f, 1f), angle,
        )
    }

    fun shade(seconds: Float, from: WindowSample): Float {
        if (deckLaunch) return center(seconds).coerceIn(0f, 1f)
        val target = if (opening) 1f else 0f
        if (seconds >= duration) return target
        return background.position(seconds, from.blur, target, from.blurVelocity).coerceIn(0f, 1f)
    }

    private fun amount(spring: SpringMotion, t: Float): Float {
        val progress = if (t >= duration) 1f else spring.progress(t)
        return if (opening) progress else 1f - progress
    }

    private companion object {
        val openRotation = SpringMotion(1.1, .30)
        val closeRotation = SpringMotion(.82, .50)
    }
}

/** Preserve the order in which the user encountered the cards across consecutive gestures. */
internal class SwitchHistory {
    private var order = emptyList<Int>()
    private var current = -1
    private var lastSwitch = 0L

    fun begin(ids: List<Int>, fromHome: Boolean, now: Long) {
        val source = if (fromHome) -1 else ids.firstOrNull() ?: -1
        val continuing = source >= 0 && source == current && now - lastSwitch < 5500L
        order = if (continuing) order.filter { it in ids } + ids.filterNot { it in order } else ids
        current = source
    }

    fun offset(taskId: Int) = order.indexOf(taskId) - order.indexOf(current)

    fun neighbor(rightward: Boolean): Int? {
        val index = order.indexOf(current)
        return order.getOrNull(if (rightward) index + 1 else index - 1)
    }

    fun switched(id: Int, now: Long) {
        current = id
        lastSwitch = now
    }

    fun reset() {
        order = emptyList()
        current = -1
        lastSwitch = 0L
    }
}

/** PadGridCalculator lays out columns from the end edge, filling each column top to bottom. */
internal class PadTaskGrid(
    val width: Float,
    height: Float,
    unit: Float,
    statusBar: Int,
    navigationBar: Int,
    single: Boolean,
) {
    private val portrait = height >= width
    private val available = (height - statusBar).coerceAtLeast(1f)
    private val spacing = available * if (portrait) .048f else .036f
    val rows = if (single) 1 else 2
    val header = 42.67f * unit
    val gap = width * if (portrait) .04f else .026f
    // Size the content in the inset task bounds, then scale the full snapshot
    // about that same center. The gesture line is part of the snapshot.
    private val content = ((available * (1f - .10f - .22f) - spacing) / 2f - header)
        .coerceAtLeast(1f) * if (single) 1.1f else 1f
    val scale = (content / (height - navigationBar).coerceAtLeast(1f)).coerceAtMost(1f)
    val cardWidth = width * scale
    val cardHeight = height * scale
    private val overhang = (cardHeight - content) / 2f
    val rowGap = (spacing - 2f * overhang).coerceAtLeast(0f)
    val top = (statusBar + available * (if (single) .268f else .10f) - overhang).coerceAtLeast(0f)
    val bottom = (height - top - rows * (header + cardHeight) - (rows - 1) * rowGap).coerceAtLeast(0f)
    val start = if (single) (width - cardWidth) / 2 else width * if (portrait) .053f else .031f
    val end = if (single) start else width * if (portrait) .053f else .034f
    val radius = 20f * unit

    fun left(index: Int) = width - end - cardWidth - index / rows * (cardWidth + gap)
    fun imageTop(index: Int) = top + header + index % rows * (cardHeight + header + rowGap)
}

/** Shared by the Shell leash and Compose so the card does not jump at handoff. */
internal class RecentLayout(
    style: String?, val width: Float, val height: Float, val unit: Float, buttons: Boolean = false,
    val pad: PadTaskGrid? = null,
    val tune: RecentsTune = RecentsTune.Default,
    legacyWaterfall: Boolean = false,
) {
    val iosDeck = pad == null && style == IOS_DECK_STYLE
    val stack = pad == null && (style == "stack" || iosDeck)
    val vertical = pad == null && style == "vertical"
    private val landscape = width > height
    private val wide = minOf(width, height) >= 600f * unit
    val columns = if (wide) 3 else 2
    val headerInset = if (iosDeck) iosDeckHeaderInset(width / unit) else 0f
    val headerIcon = if (iosDeck && width / unit >= 414f) 28f else IOS_DECK_ICON_SIZE_DP
    val header = pad?.header ?: ((if (iosDeck) IOS_DECK_HEADER_HEIGHT_DP + headerIcon - IOS_DECK_ICON_SIZE_DP else 37f) * unit)
    private val keyStack = buttons && stack && !iosDeck && !wide && !landscape
    val scale = when {
        pad != null -> pad.scale
        keyStack -> (.68f * tune.cardScale).coerceIn(.35f, .92f)
        vertical -> if (wide) .313f else .434f
        stack -> when {
            wide -> if (iosDeck) .65f else (.65f * tune.cardScale).coerceIn(.35f, .92f)
            landscape -> if (iosDeck) .5f else (.5f * tune.cardScaleLand).coerceIn(.30f, .88f)
            iosDeck -> IOS_DECK_CARD_SCALE
            else -> (.7f * tune.cardScale).coerceIn(.35f, .92f)
        }
        wide -> .387f
        landscape -> .48f
        else -> .544f
    }
    val cardWidth = width * scale
    val cardHeight = height * scale

    // MIUI 10 TaskStackLayoutAlgorithm.computeTaskRect keeps the header intact
    // and removes the bottom 27% of the first portrait snapshot only.
    private val firstCrop = if (legacyWaterfall && vertical && height > width) {
        cardHeight - (cardHeight * WATERFALL_HEIGHT_RATIO).toInt()
    } else 0f

    fun waterfallInset(count: Int) = if (count > 1) firstCrop else 0f

    fun previewHeight(index: Int, count: Int) =
        if (index == 0) cardHeight - waterfallInset(count) else cardHeight

    fun laneInset(index: Int, count: Int) =
        if (index >= columns && index % columns != 0) waterfallInset(count) else 0f

    fun verticalCenterY(index: Int, count: Int): Float {
        val row = index / columns
        val advance = if (row > 0) waterfallInset(count) - laneInset(index, count) else 0f
        return top(count) + row * (cardHeight + header + rowGap) - advance +
            (previewHeight(index, count) + header) / 2f
    }

    // _resolveCardGap and calcuCardOffsetY are evaluated in the unscaled
    // task list. After the group's scale the gap is 12 launcher dp per slot.
    fun dragGap(slot: Int) = 12f * unit * slot

    fun dragOffsetY(slot: Int, fraction: Float): Float {
        val progress = fraction.coerceIn(0f, 1f)
        return if (stack || vertical) (9f + 18f * slot) * progress * unit
        else 110f * progress * progress * progress * unit
    }

    val gap = (width - columns * cardWidth) / (columns + 1)
    fun gridStart(count: Int) = if (count == 1) (width - cardWidth) / 2f else gap
    val rowGap = if (wide || landscape) header * .6f else header
    fun bottom(count: Int): Float {
        if (count <= columns) return 0f
        return (cardHeight + header) * (if (landscape) .5f else .4f) + rowGap
    }

    val stride = when {
        iosDeck -> width
        stack -> cardWidth
        else -> cardWidth + 15f * unit
    }
    private val baseCenterY = height * when {
        stack && wide -> .48f
        landscape -> .45f
        iosDeck -> IOS_DECK_CENTER_Y_RATIO
        keyStack -> .485f
        stack -> .5f
        wide -> .499f
        else -> .52f
    }
    val centerY = if (pad == null && !vertical && !iosDeck) baseCenterY - tune.cardOffsetYDp * unit else baseCenterY

    private val compact = wide || landscape
    private val perspective = when {
        iosDeck && !compact -> IOS_DECK_EXP_COEFF_B
        compact -> 8f * .75714284f
        else -> 8f
    }
    private val step = when {
        iosDeck && !compact -> IOS_DECK_DEPTH_STEP
        compact -> .11f
        else -> .125f
    }
    // StackListLayoutCalculator retains the phone's .70 projection even
    // when the landscape card is drawn at .50 of the window size.
    private val perspectiveScale = if (stack && !wide) .7f else scale
    private val baseline = when {
        iosDeck && !compact -> (1f - perspectiveScale) * .5f + (IOS_DECK_EXP_TRANSLATION_DP * unit / width.coerceAtLeast(1f))
        else -> (1f - perspectiveScale) * .5f + .087064676f * (perspective / 8f)
    }
    private val origin = ln(baseline) / perspective
    // SBDeckSwitcherModifier quantizes the *preceding* card to the header's visible edge.
    private val pageBias = if (iosDeck && !compact) {
        val margin = ((headerInset + headerIcon - 25f) * unit + .1723f * width).roundToInt()
        val projected = (width - margin + IOS_DECK_EXP_TRANSLATION_DP * unit) / width.coerceAtLeast(1f)
        (ln(projected.coerceAtLeast(.001f)) / perspective - origin) / step - 1f
    } else 0f

    fun pageForIndex(index: Int, count: Int): Float {
        if (index == 0 || count <= 2 || index == count - 1) return index.toFloat()
        return index + pageBias
    }

    fun restingPage(page: Float, last: Int, direction: Float = 0f): Float {
        val bounded = page.coerceIn(0f, last.toFloat())
        if (!iosDeck) return bounded.roundToInt().toFloat()
        if (bounded == 0f || bounded == last.toFloat()) return bounded
        val lower = floor(bounded - pageBias).toInt().coerceIn(0, last)
        val a = pageForIndex(lower, last + 1)
        val b = pageForIndex((lower + 1).coerceAtMost(last), last + 1)
        if (direction < 0f || bounded == a) return a
        if (direction > 0f) return b
        return if (abs(a - bounded) < abs(b - bounded)) a else b
    }

    /** Inverse of the deck's exponential projection, with a linear tail below one point. */
    fun pageForDeckOffset(index: Int, offset: Float): Float {
        val distance = offset + width * baseline
        val depth = ln(maxOf(distance, unit) / width) / perspective + minOf(0f, distance - unit) / width
        return index + (depth - origin) / step
    }

    fun pageAfterDeckRemoval(page: Float, removed: Int, count: Int): Float {
        if (count <= 2) return 0f
        val centered = (page - pageBias).roundToInt().coerceIn(0, count - 1)
        val next = if (removed < centered) centered - 1 else centered.coerceAtMost(count - 2)
        return pageForIndex(next, count - 1)
    }

    fun pageAfterDeckRemoval(page: Float, previous: List<Int>, current: List<Int>): Float {
        if (current.size <= 1) return 0f
        val focus = (page - pageBias).roundToInt().coerceIn(previous.indices)
        val retained = current.indexOf(previous[focus])
        val next = if (retained >= 0) retained else previous.take(focus).count { it in current }
        return pageForIndex(next.coerceAtMost(current.lastIndex), current.size)
    }

    data class DeckPlacement(val shift: Float, val depth: Float)

    // SBSwipeToKillSwitcherModifier interpolates projected frames. An interior
    // page has a bias that disappears at the edge, so ranks alone cannot
    // reproduce the destination frame.
    fun deckPlacement(index: Int, page: Float, ids: List<Int>, lifts: Map<Int, Float>): DeckPlacement {
        val rank = index.toFloat()
        val startDepth = depth(rank, page, ids.size)
        val start = shift(rank, page, startDepth, ids.size)
        var position = start
        var currentDepth = startDepth
        lifts.forEach { (id, fraction) ->
            val removed = ids.indexOf(id)
            if (removed >= 0 && removed != index) {
                val nextPage = pageAfterDeckRemoval(page, removed, ids.size)
                val nextRank = if (removed < index) rank - 1f else rank
                val count = ids.size - 1
                val endDepth = depth(nextRank, nextPage, count)
                val end = shift(nextRank, nextPage, endDepth, count)
                position += (end - start) * fraction
                currentDepth += (endDepth - startDepth) * fraction
            }
        }
        return DeckPlacement(position, currentDepth)
    }

    fun top(count: Int): Float {
        val ratio = when {
            count <= columns -> .62f
            wide -> .582f
            landscape -> .506f
            else -> .56f
        }
        return (cardHeight + header) * ratio + rowGap
    }

    fun firstPage(fromHome: Boolean, count: Int): Int =
        if (fromHome || vertical || pad != null || count < 2 || (!iosDeck && tune.centerFirst)) 0 else 1

    // The stack fans out faster when pulled from its narrow, exposed edge.
    fun dragPage(start: Float, downX: Float, x: Float, lastPage: Int): Float {
        val gain = if (stack && !iosDeck) {
            (1.8f - .6f * downX / width) * (1f + .5f * exp(-2f * x / width))
        } else 1f
        val page = start + (x - downX) * gain / stride
        val bounded = page.coerceIn(0f, lastPage.toFloat())
        val excess = page - bounded
        if (excess == 0f) return page
        val amount = (abs(excess) / overscrollRange).coerceAtMost(1f)
        return bounded + sign(excess) * overscroll.transform(amount) * overscrollRange
    }

    fun depth(index: Float, page: Float, count: Int): Float {
        if (!stack) return 0f
        if (iosDeck) return if (count == 1) origin else origin + step * (page - index)
        val extra = (if (compact) .9f else .15f) * page.coerceIn(0f, 1f) *
            ((count + 1f - page) / 3f).coerceIn(0f, 1f)
        return origin + step * (page + extra - index)
    }

    fun titleAlpha(depth: Float, index: Int = 1): Float {
        if (iosDeck) return iosDeckTitleAlpha(depth, index, landscape)
        return 1f - when {
            wide -> (-depth - .17f) * 16f
            landscape -> (-depth - .2f) * 20f
            else -> (-depth - .2f) * 12f
        }.coerceIn(0f, 1f)
    }

    /** Matches StackListLayoutCalculator._getAlpha smoothstep falloff. */
    fun cardAlpha(depth: Float): Float {
        if (!stack) return 1f
        val t = 1f - ((-depth - tune.alphaThreshold) * tune.alphaRate).coerceIn(0f, 1f)
        if (t < .01f) return 0f
        if (t >= 1f) return 1f
        return t * t * (3f - 2f * t)
    }

    fun cardAlpha(index: Int, depth: Float): Float {
        if (iosDeck) return if (index == 0) 1f else 1f - ((-depth - .41f) * 8f).coerceIn(0f, 1f)
        return cardAlpha(depth)
    }

    /** Progressive card thumbnail blur synced with card depth when enabled. */
    fun cardBlurProgress(depth: Float): Float {
        if (!stack) return 0f
        if (iosDeck) {
            if (!tune.iosCardBlur) return 0f
            return ((-depth - .22f) * 3.5f).coerceIn(0f, 1f)
        }
        if (!tune.cardBlur) return 0f
        val start = (tune.alphaThreshold - .15f).coerceAtLeast(.18f)
        return ((-depth - start) * tune.alphaRate).coerceIn(0f, 1f)
    }

    /** Progressive header icon blur synced with card depth. */
    fun iconBlurDp(depth: Float): Float {
        if (!stack) return 0f
        if (iosDeck) {
            if (!tune.iosIconBlur) return 0f
            return ((-depth - .24f) * 6f).coerceIn(0f, 1f) * 4f
        }
        return ((-depth - .30f) * 8f).coerceIn(0f, 1f) * 4f
    }

    fun cardDim(depth: Float): Float =
        tune.dimMax * ((-depth - tune.dimThreshold) * tune.dimRate).coerceIn(0f, 1f)

    /** Matches StackListLayoutCalculator._getShadowAlpha. */
    fun shadowAlpha(depth: Float, highLevel: Boolean = true): Float {
        if (!stack) return 0f
        val threshold = if (tune.customShadowThreshold) tune.shadowThreshold else if (highLevel) .15f else .23f
        val value = 1f - ((-depth - threshold) * tune.shadowRate).coerceIn(0f, 1f)
        return if (value < .01f) 0f else value
    }

    fun magnification(depth: Float) =
        if (iosDeck) iosDeckMagnification(depth) else (1f + depth * tune.cardScaleDelta).coerceAtLeast(.1f)

    fun shift(index: Float, page: Float, depth: Float, count: Int = 2): Float {
        if (!stack) return (page - index) * stride
        if (iosDeck && count == 1) return page * cardWidth * magnification(depth)
        return (exp(depth * perspective) - baseline) * width * magnification(depth)
    }

    private fun deckHalfExtent(scale: Float): Float {
        val shadow = when {
            iosDeck -> 2.8f * IOS_DECK_SHADOW_RADIUS_DP
            stack -> 18f
            else -> 0f
        }
        return (cardWidth * .5f + shadow * unit) * scale
    }

    /** SBDeckSwitcherModifier tests the scaled frame plus the shadow before the Home offset. */
    fun deckCardVisible(shift: Float, scale: Float, opacity: Float): Boolean =
        opacity > .01f && abs(shift) < width * .5f + deckHalfExtent(scale)

    /** SBHomeToDeckSwitcherModifier leaves room for the leading card's complete shadow. */
    fun deckExitDistance(page: Float, count: Int): Float {
        for (index in (page.toInt() - 2).coerceAtLeast(0) until count) {
            val rank = index.toFloat()
            val depth = depth(rank, page, count)
            val scale = magnification(depth)
            val offset = shift(rank, page, depth, count)
            if (deckCardVisible(offset, scale, cardAlpha(index, depth))) {
                return width * .5f + offset + deckHalfExtent(scale)
            }
        }
        return width
    }

    companion object {
        const val WATERFALL_HEIGHT_RATIO = .73f
        const val FILL_DAMPING = .85f
        const val FILL_STIFFNESS = 246.74f // (2 * PI / 0.40)^2
        const val VERTICAL_ENTER_DAMPING = .86f
        const val VERTICAL_ENTER_STIFFNESS = 322.27f // (2 * PI / 0.35)^2
        private const val overscrollRange = 7f / 3f
        private val overscroll = CubicBezierEasing(.2f, .175f, .25f, .3f)
    }
}

/** Predict the free fling, snap its endpoint, then fit the decay to that endpoint. */
internal class RecentFling(
    layout: RecentLayout,
    private val start: Float,
    pixelsPerSecond: Float,
    lastPage: Int,
    direction: Float = pixelsPerSecond,
) {
    private val deck = if (layout.iosDeck) IosDeckFling(layout, start, pixelsPerSecond, lastPage, direction) else null
    private val speed = if (layout.stack && !layout.iosDeck) pixelsPerSecond * 2f else pixelsPerSecond
    private val minimumSpeed = 45f
    private val free = !layout.iosDeck && layout.tune.freeScroll
    private val decelerate = abs(speed) >= (if (free) 240f else 1000f) && start in 0f..lastPage.toFloat()
    private val projection = if (decelerate) (speed - sign(speed) * minimumSpeed) / 4.2f else 0f
    val target = deck?.target ?: if (free) {
        (start + projection / layout.stride).coerceIn(0f, lastPage.toFloat())
    } else {
        layout.restingPage(start + projection / layout.stride, lastPage)
    }
    val velocity = speed / layout.stride
    private val travel = (target - start) * layout.stride
    private val rate = if (travel * speed > 0f && decelerate) (abs(speed) - minimumSpeed) / abs(travel) else 0f
    val duration = deck?.duration ?: if (rate > 0f) ln(abs(speed) / minimumSpeed) / rate else 0f

    fun position(seconds: Float): Float {
        if (deck != null) return deck.position(seconds)
        if (seconds >= duration) return target
        return start + velocity * (1f - exp(-rate * seconds)) / rate
    }
}

/** GestureTouchEventTracker moves its pivot through a 444 px cubic range.
 * The follower closes one quarter of the remaining distance every 16 ms.
 * Keep the coordinates physical, as the original converts each threshold
 * and coordinate by the same display density.
 */
internal class GestureTail {
    // Match GestureTouchEventTracker's quadratic fit over the last 100 ms
    // of MOVE samples. A stationary UP is not another movement sample.
    private val tracker = VelocityTracker()
    fun velocity() = tracker.calculateVelocity()

    private var pivotX = 0f
    private var pivotY = 0f
    private var x = 0f
    private var y = 0f
    var nextSample = 0L
        private set
    // Internally Y grows upward. checkAxisGap uses positive screen Y.
    val verticalGap get() = y - pivotY
    val pullingDown get() = verticalGap > GAP

    fun reset(time: Long) {
        tracker.resetTracking()
        pivotX = 0f
        pivotY = 0f
        x = 0f
        y = 0f
        nextSample = time + 16L
    }

    fun move(time: Long, dx: Float, screenY: Float, height: Int, follow: Boolean = true) {
        if (follow) advance(time - 1)
        tracker.addPosition(time, Offset(dx, screenY))
        updatePivot(dx, screenY, height)
    }

    fun updatePivot(dx: Float, screenY: Float, height: Int) {
        pivotX = dx * .5f
        val remaining = (screenY / height.coerceAtLeast(1)).coerceIn(0f, 1f)
        pivotY = 444f * (1f - remaining * remaining * remaining)
    }

    fun advance(time: Long) {
        if (time < nextSample) return
        val ticks = (time - nextSample) / 16L + 1L
        val step = if (ticks == 1L) .25f else 1f - Math.pow(.75, ticks.toDouble()).toFloat()
        x += (pivotX - x) * step
        y += (pivotY - y) * step
        nextSample += ticks * 16L
    }

    fun settled(): Boolean {
        val dx = pivotX - x
        return dx * dx + verticalGap * verticalGap < GAP * GAP
    }

    /** _actionUpHomeHold uses the signed pivot-to-tail gap for a downward
     * flick. A short reversal can have a high velocity and still be normal. */
    fun releaseToOverview(distance: Float, safeArea: Float, upSpeed: Float, sideSpeed: Float, tablet: Boolean): Boolean {
        if (distance < safeArea || pullingDown) return false
        val fastUp = verticalGap < -GAP && upSpeed > abs(sideSpeed) * (if (tablet) .3f else .8f) &&
            upSpeed * upSpeed + sideSpeed * sideSpeed > 500f * 500f
        return !fastUp
    }

    private companion object {
        const val GAP = 25f
    }
}
