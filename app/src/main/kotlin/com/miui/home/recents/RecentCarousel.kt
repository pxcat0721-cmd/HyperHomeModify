package com.miui.home.recents

import android.animation.ValueAnimator
import android.graphics.Rect
import android.graphics.RectF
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
import com.miui.home.HomeApplication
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
    home: HomeApplication,
    allowDeckHome: Boolean,
    radius: Float,
    leaving: Set<Int>,
    durationScale: Float = 1f,
    modifier: Modifier = Modifier,
    visibility: () -> Float = { 1f },
    lifts: Map<Int, Float>? = null,
    onScrollTick: () -> Unit = {},
    content: @Composable (RecentTask, Int, Modifier, () -> Float) -> Unit,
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
    val host = home.overviewMotion
    val windows = home.transitions.motion
    var animation by remember { mutableStateOf<Job?>(null) }
    var page by remember(initialPage, layout) {
        mutableFloatStateOf(layout.pageForIndex(initialPage.coerceIn(0, entries.lastIndex), entries.size))
    }
    val swipe = if (layout.iosDeck) host.deckHome else null
    val returningHome = layout.iosDeck && !interactive && drag == null && swipe == null
    if (returningHome) {
        LaunchedEffect(Unit) { animation?.cancel() }
    }
    LaunchedEffect(focusTask) {
        if (focusTask == null) return@LaunchedEffect
        val index = entries.indexOfFirst { it.id == focusTask }
        if (index >= 0) {
            animation?.cancel()
            page = layout.pageForIndex(index, entries.size)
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
    val ids = remember(entries, lifts != null) { if (lifts != null) entries.map { it.id } else emptyList() }
    if (layout.iosDeck && allowDeckHome && interactive && drag == null && leaving.isEmpty()) {
        DisposableEffect(layout, ids, direction, radius) {
            val start = { downX: Float ->
                animation?.cancel()
                val pull = IosDeckHome(layout, page, ids.size, direction, downX, radius)
                pull.takeIf { it.selected != null }?.also { host.deckHome = it }
            }
            host.beginDeckHome = start
            onDispose { if (host.beginDeckHome === start) host.beginDeckHome = null }
        }
    }
    if (swipe != null) {
        LaunchedEffect(swipe, layout, ids) {
            try {
                val task = entries.getOrNull(swipe.selected?.index ?: -1) ?: return@LaunchedEffect
                animateDeckHome(home, layout, swipe, task, radius)
            } finally {
                windows.clear(swipe)
                host.finishDeckHome(swipe)
            }
        }
    }
    var previousIds by remember(layout, initialPage) { mutableStateOf(ids) }
    LaunchedEffect(lastPage, ids, fillSpring) {
        if (layout.iosDeck && ids.size < previousIds.size) {
            animation?.cancel()
            val removed = previousIds.indexOfFirst { it !in ids }
            page = layout.pageAfterDeckRemoval(page, removed, previousIds.size).coerceAtMost(lastPage.toFloat())
        } else if (page > lastPage) {
            animation?.cancel()
            animation = scope.launch {
                animate(page, lastPage.toFloat(), animationSpec = fillSpring) { value, _ -> page = value }
            }
        }
        previousIds = ids
    }

    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val cardWidth = maxWidth * layout.scale
        // Keep one full off-screen card on both sides so a drag never exposes
        // a new snapshot before its image has been fetched.
        val range by remember(entries.size, layout, initialPage, interactive, leaving, drag, swipe) {
            derivedStateOf {
                val first = (page.toInt() - 2).coerceAtLeast(0)
                val neighbors = interactive || returningHome || swipe != null || leaving.isNotEmpty() || (drag?.neighborOpacity ?: 0f) > .1f
                val extra = if (!neighbors) 2 else if (stack) 5 else 3
                val last = minOf(entries.lastIndex, page.roundToInt() + extra)
                first..last
            }
        }
        val area = Modifier.fillMaxSize()
        val scrollTick by rememberUpdatedState(onScrollTick)
        fun setScrollPage(next: Float) {
            val prevSlot = page.roundToInt().coerceIn(0, lastPage)
            val nextSlot = next.roundToInt().coerceIn(0, lastPage)
            page = next
            if (!layout.iosDeck && prevSlot != nextSlot && lastPage > 0) scrollTick()
        }
        val gestures = if (!interactive || swipe != null) area else area.pointerInput(layout, lastPage, rtl) {
            fun position(x: Float) = if (rtl) layout.width - x else x
            fun settle(velocity: Float, travel: Float) {
                val fling = RecentFling(layout, page, velocity, lastPage, travel)
                animation = scope.launch {
                    if (fling.duration > 0f) {
                        val duration = (fling.duration * 1000).roundToInt().coerceAtLeast(1)
                        animate(0f, fling.duration, animationSpec = tween(duration, easing = LinearEasing)) { t, _ ->
                            setScrollPage(fling.position(t))
                        }
                    } else if (layout.iosDeck) {
                        page = fling.target
                    } else if (fling.target != page) {
                        animate(page, fling.target, fling.velocity, spring(1f, 246.74f)) { value, _ ->
                            setScrollPage(value)
                        }
                    }
                }
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val interrupted = layout.iosDeck && animation?.isActive == true
                if (interrupted) animation?.cancel()
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                val first = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                if (first == null) {
                    if (interrupted && animation?.isActive != true) settle(0f, 0f)
                    return@awaitEachGesture
                }
                animation?.cancel()
                host.takeCards()
                val start = page
                val downX = position(down.position.x)
                val deckDrag = if (layout.iosDeck) IosDeckDrag(
                    layout, lastPage, start, downX, position(first.position.x), first.uptimeMillis,
                ) else null
                fun track(x: Float, time: Long) = deckDrag?.move(x, time)
                    ?: layout.dragPage(start, downX, x, lastPage)
                var lastTime = first.uptimeMillis
                tracker.addPosition(first.uptimeMillis, first.position)
                setScrollPage(track(position(first.position.x), first.uptimeMillis))
                val released = horizontalDrag(first.id) { change ->
                    lastTime = change.uptimeMillis
                    tracker.addPosition(lastTime, change.position)
                    setScrollPage(track(position(change.position.x), lastTime))
                    change.consume()
                }
                val upTime = currentEvent.changes.first().uptimeMillis
                val fingerSpeed = if (released && upTime - lastTime < 60) tracker.calculateVelocity().x * direction else 0f
                val velocity = deckDrag?.releaseSpeed(fingerSpeed, upTime) ?: fingerSpeed
                val travel = if (released && velocity == 0f && deckDrag != null) deckDrag.direction else velocity
                settle(velocity, travel)
            }
        }
        val deck = if (layout.iosDeck && drag == null && swipe == null) Modifier.graphicsLayer {
            val hidden = (1f - visibility()).coerceIn(0f, 1f)
            if (hidden > 0f) translationX = -direction * layout.deckExitDistance(page, lastPage + 1) * hidden
        } else Modifier
        Box(gestures.then(deck), contentAlignment = Alignment.Center) {
            val opening = if (layout.iosDeck) windows.openingTask?.let { id ->
                entries.indexOfFirst { it.contains(id) }.takeIf { it >= 0 }
            } else null
            // Preserve task identity across the moving preload window. A departing
            // card owns its dismissal until the task service has answered.
            entries.forEachIndexed { index, task ->
                key(task.id) {
                    val isLeaving = task.id in leaving
                    val wasVisible = remember { mutableStateOf(false) }
                    val show = when {
                        layout.iosDeck -> slots[index] in range || isLeaving
                        isLeaving -> wasVisible.value
                        else -> slots[index] in range
                    }
                    SideEffect { wasVisible.value = show }
                    if (show) {
                        val targetSlot = slots[index].toFloat()
                        val frozenRank = remember { mutableFloatStateOf(targetSlot) }
                        if (!isLeaving) frozenRank.floatValue = targetSlot
                        val targetRank = frozenRank.floatValue
                        val enteringAfterRemoval = !layout.iosDeck && !isLeaving && leaving.isNotEmpty() && index > slots[index]
                        val maxStart = if (stack) 4f else 2f
                        val startRank = if (enteringAfterRemoval) minOf(index.toFloat(), page + maxStart) else targetRank
                        val placement = if (layout.iosDeck) null else remember { Animatable(startRank) }
                        val enterAlpha = if (layout.iosDeck) null else remember { Animatable(if (enteringAfterRemoval) 0f else 1f) }
                        if (placement != null) {
                            LaunchedEffect(targetRank, fillSpring) {
                                if (placement.value != targetRank) {
                                    placement.animateTo(targetRank, fillSpring, initialVelocity = placement.velocity)
                                }
                            }
                        }
                        if (enterAlpha != null) {
                            LaunchedEffect(fillSpring) {
                                if (enterAlpha.value < 1f) enterAlpha.animateTo(1f, fillSpring)
                            }
                        }
                        val shiftBy = if (lifts != null) remember(ids, index, lifts, initialPage, layout) {
                            derivedStateOf {
                                var delta = 0f
                                lifts.forEach { (id, fraction) ->
                                    val removed = ids.indexOf(id)
                                    if (removed >= 0 && removed != index) {
                                        val next = layout.pageAfterDeckRemoval(page, removed, ids.size)
                                        delta += (page - next - if (removed < index) 1f else 0f) * fraction
                                    }
                                }
                                delta
                            }
                        } else null
                        val moving = swipe?.cards?.firstOrNull { it.index == index }
                        Box(Modifier.width(cardWidth).zIndex(-index.toFloat()).graphicsLayer {
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            if (swipe != null) {
                                val pose = moving?.pose
                                alpha = pose?.alpha ?: 0f
                                if (pose != null) {
                                    scaleX = pose.width / layout.cardWidth
                                    scaleY = pose.height / layout.cardHeight
                                    translationX = pose.x - layout.width * .5f
                                    translationY = pose.y - layout.height * .5f - layout.header * scaleY * .5f
                                }
                                return@graphicsLayer
                            }
                            val rank = placement?.value ?: index.toFloat()
                            val delta = shiftBy?.value ?: 0f
                            val depth = layout.depth(rank + delta, page, lastPage + 1)
                            val shift = if (delta == 0f) layout.shift(rank, page, depth, lastPage + 1)
                                else layout.interpolatedDeckShift(rank, page, delta, lastPage + 1)
                            translationX = shift * direction
                            scaleX = layout.magnification(depth)
                            scaleY = scaleX
                            translationY = layout.centerY - layout.height / 2 -
                                if (layout.iosDeck) layout.header * scaleY / 2f else 0f
                            alpha = layout.cardAlpha(index, depth) * (enterAlpha?.value ?: 1f)
                            if (returningHome && !layout.deckCardVisible(shift, scaleX, alpha)) {
                                alpha = 0f
                                return@graphicsLayer
                            }
                            val entering = layout.iosDeck && drag?.fromHome == false && index == 0
                            val pose = if (entering || index == opening) windows.liveTaskPose(task.id) else null
                            if (pose != null) {
                                scaleX = pose.width / layout.cardWidth
                                scaleY = pose.height / layout.cardHeight
                                translationX = pose.x - layout.width * .5f
                                translationY = pose.y - layout.height * .5f - layout.header * scaleY * .5f
                            } else if (opening != null) {
                                val t = windows.taskExpansion
                                val stride = layout.width + IOS_DECK_COPLANAR_GAP_DP * layout.unit
                                translationX += (direction * (opening - index) * stride - translationX) * t
                                val full = 1f / layout.scale
                                translationY -= (layout.header * full * .5f + translationY) * t
                                scaleX += (full - scaleX) * t
                                scaleY = scaleX
                            } else if (drag != null) {
                                enterOverview(layout, drag, index, rtl)
                            }
                        }) {
                            content(task, index, Modifier.fillMaxWidth()) {
                                val rank = placement?.value ?: index.toFloat()
                                val settling = drag?.settling?.coerceIn(0f, 1f) ?: 1f
                                layout.depth(rank + (shiftBy?.value ?: 0f), page, lastPage + 1) * settling
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Keep the scroll view frozen at its presentation offset until the gesture gives it back. */
private suspend fun animateDeckHome(
    home: HomeApplication,
    layout: RecentLayout,
    swipe: IosDeckHome,
    task: RecentTask,
    radius: Float,
) {
    val card = swipe.selected ?: return
    val durationScale = ValueAnimator.getDurationScale().coerceAtLeast(.01f)
    var last = System.nanoTime()
    var restoring = 0f
    var idle = 0f
    while (swipe.destinationHome != true) {
        if (swipe.hasInput()) idle = 0f
        if (idle > .5f && swipe.destinationHome == null) {
            swipe.awaitInput()
            last = System.nanoTime()
            idle = 0f
        }
        val frame = withFrameNanos { it }
        val dt = (frame - last).coerceAtLeast(0L) / (1_000_000_000f * durationScale)
        last = frame
        idle += dt
        swipe.advance(dt)
        if (swipe.destinationHome == false) {
            restoring += dt
            if (restoring >= .48f) return
        }
    }
    val source = card.sample
    val target = home.transitions.iconTarget(task.id, task.packageName, task.userId, task.component)
    val bounds = target?.bounds
    val end = if (bounds != null) {
        val corner = target.widget?.rounding ?: IOS_TRANSITION_ICON_ROUNDING
        WindowPose.frame(RectF(bounds), minOf(bounds.width(), bounds.height()) * corner, 0f)
    } else {
        noSourcePose(Rect(0, 0, layout.width.roundToInt(), layout.height.roundToInt()), WindowCorners(radius / layout.scale))
    }
    val zoom = TransitionMotion(opening = false, relativeY = end.y / layout.height, ios = true)
    val start = last
    while (true) {
        val t = withFrameNanos { (it - start).coerceAtLeast(0L) / (1_000_000_000f * durationScale) }
        swipe.flyOutNeighbors(t)
        val pose = zoom.travel(t, source, end)
        card.pose = target?.translated(pose) ?: pose
        if (target != null) {
            home.transitions.motion.window(swipe, task.id, task.packageName, card.pose, 0f, target = target)
        }
        if (t >= zoom.duration) return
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
        alpha *= if (layout.iosDeck) ((clamped - .92f) * 12.5f).coerceIn(0f, 1f)
            else ((clamped - .65f) / .35f).coerceIn(0f, 1f)
        return
    }
    val initial = 1f - amount
    val direction = if (rtl) -1f else 1f
    if (layout.iosDeck) {
        val gap = IOS_DECK_COPLANAR_GAP_DP * layout.unit
        val card = drag.scale * layout.width
        val stride = (layout.width + gap) * drag.scale
        val revealed = if (drag.fromHome) {
            drag.left * layout.width - card * .5f - index * stride
        } else {
            val leading = if (rtl) 1f - drag.left - drag.scale else drag.left
            leading * layout.width + card * .5f - index * stride
        }
        val fly = if (drag.fromHome) 1f else drag.neighborOpacity
        val offscreen = maxOf(.8f, drag.scale)
        val startX = revealed * fly - layout.width * offscreen * .5f * (1f - fly)
        val startScale = (offscreen + (drag.scale - offscreen) * fly) / layout.scale
        val startY = layout.height * (.5f + (drag.centerY - .5f) * fly) - layout.header * startScale * .5f
        translationX = translationX * amount + direction * (startX - centerX) * initial
        translationY = translationY * amount + (startY - centerY) * initial
        scaleX = (scaleX * amount + startScale * initial).coerceAtLeast(.01f)
        scaleY = scaleX
        return
    }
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
