package com.miui.home.recents

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.Choreographer
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.animation.doOnEnd
import com.miui.home.HomeHaptics
import com.miui.home.home
import com.miui.home.ui.FactoryArt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sign

// Matches stock HyperOS 4 (8.01.03.1675) GestureBackArrowView rubber-band follow (max 20 dp, scale 80 dp).
internal fun sidebarRubberBand(deltaPx: Float, density: Float): Float {
    if (deltaPx == 0f || density <= 0f) return 0f
    val maxOffset = 20f * density
    val scale = 80f * density
    return sign(deltaPx) * maxOffset * (1f - exp(-abs(deltaPx) / scale))
}

internal data class SidebarTileMetrics(val sizePx: Float, val gapPx: Float, val radiusPx: Float)

// Matches stock HyperOS 4 (8.01.03.1675) sidebar_icon_renderer: 3 stacked 9 dp rounded squares
// (radius 3 dp, gap 6 dp) scaled by iconScale and clamped to 85% of the morphing capsule height.
internal fun sidebarTileMetrics(capsuleHeightPx: Float, iconScale: Float, density: Float): SidebarTileMetrics {
    if (capsuleHeightPx <= 0f || iconScale <= 0f || density <= 0f) return SidebarTileMetrics(0f, 0f, 0f)
    val baseSize = 9f * density * iconScale
    val baseGap = 6f * density * iconScale
    val baseRadius = 3f * density * iconScale
    val total = 3f * baseSize + 2f * baseGap
    val maxTotal = capsuleHeightPx * 0.85f
    val fit = if (total > maxTotal && total > 0f) maxTotal / total else 1f
    return SidebarTileMetrics(baseSize * fit, baseGap * fit, baseRadius * fit)
}

/** Unbounded scalar spring reusing TransitionMotion's exact analytical SpringMotion. */
internal class ScalarSpring(
    initial: Float,
    private val min: Float = -Float.MAX_VALUE,
    private val max: Float = Float.MAX_VALUE,
    private val epsilon: Float = 0.002f,
) {
    var position = initial
        private set
    var velocity = 0f
        private set
    private var target = initial
    private var spring: SpringMotion? = null
    val settled get() = position == target && velocity == 0f

    fun snap(value: Float) {
        val clamped = value.coerceIn(min, max)
        position = clamped
        target = clamped
        velocity = 0f
        spring = null
    }

    fun aim(value: Float, motion: SpringMotion) {
        target = value.coerceIn(min, max)
        spring = motion
    }

    fun advance(seconds: Float) {
        val motion = spring ?: return
        if (seconds <= 0f || settled) return
        val next = motion.position(seconds, position, target, velocity)
        val speed = motion.velocity(seconds, position, target, velocity)
        if (abs(next - target) < epsilon && abs(speed) < epsilon * 20f) {
            position = target
            velocity = 0f
        } else {
            position = next.coerceIn(min, max)
            velocity = if (position == next) speed else 0f
        }
    }
}

// Mirrors HyperOS 4 (8.01.03.1675) AbstractSidebarSplitEffect::run_abstract_sidebar_anim_target.
internal class SidebarSplitAnimator {
    private val widthSpring = ScalarSpring(START_WIDTH_DP, min = 8f, epsilon = 0.05f)
    private val heightSpring = ScalarSpring(START_HEIGHT_DP, min = 8f, epsilon = 0.05f)
    private val radiusSpring = ScalarSpring(START_RADIUS_DP, min = 0f, epsilon = 0.05f)
    private val sidebarIconScaleSpring = ScalarSpring(0.3f, min = 0f, epsilon = 0.002f)
    private val arrowIconScaleSpring = ScalarSpring(1f, min = 0f, epsilon = 0.002f)
    private val splitSpring = ScalarSpring(0f, min = 0f, max = 1.25f, epsilon = 0.002f)
    private val teardropSpring = ScalarSpring(1f, min = 0f, max = 1.25f, epsilon = 0.002f)
    private val bridgeSpring = ScalarSpring(1f, min = 0f, max = 1.25f, epsilon = 0.002f)
    private val followXSpring = ScalarSpring(0f, epsilon = 0.1f)
    private val followYSpring = ScalarSpring(0f, epsilon = 0.1f)

    private var iconAlphaTarget = 0f
    private var arrowAlphaTarget = 1f
    var sidebarIconAlpha = 0f
        private set
    var arrowIconAlpha = 1f
        private set
    var active = false
        private set

