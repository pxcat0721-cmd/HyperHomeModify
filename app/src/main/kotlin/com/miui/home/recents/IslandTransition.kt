package com.miui.home.recents

import android.animation.ValueAnimator
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.view.SurfaceControl
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnEnd
import com.miui.home.HomeApplication
import kotlin.math.hypot

internal data class WindowPose(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val ratio: Float,
    val cornerRatios: WindowCorners,
    val alpha: Float,
    val rotation: Float = 0f,
) {
    constructor(x: Float, y: Float, width: Float, height: Float, ratio: Float, rounding: Float, alpha: Float) :
        this(x, y, width, height, ratio, WindowCorners(rounding), alpha)

    val rounding get() = cornerRatios.topLeft
    val radius get() = (rounding * hypot(width, height)).coerceIn(0f, minOf(width, height) / 2f)
    val corners: WindowCorners get() {
        val diagonal = hypot(width, height)
        val limit = minOf(width, height) * .5f
        return cornerRatios.map { (it * diagonal).coerceIn(0f, limit) }
    }

    fun writeBounds(rect: RectF) {
        rect.set(x - width / 2f, y - height / 2f, x + width / 2f, y + height / 2f)
    }

    fun valid() = x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite() &&
        ratio.isFinite() && cornerRatios.valid() && alpha.isFinite() && rotation.isFinite()

    fun velocity(previous: WindowPose, dt: Float) = WindowPose(
        (x - previous.x) / dt, (y - previous.y) / dt, (width - previous.width) / dt,
        (height - previous.height) / dt, (ratio - previous.ratio) / dt,
        cornerRatios.velocity(previous.cornerRatios, dt), (alpha - previous.alpha) / dt,
        (rotation - previous.rotation) / dt,
    )

    fun write(parcel: Parcel, swapTail: Boolean) {
        parcel.writeFloat(x)
        parcel.writeFloat(y)
        parcel.writeFloat(width)
        parcel.writeFloat(height)
        parcel.writeFloat(ratio)
        parcel.writeFloat(if (swapTail) alpha else rounding)
        parcel.writeFloat(if (swapTail) rounding else alpha)
    }

    companion object {
        val ZERO = WindowPose(0f, 0f, 0f, 0f, 0f, 0f, 0f)

        fun frame(bounds: RectF, radius: Float, alpha: Float): WindowPose =
            frame(bounds, WindowCorners(radius), alpha)

        fun frame(bounds: RectF, corners: WindowCorners, alpha: Float): WindowPose {
            val width = bounds.width().coerceAtLeast(1f)
            val height = bounds.height().coerceAtLeast(1f)
            return WindowPose(bounds.centerX(), bounds.centerY(), width, height,
                height / width, corners * (1f / hypot(width, height)), alpha)
        }

        fun read(parcel: Parcel, swapTail: Boolean): WindowPose {
            val x = parcel.readFloat()
            val y = parcel.readFloat()
            val width = parcel.readFloat()
            val height = parcel.readFloat()
            val ratio = parcel.readFloat()
            val first = parcel.readFloat()
            val second = parcel.readFloat()
            return WindowPose(x, y, width, height, ratio,
                if (swapTail) second else first, if (swapTail) first else second)
        }
    }
}

/** Xiaomi uses a typed outer record with class-tagged Rect and SurfaceControl fields. */
internal class IslandFrame(
    val packageName: String,
    val taskBounds: Rect?,
    val pose: WindowPose,
    val application: SurfaceControl?,
    val element: SurfaceControl?,
    val velocity: WindowPose,
) {
    fun write(parcel: Parcel) {
        parcel.writeInt(1)
        parcel.writeString(packageName)
        parcel.writeParcelable(taskBounds, 0)
        pose.write(parcel, false)
        parcel.writeParcelable(application, 0)
        parcel.writeParcelable(element, 0)
        // Android 17 SystemUI changed the order of the last two velocities.
        velocity.write(parcel, Build.VERSION.SDK_INT >= 37)
    }

    fun release() {
        application?.release()
        element?.release()
    }

    companion object {
        fun read(parcel: Parcel): IslandFrame? {
            if (parcel.readInt() == 0) return null
            val name = parcel.readString().orEmpty()
            val bounds = parcel.readParcelable(Rect::class.java.classLoader, Rect::class.java)
            val pose = WindowPose.read(parcel, false)
            val surface = SurfaceControl::class.java
            var app: SurfaceControl? = null
            var element: SurfaceControl? = null
            try {
                app = parcel.readParcelable(surface.classLoader, surface)
                element = parcel.readParcelable(surface.classLoader, surface)
                val velocity = WindowPose.read(parcel, Build.VERSION.SDK_INT >= 37)
                return IslandFrame(name, bounds, pose, app, element, velocity)
            } catch (error: RuntimeException) {
                app?.release()
                element?.release()
                throw error
            }
        }
    }
}

