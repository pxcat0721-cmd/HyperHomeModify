package com.miui.home.recents

import android.animation.ValueAnimator
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.Choreographer
import android.view.Display
import android.view.View
import android.view.WindowInsets
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnEnd
import android.graphics.RectF
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.miui.home.HomeApplication
import com.miui.home.model.Preference
import com.miui.home.model.RecentsTune
import com.miui.home.model.isLauncherTablet
import com.miui.home.ui.launcherUnit

internal fun HomeApplication.cardRadius(fullscreenRadius: Float, scale: Float): Float {
    if (!isLauncherTablet()) return fullscreenRadius * scale
    val view = launcherWindow?.get()?.decorView
    return 20f * (view?.resources ?: resources).launcherUnit(view?.display?.mode)
}

/** The live task and its Compose snapshot use the same bounds at handoff. */
@Stable
internal class OverviewDrag(
    val taskId: Int? = null,
    val initialTasks: List<RecentTask>? = null,
    val rotation: WindowRotation? = null,
) {
    val fromHome get() = taskId == null
    var left by mutableFloatStateOf(0f)
        private set
    var centerY by mutableFloatStateOf(.5f)
        private set
    var scale by mutableFloatStateOf(1f)
        private set
    var fraction by mutableFloatStateOf(0f)
        internal set
    var neighborOpacity by mutableFloatStateOf(0f)
        private set
    var prepareCards by mutableStateOf(false)
        private set
    var settling by mutableFloatStateOf(0f)
    var taskCount = initialTasks?.size ?: 0
    var targetPage = 0
        private set

    private var heldAt = -1L

    fun hold(elapsed: Long) {
        if (heldAt < 0L) heldAt = elapsed
        prepareCards = true
    }

    fun update(current: RectF, screen: Rect, elapsed: Long) {
        if (elapsed >= 90L) prepareCards = true
        if (heldAt >= 0L) neighborOpacity = ((elapsed - heldAt) / 125f).coerceIn(0f, 1f)
        left = (current.left - screen.left) / screen.width()
        centerY = (current.centerY() - screen.top) / screen.height()
        scale = current.width() / screen.width()
    }

    fun pullFromHome(motion: HomeHoldMotion) {
        scale = motion.scale
        left = motion.left
        centerY = motion.centerY
        neighborOpacity = if (left > 0f) 1f else 0f
    }

    fun retreat(amount: Float) {
        neighborOpacity = minOf(neighborOpacity, amount.coerceIn(0f, 1f))
    }

    fun destination(layout: RecentLayout, screen: Rect, rtl: Boolean): RectF {
        targetPage = layout.firstPage(fromHome, taskCount)
        val depth = layout.depth(0f, targetPage.toFloat(), taskCount)
        val multiplier = layout.magnification(depth)
        val width = layout.cardWidth * multiplier
        val height = layout.cardHeight * multiplier
        val offset = layout.shift(0f, targetPage.toFloat(), depth)
        val x = when {
            layout.pad != null -> layout.pad.left(0)
            layout.vertical -> layout.gap
            else -> (layout.width - width) / 2 + offset
        }
        val y = when {
            layout.pad != null -> layout.pad.imageTop(0)
            layout.vertical -> layout.top(taskCount) + layout.header
            else -> layout.centerY + (layout.header * multiplier - height) / 2
        }
        val left = if (rtl) screen.right - x - width else screen.left + x
        val top = screen.top + y
        return RectF(left, top, left + width, top + height)
    }
}

@Stable
internal class OverviewMotion(private val app: HomeApplication) {
    internal var taskRevision by mutableIntStateOf(0)
        private set

    fun tasksChanged() { taskRevision++ }

    var drag by mutableStateOf<OverviewDrag?>(null)
    var rotation by mutableStateOf<WindowRotation?>(null)
        private set
    var dock by mutableStateOf<WindowDock?>(null)
    private var homeAnimation: ValueAnimator? = null
    private var pullMotion: HomeHoldMotion? = null
    private var pullFrame = 0L
    private var touchingHome = false
    var homeScale by mutableFloatStateOf(1f)
        private set
    var homePull by mutableFloatStateOf(0f)
        private set
    var inline by mutableStateOf(false)
        private set
    var sourceId: Int? = null
        private set
    var initialPage = 0
        private set

    fun previewHome(distance: Float, height: Int, holding: Boolean, startX: Float, x: Float) {
        if (inline || height == 0) return
        // Start composing the adjacent cards off-screen while the finger
        // still controls only the workspace. Reveal them on the hold edge.
        val preview = drag ?: OverviewDrag().also {
            stopHomeAnimation()
            app.transitions.gestures?.prepareOverview()
            drag = it
        }
        if (!preview.fromHome) return
        touchingHome = true
        val fraction = (distance / height).coerceIn(0f, 1f)
        homeScale = 1f - minOf(.05f, fraction * .21f)
        if (!holding && pullMotion == null) return
        val motion = pullMotion ?: run {
            val view = app.launcherWindow?.get()?.decorView
            val resources = view?.resources ?: app.resources
            val unit = resources.launcherUnit(view?.display?.mode)
            val width = view?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            HomeHoldMotion(60f * unit / width.coerceAtLeast(1)).also { pullMotion = it }
        }
        if (holding) preview.fraction = fraction
        aimPull(motion, fraction, holding, startX, x)
    }

