package com.miui.home.recents

import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt

internal const val IOS_TRANSITION_ICON_ROUNDING = 0.26f

internal const val IOS_CRITICALLY_DAMPED_DAMPING = 1.0
internal const val IOS_CRITICALLY_DAMPED_RESPONSE = 0.336

internal const val IOS_CLOSE_LAYOUT_DAMPING = 1.1
internal const val IOS_CLOSE_SCALE_DAMPING = 0.84
internal const val IOS_CLOSE_SCALE_RESPONSE = 0.55

internal const val IOS_OVERVIEW_DAMPING = 0.94
internal const val IOS_OVERVIEW_RESPONSE = 0.531

internal const val IOS_BACKDROP_BLUR_DAMPING = .776
internal const val IOS_BACKDROP_BLUR_RESPONSE = .574
internal const val IOS_HOME_SCALE_DAMPING = .88
internal const val IOS_HOME_SCALE_RESPONSE = .70
internal const val IOS_TRACKING_DAMPING = 0.86
internal const val IOS_TRACKING_RESPONSE = 0.15

internal const val IOS_SWITCHER_DIMMING_ALPHA = 0.25f

internal const val IOS_DECK_STYLE = "ios_deck"
internal const val IOS_DECK_CARD_SCALE = 0.70f
internal const val IOS_DECK_CENTER_Y_RATIO = 0.49f
internal const val IOS_DECK_DEPTH_STEP = 0.123f
internal const val IOS_DECK_EXP_COEFF_B = 8.5f
internal const val IOS_DECK_EXP_TRANSLATION_DP = 28f
internal const val IOS_DECK_MAGNIFICATION_SLOPE = 0.12f

internal const val IOS_DECK_ICON_SIZE_DP = 26f
internal const val IOS_DECK_ICON_LABEL_GAP_DP = 8f
internal const val IOS_DECK_HEADER_SNAPSHOT_GAP_DP = 8f
internal const val IOS_DECK_HEADER_HEIGHT_DP = IOS_DECK_ICON_SIZE_DP + 2f * IOS_DECK_HEADER_SNAPSHOT_GAP_DP
internal const val IOS_DECK_COPLANAR_GAP_DP = 24f
internal const val IOS_DECK_HOME_RESPONSE = .378f
internal const val IOS_DECK_SHADOW_RADIUS_DP = 30f
internal const val IOS_DECK_TOUCHED_SHADOW_RADIUS_DP = 50f
internal const val IOS_DECK_SHADOW_ALPHA = 0.18f
internal const val IOS_DECK_TOUCHED_SHADOW_ALPHA = 0.22f
internal const val IOS_DECK_TOUCHED_SCALE = 1.03f
internal const val IOS_DECK_KILL_STIFFNESS = 631.65f
internal const val IOS_DECK_TOUCH_DAMPING = 0.975f
internal const val IOS_DECK_TOUCH_STIFFNESS = 322.3f
internal const val IOS_DECK_DECELERATION = .993f

/** BSUIConstrainValueWithRubberBand uses the same interval interpolator in both directions. */
internal fun iosRubberBand(distance: Float, range: Float): Float {
    if (range <= 0f || distance <= 0f) return 0f
    return range * (1f - 1f / (1f + distance * .55f / range))
}

internal fun iosHomeGestureScale(distance: Float): Float = 1f - iosRubberBand(2f * distance.coerceAtLeast(0f), .145f)

internal fun iosGestureCardScale(fraction: Float, fromHome: Boolean): Float {
    val minimum = if (fromHome) IOS_DECK_CARD_SCALE else .4f
    val offset = if (fromHome) IOS_DECK_CENTER_Y_RATIO - .5f else -.2f
    val linear = (1f - fraction.coerceAtLeast(0f) / (.5f - offset)).coerceAtLeast(0f)
    return when {
        linear < minimum -> {
            val range = if (fromHome) (1f - minimum) * .5f else minimum
            minimum - iosRubberBand(minimum - linear, range)
        }
        fromHome && linear > .88f -> .88f + iosRubberBand(linear - .88f, .06f)
        else -> linear
    }
}

