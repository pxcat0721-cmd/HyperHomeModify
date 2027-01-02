package com.miui.home.recents

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceControl
import androidx.compose.ui.geometry.Offset
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.ui.surfaceIcon
import java.lang.reflect.Proxy
import java.time.LocalDateTime
import kotlin.math.ceil

/** HyperOS Folme V3 encodes eight window springs, eight corner axes and thirteen constants. */
internal fun surfaceParameters(
    start: WindowSample, end: WindowPose, side: Int, opening: Boolean, speed: Float, height: Int = side,
    widget: Boolean = false, springs: CurveSprings? = null,
): FloatArray {
    val params = FloatArray(170)
    var index = 0
    val from = start.pose
    val velocity = start.velocity
    val threshold = if (opening) .8f else 0f
    fun spring(first: Float, last: Float, initialSpeed: Float, damping: Float, response: Float, minimum: Float = 0f) {
        params[index++] = 2f
        params[index++] = first
        params[index++] = last
        params[index++] = 0f
        params[index++] = initialSpeed
        params[index++] = damping
        params[index++] = response * speed
        params[index++] = 0f
        params[index++] = minimum
    }

    val movementDamping = springs?.positionDamping ?: if (opening) 1.1f else .82f
    val movementResponse = springs?.positionResponse ?: if (opening) .30f else .50f
    val dimensionDamping = springs?.sizeDamping ?: if (opening) 1.1f else .9f
    val dimensionResponse = springs?.sizeResponse ?: if (opening) .30f else .50f
    val cornerDamping = springs?.cornerDamping ?: if (opening) 1.1f else 1f
    val cornerResponse = springs?.cornerResponse ?: if (opening) .30f else .35f
    val alphaResponse = springs?.alphaResponse ?: if (opening) .30f else .45f
    spring(from.x, end.x, velocity.x, movementDamping, movementResponse, threshold)
    spring(from.y, end.y, velocity.y, movementDamping, movementResponse, threshold)
    spring(from.width, end.width, velocity.width, dimensionDamping, dimensionResponse, threshold * 4f)
    spring(from.height, end.height, velocity.height, dimensionDamping, dimensionResponse, threshold * 4f)
    spring(from.ratio, end.ratio, velocity.ratio, cornerDamping, cornerResponse)
    spring(from.alpha, end.alpha, velocity.alpha, 1f, alphaResponse)
    spring(from.radius, end.radius, 0f, cornerDamping, cornerResponse, threshold)
    // The primary radius ratio precedes TL, TR, BR, BL in X/Y pairs.
    spring(from.rounding, end.rounding, velocity.rounding, cornerDamping, cornerResponse, .001f)
    fun corner(from: Float, to: Float, v: Float) {
        repeat(2) { spring(from, to, v, cornerDamping, cornerResponse, .001f) }
    }
    val first = from.cornerRatios
    val last = end.cornerRatios
    val speedAtCorner = velocity.cornerRatios
    corner(first.topLeft, last.topLeft, speedAtCorner.topLeft)
    corner(first.topRight, last.topRight, speedAtCorner.topRight)
    corner(first.bottomRight, last.bottomRight, speedAtCorner.bottomRight)
    corner(first.bottomLeft, last.bottomLeft, speedAtCorner.bottomLeft)

    fun constant(value: Float) {
        params[index++] = -1f
        params[index++] = value
    }
    constant(0f) // Shape adjustment
    constant(0f)
    constant(0f)
    constant(side.toFloat())
    constant(height.toFloat())
    constant(0f) // Window mask
    repeat(3) { constant(1f) } // Mask RGB
    constant(0f) // Rotation
    constant(0f) // Large icon
    // LayerSnapshot.executeIconAnim: type 2 scales to width and grows the bottom crop.
    constant(if (widget) 0f else 2f)
    constant(0f) // Has source
    return params
}

