package com.miui.home.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.GraphicsLayerScope
import com.miui.home.BuildConfig
import com.miui.home.MotionScene
import com.miui.home.home
import com.miui.home.model.Preference
import com.miui.home.model.UnlockConfig
import com.miui.home.model.appKey
import com.miui.home.recents.SpringMotion
import com.miui.home.ui.Geometry
import com.miui.home.ui.UnlockProjection
import java.lang.ref.WeakReference
import kotlin.math.PI
import kotlin.math.cos

/** A paused launcher can be covered by another activity or by the lock screen.
 * Only a screen-off/locked event close to onPause arms the next entry. */
internal class UserPresentAnimation(private val launcher: Launcher) : DisplayManager.DisplayListener {
    private enum class State { IDLE, PAUSE_WAIT, PREPARED, RESUME_WAIT }

    private val app = launcher.home
    private var unlockScene: AutoCloseable? = null
    private val main = Handler(Looper.getMainLooper())
    private val displayManager = launcher.getSystemService(DisplayManager::class.java)!!
    private val keyguard = launcher.getSystemService(KeyguardManager::class.java)!!
    private val power = launcher.getSystemService(PowerManager::class.java)!!
    private val reduced = launcher.getSystemService(ActivityManager::class.java)!!.isLowRamDevice ||
        runCatching { Class.forName("miui.os.Build").getField("IS_MIUI_LITE_VERSION").getBoolean(null) }.getOrDefault(false)
    private var state = State.IDLE
    private var geometry: Geometry? = null
    private var page = -1L
    @Volatile private var normal = false
    @Volatile private var enabled = systemAnimationEnabled()
    private var projection by mutableStateOf<UnlockProjection?>(null)
    private var remaining by mutableFloatStateOf(0f)
    private var blurRemaining by mutableFloatStateOf(0f)
    private var activeUnlockConfig by mutableStateOf(UnlockConfig.Default)
    private var animator: ValueAnimator? = null
    private var blurAnimator: ValueAnimator? = null
    private var finishingTouch = false
    private val expirePause = Runnable { if (state == State.PAUSE_WAIT) state = State.IDLE }
    private val expireResume = Runnable { if (state == State.RESUME_WAIT) reset() }

    private fun systemAnimationEnabled() =
        Settings.System.getInt(launcher.contentResolver, "animate_settings_status", 0) == 0

