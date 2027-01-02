package com.miui.home.recents

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.graphics.Rect
import android.graphics.RectF
import android.view.SurfaceControl
import com.miui.home.model.AppEntry
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import com.miui.home.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** HyperOS publishes the SoSc controller through the Quickstep initialization bundle. */
class SplitScreen {
    @Volatile private var controller: IBinder? = null
    private var multitasking: IBinder? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var listener: SplitStages? = null
    private var multiListener: SplitStages? = null
    private val stage = MutableStateFlow<SplitStage?>(null)
    internal val homeStage = stage.asStateFlow()
    private val committedState = MutableStateFlow(-1)
    internal val splitState = committedState.asStateFlow()
    private var pair: SplitPair? = null
    internal var swipe: SplitSwipe? = null
        private set
    internal val supportsDock get() = multitasking?.isBinderAlive == true
    val available get() = controller?.isBinderAlive == true

    fun connect(parameters: Bundle?, observeStages: Boolean = false) {
        val remote = parameters?.getBinder("extra_shell_sosc_split_screen") ?: parameters?.getBinder(DESCRIPTOR)
        val multi = parameters?.getBinder("extra_shell_miui_multitasking_state")
            ?: parameters?.getBinder(MULTITASKING)
        if (remote === controller && multi === multitasking && (listener != null || multiListener != null) == observeStages) return
        listener?.let { old -> send(UNREGISTER_STAGES) { writeStrongBinder(old) } }
        multiListener?.let { old -> send(UNREGISTER_MULTI, multitasking, MULTITASKING) { writeStrongBinder(old) } }
        listener = null
        multiListener = null
        stage.value = null
        committedState.value = -1
        pair = null
        swipe = null
        controller = remote
        multitasking = multi
        if (!observeStages) return
        val stages = SplitStages(false, ::updateStage)
        if (send(REGISTER_STAGES) { writeStrongBinder(stages) }) listener = stages
        val changes = SplitStages(true, ::updateStage)
        if (send(REGISTER_MULTI, multi, MULTITASKING) { writeStrongBinder(changes) }) multiListener = changes
        if (BuildConfig.DEBUG) Log.d("HomeSplit", "Observers split=${listener != null} multi=${multiListener != null}")
    }

    private fun updateStage(
        source: SplitStages, layout: SplitStage?, both: SplitPair?, state: Int, prediction: Boolean,
    ) {
        main.post {
            if (listener !== source && multiListener !== source) return@post
            stage.value = layout
            if (!prediction) {
                committedState.value = state
                pair = both
            }
            if (BuildConfig.DEBUG) Log.d("HomeSplit", "state=$state pre=$prediction " +
                "bounds=${layout?.bounds?.toShortString()} minimized=${layout?.minimized}")
        }
    }

    internal fun beginSwipe(x: Float, width: Int, multiFinger: Boolean): SplitSwipe? {
        val panes = pair?.takeIf { it.root.width() == width } ?: return null
        val region = if (multiFinger) 2 else panes.touchRegion(x)
        if (!send(GESTURE_START) { writeInt(region) }) return null
        return SplitSwipe(panes, region).also {
            swipe = it
            if (BuildConfig.DEBUG) Log.d("HomeSplit", "Gesture started in region $region")
        }
    }

    internal fun endSwipe(goal: SwipeUpTransition.Destination) {
        val current = swipe ?: return
        swipe = null
        val prediction = current.prediction(goal)
        send(GESTURE_END) { writeInt(prediction) }
        send(RECENTS_GESTURE_END) {
            writeInt(prediction)
            writeBoolean(goal == SwipeUpTransition.Destination.OVERVIEW)
        }
        if (BuildConfig.DEBUG) Log.d("HomeSplit", "Gesture end $goal prediction=$prediction")
    }

    internal suspend fun supports(entry: AppEntry): Boolean? = withContext(Dispatchers.IO) {
        runCatching {
            val manager = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
            manager.javaClass.getMethod("supportsSplitScreen", android.content.ComponentName::class.java)
                .invoke(manager, entry.key.component) as Boolean
        }.getOrNull()
    }

    // Do not launch into the outgoing stage. The pre-state callback only describes the prediction.
    internal suspend fun exitBeforeLaunch() {
        if (send(EXIT_SPLIT) { writeInt(-1) }) {
            withTimeoutOrNull(1000L) { committedState.first { it == -1 || it == -3 } }
        }
    }

    /** Shell starts the transition and returns the exact rectangle to animate into. */
    internal fun dock(task: ActivityManager.RunningTaskInfo, side: DockSide): DockDestination? {
        val manager = multitasking ?: return null
        if (task.taskId < 0 || !manager.isBinderAlive) return null
        val request = Parcel.obtain(manager)
        val reply = Parcel.obtain()
        return try {
            if (manager.interfaceDescriptor != MULTITASKING) return null
            request.writeInterfaceToken(MULTITASKING)
            val code = when (side) {
                DockSide.SPLIT -> {
                    val options = Bundle().apply { putParcelable("multiple_split_dock_task", task) }
                    request.writeTypedObject(options, 0)
                    DOCK_SPLIT
                }
                DockSide.MINI -> {
                    request.writeTypedObject(task, 0)
                    request.writeInt(2) // Top right
                    MINI_FROM_RECENTS
                }
            }
            if (!manager.transact(code, request, reply, 0)) return null
            reply.readException()
            val result = reply.readTypedObject(Bundle.CREATOR) ?: return null
            if (side == DockSide.SPLIT) splitDestination(result) else miniDestination(result)
        } catch (error: Exception) {
            Log.w("HomeOverview", "Cannot dock task ${task.taskId}", error)
            null
        } finally {
            reply.recycle()
            request.recycle()
        }
    }