/** An icon and the live window share one compositor clock and one animation ID. */
internal class SurfaceAnimation private constructor(
    private val api: Api,
    private val window: SurfaceControl,
    private val layer: IconSurface,
) {
    private val icon get() = layer.icon
    private val width get() = layer.width
    private val height get() = layer.height

    private class Api {
        val callback = Class.forName("android.view.OnSFAnimationHomeCallback")
        private val type = SurfaceControl.Transaction::class.java
        private val surface = SurfaceControl::class.java
        private val integer = Integer.TYPE
        val start = type.getMethod("startSFAnimation", surface, FloatArray::class.java, integer,
            Class.forName("android.view.OnSFAnimationCallback"), Handler::class.java, IntArray::class.java, integer)
        val adjust = type.getMethod("adjustSFAnimation", surface, FloatArray::class.java, integer, integer)
        val stop = type.getMethod("stopSFAnimation", surface, integer)
        val observe = type.getMethod("getSFAnimationParams", surface, IntArray::class.java)
        val relativeLayer = runCatching {
            type.getMethod("setRelativeLayer", surface, surface, integer)
        }.getOrNull()
    }

    private val scroll = floatArrayOf(-1f, 0f, -1f, 0f)
    private var animationId = 0
    private var iconAnimated = false
    private var iconTransferred = false
    val transferredImage get() = if (iconTransferred) layer.image else null
    private var overlayIcon = false
    private var iconElevated = false
    private var overlayTx: SurfaceControl.Transaction? = null
    private var released = false
    private var onFrame: ((WindowSample) -> Unit)? = null
    private var onEnd: (() -> Unit)? = null
    private var frameCount = 0
    private var startTime = 0L
    private var lastFrame: WindowSample? = null
    val running get() = animationId != 0
    private var sampleTime = 0L

    private val callback = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(api.callback)) { proxy, method, args ->
        when (method.name) {
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.firstOrNull()
            "toString" -> "HomeSurfaceAnimation"
            else -> {
                if (running && args?.lastOrNull() == animationId) {
                    when (method.name) {
                        "onSFAnimationHomeParamsCallback" -> receive(args[0] as FloatArray)
                        "onSFAnimationStatusCallback" -> if (args[0] == 0) ended()
                    }
                }
                null
            }
        }
    }

    fun start(
        transaction: SurfaceControl.Transaction,
        initial: WindowSample,
        target: WindowPose,
        opening: Boolean,
        speed: Float,
        frame: (WindowSample) -> Unit,
        overlayIcon: Boolean = false,
        springs: CurveSprings? = null,
        complete: () -> Unit,
    ) {
        check(!released && !iconTransferred)
        animationId = ++nextId
        this.overlayIcon = overlayIcon && !opening
        iconAnimated = !this.overlayIcon
        scroll[1] = 0f
        scroll[3] = 0f
        startTime = System.nanoTime()
        sampleTime = startTime
        frameCount = 0
        lastFrame = initial
        onFrame = frame
        onEnd = complete
        val parameters = surfaceParameters(initial, target, width, opening, speed, height,
            widget = layer.widget, springs = springs)
        transaction.setVisibility(window, true)
        if (this.overlayIcon) {
            if (overlayTx == null) overlayTx = SurfaceControl.Transaction()
            // Keep the closing icon above the window so an intermediate blur scrim
            // cannot halo it while the card is still opaque.
            if (api.relativeLayer != null) {
                api.relativeLayer.invoke(transaction, icon, window, 1)
                iconElevated = true
            }
            placeOverlayIcon(transaction, initial.pose)
        } else {
            overlayTx?.close()
            overlayTx = null
            if (iconElevated) {
                transaction.setLayer(icon, Int.MAX_VALUE)
                iconElevated = false
            }
            layer.place(transaction, initial.pose)
            transaction.setVisibility(icon, true).setAlpha(icon, 1f)
        }
        if (BuildConfig.DEBUG) {
            val from = initial.pose
            Log.d(TAG, "Start anim $animationId open=$opening overlay=${this.overlayIcon} custom=${springs != null} " +
                "from=(${from.width.toInt()}x${from.height.toInt()} cx=${from.x.toInt()} cy=${from.y.toInt()} " +
                "r=${from.radius.toInt()} a=${from.alpha}) " +
                "to=(${target.width.toInt()}x${target.height.toInt()} cx=${target.x.toInt()} cy=${target.y.toInt()}) " +
                "icon=${width}x${height}")
        }
        api.start.invoke(transaction, window, parameters, APP, callback, main, progress, animationId)
        if (iconAnimated) {
            api.start.invoke(transaction, icon, parameters, ICON, null, main, progress, animationId)
        }
        transaction.apply()
        api.observe.invoke(transaction, window, properties)
        transaction.apply()
    }

    private fun receive(params: FloatArray) {
        if (params.size < 16) return
        val ratios = if (params.size >= 24) {
            WindowCorners(params[16], params[18], params[20], params[22])
        } else WindowCorners(params[14])
        val pose = WindowPose(params[0], params[2], params[4], params[6], params[8], ratios, params[10])
        val now = System.nanoTime()
        val previous = lastFrame
        val seconds = (now - sampleTime) / 1_000_000_000f
        // V3 reports a single radius velocity, followed by the four X/Y positions.
        val speeds = when {
            params.size < 24 || ratios == WindowCorners(params[14]) -> WindowCorners(params[15])
            previous == null || seconds > .12f -> WindowCorners(0f)
            seconds < .002f -> previous.velocity.cornerRatios
            else -> ratios.velocity(previous.pose.cornerRatios, seconds)
        }
        val velocity = WindowPose(params[1], params[3], params[5], params[7], params[9], speeds, params[11])
        if (!pose.valid() || !velocity.valid() || pose.width < 1f || pose.height < 1f) return
        val value = WindowSample(pose, 0f, velocity)
        lastFrame = value
        sampleTime = now
        frameCount++
        if (BuildConfig.DEBUG && (frameCount == 1 || frameCount == 8 || frameCount == 16)) {
            Log.d(TAG, "Animation $animationId frame=$frameCount t=${(System.nanoTime() - startTime) / 1000000L} " +
                "w=${pose.width} h=${pose.height} r=${pose.radius} a=${pose.alpha}")
        }
        if (overlayIcon && !released && icon.isValid) {
            overlayTx?.let { tx ->
                placeOverlayIcon(tx, pose, scroll[1], scroll[3])
                tx.apply()
            }
        }
        onFrame?.invoke(value)
    }

    private fun ended() {
        if (BuildConfig.DEBUG) Log.d(TAG, "Animation $animationId settled after $frameCount frames")
        animationId = 0
        val complete = onEnd
        onEnd = null
        onFrame = null
        complete?.invoke()
    }

    fun moveWithIcon(tx: SurfaceControl.Transaction, offset: Offset): Boolean {
        if (!running || !window.isValid || (!iconTransferred && !icon.isValid)) return false
        if (scroll[1] == offset.x && scroll[3] == offset.y) return false
        scroll[1] = offset.x
        scroll[3] = offset.y
        api.adjust.invoke(tx, window, scroll, ADJUST_OFFSET, animationId)
        if (iconAnimated) api.adjust.invoke(tx, icon, scroll, ADJUST_OFFSET, animationId)
        else if (overlayIcon) lastFrame?.pose?.let { placeOverlayIcon(tx, it, scroll[1], scroll[3]) }
        return true
    }

    // The window continues delivering Folme poses after it has become transparent.
    // Only retire the icon channel. Its handle now belongs to the draw transaction.
    fun transferIcon(tx: SurfaceControl.Transaction): IconSurface? {
        if (!running || iconTransferred || !icon.isValid) return null
        if (iconAnimated) {
            runCatching { api.stop.invoke(tx, icon, animationId) }.onFailure {
                Log.w(TAG, "Cannot transfer compositor icon", it)
                return null
            }
        }
        overlayTx?.close()
        overlayTx = null
        overlayIcon = false
        iconAnimated = false
        iconTransferred = true
        layer.detach(tx)
        return layer
    }

    fun stop(tx: SurfaceControl.Transaction) {
        if (!running) return
        val id = animationId
        val stopIcon = iconAnimated
        animationId = 0
        iconAnimated = false
        onFrame = null
        onEnd = null
        runCatching {
            if (window.isValid) api.stop.invoke(tx, window, id)
            if (stopIcon && icon.isValid) api.stop.invoke(tx, icon, id)
        }.onFailure { Log.w(TAG, "Cannot stop compositor animation", it) }
    }

    private fun placeOverlayIcon(
        tx: SurfaceControl.Transaction, pose: WindowPose, offsetX: Float = 0f, offsetY: Float = 0f,
    ) {
        val alpha = ((.42f - pose.alpha) / .16f).coerceIn(0f, 1f)
        val visible = alpha > 0f
        tx.setVisibility(icon, visible)
        if (!visible) return
        layer.place(tx, pose.copy(x = pose.x + offsetX, y = pose.y + offsetY, alpha = alpha))
    }

    fun drag(tx: SurfaceControl.Transaction, pose: WindowPose) {
        if (released || iconTransferred || !icon.isValid) return
        val visible = pose.alpha < .4f
        tx.setVisibility(icon, visible)
        if (!visible) return
        layer.place(tx, pose.copy(alpha = 1f))
    }

    /** Queue stop and detachment in [tx], keeping the native handle alive until commit or fallback. */
    fun detach(tx: SurfaceControl.Transaction): IconSurface? {
        if (released) return null
        released = true
        stop(tx)
        overlayTx?.close()
        overlayTx = null
        overlayIcon = false
        iconElevated = false
        if (iconTransferred) return null
        layer.detach(tx)
        return layer
    }

    fun release(tx: SurfaceControl.Transaction?) {
        if (released) return
        released = true
        overlayTx?.close()
        overlayTx = null
        overlayIcon = false
        iconElevated = false
        if (tx != null) {
            stop(tx)
            if (!iconTransferred) layer.release(tx)
        } else {
            SurfaceControl.Transaction().use {
                stop(it)
                if (!iconTransferred) layer.release(it)
                it.apply()
            }
        }
    }

    companion object {
        private const val TAG = "HomeSurface"
        private const val ICON = 1
        private const val APP = 2
        private const val ADJUST_OFFSET = 2
        private var nextId = 0
        private val main = Handler(Looper.getMainLooper())
        private val progress = intArrayOf(1, 10, 100)
        private val properties = intArrayOf(-1, -1, 0, 2)
        private val api by lazy {
            runCatching {
                val version = SurfaceControl::class.java.getMethod("getsfAnimVersion2").invoke(null) as Int
                if (version == 3) Api() else null
            }.getOrNull()
        }

        fun create(
            app: HomeApplication, pkg: String, window: SurfaceControl, parent: SurfaceControl,
            bounds: Rect, transaction: SurfaceControl.Transaction, target: HomeTransitions.IconTarget?,
        ): SurfaceAnimation? {
            val binding = api ?: return null
            if (!window.isValid) return null
            val layer = IconSurface.create(app, pkg, parent, bounds, transaction, target) ?: return null
            return SurfaceAnimation(binding, window, layer)
        }
    }
}