internal fun iosGestureCardCenter(fraction: Float, fromHome: Boolean): Float {
    val offset = if (fromHome) IOS_DECK_CENTER_Y_RATIO - .5f else -.2f
    return .5f + offset * fraction / (.5f - offset)
}

internal fun iosDeckHeaderOpacity(depth: Float): Float =
    1f - ((-depth - .285f) * 4.5f).coerceIn(0f, 1f)

internal fun iosDeckDimming(index: Int, depth: Float): Float =
    if (index == 0) 0f else (-depth - .152f).coerceIn(0f, 1f)

internal fun iosDeckHeaderInset(widthDp: Float) = when {
    widthDp >= 418f -> 36f
    widthDp >= 400f -> 24f
    widthDp >= 388f -> 32f
    else -> 31f
}

internal fun iosCloseLayoutResponse(relativeY: Double): Double = 0.425 - 0.05 * relativeY.coerceIn(0.0, 1.0)
internal fun iosClosePositionDamping(relativeY: Double): Double = 0.80 + 0.06 * relativeY.coerceIn(0.0, 1.0)
internal fun iosClosePositionResponse(relativeY: Double): Double = 0.45 + 0.10 * relativeY.coerceIn(0.0, 1.0)

internal fun iosDeckMagnification(depth: Float): Float =
    (1f + depth * IOS_DECK_MAGNIFICATION_SLOPE).coerceAtLeast(0.45f)

internal fun iosDeckTitleAlpha(depth: Float, index: Int, landscape: Boolean = false): Float {
    val negativeDepth = -depth
    val fadeBack = if (index == 0) 1f else 1f - ((negativeDepth - 0.16f) * 8f).coerceIn(0f, 1f)
    val frontOffset = if (landscape) 0.015f else 0.023f
    val frontSlope = if (landscape) 75f else 40f
    val fadeFront = (frontSlope * (negativeDepth - frontOffset)).coerceIn(0f, 1f)
    return (fadeBack * fadeFront).coerceIn(0f, 1f)
}

