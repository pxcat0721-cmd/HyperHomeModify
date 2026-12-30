package com.miui.home.recents

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun RecentCarousel(
    entries: List<RecentTask>,
    layout: RecentLayout,
    initialPage: Int,
    focusTask: Int?,
    drag: OverviewDrag?,
    interactive: Boolean,
    takeCards: () -> Unit,
    leaving: Set<Int>,
    durationScale: Float = 1f,
    modifier: Modifier = Modifier,
    onScrollTick: () -> Unit = {},
    content: @Composable (RecentTask, Modifier, () -> Float) -> Unit,
) {
    if (entries.isEmpty()) return
    val stack = layout.stack
    val speed = durationScale.coerceAtLeast(.01f)
    val fillSpring = remember(speed) {
        spring<Float>(RecentLayout.FILL_DAMPING, RecentLayout.FILL_STIFFNESS / (speed * speed))
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val direction = if (rtl) -1f else 1f
    val scope = rememberCoroutineScope()
    var animation by remember { mutableStateOf<Job?>(null) }
    var page by remember(initialPage, stack) {
        mutableFloatStateOf(initialPage.coerceIn(0, entries.lastIndex).toFloat())
    }
    LaunchedEffect(focusTask) {
        if (focusTask == null) return@LaunchedEffect
        val index = entries.indexOfFirst { it.id == focusTask }
        if (index >= 0) {
            animation?.cancel()
            page = index.toFloat()
        }
    }
    val slots = remember(entries, leaving) {
        var slot = 0
        IntArray(entries.size) { index ->
            val rank = slot
            if (entries[index].id !in leaving) slot++
            rank
        }
    }
    val lastPage = (entries.count { it.id !in leaving } - 1).coerceAtLeast(0)
    LaunchedEffect(lastPage, fillSpring) {
        if (page > lastPage) {
            animation?.cancel()
            animation = scope.launch {
                animate(page, lastPage.toFloat(), animationSpec = fillSpring) { value, _ -> page = value }
            }
        }
    }

    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val cardWidth = maxWidth * layout.scale
        // Keep one full off-screen card on both sides so a drag never exposes
        // a new snapshot before its image has been fetched.
        val range by remember(entries.size, stack, initialPage, interactive, leaving, drag) {
            derivedStateOf {
                val first = (page.toInt() - 2).coerceAtLeast(0)
                val neighbors = interactive || leaving.isNotEmpty() || (drag?.neighborOpacity ?: 0f) > .1f
                val extra = if (!neighbors) 2 else if (stack) 5 else 3
                val last = minOf(entries.lastIndex, page.roundToInt() + extra)
                first..last
            }
        }
        val area = Modifier.fillMaxSize()
        val takeCurrentCards by rememberUpdatedState(takeCards)
        val scrollTick by rememberUpdatedState(onScrollTick)
        fun setScrollPage(next: Float) {
            val prevSlot = page.roundToInt().coerceIn(0, lastPage)
            val nextSlot = next.roundToInt().coerceIn(0, lastPage)
            page = next
            if (prevSlot != nextSlot && lastPage > 0) scrollTick()
        }
        val gestures = if (!interactive) area else area.pointerInput(layout, lastPage, rtl) {
            fun position(x: Float) = if (rtl) layout.width - x else x
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                val first = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                    ?: return@awaitEachGesture
                animation?.cancel()
                takeCurrentCards()
                val start = page
                val downX = position(down.position.x)
                var lastTime = first.uptimeMillis
                tracker.addPosition(first.uptimeMillis, first.position)
                setScrollPage(layout.dragPage(start, downX, position(first.position.x), lastPage))
                val released = horizontalDrag(first.id) { change ->
                    lastTime = change.uptimeMillis
                    tracker.addPosition(lastTime, change.position)
                    setScrollPage(layout.dragPage(start, downX, position(change.position.x), lastPage))
                    change.consume()
                }
                val held = currentEvent.changes.first().uptimeMillis - lastTime >= 60
                val velocity = if (released && !held) tracker.calculateVelocity().x * direction else 0f
                val fling = RecentFling(layout, page, velocity, lastPage)
                animation = scope.launch {
                    if (fling.duration > 0f) {
                        val duration = (fling.duration * 1000).roundToInt().coerceAtLeast(1)
                        animate(0f, fling.duration, animationSpec = tween(duration, easing = LinearEasing)) { t, _ ->
                            setScrollPage(fling.position(t))
                        }
                    } else if (fling.target != page) {
                        animate(page, fling.target, fling.velocity, spring(1f, 246.74f)) { value, _ ->
                            setScrollPage(value)
                        }
                    }
                }
            }
        }
        Box(gestures, contentAlignment = Alignment.Center) {
            // Preserve task identity across the moving preload window. A departing
            // card owns its dismissal until the task service has answered.
            entries.forEachIndexed { index, task ->
                key(task.id) {
                    val isLeaving = task.id in leaving
                    val wasVisible = remember { mutableStateOf(false) }
                    val show = if (isLeaving) wasVisible.value else slots[index] in range
                    SideEffect { wasVisible.value = show }
                    if (show) {
                        val targetSlot = slots[index].toFloat()
                        val frozenRank = remember { mutableFloatStateOf(targetSlot) }
                        if (!isLeaving) frozenRank.floatValue = targetSlot
                        val targetRank = frozenRank.floatValue
                        val enteringAfterRemoval = !isLeaving && leaving.isNotEmpty() && index > slots[index]
                        val maxStart = if (stack) 4f else 2f
                        val startRank = if (enteringAfterRemoval) minOf(index.toFloat(), page + maxStart) else targetRank
                        val rank = remember { Animatable(startRank) }
                        val enterAlpha = remember { Animatable(if (enteringAfterRemoval) 0f else 1f) }
                        LaunchedEffect(targetRank, fillSpring) {
                            if (rank.value != targetRank) {
                                rank.animateTo(targetRank, fillSpring, initialVelocity = rank.velocity)
                            }
                        }
                        LaunchedEffect(fillSpring) {
                            if (enterAlpha.value < 1f) enterAlpha.animateTo(1f, fillSpring)
                        }
                        Box(Modifier.width(cardWidth).zIndex(-index.toFloat()).graphicsLayer {
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            val depth = layout.depth(rank.value, page, lastPage + 1)
                            translationX = layout.shift(rank.value, page, depth) * direction
                            translationY = layout.centerY - layout.height / 2
                            scaleX = layout.magnification(depth)
                            scaleY = scaleX
                            alpha = layout.cardAlpha(depth) * enterAlpha.value
                            if (drag != null) enterOverview(layout, drag, index, rtl)
                        }) {
                            content(task, Modifier.fillMaxWidth()) {
                                layout.depth(rank.value, page, lastPage + 1) * (drag?.settling?.coerceIn(0f, 1f) ?: 1f)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Keep the thumbnail anchored to the gesture, independently of the header and destination layout. */
internal fun GraphicsLayerScope.enterOverview(
    layout: RecentLayout, drag: OverviewDrag, index: Int, rtl: Boolean,
    centerX: Float = layout.width / 2, centerY: Float = layout.height / 2,
) {
    val amount = drag.settling
    val clamped = amount.coerceIn(0f, 1f)
    if (!drag.fromHome && index == 0) {
        alpha *= ((clamped - .65f) / .35f).coerceIn(0f, 1f)
        return
    }
    val initial = 1f - amount
    val direction = if (rtl) -1f else 1f
    val slot = if (drag.fromHome) index + 1 else index
    val startX = if (drag.fromHome) {
        val right = drag.left - drag.scale * (index + .5f)
        (if (rtl) 1f - right else right) * layout.width - direction * layout.dragGap(slot)
    } else {
        val edge = if (rtl) drag.left + drag.scale else drag.left
        edge * layout.width - direction * (drag.scale * (index - .5f) * layout.width + layout.dragGap(slot))
    }
    val startScale = drag.scale / layout.scale
    val startY = drag.centerY * layout.height - layout.header * startScale / 2 +
        layout.dragOffsetY(slot, drag.fraction)
    translationX = translationX * amount + (startX - centerX) * initial
    translationY = translationY * amount + (startY - centerY) * initial
    scaleX = (scaleX * amount + startScale * initial).coerceAtLeast(.01f)
    scaleY = scaleX
    val reveal = if (drag.fromHome) 1f else ((1f - drag.scale) * 7f - .45f).coerceIn(0f, 1f)
    alpha *= reveal * (1f - clamped) * drag.neighborOpacity + clamped
}
