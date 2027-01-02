package com.miui.home.recents

import com.miui.home.MotionScene

import android.animation.ValueAnimator
import android.app.Service
import android.os.SystemClock
import android.view.animation.LinearInterpolator
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.core.animation.doOnEnd
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.miui.home.HomeApplication
import com.miui.home.home
import com.miui.home.model.HomeState
import com.miui.home.model.Preference
import com.miui.home.ui.AppIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

@Stable
class SwitchPreview internal constructor(
    val tasks: Map<Int, RecentTask>,
    internal val repository: TaskRepository,
) {
    var position by mutableFloatStateOf(0f)
}

@Composable
fun SwitchPreviewLayer(app: HomeApplication, state: HomeState) {
    val preview by app.switchPreview.collectAsStateWithLifecycle()
    val deck = preview ?: return
    val center by remember(deck) { derivedStateOf { deck.position.roundToInt() } }
    val shape = app.screenCorners().shape()
    for (index in center - 1..center + 1) {
        if (index == 0) continue // Shell supplies the live foreground window.
        val task = deck.tasks[index] ?: continue
        key(deck, task.id) {
            val image by produceState<TaskPreview?>(null, task.id) { value = deck.repository.snapshot(task) }
            val blurred = task.blurred(state.entries(Preference.BLURRED))
            Box(Modifier.fillMaxSize().graphicsLayer {
                translationX = (deck.position - index) * (size.width + 9.dp.toPx())
            }.clip(shape).background(Color(0xFF26262A)), contentAlignment = Alignment.Center) {
                val frame = image
                if (frame != null) {
                    TaskPreviewImage(frame, task.title, blurred)
                } else task.app?.let { AppIcon(it, 52.dp) }
            }
        }
    }
}

/** One Shell gesture covers all direction changes until a task actually settles. */
internal class QuickSwitch(private val service: Service, private val swipe: SwipeUpTransition) {
    private val app = service.home
    private val repository = TaskRepository(service)
    private val scope get() = app.scope
    private var lookup: Job? = null
    private var removePreview: Job? = null
    private var animator: ValueAnimator? = null
    private val history = SwitchHistory()
    private var deck: SwitchPreview? = null
    private var switchScene: AutoCloseable? = null
    private var width = 1f
    private var position = 0f
    private var base = 0f
    private var destination = 0
    private var minimum = 0
    private var maximum = 0
    private var fromHome = false
    private var pendingSpeed: Float? = null
    private var shell = false
    var tracking = false
        private set

    val inFlight get() = animator != null || tracking || pendingSpeed != null

    fun begin(x: Float, dx: Float, displayWidth: Int) {
        if (pendingSpeed != null || animator != null && deck != null) {
            stopAnimator()
            pendingSpeed = null
            tracking = true
            base = position
            move(dx)
            return
        }
        cancel()
        switchScene = MotionScene.Switch.start()
        fromHome = app.desktopFocused
        width = (displayWidth + 9 * service.resources.displayMetrics.density).coerceAtLeast(1f)
        position = 0f
        base = 0f
        destination = 0
        minimum = -1
        maximum = 1
        tracking = true
        shell = !fromHome && swipe.start(x)
        lookup = scope.launch(Dispatchers.Main.immediate) {
            val recent = runCatching { withTimeoutOrNull(650) { repository.tasks() } }.getOrNull().orEmpty()
            ensureActive()
            if (!tracking && pendingSpeed == null) return@launch
            val ids = recent.map { it.id }
            history.begin(ids, fromHome, SystemClock.uptimeMillis())
            val cards = recent.associateBy { history.offset(it.id) }
            minimum = minOf(0, cards.keys.minOrNull() ?: 0)
            maximum = maxOf(0, cards.keys.maxOrNull() ?: 0)
            val next = SwitchPreview(cards, repository)
            deck = next
            app.switchPreview.value = next
            update()
            lookup = null
            pendingSpeed?.let(::settle)
        }
        move(dx)
    }