/** SBHomeGestureSwitcherModifier, startingEnvironmentMode = switcher. */
internal class IosDeckHome(
    private val layout: RecentLayout,
    page: Float,
    count: Int,
    private val direction: Float,
    downX: Float,
    radius: Float,
) {
    private val width = layout.width.coerceAtLeast(1f)
    private val center = width * .5f
    private val touchOffset = downX - center
    private val switcherDistance = (layout.height * (1f - layout.scale) * .5f + layout.height * .5f - layout.centerY)
        .coerceAtLeast(1f)
    private val remaining = (.7f * layout.height - switcherDistance).coerceAtLeast(1f)
    private val stride = width + IOS_DECK_COPLANAR_GAP_DP * layout.unit
    private val tracking = SpringMotion(1.2, .14)
    private val coplanar = SpringMotion(IOS_TRACKING_DAMPING, IOS_TRACKING_RESPONSE)
    private val flyOut = SpringMotion(.845, .30)
    private val blurOut = SpringMotion(.95, .45)
    private val title = SpringMotion(1.0, .15)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private var dx = 0f
    private var up = 0f
    private var spreadAt: Float? = null
    private var titleVelocity = 0f
    private var blurVelocity = 0f
    private var releaseBlur = -1f
    private var releaseBlurVelocity = 0f
    var headerAlpha by mutableFloatStateOf(1f)
        private set
    var blurProgress by mutableFloatStateOf(0f)
        private set
    var stacked by mutableFloatStateOf(1f)
        private set
    var destinationHome: Boolean? = null
        private set

    internal class Card(val index: Int, val origin: WindowPose) {
        var sample = WindowSample(origin, 1f)
        var pose by mutableStateOf(origin)
    }

    // Use the presentation frames at gesture acquisition. A snap or fling can still be running.
    private val initial = buildList {
        val first = (page.toInt() - 2).coerceAtLeast(0)
        for (index in first..minOf(page.toInt() + 5, count - 1)) {
            val depth = layout.depth(index.toFloat(), page, count)
            val shift = layout.shift(index.toFloat(), page, depth, count)
            val scale = layout.magnification(depth)
            val opacity = layout.cardAlpha(index, depth)
            val cardW = (layout.cardWidth * scale).coerceAtLeast(1f)
            val cardH = (layout.cardHeight * scale).coerceAtLeast(1f)
            val rounding = radius * scale / hypot(cardW, cardH)
            add(Card(index, WindowPose(center + direction * shift, layout.centerY, cardW, cardH,
                cardH / cardW, rounding, opacity)))
        }
    }
    // SBDeckSwitcherPanGestureWorkspaceTransaction hit-tests the center, frontmost card first.
    val selected = initial.firstOrNull { abs(it.origin.x - center) <= it.origin.width * .5f }
        ?: initial.minByOrNull { abs(it.origin.x - center) }
    // The coplanar layout needs at least one neighbor per side, even if the deck hid it.
    val cards = initial.filter { card ->
        val pose = card.origin
        selected != null && (abs(card.index - selected.index) <= 1 ||
            layout.deckCardVisible(pose.x - center, pose.width / layout.cardWidth, pose.alpha))
    }

    fun move(horizontal: Float, distance: Float) {
        dx = horizontal
        up = distance.coerceAtLeast(0f)
        if (spreadAt == null && stackedProgress() <= 0f) spreadAt = up
        changes.trySend(Unit)
    }

    // Once the cards have separated, reversing direction must not re-stack them mid-gesture.
    private fun stackedProgress(): Float {
        if (spreadAt != null) return 0f
        val vertical = 1f - up / (.75f * switcherDistance)
        val horizontal = 1f - abs(dx) / (.25f * width)
        return vertical.coerceAtLeast(0f) * horizontal.coerceAtLeast(0f)
    }

    /** SBHomeGestureSettings measures the velocity gates in millimeters per second. */
    fun release(speedX: Float, speedUp: Float, pixelsPerMm: Float): Boolean {
        val vertical = speedUp > 51f * pixelsPerMm && speedUp > abs(speedX) * .5f
        val commit = up >= 10f * pixelsPerMm &&
            (up >= .6f * layout.height || speedUp > 204f * pixelsPerMm || vertical)
        destinationHome = commit
        changes.trySend(Unit)
        return commit
    }

    fun cancel() {
        if (destinationHome == null) destinationHome = false
        changes.trySend(Unit)
    }

    fun hasInput() = changes.tryReceive().isSuccess
    suspend fun awaitInput() = changes.receive()

    // _rubberbandedTranslationForAdjacentCards caps the last 100 points with a parabola.
    private fun adjacentTravel(): Float {
        val triggered = (spreadAt ?: return up) + switcherDistance
        val interval = 100f * layout.unit
        val threshold = (triggered + interval).coerceIn(.5f * layout.height, .7f * layout.height)
        val travel = up + switcherDistance
        val pivot = maxOf(triggered, threshold - interval)
        val range = threshold - pivot
        if (range <= 0f || travel <= pivot) return up
        val extra = minOf(travel - pivot, range)
        val amount = (1f - abs(dx) / (.25f * width)).coerceIn(0f, 1f)
        return up - amount * (travel - pivot - extra + extra * extra / range)
    }

    private fun cardScale(distance: Float): Float {
        val proposed = layout.scale * (1f - distance / remaining).coerceAtLeast(0f)
        return if (proposed < .4f) .4f - iosRubberBand(.4f - proposed, .4f) else proposed
    }

    private fun trackingPose(card: Card, active: Card, stacked: Float, travel: Float): WindowPose {
        val distance = if (card === active) up else travel
        val progress = distance / remaining
        val size = cardScale(distance)
        val cardW = width * size
        val x = center + direction * (active.index - card.index) * stride * cardScale(travel)
        val offset = dx + touchOffset * (layout.scale - size)
        val origin = card.origin
        val w = cardW + (origin.width - cardW) * stacked
        return origin.copy(
            x = x + (origin.x - x) * stacked + offset,
            y = layout.centerY - .2f * layout.height * progress,
            width = w, height = w * origin.ratio,
        )
    }

    fun advance(seconds: Float) {
        val active = selected ?: return
        val restoring = destinationHome == false
        val target = if (restoring) 1f else 0f
        val next = title.position(seconds, headerAlpha, target, titleVelocity)
        titleVelocity = title.velocity(seconds, headerAlpha, target, titleVelocity)
        headerAlpha = next.coerceIn(0f, 1f)
        stacked = if (restoring) maxOf(headerAlpha, stacked) else stackedProgress()
        val progress = if (restoring) 0f else (up / remaining).coerceIn(0f, 1f)
        val blur = tracking.position(seconds, blurProgress, progress, blurVelocity)
        blurVelocity = tracking.velocity(seconds, blurProgress, progress, blurVelocity)
        blurProgress = blur.coerceIn(0f, 1f)
        val travel = adjacentTravel()
        for (card in cards) {
            val spring = when {
                restoring -> flyOut
                stacked > 0f -> tracking
                else -> coplanar
            }
            val aim = if (restoring) card.origin else trackingPose(card, active, stacked, travel)
            card.sample = spring.follow(seconds, card.sample, aim)
            card.pose = card.sample.pose
        }
    }

    fun flyOutNeighbors(seconds: Float) {
        val active = selected ?: return
        if (releaseBlur < 0f) {
            releaseBlur = blurProgress
            releaseBlurVelocity = blurVelocity
        }
        blurProgress = blurOut.position(seconds, releaseBlur, 1f, releaseBlurVelocity).coerceIn(0f, 1f)
        stacked = 0f
        headerAlpha = (1f - title.progress(seconds)).coerceIn(0f, headerAlpha)
        val index = active.index
        for (card in cards) {
            if (card.index == index) continue
            val side = direction * (index - card.index)
            val endX = center + side * stride
            val start = card.sample.pose
            card.pose = start.copy(x = flyOut.position(seconds, start.x, endX, card.sample.velocity.x))
        }
    }
}

