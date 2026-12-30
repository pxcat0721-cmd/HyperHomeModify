package com.miui.home.recents

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.graphics.Region
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import com.miui.home.HomeHaptics
import android.view.InputDevice
import android.view.accessibility.AccessibilityManager
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.core.content.getSystemService
import com.miui.home.BuildConfig
import com.miui.home.R
import com.miui.home.home
import com.miui.home.launcher.Launcher
import com.miui.home.model.isLauncherTablet
import com.miui.home.ui.AppDock
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// QuickStepContract includes MIUI-specific bits above the Android flags.
internal fun systemShadeVisible(flags: Long): Boolean {
    val notifications = 4L or (1L shl 30) or (1L shl 61)
    val controls = 2048L or (1L shl 60)
    return flags and (notifications or controls) != 0L
}

// LongPressManager uses 800 ms for screen recognition and 300 ms for other gesture-bar holds.
internal fun navLongPressDurationMs(actionId: String?): Long =
    if (actionId == "VoiceAssistantScreenRecognizer") 800L else 300L

// Matches stock NavStubView.getHotSpaceHeight(): 25 dp with the gesture line, 20.5 dp when hidden.
internal fun bottomGestureHeightPx(density: Float, lineHidden: Boolean): Float =
    (if (lineHidden) 20.5f else 25f) * density

// Restrict the native delay region to the centered gesture pill so MIUI IME bottom-bar buttons
// on the left and right edges receive taps immediately while pill holds/swipes stay protected.
internal fun gestureDelayBounds(
    displayWidth: Int,
    displayHeight: Int,
    density: Float,
    navBarBottomPx: Float,
    lineWidthPx: Float,
    lineHidden: Boolean,
): FloatArray? {
    if (lineHidden || displayWidth <= 0 || displayHeight <= 0) return null
    val delayHeight = navBarBottomPx.takeIf { it > 0f }?.coerceIn(16f * density, 25f * density)
        ?: (20f * density)
    val pillWidth = lineWidthPx.takeIf { it > 0f } ?: (displayWidth * 0.33f)
    val halfWidth = (pillWidth / 2f + 6f * density).coerceAtMost(displayWidth * 0.25f)
    val centerX = displayWidth / 2f
    val left = (centerX - halfWidth).coerceAtLeast(0f)
    val right = (centerX + halfWidth).coerceAtMost(displayWidth.toFloat())
    val top = (displayHeight - delayHeight).coerceAtLeast(0f)
    return floatArrayOf(left, top, right, displayHeight.toFloat())
}

// The native input dispatcher retains this region after the previous Home
// process has exited. An empty region returns the entire bar to SystemUI.
private object GestureDelayRegion {
    private val manager by lazy {
        runCatching { Class.forName("miui.hardware.input.MiuiInputManager").getMethod("getInstance").invoke(null) }.getOrNull()
    }
    private val update by lazy {
        val float = java.lang.Float.TYPE
        runCatching { manager?.javaClass?.getMethod("setDelayRegion", Integer.TYPE, float, float, float, float) }.getOrNull()
    }

    fun set(displayId: Int, bounds: FloatArray? = null) {
        val method = update ?: return
        val left = bounds?.get(0) ?: 0f
        val top = bounds?.get(1) ?: 0f
        val right = bounds?.get(2) ?: 0f
        val bottom = bounds?.get(3) ?: 0f
        runCatching {
            method.invoke(manager, displayId, left, top, right, bottom)
        }.onFailure { Log.w("HomeGestures", "Cannot synchronize navigation input region", it) }
    }
}

