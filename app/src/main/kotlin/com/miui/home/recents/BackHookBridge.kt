package com.miui.home.recents

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Snapshot of launcher sub-surfaces reported to MiuiBackGestureHook. */
internal data class LauncherSurfaceState(
    val drawer: Boolean = false,
    val folder: Boolean = false,
    val editing: Boolean = false,
    val homeSurface: Boolean = false,
)

/** Parsed geometry from a MiuiBackGestureHook committed return-to-Home handoff. */
internal data class ReturnHomeHandoffPose(
    val taskId: Int,
    val sequence: Long,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val startWidth: Int,
    val startHeight: Int,
) {
    val scale: Float get() = ((right - left) / startWidth.coerceAtLeast(1)).coerceIn(0.1f, 1f)
}

internal fun parseReturnHomeHandoff(
    enabled: Boolean,
    taskId: Int,
    sequence: Long,
    lastSequence: Long,
    leftX100: Int,
    topX100: Int,
    rightX100: Int,
    bottomX100: Int,
    startWidth: Int,
    startHeight: Int,
): ReturnHomeHandoffPose? {
    if (!enabled || taskId < 0 || sequence <= lastSequence) return null
    if (startWidth <= 0 || startHeight <= 0) return null
    val left = leftX100 / 100f
    val top = topX100 / 100f
    val right = rightX100 / 100f
    val bottom = bottomX100 / 100f
    if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return null
    if (right <= left || bottom <= top) return null
    return ReturnHomeHandoffPose(taskId, sequence, left, top, right, bottom, startWidth, startHeight)
}

/**
 * Optional bridge for cooperating with MiuiBackGestureHook inside SystemUI.
 * When the hook's input arbiter reports ready, side-back DOWN events are handed off
 * via the accepted-token broadcast instead of being pilfered by OpenMiuiHome.
 */
internal class BackHookBridge(private val app: HomeApplication) {
    @Volatile private var arbiterReady = false
    @Volatile private var arbiterGeneration = 0L
    @Volatile private var surfaceState = LauncherSurfaceState()
    @Volatile private var lastHandoffSequence = 0L
    @Volatile private var lastHandoffTaskId = -1
    @Volatile private var lastPlacedSequence = 0L
    private val ownerEpoch = SystemClock.elapsedRealtimeNanos().coerceAtLeast(1L)
    private var started = false
    private var observerJob: Job? = null

    private val eventIdMethod by lazy {
        runCatching { MotionEvent::class.java.getMethod("getId") }.getOrNull()
    }
    private val displayIdMethod by lazy {
        runCatching { MotionEvent::class.java.getMethod("getDisplayId") }.getOrNull()
    }
    private val systemUiUid: Int by lazy {
        runCatching { app.packageManager.getPackageUid(SYSTEM_UI_PACKAGE, 0) }.getOrDefault(Process.INVALID_UID)
    }
    private val shareIdentityOptions: Bundle by lazy {
        BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
    }

