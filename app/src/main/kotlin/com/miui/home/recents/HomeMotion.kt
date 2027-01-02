package com.miui.home.recents

import com.miui.home.MotionScene

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Matrix
import android.view.Choreographer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import com.miui.home.ui.AppIcon
import com.miui.home.ui.continuousPath
import com.miui.home.ui.fillIconCorners
import com.miui.home.ui.iconShader
import androidx.compose.ui.platform.LocalContext
import com.miui.home.home
import com.miui.home.launcher.WidgetSnapshot
import java.time.LocalDateTime
import android.view.animation.LinearInterpolator
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.core.animation.doOnEnd
import com.miui.home.model.AppEntry
import com.miui.home.model.Catalog
import com.miui.home.model.Workspace

internal data class WindowSample(
    val pose: WindowPose,
    val blur: Float,
    val velocity: WindowPose = WindowPose.ZERO,
    val blurVelocity: Float = 0f,
)

/** Sample applied frames, including a finger-driven drag, in display pixels per second. */
internal class WindowHistory {
    private var time = 0L
    var current: WindowSample? = null
        private set

    fun record(pose: WindowPose, blur: Float, nanos: Long = System.nanoTime()) {
        val last = current
        val seconds = (nanos - time) / 1_000_000_000f
        if (last != null && seconds >= 0f && seconds < .002f) {
            current = last.copy(pose = pose, blur = blur)
            return
        }
        current = if (last == null || seconds !in .002f..0.12f) {
            WindowSample(pose, blur)
        } else {
            val velocity = pose.velocity(last.pose, seconds)
            WindowSample(pose, blur, velocity, (blur - last.blur) / seconds)
        }
        time = nanos
    }

    fun accept(sample: WindowSample) {
        current = sample
        time = System.nanoTime()
    }

    fun snapshot(): WindowSample? {
        val sample = current ?: return null
        if (System.nanoTime() - time < 80_000_000L) return sample
        return WindowSample(sample.pose, sample.blur)
    }
}

/** Convert a sampled frame between the display and its moving desktop parent. */
internal fun WindowSample.scaledAround(cx: Float, cy: Float, scale: Float, scaleVelocity: Float): WindowSample {
    val dx = pose.x - cx
    val dy = pose.y - cy
    return copy(
        pose = pose.copy(x = cx + dx * scale, y = cy + dy * scale,
            width = pose.width * scale, height = pose.height * scale),
        velocity = velocity.copy(
            x = velocity.x * scale + dx * scaleVelocity,
            y = velocity.y * scale + dy * scaleVelocity,
            width = velocity.width * scale + pose.width * scaleVelocity,
            height = velocity.height * scale + pose.height * scaleVelocity,
        ),
    )
}

@Stable
class HomeMotion(private val app: com.miui.home.HomeApplication? = null) {
    private class ReturnIcon(val cx: Float, val cy: Float, val target: HomeTransitions.IconTarget?, val animation: ValueAnimator) {
        val history = WindowHistory()
    }

    @Stable
    private class Layer(val token: Any) {
        var scenario: AutoCloseable? = null
        var taskId = -1
        var itemId by mutableStateOf<Long?>(null)
        var entry by mutableStateOf<AppEntry?>(null)
        var widget by mutableStateOf<WidgetSnapshot?>(null)
        var amount by mutableFloatStateOf(0f)
        var task by mutableStateOf(false)
        var surfaceIcon by mutableStateOf(false)
        var transferredIcon by mutableStateOf<Bitmap?>(null)
        var pkg by mutableStateOf<String?>(null)
        var pose by mutableStateOf<WindowPose?>(null)
        var returning by mutableStateOf<ReturnIcon?>(null)
    }