    private fun aimPull(motion: HomeHoldMotion, fraction: Float, holding: Boolean, startX: Float = .5f, x: Float = startX) {
        if (motion.holding != holding) {
            app.wallpaperMotion.animateTo(if (holding) WallpaperMotion.OVERVIEW else WallpaperMotion.HOME)
        }
        motion.aim(fraction, holding, startX, x)
        if (pullFrame != 0L || motion.settled) return
        pullFrame = System.nanoTime()
        Choreographer.getInstance().postFrameCallback(animatePull)
    }

    private val animatePull = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val motion = pullMotion ?: return
            val preview = drag
            if (preview == null || !preview.fromHome || inline) {
                stopHomeAnimation()
                return
            }
            val duration = (app.state.value?.durationScale ?: 1f) * ValueAnimator.getDurationScale()
            val seconds = (frameTimeNanos - pullFrame).coerceAtLeast(0L) / 1_000_000_000f
            pullFrame = maxOf(pullFrame, frameTimeNanos)
            motion.advance(if (duration > 0f) seconds / duration else 1f)
            preview.pullFromHome(motion)
            homePull = motion.blur
            if (!motion.settled) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                pullFrame = 0L
                if (!touchingHome) cancelPull()
            }
        }
    }

    fun cancelPull() {
        if (inline) return
        touchingHome = false
        homeScale = 1f
        if (drag?.fromHome == true) {
            // UP can arrive while the exit spring is still carrying the card
            // off-screen. Keep its task alive until that animation finishes.
            val motion = pullMotion
            if (motion != null) {
                aimPull(motion, 0f, false)
                if (!motion.settled) return
            }
            stopHomeAnimation()
            drag = null
        }
    }

    private fun stopHomeAnimation() {
        if (pullFrame != 0L) Choreographer.getInstance().removeFrameCallback(animatePull)
        pullFrame = 0L
        pullMotion = null
        homePull = 0f
        homeScale = 1f
        touchingHome = false
        homeAnimation?.removeAllListeners()
        homeAnimation?.cancel()
        homeAnimation = null
    }

    fun takeCards() {
        if (drag?.fromHome == true) {
            stopHomeAnimation()
            drag = null
        } else app.transitions.gestures?.takeCards()
    }

    fun show(source: OverviewDrag? = null) {
        val pull = drag?.takeIf { source == null && it.fromHome }
        val startPull = if (pull != null) homePull else 0f
        val startScale = if (pull != null) homeScale else 1f
        stopHomeAnimation()
        if (source == null && pull == null) app.transitions.gestures?.prepareOverview()
        homePull = startPull
        homeScale = startScale
        sourceId = source?.taskId
        rotation = source?.rotation
        initialPage = source?.targetPage ?: 0
        inline = true
        app.overview.value = true
        app.wallpaperMotion.animateTo(WallpaperMotion.OVERVIEW)
        if (pull != null) {
            val spring = SpringMotion(RecentLayout.VERTICAL_ENTER_DAMPING.toDouble(), .35)
            val animator = ValueAnimator.ofFloat(0f, .56f)
            animator.duration = (560 * (app.state.value?.durationScale ?: 1f)).toLong()
            animator.interpolator = LinearInterpolator()
            animator.addUpdateListener {
                val progress = spring.progress(it.animatedValue as Float)
                val clamped = progress.coerceIn(0f, 1f)
                pull.settling = progress
                homePull = startPull + (1f - startPull) * clamped
                homeScale = startScale + (1f - startScale) * clamped
            }
            animator.doOnEnd {
                homePull = 0f
                homeScale = 1f
                if (drag === pull) drag = null
                homeAnimation = null
            }
            homeAnimation = animator
            animator.start()
        }
    }

    fun close(animateWallpaper: Boolean = true) {
        if (!inline) return
        app.recentsKeyboard.cancel()
        stopHomeAnimation()
        if (drag?.fromHome == true) drag = null
        inline = false
        app.overview.value = false
        if (animateWallpaper) app.wallpaperMotion.animateTo(WallpaperMotion.HOME)
    }

    fun destination(drag: OverviewDrag, screen: Rect): RectF {
        val view = app.launcherWindow?.get()?.decorView
        val display = view?.display ?: app.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val resources = view?.resources ?: app.resources
        val width = screen.width().toFloat()
        val height = screen.height().toFloat()
        val unit = resources.launcherUnit(display?.mode)
        val pad = if (app.isLauncherTablet()) {
            val insets = view?.rootWindowInsets
            PadTaskGrid(width, height, unit,
                insets?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())?.top ?: 0,
                insets?.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())?.bottom ?: 0,
                drag.taskCount == 1)
        } else null
        val layout = RecentLayout(app.state.value?.get(Preference.RECENTS), width, height, unit,
            app.navigationActions.options.value.buttons, pad, app.state.value?.recentsTune ?: RecentsTune.Default)
        return drag.destination(layout, screen, resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)
    }
}
