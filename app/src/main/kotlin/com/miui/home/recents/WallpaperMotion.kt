package com.miui.home.recents

import android.app.KeyguardManager
import android.app.WallpaperManager
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Choreographer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.model.WallpaperZoomConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// BaseWallpaperElement supplies the lock screen's resting scale. The platform
// accepts the inverse zoom fraction, with a maximum magnification of 1.2.
internal fun wallpaperZoom(base: Float, position: Float): Float =
    if (base == 1f) position else (6f - base * (6f - position)).coerceIn(0f, 1f)

internal fun wallpaperPivotY(fullScreenAod: Boolean, alwaysOn: Boolean) =
    if (fullScreenAod && alwaysOn) .4f else .5f

internal fun wallpaperTarget(base: Float, target: Float, ios: Boolean): Float = base * when {
    ios -> if (target == WallpaperMotion.OVERVIEW) 1.1f else 1f
    target == WallpaperMotion.APP -> 1.14f
    target == WallpaperMotion.OVERVIEW -> 1.06f
    else -> 1f
}

class WallpaperMotion(private val app: HomeApplication) {
    private data class Frame(val zoom: Float? = HOME, val scroll: Boolean = false, val x: Float = 0f, val step: Float = 0f)
    private var baseScale = 1f
    private var commands = false
    private var lastTarget: Float? = null
    private var scene = HOME
    internal var pivotY by mutableFloatStateOf(.5f)
        private set

    private val power = app.getSystemService(PowerManager::class.java)!!
    private val keyguard = app.getSystemService(KeyguardManager::class.java)!!
    internal var keyguardOwnsWallpaper by mutableStateOf(false)
        private set