    val capsuleWidthDp get() = widthSpring.position
    val capsuleHeightDp get() = heightSpring.position
    val capsuleRadiusDp get() = radiusSpring.position
    val sidebarIconScale get() = sidebarIconScaleSpring.position
    val arrowIconScale get() = arrowIconScaleSpring.position
    val splitProgress get() = splitSpring.position
    val teardropFactor get() = teardropSpring.position
    val bridgeFactor get() = bridgeSpring.position
    val followX get() = followXSpring.position
    val followY get() = followYSpring.position

    val settled: Boolean
        get() = widthSpring.settled && heightSpring.settled && radiusSpring.settled &&
            sidebarIconScaleSpring.settled && arrowIconScaleSpring.settled &&
            splitSpring.settled && teardropSpring.settled && bridgeSpring.settled &&
            followXSpring.settled && followYSpring.settled &&
            sidebarIconAlpha == iconAlphaTarget && arrowIconAlpha == arrowAlphaTarget

    fun reset() {
        active = false
        widthSpring.snap(START_WIDTH_DP)
        heightSpring.snap(START_HEIGHT_DP)
        radiusSpring.snap(START_RADIUS_DP)
        sidebarIconScaleSpring.snap(0.3f)
        arrowIconScaleSpring.snap(1f)
        splitSpring.snap(0f)
        teardropSpring.snap(1f)
        bridgeSpring.snap(1f)
        followXSpring.snap(0f)
        followYSpring.snap(0f)
        sidebarIconAlpha = 0f
        iconAlphaTarget = 0f
        arrowIconAlpha = 1f
        arrowAlphaTarget = 1f
    }

    fun setSplit(split: Boolean) {
        if (active == split) return
        active = split
        if (split) {
            widthSpring.aim(SPLIT_WIDTH_DP, WIDTH_SPRING)
            heightSpring.aim(SPLIT_HEIGHT_DP, HEIGHT_SPRING)
            radiusSpring.aim(SPLIT_RADIUS_DP, RADIUS_SPRING)
            sidebarIconScaleSpring.aim(1f, ICON_SCALE_SPRING)
            arrowIconScaleSpring.aim(0.2f, ICON_SCALE_SPRING)
            splitSpring.aim(1f, SPLIT_SPRING)
            teardropSpring.aim(0f, TEARDROP_SPLIT_SPRING)
            bridgeSpring.aim(0f, BRIDGE_SPRING)
            iconAlphaTarget = 1f
            arrowAlphaTarget = 0f
        } else {
            widthSpring.aim(START_WIDTH_DP, WIDTH_SPRING)
            heightSpring.aim(START_HEIGHT_DP, HEIGHT_SPRING)
            radiusSpring.aim(START_RADIUS_DP, RADIUS_SPRING)
            sidebarIconScaleSpring.aim(0.3f, ICON_SCALE_SPRING)
            arrowIconScaleSpring.aim(1f, ICON_SCALE_SPRING)
            splitSpring.aim(0f, SPLIT_SPRING)
            teardropSpring.aim(1f, TEARDROP_MERGE_SPRING)
            bridgeSpring.aim(1f, BRIDGE_SPRING)
            followXSpring.aim(0f, FOLLOW_SPRING)
            followYSpring.aim(0f, FOLLOW_SPRING)
            iconAlphaTarget = 0f
            arrowAlphaTarget = 1f
        }
    }

    fun setFollow(xPx: Float, yPx: Float) {
        followXSpring.aim(xPx, FOLLOW_SPRING)
        followYSpring.aim(yPx, FOLLOW_SPRING)
    }

    fun advance(seconds: Float) {
        if (seconds <= 0f || settled) return
        val dt = seconds.coerceAtMost(0.05f)
        widthSpring.advance(dt)
        heightSpring.advance(dt)
        radiusSpring.advance(dt)
        sidebarIconScaleSpring.advance(dt)
        arrowIconScaleSpring.advance(dt)
        splitSpring.advance(dt)
        teardropSpring.advance(dt)
        bridgeSpring.advance(dt)
        followXSpring.advance(dt)
        followYSpring.advance(dt)
        val alphaStep = dt / ICON_ALPHA_DURATION_SEC
        sidebarIconAlpha = stepToward(sidebarIconAlpha, iconAlphaTarget, alphaStep)
        arrowIconAlpha = stepToward(arrowIconAlpha, arrowAlphaTarget, alphaStep)
    }