/** The Home leash shares the task's transition root. Fixed rotation is below it. */
internal class IconSurface private constructor(val icon: SurfaceControl, val image: Bitmap, val widget: Boolean) {
    val width = image.width
    val height = image.height
    private val geometry = WindowSurface(Rect(0, 0, width, height), iconExtension = !widget)

    fun place(tx: SurfaceControl.Transaction, pose: WindowPose) {
        geometry.place(tx, icon, pose, centered = widget)
    }

    fun rotate(tx: SurfaceControl.Transaction, pose: WindowPose, turn: WindowRotation) {
        val visible = pose.alpha < .4f
        tx.setVisibility(icon, visible)
        if (!visible) return
        val local = if (turn.landscapeRoot) pose else turn.toHome(pose)
        place(tx, local.copy(alpha = 1f))
    }

    fun detach(tx: SurfaceControl.Transaction) {
        if (icon.isValid) tx.setVisibility(icon, false).setAlpha(icon, 0f).reparent(icon, null)
    }

    fun close() {
        if (icon.isValid) icon.release()
    }

    fun release(tx: SurfaceControl.Transaction?) {
        if (icon.isValid) {
            if (tx != null) {
                detach(tx)
            } else {
                SurfaceControl.Transaction().use {
                    detach(it)
                    it.apply()
                }
            }
        }
        close()
    }