/**
 * SBDeckSwitcherModifier tracks a point on the foremost card under the finger.
 * Coordinates here increase towards older tasks, including in a mirrored layout.
 */
internal class IosDeckDrag(
    private val layout: RecentLayout,
    private val last: Int,
    private val start: Float,
    downX: Float,
    firstX: Float,
    timeMillis: Long,
) {
    private val maxPage = last.coerceAtLeast(0)
    private val width = layout.width.coerceAtLeast(1f)
    private val count = maxPage + 1
    private val originX = downX + (firstX - downX).coerceIn(-10f * layout.unit.coerceAtLeast(.01f), 10f * layout.unit.coerceAtLeast(.01f))
    private val initialOffset = rubberBand(start + (firstX - originX) / width)
    private var index = frontCard(start, firstX)
    private var anchorX = originX
    private var anchorPage = start
    private var anchorInput = initialOffset
    private var previousPage = start
    private var sampleTime = timeMillis
    private var samplePage = start
    private var previousTime = timeMillis
    private var previousOffset = start
    var direction = 0f
        private set

    private fun rubberBand(page: Float): Float {
        val bound = page.coerceIn(0f, maxPage.toFloat())
        val excess = page - bound
        return if (excess == 0f) page else bound + sign(excess) * iosRubberBand(abs(excess), 1f)
    }

    private fun frontCard(page: Float, x: Float): Int {
        // Only the visible part of the deck participates in hit testing.
        for (rank in (page.toInt() - 1).coerceAtLeast(0) until maxPage) {
            val depth = layout.depth(rank.toFloat(), page, count)
            if (layout.cardAlpha(rank, depth) == 0f) break
            val center = width * .5f + layout.shift(rank.toFloat(), page, depth)
            if (center - layout.cardWidth * layout.magnification(depth) * .5f < x) return rank
        }
        return maxPage
    }

    private fun adjustedPage(input: Float): Float {
        if (maxPage == 0) return start + input - initialOffset
        val rank = index.toFloat()
        val depth = layout.depth(rank, anchorPage, count)
        val offset = layout.shift(rank, anchorPage, depth) / layout.magnification(depth)
        // Scrolling uses an additive scale adjustment. Rendering multiplies the two scales.
        val scale = (layout.scale + IOS_DECK_MAGNIFICATION_SLOPE * depth).coerceAtLeast(0.01f)
        val anchor = (anchorX - width * .5f - offset) / scale
        val delta = input - anchorInput
        val scaleDelta = (layout.depth(rank, anchorPage + delta, count) - depth) * IOS_DECK_MAGNIFICATION_SLOPE
        return layout.pageForDeckOffset(index, offset + width * delta - anchor * scaleDelta)
    }

    fun move(x: Float, timeMillis: Long): Float {
        val input = rubberBand(start + (x - originX) / width)
        val page = adjustedPage(input)
        val front = frontCard(previousPage, x)
        if (front < index) {
            // Rebase both sides of the mapping at the crossing, preserving this frame's output.
            index = front
            anchorX = x
            anchorPage = page
            anchorInput = input
        }
        if (page != previousPage) {
            direction = sign(page - previousPage)
            previousPage = page
            // SBAppSwitcherScrollView samples the adjusted content offset, in points per ms.
            val elapsed = timeMillis - sampleTime
            if (elapsed > 9L) {
                previousTime = sampleTime
                previousOffset = samplePage
                samplePage = page
                sampleTime = timeMillis
            }
        }
        return page
    }

    fun releaseSpeed(fingerSpeed: Float, timeMillis: Long): Float {
        if (fingerSpeed == 0f || timeMillis - sampleTime > 200L) return 0f
        val elapsed = timeMillis - sampleTime
        val adjusted = when {
            elapsed > 9L -> (previousPage - samplePage) * width * 1000f / elapsed
            timeMillis - previousTime > 9L -> (previousPage - previousOffset) * width * 1000f / (timeMillis - previousTime)
            else -> fingerSpeed
        }
        return if (adjusted * fingerSpeed > 0f) adjusted else fingerSpeed
    }
}

