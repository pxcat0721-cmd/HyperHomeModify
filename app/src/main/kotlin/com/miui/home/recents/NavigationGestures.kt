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
import android.hardware.display.DisplayManager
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
import android.view.Surface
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
import com.miui.home.model.foldableDevice
import com.miui.home.model.isLauncherTablet
import com.miui.home.ui.AppDock
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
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

// Matches HyperOS 4 (8.01.03.1675) GestureTouchableRegion::update_region_inner:
// hidden gesture line uses 21 dp in portrait and 13 dp in landscape; visible line
// uses 20 dp in split screen, 25 dp on tablets, and 29 dp on phones/foldables.
internal fun bottomGestureHeightPx(
    density: Float,
    lineHidden: Boolean,
    landscape: Boolean = false,
    tablet: Boolean = false,
    splitScreen: Boolean = false,
): Float {
    val dp = when {
        lineHidden -> if (landscape) 13f else 21f
        splitScreen -> 20f
        tablet -> 25f
        else -> 29f
    }
    return dp * density
}

// Maps the full-width bottom gesture strip into natural (rotation 0) display coordinates
// for MiuiInputManager.setDelayRegion, matching GestureTouchableRegion::update_region_inner.
internal fun gestureDelayBounds(
    displayWidth: Int,
    displayHeight: Int,
    rotation: Int,
    bottomHeightPx: Float,
): FloatArray? {
    if (displayWidth <= 0 || displayHeight <= 0 || bottomHeightPx <= 0f) return null
    val rotated = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
    val naturalWidth = if (rotated) displayHeight else displayWidth
    val naturalHeight = if (rotated) displayWidth else displayHeight
    val height = bottomHeightPx.coerceIn(0f, (if (rotated) naturalWidth else naturalHeight).toFloat())
    return when (rotation) {
        Surface.ROTATION_90 -> floatArrayOf(0f, 0f, height, naturalHeight.toFloat())
        Surface.ROTATION_180 -> floatArrayOf(0f, 0f, naturalWidth.toFloat(), height)
        Surface.ROTATION_270 -> floatArrayOf(
            (naturalWidth - height).coerceAtLeast(0f), 0f, naturalWidth.toFloat(), naturalHeight.toFloat(),
        )
        else -> floatArrayOf(
            0f, (naturalHeight - height).coerceAtLeast(0f), naturalWidth.toFloat(), naturalHeight.toFloat(),
        )
    }
}

internal data class EdgeStubLayout(val width: Int, val top: Int, val height: Int)

internal data class IntentBallCoords(
    val edgeX: Float,
    val edgeY: Float,
    val fingerX: Float,
    val fingerY: Float,
)

// Thread-safe session coordinator shared between NavigationGestures (main thread) and
// WindowVisibilityProvider.call("xiaoai_ball_ready") (binder thread), matching HyperOS 4
// (8.01.03.1675) IntentBallHelper.
internal class IntentBallState {
    private val lock = Any()
    private var session: String? = null
    private var gestureActive = false
    private var ballReady = false
    private var coords = IntentBallCoords(0f, 0f, 0f, 0f)

    val hasSession: Boolean get() = synchronized(lock) { session != null }
    val isReady: Boolean get() = synchronized(lock) { ballReady }
    fun isReadyFor(sessionId: String): Boolean = synchronized(lock) { gestureActive && ballReady && session == sessionId }

    fun begin(
        edgeX: Float,
        edgeY: Float,
        fingerX: Float,
        fingerY: Float,
        sessionId: String = UUID.randomUUID().toString(),
    ): String = synchronized(lock) {
        session = sessionId
        gestureActive = true
        ballReady = false
        coords = IntentBallCoords(edgeX, edgeY, fingerX, fingerY)
        sessionId
    }

    fun update(edgeX: Float, edgeY: Float, fingerX: Float, fingerY: Float) = synchronized(lock) {
        if (gestureActive && !ballReady) {
            coords = IntentBallCoords(edgeX, edgeY, fingerX, fingerY)
        }
    }

    fun confirmReady(incomingSession: String): IntentBallCoords? = synchronized(lock) {
        if (!gestureActive || session == null || session != incomingSession) return null
        ballReady = true
        coords
    }

    fun end(isUp: Boolean): Pair<String, String>? = synchronized(lock) {
        val activeSession = session
        val wasReady = ballReady
        session = null
        gestureActive = false
        ballReady = false
        if (activeSession == null) return null
        when {
            isUp && wasReady -> NavigationActions.INTENT_BALL_UP to activeSession
            !wasReady -> NavigationActions.INTENT_BALL_CANCEL to activeSession
            // ACTION_CANCEL after ballReady is the FLAG_SLIPPERY handoff to XiaoAi's window.
            else -> null
        }
    }

    fun clear() = synchronized(lock) {
        session = null
        gestureActive = false
        ballReady = false
    }
}

// Matches stock HyperOS 4 (8.01.03.1675) BaseRecentsImpl::should_add_gesture_stub.
internal fun shouldAttachEdgeStubs(gestureNavigation: Boolean, hasEdgeHold: Boolean): Boolean =
    gestureNavigation || hasEdgeHold

// SystemUI owns bottom swipes while expanded, but remains a back destination.
internal fun edgeStubHidden(flags: Long, coveringWindows: Set<String>): Boolean =
    flags and 73L != 0L || coveringWindows.isNotEmpty()

// Matches stock HyperOS 4 (8.01.03.1675) GestureTouchableRegion::update_region_inner:
// - Width: 24 dp on foldables, 21 dp on standard phones and tablets.
// - Portrait: from 2 * statusBarHeight down to displayHeight - (25 dp tablet / 29 dp phone).
// - Landscape phone: centered 60% of display height.
// - Landscape tablet / unfolded large foldable: 2 * statusBarHeight down to displayHeight - 93 dp.
internal fun edgeStubLayout(
    displayWidth: Int,
    displayHeight: Int,
    density: Float,
    statusBarHeight: Int,
    foldable: Boolean = false,
    tablet: Boolean = false,
): EdgeStubLayout? {
    if (displayWidth <= 0 || displayHeight <= 0 || density <= 0f) return null
    val width = ((if (foldable) 24f else 21f) * density).roundToInt().coerceIn(1, (displayWidth / 2).coerceAtLeast(1))
    val landscape = displayWidth > displayHeight
    val largeDisplay = tablet || (foldable && minOf(displayWidth, displayHeight) / density >= 600f)
    val top: Int
    val bottom: Int
    if (!landscape) {
        top = if (statusBarHeight > 0) (2 * statusBarHeight).coerceAtMost(displayHeight / 3) else 0
        val bottomInset = ((if (tablet) 25f else 29f) * density).roundToInt()
        bottom = (displayHeight - bottomInset).coerceAtLeast(top + 1)
    } else if (largeDisplay) {
        top = if (statusBarHeight > 0) {
            (2 * statusBarHeight).coerceAtMost(displayHeight / 3)
        } else {
            (displayHeight * 0.2f).roundToInt()
        }
        val bottomInset = (93f * density).roundToInt()
        bottom = (displayHeight - bottomInset).coerceAtLeast(top + 1)
    } else {
        top = (displayHeight * 0.2f).roundToInt()
        bottom = (displayHeight * 0.8f).roundToInt().coerceAtLeast(top + 1)
    }
    return EdgeStubLayout(width = width, top = top, height = (bottom - top).coerceAtMost(displayHeight - top))
}