    private val layers = mutableStateListOf<Layer>()
    private var driver: Any? = null
    private var scene = WorkspaceSpring(0f, false)
    private var frameTime = 0L
    private var speed = 1f
    private var sceneBlur by mutableFloatStateOf(0f)
    private var backHookMask by mutableFloatStateOf(1f)
    private var backHookStandbyBlur by mutableFloatStateOf(0f)
    private var backHookPreview by mutableFloatStateOf(0f)
    private val backHookPreviewTimeout = Runnable { updateBackHookPreview(false, 0f) }
    private var backHookStartNanos = 0L
    private var backHookDurationMs = BACK_HOOK_DIM_RELEASE_MS
    private var backHookRunning = false
    private var backHookAttached = false
    private val backHookHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val backHookTimeout = Runnable {
        if (!backHookAttached) cancelBackHookHandoff()
    }
    private val backHookFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!backHookRunning) return
            val elapsedMs = (frameTimeNanos - backHookStartNanos) / 1_000_000f
            val linear = (elapsedMs / backHookDurationMs).coerceIn(0f, 1f)
            // Keep combined transmission near 0.64 while scrim.dim fades linearly (0.36 -> 0).
            val p = linear / (BACK_HOOK_TRANSMISSION + BACK_HOOK_DIM_ALPHA * linear)
            if (backHookAttached) {
                backHookMask = p
                backHookStandbyBlur = 0f
            } else {
                backHookStandbyBlur = p
            }
            if (linear >= 1f) {
                backHookRunning = false
                backHookMask = 1f
                if (backHookAttached) {
                    backHookStandbyBlur = 0f
                } else {
                    backHookStandbyBlur = 1f
                    backHookHandler.postDelayed(backHookTimeout, BACK_HOOK_STANDBY_TIMEOUT_MS)
                }
            } else {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }
    var scale by mutableFloatStateOf(1f)
        private set
    internal var scrollPixels by mutableFloatStateOf(0f)
    val blur by derivedStateOf {
        val pv = backHookPreview
        maxOf(sceneBlur * backHookMask, backHookStandbyBlur, pv,
            layers.lastOrNull { it.taskId < 0 }?.amount ?: 0f)
    }
    val taskExpansion by derivedStateOf { layers.lastOrNull { it.task }?.amount ?: 0f }
    val openingTask by derivedStateOf { layers.lastOrNull { it.task }?.taskId }
    internal fun liveTaskPose(id: Int): WindowPose? = layers.lastOrNull { it.taskId == id }?.pose
    val animating get() = layers.isNotEmpty() || sceneBlur != 0f || scale != 1f

    // A folder can take its icons back before the workspace has finished springing home.
    private val settleFrames = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (driver !== this) return
            advance(maxOf(frameTime, frameTimeNanos))
            if (scene.settled) driver = null else Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun layer(token: Any) = layers.firstOrNull { it.token === token } ?: Layer(token).also(layers::add)

    fun frame(token: Any, amount: Float) {
        layer(token).amount = amount.coerceIn(0f, 1f)
    }

    /** Crossfade Home's scene dim in sync with MiuiBackGestureHook's scrim dim release. */
    internal fun beginBackHookHandoff(attached: Boolean) {
        if (attached) {
            backHookAttached = true
            backHookHandler.removeCallbacks(backHookTimeout)
        }
        if (backHookRunning) {
            if (attached) {
                backHookMask = backHookStandbyBlur
                backHookStandbyBlur = 0f
            }
            return
        }
        if (attached && backHookStandbyBlur > 0f) {
            backHookMask = 1f
            backHookStandbyBlur = 0f
            return
        }
        backHookAttached = attached
        backHookStandbyBlur = 0f
        backHookMask = if (attached) 0f else 1f
        // Wait for MiuiBackGestureHook's 16ms reveal delay and ValueAnimator VSync start.
        val delayMs = if (attached) BACK_HOOK_ATTACH_DELAY_MS else BACK_HOOK_PLACE_DELAY_MS
        backHookStartNanos = System.nanoTime() + delayMs * 1_000_000L
        backHookDurationMs = BACK_HOOK_DIM_RELEASE_MS
        backHookRunning = true
        Choreographer.getInstance().postFrameCallback(backHookFrame)
    }

    /** Align SceneBlurLayer's fade to SystemUI's exact monotonic scrim-dim release clock. */
    internal fun syncBackHookDimRelease(startNanos: Long, durationMs: Float) {
        // Compensate Compose + RenderThread pipeline lag (~1 frame) so the buffer latches
        // on the same SurfaceFlinger VSync as SystemUI's direct Transaction.apply().
        backHookStartNanos = startNanos - BACK_HOOK_RENDER_LEAD_NS
        backHookDurationMs = durationMs.coerceAtLeast(1f)
        if (!backHookRunning) {
            backHookStandbyBlur = 0f
            if (backHookAttached) backHookMask = 0f
            backHookRunning = true
            Choreographer.getInstance().postFrameCallback(backHookFrame)
        }
    }

    /** Drive OpenMiuiHome's own blur and scale directly during a predictive back preview. */
    internal fun updateBackHookPreview(active: Boolean, amount: Float) {
        backHookHandler.removeCallbacks(backHookPreviewTimeout)
        if (active) {
            val clamped = amount.coerceIn(0f, 1f)
            backHookPreview = clamped
            if (driver == null) {
                scale = 1f - .15f * clamped
            }
            backHookHandler.postDelayed(backHookPreviewTimeout, BACK_HOOK_PREVIEW_TIMEOUT_MS)
            return
        }
        val previous = backHookPreview
        backHookPreview = 0f
        if (previous > 0f && driver == null) {
            scene = WorkspaceSpring(previous, false)
            scene.aim(away = false)
            sceneBlur = previous
            speed = app?.state?.value?.durationScale ?: 1f
            frameTime = System.nanoTime()
            driver = settleFrames
            Choreographer.getInstance().postFrameCallback(settleFrames)
        }
    }

    internal val hasBackHookPreview get() = backHookPreview > 0f

    /** Atomically hand preview blur ownership to WorkspaceSpring at CLOSE start. */
    internal fun takeBackHookPreview(): Float? {
        backHookHandler.removeCallbacks(backHookPreviewTimeout)
        backHookHandler.removeCallbacks(backHookTimeout)
        if (backHookRunning) {
            backHookRunning = false
            Choreographer.getInstance().removeFrameCallback(backHookFrame)
        }
        backHookAttached = false
        backHookMask = 1f
        backHookStandbyBlur = 0f
        val current = backHookPreview
        if (current <= 0f) return null
        backHookPreview = 0f
        return current
    }

    internal fun cancelBackHookHandoff() {
        backHookHandler.removeCallbacks(backHookTimeout)
        backHookHandler.removeCallbacks(backHookPreviewTimeout)
        if (backHookPreview > 0f && driver == null) scale = 1f
        backHookPreview = 0f
        if (backHookRunning) {
            backHookRunning = false
            Choreographer.getInstance().removeFrameCallback(backHookFrame)
        }
        backHookAttached = false
        backHookMask = 1f
        backHookStandbyBlur = 0f
    }

    internal fun begin(token: Any, source: WindowSample, away: Boolean, durationScale: Float,
        fromTask: Boolean = false, overview: Boolean = false, ios: Boolean = false,
        scenario: MotionScene = MotionScene.CloseToHome) {
        if (away) cancelBackHookHandoff()
        val now = System.nanoTime()
        if (driver === settleFrames) Choreographer.getInstance().removeFrameCallback(settleFrames)
        if (driver == null) {
            scene = WorkspaceSpring(source.blur, fromTask)
            frameTime = now
        }
        advance(now)
        scene.aim(away, overview)
        speed = durationScale.coerceAtLeast(.01f)
        driver = token
        val target = layer(token)
        // Acquire the new scene before releasing a shared high-refresh request.
        val previous = target.scenario
        target.scenario = scenario.start()
        app?.trial?.stage("motion.${System.identityHashCode(token)}.${scenario.name}")
        app?.trial?.windowSample?.invoke(source.pose.width, source.pose.height)
        previous?.close()
    }

    private fun advance(now: Long) {
        scene.advance((now - frameTime) / 1_000_000_000f / speed)
        sceneBlur = scene.blur
        scale = scene.scale
        frameTime = now
    }

    internal fun window(token: Any, taskId: Int, pkg: String?, pose: WindowPose, amount: Float, task: Boolean = false,
        surfaceIcon: Boolean = false, target: HomeTransitions.IconTarget? = null, transferredIcon: Bitmap? = null) {
        if (driver === token) advance(System.nanoTime())
        val layer = layer(token)
        layer.taskId = taskId
        layer.itemId = target?.itemId
        layer.entry = target?.entry
        layer.widget = if (pkg == null || task) null else target?.widget
        layer.pkg = pkg
        layer.pose = pose
        layer.amount = amount.coerceIn(0f, 1f)
        app?.trial?.windowSample?.invoke(pose.width, pose.height)
        layer.task = task
        layer.surfaceIcon = surfaceIcon
        layer.transferredIcon = transferredIcon
    }

    /** The old icon now lives inside the scaled, blurred workspace. Keep its screen-space velocity. */
    internal fun finishIcon(token: Any, sample: WindowSample, icon: WindowPose, screen: Rect,
        target: HomeTransitions.IconTarget?, durationScale: Float,
        curve: com.miui.home.model.AnimationCurveConfig = com.miui.home.model.AnimationCurveConfig.Default) {
        val layer = layers.firstOrNull { it.token === token } ?: return
        if (layer.pkg == null || layer.task) return clear(token)
        val cx = screen.exactCenterX()
        val cy = screen.exactCenterY()
        val motion = TransitionMotion(false, (icon.y - screen.top) / screen.height(), curve = curve)
        val animation = ValueAnimator.ofFloat(0f, motion.duration)
        val returning = ReturnIcon(cx, cy, target, animation)
        val local = sample.scaledAround(cx, cy, 1f / scale, -scene.scaleVelocity / (scale * scale * speed))
        val initial = local.copy(pose = local.pose.copy(alpha = 0f), velocity = local.velocity.copy(alpha = 0f))
        returning.history.accept(initial)
        layer.pose = initial.pose
        layer.returning = returning
        layer.surfaceIcon = false
        animation.duration = (motion.duration * 1000f * durationScale).toLong()
        animation.interpolator = LinearInterpolator()
        animation.addUpdateListener { frame ->
            if (driver === token) advance(System.nanoTime())
            val next = motion.travel(frame.animatedValue as Float, initial, icon, durationScale)
            layer.pose = next
            returning.history.record(next, sceneBlur)
        }
        animation.doOnEnd { if (layer.returning === returning) finishReturn(token) }
        animation.start()
    }

    fun coversIcon(packageName: String?, itemId: Long) = layers.any { layer ->
        layer.pkg != null && (layer.itemId?.let { it == itemId } ?: (layer.pkg == packageName))
    }

    internal fun coversWidget(itemId: Long) = layers.any {
        it.itemId == itemId && it.widget?.image != null && it.widget?.partialLayer == null
    }

    internal fun hiddenLayer(memberId: Long): String? {
        for (layer in layers) {
            val widget = layer.widget ?: continue
            if (widget.memberId == memberId && widget.image != null) return widget.partialLayer
        }
        return null
    }

    internal fun reclaim(taskId: Int): WindowSample? {
        val layer = layers.lastOrNull { it.taskId == taskId && it.returning != null } ?: return null
        val returning = layer.returning ?: return null
        val local = returning.history.snapshot()
        val sample = local?.let {
            val pose = returning.target?.translated(it.pose) ?: it.pose
            it.copy(pose = pose, blur = sceneBlur,
                blurVelocity = scene.blurVelocity / speed).scaledAround(returning.cx, returning.cy, scale, scene.scaleVelocity / speed)
        }
        clear(layer.token)
        return sample
    }

    fun clear(token: Any) {
        val layer = layers.firstOrNull { it.token === token } ?: return
        layer.scenario?.close()
        if (layer.scenario != null) app?.trial?.stage("motion.${System.identityHashCode(token)}.end")
        layer.scenario = null
        layer.returning?.animation?.let {
            it.removeAllListeners()
            it.removeAllUpdateListeners()
            it.cancel()
        }
        layers.remove(layer)
        if (driver === token) {
            driver = null
            sceneBlur = 0f
            scale = 1f
        }
    }

    internal fun finishReturn(token: Any) {
        if (driver === token && !scene.settled) {
            scene.aim(away = false)
            driver = settleFrames
            Choreographer.getInstance().postFrameCallback(settleFrames)
        }
        clear(token)
    }

    internal fun endContinuations() {
        layers.filter { it.returning != null }.forEach { finishReturn(it.token) }
    }

    fun clearAll() {
        cancelBackHookHandoff()
        if (driver === settleFrames) {
            Choreographer.getInstance().removeFrameCallback(settleFrames)
            driver = null
            sceneBlur = 0f
            scale = 1f
        }
        layers.toList().forEach { clear(it.token) }
    }

    @Composable
    private fun WidgetOverlay(layer: Layer, source: WidgetSnapshot) {
        val bitmap = source.image ?: return
        val density = LocalDensity.current
        val width = with(density) { source.bounds.width().toDp() }
        val height = with(density) { source.bounds.height().toDp() }
        Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
            Image(remember(bitmap) { bitmap.asImageBitmap() }, null,
                modifier = Modifier.size(width, height).graphicsLayer {
                    val pose = layer.pose ?: return@graphicsLayer
                    val offset = layer.returning?.target?.movement() ?: Offset.Zero
                    translationX = pose.x + offset.x - size.width / 2
                    translationY = pose.y + offset.y - size.height / 2
                    rotationZ = pose.rotation
                    scaleX = pose.width / size.width
                    scaleY = pose.height / size.height
                    alpha = ((1f - pose.alpha) * 2f).coerceIn(0f, 1f)
                }, contentScale = ContentScale.FillBounds)
        }
    }

    @Composable
    fun ReturningIcons(catalog: Catalog, workspace: Workspace, size: Dp, aboveDock: Boolean) {
        for (layer in layers) {
            val returning = layer.returning ?: continue
            if (aboveDock != (returning.target?.aboveDock ?: true)) continue
            val widget = layer.widget
            if (widget != null) {
                key(layer.token) { WidgetOverlay(layer, widget) }
                continue
            }
            key(layer.token) {
                val item = remember(workspace, layer.itemId) { workspace.items.firstOrNull { it.id == layer.itemId } }
                val entry = remember(catalog, item, layer.pkg) {
                    item?.let(catalog::resolve) ?: layer.pkg?.let(catalog::first)
                }
                val apps = LocalContext.current.home.apps
                val image = layer.transferredIcon ?: remember(entry, item) {
                    if (entry != null && item?.icon == null && item?.isLargeIcon != true) {
                        apps.cachedIcon(entry, LocalDateTime.now())
                    } else null
                }
                if (image != null) {
                    FlightImage(layer, image, size)
                } else Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
                    AppIcon(entry, size, Modifier.graphicsLayer {
                        val pose = layer.pose ?: return@graphicsLayer
                        val offset = returning.target?.movement() ?: Offset.Zero
                        translationX = pose.x + offset.x - this.size.width * .5f
                        translationY = pose.y + offset.y - this.size.height * .5f
                        rotationZ = pose.rotation
                        val side = minOf(pose.width, pose.height)
                        scaleX = side / this.size.width
                        scaleY = side / this.size.height
                    }, item)
                }
            }
        }
    }

    @Composable
    fun IconOverlay(catalog: Catalog, size: Dp) {
        val homeState by LocalContext.current.home.state.collectAsState()
        val maskFix = homeState?.iconTouch?.thirdPartyMaskFix == true
        for (layer in layers) {
            if (layer.surfaceIcon || layer.returning != null) continue
            val transferred = layer.transferredIcon
            if (transferred != null) {
                key(layer.token) { FlightImage(layer, transferred, size, maskFix) }
                continue
            }
            val widget = layer.widget
            if (widget != null) {
                key(layer.token) { WidgetOverlay(layer, widget) }
                continue
            }
            val pkg = layer.pkg ?: continue
            val entry = layer.entry ?: catalog.first(pkg) ?: continue
            key(layer.token) {
                val apps = LocalContext.current.home.apps
                val time = remember(entry) { LocalDateTime.now() }
                val loaded by produceState(apps.cachedIcon(entry, time), entry) {
                    if (value == null) value = apps.icon(entry, time)
                }
                loaded?.let { FlightImage(layer, it, size, maskFix) }
            }
        }
    }

    @Composable
    private fun FlightImage(layer: Layer, image: Bitmap, size: Dp, maskFix: Boolean = false) {
        val widget = layer.widget != null
        val source = remember(image, widget) { if (widget || image.height > image.width) image else fillIconCorners(image) }
        val shader = remember(source) { iconShader(source) }
        val paint = remember(shader) { Paint(Paint.ANTI_ALIAS_FLAG).also { it.shader = shader } }
        val matrix = remember { Matrix() }
        Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
            Canvas(Modifier.size(size).graphicsLayer {
                val pose = layer.pose
                if (pose == null || this.size.width <= 0 || pose.alpha >= 1f) {
                    alpha = 0f
                } else {
                    alpha = 1f
                    val offset = layer.returning?.target?.movement() ?: Offset.Zero
                    translationX = pose.x + offset.x - this.size.width * .5f
                    translationY = pose.y + offset.y - this.size.height * .5f
                    rotationZ = pose.rotation
                    scaleX = pose.width / this.size.width
                    scaleY = pose.height / this.size.height
                }
            }) {
                val pose = layer.pose
                if (pose != null && pose.alpha < 1f && pose.width >= 1f && pose.height >= 1f) {
                    val bounds = Size(pose.width, pose.height)
                    val mask = continuousPath(bounds, pose.radius)
                    // Widgets cover their frame. App icons keep the full width and extend below.
                    val fitWidth = bounds.width / image.width
                    val factor = (if (widget) maxOf(fitWidth, bounds.height / image.height) else fitWidth) *
                        if (!widget && maskFix) 1.08f else 1f
                    matrix.setScale(factor, factor)
                    if (widget || maskFix) matrix.postTranslate(
                        (bounds.width - image.width * factor) * .5f,
                        if (widget) (bounds.height - image.height * factor) * .5f
                        else (bounds.width - image.width * factor) * .5f,
                    )
                    shader.setLocalMatrix(matrix)
                    scale(this.size.width / bounds.width, this.size.height / bounds.height, Offset.Zero) {
                        drawIntoCanvas { it.nativeCanvas.drawPath(mask.asAndroidPath(), paint) }
                    }
                }
            }
        }
    }

    private companion object {
        // Anchor to System.nanoTime() so Choreographer matches the scrim's dim release window
        // without double-emitting frame 0 like ValueAnimator does.
        // Fallback delays for hook builds that do not broadcast return_home_dim_release.
        const val BACK_HOOK_PLACE_DELAY_MS = 20L
        const val BACK_HOOK_ATTACH_DELAY_MS = 10L
        const val BACK_HOOK_RENDER_LEAD_NS = 8_333_333L
        const val BACK_HOOK_DIM_RELEASE_MS = 24f
        const val BACK_HOOK_DIM_ALPHA = 0.36f
        const val BACK_HOOK_TRANSMISSION = 1f - BACK_HOOK_DIM_ALPHA
        const val BACK_HOOK_STANDBY_TIMEOUT_MS = 180L
        const val BACK_HOOK_PREVIEW_TIMEOUT_MS = 1500L
    }
}