    private fun stepToward(current: Float, target: Float, step: Float): Float = when {
        current < target -> (current + step).coerceAtMost(target)
        current > target -> (current - step).coerceAtLeast(target)
        else -> target
    }

    companion object {
        const val START_WIDTH_DP = 30f
        const val START_HEIGHT_DP = 30f
        const val START_RADIUS_DP = 30f
        const val SPLIT_WIDTH_DP = 24f
        const val SPLIT_HEIGHT_DP = 53f
        const val SPLIT_RADIUS_DP = 8f
        private const val ICON_ALPHA_DURATION_SEC = 0.28f

        private val WIDTH_SPRING = SpringMotion(0.80, 0.58)
        private val HEIGHT_SPRING = SpringMotion(0.85, 0.40)
        private val RADIUS_SPRING = SpringMotion(0.90, 0.68)
        private val ICON_SCALE_SPRING = SpringMotion(0.80, 0.58)
        private val SPLIT_SPRING = SpringMotion(0.80, 0.58)
        private val TEARDROP_SPLIT_SPRING = SpringMotion(0.80, 0.70)
        private val TEARDROP_MERGE_SPRING = SpringMotion(0.70, 0.60)
        private val BRIDGE_SPRING = SpringMotion(0.85, 0.55)
        private val FOLLOW_SPRING = SpringMotion(0.90, 0.22)
    }
}

