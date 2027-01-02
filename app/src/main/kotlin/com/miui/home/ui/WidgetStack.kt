package com.miui.home.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.model.Item
import com.miui.home.recents.SpringMotion
import com.miui.home.widget.Weather
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class StackPanel(val id: Long, editing: Boolean, val captured: Map<Long, StackPose>) {
    private var start = System.nanoTime()
    var frame by mutableStateOf(StackFrame())
        private set
    var editing by mutableStateOf(editing)
    var closing by mutableStateOf(false)
        private set

    fun close() {
        if (closing) return
        start = System.nanoTime()
        closing = true
    }

    suspend fun play(speed: Float) {
        val reverse = closing
        val origin = frame
        val duration = if (reverse) .5f else .58f
        val rate = speed * ValueAnimator.getDurationScale()
        do {
            val time = withFrameNanos { it }
            if (closing != reverse) return
            val elapsed = if (rate > 0f) (time - start).coerceAtLeast(0L) / 1_000_000_000f / rate else duration
            frame = if (reverse) origin.collapse(elapsed) else StackFrame.expand(elapsed)
        } while (elapsed < duration)
    }
}

/** The horizontal, vertical, scale and delayed alpha tracks have distinct
 * responses. A reversal uses the current frame, including any held offset. */
internal data class StackFrame(
    val horizontal: Float = 0f,
    val vertical: Float = 0f,
    val style: Float = 0f,
    val opacity: Float = 0f,
    val blur: Float = 0f,
    val background: Float = 0f,
    val captured: Float = 1f,
) {
    fun collapse(seconds: Float): StackFrame {
        val remaining = if (seconds >= .5f) 0f else 1f - slide.progress(seconds)
        return StackFrame(horizontal * remaining, vertical * remaining, style * remaining,
            opacity * remaining, blur * remaining, background * (1f - shade.progress(seconds)).coerceIn(0f, 1f),
            remaining)
    }

    companion object {
        private val slide = SpringMotion(1.0, .35)
        private val rise = SpringMotion(1.0, .45)
        private val resize = SpringMotion(1.0, .38)
        private val fade = SpringMotion(1.0, .25)
        private val shade = SpringMotion(.9, .30)
        private val expanded = StackFrame(1f, 1f, 1f, 1f, 1f, 1f)

        fun expand(seconds: Float): StackFrame {
            if (seconds >= .58f) return expanded
            val opacity = fade.progress((seconds - .1f).coerceAtLeast(0f))
            return StackFrame(
                slide.progress(seconds), rise.progress(seconds), resize.progress(seconds), opacity,
                ((opacity - .85f) / .15f).coerceIn(0f, 1f), shade.progress(seconds).coerceIn(0f, 1f),
            )
        }
    }
}

internal class StackCard(
    val member: Item, val width: Dp, val height: Dp, val now: LocalDateTime, val weather: Weather?,
    val visible: Boolean,
)

/** Move the existing widget composition between the workspace and the expanded stack. */
@Composable
internal fun StackWidgetContent(
    ui: Interactions, member: Item, width: Dp, height: Dp, now: LocalDateTime, weather: Weather?, visible: Boolean = true,
) {
    val content = remember(ui, member.id) {
        ui.stackContent.getOrPut(member.id) {
            movableContentOf { frame: StackCard ->
                WidgetSurface(ui, frame.member, frame.width, frame.height, frame.now, frame.weather,
                    Modifier.fillMaxSize(), frame.visible)
            }
        }
    }
    content(StackCard(member, width, height, now, weather, visible))
}

internal data class StackPose(
    val x: Float = 0f,
    val y: Float = 0f,
    val tilt: Float = 0f,
    val scale: Float = 1f,
    val blurSigma: Float = 0f,
    val opacity: Float = 1f,
) {
    fun toward(end: StackPose, progress: Float): StackPose {
        if (progress <= 0f) return this
        if (progress >= 1f) return end
        fun mix(a: Float, b: Float) = a + (b - a) * progress
        return StackPose(mix(x, end.x), mix(y, end.y), mix(tilt, end.tilt),
            mix(scale, end.scale), mix(blurSigma, end.blurSigma), mix(opacity, end.opacity))
    }
}