/** A closing task may be handed to SystemUI, then returned mid-flight to the same Shell session. */
internal class IslandTransition(
    private val app: HomeApplication,
    private val target: StatusTarget,
    private val screen: Rect,
    private val application: SurfaceControl,
    private val element: SurfaceControl?,
    private val closing: ValueAnimator,
    private val render: ((WindowPose, Float) -> Unit)?,
    private val onReopen: ((WindowSample) -> Unit)? = null,
    private val finish: (Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var frame: WindowPose? = null
    private var velocity = WindowPose.ZERO
    private var sampleTime = 0L
    private var opening: ValueAnimator? = null
    private var incoming: IslandFrame? = null
    val appSurface get() = incoming?.application?.takeIf { it.isValid } ?: application
    val elementSurface get() = incoming?.element?.takeIf { it.isValid } ?: element
    private var delegated = false
    private var ended = false
    val pending get() = delegated || opening != null
    private val deadline = Runnable { settle(true) }

    fun sample(rect: RectF, radius: Float, alpha: Float) {
        if (pending || ended) return
        val now = System.nanoTime()
        val next = WindowPose.frame(rect, radius, alpha)
        val last = frame
        val seconds = (now - sampleTime) / 1_000_000_000f
        if (last != null && seconds >= .001f && seconds <= .125f) velocity = next.velocity(last, seconds)
        frame = next
        sampleTime = now
    }

    fun yieldToSystemUi() {
        val current = frame ?: return
        if (ended || pending || !application.isValid) return
        delegated = true
        closing.pause()
        main.postDelayed(deadline, 1000L)
        val outgoing = IslandFrame(target.packageName, Rect(screen), current, application,
            element?.takeIf { it.isValid }, velocity)
        app.systemUi.shareIslandWindow(target, outgoing) {
            if (delegated && !ended) settle(true)
        }
    }

    fun reopen(request: IslandFrame): Boolean {
        val draw = render ?: return false
        val from = request.pose
        if (ended || request.packageName != target.packageName || !application.isValid ||
            !from.valid() || !request.velocity.valid() || from.width <= 0f || from.height <= 0f) return false
        val bounds = request.taskBounds
        if (bounds != null && !bounds.isEmpty && !Rect.intersects(bounds, screen)) return false
        main.removeCallbacks(deadline)
        delegated = false
        closing.pause()
        cancelOpening()
        incoming = request
        if (!target.reopening) app.systemUi.beginIslandOpen(target)
        app.wallpaperMotion.animateTo(WallpaperMotion.APP)
        val to = WindowPose.frame(RectF(screen), app.screenCorners(), 1f)
        val source = WindowSample(from, 0f, request.velocity)
        onReopen?.invoke(source)
        val curve = app.state.value?.animationCurve ?: com.miui.home.model.AnimationCurveConfig.Default
        val spring = TransitionMotion(true, .5f, curve = curve)
        val durationScale = app.state.value?.durationScale ?: 1f
        val animator = ValueAnimator.ofFloat(0f, spring.duration)
        opening = animator
        animator.duration = (spring.duration * 1000 * durationScale).toLong()
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener { animation ->
            val t = animation.animatedValue as Float
            draw(spring.travel(t, source, to, durationScale), spring.shade(t, source))
        }
        animator.doOnEnd { if (!ended && opening === animator) finish(false) }
        animator.start()
        return true
    }

    fun finishNow() {
        if (!ended) finish(true)
    }

    fun settle(toHome: Boolean) {
        if (ended || !delegated) return
        finish(toHome)
    }

    fun stop() {
        ended = true
        delegated = false
        main.removeCallbacks(deadline)
        cancelOpening()
    }

    private fun cancelOpening() {
        opening?.removeAllListeners()
        opening?.cancel()
        opening = null
        incoming?.release()
        incoming = null
    }
}