class NavigationGestures(
    private val service: Service,
    private val showOverview: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val keys = service.getSystemService<KeyguardManager>()!!
    private val input = service.getSystemService<InputManager>()!!
    private val window = service.getSystemService<WindowManager>()!!
    private val activity = service.getSystemService<ActivityManager>()!!
    private val flags get() = service.home.systemUiFlags.value
    private val shadeVisible get() = systemShadeVisible(flags)
    private val density get() = service.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(service).scaledTouchSlop
    private val feedback by lazy { GestureFeedback(service) }
    private val backNavigation by lazy {
        runCatching { BackNavigation() }.onFailure { Log.w(TAG, "No predictive back service", it) }.getOrNull()
    }
    private val swipe = SwipeUpTransition(service, showOverview)
    private val recentsInput = RecentsInput(service) {
        swipe.acceptsLauncherInput() && !keys.isKeyguardLocked && !shadeVisible && edge == Edge.NONE
    }
    private var trackingSwipe = false
    private var gestureOwner: ComponentName? = null
    private var draggingHome = false
    private var deckSwipe: IosDeckHome? = null
    private var velocity: VelocityTracker? = null
    private var receiver: Any? = null
    private var monitor: Any? = null
    private var observed = false
    private var gestureNavigation = false
    private val regions = mutableListOf<View>()
    private var edge = Edge.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastMotion = 0L
    private var committed = false
    private var holding = false
    private var holdFeedbackSent = false
    private var overviewConfirmed = false
    private val tail = GestureTail()
    private val padSwipe by lazy { if (service.isLauncherTablet()) TabletSwipe() else null }
    private var dockGesture: AppDock? = null
    private var taskStart = 0f
    private var safeArea = 250f
    private var speed = 0f
    private var displayWidth = 0
    private var displayHeight = 0
    private var pendingDisplayUpdate = false
    private val switcher = QuickSwitch(service, swipe)
    private val sidebar = SidebarOverlay(service)
    private var gestureSettings: Job? = null
    private val exclusions = GestureExclusions()
    private val shortcuts get() = service.home.navigationActions
    private val accessibility = service.getSystemService<AccessibilityManager>()!!
    private var linePressed = false
    private var previousTap = 0L
    private var previousX = 0f
    private var holdX = 0f
    private var holdY = 0f
    private var edgeWaiting = false
    private var shortcut: NavAction? = null
    private var insideRecordArea = false
    private var confirmationUntil = 0L
    private var pendingConfirmation = false
    private val systemUi get() = service.home.systemUi
    var assistantVisible = false
    var navRegion: Region? = null
    private var assistantSupported = false
    private var assistantProgress = 0f
    private var assistantReset: ValueAnimator? = null
    private val assistantSettings = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            val component = Settings.Secure.getString(service.contentResolver, "assistant")
                ?.let(ComponentName::unflattenFromString)
            assistantSupported = component?.packageName == "com.google.android.googlequicksearchbox" &&
                Settings.Secure.getInt(service.contentResolver, "google_assist_enable", 1) != 0
        }
    }

    private enum class Edge { NONE, LEFT, RIGHT, BOTTOM, ASSISTANT }

    private val triggerShortcut = Runnable {
        val trigger = when {
            edgeWaiting -> NavTrigger.EDGE_HOLD
            linePressed -> NavTrigger.LONG_PRESS
            else -> return@Runnable
        }
        val action = shortcuts.options.value.selected(trigger) ?: return@Runnable
        if (keys.isKeyguardLocked || shadeVisible || accessibility.isTouchExplorationEnabled) return@Runnable
        val invoked = if (action.id == SidebarOverlay.ID) {
            sidebar.show(edge == Edge.RIGHT, holdY, displayWidth, displayHeight)
        } else shortcuts.invoke(action)
        if (!invoked) return@Runnable
        shortcut = action
        insideRecordArea = true
        previousTap = 0
        if (edgeWaiting && gestureNavigation) {
            backNavigation?.finish(false)
            if (feedback.parent != null) feedback.dismiss(::removeFeedback)
        } else {
            takePointers()
        }
        committed = false
    }

    private fun signalOverview() {
        if (holdFeedbackSent) return
        holdFeedbackSent = true
        // In iOS-style recents the pause haptic commits this gesture.
        overviewConfirmed = holding && !service.isLauncherTablet() && service.home.state.value?.iosRecents == true
        service.home.haptics.play(HomeHaptics.Effect.RECENTS)
    }

    private fun moveHome() {
        val width = displayWidth.coerceAtLeast(1).toFloat()
        service.home.overviewMotion.previewHome(downY - lastY, displayHeight, holding, downX / width, lastX / width)
    }

    private val hold = object : Runnable {
        override fun run() {
            if (shadeVisible || !committed || !trackingSwipe || edge != Edge.BOTTOM ||
                flags and 128L != 0L) return
            val now = SystemClock.uptimeMillis()
            tail.advance(now)
            // startTailCatcher samples both edges of a home hold. While an
            // app owns the drag, it stays in hold mode until release.
            if (holding) {
                if (!draggingHome || overviewConfirmed) return
                if (leavesHomeHold(displayHeight - lastY, lastX - downX)) {
                    holding = false
                    holdFeedbackSent = false
                    moveHome()
                } else main.postAtTime(this, tail.nextSample)
                return
            }
            if (downY - lastY < safeArea) return
            val moving = now - lastMotion < 32L
            if (!tail.settled() || moving && (!draggingHome && speed >= density || tail.trackingFast(speed))) {
                main.postAtTime(this, tail.nextSample)
                return
            }
            holding = true
            if (draggingHome) {
                moveHome()
                main.postAtTime(this, tail.nextSample)
            } else swipe.hold()
            signalOverview()
        }
    }
    private val settings = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    fun connect(params: Bundle?) {
        swipe.connect(params)
        start()
    }

    fun start() {
        if (BuildConfig.FLAVOR != "system" || observed) return
        observed = true
        service.contentResolver.registerContentObserver(Settings.Global.getUriFor("force_fsg_nav_bar"), false, settings)
        for (key in listOf("assistant", "google_assist_enable")) {
            service.contentResolver.registerContentObserver(Settings.Secure.getUriFor(key), false, assistantSettings)
        }
        assistantSettings.onChange(false)
        refresh()
    }

    fun stop() {
        if (observed) {
            service.contentResolver.unregisterContentObserver(settings)
            service.contentResolver.unregisterContentObserver(assistantSettings)
        }
        if (observed) GestureDelayRegion.set(Display.DEFAULT_DISPLAY)
        observed = false
        exclusions.update(false)
        gestureSettings?.cancel()
        gestureSettings = null
        sidebar.connect(false)
        swipe.disconnect()
        release()
        assistantReset?.cancel()
        assistantReset = null
        navRegion = null
        assistantVisible = false
    }

    fun refresh() {
        if (!observed) return
        val enabled = Settings.Global.getInt(service.contentResolver, "force_fsg_nav_bar", 0) != 0
        if (gestureNavigation == enabled && (monitor != null || regions.isNotEmpty())) {
            // Starting transient Home from a landscape task sends a portrait
            // configuration before UP. Releasing the monitor here would return
            // the gesture to the app. Keep its original coordinate space.
            if (edge != Edge.NONE || padSwipe?.active == true) {
                pendingDisplayUpdate = true
                return
            }
            if (monitor != null) {
                updateDisplay()
                return
            }
        }
        release()
        gestureNavigation = enabled
        updateDisplay()
        gestureSettings?.cancel()
        if (gestureNavigation && !attachMonitor()) attachEdges()
        gestureSettings = service.home.scope.launch(Dispatchers.Main.immediate) {
            launch {
                service.home.systemUiFlags.map(::systemShadeVisible).distinctUntilChanged().collect { expanded ->
                    // While a system panel is open, its window needs the entire
                    // bottom stream, including DOWN, to track dismissal.
                    syncDelayRegion(expanded)
                    for (view in regions) view.visibility = if (expanded) View.GONE else View.VISIBLE
                    if (expanded) {
                        service.home.appDock?.close()
                        switcher.cancel()
                        reset()
                    }
                }
            }
            launch {
                shortcuts.options.map { it.hidden to it.lineWidth }.distinctUntilChanged().collect {
                    syncDelayRegion(shadeVisible)
                }
            }
            shortcuts.options.map { it.selected(NavTrigger.EDGE_HOLD)?.id }
                .distinctUntilChanged().collect { shortcut ->
                    exclusions.update(gestureNavigation || shortcut != null)
                    sidebar.connect(shortcut == SidebarOverlay.ID)
                    if (!gestureNavigation) {
                        if (shortcut == null) releaseMonitor()
                        else if (monitor == null) attachMonitor()
                    }
                }
        }
        recentsInput.register()
    }

    private fun updateDisplay() {
        pendingDisplayUpdate = false
        val bounds = window.maximumWindowMetrics.bounds
        displayWidth = bounds.width()
        displayHeight = bounds.height()
        if (monitor != null) syncDelayRegion(shadeVisible)
    }

    private fun syncDelayRegion(expanded: Boolean) {
        val bounds = if (gestureNavigation && monitor != null && !expanded) {
            val options = shortcuts.options.value
            val navBottom = runCatching {
                window.currentWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom.toFloat()
            }.getOrDefault(0f)
            gestureDelayBounds(displayWidth, displayHeight, density, navBottom, options.lineWidth, options.hidden)
        } else null
        GestureDelayRegion.set(Display.DEFAULT_DISPLAY, bounds)
    }

    private fun releaseMonitor() {
        receiver?.let { dispose(it) }
        monitor?.let { dispose(it) }
        receiver = null
        monitor = null
    }

    private fun release() {
        pendingDisplayUpdate = false
        service.home.appDock?.close()
        switcher.cancel()
        reset()
        feedback.stop()
        removeFeedback()
        recentsInput.release()
        releaseMonitor()
        regions.forEach { view -> if (view.isAttachedToWindow) window.removeViewImmediate(view) }
        regions.clear()
    }

    private fun dispose(target: Any) {
        runCatching { target.javaClass.getMethod("dispose").invoke(target) }
            .onFailure { Log.w(TAG, "Gesture channel already closed", it) }
    }

    // HyperOS exposes the platform gesture channel to its selected system home.
    // The foreground task keeps input until an edge or a pad swipe is recognized.
    private fun attachMonitor(): Boolean {
        if (service.checkSelfPermission("android.permission.MONITOR_INPUT") != PackageManager.PERMISSION_GRANTED) return false
        return runCatching {
            val name = if (gestureNavigation) "swipe-up" else "Home edge hold"
            val channelOwner = input.javaClass.getMethod("monitorGestureInput", String::class.java, Integer.TYPE)
                .invoke(input, name, Display.DEFAULT_DISPLAY) ?: return false
            monitor = channelOwner
            val channel = requireNotNull(channelOwner.javaClass.getMethod("getInputChannel").invoke(channelOwner))
            receiver = listenToMotion(service, channel, ::motion)
            Log.i(TAG, "Registered $name input monitor")
            true
        }.getOrElse {
            Log.w(TAG, "Gesture channel unavailable", it)
            releaseMonitor()
            false
        }
    }

    private fun params(width: Int, height: Int, type: Int, gravity: Int, title: String) =
        WindowManager.LayoutParams(width, height, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
            this.gravity = gravity
            this.title = title
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }

    private fun attachEdges() {
        if (service.checkSelfPermission("android.permission.INTERNAL_SYSTEM_WINDOW") != PackageManager.PERMISSION_GRANTED) return
        val width = (21 * density).toInt()
        val bottom = (22 * density).toInt()
        val sides = listOf(
            params(-1, bottom, NAV_PANEL, Gravity.BOTTOM, "GestureStubHome"),
            params(width, displayHeight - bottom, EDGE_PANEL, Gravity.LEFT or Gravity.TOP, "GestureStubLeft"),
            params(width, displayHeight - bottom, EDGE_PANEL, Gravity.RIGHT or Gravity.TOP, "GestureStubRight")
        )
        for (attributes in sides) {
            val view = View(service)
            view.setOnTouchListener { _, event ->
                motion(event)
                true
            }
            runCatching { window.addView(view, attributes) }
                .onSuccess { regions += view }
                .onFailure { Log.w(TAG, "Cannot attach ${attributes.title}", it) }
        }
    }

    @Suppress("DEPRECATION")
    private fun appOwnsGesture(): Boolean {
        val owners = service.home.gestureOwners.value
        if (owners.isEmpty()) return false
        val top = activity.getRunningTasks(1).firstOrNull()?.topActivity ?: return false
        return top.flattenToString() in owners || top.className in owners || top.packageName in owners
    }

    @Suppress("DEPRECATION")
    private fun bottomOwner(): ComponentName? {
        if (service.home.desktopFocused || swipe.active || service.home.overview.value) return null
        val task = runCatching { activity.getRunningTasks(1).firstOrNull() }.getOrNull() ?: return null
        val large = service.resources.configuration.smallestScreenWidthDp >= 600
        return AppGestureOwners.owner(task, large, service.home.gestureOwners.value)
    }

    private val bottomGestureHeight get() = bottomGestureHeightPx(density, shortcuts.options.value.hidden)

    private fun begin(x: Float, y: Float): Edge {
        val side = 21 * density
        val bottom = bottomGestureHeight
        val candidate = when {
            y >= displayHeight - bottom -> Edge.BOTTOM
            y >= displayHeight - bottom * 2 && navRegion?.contains(x.toInt(), y.toInt()) == true -> Edge.BOTTOM
            y < 32 * density -> Edge.NONE
            x < side -> Edge.LEFT
            x > displayWidth - side -> Edge.RIGHT
            else -> Edge.NONE
        }
        if (!gestureNavigation && candidate == Edge.BOTTOM) return Edge.NONE
        if (candidate == Edge.NONE || shadeVisible || keys.isKeyguardLocked || flags and 73L != 0L) return Edge.NONE
        if (candidate == Edge.BOTTOM) {
            if (flags and 256L != 0L) return Edge.NONE
            val corner = min(x, displayWidth - x) < 48f * density
            if (corner && assistantSupported && !assistantVisible && flags and 1024L == 0L) return Edge.ASSISTANT
        }
        if (candidate != Edge.BOTTOM && (exclusions.contains(x, y) || appOwnsGesture() ||
                service.home.coveringWindows.value.isNotEmpty())) return Edge.NONE
        return candidate
    }

    private fun takePointers(): Boolean {
        val owner = monitor ?: return true
        return runCatching { owner.javaClass.getMethod("pilferPointers").invoke(owner) }.isSuccess
    }

    private fun startLinePress(time: Long) {
        val options = shortcuts.options.value
        if (flags and 2L != 0L && displayWidth > displayHeight && options.confirmation && time > confirmationUntil) {
            pendingConfirmation = true
            return
        }
        if (options.hidden || flags and 6L != 0L || accessibility.isTouchExplorationEnabled) return
        val halfWidth = options.lineWidth / 2f + 6 * density
        linePressed = abs(downX - displayWidth / 2f) <= halfWidth
        val longPressAction = options.selected(NavTrigger.LONG_PRESS)
        if (linePressed && longPressAction != null) {
            main.postAtTime(triggerShortcut, time + navLongPressDurationMs(longPressAction.id))
        }
    }

    private fun trackEdgeHold(x: Float, y: Float, inward: Float) {
        val action = shortcuts.options.value.selected(NavTrigger.EDGE_HOLD) ?: return
        val active = inward > 78f * density
        if (!active || !edgeWaiting || hypot(x - holdX, y - holdY) > slop) {
            main.removeCallbacks(triggerShortcut)
            edgeWaiting = active
            holdX = x
            holdY = y
            if (active) main.postDelayed(triggerShortcut, if (action.id == SidebarOverlay.ID) 600L else 450L)
        }
    }

    private fun finishLineTap(time: Long) {
        main.removeCallbacks(triggerShortcut)
        val action = shortcuts.options.value.selected(NavTrigger.DOUBLE_TAP) ?: return
        if (time - previousTap in 1L..ViewConfiguration.getDoubleTapTimeout().toLong() &&
            abs(downX - previousX) < ViewConfiguration.get(service).scaledDoubleTapSlop
        ) {
            previousTap = 0L
            shortcuts.invoke(action)
        } else {
            previousTap = time
            previousX = downX
        }
    }

    private fun updateShortcut(event: MotionEvent) {
        if (shortcut?.id == "VoiceAssistantVoiceInput") {
            val height = shortcuts.recordAreaHeight.takeIf { it > 0 } ?: (120f * density).toInt()
            val inside = event.rawY > displayHeight - height
            if (inside != insideRecordArea) {
                insideRecordArea = inside
                shortcuts.sendRegion(if (inside) "enter" else "exit", inside)
            }
            if (event.actionMasked == MotionEvent.ACTION_UP) shortcuts.sendRegion("release", inside)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            shortcut = null
            reset()
        }
    }

    private fun motion(event: MotionEvent): Boolean {
        val trackpad = event.isFromSource(InputDevice.SOURCE_TOUCHPAD)
        if (!trackpad && !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return false
        val pad = if (gestureNavigation && monitor != null) padSwipe else null
        if (trackpad && pad == null) return false
        // The bottom delay region can consume a practice swipe before the
        // Activity sees it. Use the same stream as Quickstep while it has focus.
        val lesson = service.home.gestureLesson
        if (lesson != null && !shadeVisible && !keys.isKeyguardLocked) {
            val handled = lesson(event)
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                reset()
                if (handled) takePointers()
            }
            return handled
        }
        if (pad != null) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                pad.reset()
                pad.pointerDown(event)
            } else if (event.pointerCount > 1 || pad.active) {
                return tabletMotion(event, pad, trackpad)
            }
        }
        return !trackpad && navigationMotion(event)
    }

    private fun tabletMotion(event: MotionEvent, pad: TabletSwipe, trackpad: Boolean): Boolean {
        val action = event.actionMasked
        if (shadeVisible || action == MotionEvent.ACTION_CANCEL || !pad.active && committed) {
            pad.reset()
            if (switcher.tracking) switcher.cancel()
            reset()
            return false
        }
        if (!pad.active) {
            if (action == MotionEvent.ACTION_POINTER_DOWN) {
                if (edge != Edge.NONE) reset()
                pad.pointerDown(event)
                return false
            }
            if (action != MotionEvent.ACTION_MOVE) {
                pad.reset()
                return false
            }
            val verticalOnly = service.home.overview.value || service.home.state.value?.laptop == true
            if (!pad.recognize(event, trackpad, verticalOnly)) return false
            val disabled = flags and 2L != 0L &&
                Settings.Global.getInt(service.contentResolver, "multi_finger_slide", 0) == 1
            if (disabled || flags and (73L or 256L) != 0L || keys.isKeyguardLocked ||
                accessibility.isTouchExplorationEnabled || bottomOwner() != null || !takePointers()) {
                pad.reset()
                return false
            }
            edge = Edge.BOTTOM
            downX = pad.startX
            downY = displayHeight.toFloat()
            lastX = downX
            lastY = downY
            lastMotion = event.downTime
            speed = 0f
            safeArea = 300f
            velocity = VelocityTracker.obtain()
            committed = true
        }
        // The first lift settles the whole gesture, even when the primary finger remains down.
        val lift = action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP
        if (!lift && action != MotionEvent.ACTION_MOVE) return true
        val sample = MotionEvent.obtain(event.downTime, event.eventTime,
            if (lift) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE,
            event.rawX, event.rawY + displayHeight - pad.startY, 0)
        return try {
            navigationMotion(sample)
        } finally {
            sample.recycle()
            if (lift) pad.reset()
        }
    }

    private fun navigationMotion(event: MotionEvent): Boolean {
        val x = event.rawX
        val y = event.rawY
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (switcher.tracking) switcher.cancel()
            reset()
            val dock = service.home.appDock
            if (dock?.contains(x, y) == true) return false
            edge = begin(x, y)
            if (edge != Edge.BOTTOM) dock?.hide()
            if (edge != Edge.BOTTOM) switcher.resetHistory()
            if (edge == Edge.ASSISTANT) assistantReset?.cancel()
            downX = x
            downY = y
            lastX = x
            lastY = y
            lastMotion = event.eventTime
            if (edge == Edge.BOTTOM) {
                safeArea = when {
                    padSwipe != null -> 300f
                    displayWidth > displayHeight -> 125f
                    service.resources.configuration.smallestScreenWidthDp >= 600 -> 300f
                    else -> 250f
                }
                speed = 0f
                velocity = VelocityTracker.obtain().also { it.addMovement(event) }
                gestureOwner = bottomOwner()
                if (gestureOwner == null) startLinePress(event.eventTime)
            }
            return false
        }
        if (edge == Edge.NONE) return false
        // SystemUI can take ownership in the middle of a pull-down.
        if (shadeVisible) {
            if (switcher.tracking) switcher.cancel()
            reset()
            return false
        }
        velocity?.addMovement(event)
        val dx = x - downX
        val up = downY - y
        val inward = if (edge == Edge.RIGHT) -dx else dx
        val corner = edge == Edge.ASSISTANT
        val bottom = edge == Edge.BOTTOM || corner
        if (event.pointerCount != 1 || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (switcher.tracking) switcher.cancel()
            reset()
            return false
        }
        val owner = gestureOwner
        if (owner != null) {
            // Leave the motion stream with the picker. Its receiver animates the
            // editor back into the launcher on release, including a held swipe.
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                velocity?.computeCurrentVelocity(1000)
                val vy = -(velocity?.yVelocity ?: 0f)
                val vx = velocity?.xVelocity ?: 0f
                val fast = up > 25f && hypot(vx, vy) > density * 500f && vy > abs(vx) * .8f
                if (up > slop && up > abs(dx)) {
                    val action = Intent("com.miui.home.fullScreenGesture.actionUp")
                        .setPackage(owner.packageName).putExtra("actionUpSpeedAndDirection", if (fast) 5 else 10)
                    runCatching { service.sendBroadcast(action) }.onFailure { home() }
                }
                reset()
            }
            return false
        }
        if (shortcut != null) {
            updateShortcut(event)
            return true
        }
        // With three-button navigation only the optional side hold is active.
        // Leave ordinary touches and Back entirely with the foreground window.
        if (!gestureNavigation) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE && inward > abs(up)) trackEdgeHold(x, y, inward)
            else reset()
            return false
        }
        if (pendingConfirmation) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                if (up > slop * 2 && up > abs(dx)) {
                    confirmationUntil = event.eventTime + 2000L
                    if (shortcuts.options.value.hidden) service.home.toast(R.string.nav_swipe_again)
                }
                reset()
            }
            return false
        }
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            if (linePressed && hypot(dx, up) > slop) {
                linePressed = false
                previousTap = 0L
                main.removeCallbacks(triggerShortcut)
            }
            if (!committed) {
                if (!bottom && abs(up) > 2 * slop && abs(up) > 2 * inward) {
                    reset()
                    return false
                }
                val enough = if (bottom) up > slop || abs(dx) > 2 * slop else inward >= 8f * density && inward >= abs(up) / 2f
                if (!enough) return false
                if (!takePointers()) {
                    reset()
                    return false
                }
                committed = true
                if (!bottom) {
                    attachFeedback()
                    backNavigation?.begin(downX, downY, edge == Edge.RIGHT, displayWidth)
                }
            }
            if (corner) {
                if (assistantProgress < 1f) {
                    assistantProgress = (hypot(dx, up) / (55f * density)).coerceIn(0f, 1f)
                    if (assistantProgress == 1f) systemUi.launchAssistant(1, fromCorner = true)
                    else systemUi.assistantProgress(assistantProgress)
                }
                return true
            }
            if (bottom) systemUi.setGestureProgress(up / displayHeight)
            if (bottom && !trackingSwipe && !service.home.overview.value && flags and (4L or 128L) == 0L) {
                if (!switcher.tracking && abs(dx) > 14f * density && abs(dx) > abs(up) * 1.2f) {
                    switcher.begin(downX, dx, displayWidth)
                }
                if (switcher.tracking) {
                    if (up < maxOf(abs(dx), 45f * density)) {
                        switcher.move(dx)
                        return true
                    }
                }
            }
            val vertical = up > 12 * density && up > abs(dx)
            if (edge == Edge.BOTTOM && vertical && !trackingSwipe && deckSwipe == null && flags and 4L == 0L) {
                val host = service.home.overviewMotion
                if (host.inline) deckSwipe = host.beginDeckHome?.invoke(downX)
            }
            deckSwipe?.let { gesture ->
                gesture.move(dx, up)
                lastMotion = event.eventTime
                return true
            }
            if (bottom && !trackingSwipe && (vertical || dockGesture != null) && flags and 4L == 0L) {
                if (dockGesture == null && !switcher.tracking) {
                    val split = service.home.splitScreen.beginSwipe(downX, displayWidth, padSwipe?.active == true)
                    if (split?.single == true) safeArea = 125f
                    val dock = if (split == null) service.home.appDock else null
                    if (dock != null && dock.begin(displayWidth, displayHeight, event.downTime)) {
                        dockGesture = dock
                        if (padSwipe?.active != true) safeArea = dock.pull.safeArea
                    }
                }
                dockGesture?.let { dock ->
                    lastMotion = event.eventTime
                    lastX = x
                    lastY = y
                    if (up <= dock.pull.startMovingTask) {
                        dock.move(up, event.eventTime)
                        return true
                    }
                    taskStart = up
                }
                // GestureInterceptor delivers the initial point to the
                // tracker when a vertical move has won the pointer stream.
                tail.reset(event.eventTime)
                trackingSwipe = true
                sidebar.hide(back = false)
                switcher.resetHistory()
                val started = switcher.takeVertical(downX) || swipe.start(downX)
                draggingHome = !started && service.home.desktopFocused && !service.home.overview.value
            }
            if (edge == Edge.BOTTOM && trackingSwipe) {
                if (draggingHome && holding) {
                    // Once held, the 16 ms callback owns the follower. MOVE
                    // only supplies a new pivot and UP reads the last gap.
                    tail.updatePivot(dx, y, displayHeight)
                } else {
                    for (i in 0 until event.historySize) {
                        tail.move(event.getHistoricalEventTime(i), event.getHistoricalX(i) - downX,
                            event.getHistoricalY(i), displayHeight)
                    }
                    tail.move(event.eventTime, dx, y, displayHeight)
                }
                val elapsed = event.eventTime - lastMotion
                if (elapsed > 0L) speed = abs(lastY - y) / elapsed
                lastX = x
                lastY = y
                lastMotion = event.eventTime
                if (draggingHome) moveHome() else {
                    dockGesture?.move(up, event.eventTime)
                    swipe.move(dx, (up - taskStart).coerceAtLeast(0f), y)
                }
                if (!holding && up >= safeArea && !main.hasCallbacks(hold)) main.postAtTime(hold, tail.nextSample)
            }
            if (!bottom) {
                trackEdgeHold(x, y, inward)
                val ready = inward > 55f * density
                if (feedback.parent != null) feedback.show(inward, ready)
                backNavigation?.move(x, y, ready)
            }
        }
        val handled = committed
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            deckSwipe?.let { gesture ->
                val host = service.home.overviewMotion
                if (host.inline && host.deckHome === gesture) {
                    gesture.move(dx, up)
                    val tracker = velocity?.takeIf { event.eventTime - lastMotion <= 42L }
                    tracker?.computeCurrentVelocity(1000)
                    val dpi = service.resources.displayMetrics.ydpi.takeIf { it > 0 } ?: (160f * density)
                    if (gesture.release(tracker?.xVelocity ?: 0f, -(tracker?.yVelocity ?: 0f), dpi / 25.4f)) {
                        switcher.resetHistory()
                        host.close()
                    }
                }
                deckSwipe = null
                reset()
                return true
            }
            if (linePressed && !committed) finishLineTap(event.eventTime)
            if (switcher.tracking) {
                velocity?.computeCurrentVelocity(1000)
                switcher.release(abs(dx) > 65 * density && abs(dx) > up * 1.2f, velocity?.xVelocity ?: 0f)
            } else if (committed && !corner) {
                val elapsed = event.eventTime - event.downTime
                if (!bottom) {
                    val invoke = shouldCommitBack(inward, density, elapsed)
                    backNavigation?.move(x, y, invoke)
                    if (invoke) back()
                    reset()
                    return handled
                }
                val idle = event.eventTime - lastMotion
                if (trackingSwipe && !(draggingHome && holding)) tail.advance(event.eventTime)
                val paused = up >= safeArea && (holding || abs(lastY - y) <= slop && tail.settled())
                velocity?.computeCurrentVelocity(1000)
                val speed = if (idle >= 40L) 0f else -(velocity?.yVelocity ?: 0f) / density
                val overview = flags and 128L == 0L && when {
                    overviewConfirmed -> true
                    draggingHome && holding -> {
                        val sideSpeed = if (idle >= 40L) 0f else (velocity?.xVelocity ?: 0f) / density
                        tail.releaseHomeHold(up, safeArea, speed, sideSpeed,
                            service.resources.configuration.smallestScreenWidthDp >= 600)
                    }
                    else -> paused && entersOverview(up / density, speed, elapsed, idle >= 40L, draggingHome)
                }
                if (overview) signalOverview()
                if (BuildConfig.DEBUG) Log.d(TAG, "End swipe: elapsed=$elapsed idle=$idle up=${up.toInt()} " +
                    "speed=${speed.toInt()} pause=$paused overview=$overview fromHome=$draggingHome " +
                    "hold=$holding releaseGap=${tail.verticalGap}")
                val goal = when {
                    overview -> SwipeUpTransition.Destination.OVERVIEW
                    up >= safeArea || up > (if (dockGesture != null) 150f else 38 * density) && speed > 500f ->
                        SwipeUpTransition.Destination.HOME
                    else -> SwipeUpTransition.Destination.APP
                }
                service.home.splitScreen.endSwipe(goal)
                dockGesture?.let { dock ->
                    if (goal == SwipeUpTransition.Destination.OVERVIEW) dock.close()
                    else dock.release(goal == SwipeUpTransition.Destination.APP && speed > -500f)
                    dockGesture = null
                }
                val transferred = if (draggingHome && overview) {
                    service.home.overviewMotion.show()
                    true
                } else trackingSwipe && !draggingHome && swipe.release(goal)
                trackingSwipe = false
                if (!transferred) {
                    when {
                        overview -> showOverview()
                        goal == SwipeUpTransition.Destination.HOME -> home()
                    }
                }
            }
            reset()
        }
        return handled
    }

    private fun attachFeedback() {
        val right = edge == Edge.RIGHT
        val gravity = Gravity.TOP or if (right) Gravity.RIGHT else Gravity.LEFT
        val attributes = params(feedback.panelWidth, feedback.panelHeight, EDGE_PANEL, gravity, "HomeBackPreview")
        attributes.flags = attributes.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        attributes.y = feedback.prepare(right, downY, displayHeight)
        runCatching {
            if (feedback.parent != null) window.updateViewLayout(feedback, attributes)
            else window.addView(feedback, attributes)
        }.onFailure { Log.d(TAG, "Edge preview unavailable", it) }
    }

    private fun removeFeedback() {
        if (feedback.parent != null) window.removeViewImmediate(feedback)
    }

    private fun reset() {
        deckSwipe?.cancel()
        deckSwipe = null
        service.home.splitScreen.endSwipe(SwipeUpTransition.Destination.APP)
        if (padSwipe?.active == true) padSwipe?.reset()
        dockGesture?.hide()
        dockGesture = null
        taskStart = 0f
        holdFeedbackSent = false
        overviewConfirmed = false
        main.removeCallbacks(hold)
        main.removeCallbacks(triggerShortcut)
        if (shortcut?.id == "VoiceAssistantVoiceInput") shortcuts.sendRegion("cancel", false)
        shortcut = null
        pendingConfirmation = false
        linePressed = false
        edgeWaiting = false
        if (edge == Edge.BOTTOM && committed) systemUi.setGestureProgress(0f)
        if (edge == Edge.ASSISTANT && assistantProgress > 0f && assistantProgress < 1f) {
            assistantReset = ValueAnimator.ofFloat(assistantProgress, 0f).apply {
                duration = (300 * assistantProgress).toLong()
                interpolator = DecelerateInterpolator()
                addUpdateListener { systemUi.assistantProgress(it.animatedValue as Float) }
                start()
            }
        }
        assistantProgress = 0f
        velocity?.recycle()
        velocity = null
        gestureOwner = null
        if (draggingHome) service.home.overviewMotion.cancelPull()
        else if (trackingSwipe) swipe.release(SwipeUpTransition.Destination.APP)
        trackingSwipe = false
        draggingHome = false
        if (gestureNavigation && (edge == Edge.LEFT || edge == Edge.RIGHT)) {
            backNavigation?.finish(false)
            if (committed && feedback.parent != null) feedback.dismiss(::removeFeedback)
        }
        holding = false
        committed = false
        edge = Edge.NONE
        if (pendingDisplayUpdate) {
            if (monitor != null) updateDisplay()
            else {
                // Replace fallback edge views after their touch dispatch returns.
                pendingDisplayUpdate = false
                main.post { refresh() }
            }
        }
    }

    private fun home() {
        switcher.resetHistory()
        service.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .setClass(service, Launcher::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    private fun back() {
        if (sidebar.hide(back = true)) {
            backNavigation?.finish(false)
            return
        }
        if (backNavigation?.finish(true) == true) return
        service.home.scope.launch {
            val time = SystemClock.uptimeMillis()
            val canInject = service.checkSelfPermission("android.permission.INJECT_EVENTS") == PackageManager.PERMISSION_GRANTED
            runCatching {
                for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    val key = KeyEvent(time, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BACK,
                        0, 0, -1, 0, KeyEvent.FLAG_FROM_SYSTEM or KeyEvent.FLAG_VIRTUAL_HARD_KEY, InputDevice.SOURCE_KEYBOARD)
                    if (canInject) {
                        input.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Integer.TYPE).invoke(input, key, 0)
                    } else systemUi.dispatchBack(key)
                }
            }.onFailure { Log.w(TAG, "Back dispatch failed", it) }
        }
    }

    companion object {
        private const val TAG = "HomeGestures"
        private const val NAV_PANEL = 2024
        private const val EDGE_PANEL = 2027
    }
}