    fun move(dx: Float) {
        val desired = base + dx / width
        val limit = desired.coerceIn(minimum.toFloat(), maximum.toFloat())
        position = limit + (desired - limit).coerceIn(-1f, 1f) * .18f
        update()
    }

    private fun update() {
        deck?.position = position
        if (shell) swipe.slide(position)
        val amount = if (fromHome) abs(position) * 3.2f else 1f
        app.transitions.motion.frame(this, amount)
    }

    fun release(commit: Boolean, velocity: Float) {
        val step = when {
            !commit -> 0
            position > base -> 1
            else -> -1
        }
        destination += step
        val speed = (velocity / width).coerceIn(-8f, 8f)
        // A second DOWN may regrab the preview before the binder query returns.
        tracking = false
        if (lookup?.isActive == true) pendingSpeed = speed else settle(speed)
    }

    private fun settle(speed: Float) {
        tracking = false
        pendingSpeed = null
        destination = destination.coerceIn(minimum, maximum)
        val end = destination.toFloat()
        val from = position
        val rate = app.state.value?.durationScale ?: 1f
        val motion = SpringMotion(.91, .32)
        val animation = ValueAnimator.ofFloat(0f, .46f)
        animator = animation
        animation.duration = (460f * rate).toLong()
        animation.interpolator = LinearInterpolator()
        animation.addUpdateListener {
            position = if (it.animatedFraction >= 1f) end else motion.position(it.animatedValue as Float, from, end, speed)
            update()
        }
        animation.doOnEnd {
            animator = null
            val task = deck?.tasks?.get(destination)
            if (destination == 0 || task == null) {
                if (shell) swipe.finishSlide(false)
                shell = false
                discard()
            } else launch(task, null)
        }
        animation.start()
    }

    fun takeVertical(x: Float): Boolean {
        if (!inFlight) return false
        stopAnimator()
        tracking = false
        lookup?.cancel()
        pendingSpeed = null
        val nearest = position.roundToInt().coerceIn(minimum, maximum)
        val task = deck?.tasks?.get(nearest)
        if (nearest != 0 && task != null && shell) {
            destination = nearest
            return launch(task, x)
        }
        val retained = shell && swipe.takeSlide(x)
        shell = false
        discard()
        return retained
    }

    private fun launch(task: RecentTask, finger: Float?): Boolean {
        val active = deck ?: return false
        val offset = (position - destination) * width
        val reuse = shell && task.panes.isEmpty() && swipe.requestSlideTask(task.id, offset, finger) { clear(active) }
        if (!reuse && shell) swipe.finishSlide(true)
        shell = false
        val options = app.transitions.handoffOptions { clear(active) }
        if (!repository.open(task, options.toBundle())) {
            if (reuse) swipe.finishSlide(false)
            clear(active)
            return false
        }
        history.switched(task.id, SystemClock.uptimeMillis())
        removePreview = scope.launch(Dispatchers.Main.immediate) {
            delay(800)
            clear(active)
        }
        return reuse
    }

    private fun clear(active: SwitchPreview) {
        if (active === deck) discard()
    }

    private fun discard() {
        switchScene?.close()
        switchScene = null
        val active = deck
        if (active != null) app.switchPreview.compareAndSet(active, null)
        app.transitions.motion.clear(this)
        deck = null
        removePreview?.cancel()
        removePreview = null
        repository.release()
    }

    private fun stopAnimator() {
        animator?.removeAllListeners()
        animator?.removeAllUpdateListeners()
        animator?.cancel()
        animator = null
    }

    fun cancel() {
        tracking = false
        pendingSpeed = null
        lookup?.cancel()
        lookup = null
        stopAnimator()
        if (shell) swipe.finishSlide(false)
        shell = false
        discard()
    }

    fun resetHistory() {
        history.reset()
    }
}