/** WidgetStackLayoutStrategyFactory supplies the two exposed layers in
 * launcher units. The other members stay at the collapsed style. */
internal enum class StackLayout(
    val second: StackPose, val third: StackPose,
    private val threshold: Float, private val portrait: Float, private val landscape: Float,
) {
    TwoByOne(StackPose(2.82f, -5.4f, 3f, .95f, 3f), StackPose(-21.27f, 2.22f, -3f, .8f, 5f, .6f),
        2.4f, 1.2f, 1.5f),
    TwoByTwo(StackPose(6f, -10f, 3f, .95f, 3f), StackPose(-12f, 3f, -5f, .91f, 5f, .6f),
        1.2f, .8f, 1f),
    TwoByThree(StackPose(7f, -5f, 3f, .95f, 3f), StackPose(-13f, 5f, -5f, .91f, 5f, .6f),
        .8f, .6f, .7f),
    FourByOne(StackPose(8.45f, -4.7f, 3f, .95f, 3f), StackPose(-44f, -.76f, -3f, .8f, 5f, .6f),
        2.4f, 1.7f, 2f),
    FourByTwo(StackPose(14.39f, -6f, 3f, .95f, 3f), StackPose(-24.48f, 0f, -3f, .91f, 5f, .6f),
        1.2f, .8f, 1f),
    FourByFour(StackPose(12f, 1.6f, 3f, .94f, 3f), StackPose(-17f, 4f, -5f, .9f, 5f, .6f),
        .6f, .4f, .5f),
    Common(StackPose(22f, -12f, 3f, .95f, 3f), StackPose(-13f, 2f, -5f, .91f, 5f, .6f),
        1.2f, .8f, 1f);

    fun expandThreshold(large: Boolean, unfolded: Boolean, wide: Boolean): Float = when {
        unfolded -> if (wide) landscape else portrait
        large && (this == TwoByOne || this == TwoByTwo) -> 1.6f
        large && (this == TwoByThree || this == FourByTwo || this == FourByFour) -> 1f
        else -> threshold
    }

    companion object {
        fun forItem(item: Item) = when (item.spanX) {
            2 -> when (item.spanY) {
                1 -> TwoByOne
                2 -> TwoByTwo
                3 -> TwoByThree
                else -> Common
            }
            4 -> when (item.spanY) {
                1 -> FourByOne
                2 -> FourByTwo
                4 -> FourByFour
                else -> Common
            }
            else -> Common
        }
    }
}

// Map the launcher blur value through the Miuix blur scale, then convert the
// Gaussian sigma to the radius consumed by HWUI. Allow a three-sigma fringe.
internal fun GraphicsLayerScope.stackBlur(blur: Float, unit: Float) {
    val sigma = blur * unit * .45f
    if (sigma <= .5f) return
    outsets = LayerOutsets(((3f * sigma + 1f) / density).dp)
    setHomeBlur((sigma - .5f) * sqrt(3f) / density)
}

private fun stackFriction(distance: Float, extent: Float): Float {
    val fraction = (distance / extent.coerceAtLeast(1f)).coerceIn(-1f, 1f)
    return extent * fraction * (1f - abs(fraction) + fraction * fraction / 3f)
}