    private val manager = app.getSystemService(WallpaperManager::class.java)
    private val zoomMethod by lazy {
        runCatching {
            WallpaperManager::class.java.getMethod("setWallpaperZoomOut", IBinder::class.java, java.lang.Float.TYPE)
        }.getOrNull()
    }
    private val state = MutableStateFlow(Frame())
    private val thread = Dispatchers.IO.limitedParallelism(1)
    private var updates: Job? = null
    private val spring = WallpaperSpring()
    private val choreographer by lazy { Choreographer.getInstance() }
    private var frameTime = 0L
    var scale by mutableFloatStateOf(1f)
        private set
    var scrolling by mutableStateOf(false)
        private set
    internal var moving by mutableStateOf(false)
        private set
    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (token == null) return
            if (!power.isInteractive) return handOffToKeyguard()
            val durationScale = app.state.value?.durationScale ?: 1f
            val seconds = (frameTimeNanos - frameTime).coerceAtLeast(0) / 1_000_000_000f
            spring.advance(seconds / durationScale)
            frameTime = maxOf(frameTime, frameTimeNanos)
            // Keep integrating the spring at display cadence, including its
            // velocity on reversal. Publish when the outermost pixel has
            // moved by a quarter pixel, and always publish the endpoint.
            val zoom = wallpaperZoom(baseScale, spring.position)
            val next = 1f + (1f - zoom) * .2f
            val display = app.resources.displayMetrics
            val edge = maxOf(display.widthPixels, display.heightPixels) * .5f
            if (spring.settled || kotlin.math.abs(next - scale) * edge >= .25f) {
                scale = next
                if (!commands && app.trial == null) state.update { it.copy(zoom = zoom) }
            }
            moving = !spring.settled
            if (moving) choreographer.postFrameCallback(this)
        }
    }
    private var token: IBinder? = null
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            val resolver = app.contentResolver
            val enabled = Settings.Secure.getInt(resolver, SCROLL, -1) == 1
            scrolling = enabled
            pivotY = wallpaperPivotY(
                Settings.Secure.getInt(resolver, FULL_AOD, -1) == 1,
                Settings.Secure.getInt(resolver, ALWAYS_ON, -1) == 1,
            )
            val base = Settings.Secure.getFloat(resolver, SCALE_BASE, 1f)
            val supported = Settings.Global.getInt(resolver, ANIMATION_SUPPORTED, 0) == 1
            val normalized = if (base.isFinite()) base.coerceIn(1f, 1.2f) else 1f
            val changed = commands != supported || baseScale != normalized
            commands = supported
            baseScale = normalized
            val zoom = wallpaperZoom(baseScale, spring.position)
            scale = 1f + (1f - zoom) * .2f
            if (changed && commands && !keyguardOwnsWallpaper) {
                setScene(scene, immediate = true)
            }
            val local = !commands && !keyguardOwnsWallpaper && app.trial == null
            state.update { it.copy(scroll = enabled, zoom = if (local) zoom else null) }
        }
    }

    fun attach(window: IBinder) {
        if (BuildConfig.FLAVOR != "system" || window == token) return
        detach()
        token = window
        if (!power.isInteractive || keyguard.isKeyguardLocked) handOffToKeyguard()
        else resumeFromKeyguard()
        startFrames()
        app.contentResolver.registerContentObserver(Settings.Secure.getUriFor(SCROLL), false, observer)
        app.contentResolver.registerContentObserver(Settings.Secure.getUriFor(SCALE_BASE), false, observer)
        app.contentResolver.registerContentObserver(Settings.Secure.getUriFor(FULL_AOD), false, observer)
        app.contentResolver.registerContentObserver(Settings.Secure.getUriFor(ALWAYS_ON), false, observer)
        app.contentResolver.registerContentObserver(Settings.Global.getUriFor(ANIMATION_SUPPORTED), false, observer)
        observer.onChange(false)
        updates = app.scope.launch(thread) {
            var last: Frame? = null
            state.collect { frame ->
                val previous = last
                runCatching {
                    if (frame.zoom != null && frame.zoom != previous?.zoom && state.value.zoom != null && power.isInteractive) {
                        zoomMethod?.invoke(manager, window, frame.zoom)
                    }
                    if (frame.scroll && (previous?.scroll != true || frame.x != previous.x || frame.step != previous.step)) {
                        manager.setWallpaperOffsetSteps(frame.step, 0f)
                        manager.setWallpaperOffsets(window, frame.x, 0f)
                    }
                    if (frame.scroll.not() && previous?.scroll == true) manager.clearWallpaperOffsets(window)
                }.onFailure {
                    Log.d("HomeWallpaper", "Wallpaper window detached")
                }
                last = frame
            }
        }
    }

    fun detach(window: IBinder? = token) {
        if (token == null || token != window) return
        choreographer.removeFrameCallback(tick)
        moving = false
        updates?.cancel()
        updates = null
        commands = false
        lastTarget = null
        scene = HOME
        app.contentResolver.unregisterContentObserver(observer)
        token = null
    }

    fun scroll(position: Float, pages: Int) {
        val step = if (pages > 1) 1f / (pages - 1) else 0f
        state.update { it.copy(step = step, x = (position * step).coerceIn(0f, 1f)) }
    }

    internal fun handOffToKeyguard() {
        if (keyguardOwnsWallpaper) return
        // screenOffCancelWallpaperScale cancels the system spring with setTo.
        // The legacy zoom path must stop without a trailing binder write.
        setScene(HOME, immediate = true)
        state.update { it.copy(zoom = null) }
        keyguardOwnsWallpaper = true
        resetSample()
    }

    private fun resetSample() {
        choreographer.removeFrameCallback(tick)
        spring.reset()
        moving = false
        scale = baseScale
    }

    internal fun resumeFromKeyguard() {
        if (!keyguardOwnsWallpaper || !power.isInteractive || keyguard.isKeyguardLocked) return
        keyguardOwnsWallpaper = false
    }

    private fun ownedByKeyguard(): Boolean {
        if (keyguardOwnsWallpaper) resumeFromKeyguard()
        return keyguardOwnsWallpaper
    }

    private fun send(action: String, params: Bundle?): Boolean {
        val window = token ?: return false
        if (app.trial != null) return false
        return runCatching {
            manager.sendWallpaperCommand(window, action, 0, 0, 0, params)
        }.onFailure { Log.d("HomeWallpaper", "Wallpaper command failed: $action", it) }.isSuccess
    }

    internal fun folder(open: Boolean) {
        if (!ownedByKeyguard()) send(if (open) "action_open_folder" else "action_close_folder", null)
    }

    private fun setScene(target: Float, immediate: Boolean) {
        if (ownedByKeyguard() || app.trial != null) return
        val config = app.state.value?.wallpaperZoom ?: WallpaperZoomConfig.Default
        scene = target
        if (!commands) return
        val settings = app.state.value
        val scaleTo = if (config.disabled) baseScale else {
            val adjusted = when (target) {
                HOME -> HOME
                OVERVIEW -> config.zoomTarget(OVERVIEW, config.recentZoomMul)
                APP -> config.zoomTarget(APP, config.appZoomMul)
                else -> config.zoomTarget(target, config.appZoomMul)
            }
            if (adjusted == target) wallpaperTarget(baseScale, target, ios = false)
            else baseScale * (1f + (1f - adjusted) * .2f)
        }
        if (!immediate && lastTarget == scaleTo) return
        val params = Bundle().apply {
            putString("action", if (immediate) "setTo" else "startAnim")
            putFloat("scale_to", scaleTo)
            if (!immediate) {
                val response = (if (target == HOME) .7f else .6f) * config.zoomTime
                putString("type", "spring_phy")
                putFloat("damping", 1.05f * config.zoomDamping)
                putFloat("response", response * (settings?.durationScale ?: 1f))
            }
        }
        if (send("miui.wallpaper.animation", params)) lastTarget = scaleTo
        else commands = false
    }

    internal fun beginGesture() {
        if (ownedByKeyguard() || app.trial != null) return
        val config = app.state.value?.wallpaperZoom ?: WallpaperZoomConfig.Default
        if (config.disabled) return
        setScene(APP, immediate = true)
        choreographer.removeFrameCallback(tick)
        moving = false
        val adjusted = config.zoomTarget(APP, config.appZoomMul)
        spring.reset(adjusted)
        scale = 1f + (1f - wallpaperZoom(baseScale, adjusted)) * .2f
        if (!commands) state.update { it.copy(zoom = wallpaperZoom(baseScale, adjusted)) }
    }

    internal fun homeHidden() {
        if (ownedByKeyguard() || app.trial != null) return
        setScene(HOME, immediate = true)
        if (commands) resetSample()
    }

    fun animateTo(target: Float, following: Boolean = false) {
        if (ownedByKeyguard()) return
        val config = app.state.value?.wallpaperZoom ?: WallpaperZoomConfig.Default
        if (config.disabled) {
            setScene(HOME, immediate = true)
            snapTo(HOME)
            return
        }
        if (!following) setScene(target, immediate = false)
        val adjusted = when (target) {
            HOME -> HOME
            OVERVIEW -> config.zoomTarget(OVERVIEW, config.recentZoomMul)
            APP -> config.zoomTarget(APP, config.appZoomMul)
            else -> config.zoomTarget(target, config.appZoomMul)
        }
        if (following) {
            spring.aim(adjusted, following = true)
        } else {
            val baseResponse = if (target == HOME) .70 else .60
            spring.aim(
                adjusted,
                following = false,
                damping = 1.05 * config.zoomDamping,
                response = baseResponse * config.zoomTime,
            )
        }
        startFrames()
    }

    fun animateFolder(open: Boolean) {
        if (ownedByKeyguard()) return
        val config = app.state.value?.wallpaperZoom ?: WallpaperZoomConfig.Default
        if (config.disabled || !config.folderZoom) {
            if (!open && spring.position != HOME) animateTo(HOME)
            return
        }
        val target = if (open) config.zoomTarget(FOLDER, config.folderZoomMul) else HOME
        val damping = (if (open) 1.00 else .95) * config.folderZoomDamping
        val response = (if (open) .50 else .80) * config.folderZoomTime
        spring.aim(target, following = false, damping = damping, response = response)
        startFrames()
    }

    fun animateShortcut(open: Boolean, folderOpen: Boolean) {
        if (folderOpen || ownedByKeyguard()) return
        val config = app.state.value?.wallpaperZoom ?: WallpaperZoomConfig.Default
        if (config.disabled || !config.shortcutZoom) {
            if (!open && spring.position != HOME) animateTo(HOME)
            return
        }
        val target = if (open) config.zoomTarget(FOLDER, config.folderZoomMul) else HOME
        val damping = (if (open) 1.00 else .95) * config.folderZoomDamping
        val response = (if (open) .50 else .80) * config.folderZoomTime
        spring.aim(target, following = false, damping = damping, response = response)
        startFrames()
    }

    fun prepareUnlock() {
        val config = app.state.value?.wallpaperZoom ?: WallpaperZoomConfig.Default
        if (config.disabled || !config.unlockZoom) return
        snapTo(config.zoomTarget(UNLOCK, config.unlockZoomMul))
    }

    fun animateUnlockToHome() {
        val config = app.state.value?.wallpaperZoom ?: WallpaperZoomConfig.Default
        if (config.disabled || !config.unlockZoom) return
        spring.aim(
            HOME,
            following = false,
            damping = 1.05 * config.unlockZoomDamping,
            response = .70 * config.unlockZoomTime,
        )
        startFrames()
    }

    private fun snapTo(target: Float) {
        choreographer.removeFrameCallback(tick)
        moving = false
        spring.snap(target)
        val zoom = wallpaperZoom(baseScale, spring.position)
        scale = 1f + (1f - zoom) * .2f
        if (!commands && app.trial == null) state.update { it.copy(zoom = zoom) }
    }

    private fun startFrames() {
        if (moving || token == null || spring.settled) return
        moving = true
        frameTime = System.nanoTime()
        choreographer.postFrameCallback(tick)
    }

    companion object {
        private const val FULL_AOD = "full_screen_aod_on"
        private const val ALWAYS_ON = "doze_always_on"
        private const val ANIMATION_SUPPORTED = "wallpaper_animation_supported"
        private const val SCALE_BASE = "home_wallpaper_scale_base"
        private const val SCROLL = "pref_key_wallpaper_screen_scrolled_span"
        // HyperOS maps a wallpaper scale to the platform's [0, 1] range as 6 - 5 * scale.
        const val HOME = 1f
        const val FOLDER = .90f
        const val UNLOCK = .80f
        const val OVERVIEW = .70f
        const val APP = .30f
    }
}