    private fun splitDestination(result: Bundle): DockDestination? {
        val bounds = result.getParcelable("multiple_split_dock_bounds", Rect::class.java) ?: return null
        if (bounds.isEmpty) return null
        val position = RectF(bounds)
        val offset = result.getFloat("multiple_split_dock_offset")
        if (result.getInt("multiple_split_dock_orientation") == 2) position.offset(offset, 0f)
        else position.offset(0f, offset)
        return DockDestination(DockSide.SPLIT, position, result.getFloat("multiple_split_dock_corner_radius"))
    }

    private fun miniDestination(result: Bundle): DockDestination? {
        val leash = result.getParcelable("leash", SurfaceControl::class.java)
        try {
            val bounds = result.getIntArray("bounds")?.takeIf { it.size == 4 } ?: return null
            val scale = result.getFloat("miniScale", .25f)
            val position = RectF(bounds[0].toFloat(), bounds[1].toFloat(), bounds[2].toFloat(), bounds[3].toFloat())
            if (position.isEmpty || !scale.isFinite() || scale <= 0f) return null
            position.right = position.left + position.width() * scale
            position.bottom = position.top + position.height() * scale
            return DockDestination(DockSide.MINI, position, result.getFloat("cornerRadius", 32f),
                result.getFloat("strokeThickness", 0f))
        } finally {
            leash?.release()
        }
    }

    fun start(taskId: Int, first: Boolean = true): Boolean {
        if (taskId < 0) return false
        return send(START_TASK) {
            writeInt(taskId)
            writeInt(if (first) 0 else 1)
            writeTypedObject(Bundle.EMPTY, 0)
        }
    }

    fun shortcut(first: AppEntry, second: AppEntry, horizontal: Boolean): Item {
        val intent = Intent.makeMainActivity(first.key.component)
            .putExtra("app_pair_primary_package_name", first.packageName)
            .putExtra("app_pair_primary_class_name", first.key.component.className)
            .putExtra("app_pair_primary_user_id", first.userId)
            .putExtra("app_pair_package_name", second.packageName)
            .putExtra("app_pair_user_id", second.userId)
            .putExtra("app_pair_horizontal_split", horizontal.toString())
        return Item(0, "${first.title}|${second.title}", intent.toUri(0), ItemType.SHORTCUT,
            profile = first.key.profile, attributes = mapOf("iconType" to "7"))
    }

    fun launch(context: Context, first: AppEntry, second: AppEntry, horizontal: Boolean?): Boolean {
        if (!available || Build.VERSION.SDK_INT < 37 || first.key == second.key) return false
        val options = ActivityOptions.makeBasic().toBundle()
        if (horizontal != null) options.putInt("splitscreen_direction", if (horizontal) 0 else 1)
        options.putInt("splitscreen_snapPosition", 1)
        val left = pending(context, first) ?: return false
        val right = pending(context, second) ?: return false
        return send(START_INTENTS) {
            writeTypedObject(left, 0)
            writeTypedObject(right, 0)
            writeTypedObject(options, 0)
            writeInt(0)
        }
    }

    internal fun pending(
        context: Context,
        app: AppEntry,
        request: Intent = Intent.makeMainActivity(app.key.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        flags: Int = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    ): PendingIntent? {
        if (app.user == Process.myUserHandle()) return PendingIntent.getActivity(context, 0, request, flags)
        return runCatching {
            PendingIntent::class.java.getMethod("getActivityAsUser", Context::class.java, Integer.TYPE,
                Intent::class.java, Integer.TYPE, Bundle::class.java, UserHandle::class.java)
                .invoke(null, context, 0, request, flags, null, app.user) as PendingIntent
        }.getOrNull()
    }

    fun pair(primary: Int, secondary: Int): Boolean {
        if (primary < 0 || secondary < 0 || primary == secondary || android.os.Build.VERSION.SDK_INT < 37) return false
        return send(START_TASKS) {
            writeInt(primary)
            writeTypedObject(Bundle.EMPTY, 0)
            writeInt(secondary)
            writeTypedObject(Bundle.EMPTY, 0)
            writeInt(0) // Top or left.
            writeInt(1) // Equal halves.
            writeInt(0) // Use the system split transition.
        }
    }

    private inline fun send(
        code: Int, service: IBinder? = controller, descriptor: String = DESCRIPTOR, args: Parcel.() -> Unit,
    ): Boolean {
        if (service == null || !service.isBinderAlive) return false
        val request = Parcel.obtain(service)
        return try {
            if (service.interfaceDescriptor != descriptor) return false
            request.writeInterfaceToken(descriptor)
            request.args()
            service.transact(code, request, null, IBinder.FLAG_ONEWAY)
        } catch (error: android.os.RemoteException) {
            Log.w("HomeOverview", "Split screen controller disconnected", error)
            false
        } finally {
            request.recycle()
        }
    }

    private companion object {
        const val DESCRIPTOR = "com.android.wm.shell.sosc.ISoScSplitScreen"
        const val MULTITASKING = "com.android.wm.shell.multitasking.common.IMultiTaskingStateManager"
        const val REGISTER_STAGES = 2
        const val UNREGISTER_STAGES = 3
        const val REGISTER_MULTI = 1
        const val UNREGISTER_MULTI = 2
        const val EXIT_SPLIT = 6
        const val GESTURE_START = 25
        const val GESTURE_END = 26
        const val RECENTS_GESTURE_END = 29
        const val DOCK_SPLIT = 15
        const val MINI_FROM_RECENTS = 8
        const val START_TASK = 8
        const val START_TASKS = 11
        const val START_INTENTS = 28
    }
}