internal fun stackPose(
    offset: Offset, depth: Float, layer: Int, width: Float, height: Float, screenHeight: Float, density: Float,
    screenWidth: Float = width, layout: StackLayout = StackLayout.TwoByTwo,
): StackPose {
    if (layer > 2) return StackPose(scale = .82f, opacity = 0f)
    val dx = stackFriction(offset.x, screenWidth)
    val dy = stackFriction(offset.y, screenHeight)
    if (layer == 0) {
        val towardTop = (.5f - offset.y / (10f * density)).coerceIn(0f, 1f)
        return StackPose(x = dx * .15f, y = dy * (.2f + .8f * towardTop))
    }
    val style = if (layer == 1) layout.second else layout.third
    val spread = (depth / layer).coerceIn(0f, 1f)
    val travel = hypot(dx, dy) / density
    val pullingDown = layer == 1 && dy > 0f
    val x = when {
        pullingDown -> -dx * .15f
        layer == 1 -> dx * .015f
        else -> dx * .01f
    }
    val y = when {
        pullingDown -> -dy * .8f
        layer == 1 -> dy * .1f
        else -> dy * .01f
    }
    val sigma = style.blurSigma - travel / (if (layer == 1) 2000f else 1000f)
    val progress = (abs(dy) / height.coerceAtLeast(1f)).coerceAtMost(1.2f)
    val arm = minOf(width, height).coerceAtLeast(1f)
    val pivot = arm * kotlin.math.tan(Math.toRadians(style.tilt.toDouble())) + dx * .043
    val angle = Math.toDegrees(kotlin.math.atan2(pivot, arm * (1.0 - .095 * progress))).toFloat()
    return StackPose(
        x = style.x * density * spread + x,
        y = style.y * density * spread + y,
        tilt = angle * spread,
        scale = 1f - (1f - style.scale) * spread,
        blurSigma = sigma.coerceIn(0f, style.blurSigma) * spread,
        opacity = style.opacity,
    )
}

internal fun stackStep(distanceDp: Float, velocityDp: Float, heightDp: Float): Int {
    val movingAway = distanceDp * velocityDp > 0f
    if (!movingAway && abs(velocityDp) > 500f) return 0
    val far = abs(distanceDp) >= heightDp * .5f + 25f
    val flung = abs(distanceDp) > 12f && abs(velocityDp) >= 1000f && movingAway
    return if (far || flung) -sign(distanceDp).toInt() else 0
}