// The native input dispatcher retains this region after the previous Home process has exited.
// While a delay region is active, MiInputDispatcher holds DOWN in the bottom strip until the
// swipe-up monitor either pilfers the gesture or calls requestRedirect(eventId) to penetrate it.
private object GestureDelayRegion {
    private val manager by lazy {
        runCatching { Class.forName("miui.hardware.input.MiuiInputManager").getMethod("getInstance").invoke(null) }.getOrNull()
    }
    private val update by lazy {
        val float = java.lang.Float.TYPE
        runCatching { manager?.javaClass?.getMethod("setDelayRegion", Integer.TYPE, float, float, float, float) }.getOrNull()
    }
    private val redirect by lazy {
        runCatching { manager?.javaClass?.getMethod("requestRedirect", Integer.TYPE) }.getOrNull()
    }
    private val motionEventId by lazy {
        runCatching { MotionEvent::class.java.getMethod("getId") }.getOrNull()
    }
    private var lastDisplayId: Int? = null
    private var lastBounds: FloatArray? = null

    fun set(displayId: Int, bounds: FloatArray? = null, force: Boolean = false) {
        val method = update ?: return
        val next = bounds ?: floatArrayOf(0f, 0f, 0f, 0f)
        if (!force && lastDisplayId == displayId && lastBounds?.contentEquals(next) == true) return
        runCatching {
            method.invoke(manager, displayId, next[0], next[1], next[2], next[3])
        }.onSuccess {
            lastDisplayId = displayId
            lastBounds = next.copyOf()
        }.onFailure { Log.w("HomeGestures", "Cannot synchronize navigation input region", it) }
    }

    fun eventId(event: MotionEvent): Int? = runCatching {
        motionEventId?.invoke(event) as? Int
    }.getOrNull()

    fun requestRedirect(eventId: Int): Boolean {
        val method = redirect ?: return false
        return runCatching {
            method.invoke(manager, eventId)
            true
        }.onFailure { Log.w("HomeGestures", "Cannot redirect delayed navigation event $eventId", it) }
            .getOrDefault(false)
    }
}