    private val settings = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            enabled = systemAnimationEnabled()
            if (!enabled) reset()
        }
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> prepare()
                Intent.ACTION_USER_PRESENT -> {
                    app.wallpaperMotion.resumeFromKeyguard()
                    if (app.visible.value) show() else reset()
                }
            }
        }
    }

    init {
        app.userPresent = WeakReference(this)
        launcher.registerReceiver(screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }, Context.RECEIVER_NOT_EXPORTED)
        displayManager.registerDisplayListener(this, main)
        launcher.contentResolver.registerContentObserver(Settings.System.getUriFor("animate_settings_status"), false, settings)
    }

    val shouldShow: Boolean
        get() = normal && enabled && !reduced && app.state.value?.get(Preference.SPEED) != "2"

    fun workspace(metrics: Geometry, screenId: Long, available: Boolean) {
        normal = available && !launcher.isInMultiWindowMode
        val changed = geometry?.size != metrics.size || page != screenId || geometry?.grid != metrics.grid
        geometry = metrics
        page = screenId
        if (changed || !normal && state != State.IDLE) {
            if (state != State.IDLE || animator != null) reset()
        } else if (!normal && animator != null) interrupt()
    }

    fun onPause() {
        if (!power.isInteractive) app.wallpaperMotion.handOffToKeyguard()
        if (state == State.RESUME_WAIT) {
            main.removeCallbacks(expireResume)
            state = State.PREPARED
        } else if (state == State.IDLE) {
            reset()
            state = State.PAUSE_WAIT
            main.postDelayed(expirePause, 400)
        }
    }

    fun onStop() {
        if (state == State.PAUSE_WAIT && (!power.isInteractive || keyguard.isKeyguardLocked ||
                launcher.display?.state == Display.STATE_OFF)) prepare()
    }

    override fun onDisplayChanged(displayId: Int) {
        if (displayId != Display.DEFAULT_DISPLAY) return
        when (launcher.display?.state) {
            Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> prepare()
            Display.STATE_ON -> {
                app.wallpaperMotion.resumeFromKeyguard()
                if (state == State.RESUME_WAIT) show()
            }
        }
    }

    override fun onDisplayAdded(displayId: Int) = Unit
    override fun onDisplayRemoved(displayId: Int) = Unit

    private fun prepare() {
        app.wallpaperMotion.handOffToKeyguard()
        if (state != State.PAUSE_WAIT || !normal || app.overview.value || !ValueAnimator.areAnimatorsEnabled()) return
        val metrics = geometry ?: return
        val home = app.state.value ?: return
        val speed = home.get(Preference.SPEED)
        if (speed != "2") {
            if (!shouldShow) return
            val hidden = app.catalog.value.hidden(home)
            val items = home.workspace.items.filter {
                (it.inDock || it.onDesktop && it.cell.screen == page) && it.appKey()?.key !in hidden
            }
            val unlockConfig = home.unlockConfig
            activeUnlockConfig = unlockConfig
            projection = UnlockProjection(metrics, items, speed == "1", launcher.assistant.overlap,
                launcher.window.decorView.layoutDirection == View.LAYOUT_DIRECTION_RTL, unlockConfig)
        } else {
            activeUnlockConfig = home.unlockConfig
        }
        app.wallpaperMotion.prepareUnlock()
        blurRemaining = if (activeUnlockConfig.withBlur) 1f else 0f
        main.removeCallbacks(expirePause)
        state = State.PREPARED
        remaining = 1f
    }

    fun onResume() {
        app.wallpaperMotion.resumeFromKeyguard()
        main.removeCallbacks(expirePause)
        when (state) {
            State.PAUSE_WAIT -> reset()
            State.PREPARED -> {
                state = State.RESUME_WAIT
                main.postDelayed(expireResume, 400)
                show()
            }
            else -> Unit
        }
    }

    fun show() {
        app.wallpaperMotion.resumeFromKeyguard()
        if (state != State.RESUME_WAIT || !app.resumed || app.systemUiFlags.value and KEYGUARD_OCCLUDED != 0L) return
        if (!normal || app.overview.value || launcher.isInMultiWindowMode) {
            reset()
            return
        }
        main.removeCallbacks(expireResume)
        state = State.IDLE
        val camera = projection
        val unlockConfig = activeUnlockConfig
        val durationScale = app.state.value?.durationScale ?: 1f
        app.wallpaperMotion.animateUnlockToHome()
        startBlurAnimation(unlockConfig, durationScale)
        if (BuildConfig.DEBUG) Log.d(TAG, "play count=${camera?.size} pivot=${camera?.pivot} minDis=${camera?.minimum}")
        val animation = ValueAnimator.ofFloat(0f, 1f)
        unlockScene?.close()
        unlockScene = MotionScene.Unlock.start()
        animator = animation
        val duration = ((camera?.durationMillis ?: 250L) * durationScale).toLong().coerceAtLeast(120L)
        animation.duration = duration
        animation.interpolator = LinearInterpolator()
        animation.addUpdateListener {
            val seconds = it.animatedFraction * duration / (1000f * durationScale.coerceAtLeast(.1f))
            remaining = camera?.remaining(seconds)
                ?: (.5 + .5 * cos(PI * it.animatedFraction)).toFloat()
        }
        animation.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animator === animation) {
                    animator = null
                    projection = null
                    remaining = 0f
                    if (blurAnimator == null) blurRemaining = 0f
                    if (BuildConfig.DEBUG) Log.d(TAG, "end")
                }
            }
        })
        animation.start()
    }

    private fun startBlurAnimation(config: UnlockConfig, durationScale: Float) {
        blurAnimator?.cancel()
        blurAnimator = null
        if (!config.withBlur) {
            blurRemaining = 0f
            return
        }
        val blurDuration = (1000f * config.blurTime * durationScale).toLong().coerceIn(120L, 3000L)
        val spring = if (config.globalBlur) {
            SpringMotion(
                config.blurDamping.toDouble().coerceIn(.3, 2.0),
                (.45 * config.blurTime * durationScale).coerceAtLeast(.08),
            )
        } else null
        val anim = ValueAnimator.ofFloat(0f, 1f)
        blurAnimator = anim
        anim.duration = blurDuration
        anim.interpolator = LinearInterpolator()
        anim.addUpdateListener {
            blurRemaining = if (spring != null) {
                (1f - spring.progress(it.currentPlayTime / 1000f)).coerceIn(0f, 1f)
            } else {
                val f = it.animatedFraction
                val eased = 1f - (1f - f) * (1f - f)
                (1f - eased).coerceIn(0f, 1f)
            }
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (blurAnimator === animation) {
                    blurAnimator = null
                    blurRemaining = 0f
                }
            }
        })
        anim.start()
    }

    val opacity get() = if (projection == null) 1f - remaining else 1f
    val wallpaperBlurDp: Float
        get() = if (activeUnlockConfig.wallpaperBlur && blurRemaining > .002f) {
            42f * activeUnlockConfig.blurRadius * blurRemaining
        } else 0f
    val globalBlurProgress: Float
        get() = if (activeUnlockConfig.globalBlur && blurRemaining > .002f) {
            (blurRemaining * activeUnlockConfig.blurRadius).coerceIn(0f, 1f)
        } else 0f
    val globalDimAlpha: Float
        get() = if (activeUnlockConfig.globalBlur && blurRemaining > .002f) {
            (.22f * activeUnlockConfig.dimMul * blurRemaining).coerceIn(0f, .7f)
        } else 0f

    fun project(layer: GraphicsLayerScope, id: Long, offsetY: Float = 0f) {
        val camera = projection ?: return
        camera.project(layer, id, remaining, offsetY)
    }

    fun interrupt() {
        val active = animator
        if (active == null) {
            if (state != State.IDLE) reset()
            return
        }
        if (finishingTouch) return
        // Compress the remaining projection into the press, keeping the exact
        // displayed frame at DOWN. A second pointer must not restart the tail.
        val progress = active.animatedFraction
        val remainingMs = active.duration * (1f - progress)
        if (remainingMs <= 120f) return
        finishingTouch = true
        active.duration = (120f / (1f - progress)).toLong()
        active.setCurrentFraction(progress)
    }

    private fun reset() {
        unlockScene?.close()
        unlockScene = null
        main.removeCallbacks(expirePause)
        main.removeCallbacks(expireResume)
        state = State.IDLE
        val previous = animator
        animator = null
        finishingTouch = false
        previous?.cancel()
        val previousBlur = blurAnimator
        blurAnimator = null
        previousBlur?.cancel()
        projection = null
        remaining = 0f
        blurRemaining = 0f
    }

    fun destroy() {
        reset()
        if (app.userPresent?.get() === this) app.userPresent = null
        launcher.unregisterReceiver(screen)
        displayManager.unregisterDisplayListener(this)
        launcher.contentResolver.unregisterContentObserver(settings)
    }

    private companion object {
        const val TAG = "HomePresent"
        const val KEYGUARD_OCCLUDED = 512L
    }
}
