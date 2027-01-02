package com.miui.home.recents

import com.miui.home.MotionScene

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.PointF
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.os.Parcelable
import android.util.Log
import android.view.SurfaceControl
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import androidx.compose.ui.geometry.Offset
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.launcher.Launcher
import com.miui.home.launcher.WidgetSnapshot
import com.miui.home.model.AppEntry
import com.miui.home.model.isLauncherTablet
import kotlin.math.roundToInt

class HomeTransitions(private val app: HomeApplication) {
    val motion = HomeMotion(app)
    private val handler = Handler(Looper.getMainLooper())
    internal class IconTarget(
        val bounds: Rect,
        val itemId: Long,
        val aboveDock: Boolean,
        val widget: WidgetSnapshot? = null,
        val entry: AppEntry? = null,
        val movement: () -> Offset,
    ) {
        fun translated(pose: WindowPose, inverse: Boolean = false, rotation: WindowRotation? = null): WindowPose {
            val delta = movement()
            val offset = rotation?.offset(delta) ?: delta
            if (offset == Offset.Zero) return pose
            val shift = if (inverse) -offset else offset
            return pose.copy(x = pose.x + shift.x, y = pose.y + shift.y)
        }
    }
    internal var locateIcon: ((String, Int, ComponentName?) -> IconTarget?)? = null
    internal var locateWidget: ((WidgetSnapshot) -> IconTarget?)? = null
    internal var locatePair: ((List<Pair<String, Int>>) -> IconTarget?)? = null
    private class WidgetTask(val pkg: String, val user: Int, val source: WidgetSnapshot)
    private val widgetTasks = object : android.util.LruCache<Int, WidgetTask>(8 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: WidgetTask): Int {
            val bounds = value.source.bounds
            return maxOf(bounds.width() * bounds.height() * 4, 128 * 1024)
        }
    }
    internal var onReturnKey: ((Int) -> Unit)? = null
    internal var scrollPixels = 0f
        private set
    internal var pageOrigin = 0f
        private set
    private val active = linkedMapOf<IBinder, Running>()
    private val wallpaperFlag by lazy {
        Class.forName("android.window.TransitionInfo").getField("FLAG_IS_WALLPAPER").getInt(null)
    }
    private val transfers = mutableMapOf<Int, Transfer>()
    private var pendingRecents: IBinder? = null
    @Volatile internal var gestures: SwipeUpTransition? = null
    private val launches = mutableMapOf<Long, LaunchSource>()
    internal var returning: ReturnGesture? = null
    internal val launching get() = gestures?.launching == true || active.values.any { it.opening && it.taskId >= 0 }

    internal interface ReturnGesture {
        fun targetAt(x: Float, y: Float): IconTarget?
        fun launch(component: ComponentName, userId: Int): Boolean
        fun reopenWidget(id: Long): Boolean
        fun parkReturn(ready: (() -> Unit)? = null): Boolean
    }

    private class Transfer(val sample: WindowSample, val started: Long, val ttlMs: Long, val fromBackHook: Boolean)

    internal fun preserve(taskId: Int, sample: WindowSample, ttlMs: Long = 250L, fromBackHook: Boolean = false) {
        val transfer = Transfer(sample, SystemClock.uptimeMillis(), ttlMs, fromBackHook)
        transfers[taskId] = transfer
        handler.postDelayed({ transfers.remove(taskId, transfer) }, ttlMs)
    }

    internal fun isBackHookTransfer(taskId: Int): Boolean {
        val transfer = transfers[taskId] ?: return false
        return transfer.fromBackHook && SystemClock.uptimeMillis() - transfer.started <= transfer.ttlMs
    }

    internal fun beginRecents(token: IBinder) {
        pendingRecents = token
        active.values.lastOrNull { it.opening && it.taskId >= 0 }?.yieldWindow()
    }

    internal fun endRecents(token: IBinder) {
        if (pendingRecents === token) pendingRecents = null
    }

    internal fun inherit(taskId: Int): WindowSample? {
        active.values.lastOrNull { it.taskId == taskId }?.yieldWindow()
        val returning = motion.reclaim(taskId)
        val transfer = transfers.remove(taskId)
        if (returning != null || transfer == null) return returning
        return transfer.sample.takeIf { SystemClock.uptimeMillis() - transfer.started <= transfer.ttlMs }
    }


    internal val pendingLaunch get() = launches.values.lastOrNull()?.takeIf {
        SystemClock.uptimeMillis() - it.requestedAt < 450L
    }

    internal fun takeLaunch(token: Long): LaunchSource? = launches.remove(token)?.also { it.received() }

    private var shell: IBinder? = null
    private var registered: Parcelable? = null
    private var islandRegistered: Parcelable? = null
    private val available get() = BuildConfig.FLAVOR == "system" &&
        app.checkSelfPermission("android.permission.CONTROL_REMOTE_APP_TRANSITION_ANIMATIONS") == PackageManager.PERMISSION_GRANTED

    internal fun workspaceScrolled(position: Float, origin: Float) {
        pageOrigin = origin
        if (position == scrollPixels) return
        scrollPixels = position
        motion.scrollPixels = position
        gestures?.scrollChanged()
    }

    internal fun iconTarget(
        taskId: Int, pkg: String?, user: Int, component: ComponentName?, launch: LaunchSource? = null,
    ): IconTarget? {
        if (pkg == null) return null
        if (launch != null && !launch.fromTask) {
            val source = launch.widget
            if (source == null) widgetTasks.remove(taskId)
            else widgetTasks.put(taskId, WidgetTask(pkg, user, source))
        }
        val widget = widgetTasks[taskId]
        if (widget != null && widget.pkg == pkg && widget.user == user) {
            return locateWidget?.invoke(widget.source)
        }
        return locateIcon?.invoke(pkg, user, component)
    }

    internal fun inheritWidget(taskId: Int, pkg: String, user: Int) {
        if (widgetTasks[taskId] != null) return
        val previous = widgetTasks.snapshot().values.lastOrNull { it.pkg == pkg && it.user == user } ?: return
        widgetTasks.put(taskId, previous)
    }

    internal fun finishIconReturns() {
        gestures?.finishIconReturn()
        active.values.filter { !it.opening && it.statusTarget == null }.forEach {
            motion.finishReturn(it)
            it.finish()
        }
        motion.endContinuations()
    }

    internal fun resetWallpaper() {
        if (gestures?.active == true || active.isNotEmpty()) return
        app.wallpaperMotion.animateTo(if (app.overviewMotion.inline) WallpaperMotion.OVERVIEW else WallpaperMotion.HOME)
    }

    internal fun finishStatusAnimation(target: StatusTarget) {
        gestures?.finishStatusAnimation(target)
        active.values.lastOrNull { it.statusTarget === target }?.finish()
    }

    fun options(bounds: Rect): ActivityOptions? {
        if (!available || bounds.isEmpty) return null
        return remoteOptions(Endpoint(Rect(bounds)))
    }

    internal fun widgetOptions(source: WidgetSnapshot): ActivityOptions? {
        if (!available || source.bounds.isEmpty) return null
        return remoteOptions(Endpoint(source.bounds, widget = source))
    }

    internal fun taskOptions(bounds: androidx.compose.ui.geometry.Rect): ActivityOptions? {
        if (!available || bounds.isEmpty) return null
        val rect = Rect(bounds.left.roundToInt(), bounds.top.roundToInt(), bounds.right.roundToInt(), bounds.bottom.roundToInt())
        return remoteOptions(Endpoint(rect, fromTask = true))
    }

    // The snapshot is already at full size when WM attaches the real task.
    internal fun handoffOptions(onReady: () -> Unit): ActivityOptions {
        if (available) remoteOptions(Endpoint(null, onReady))?.let { return it }
        return ActivityOptions.makeCustomAnimation(app, 0, 0)
    }

    private fun remoteOptions(endpoint: Endpoint): ActivityOptions? {
        return runCatching {
            val transition = remote(endpoint)
            ActivityOptions::class.java.getMethod("makeRemoteTransition", transition.javaClass)
                .invoke(null, transition) as ActivityOptions
        }.onSuccess {
            endpoint.launch?.takeUnless { it.fromTask }?.let { it.requested(handler) }
        }.onFailure { Log.w(TAG, "App transition not available", it) }.getOrNull()
    }

    fun connect(params: Bundle?) {
        if (!available) return
        val service = params?.getBinder("com.android.wm.shell.shared.IShellTransitions")
            ?: params?.getBinder("extra_shell_shell_transitions") ?: return
        handler.post {
            if (shell == service && registered != null) return@post
            disconnect()
            runCatching {
                val remote = remote(Endpoint(null))
                val filter = homeFilter()
                if (Build.VERSION.SDK_INT >= 37) {
                    remote.javaClass.getMethod("setFilter", filter.javaClass).invoke(remote, filter)
                }
                val success = send(service, REGISTER) {
                    if (Build.VERSION.SDK_INT < 37) writeTypedObject(filter, 0)
                    writeTypedObject(remote, 0)
                }
                if (success) {
                    shell = service
                    registered = remote
                    Log.i(TAG, "Registered home return transition")
                    if (Build.VERSION.SDK_INT >= 37) {
                        val islandRemote = remote(Endpoint(null, isIslandOpen = true))
                        val islandFilter = islandOpenFilter()
                        islandRemote.javaClass.getMethod("setFilter", islandFilter.javaClass)
                            .invoke(islandRemote, islandFilter)
                        if (send(service, REGISTER) { writeTypedObject(islandRemote, 0) }) {
                            islandRegistered = islandRemote
                            Log.i(TAG, "Registered island open transition")
                        }
                    }
                }
            }.onFailure { Log.w(TAG, "Home return transition unavailable", it) }
        }
    }

    fun disconnect() {
        active.values.toList().forEach { it.finish() }
        pendingRecents = null
        transfers.clear()
        widgetTasks.evictAll()
        launches.values.forEach { it.received() }
        launches.clear()
        motion.clearAll()
        val service = shell
        val remote = registered
        val island = islandRegistered
        shell = null
        registered = null
        islandRegistered = null
        if (service != null && service.isBinderAlive) {
            if (remote != null) {
                runCatching { send(service, UNREGISTER) { writeTypedObject(remote, 0) } }
                    .onFailure { Log.d(TAG, "Shell already disconnected") }
            }
            if (island != null) {
                runCatching { send(service, UNREGISTER) { writeTypedObject(island, 0) } }
                    .onFailure { Log.d(TAG, "Shell already disconnected") }
            }
        }
    }

    private fun send(service: IBinder, code: Int, block: Parcel.() -> Unit): Boolean {
        val data = Parcel.obtain(service)
        return try {
            data.writeInterfaceToken(requireNotNull(service.interfaceDescriptor))
            data.block()
            service.transact(code, data, null, IBinder.FLAG_ONEWAY)
        } finally {
            data.recycle()
        }
    }

    private fun remote(endpoint: Endpoint): Parcelable {
        val stub = Class.forName("android.window.IRemoteTransition\$Stub")
        val binder = stub.getMethod("asInterface", IBinder::class.java).invoke(null, endpoint)
        val type = Class.forName("android.window.RemoteTransition")
        val remote = type.getConstructor(Class.forName(REMOTE), String::class.java)
            .newInstance(binder, "MiuiHome") as Parcelable
        val swipe = gestures
        if (Build.VERSION.SDK_INT >= 37 && swipe != null && endpoint.handoff == null) {
            // HyperOS can keep a launch under one recents controller through a
            // reverse swipe and subsequent launches. Other builds use the regular endpoint.
            val launch = endpoint.launch
            val token = SystemClock.elapsedRealtimeNanos()
            runCatching {
                type.getMethod("setExitToHome", Boolean::class.javaPrimitiveType)
                    .invoke(remote, launch == null && !endpoint.isIslandOpen)
                type.getMethod("setHyperToken", Long::class.javaPrimitiveType).invoke(remote, token)
                type.getMethod("setRecentRunner", IBinder::class.java)
                    .invoke(remote, swipe.remoteRunner(launch, token, endpoint.isIslandOpen))
                if (launch != null) {
                    launches[token] = launch
                    handler.postDelayed({ launches.remove(token) }, 2000L)
                }
            }.onFailure { Log.d(TAG, "Using standard remote transition", it) }
        }
        return remote
    }

    private fun homeFilter(): Parcelable {
        val type = Class.forName("android.window.TransitionFilter")
        val requirement = Class.forName("android.window.TransitionFilter\$Requirement")
        val filter = type.getConstructor().newInstance()
        val flags = WindowManager::class.java.getField("KEYGUARD_VISIBILITY_TRANSIT_FLAGS").getInt(null)
        type.getField("mNotFlags").setInt(filter, flags)
        fun rule(activity: Int, vararg modes: Int): Any {
            val result = requirement.getConstructor().newInstance()
            requirement.getField("mActivityType").setInt(result, activity)
            requirement.getField("mModes").set(result, modes)
            return result
        }
        val home = rule(2, 1, 3)
        requirement.getField("mTopActivity").set(home, ComponentName(app, Launcher::class.java))
        // Keep order ANY: CLOSE and Dynamic Island element changes precede Home in TransitionInfo.
        val closing = rule(1, 2, 4)
        val requirements = java.lang.reflect.Array.newInstance(requirement, 2)
        java.lang.reflect.Array.set(requirements, 0, home)
        java.lang.reflect.Array.set(requirements, 1, closing)
        type.getField("mRequirements").set(filter, requirements)
        return filter as Parcelable
    }

    private fun islandOpenFilter(): Parcelable {
        val type = Class.forName("android.window.TransitionFilter")
        val requirement = Class.forName("android.window.TransitionFilter\$Requirement")
        val filter = type.getConstructor().newInstance()
        val notFlags = WindowManager::class.java.getField("KEYGUARD_VISIBILITY_TRANSIT_FLAGS").getInt(null)
        type.getField("mNotFlags").setInt(filter, notFlags)
        fun rule(activity: Int, reqFlags: Int, vararg modes: Int): Any {
            val result = requirement.getConstructor().newInstance()
            requirement.getField("mActivityType").setInt(result, activity)
            requirement.getField("mFlags").setInt(result, reqFlags)
            requirement.getField("mModes").set(result, modes)
            return result
        }
        val opening = rule(1, 0, 1, 3)
        val home = rule(2, 0, 2, 4)
        requirement.getField("mTopActivity").set(home, ComponentName(app, Launcher::class.java))
        val element = rule(0, FLAG_IS_ELEMENT, 1, 3)
        val requirements = java.lang.reflect.Array.newInstance(requirement, 3)
        java.lang.reflect.Array.set(requirements, 0, opening)
        java.lang.reflect.Array.set(requirements, 1, home)
        java.lang.reflect.Array.set(requirements, 2, element)
        type.getField("mRequirements").set(filter, requirements)
        return filter as Parcelable
    }

    private inner class Endpoint(
        val source: Rect?,
        val handoff: (() -> Unit)? = null,
        val fromTask: Boolean = false,
        widget: WidgetSnapshot? = null,
        val isIslandOpen: Boolean = false,
    ) : Binder() {
        val launch = source?.let { LaunchSource(it, fromTask, widget) }
        private val methods = Class.forName("android.window.IRemoteTransition\$Stub")
            .getMethod("getDefaultTransactionName", Integer.TYPE)
        @Suppress("UNCHECKED_CAST")
        private val creator = Class.forName("android.window.TransitionInfo")
            .getField("CREATOR").get(null) as Parcelable.Creator<Parcelable>

        init {
            attachInterface(null, REMOTE)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(REMOTE)
            val method = methods.invoke(null, code) as? String ?: return false
            val token = data.readStrongBinder() ?: return false
            if (method == "onTransitionConsumed") {
                handler.post { active[token]?.finish() }
                return true
            }
            if (method !in setOf("startAnimation", "mergeAnimation", "takeOverAnimation")) return false
            val info = data.readTypedObject(creator) ?: return false
            val transaction = data.readTypedObject(SurfaceControl.Transaction.CREATOR) ?: SurfaceControl.Transaction()
            val mergedInto = if (method == "mergeAnimation") data.readStrongBinder() else null
            val callback = data.readStrongBinder()
            if (callback == null) {
                transaction.close()
                release(info)
                return false
            }
            val inherited = if (method == "takeOverAnimation" && data.dataAvail() > 0) {
                runCatching { readTakeover(data) }.getOrDefault(emptyList())
            } else emptyList()
            handler.post {
                launch?.received()
                if (mergedInto != null) {
                    // This transaction is Shell's proposed merge. Yield the old
                    // token so Shell can dispatch the next start to its owner.
                    transaction.close()
                    release(info)
                    active[mergedInto]?.yieldWindow()
                } else {
                    launches.entries.removeAll { it.value.bounds === source }
                    val job = Running(token, info, callback, launch, handoff)
                    if (handoff != null) job.applyInitialAndFinish(transaction)
                    else job.start(transaction, inherited)
                }
            }
            return true
        }
    }

    private fun release(info: Parcelable) {
        runCatching { info.javaClass.getMethod("releaseAllSurfaces").invoke(info) }
            .onFailure { Log.d(TAG, "Transition surfaces already released") }
    }

    @Suppress("UNCHECKED_CAST")
    private fun readTakeover(data: Parcel): List<WindowSample?> {
        val type = Class.forName("android.window.WindowAnimationState")
        val creator = type.getField("CREATOR").get(null) as Parcelable.Creator<Parcelable>
        return data.createTypedArray(creator).orEmpty().map { state ->
            if (state == null) return@map null
            val bounds = type.getField("bounds").get(state) as? RectF ?: return@map null
            if (bounds.isEmpty) return@map null
            val velocity = type.getField("velocityPxPerMs").get(state) as? PointF
            val corners = WindowCorners(
                type.getField("topLeftRadius").getFloat(state), type.getField("topRightRadius").getFloat(state),
                type.getField("bottomRightRadius").getFloat(state), type.getField("bottomLeftRadius").getFloat(state),
            )
            WindowSample(WindowPose.frame(bounds, corners, 1f), 1f,
                WindowPose.ZERO.copy(x = (velocity?.x ?: 0f) * 1000f, y = (velocity?.y ?: 0f) * 1000f))
        }
    }

    private data class Target(
        val leash: SurfaceControl,
        val task: ActivityManager.RunningTaskInfo,
        val mode: Int,
        val bounds: Rect,
        val index: Int,
        val rotation: Int,
    ) {
        // During CLOSE transitions, TaskInfo may clear baseActivity/topActivity while keeping origActivity/baseIntent.
        val pkg get() = task.baseActivity?.packageName ?: task.topActivity?.packageName
            ?: task.origActivity?.packageName ?: task.baseIntent.component?.packageName
            ?: task.baseIntent.`package`
        val incoming get() = mode == 1 || mode == 3
    }

    private fun targets(
        info: Parcelable, wallpapers: MutableList<SurfaceControl>, divider: DividerBackground,
    ): List<Target> {
        val changes = info.javaClass.getMethod("getChanges").invoke(info) as List<*>
        return changes.mapIndexedNotNull { index, change ->
            val type = change?.javaClass ?: return@mapIndexedNotNull null
            val surface = type.getMethod("getLeash").invoke(change) as? SurfaceControl ?: return@mapIndexedNotNull null
            if (!surface.isValid) return@mapIndexedNotNull null
            val flags = type.getMethod("getFlags").invoke(change) as Int
            val task = type.getMethod("getTaskInfo").invoke(change) as? ActivityManager.RunningTaskInfo
            if (task == null) {
                if (isDividerBackground(change, flags)) divider.add(surface)
                else if (flags and wallpaperFlag != 0) wallpapers += surface
                return@mapIndexedNotNull null
            }
            if (type.getMethod("getParent").invoke(change) != null) return@mapIndexedNotNull null
            val mode = type.getMethod("getMode").invoke(change) as Int
            val bounds = if (mode == 1 || mode == 3) "getEndAbsBounds" else "getStartAbsBounds"
            val rotation = if (mode == 1 || mode == 3) "getEndRotation" else "getStartRotation"
            val turn = runCatching { type.getMethod(rotation).invoke(change) as Int }.getOrDefault(-1)
            Target(surface, task, mode, type.getMethod(bounds).invoke(change) as Rect, index, turn)
        }
    }

    private inner class Running(
        val token: IBinder,
        val info: Parcelable,
        val callback: IBinder,
        val launch: LaunchSource?,
        val handoff: (() -> Unit)?,
    ) {
        private val source = launch?.bounds
        private val fromTask = launch?.fromTask == true
        private val animator = ValueAnimator.ofFloat(0f, 1f)
        private val history = WindowHistory()
        private val wallpapers = mutableListOf<SurfaceControl>()
        private val divider = DividerBackground()
        private var target: Target? = null
        private var desktop: Target? = null
        private var surface: WindowSurface? = null
        private var rotation: WindowRotation? = null
        private var rotatingIcon: IconSurface? = null
        private var transaction: SurfaceControl.Transaction? = null
        private var iconTarget: WindowPose? = null
        private var destinationIcon: IconTarget? = null
        val taskId get() = target?.task?.taskId ?: -1
        val opening = source != null
        var statusTarget: StatusTarget? = null
            private set
        private var finished = false
        private val timeout = Runnable {
            if (statusTarget?.exchange?.pending != true) finish()
        }

        fun start(initial: SurfaceControl.Transaction, inherited: List<WindowSample?>) {
            var applied = false
            runCatching {
                val changes = targets(info, wallpapers, divider)
                val window = changes.firstOrNull { change ->
                    change.pkg != null && change.pkg != app.packageName && change.incoming == opening
                } ?: return applyInitialAndFinish(initial)
                val home = changes.firstOrNull {
                    it.leash != window.leash && (it.task.baseActivity?.packageName == app.packageName ||
                        it.task.topActivity?.packageName == app.packageName || it.task.baseIntent.hasCategory(android.content.Intent.CATEGORY_HOME))
                }
                val destination = window.bounds
                val pkg = window.pkg
                if (!opening) statusTarget = app.systemUi.beginReturn(pkg, destination)
                val user = runCatching { window.task.javaClass.getField("userId").getInt(window.task) }.getOrDefault(0)
                val anchor = iconTarget(window.task.taskId, pkg, user,
                    window.task.baseIntent.component ?: window.task.baseActivity, launch)
                val icon = source ?: statusTarget?.bounds ?: anchor?.bounds
                if (!opening && statusTarget == null) destinationIcon = anchor
                val turn = if (statusTarget == null) WindowRotation.resolve(app, window.task, destination, window.rotation) else null
                rotation = turn
                val homeScreen = turn?.homeScreen ?: destination
                if (destination.isEmpty || icon != null && (icon.isEmpty || !Rect.intersects(icon, homeScreen))) return applyInitialAndFinish(initial)
                val carried = inherit(window.task.taskId)?.let { turn?.toDisplay(it) ?: it } ?: inherited.getOrNull(window.index)
                target = window
                desktop = home
                active[token] = this
                val iosDeck = fromTask && !app.isLauncherTablet() && app.state.value?.iosRecents == true
                val curve = app.state.value?.animationCurve ?: com.miui.home.model.AnimationCurveConfig.Default
                val spring = TransitionMotion(opening, (icon?.exactCenterY() ?: homeScreen.exactCenterY()) / homeScreen.height(),
                    ios = iosDeck, fromTask = fromTask, curve = curve)
                val speed = app.state.value?.durationScale ?: 1f
                val tx = SurfaceControl.Transaction()
                transaction = tx
                val leash = window.leash
                val surface = WindowSurface(destination).also { this.surface = it }
                val corners = app.screenCorners(window.task, turn?.rootRotation)
                val fullscreen = WindowPose.frame(RectF(destination), corners, 1f)
                val taskRadius = corners.taskRadius(app.resources.displayMetrics.density)
                fun small(rect: Rect): WindowPose {
                    val rounding = if (statusTarget == null) anchor?.widget?.rounding ?: ICON_ROUNDING else .5f
                    val corner = if (fromTask) WindowCorners(app.cardRadius(taskRadius, rect.width().toFloat() / homeScreen.width()))
                        else WindowCorners(minOf(rect.width(), rect.height()) * rounding)
                    val pose = WindowPose.frame(RectF(rect), corner, if (fromTask) 1f else 0f)
                    if (turn == null) return pose
                    return if (fromTask) turn.taskCard(pose) else turn.toDisplay(pose)
                }
                val start = carried ?: if (opening) WindowSample(small(requireNotNull(icon)), 0f) else WindowSample(fullscreen, 1f)
                val finish = if (opening) fullscreen else icon?.let(::small) ?: noSourcePose(homeScreen, corners).let {
                    turn?.toDisplay(it) ?: it
                }
                if (!opening && icon != null && statusTarget == null) iconTarget = finish
                val area = RectF()
                val visibleIcon = if (statusTarget == null && home != null && !fromTask && icon != null) pkg else null
                if (turn != null && visibleIcon != null && home != null && icon != null) {
                    rotatingIcon = IconSurface.create(app, visibleIcon, home.leash, icon, initial, anchor)
                }
                val status = statusTarget
                if (status?.island == true) {
                    status.exchange = IslandTransition(app, status, destination, leash, null, animator, null) { finish() }
                }
                fun frame(frameTx: SurfaceControl.Transaction, t: Float) {
                    val goal = if (status != null) small(status.bounds) else finish
                    val base = spring.travel(t, start, goal, speed)
                    val pose = destinationIcon?.translated(base, rotation = turn) ?: base
                    val shade = spring.shade(t, start)
                    pose.writeBounds(area)
                    surface.place(frameTx, leash, if (visibleIcon == null) pose else pose.copy(alpha = windowOpacity(pose.alpha)))
                    if (home?.leash?.isValid == true) {
                        frameTx.setVisibility(home.leash, true).setAlpha(home.leash, 1f)
                    }
                    history.record(pose, shade)
                    status?.exchange?.sample(area, pose.radius, pose.alpha)
                    if (turn != null) rotatingIcon?.rotate(frameTx, pose, turn)
                    motion.window(this, taskId, visibleIcon, turn?.toHome(pose) ?: pose, shade, fromTask,
                        surfaceIcon = rotatingIcon != null, target = anchor)
                    frameTx.apply()
                }
                animator.duration = (spring.duration * 1000f * speed).toLong()
                animator.interpolator = LinearInterpolator()
                animator.addUpdateListener {
                    if (!finished) runCatching { frame(tx, it.animatedFraction * spring.duration) }.onFailure {
                        Log.w(TAG, "Transition interrupted", it)
                        finish()
                    }
                }
                animator.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finish()
                })
                val scenario = when {
                    !opening -> MotionScene.CloseToHome
                    fromTask -> MotionScene.OpenTask
                    launch?.widget != null -> MotionScene.OpenWidget
                    else -> MotionScene.OpenIcon
                }
                motion.begin(this, start, opening, speed, fromTask, scenario = scenario)
                if (!opening && carried == null) app.wallpaperMotion.beginGesture()
                app.wallpaperMotion.animateTo(if (opening) WallpaperMotion.APP else WallpaperMotion.HOME)
                for (wall in wallpapers) initial.setVisibility(wall, true).setAlpha(wall, 1f).setLayer(wall, -1)
                if (home != null) initial.setLayer(home.leash, 1).setVisibility(home.leash, true).setAlpha(home.leash, 1f)
                divider.attach(initial, 2, opening)
                initial.setVisibility(leash, true).setLayer(leash, 100 + active.size)
                frame(initial, 0f)
                applied = true
                initial.close()
                handler.postDelayed(timeout, animator.duration + 500)
                val direction = if (opening) "app launch" else "return to icon"
                Log.d(TAG, "Animating $direction, task=$taskId inherited=${carried != null} running=${active.size} " +
                    "home=${home?.task?.taskId} walls=${wallpapers.size}")
                animator.start()
                if (opening && pendingRecents != null) yieldWindow()
            }.onFailure {
                Log.w(TAG, "Cannot animate transition", it)
                if (applied) finish() else applyInitialAndFinish(initial)
            }
        }

        fun yieldWindow() {
            if (finished) return
            val sample = history.snapshot()
            if (sample != null && taskId >= 0) preserve(taskId, rotation?.toHome(sample) ?: sample)
            finish(sample)
        }

        fun finish(interruption: WindowSample? = null) {
            if (finished) return
            val tx = transaction
            divider.finish(tx, complete = interruption == null)
            val window = target
            val home = desktop
            val icon = iconTarget
            val retain = interruption != null && icon != null && statusTarget == null && window != null
            if (retain) {
                val homeFrame = rotation?.toHome(interruption) ?: interruption
                val local = destinationIcon?.translated(homeFrame.pose, inverse = true) ?: homeFrame.pose
                motion.finishIcon(this, homeFrame.copy(pose = local), rotation?.toHome(icon) ?: icon,
                    rotation?.homeScreen ?: window.bounds, destinationIcon,
                    app.state.value?.durationScale ?: 1f,
                    app.state.value?.animationCurve ?: com.miui.home.model.AnimationCurveConfig.Default)
            }
            if (window != null && tx != null) runCatching {
                val leash = window.leash
                if (leash.isValid) {
                    if (interruption != null && opening) {
                        surface?.place(tx, leash, interruption.pose)
                    } else {
                        surface?.reset(tx, leash)
                    }
                    tx.setVisibility(leash, opening)
                }
                if (home?.leash?.isValid == true && active.values.lastOrNull() === this) {
                    tx.setScale(home.leash, 1f, 1f).setAlpha(home.leash, 1f).setPosition(home.leash, 0f, 0f)
                    tx.setVisibility(home.leash, interruption != null || !opening)
                }
            }.onFailure { Log.d(TAG, "Transition target was released") }
            complete(tx, retain)
        }

        // Shell reparents tasks out of the transition root on completion. Wait
        // for SurfaceFlinger to commit the start transaction before that handoff.
        fun applyInitialAndFinish(initial: SurfaceControl.Transaction) {
            try {
                initial.addTransactionCommittedListener(app.mainExecutor) { complete(null) }
                initial.apply()
                handler.postDelayed(timeout, 500)
            } catch (error: RuntimeException) {
                Log.w(TAG, "Unable to apply the initial surface state", error)
                complete(null)
            } finally {
                initial.close()
            }
        }

        private fun complete(transaction: SurfaceControl.Transaction?, retainIcon: Boolean = false) {
            if (finished) return
            finished = true
            divider.finish(null)
            animator.removeAllListeners()
            animator.removeAllUpdateListeners()
            animator.cancel()
            rotatingIcon?.release(transaction)
            rotatingIcon = null
            if (opening && fromTask) app.overviewMotion.finishTaskLaunch(taskId)
            if (!retainIcon) motion.clear(this)
            app.systemUi.finishReturn(statusTarget)
            handler.removeCallbacks(timeout)
            active.remove(token, this)
            try {
                val stub = Class.forName("android.window.IRemoteTransitionFinishedCallback\$Stub")
                val listener = stub.getMethod("asInterface", IBinder::class.java).invoke(null, callback)
                Class.forName("android.window.IRemoteTransitionFinishedCallback").getMethod("onTransitionFinished",
                    Class.forName("android.window.WindowContainerTransaction"), SurfaceControl.Transaction::class.java)
                    .invoke(listener, null, transaction)
            } catch (error: Exception) {
                Log.w(TAG, "Transition callback unavailable", error)
                runCatching { transaction?.apply() }.onFailure { Log.d(TAG, "Transaction already closed") }
            } finally {
                transaction?.close()
                if (transaction !== this.transaction) this.transaction?.close()
                this.transaction = null
                handoff?.invoke()
                release(info)
            }
        }
    }

    private companion object {
        const val TAG = "HomeTransitions"
        const val REMOTE = "android.window.IRemoteTransition"
        const val REGISTER = 2
        const val UNREGISTER = 3
        const val FLAG_IS_ELEMENT = Int.MIN_VALUE
    }
}