class NavigationGestures(
    private val service: Service,
    private val showOverview: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val keys = service.getSystemService<KeyguardManager>()!!
    private val input = service.getSystemService<InputManager>()!!
    private val displays = service.getSystemService<DisplayManager>()
    private val window = service.getSystemService<WindowManager>()!!
    private val activity = service.getSystemService<ActivityManager>()!!
    private val tablet by lazy { service.isLauncherTablet() }
    private val flags get() = service.home.systemUiFlags.value
    private val shadeVisible get() = systemShadeVisible(flags)
    private val splitActive get() = service.home.splitScreen.splitState.value == 2
    private val density get() = service.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(service).scaledTouchSlop
    private val feedback by lazy { GestureFeedback(service) }
    private val backNavigation by lazy {
        runCatching { BackNavigation() }.onFailure { Log.w(TAG, "No predictive back service", it) }.getOrNull()
    }
    private val swipe = SwipeUpTransition(service, showOverview)
    private val recentsInput = RecentsInput(service) {
        swipe.acceptsLauncherInput() && !keys.isKeyguardLocked && !shadeVisible &&
            edge == Edge.NONE && sideEdge == SideEdge.NONE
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
    private var leftStub: View? = null
    private var rightStub: View? = null
    private var bottomFallback: View? = null
    private var lastStubLayout: EdgeStubLayout? = null
    private val edgeStubsAttached get() = leftStub != null || rightStub != null
    private val hasEdgeHold get() = shortcuts.options.value.selected(NavTrigger.EDGE_HOLD) != null
    private var edge = Edge.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastMotion = 0L
    private var committed = false
    private var holding = false
    private var holdFeedbackSent = false
    private val tail = GestureTail()
    private val padSwipe by lazy { if (service.isLauncherTablet()) TabletSwipe() else null }
    private var dockGesture: AppDock? = null
    private var taskStart = 0f
    private var safeArea = 250f
    private var displayWidth = 0
    private var displayHeight = 0
    private var displayRotation = Surface.ROTATION_0
    private var pendingDisplayUpdate = false
    private var delayDownId: Int? = null
    private var redirectedDownId: Int? = null
    private var pilfered = false
    private var sideEdge = SideEdge.NONE
    private var sideFromStub = false
    private var sideFromShade = false
    private val backMotion = BackMotionHistory()
    private var sideDownX = 0f
    private var sideDownY = 0f
    private var sideLastX = 0f
    private var sideLastY = 0f
    private var sideLastTime = 0L
    private var sideCommitted = false
    private var sideDownId: Int? = null
    private var sideRedirectedId: Int? = null
    private var sideShortcutActive = false
    private var sidebarChecked = false
    private var sidebarEligible = false
    private var sidebarSplit = false
    private var sidebarSeparated = false
    private var splitAnchorX = 0f
    private var splitAnchorY = 0f
    private var holdZoneEnteredAt = 0L
    private var stationarySince = 0L
    private var feedbackSession = 0
    private val intentBall = IntentBallState()
    private var intentBallAction: NavAction? = null
    private var slipperyStub: View? = null
    private val extraFlagsField by lazy {
        runCatching { WindowManager.LayoutParams::class.java.getField("extraFlags") }.getOrNull()
    }
    private val switcher = QuickSwitch(service, swipe)
    private val sidebar = SidebarOverlay(service)
    private var gestureSettings: Job? = null
    private val exclusions = GestureExclusions()
    private val shortcuts get() = service.home.navigationActions
    private val accessibility = service.getSystemService<AccessibilityManager>()!!
    private var linePressed = false
    private var previousTap = 0L
    private var previousX = 0f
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

    private enum class Edge { NONE, BOTTOM, ASSISTANT }
    private enum class SideEdge { NONE, LEFT, RIGHT }

    private val triggerShortcut = Runnable {
        if (!linePressed) return@Runnable
        val action = shortcuts.options.value.selected(NavTrigger.LONG_PRESS) ?: return@Runnable
        if (keys.isKeyguardLocked || shadeVisible || accessibility.isTouchExplorationEnabled) return@Runnable
        if (!shortcuts.invoke(action)) return@Runnable
        shortcut = action
        insideRecordArea = true
        previousTap = 0
        takePointers()
        committed = false
    }

    private val sidePauseCheck = Runnable { evaluateSideHoldPause(SystemClock.uptimeMillis()) }
    private val sideFallbackTrigger = Runnable { triggerSideHold() }
    private val feedbackHandoffTimeout = Runnable { removeFeedback() }

    private fun signalOverview() {
        if (holdFeedbackSent) return
        holdFeedbackSent = true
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
                if (!draggingHome) return
                if (leavesHomeHold(displayHeight - lastY, lastX - downX)) {
                    holding = false
                    holdFeedbackSent = false
                    moveHome()
                } else main.postAtTime(this, tail.nextSample)
                return
            }
            if (downY - lastY < safeArea) return
            if (!tail.settled()) {
                main.postAtTime(this, tail.nextSample)
                return
            }
            // isTailCatcherHold checks the velocity vector only on the app path.
            if (!draggingHome && now - lastMotion < 40L) {
                val movement = tail.velocity()
                val magnitude = hypot(movement.x, movement.y)
                if (magnitude >= 1000f * density) {
                    main.postAtTime(this, tail.nextSample)
                    return
                }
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
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || !observed) return
            val rotation = displays?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: return
            val bounds = window.maximumWindowMetrics.bounds
            if (rotation == displayRotation && bounds.width() == displayWidth && bounds.height() == displayHeight) return
            if (edge != Edge.NONE || sideEdge != SideEdge.NONE || padSwipe?.active == true) {
                pendingDisplayUpdate = true
                return
            }
            if (monitor != null || edgeStubsAttached || bottomFallback != null) updateDisplay()
        }
    }
    private val redirectTimeout = Runnable { redirectPendingDown() }

    private fun inDelayRegion(y: Float): Boolean =
        gestureNavigation && monitor != null && !shadeVisible && y >= displayHeight - bottomGestureHeight - 1f

    private fun redirectEventId(eventId: Int?) {
        if (eventId == null || pilfered || eventId == redirectedDownId) return
        if (GestureDelayRegion.requestRedirect(eventId)) {
            redirectedDownId = eventId
            if (delayDownId == eventId) delayDownId = null
        }
    }

    private fun redirectPendingDown() {
        main.removeCallbacks(redirectTimeout)
        val id = delayDownId ?: return
        redirectEventId(id)
    }

    private fun clearDelayRedirect() {
        main.removeCallbacks(redirectTimeout)
        delayDownId = null
        pilfered = false
    }

    private fun redirectSideEvent(eventId: Int?) {
        if (eventId == null || eventId == sideRedirectedId) return
        if (GestureDelayRegion.requestRedirect(eventId)) {
            sideRedirectedId = eventId
            if (sideDownId == eventId) sideDownId = null
        }
    }

    private fun redirectSideDown() {
        val id = sideDownId ?: return
        redirectSideEvent(id)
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
        displays?.registerDisplayListener(displayListener, main)
        service.home.intentBallReady = ::handleIntentBallReady
        assistantSettings.onChange(false)
        service.home.backHook.start()
        refresh()
    }

    fun stop() {
        service.home.backHook.stop()
        if (observed) {
            service.contentResolver.unregisterContentObserver(settings)
            service.contentResolver.unregisterContentObserver(assistantSettings)
            displays?.unregisterDisplayListener(displayListener)
        }
        service.home.intentBallReady = null
        if (observed) GestureDelayRegion.set(Display.DEFAULT_DISPLAY, null, force = true)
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
        if (gestureNavigation == enabled && (monitor != null || edgeStubsAttached || bottomFallback != null)) {
            // Starting transient Home from a landscape task sends a portrait
            // configuration before UP. Releasing the monitor here would return
            // the gesture to the app. Keep its original coordinate space.
            if (edge != Edge.NONE || sideEdge != SideEdge.NONE || padSwipe?.active == true) {
                pendingDisplayUpdate = true
                return
            }
            updateDisplay()
            return
        }
        release()
        gestureNavigation = enabled
        updateDisplay()
        gestureSettings?.cancel()
        if (gestureNavigation && !attachMonitor()) attachBottomFallback()
        syncEdgeStubs()
        gestureSettings = service.home.scope.launch(Dispatchers.Main.immediate) {
            if (edgeStubsAttached) launch { feedback.loadArtwork() }
            launch {
                service.home.systemUiFlags.map(::systemShadeVisible).distinctUntilChanged().collect { expanded ->
                    // While a system panel is open, its window needs the entire
                    // bottom stream, including DOWN, to track dismissal.
                    syncDelayRegion(expanded)
                    syncEdgeStubVisibility()
                    if (sideEdge != SideEdge.NONE && expanded != sideFromShade) resetSideEdge()
                    if (expanded) {
                        service.home.appDock?.close()
                        switcher.cancel()
                        reset()
                    }
                }
            }
            launch {
                service.home.systemUiFlags.map { it and 73L != 0L }.distinctUntilChanged().collect {
                    syncEdgeStubVisibility()
                }
            }
            launch {
                service.home.coveringWindows.map { it.isNotEmpty() }.distinctUntilChanged().collect {
                    syncEdgeStubVisibility()
                }
            }
            launch {
                shortcuts.options.map { it.hidden }.distinctUntilChanged().collect {
                    syncDelayRegion(shadeVisible)
                }
            }
            launch {
                service.home.splitScreen.splitState.map { it == 2 }.distinctUntilChanged().collect {
                    syncDelayRegion(shadeVisible)
                }
            }
            shortcuts.options.map { it.selected(NavTrigger.EDGE_HOLD)?.id }
                .distinctUntilChanged().collect { shortcut ->
                    exclusions.update(gestureNavigation || shortcut != null)
                    sidebar.connect(shortcut == SidebarOverlay.ID)
                    syncEdgeStubs()
                    if (!gestureNavigation) {
                        if (shortcut == null || edgeStubsAttached) releaseMonitor()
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
        displayRotation = displays?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        if (monitor != null) syncDelayRegion(shadeVisible)
        if (edgeStubsAttached) syncEdgeStubs()
    }

    private fun syncDelayRegion(expanded: Boolean) {
        val bounds = if (gestureNavigation && monitor != null && !expanded) {
            gestureDelayBounds(displayWidth, displayHeight, displayRotation, bottomGestureHeight)
        } else null
        GestureDelayRegion.set(Display.DEFAULT_DISPLAY, bounds)
    }

    private fun releaseMonitor() {
        receiver?.let { dispose(it) }
        monitor?.let { dispose(it) }
        receiver = null
        monitor = null
    }

    private fun releaseEdgeStubs() {
        if (sideFromStub && sideEdge != SideEdge.NONE) resetSideEdge(immediateFeedback = true)
        slipperyStub = null
        leftStub?.let { if (it.parent != null) window.removeViewImmediate(it) }
        rightStub?.let { if (it.parent != null) window.removeViewImmediate(it) }
        leftStub = null
        rightStub = null
        lastStubLayout = null
    }

    // Matches HyperOS 4 (8.01.03.1675) GestureStubViewWindow::set_slippery (FLAG_SLIPPERY = 0x20000000).
    private fun setStubSlippery(stub: View?, enabled: Boolean) {
        val view = stub ?: return
        if (view.parent == null) return
        val attrs = view.layoutParams as? WindowManager.LayoutParams ?: return
        val nextFlags = if (enabled) attrs.flags or FLAG_SLIPPERY else attrs.flags and FLAG_SLIPPERY.inv()
        if (attrs.flags == nextFlags) return
        attrs.flags = nextFlags
        runCatching { window.updateViewLayout(view, attrs) }
            .onSuccess { slipperyStub = if (enabled) view else slipperyStub?.takeUnless { it === view } }
            .onFailure { Log.w(TAG, "Cannot update slippery flag ($enabled)", it) }
    }

    private fun clearStubSlippery() {
        val stub = slipperyStub ?: return
        slipperyStub = null
        setStubSlippery(stub, enabled = false)
    }

    // Invoked on Binder thread from WindowVisibilityProvider.call("xiaoai_ball_ready").
    private fun handleIntentBallReady(session: String): Bundle? {
        val coords = intentBall.confirmReady(session) ?: return null
        val applyHandoff = {
            if (sideEdge != SideEdge.NONE && intentBall.isReadyFor(session)) {
                val activeStub = if (sideEdge == SideEdge.RIGHT) rightStub else leftStub
                if (sideFromStub) setStubSlippery(activeStub, enabled = true)
                service.home.haptics.play(HomeHaptics.Effect.HOLD)
                backNavigation?.finish(false)
                if (feedback.parent != null) feedback.dismiss(::removeFeedback)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyHandoff()
        } else {
            val latch = CountDownLatch(1)
            main.post {
                try {
                    applyHandoff()
                } finally {
                    latch.countDown()
                }
            }
            try {
                latch.await(INTENT_BALL_READY_WAIT_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
            }
        }
        return Bundle(4).apply {
            putFloat("edge_x", coords.edgeX)
            putFloat("edge_y", coords.edgeY)
            putFloat("finger_x", coords.fingerX)
            putFloat("finger_y", coords.fingerY)
        }
    }

    private fun release() {
        pendingDisplayUpdate = false
        service.home.appDock?.close()
        switcher.cancel()
        reset()
        resetSideEdge(immediateFeedback = true)
        feedback.stop()
        removeFeedback()
        recentsInput.release()
        releaseMonitor()
        releaseEdgeStubs()
        bottomFallback?.let { if (it.parent != null) window.removeViewImmediate(it) }
        bottomFallback = null
    }

    private fun dispose(target: Any) {
        runCatching { target.javaClass.getMethod("dispose").invoke(target) }
            .onFailure { Log.w(TAG, "Gesture channel already closed", it) }
    }

    // HyperOS exposes the platform gesture channel to its selected system home.
    // The foreground task keeps input until a bottom or pad swipe is recognized.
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

    private fun params(
        width: Int,
        height: Int,
        type: Int,
        gravity: Int,
        title: String,
        disableRotationFade: Boolean = false,
    ) = WindowManager.LayoutParams(
        width, height, type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        this.gravity = gravity
        this.title = title
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        if (disableRotationFade) {
            extraFlagsField?.let { field ->
                try {
                    field.setInt(this, field.getInt(this) or WINDOW_EXTRA_FLAG_DISABLE_FADE_ROTATION_ANIMATION)
                } catch (_: ReflectiveOperationException) {
                }
            }
        }
    }

    private fun statusBarHeightPx(): Int {
        val id = service.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) service.resources.getDimensionPixelSize(id) else 0
    }

    // Matches HyperOS 4 (8.01.03.1675) BaseRecentsImpl::add_gesture_stub_view_window:
    // GestureStubLeft/Right sit at TYPE_MAGNIFICATION_OVERLAY (2027, Z-layer 28), strictly
    // below SecurityCenter's Smart Sidebar handle (TYPE_DISPLAY_OVERLAY 2026, Z-layer 29).
    private fun syncEdgeStubs() {
        if (!shouldAttachEdgeStubs(gestureNavigation, hasEdgeHold)) {
            releaseEdgeStubs()
            return
        }
        if (service.checkSelfPermission("android.permission.INTERNAL_SYSTEM_WINDOW") != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val layout = edgeStubLayout(
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            density = density,
            statusBarHeight = statusBarHeightPx(),
            foldable = foldableDevice,
            tablet = tablet,
        ) ?: return
        val hidden = edgeStubHidden(flags, service.home.coveringWindows.value)
        val visibility = if (hidden) View.GONE else View.VISIBLE

        fun ensureStub(existing: View?, right: Boolean): View? {
            val gravity = Gravity.TOP or if (right) Gravity.RIGHT else Gravity.LEFT
            val title = if (right) "GestureStubRight" else "GestureStubLeft"
            val attrs = params(layout.width, layout.height, EDGE_PANEL, gravity, title, disableRotationFade = true)
            attrs.y = layout.top
            if (existing != null && existing.parent != null) {
                if (existing.visibility != visibility) existing.visibility = visibility
                if (lastStubLayout != layout) {
                    runCatching { window.updateViewLayout(existing, attrs) }
                        .onFailure { Log.w(TAG, "Cannot update $title", it) }
                }
                return existing
            }
            val view = View(service).apply {
                this.visibility = visibility
                setOnTouchListener { _, event -> stubMotion(event, right) }
            }
            return runCatching {
                window.addView(view, attrs)
                view
            }.onFailure {
                Log.w(TAG, "Cannot attach $title", it)
            }.getOrNull()
        }

        leftStub = ensureStub(leftStub, right = false)
        rightStub = ensureStub(rightStub, right = true)
        lastStubLayout = layout
    }

    private fun syncEdgeStubVisibility() {
        val hidden = edgeStubHidden(flags, service.home.coveringWindows.value)
        val visibility = if (hidden) View.GONE else View.VISIBLE
        leftStub?.takeIf { it.visibility != visibility }?.visibility = visibility
        rightStub?.takeIf { it.visibility != visibility }?.visibility = visibility
        val bottomVisibility = if (shadeVisible) View.GONE else View.VISIBLE
        bottomFallback?.takeIf { it.visibility != bottomVisibility }?.visibility = bottomVisibility
        if (hidden && sideEdge != SideEdge.NONE) resetSideEdge()
    }

    private fun attachBottomFallback() {
        if (service.checkSelfPermission("android.permission.INTERNAL_SYSTEM_WINDOW") != PackageManager.PERMISSION_GRANTED) return
        val bottom = (22 * density).toInt()
        val attributes = params(-1, bottom, NAV_PANEL, Gravity.BOTTOM, "GestureStubHome")
        val view = View(service).apply {
            visibility = if (shadeVisible) View.GONE else View.VISIBLE
            setOnTouchListener { _, event ->
                motion(event)
                true
            }
        }
        runCatching { window.addView(view, attributes) }
            .onSuccess { bottomFallback = view }
            .onFailure { Log.w(TAG, "Cannot attach GestureStubHome", it) }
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

    @Suppress("DEPRECATION")
    private fun isExternalAppForeground(): Boolean {
        val task = runCatching { activity.getRunningTasks(1).firstOrNull() }.getOrNull() ?: return false
        val top = task.topActivity
        return isExternalAppTask(
            topPackage = top?.packageName,
            topClassName = top?.className,
            homePackage = service.packageName,
            activityType = task.taskActivityType(),
            isHomeBase = task.baseIntent.hasCategory(Intent.CATEGORY_HOME),
        )
    }

    private val bottomGestureHeight get() = bottomGestureHeightPx(
        density = density,
        lineHidden = shortcuts.options.value.hidden,
        landscape = displayWidth > displayHeight,
        tablet = tablet,
        splitScreen = splitActive,
    )

    private fun beginBottom(x: Float, y: Float): Edge {
        if (!gestureNavigation || shadeVisible || keys.isKeyguardLocked || flags and 73L != 0L) return Edge.NONE
        val bottom = bottomGestureHeight
        val inside = y >= displayHeight - bottom ||
            y >= displayHeight - bottom * 2 && navRegion?.contains(x.toInt(), y.toInt()) == true
        if (!inside || flags and 256L != 0L) return Edge.NONE
        val corner = min(x, displayWidth - x) < 48f * density
        return if (corner && assistantSupported && !assistantVisible && flags and 1024L == 0L) {
            Edge.ASSISTANT
        } else {
            Edge.BOTTOM
        }
    }

    private fun beginFallbackSide(x: Float, y: Float): SideEdge {
        if (!shouldAttachEdgeStubs(gestureNavigation, hasEdgeHold)) return SideEdge.NONE
        val layout = edgeStubLayout(displayWidth, displayHeight, density, statusBarHeightPx(), foldableDevice, tablet)
            ?: return SideEdge.NONE
        if (y < layout.top || y >= layout.top + layout.height) return SideEdge.NONE
        return when {
            x < layout.width -> SideEdge.LEFT
            x > displayWidth - layout.width -> SideEdge.RIGHT
            else -> SideEdge.NONE
        }
    }

    private fun takePointers(): Boolean {
        val owner = monitor ?: return true
        val taken = runCatching { owner.javaClass.getMethod("pilferPointers").invoke(owner) }.isSuccess
        if (taken) {
            pilfered = true
            main.removeCallbacks(redirectTimeout)
            delayDownId = null
        }
        return taken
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

    private fun stubMotion(event: MotionEvent, fromRight: Boolean): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return false
        return sideEdgeMotion(event, fromRight = fromRight, fromStub = true)
    }

    private fun sideEdgeMotion(event: MotionEvent, fromRight: Boolean, fromStub: Boolean): Boolean {
        val x = event.rawX
        val y = event.rawY
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            resetSideEdge(immediateFeedback = true)
            val downId = if (fromStub) GestureDelayRegion.eventId(event) else null
            if (downId != null && downId == sideRedirectedId) return false
            val panel = shadeVisible
            val disabled = keys.isKeyguardLocked || edgeStubHidden(flags, service.home.coveringWindows.value) ||
                !shouldAttachEdgeStubs(gestureNavigation, hasEdgeHold)
            // Never let the app underneath the panel claim its predictive back stream.
            val blocked = if (panel) !gestureNavigation else
                service.home.gestureLesson != null || exclusions.contains(x, y) || appOwnsGesture()
            if (disabled || blocked) {
                if (fromStub) redirectSideEvent(downId)
                return false
            }
            service.home.appDock?.hide()
            switcher.resetHistory()
            if (switcher.tracking) switcher.cancel()
            if (!panel && gestureNavigation && service.home.backHook.acceptEdgeDown(event, fromRight)) {
                if (fromStub) redirectSideEvent(downId)
                return false
            }
            sideEdge = if (fromRight) SideEdge.RIGHT else SideEdge.LEFT
            sideFromStub = fromStub
            sideFromShade = panel
            backMotion.reset(event.eventTime, y)
            sideDownX = x
            sideDownY = y
            sideLastX = x
            sideLastY = y
            sideLastTime = event.eventTime
            sideDownId = downId
            return fromStub
        }
        if (sideEdge == SideEdge.NONE) return false
        if (shadeVisible != sideFromShade || event.pointerCount != 1 || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            // MiInputDispatcher already penetrates GESTURE_LEFT/RIGHT natively on ACTION_CANCEL
            // (vertical drag, 150 ms stationary timeout) and multi-finger/UP release; only redirect
            // explicitly if the stub itself aborts before MiInputDispatcher has penetrated.
            if (sideFromStub && !sideCommitted && !sideShortcutActive &&
                event.actionMasked != MotionEvent.ACTION_CANCEL && event.pointerCount == 1
            ) {
                redirectSideDown()
            }
            resetSideEdge()
            return false
        }
        if (sideShortcutActive) {
            if (event.actionMasked == MotionEvent.ACTION_UP) resetSideEdge()
            return true
        }
        val dx = x - sideDownX
        val up = sideDownY - y
        val inward = if (sideEdge == SideEdge.RIGHT) -dx else dx

        if (gestureNavigation || sidebarEligible || sidebarSeparated) {
            val direction = if (fromRight) -1f else 1f
            for (i in 0 until event.historySize) {
                val rawX = event.getHistoricalX(i) + (x - event.x)
                backMotion.add(event.getHistoricalEventTime(i), (rawX - sideDownX) * direction,
                    event.getHistoricalY(i) + (y - event.y))
            }
            backMotion.add(event.eventTime, inward, y)
        }

        // Fallback InputMonitor path in three-button navigation: observe passively until hold fires.
        if (!gestureNavigation && !sideFromStub && !sideCommitted) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE && inward > abs(up)) {
                val dt = (event.eventTime - sideLastTime).coerceAtLeast(1L)
                val moveSpeed = abs(x - sideLastX) / dt
                sideLastX = x
                sideLastY = y
                sideLastTime = event.eventTime
                trackSideHold(x, y, inward, backPull(inward / density), moveSpeed, event.eventTime)
            } else {
                resetSideEdge()
            }
            return false
        }

        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            if (!sideCommitted) {
                if (abs(up) > 2 * slop && abs(up) > 2 * inward) {
                    redirectSideDown()
                    resetSideEdge()
                    return false
                }
                val enough = inward >= 8f * density && inward >= abs(up) / 2f
                if (!enough) {
                    sideLastX = x
                    sideLastY = y
                    sideLastTime = event.eventTime
                    return sideFromStub
                }
                if (!sideFromStub && !takePointers()) {
                    resetSideEdge()
                    return false
                }
                sideCommitted = true
                sideDownId = null
                val holdAction = shortcuts.options.value.selected(NavTrigger.EDGE_HOLD)
                sidebarChecked = true
                sidebarEligible = holdAction?.id == SidebarOverlay.ID &&
                    !keys.isKeyguardLocked && !shadeVisible && !accessibility.isTouchExplorationEnabled &&
                    sidebar.canShow()
                if (gestureNavigation || sidebarEligible) attachFeedback()
                if (gestureNavigation) {
                    backNavigation?.begin(sideDownX, sideDownY, sideEdge == SideEdge.RIGHT, displayWidth)
                }
            }
            val dt = (event.eventTime - sideLastTime).coerceAtLeast(1L)
            val moveSpeed = abs(x - sideLastX) / dt
            sideLastX = x
            sideLastY = y
            sideLastTime = event.eventTime
            if (intentBall.isReady) return true
            if (intentBall.hasSession) {
                val edgeX = if (sideEdge == SideEdge.RIGHT) displayWidth.toFloat() else 0f
                intentBall.update(edgeX, y, x, y)
            }
            val pull = backPull(inward / density)
            val ready = inward > 55f * density
            if (feedback.parent != null) feedback.show(inward, ready && gestureNavigation)
            if (gestureNavigation && !sidebarSplit && !intentBall.hasSession) backNavigation?.move(x, y, ready)
            trackSideHold(x, y, inward, pull, moveSpeed, event.eventTime)
            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (!sideCommitted) {
                // MiInputDispatcher auto-penetrates GESTURE_LEFT/RIGHT on UP before gesture trigger.
                resetSideEdge()
                return false
            }
            if (intentBall.hasSession) {
                val ballEvent = intentBall.end(isUp = true)
                val action = intentBallAction
                intentBallAction = null
                if (ballEvent != null) {
                    shortcuts.invokeIntentBall(action, ballEvent.first, ballEvent.second)
                }
                resetSideEdge()
                return true
            }
            val release = when {
                sidebarSeparated -> backMotion.sidebarRelease(inward, density, sidebarSplit)
                shouldCommitBack(inward, density, event.eventTime - event.downTime, backMotion.velocity()) -> BackRelease.BACK
                else -> BackRelease.CANCEL
            }
            if (release == BackRelease.SIDEBAR) {
                backNavigation?.finish(false)
                val (anchor, radius) = feedback.projectedSidebarBounds(displayWidth, displayHeight)
                val session = feedbackSession
                val shown = sidebar.show(
                    right = sideEdge == SideEdge.RIGHT,
                    centerY = sideLastY,
                    displayWidth = displayWidth,
                    displayHeight = displayHeight,
                    anchor = anchor,
                    radiusPx = radius,
                ) {
                    if (feedbackSession == session) removeFeedback()
                }
                if (shown) {
                    resetSideEdge(keepFeedback = true)
                    main.postDelayed(feedbackHandoffTimeout, SIDEBAR_HANDOFF_TIMEOUT_MS)
                } else {
                    resetSideEdge()
                }
                return true
            }
            if (gestureNavigation) {
                val invoke = release == BackRelease.BACK
                backNavigation?.move(x, y, invoke)
                if (invoke) back()
            }
            resetSideEdge()
            return true
        }
        return sideCommitted || sideFromStub
    }

    private fun trackSideHold(
        x: Float,
        y: Float,
        inward: Float,
        pull: Float,
        speedPxPerMs: Float,
        eventTime: Long,
    ) {
        val action = shortcuts.options.value.selected(NavTrigger.EDGE_HOLD) ?: return
        if (keys.isKeyguardLocked || shadeVisible || accessibility.isTouchExplorationEnabled) return

        val isSidebar = action.id == SidebarOverlay.ID
        val isIntentBall = action.id == NavigationActions.INTENT_BALL_ID
        if (isSidebar || isIntentBall) {
            if (isSidebar) {
                if (!sidebarChecked && !sideCommitted) {
                    sidebarChecked = true
                    sidebarEligible = sidebar.canShow()
                }
                if (!sidebarEligible) return
                if (sidebarSplit) {
                    if (pull < SIDEBAR_SPLIT_EXIT_PULL) {
                        sidebarSplit = false
                        holdZoneEnteredAt = 0L
                        stationarySince = 0L
                        main.removeCallbacks(sidePauseCheck)
                        main.removeCallbacks(sideFallbackTrigger)
                        feedback.setSidebarSplit(false)
                    } else {
                        feedback.updateSidebarFollow(x - splitAnchorX, y - splitAnchorY)
                    }
                    return
                }
            } else if (intentBall.hasSession) {
                return
            }
            if (pull < SIDEBAR_SPLIT_ENTER_PULL) {
                holdZoneEnteredAt = 0L
                stationarySince = 0L
                main.removeCallbacks(sidePauseCheck)
                main.removeCallbacks(sideFallbackTrigger)
                return
            }
            if (holdZoneEnteredAt == 0L) {
                holdZoneEnteredAt = eventTime
                val fallbackMs = if (isSidebar) SIDEBAR_HOLD_FALLBACK_MS else ACTION_HOLD_FALLBACK_MS
                main.postDelayed(sideFallbackTrigger, fallbackMs)
            }
            if (speedPxPerMs < SIDEBAR_PAUSE_SPEED_PX_MS) {
                if (stationarySince == 0L) stationarySince = eventTime
                val pausedFor = eventTime - stationarySince
                if (pausedFor >= SIDEBAR_PAUSE_DURATION_MS) {
                    triggerSideHold()
                    return
                }
                main.removeCallbacks(sidePauseCheck)
                main.postDelayed(sidePauseCheck, (SIDEBAR_PAUSE_DURATION_MS - pausedFor).coerceAtLeast(1L))
            } else {
                stationarySince = 0L
                main.removeCallbacks(sidePauseCheck)
                main.postDelayed(sidePauseCheck, SIDEBAR_PAUSE_DURATION_MS + 10L)
            }
            return
        }

        val active = inward > 78f * density
        if (!active || holdZoneEnteredAt == 0L || hypot(x - splitAnchorX, y - splitAnchorY) > slop) {
            main.removeCallbacks(sideFallbackTrigger)
            holdZoneEnteredAt = if (active) eventTime else 0L
            splitAnchorX = x
            splitAnchorY = y
            if (active) main.postDelayed(sideFallbackTrigger, ACTION_HOLD_FALLBACK_MS)
        }
    }

    private fun evaluateSideHoldPause(now: Long) {
        if (sideEdge == SideEdge.NONE || sidebarSplit || intentBall.hasSession || holdZoneEnteredAt == 0L) return
        val actionId = shortcuts.options.value.selected(NavTrigger.EDGE_HOLD)?.id ?: return
        if (actionId == SidebarOverlay.ID && !sidebarEligible) return
        if (actionId != SidebarOverlay.ID && actionId != NavigationActions.INTENT_BALL_ID) return
        val inward = if (sideEdge == SideEdge.RIGHT) sideDownX - sideLastX else sideLastX - sideDownX
        if (backPull(inward / density) < SIDEBAR_SPLIT_ENTER_PULL) return
        if (stationarySince > 0L && now - stationarySince >= SIDEBAR_PAUSE_DURATION_MS ||
            now - sideLastTime >= SIDEBAR_PAUSE_DURATION_MS
        ) {
            triggerSideHold()
        }
    }

    private fun triggerSideHold() {
        main.removeCallbacks(sidePauseCheck)
        main.removeCallbacks(sideFallbackTrigger)
        if (sideEdge == SideEdge.NONE || sidebarSplit || sideShortcutActive || intentBall.hasSession) return
        val action = shortcuts.options.value.selected(NavTrigger.EDGE_HOLD) ?: return
        if (keys.isKeyguardLocked || shadeVisible || accessibility.isTouchExplorationEnabled) return

        if (action.id == SidebarOverlay.ID) {
            if (!sidebarEligible) return
            if (!sideCommitted) {
                if (!sideFromStub && !takePointers()) return
                sideCommitted = true
            }
            sidebarSplit = true
            sidebarSeparated = true
            splitAnchorX = sideLastX
            splitAnchorY = sideLastY
            if (gestureNavigation) backNavigation?.move(sideDownX, sideDownY, false)
            if (feedback.parent == null) {
                attachFeedback()
                val inward = if (sideEdge == SideEdge.RIGHT) sideDownX - sideLastX else sideLastX - sideDownX
                if (feedback.parent != null) feedback.show(inward, false)
            }
            feedback.setSidebarSplit(true)
            return
        }

        if (action.id == NavigationActions.INTENT_BALL_ID) {
            if (!sideCommitted) {
                if (!sideFromStub && !takePointers()) return
                sideCommitted = true
            }
            if (gestureNavigation) backNavigation?.move(sideDownX, sideDownY, false)
            val edgeX = if (sideEdge == SideEdge.RIGHT) displayWidth.toFloat() else 0f
            val session = intentBall.begin(edgeX, sideLastY, sideLastX, sideLastY)
            intentBallAction = action
            if (!shortcuts.invokeIntentBall(action, NavigationActions.INTENT_BALL_START, session)) {
                intentBall.clear()
                intentBallAction = null
            }
            return
        }

        if (!shortcuts.invoke(action)) return
        service.home.haptics.play(HomeHaptics.Effect.HOLD)
        sideShortcutActive = true
        if (gestureNavigation) {
            backNavigation?.finish(false)
            if (feedback.parent != null) feedback.dismiss(::removeFeedback)
        } else if (!sideFromStub) {
            takePointers()
        }
    }

    private fun finishLineTap(time: Long): Boolean {
        main.removeCallbacks(triggerShortcut)
        val action = shortcuts.options.value.selected(NavTrigger.DOUBLE_TAP) ?: return false
        return if (time - previousTap in 1L..ViewConfiguration.getDoubleTapTimeout().toLong() &&
            abs(downX - previousX) < ViewConfiguration.get(service).scaledDoubleTapSlop
        ) {
            previousTap = 0L
            shortcuts.invoke(action)
        } else {
            previousTap = time
            previousX = downX
            false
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
                else if (inDelayRegion(event.rawY)) redirectEventId(GestureDelayRegion.eventId(event))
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
                if (!committed && shortcut == null) redirectPendingDown()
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
        if (!edgeStubsAttached) {
            if (sideEdge != SideEdge.NONE && !sideFromStub) {
                return sideEdgeMotion(event, sideEdge == SideEdge.RIGHT, fromStub = false)
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val fallbackSide = beginFallbackSide(x, y)
                if (fallbackSide != SideEdge.NONE) {
                    return sideEdgeMotion(event, fallbackSide == SideEdge.RIGHT, fromStub = false)
                }
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (switcher.tracking) switcher.cancel()
            reset()
            val downId = if (inDelayRegion(y)) GestureDelayRegion.eventId(event) else null
            if (downId != null && downId == redirectedDownId) return false
            val dock = service.home.appDock
            if (dock?.contains(x, y) == true) {
                redirectEventId(downId)
                return false
            }
            edge = beginBottom(x, y)
            if (edge != Edge.BOTTOM) dock?.hide()
            if (edge != Edge.BOTTOM) switcher.resetHistory()
            if (edge == Edge.ASSISTANT) assistantReset?.cancel()
            downX = x
            downY = y
            lastX = x
            lastY = y
            lastMotion = event.eventTime
            if (edge == Edge.NONE) {
                redirectEventId(downId)
                return false
            }
            delayDownId = downId
            if (edge == Edge.BOTTOM) {
                safeArea = when {
                    padSwipe != null -> 300f
                    displayWidth > displayHeight -> 125f
                    service.resources.configuration.smallestScreenWidthDp >= 600 -> 300f
                    else -> 250f
                }
                velocity = VelocityTracker.obtain().also { it.addMovement(event) }
                gestureOwner = bottomOwner()
                if (gestureOwner == null) startLinePress(event.eventTime)
            }
            val waitingPillHold = linePressed && shortcuts.options.value.selected(NavTrigger.LONG_PRESS) != null
            if (delayDownId != null && !waitingPillHold) {
                main.postDelayed(redirectTimeout, REDIRECT_TIMEOUT_MS)
            }
            return false
        }
        if (edge == Edge.NONE) return false
        // SystemUI can take ownership in the middle of a pull-down.
        if (shadeVisible) {
            if (!committed && shortcut == null) redirectPendingDown()
            if (switcher.tracking) switcher.cancel()
            reset()
            return false
        }
        velocity?.addMovement(event)
        val dx = x - downX
        val up = downY - y
        val corner = edge == Edge.ASSISTANT
        if (event.pointerCount != 1 || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (!committed && shortcut == null) redirectPendingDown()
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
                } else {
                    redirectPendingDown()
                }
                reset()
            }
            return false
        }
        if (shortcut != null) {
            updateShortcut(event)
            return true
        }
        if (pendingConfirmation) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                if (up > slop * 2 && up > abs(dx)) {
                    confirmationUntil = event.eventTime + 2000L
                    if (shortcuts.options.value.hidden) service.home.toast(R.string.nav_swipe_again)
                } else {
                    redirectPendingDown()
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
                if (!committed && delayDownId != null && !main.hasCallbacks(redirectTimeout)) {
                    main.postDelayed(redirectTimeout, REDIRECT_TIMEOUT_MS)
                }
            }
            if (!committed) {
                val enough = up > slop || abs(dx) > 2 * slop
                if (!enough) return false
                if (!takePointers()) {
                    reset()
                    return false
                }
                committed = true
            }
            if (corner) {
                if (assistantProgress < 1f) {
                    assistantProgress = (hypot(dx, up) / (55f * density)).coerceIn(0f, 1f)
                    if (assistantProgress == 1f) systemUi.launchAssistant(1, fromCorner = true)
                    else systemUi.assistantProgress(assistantProgress)
                }
                return true
            }
            systemUi.setGestureProgress(up / displayHeight)
            if (!trackingSwipe && !service.home.overview.value && flags and (4L or 128L) == 0L) {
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
            val host = service.home.overviewMotion
            val transitions = service.home.transitions
            var externalApp = false
            if (edge == Edge.BOTTOM && (vertical || dockGesture != null) && !trackingSwipe && deckSwipe == null &&
                flags and 4L == 0L && (host.inline || service.home.overview.value || service.home.desktopFocused) &&
                !service.home.overviewFocused && !swipe.active && !transitions.launching &&
                transitions.pendingLaunch == null
            ) {
                externalApp = isExternalAppForeground()
                if (externalApp && (host.inline || service.home.overview.value)) {
                    Log.w(TAG, "Recovering stale overview state while external app is foreground")
                    host.close(animateWallpaper = false)
                    service.home.overview.value = false
                }
            }
            if (edge == Edge.BOTTOM && vertical && !trackingSwipe && deckSwipe == null && flags and 4L == 0L) {
                // The deck remains composed behind an expanding task. Give the
                // live window the first chance to reverse its launch.
                if (host.inline && !externalApp && !transitions.launching && transitions.pendingLaunch == null) {
                    deckSwipe = host.beginDeckHome?.invoke(downX)
                }
            }
            deckSwipe?.let { gesture ->
                gesture.move(dx, up)
                lastMotion = event.eventTime
                return true
            }
            if (!trackingSwipe && (vertical || dockGesture != null) && flags and 4L == 0L) {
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
                val started = switcher.takeVertical(downX) || swipe.start(downX, forceFromApp = externalApp)
                draggingHome = !started && !externalApp && service.home.desktopFocused && !service.home.overview.value
            }
            if (edge == Edge.BOTTOM && trackingSwipe) {
                // During HomeHold only the timer advances the tail. Keep all
                // historical positions for the same velocity fit in either state.
                val follow = !(draggingHome && holding)
                for (i in 0 until event.historySize) {
                    tail.move(event.getHistoricalEventTime(i), event.getHistoricalX(i) - downX,
                        event.getHistoricalY(i), displayHeight, follow)
                }
                tail.move(event.eventTime, dx, y, displayHeight, follow)
                lastX = x
                lastY = y
                lastMotion = event.eventTime
                if (draggingHome) moveHome() else {
                    dockGesture?.move(up, event.eventTime)
                    swipe.move(dx, (up - taskStart).coerceAtLeast(0f), y)
                }
                if (!holding && up >= safeArea && !main.hasCallbacks(hold)) main.postAtTime(hold, tail.nextSample)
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
            val doubleTapped = linePressed && !committed && finishLineTap(event.eventTime)
            if (!committed && !doubleTapped && shortcut == null) redirectPendingDown()
            if (switcher.tracking) {
                velocity?.computeCurrentVelocity(1000)
                switcher.release(abs(dx) > 65 * density && abs(dx) > up * 1.2f, velocity?.xVelocity ?: 0f)
            } else if (committed && !corner) {
                val elapsed = event.eventTime - event.downTime
                val idle = event.eventTime - lastMotion
                if (trackingSwipe && !(draggingHome && holding)) tail.advance(event.eventTime)
                // A fling may end without another MOVE. Use its last estimate until
                // the follower catches up, then release a stationary hold at rest.
                val stationary = idle >= 40L && (holding || tail.settled())
                val movement = if (trackingSwipe && !stationary) tail.velocity() else null
                val speed = -(movement?.y ?: 0f) / density
                val sideSpeed = (movement?.x ?: 0f) / density
                // _actionUpHomeDrag returns Home. AppDrag can enter overview
                // directly on a normal release without waiting for the hold callback.
                val overview = flags and 128L == 0L && trackingSwipe && (!draggingHome || holding) &&
                    tail.releaseToOverview(up, safeArea, speed, sideSpeed,
                        service.resources.configuration.smallestScreenWidthDp >= 600)
                if (overview) signalOverview()
                if (BuildConfig.DEBUG) Log.d(TAG, "End swipe: elapsed=$elapsed idle=$idle up=${up.toInt()} " +
                    "speed=${speed.toInt()} overview=$overview fromHome=$draggingHome " +
                    "hold=$holding releaseGap=${tail.verticalGap}")
                val goal = when {
                    overview -> SwipeUpTransition.Destination.OVERVIEW
                    trackingSwipe && tail.pullingDown -> SwipeUpTransition.Destination.APP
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
        main.removeCallbacks(feedbackHandoffTimeout)
        feedbackSession++
        val right = sideEdge == SideEdge.RIGHT
        val gravity = Gravity.TOP or if (right) Gravity.RIGHT else Gravity.LEFT
        val attributes = params(
            feedback.panelWidth,
            feedback.panelHeight,
            EDGE_PANEL,
            gravity,
            "HomeBackPreview",
            disableRotationFade = true,
        )
        attributes.flags = attributes.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        attributes.y = feedback.prepare(right, sideDownY, displayWidth, displayHeight)
        runCatching {
            if (feedback.parent != null) window.updateViewLayout(feedback, attributes)
            else window.addView(feedback, attributes)
        }.onFailure { Log.d(TAG, "Edge preview unavailable", it) }
    }

    private fun removeFeedback() {
        main.removeCallbacks(feedbackHandoffTimeout)
        feedback.stop()
        if (feedback.parent != null) window.removeViewImmediate(feedback)
    }

    private fun resetSideEdge(keepFeedback: Boolean = false, immediateFeedback: Boolean = false) {
        main.removeCallbacks(sidePauseCheck)
        main.removeCallbacks(sideFallbackTrigger)
        clearStubSlippery()
        val cancelBall = intentBall.end(isUp = false)
        val pendingBallAction = intentBallAction
        intentBallAction = null
        if (cancelBall != null) {
            shortcuts.invokeIntentBall(pendingBallAction, cancelBall.first, cancelBall.second)
        }
        sideDownId = null
        holdZoneEnteredAt = 0L
        stationarySince = 0L
        val wasActive = sideEdge != SideEdge.NONE
        val wasCommitted = sideCommitted
        sidebarChecked = false
        sidebarEligible = false
        sidebarSplit = false
        sidebarSeparated = false
        sideShortcutActive = false
        sideCommitted = false
        sideEdge = SideEdge.NONE
        sideFromStub = false
        sideFromShade = false
        if (wasActive) {
            backNavigation?.finish(false)
            if (!keepFeedback && feedback.parent != null) {
                if (immediateFeedback) removeFeedback()
                else if (wasCommitted) feedback.dismiss(::removeFeedback)
                else removeFeedback()
            }
        }
        applyPendingDisplayUpdate()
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
        main.removeCallbacks(hold)
        main.removeCallbacks(triggerShortcut)
        clearDelayRedirect()
        if (shortcut?.id == "VoiceAssistantVoiceInput") shortcuts.sendRegion("cancel", false)
        shortcut = null
        pendingConfirmation = false
        linePressed = false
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
        holding = false
        committed = false
        edge = Edge.NONE
        applyPendingDisplayUpdate()
    }

    private fun applyPendingDisplayUpdate() {
        if (!pendingDisplayUpdate || edge != Edge.NONE || sideEdge != SideEdge.NONE || padSwipe?.active == true) return
        if (monitor != null || edgeStubsAttached) {
            updateDisplay()
        } else {
            pendingDisplayUpdate = false
            main.post { refresh() }
        }
    }

    private fun home() {
        switcher.resetHistory()
        service.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            .setClass(service, Launcher::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    private fun back() {
        if (!sideFromShade && sidebar.hide(back = true)) {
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
        private const val WINDOW_EXTRA_FLAG_DISABLE_FADE_ROTATION_ANIMATION = 0x10000000
        private const val FLAG_SLIPPERY = 0x20000000
        private const val INTENT_BALL_READY_WAIT_MS = 150L
        // Matches stock RedirectTimeoutHandler (150 ms) in 8.01.03.1675.
        private const val REDIRECT_TIMEOUT_MS = 150L
        // Matches stock HyperOS 4 (8.01.03.1675) back-gesture sidebar hold thresholds.
        private const val SIDEBAR_SPLIT_ENTER_PULL = 0.8f
        private const val SIDEBAR_SPLIT_EXIT_PULL = 0.72f
        private const val SIDEBAR_PAUSE_SPEED_PX_MS = 0.1f
        private const val SIDEBAR_PAUSE_DURATION_MS = 50L
        private const val SIDEBAR_HOLD_FALLBACK_MS = 600L
        private const val ACTION_HOLD_FALLBACK_MS = 450L
        private const val SIDEBAR_HANDOFF_TIMEOUT_MS = 200L
    }
}