    companion object {
        fun create(
            app: HomeApplication, pkg: String, parent: SurfaceControl, bounds: Rect,
            transaction: SurfaceControl.Transaction, target: HomeTransitions.IconTarget?,
        ): IconSurface? {
            val widget = target?.widget
            val bitmap = if (widget != null) widget.image ?: return null else {
                val entry = target?.entry ?: app.catalog.value.first(pkg) ?: return null
                app.apps.cachedIcon(entry, LocalDateTime.now()) ?: return null
            }
            val side = minOf(bounds.width(), bounds.height())
            if (side <= 0 || !parent.isValid) return null
            val width = if (widget != null) bitmap.width else side
            val display = app.resources.displayMetrics
            val height = if (widget != null) bitmap.height else {
                val aspect = display.heightPixels.toFloat() / display.widthPixels.coerceAtLeast(1)
                ceil(side * aspect.coerceAtLeast(1f)).toInt()
            }
            var layer: SurfaceControl? = null
            return runCatching {
                val scaled = if (widget == null) surfaceIcon(bitmap, side, height) else bitmap
                val hardware = if (scaled.config == Bitmap.Config.HARDWARE) scaled
                    else scaled.copy(Bitmap.Config.HARDWARE, false) ?: return null
                val buffer = hardware.hardwareBuffer
                buffer.use {
                    val icon = SurfaceControl.Builder().setName(if (widget != null) "HomeWidget" else "HomeIcon")
                        .setBufferSize(width, height).setFormat(PixelFormat.RGBA_8888)
                        .setHidden(true).setParent(parent).build()
                    layer = icon
                    transaction.setBuffer(icon, it).setCrop(icon, Rect(0, 0, width, height))
                        .setLayer(icon, Int.MAX_VALUE)
                    IconSurface(icon, hardware, widget != null)
                }
            }.onFailure {
                layer?.release()
                Log.w("HomeSurface", "Cannot prepare icon surface", it)
            }.getOrNull()
        }
    }
}
