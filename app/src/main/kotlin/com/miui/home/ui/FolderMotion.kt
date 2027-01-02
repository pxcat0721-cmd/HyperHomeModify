package com.miui.home.ui

import android.view.Choreographer
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import com.miui.home.recents.SpringMotion
import com.miui.home.MotionScene
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Preview, grid, title and wallpaper run on one clock, with independent responses. */
@Stable
internal class FolderMotion {
    private class Track(val opening: SpringMotion, val closing: SpringMotion) {
        var value by mutableFloatStateOf(0f)
            private set
        private var velocity = 0f

        fun update(seconds: Float, open: Boolean) {
            val spring = if (open) opening else closing
            val target = if (open) 1f else 0f
            val next = spring.position(seconds, value, target, velocity)
            velocity = spring.velocity(seconds, value, target, velocity)
            value = next.coerceIn(0f, 1f)
        }

        fun snap(amount: Float) {
            velocity = 0f
            value = amount
        }
    }

    private val returning = SpringMotion(1.0, .28)
    private val grid = Array(11) { Track(SpringMotion(1.0, .28 + it * .02), returning) }
    private val blur = Track(SpringMotion(1.0, .40), SpringMotion(1.0, .40))
    private val glass = Track(SpringMotion(1.0, .32), returning)
    private val tracks = grid.toList() + blur + glass
    private var elapsed by mutableFloatStateOf(0f)
    private var open by mutableStateOf(false)
    private var playback = 0
    private var plateDistance = 0f
    private var titleStart = 0f
    private var plateStart = 1f
    private var labelStart = 0f
    private var previewStart = 0f
    private var extraStart = FloatArray(10)
    var expanded by mutableStateOf(false)
        private set

    val backdrop get() = blur.value
    val plate get() = glass.value
    val titlePosition get() = grid[0].value
    val plateAlpha get() = when {
        open -> plateStart * (1f - sineOut(elapsed / .08f))
        plateDistance > .001f -> 1f - (1f - plateStart) * (plate / plateDistance).coerceIn(0f, 1f)
        else -> 1f - plate
    }
    val titleAlpha get() = if (open) reveal(titleStart, ((elapsed - .05f) / .2f).coerceIn(0f, 1f))
        else titleStart * (1f - sineOut(elapsed / .05f))
    val labelAlpha get() = if (open) reveal(labelStart, sineOut(elapsed / .15f))
        else labelStart * (1f - sineOut(elapsed / .10f))
    val artworkMix get() = if (open) reveal(previewStart, sineOut(elapsed / .10f))
        else previewStart * (1f - sineOut(elapsed / .065f))

    fun position(row: Int, column: Int) = grid[(row + column).coerceAtMost(grid.lastIndex)].value

    fun extraAlpha(index: Int, column: Int): Float {
        val phase = (index + column).coerceIn(0, extraStart.lastIndex)
        return extraAlpha(phase)
    }

    private fun extraAlpha(phase: Int): Float {
        if (!open) return extraStart[phase] * (1f - sineOut(elapsed / .10f))
        val t = ((elapsed - phase * .005f) / .15f).coerceIn(0f, 1f)
        return reveal(extraStart[phase], 1f - cos(t * PI / 2).toFloat())
    }

    private fun sineOut(t: Float) = sin(t.coerceIn(0f, 1f) * PI / 2).toFloat()
    private fun reveal(from: Float, fraction: Float) = from + (1f - from) * fraction

    // Back may start before the staggered icon rows and the blur have converged.
    fun predictiveClose(): (Float) -> Unit {
        val values = FloatArray(tracks.size) { tracks[it].value }
        val title = titleAlpha
        val label = labelAlpha
        val preview = artworkMix
        val background = plateAlpha
        val extras = FloatArray(extraStart.size) { extraAlpha(it) }
        return { progress ->
            val remaining = (1f - progress).coerceIn(.12f, 1f)
            playback++
            expanded = false
            open = false
            tracks.forEachIndexed { index, track -> track.snap(values[index] * remaining) }
            titleStart = title * remaining
            labelStart = label * remaining
            previewStart = preview * remaining
            plateStart = 1f - (1f - background) * remaining
            plateDistance = plate
            for (index in extras.indices) extraStart[index] = extras[index] * remaining
            elapsed = 0f
        }
    }

    fun seek(amount: Float) {
        playback++
        expanded = amount == 1f
        tracks.forEach { it.snap(amount) }
        titleStart = amount
        labelStart = amount
        previewStart = amount
        plateStart = 1f - amount
        plateDistance = amount
        extraStart.fill(amount)
        elapsed = 0f
    }

    internal fun retarget(expand: Boolean) {
        titleStart = titleAlpha
        plateStart = plateAlpha
        plateDistance = plate
        labelStart = labelAlpha
        previewStart = artworkMix
        extraStart = FloatArray(extraStart.size) { extraAlpha(it) }
        open = expand
        expanded = false
        elapsed = 0f
    }

    internal fun step(seconds: Float) {
        if (seconds <= 0f) return
        tracks.forEach { it.update(seconds, open) }
        elapsed += seconds
    }

    private suspend fun nextRenderDeadline(): Long = suspendCancellableCoroutine { frame ->
        val clock = Choreographer.getInstance()
        val callback = Choreographer.VsyncCallback { data ->
            frame.resume(data.preferredFrameTimeline.deadlineNanos)
        }
        clock.postVsyncCallback(callback)
        frame.invokeOnCancellation { clock.removeVsyncCallback(callback) }
    }

    suspend fun play(expand: Boolean, speed: Float, requestedAt: Long? = null) {
        MotionScene.Folder.start().use { animate(expand, speed, requestedAt) }
    }

    private suspend fun animate(expand: Boolean, speed: Float, requestedAt: Long?) {
        val token = ++playback
        retarget(expand)
        var last = System.nanoTime()
        // Start at the interruption and sample the grid at each app render
        // deadline. The window and grid share the later compositor pass.
        if (requestedAt != null) step((last - requestedAt) / 1_000_000_000f / speed)
        val duration = if (expand) .625f else .425f
        while (elapsed < duration) {
            val timestamp = if (requestedAt == null) withFrameNanos { it } else nextRenderDeadline()
            val frame = maxOf(last, timestamp)
            if (token != playback) return
            val seconds = (frame - last) / 1_000_000_000f
            step(seconds / speed)
            last = frame
        }
        seek(if (expand) 1f else 0f)
    }
}