/** Physical edge panel used by the back gesture and edge-hold sidebar split on either side. */
internal class GestureFeedback(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val imageBounds = RectF()
    private var artwork: Pair<Bitmap, Bitmap>? = null
    private var currentArt: Pair<Bitmap, Bitmap>? = null
    private val dropWidth get() = currentArt?.first?.width?.toFloat() ?: (28f * density)
    private val dropHeight get() = currentArt?.first?.height?.toFloat() ?: (286f * density)
    private val drop = buildDroplet()
    private val outline = Path()
    private val bridge = Path()
    private val capsuleRect = RectF()
    private val tileRect = RectF()
    private val transform = Matrix()
    private val chevron = buildChevron()
    private val split = SidebarSplitAnimator()
    private val density get() = resources.displayMetrics.density
    // Wide enough for the 28 dp droplet + 14 dp split offset + 20 dp rubber-band follow + capsule.
    val panelWidth get() = (112f * density).roundToInt()
    val panelHeight get() = maxOf((288f * density).roundToInt(), artwork?.first?.height ?: 0)
    private var right = false
    private var windowLeft = 0
    private var windowTop = 0
    private var origin = 0f
    private var pull = 0f
    private var arrowAlpha = 0f
    private var dismissAlpha = 1f
    private var visibleArrow = false
    private var feedbackSent = false
    private var fade: ValueAnimator? = null
    private var retract: ValueAnimator? = null
    private var choreoActive = false
    private var lastFrameNanos = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!choreoActive) return
            val dt = if (lastFrameNanos > 0L) (frameTimeNanos - lastFrameNanos) / 1_000_000_000f else 1f / 60f
            lastFrameNanos = frameTimeNanos
            split.advance(dt)
            invalidate()
            if (split.settled) {
                choreoActive = false
                lastFrameNanos = 0L
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    val isSidebarSplit get() = split.active

    suspend fun loadArtwork() {
        artwork = withContext(Dispatchers.IO) { FactoryArt.backGesture(context) }
    }

    fun prepare(fromRight: Boolean, y: Float, displayWidth: Int, displayHeight: Int): Int {
        stop()
        right = fromRight
        currentArt = artwork
        val center = y - 20f
        val top = (center - panelHeight / 2f).roundToInt().coerceIn(0, (displayHeight - panelHeight).coerceAtLeast(0))
        windowTop = top
        windowLeft = if (fromRight) (displayWidth - panelWidth).coerceAtLeast(0) else 0
        origin = center - top
        arrowAlpha = 0f
        dismissAlpha = 1f
        pull = 0f
        visibleArrow = false
        feedbackSent = false
        split.reset()
        return top
    }

    fun stop() {
        stopChoreographer()
        retract?.removeAllListeners()
        retract?.cancel()
        retract = null
        fade?.cancel()
        fade = null
    }

    private fun startChoreographer() {
        if (choreoActive) return
        choreoActive = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopChoreographer() {
        if (!choreoActive) return
        choreoActive = false
        lastFrameNanos = 0L
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    fun show(distance: Float, ready: Boolean) {
        pull = backPull(distance / density)
        if (visibleArrow != ready) {
            visibleArrow = ready
            fade?.cancel()
            fade = ValueAnimator.ofFloat(arrowAlpha, if (ready) 1f else 0f).apply {
                interpolator = DecelerateInterpolator(1.5f)
                duration = if (ready) 100L else 50L
                addUpdateListener {
                    arrowAlpha = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            if (ready && !feedbackSent) {
                feedbackSent = true
                context.home.haptics.play(HomeHaptics.Effect.HOLD)
            }
        }
        invalidate()
    }

    fun setSidebarSplit(active: Boolean) {
        if (split.active == active) return
        split.setSplit(active)
        if (active) context.home.haptics.play(HomeHaptics.Effect.HOLD)
        startChoreographer()
        invalidate()
    }

    fun updateSidebarFollow(dxPx: Float, dyPx: Float) {
        val inwardDelta = if (right) -dxPx else dxPx
        split.setFollow(
            sidebarRubberBand(inwardDelta, density),
            sidebarRubberBand(dyPx, density),
        )
        startChoreographer()
    }

    /** Returns the capsule's screen-space bounds and corner radius for ISidebarOverlay.showSidebar. */
    fun projectedSidebarBounds(displayWidth: Int, displayHeight: Int): Pair<Rect, Int> {
        val viewWidth = if (width > 0) width.toFloat() else panelWidth.toFloat()
        val viewHeight = if (height > 0) height.toFloat() else panelHeight.toFloat()
        val (centerX, centerY, capW, capH, capR) = computeCapsule(viewWidth, viewHeight)
        val widthPx = capW.roundToInt().coerceAtLeast(1)
        val heightPx = capH.roundToInt().coerceAtLeast(1)
        val left = (windowLeft + (centerX - capW / 2f).roundToInt()).coerceIn(0, (displayWidth - widthPx).coerceAtLeast(0))
        val top = (windowTop + (centerY - capH / 2f).roundToInt()).coerceIn(0, (displayHeight - heightPx).coerceAtLeast(0))
        return Rect(left, top, left + widthPx, top + heightPx) to capR.roundToInt()
    }

    fun dismiss(remove: () -> Unit) {
        fade?.cancel()
        retract?.removeAllListeners()
        retract?.cancel()
        retract = null
        val splitting = split.active || split.splitProgress > 0.01f
        if (!splitting && pull <= 0f) return remove()
        if (splitting) {
            stopChoreographer()
            retract = ValueAnimator.ofFloat(dismissAlpha, 0f).apply {
                duration = 100L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    dismissAlpha = it.animatedValue as Float
                    invalidate()
                }
                doOnEnd { remove() }
                start()
            }
            return
        }
        retract = ValueAnimator.ofFloat(pull, 0f).apply {
            duration = 100L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pull = it.animatedValue as Float
                invalidate()
            }
            doOnEnd { remove() }
            start()
        }
    }

    private data class CapsulePose(
        val centerX: Float,
        val centerY: Float,
        val width: Float,
        val height: Float,
        val radius: Float,
    )

    private fun computeCapsule(viewWidth: Float, viewHeight: Float): CapsulePose {
        val edge = if (right) viewWidth else 0f
        val dir = if (right) -1f else 1f
        val capW = split.capsuleWidthDp * density
        val capH = split.capsuleHeightDp * density
        val capR = (split.capsuleRadiusDp * density).coerceAtMost(minOf(capW, capH) * 0.5f)
        val baseApex = dropWidth * 0.8f
        val startX = edge + dir * (baseApex * 0.5f)
        val targetX = edge + dir * (baseApex + 14f * density)
        val centerX = startX + (targetX - startX) * split.splitProgress + dir * split.followX
        val margin = capH * 0.5f + 4f * density
        val centerY = (origin + split.followY).coerceIn(margin, (viewHeight - margin).coerceAtLeast(margin))
        return CapsulePose(centerX, centerY, capW, capH, capR)
    }

    override fun onDraw(canvas: Canvas) {
        val splitting = split.active || split.splitProgress > 0.01f || split.teardropFactor < 0.99f
        if (!splitting && pull <= 0f) return
        val edge = if (right) width.toFloat() else 0f
        val direction = if (right) -1f else 1f

        if (!splitting) {
            val wide = dropWidth * pull
            val tall = dropHeight
            val background = currentArt?.first
            if (background != null) {
                val saved = canvas.save()
                canvas.translate(edge, origin)
                canvas.scale(direction, 1f)
                imageBounds.set(0f, -tall / 2f, wide, tall / 2f)
                bitmapPaint.alpha = 255
                canvas.drawBitmap(background, null, imageBounds, bitmapPaint)
                canvas.restoreToCount(saved)
            } else {
                transform.setScale(direction * wide / 76f, tall / 775f)
                transform.postTranslate(edge, origin - tall / 2f)
                drop.transform(transform, outline)
                paint.color = 0xCC000000.toInt()
                paint.style = Paint.Style.FILL
                canvas.drawPath(outline, paint)
                paint.style = Paint.Style.STROKE
                paint.color = 0x20000000
                paint.strokeWidth = 1f
                canvas.drawPath(outline, paint)
            }
            if (arrowAlpha <= 0f || pull < .1f) return
            drawChevron(canvas, edge + direction * wide / 2f, origin, 1f, arrowAlpha)
            return
        }

        val dropFactor = split.teardropFactor.coerceAtLeast(0f)
        val dropWide = dropWidth * pull * dropFactor
        val dropTall = dropHeight * (0.65f + 0.35f * dropFactor.coerceAtMost(1f))
        val pose = computeCapsule(width.toFloat(), height.toFloat())
        val layerAlpha = (0xCC * dismissAlpha.coerceIn(0f, 1f)).roundToInt()

        // Composite droplet, liquid bridge, and morphing capsule opaque inside a single
        // 80%-alpha layer so overlapping regions fuse cleanly without double-alpha seams.
        val layer = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), layerAlpha)
        paint.style = Paint.Style.FILL
        paint.color = 0xFF000000.toInt()

        if (dropWide > 0.5f) {
            transform.setScale(direction * dropWide / 76f, dropTall / 775f)
            transform.postTranslate(edge, origin - dropTall / 2f)
            drop.transform(transform, outline)
            canvas.drawPath(outline, paint)
        }

        val progress = split.splitProgress
        val bridgeStrength = split.bridgeFactor.coerceIn(0f, 1f)
        if (progress in 0.02f..0.82f && bridgeStrength > 0.02f && dropWide > 1f) {
            val startX = edge + direction * (dropWide * 0.65f)
            val endX = pose.centerX - direction * (pose.width * 0.35f)
            if ((endX - startX) * direction > 1f) {
                val pinch = ((progress - 0.02f) / 0.78f).coerceIn(0f, 1f)
                val neckHalfH = ((8f - 6.5f * pinch) * density * bridgeStrength).coerceAtLeast(1.5f * density)
                val dropHalfH = (24f * density * bridgeStrength).coerceAtLeast(neckHalfH)
                val capHalfH = (pose.height * 0.36f).coerceAtMost(20f * density).coerceAtLeast(neckHalfH)
                val midX = (startX + endX) * 0.5f
                val midY = (origin + pose.centerY) * 0.5f
                bridge.reset()
                bridge.moveTo(startX, origin - dropHalfH)
                bridge.cubicTo(midX, midY - neckHalfH, midX, midY - neckHalfH, endX, pose.centerY - capHalfH)
                bridge.lineTo(endX, pose.centerY + capHalfH)
                bridge.cubicTo(midX, midY + neckHalfH, midX, midY + neckHalfH, startX, origin + dropHalfH)
                bridge.close()
                canvas.drawPath(bridge, paint)
            }
        }

        if (progress > 0.01f || split.active) {
            capsuleRect.set(
                pose.centerX - pose.width * 0.5f,
                pose.centerY - pose.height * 0.5f,
                pose.centerX + pose.width * 0.5f,
                pose.centerY + pose.height * 0.5f,
            )
            canvas.drawRoundRect(capsuleRect, pose.radius, pose.radius, paint)
        }
        canvas.restoreToCount(layer)

        val chevronAlpha = arrowAlpha * split.arrowIconAlpha.coerceIn(0f, 1f) * dismissAlpha
        if (chevronAlpha > 0.01f && dropWide > 2f && split.arrowIconScale > 0.05f) {
            drawChevron(canvas, edge + direction * dropWide / 2f, origin, split.arrowIconScale, chevronAlpha)
        }

        val iconAlpha = split.sidebarIconAlpha.coerceIn(0f, 1f) * dismissAlpha
        if (iconAlpha > 0.01f && split.sidebarIconScale > 0.05f && (progress > 0.01f || split.active)) {
            drawSidebarTiles(canvas, pose, split.sidebarIconScale, iconAlpha)
        }
    }

    private fun drawChevron(canvas: Canvas, cx: Float, cy: Float, scale: Float, alpha: Float) {
        currentArt?.second?.let { arrow ->
            val halfWidth = arrow.width * scale / 2f
            val halfHeight = arrow.height * scale / 2f
            imageBounds.set(cx - halfWidth, cy - halfHeight, cx + halfWidth, cy + halfHeight)
            bitmapPaint.alpha = (255 * alpha).roundToInt().coerceIn(0, 255)
            canvas.drawBitmap(arrow, null, imageBounds, bitmapPaint)
            return
        }
        val saved = canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(density * 20f / 54f * scale, density * 13f / 36f * scale)
        canvas.translate(-9f, -18f)
        paint.style = Paint.Style.FILL
        paint.color = 0xE6FFFFFF.toInt()
        paint.alpha = (230 * alpha.coerceIn(0f, 1f)).roundToInt()
        canvas.drawPath(chevron, paint)
        canvas.restoreToCount(saved)
    }

    private fun drawSidebarTiles(canvas: Canvas, pose: CapsulePose, iconScale: Float, alpha: Float) {
        val metrics = sidebarTileMetrics(pose.height, iconScale, density)
        if (metrics.sizePx <= 0.5f) return
        val totalHeight = 3f * metrics.sizePx + 2f * metrics.gapPx
        val top = pose.centerY - totalHeight * 0.5f
        val left = pose.centerX - metrics.sizePx * 0.5f
        paint.style = Paint.Style.FILL
        paint.color = 0xFFFFFFFF.toInt()
        paint.alpha = (255 * alpha.coerceIn(0f, 1f)).roundToInt()
        for (index in 0 until 3) {
            val tileTop = top + index * (metrics.sizePx + metrics.gapPx)
            tileRect.set(left, tileTop, left + metrics.sizePx, tileTop + metrics.sizePx)
            canvas.drawRoundRect(tileRect, metrics.radiusPx, metrics.radiusPx, paint)
        }
    }

    private fun buildDroplet(): Path {
        // The launcher samples 17 edge-normal widths at five subdivisions per
        // segment. The final two samples are only 25 design units apart.
        val widths = floatArrayOf(0f, 2f, 5f, 12f, 24f, 41f, 60f, 73f, 76f, 70f, 54f, 35f, 20f, 10f, 4f, 1f, 0f)
        val heights = FloatArray(widths.size) { (it * 50f).coerceAtMost(775f) }
        fun sample(axis: FloatArray, index: Int, t: Float): Float {
            val a = axis[(index - 1).coerceAtLeast(0)]
            val b = axis[index]
            val c = axis[index + 1]
            val d = axis[(index + 2).coerceAtMost(axis.lastIndex)]
            val linear = c - a
            val quadratic = 2 * a - 5 * b + 4 * c - d
            val cubic = 3 * (b - c) - a + d
            return b + .5f * t * (linear + t * (quadratic + t * cubic))
        }
        return Path().apply {
            moveTo(0f, 0f)
            for (index in 0 until widths.lastIndex) {
                for (step in 1..5) {
                    val phase = step / 5f
                    lineTo(sample(widths, index, phase), sample(heights, index, phase))
                }
            }
            close()
        }
    }

    private fun buildChevron() = Path().apply {
        moveTo(15.02f, 0f)
        cubicTo(17.15f, 1.8f, 17.04f, 3.44f, 16.14f, 4.79f)
        lineTo(6.58f, 17.77f)
        lineTo(16.14f, 31.10f)
        cubicTo(18f, 34.71f, 14.55f, 38.12f, 11.03f, 34.10f)
        lineTo(1.18f, 20.9f)
        cubicTo(-.44f, 18.92f, -.44f, 16.85f, 1.18f, 15.12f)
        lineTo(10.8f, 2.08f)
        quadTo(12.27f, -.05f, 15.02f, 0f)
        close()
    }
}