/** UIScrollView projects the free glide, asks the deck for a stop, then fits the glide to it. */
internal class IosDeckFling(
    layout: RecentLayout,
    private val start: Float,
    speed: Float,
    last: Int,
    direction: Float,
) {
    private val maxPage = last.coerceAtLeast(0)
    private val width = layout.width.coerceAtLeast(1f)
    private val unit = layout.unit.coerceAtLeast(.01f)
    private val minimumSpeed = 10f * unit
    private val velocity = sign(speed) * (abs(speed) - minimumSpeed).coerceAtLeast(0f)
    private val projected = start + velocity / (decay * width)
    private val outside = start !in 0f..maxPage.toFloat()
    val target = if (outside) start.coerceIn(0f, maxPage.toFloat()) else layout.restingPage(projected, maxPage, direction)
    private val travel = (target - start) * width
    private val hitsEdge = projected !in 0f..maxPage.toFloat() && !outside
    private val rate = when {
        outside || hitsEdge -> decay
        travel * velocity > 0f && abs(velocity) > abs(travel) * decay -> velocity / travel
        abs(travel) * decay < 250f * unit -> shortDecay
        else -> decay
    }
    private val hitTime = if (hitsEdge && velocity != 0f) -ln((1f - travel * decay / velocity).coerceAtLeast(.0001f)) / decay else 0f
    private val edgeVelocity = (if (outside) speed else speed - travel * decay).coerceIn(-3000f * unit, 3000f * unit)
    val duration = when {
        outside || hitsEdge -> hitTime + .65f
        else -> ln(1f + rate * abs(travel) / minimumSpeed) / rate
    }

    fun position(seconds: Float): Float {
        if (!seconds.isFinite() || seconds <= 0f) return start
        if (seconds >= duration) return target
        if (seconds < hitTime) return start + velocity * (1f - exp(-decay * seconds)) / (decay * width)
        if (!outside && !hitsEdge) return target - travel * exp(-rate * seconds) / width
        val elapsed = seconds - hitTime
        val distance = if (outside) -travel else 0f
        val carry = edgeVelocity * (1f - exp(-decay * elapsed)) / decay
        return target + (distance + carry) * exp(-10.05f * elapsed) / width
    }

    private companion object {
        val decay = -1000f * ln(IOS_DECK_DECELERATION)
        val shortDecay = -1000f * ln(.985f)
    }
}