@Stable
private class StackSwipe(
    private val ids: List<Long>,
    initial: Long,
    private val scope: CoroutineScope,
    private val select: (Long) -> Unit,
) {
    var first by mutableLongStateOf(initial)
        private set
    private var direction by mutableIntStateOf(1)
    var offset by mutableStateOf(Offset.Zero)
        private set
    var exposed by mutableStateOf(false)
        private set
    var departing by mutableStateOf<Long?>(null)
        private set
    var transfer by mutableFloatStateOf(0f)
        private set
    private var collapse: Job? = null
    private var animation: Job? = null
    private var liftingTo: Long? = null

    fun dispose() {
        animation?.cancel()
        collapse?.cancel()
    }

    private fun scheduleCollapse() {
        collapse?.cancel()
        collapse = scope.launch {
            delay(1500)
            exposed = false
        }
    }

    private fun finishLift() {
        val next = liftingTo ?: return
        liftingTo = null
        departing = first
        first = next
        select(next)
    }

    fun start() {
        animation?.cancel()
        collapse?.cancel()
        // A second drag may arrive before the accepted swipe reaches its apex.
        // Advance once before rebasing the incoming card under the new finger.
        finishLift()
        // Retarget the card that is visible now, including a running return spring.
        if (departing != null) {
            offset = Offset(-offset.x * .72f, offset.y * if (offset.y < 0f) .12f else -.8f)
        }
        departing = null
        transfer = 0f
        exposed = true
    }

    fun move(delta: Offset) {
        direction = if (delta.y < 0f) 1 else -1
        offset = delta
    }

    fun release(step: Int, velocity: Offset, height: Float) {
        animation?.cancel()
        liftingTo = if (step != 0) ids[(ids.indexOf(first) + step).mod(ids.size)] else null
        animation = scope.launch {
            if (step != 0) {
                direction = step
                val lift = -step * height * .90f
                if (abs(offset.y) < abs(lift)) {
                    val duration = (abs(offset.y - lift) * 155f / height).toInt().coerceIn(25, 125)
                    animate(offset.y, lift, animationSpec = tween(duration)) { value, _ ->
                        offset = offset.copy(y = value)
                    }
                }
                finishLift()
            }
            val initial = offset
            val carry = if (step == 0) velocity else Offset(velocity.x, 0f)
            val response = if (step == 0) .255 else if (step > 0) .31 else .28
            val spring = SpringMotion(.9, response)
            val duration = if (step == 0) .34f else .48f
            val start = withFrameNanos { it }
            var elapsed = 0f
            while (elapsed < duration) {
                elapsed = (withFrameNanos { it } - start) / 1_000_000_000f
                offset = initial * (1f - spring.progress(elapsed)) + carry * spring.impulse(elapsed)
                if (step != 0) transfer = spring.progress(elapsed).coerceIn(0f, 1f)
            }
            offset = Offset.Zero
            departing = null
            transfer = 0f
            scheduleCollapse()
        }
    }

    fun depth(id: Long): Int = ((ids.indexOf(id) - ids.indexOf(first)) * direction).mod(ids.size)

    fun previousDepth(rank: Int) = if (departing == null) rank else (rank + 1) % ids.size
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun WidgetStack(
    ui: Interactions, stack: Item, front: Item, width: Dp, height: Dp,
    now: LocalDateTime, weather: Weather?, modifier: Modifier,
) {
    val members = ui.launcherState.workspace.children(stack.id)
    if (ui.stackPanel?.id == stack.id) return
    if (members.size == 1) {
        Box(Modifier.at(ui.geometry.cellBounds(stack), ui.geometry)) {
            Box(modifier) { StackWidgetContent(ui, members.first(), width, height, now, weather) }
        }
        return
    }
    if (members.isEmpty()) return
    val ids = members.map { it.id }
    val scope = rememberCoroutineScope()
    val swipe = remember(stack.id, ids) {
        StackSwipe(ids, front.id, scope) { id -> ui.home.edit { it.selectStackWidget(stack.id, id) } }
    }
    DisposableEffect(swipe) { onDispose { swipe.dispose() } }
    val cardWidth = width.value * ui.geometry.density
    val cardHeight = height.value * ui.geometry.density
    val unit = ui.geometry.unit
    val screenWidth = ui.geometry.size.width.toFloat()
    val screenHeight = ui.geometry.size.height.toFloat()
    val layout = StackLayout.forItem(stack)
    val large = LocalConfiguration.current.smallestScreenWidthDp >= 600
    val threshold = layout.expandThreshold(large, large && ui.activity.assistant.overlap, screenWidth > screenHeight)
    val expandDistance = cardHeight * threshold
    val next = stringResource(R.string.next_widget)
    val previous = stringResource(R.string.previous_widget)
    val expand = stringResource(R.string.expand_stack)
    val ink = LocalHomeInk.current
    val active = ui.activePage == stack.cell.screen
    var onArrival by remember { mutableStateOf(false) }
    LaunchedEffect(active, ids) {
        onArrival = active
        if (active) {
            delay(1500)
            onArrival = false
        }
    }
    val spread by animateFloatAsState(
        if ((ui.editing || swipe.exposed || ui.mergeTarget == stack.id) && ui.menu == null) 1f else 0f,
        spring(.85f, 450f), label = "Stack spread",
    )
    val dots by animateFloatAsState(if (onArrival || swipe.exposed || ui.editing) 1f else 0f, label = "Stack indicator")
    val shape = RoundedRectangle(workspaceRadius(stack, width, height))
    val input = Modifier.pointerInput(swipe, ui.editing, ui.menu?.id, cardWidth, cardHeight,
        unit, screenWidth, screenHeight, expandDistance, layout) {
        if (ui.editing || ui.menu != null) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (ui.inModal || ui.showingDrawer || ui.folderId != null) return@awaitEachGesture
            val tracking = VelocityTracker()
            val dragSlop = 20f * unit
            var start: Offset? = null
            var carry = Offset.Zero
            var released = false
            var lastPosition = down.position
            fun sample(time: Long, position: Offset) {
                if (position == lastPosition) return
                lastPosition = position
                tracking.addPosition(time, position)
                val delta = position - down.position
                if (start == null && abs(delta.y) >= dragSlop) {
                    swipe.start()
                    start = position
                    carry = swipe.offset
                }
            }
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val touch = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (touch.isConsumed || event.changes.size > 1) break
                    val delta = touch.position - down.position
                    if (start == null) {
                        if (!touch.pressed || abs(delta.x) > maxOf(abs(delta.y), viewConfiguration.touchSlop)) break
                    }
                    for (point in touch.historical) sample(point.uptimeMillis, point.position)
                    sample(touch.uptimeMillis, touch.position)
                    val origin = start ?: continue
                    touch.consume()
                    // Preserve the presentation offset but measure the fling
                    // from this pointer's travel, independent of spring phase.
                    val travel = touch.position - origin
                    val displacement = travel + carry
                    swipe.move(displacement)
                    val distance = hypot(
                        stackFriction(displacement.x, screenWidth), stackFriction(displacement.y, screenHeight),
                    )
                    if (touch.pressed && distance >= expandDistance) {
                        if (abs(tracking.calculateVelocity().y) >= 3000f) continue
                        val captured = ids.associateWith { id ->
                            val depth = swipe.depth(id)
                            stackPose(displacement, depth.toFloat(), depth, cardWidth,
                                cardHeight, screenHeight, unit, screenWidth, layout)
                        }
                        ui.haptic()
                        released = true
                        ui.showStack(stack, false, captured)
                        break
                    }
                    if (!touch.pressed) {
                        tracking.addPosition(touch.uptimeMillis, touch.position)
                        val speed = tracking.calculateVelocity()
                        val step = stackStep(travel.y / unit, speed.y / unit, cardHeight / unit)
                        swipe.release(step, Offset(speed.x, speed.y), cardHeight)
                        released = true
                        break
                    }
                }
            } finally {
                if (start != null && !released) swipe.release(0, Offset.Zero, cardHeight)
            }
        }
    }
    fun advance(step: Int): Boolean {
        swipe.start()
        swipe.release(step, Offset.Zero, cardHeight)
        return true
    }
    // A stack owns its whole grid slot, including the page dots and title.
    val cell = ui.geometry.cellBounds(stack)
    Box(Modifier.at(cell, ui.geometry).zIndex(if (swipe.exposed) 2f else .01f).then(input).semantics {
        customActions = listOf(
            CustomAccessibilityAction(next) { advance(1) },
            CustomAccessibilityAction(previous) { advance(-1) },
            CustomAccessibilityAction(expand) { ui.showStack(stack, false); true },
        )
    }) {
        Box(modifier) {
            for (member in members) {
                val rank = swipe.depth(member.id)
                val outgoing = swipe.departing == member.id
                // Start loading the hidden fourth member as soon as the drag
                // separates the cards. Its MAML host moves into the panel.
                val last = if (swipe.exposed) 3 else 2
                if (rank > last && !outgoing) continue
                key(member.id) {
                    val z = -rank.toFloat()
                    val touch = if (rank == 0) Modifier else Modifier.clearAndSetSemantics {}
                    val pose by remember(swipe, member.id, rank, cardHeight, screenWidth, screenHeight, width, unit, layout) {
                        derivedStateOf {
                            fun at(layer: Int) = stackPose(swipe.offset, layer * spread, layer, cardWidth,
                                cardHeight, screenHeight, unit, screenWidth, layout)
                            val previous = swipe.previousDepth(rank)
                            if (previous == rank) at(rank) else at(previous).toward(at(rank), swipe.transfer)
                        }
                    }
                    Box(Modifier.fillMaxSize().zIndex(z).graphicsLayer {
                        val frame = pose
                        translationX = frame.x
                        translationY = frame.y
                        rotationZ = frame.tilt
                        scaleX = frame.scale
                        scaleY = scaleX
                        alpha = frame.opacity * if (rank == 0) 1f else spread.coerceIn(0f, 1f)
                        // Mask the card first. The returning layer's blur must
                        // extend beyond its rounded outline as it moves behind.
                        if (alpha > 0f) stackBlur(frame.blurSigma, unit)
                    }.clip(shape).then(touch)) {
                        // The swipe changes the live front before persistence completes.
                        StackWidgetContent(ui, member, width, height, now, weather, visible = rank == 0)
                    }
                }
            }
            Canvas(Modifier.fillMaxSize().zIndex(1f)) {
                val count = members.size
                val selected = ids.indexOf(swipe.first)
                val gap = 8.dp.toPx()
                val x = size.width + 10.dp.toPx()
                val opacity = dots.coerceIn(0f, 1f)
                for (i in 0 until count) {
                    val y = size.height * .5f + (i - (count - 1) * .5f) * gap
                    drawCircle(ink.copy(alpha = opacity * if (i == selected) 1f else .35f), 2.2.dp.toPx(), Offset(x, y))
                }
            }
        }
    }
}