    val active get() = BuildConfig.FLAVOR == "system" && arbiterReady && arbiterGeneration > 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_SYSTEMUI_STATE && intent.action != ACTION_SYSTEMUI_FSGESTURE) return
            if (!intent.hasExtra(EXTRA_INPUT_ARBITER_READY) || !intent.hasExtra(EXTRA_INPUT_ARBITER_GENERATION)) return
            val senderUid = sentFromUid
            val senderPackage = sentFromPackage
            val trustedUid = systemUiUid != Process.INVALID_UID && (
                senderUid == systemUiUid ||
                    (senderUid / 100_000 == 0 && senderUid % 100_000 == systemUiUid % 100_000)
                )
            if (senderPackage != SYSTEM_UI_PACKAGE || !trustedUid) {
                Log.w(TAG, "Ignored untrusted arbiter state: uid=$senderUid pkg=$senderPackage")
                return
            }
            val ready = intent.getBooleanExtra(EXTRA_INPUT_ARBITER_READY, false)
            val generation = intent.getLongExtra(EXTRA_INPUT_ARBITER_GENERATION, 0L)
            if (generation < 0L) return
            val generationChanged = generation != arbiterGeneration
            val changed = ready != arbiterReady || generationChanged
            arbiterReady = ready
            arbiterGeneration = generation
            if (generationChanged) {
                lastHandoffSequence = 0L
                lastHandoffTaskId = -1
                lastPlacedSequence = 0L
            }
            if (changed || intent.getBooleanExtra(EXTRA_STATUS_QUERY, false)) {
                Log.i(TAG, "Arbiter state: ready=$ready generation=$generation ownerEpoch=$ownerEpoch")
                if (ready && generation > 0L) publishLauncherState()
            }
            handleReturnHomeHandoff(intent)
        }
    }

    fun start() {
        if (BuildConfig.FLAVOR != "system" || started) return
        started = true
        val filter = IntentFilter().apply {
            addAction(ACTION_SYSTEMUI_STATE)
            addAction(ACTION_SYSTEMUI_FSGESTURE)
        }
        runCatching {
            app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        }.onFailure {
            started = false
            Log.w(TAG, "Unable to register BackHookBridge receiver", it)
            return
        }
        observerJob = app.scope.launch {
            app.overview.collect {
                if (active) publishLauncherState()
            }
        }
        queryArbiterState()
    }

    fun stop() {
        if (!started) return
        started = false
        arbiterReady = false
        arbiterGeneration = 0L
        lastHandoffSequence = 0L
        lastHandoffTaskId = -1
        lastPlacedSequence = 0L
        observerJob?.cancel()
        observerJob = null
        runCatching { app.unregisterReceiver(receiver) }
            .onFailure { Log.d(TAG, "BackHookBridge receiver already unregistered") }
    }

    fun updateSurfaceState(next: LauncherSurfaceState) {
        if (next == surfaceState) return
        surfaceState = next
        if (active) publishLauncherState()
    }

    fun queryArbiterState() {
        if (BuildConfig.FLAVOR != "system") return
        val intent = Intent(ACTION_MIUI_HOME_INPUT_ARBITER_QUERY)
            .setPackage(SYSTEM_UI_PACKAGE)
        sendToSystemUi(intent)
    }

    fun publishLauncherState() {
        val generation = arbiterGeneration
        if (!active || generation <= 0L) return
        val surface = surfaceState
        val intent = Intent(ACTION_OVERVIEW_STATE_CHANGE)
            .setPackage(SYSTEM_UI_PACKAGE)
            .putExtra(EXTRA_INPUT_ARBITER_GENERATION, generation)
            .putExtra(EXTRA_LAUNCHER_STATE_OWNER_EPOCH, ownerEpoch)
            .putExtra(EXTRA_OVERVIEW_VISIBLE, app.overview.value)
            .putExtra(EXTRA_DRAWER_VISIBLE, surface.drawer)
            .putExtra(EXTRA_LAUNCHER_FOLDER_VISIBLE, surface.folder)
            .putExtra(EXTRA_LAUNCHER_EDITING, surface.editing)
            .putExtra(EXTRA_LAUNCHER_HOME_SURFACE_VISIBLE, surface.homeSurface)
            .putExtra(EXTRA_RETURN_HOME_LAUNCHER_OWNED_SCRIM, true)
        sendToSystemUi(intent)
    }

    fun acceptEdgeDown(event: MotionEvent, fromRight: Boolean): Boolean {
        val generation = arbiterGeneration
        if (!active || generation <= 0L) return false
        val eventId = runCatching { eventIdMethod?.invoke(event) as? Int }.getOrNull() ?: return false
        val displayId = runCatching { displayIdMethod?.invoke(event) as? Int }.getOrNull()
            ?: Display.DEFAULT_DISPLAY
        val edge = if (fromRight) EDGE_RIGHT else EDGE_LEFT
        val intent = Intent(ACTION_OVERVIEW_STATE_CHANGE)
            .setPackage(SYSTEM_UI_PACKAGE)
            .putExtra(EXTRA_INPUT_ARBITER_GENERATION, generation)
            .putExtra(EXTRA_LAUNCHER_STATE_OWNER_EPOCH, ownerEpoch)
            .putExtra(EXTRA_INPUT_ACCEPTED, true)
            .putExtra(EXTRA_INPUT_EVENT_ID, eventId)
            .putExtra(EXTRA_INPUT_DOWN_TIME, event.downTime)
            .putExtra(EXTRA_INPUT_DEVICE_ID, event.deviceId)
            .putExtra(EXTRA_INPUT_SOURCE, event.source)
            .putExtra(EXTRA_INPUT_DISPLAY_ID, displayId)
            .putExtra(EXTRA_INPUT_EDGE, edge)
        val sent = sendToSystemUi(intent)
        if (Build.VERSION.SDK_INT >= 35 && sent) {
            Log.i(TAG, "Accepted edge DOWN for hook: eventId=$eventId edge=$edge gen=$generation")
        }
        return sent
    }

    private fun handleReturnHomeHandoff(intent: Intent) {
        val layerId = intent.getIntExtra(EXTRA_RETURN_HOME_LAYER_ID, 0)
        if (!intent.getBooleanExtra(EXTRA_RETURN_HOME_HANDOFF, false)) {
            if (intent.getBooleanExtra(EXTRA_RETURN_HOME_PREVIEW, false)) {
                val active = intent.getBooleanExtra(EXTRA_RETURN_HOME_PREVIEW_ACTIVE, false)
                val amount = intent.getFloatExtra(EXTRA_RETURN_HOME_PREVIEW_AMOUNT, 0f)
                app.transitions.motion.updateBackHookPreview(active, amount)
                return
            }
            val sequence = intent.getLongExtra(EXTRA_RETURN_HOME_SEQUENCE, 0L)
            val taskId = intent.getIntExtra(EXTRA_RETURN_HOME_TASK_ID, -1)
            if (intent.getBooleanExtra(EXTRA_RETURN_HOME_DIM_RELEASE, false)
                && sequence == lastHandoffSequence && taskId == lastHandoffTaskId) {
                val startNanos = intent.getLongExtra(EXTRA_RETURN_HOME_DIM_START_NS, 0L)
                val durationMs = intent.getLongExtra(EXTRA_RETURN_HOME_DIM_RELEASE_MS, 24L)
                if (startNanos > 0L && durationMs > 0L) {
                    app.transitions.motion.syncBackHookDimRelease(startNanos, durationMs.toFloat())
                }
                return
            }
            if (layerId > 0 && sequence > lastPlacedSequence && sequence == lastHandoffSequence && taskId == lastHandoffTaskId) {
                lastPlacedSequence = sequence
                val launcherOwned = intent.getBooleanExtra(EXTRA_RETURN_HOME_LAUNCHER_OWNED_SCRIM, false)
                if (!launcherOwned && !app.transitions.motion.hasBackHookPreview) {
                    app.transitions.motion.beginBackHookHandoff(attached = false)
                }
                if (BuildConfig.DEBUG) {
                    Log.d(TAG, "Return-home CLOSE leash placed: task=$taskId seq=$sequence layerId=$layerId launcherOwned=$launcherOwned")
                }
            }
            return
        }
        val handoff = parseReturnHomeHandoff(
            enabled = true,
            taskId = intent.getIntExtra(EXTRA_RETURN_HOME_TASK_ID, -1),
            sequence = intent.getLongExtra(EXTRA_RETURN_HOME_SEQUENCE, 0L),
            lastSequence = lastHandoffSequence,
            leftX100 = intent.getIntExtra(EXTRA_RETURN_HOME_LEFT_X100, 0),
            topX100 = intent.getIntExtra(EXTRA_RETURN_HOME_TOP_X100, 0),
            rightX100 = intent.getIntExtra(EXTRA_RETURN_HOME_RIGHT_X100, 0),
            bottomX100 = intent.getIntExtra(EXTRA_RETURN_HOME_BOTTOM_X100, 0),
            startWidth = intent.getIntExtra(EXTRA_RETURN_HOME_WIDTH, 0),
            startHeight = intent.getIntExtra(EXTRA_RETURN_HOME_HEIGHT, 0),
        ) ?: return
        lastHandoffSequence = handoff.sequence
        lastHandoffTaskId = handoff.taskId
        val corners = app.screenCorners()
        val radius = app.cardRadius(corners.taskRadius(app.resources.displayMetrics.density), handoff.scale)
        val pose = WindowPose.frame(
            RectF(handoff.left, handoff.top, handoff.right, handoff.bottom),
            WindowCorners(radius),
            1f,
        )
        app.transitions.preserve(handoff.taskId, WindowSample(pose, 1f), HANDOFF_TTL_MS, fromBackHook = true)
        Log.i(
            TAG,
            "Preserved return-home handoff: task=${handoff.taskId} seq=${handoff.sequence} " +
                "rect=[${handoff.left},${handoff.top},${handoff.right},${handoff.bottom}] scale=${handoff.scale}",
        )
    }

    private fun sendToSystemUi(intent: Intent): Boolean = runCatching {
        app.sendBroadcast(intent, null, shareIdentityOptions)
        true
    }.onFailure {
        Log.w(TAG, "Failed to send ${intent.action} to SystemUI", it)
    }.getOrDefault(false)

    private companion object {
        const val TAG = "BackHookBridge"
        const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        const val ACTION_SYSTEMUI_STATE =
            "dev.codex.miuibackgesturehook.action.SYSTEMUI_INPUT_ARBITER_STATE"
        const val ACTION_SYSTEMUI_FSGESTURE = "com.android.systemui.fsgesture"
        const val ACTION_MIUI_HOME_INPUT_ARBITER_QUERY =
            "dev.codex.miuibackgesturehook.action.MIUI_HOME_INPUT_ARBITER_QUERY"
        const val ACTION_OVERVIEW_STATE_CHANGE =
            "dev.codex.miuibackgesturehook.action.MIUI_OVERVIEW_STATE_CHANGE"
        const val EXTRA_STATUS_QUERY = "status_query"
        const val EXTRA_INPUT_ARBITER_READY = "input_arbiter_ready"
        const val EXTRA_INPUT_ARBITER_GENERATION = "input_arbiter_generation"
        const val EXTRA_LAUNCHER_STATE_OWNER_EPOCH = "launcher_state_owner_epoch"
        const val EXTRA_OVERVIEW_VISIBLE = "overview_visible"
        const val EXTRA_DRAWER_VISIBLE = "drawer_visible"
        const val EXTRA_LAUNCHER_FOLDER_VISIBLE = "launcher_folder_visible"
        const val EXTRA_LAUNCHER_EDITING = "launcher_editing"
        const val EXTRA_LAUNCHER_HOME_SURFACE_VISIBLE = "launcher_home_surface_visible"
        const val EXTRA_INPUT_ACCEPTED = "input_accepted"
        const val EXTRA_INPUT_EVENT_ID = "input_event_id"
        const val EXTRA_INPUT_DOWN_TIME = "input_down_time"
        const val EXTRA_INPUT_DEVICE_ID = "input_device_id"
        const val EXTRA_INPUT_SOURCE = "input_source"
        const val EXTRA_INPUT_DISPLAY_ID = "input_display_id"
        const val EXTRA_INPUT_EDGE = "input_edge"
        const val EXTRA_RETURN_HOME_HANDOFF = "return_home_handoff"
        const val EXTRA_RETURN_HOME_LAUNCHER_OWNED_SCRIM = "return_home_launcher_owned_scrim"
        const val EXTRA_RETURN_HOME_PREVIEW = "return_home_preview"
        const val EXTRA_RETURN_HOME_PREVIEW_ACTIVE = "return_home_preview_active"
        const val EXTRA_RETURN_HOME_PREVIEW_AMOUNT = "return_home_preview_amount"
        const val EXTRA_RETURN_HOME_LAYER_ID = "return_home_layer_id"
        const val EXTRA_RETURN_HOME_DIM_RELEASE = "return_home_dim_release"
        const val EXTRA_RETURN_HOME_DIM_START_NS = "return_home_dim_start_ns"
        const val EXTRA_RETURN_HOME_DIM_RELEASE_MS = "return_home_dim_release_ms"
        const val EXTRA_RETURN_HOME_TASK_ID = "return_home_task_id"
        const val EXTRA_RETURN_HOME_SEQUENCE = "return_home_sequence"
        const val EXTRA_RETURN_HOME_LEFT_X100 = "return_home_left_x100"
        const val EXTRA_RETURN_HOME_TOP_X100 = "return_home_top_x100"
        const val EXTRA_RETURN_HOME_RIGHT_X100 = "return_home_right_x100"
        const val EXTRA_RETURN_HOME_BOTTOM_X100 = "return_home_bottom_x100"
        const val EXTRA_RETURN_HOME_WIDTH = "return_home_width"
        const val EXTRA_RETURN_HOME_HEIGHT = "return_home_height"
        const val HANDOFF_TTL_MS = 800L
        const val EDGE_LEFT = 0
        const val EDGE_RIGHT = 1
    }
}