/** The vertical scroll view pages over the whole snapshot plus the gap above it. */
internal fun iosDeckDismisses(up: Float, upSpeed: Float, travel: Float, point: Float): Boolean {
    if (up >= travel) return true
    if (up < 62f * point) return false
    val threshold = 300f * point
    return upSpeed > threshold || upSpeed >= -threshold && up >= travel * .5f
}

/** Recover finger travel before applying resistance to a regrabbed spring. */
internal fun iosRubberBandTravel(offset: Float, range: Float): Float {
    if (range <= 0f || offset <= 0f) return 0f
    return offset / (.55f * (1f - offset / range)).coerceAtLeast(.0001f)
}

internal fun iosDeckPagingSpring(widthDp: Float): SpringSpec<Float> {
    val width = widthDp.coerceIn(0f, 1024f)
    val pull = .000359090909f - width * .000000184659091f
    val friction = .966818182f + width * .00000994318182f
    val stiffness = pull * sqrt(friction) * 1_000_000f
    return spring(-500f * ln(friction) / sqrt(stiffness), stiffness)
}

private val setFreeformBackdropEffect by lazy {
    runCatching {
        RenderNode::class.java.getMethod("setBackdropRenderEffect", RenderEffect::class.java)
    }.getOrNull()
}

private const val FREEFORM_COLOR_CONTROLS = """
    uniform shader backdrop;
    half4 main(float2 position) {
        half4 sampleColor = backdrop.eval(position);
        half3 rgb = sampleColor.rgb / max(sampleColor.a, 0.001);
        rgb = sqrt(mix(rgb * rgb, half3(1.0), 0.105));
        rgb = (rgb - 0.5) * 1.24 + 0.5;
        half luma = dot(rgb, half3(0.2126, 0.7152, 0.0722));
        rgb = saturate(mix(half3(luma), rgb, 2.4));
        half3 light = saturate(rgb + (2.0 * 173.0 / 255.0 - 1.0));
        return half4(mix(rgb, light, 0.2) * sampleColor.a, sampleColor.a);
    }
"""

private val freeformBackdropColors by lazy {
    RenderEffect.createRuntimeShaderEffect(RuntimeShader(FREEFORM_COLOR_CONTROLS), "backdrop")
}

// HWUI samples earlier cards inside the existing continuous clip. Keep the
// foreground preview and its privacy treatment outside this cached node.
internal fun Modifier.iosFreeformBackdrop(): Modifier = drawWithCache {
    val node = setFreeformBackdropEffect?.let { setter ->
        runCatching {
            val radius = 24.dp.toPx()
            val blur = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
            val effect = RenderEffect.createChainEffect(freeformBackdropColors, blur)
            RenderNode("FreeformBackdrop").apply {
                setPosition(0, 0, size.width.roundToInt(), size.height.roundToInt())
                setter.invoke(this, effect)
                beginRecording()
                endRecording()
            }
        }.getOrNull()
    }
    onDrawBehind {
        val canvas = drawContext.canvas.nativeCanvas
        if (node != null && canvas.isHardwareAccelerated) canvas.drawRenderNode(node)
        else drawRect(Color(0x4DA9A9A9))
    }
}
