package com.miui.home.recents

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.app.ActivityManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.IInterface
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.KeyEvent
import com.miui.home.HomeHaptics
import android.view.SurfaceControl
import android.view.animation.LinearInterpolator
import com.miui.home.BuildConfig
import com.miui.home.home
import com.miui.home.model.isLauncherTablet
import com.miui.home.launcher.Launcher

/** Keep the launch, drag and return on one set of surfaces until the final destination is known. */
class SwipeUpTransition(private val service: Service, private val showOverview: () -> Unit) {
    private val tablet by lazy { service.isLauncherTablet() }
    enum class Destination { APP, HOME, OVERVIEW }

    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private var lastReturn = 0L
    private val bar = GestureBar()
    @Volatile internal var recentTasks: IBinder? = null
        private set
    private var queued: QueuedGesture? = null

    private class QueuedGesture(val launch: LaunchSource, val x: Float) {
        var dx = 0f
        var up = 0f
        var y = 0f
        var slide: Float? = null
        var held = false
        var keyTasks: List<RecentTask>? = null
        var goal: Destination? = null
    }
    private val app get() = service.home
    private val density get() = service.resources.displayMetrics.density

    fun connect(params: Bundle?) {
        app.transitions.gestures = this
        recentTasks = params?.getBinder(ShellRecentTasks.DESCRIPTOR) ?: params?.getBinder("extra_shell_recent_tasks")
    }

    fun disconnect() {
        queued = null
        session?.cancel()
        if (app.transitions.gestures === this) app.transitions.gestures = null
        recentTasks = null
        bar.release()
    }

    fun start(downX: Float): Boolean {
        // A swipe can enter the gesture monitor before WM has supplied the
        // opening leash. Keep that stream instead of requesting another controller.
        val pending = app.transitions.pendingLaunch
        if (pending != null) {
            val input = QueuedGesture(pending, downX)
            queued = input
            main.postDelayed({ if (queued === input) replay(pending) }, 350L)
            return true
        }
        return startNow(downX)
    }

    internal fun showFromKey(tasks: List<RecentTask>): Boolean {
        if (tasks.isEmpty() || !start(service.resources.displayMetrics.widthPixels / 2f)) return false
        val input = queued
        if (input == null) session?.keyTasks = tasks else input.keyTasks = tasks
        return release(Destination.OVERVIEW)
    }

    private fun replay(launch: LaunchSource?) {
        val input = queued?.takeIf { it.launch === launch } ?: return
        queued = null
        if (!startNow(input.x)) {
            fallback(input.goal)
            return
        }
        session?.keyTasks = input.keyTasks
        val position = input.slide
        if (position == null) move(input.dx, input.up, input.y) else slide(position)
        if (input.held) hold()
        input.goal?.let(::release)
    }

    private fun startNow(downX: Float): Boolean {
        val binder = recentTasks ?: return false
        if (!binder.isBinderAlive) return false
        if (session?.resumeDrag(downX) == true) return true
        if (app.desktopFocused || app.overview.value) return false
        session?.cancel()
        val next = Session(downX, app.splitScreen.swipe?.takeIf { it.single })
        next.runner = Runner(owner = next)
        val parcel = Parcel.obtain(binder)
        return try {
            val thread = Context::class.java.getMethod("getIApplicationThread").invoke(service) as IInterface
            val pending = PendingIntent.getActivity(service, 0, Intent().setPackage(service.packageName),
                PendingIntent.FLAG_MUTABLE or Intent.FILL_IN_COMPONENT)
            val options = ActivityOptions.makeBasic()
            ActivityOptions::class.java.getMethod("setTransientLaunch").invoke(options)
            parcel.writeInterfaceToken(ShellRecentTasks.DESCRIPTOR)
            parcel.writeTypedObject(pending, 0)
            parcel.writeTypedObject(homeIntent(), 0)
            parcel.writeTypedObject(options.toBundle(), 0)
            if (Build.VERSION.SDK_INT >= 37) parcel.writeInt(0) // Optional WindowContainerTransaction.
            parcel.writeStrongBinder(thread.asBinder())
            parcel.writeStrongBinder(next.runner)
            val hyper = app.splitScreen.supportsDock && barSupported
            if (hyper) parcel.writeStrongBinder(bar)
            val method = if (hyper) START_RECENTS_HYPER else START_RECENTS
            val accepted = binder.transact(method, parcel, null, IBinder.FLAG_ONEWAY)
            if (accepted) {
                session = next
                if (hyper) bar.change(GestureBar.START)
                app.transitions.beginRecents(next.runner)
                next.waitForController()
            }
            accepted
        } catch (error: Exception) {
            Log.w(TAG, "Shell could not start a recents gesture", error)
            false
        } finally {
            parcel.recycle()
        }
    }

    // WM can deliver the next DOWN on the input consumer even after acknowledging finish.
    fun acceptsLauncherInput() = session?.acceptsLauncherInput()
        ?: (SystemClock.uptimeMillis() - lastReturn in 0L..180L && app.visible.value)
    fun move(dx: Float, up: Float, y: Float) {
        val input = queued
        if (input == null) session?.move(dx, up, y) else {
            input.dx = dx
            input.up = up
            input.y = y
            input.slide = null
        }
    }

    fun hold() {
        val input = queued
        if (input == null) session?.hold() else input.held = true
    }

    internal fun reopenCard(taskId: Int) = session?.reopenCard(taskId) == true

    internal fun takeCards() {
        session?.takeCards()
    }
    fun slide(fraction: Float) {
        val input = queued
        if (input == null) session?.slide(fraction) else input.slide = fraction
    }
    fun finishSlide(toHome: Boolean) = session?.finishSlide(toHome)
    fun takeSlide(x: Float) = session?.takeSlide(x) == true
    fun requestSlideTask(id: Int, offset: Float, x: Float?, ready: () -> Unit) =
        session?.requestSlideTask(SlideTask(id, offset, x, ready)) == true

    private class SlideTask(val id: Int, val offset: Float, val finger: Float?, val ready: () -> Unit)

    fun release(destination: Destination): Boolean {
        queued?.let {
            it.goal = destination
            return true
        }
        val current = session ?: return false
        return current.release(destination)
    }

    private fun homeIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        .setClass(service, Launcher::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    private fun fallback(destination: Destination?) {
        when (destination) {
            Destination.HOME -> service.startActivity(homeIntent())
            Destination.OVERVIEW -> showOverview()
            else -> Unit
        }
    }

    internal val launching get() = session?.isOpening == true
    internal val active get() = session != null

    internal fun prepareOverview() {
        session?.finishReturn(syncWithWorkspace = false)
        app.transitions.motion.endContinuations()
    }

    internal fun finishIconReturn() {
        session?.finishReturn(syncWithWorkspace = true)
    }

    internal fun scrollChanged() {
        session?.moveWithIcon()
    }

    internal fun finishStatusAnimation(target: StatusTarget) {
        session?.finishStatusAnimation(target)
    }

    internal fun remoteRunner(source: LaunchSource?, token: Long): IBinder = Runner(source, token)

    private inner class Runner(
        val source: LaunchSource? = null,
        val token: Long = 0,
        var owner: Session? = null,
    ) : RecentsAnimationRunner() {
        override fun started(controller: RecentsController, apps: List<AnimationTarget>, walls: List<AnimationTarget>) {
            if (token != 0L) {
                app.transitions.takeLaunch(token)
                session?.cancel()
                val next = Session(0f)
                next.runner = this
                owner = next
                session = next
            }
            val current = owner
            if (current == null || session !== current) {
                controller.finish(token != 0L && source == null)
                (apps + walls).forEach(AnimationTarget::release)
                return
            }
            current.attach(controller, apps, walls, source)
            if (source != null) replay(source)
        }

        override fun appeared(targets: List<AnimationTarget>, mergeId: Int, launchToken: Long) {
            val current = owner
            if (current == null || current !== session) {
                targets.forEach(AnimationTarget::release)
                return
            }
            val launch = app.transitions.takeLaunch(launchToken)
            runCatching { current.merge(targets, mergeId, launch) }.onFailure {
                Log.w(TAG, "Cannot merge window targets", it)
                current.cancel()
            }
            if (launch != null) replay(launch)
        }

        override fun cancelled() {
            owner?.interrupt()
        }

        override fun navigationKey(key: Int) {
            owner?.navigationKey(key)
        }
    }

    private inner class Session(
        private var downX: Float,
        private val side: SplitSwipe? = null,
    ) : HomeTransitions.ReturnGesture {
        lateinit var runner: Runner
        private val remote get() = runner.token != 0L
        private var controller: RecentsController? = null
        private var lastMergeId = -1
        private var finishing = false
        private var leash: SurfaceControl? = null
        private var desktop: SurfaceControl? = null
        private var geometry: WindowSurface? = null
        private var rotation: WindowRotation? = null
        private val overviewRotation get() = rotation?.takeIf { it.landscapeRoot }
        private var split: SplitSurfaces? = null
        private var corners = WindowCorners(0f)
        private var taskRadius = 0f
        private var history = WindowHistory()
        private var motionKey = Any()
        private var flight: SurfaceAnimation? = null
        private var rotatingIcon: IconSurface? = null
        private var parked = false
        private val animating get() = finishAnimation != null || flight?.running == true
        private var fromTask = false
        private var origin: ComponentName? = null
        private var originUser = android.os.Process.myUid() / 100000
        private var wallpapers = emptyList<SurfaceControl>()
        private val divider = DividerBackground()
        private var element: SurfaceControl? = null
        private var elementRadius = 0f
        private var inherited: WindowSample? = null
        private val iosRecents = !tablet && app.state.value?.iosRecents == true
        private val dragSpring = if (iosRecents) SpringMotion(.577, .145) else SpringMotion(.92, .134)
        private var dragTarget: WindowPose? = null
        private var following: WindowSample? = null
        private var frameTime = 0L
        private var lastMove = 0L
        private var lastTarget: WindowPose? = null
        private var resuming = false
        private var destination: Destination? = null
        val isOpening get() = !released && !docking && destination == Destination.APP
        private var released = false
        private val current = RectF()
        private val screen = Rect()
        private var anchor: HomeTransitions.IconTarget? = null
        private var icon: Rect? = null
        private var packageName: String? = null
        private var statusTarget: StatusTarget? = null
        private var dragX = 0f
        private var dragUp = 0f
        private var fingerY = 0f
        private var runningTask: ActivityManager.RunningTaskInfo? = null
        private var dock: WindowDock? = null
        private var checkedDock = false
        private val docking get() = dock?.finishing != null
        private var slideFraction: Float? = null
        private var requestedSlide: SlideTask? = null
        private var taskId = -1
        private var started = SystemClock.uptimeMillis()
        private var overviewDrag: OverviewDrag? = null
        var keyTasks: List<RecentTask>? = null
        private var finishAnimation: ValueAnimator? = null
        private var transaction: SurfaceControl.Transaction? = null
        private val targets = mutableListOf<AnimationTarget>()
        private val timeout = Runnable {
            if (released || statusTarget?.exchange?.pending == true) return@Runnable
            val goal = destination
            if (controller != null && goal != null) complete(goal)
            else {
                cancel()
                fallback(goal)
            }
        }

        fun waitForController() {
            main.postDelayed(timeout, 1100)
        }

        fun navigationKey(key: Int) {
            if (released || docking || slideFraction != null) return
            if (destination == Destination.HOME) {
                app.transitions.onReturnKey?.invoke(key)
                return
            }
            if (finishing) return
            if (destination == Destination.OVERVIEW && key == KeyEvent.KEYCODE_BACK) {
                reopenCard()
                return
            }
            if (BuildConfig.DEBUG) Log.d(TAG, "Reverse task=$taskId at width=${history.current?.pose?.width}")
            stopAnimator()
            resuming = false
            fromTask = false
            if (app.overviewMotion.inline) app.overviewMotion.close()
            destination = Destination.HOME
            settle()
        }

        fun takeCards() {
            if (released || finishing || destination != Destination.OVERVIEW) return
            stopAnimator()
            complete(Destination.OVERVIEW)
        }

        fun reopenCard(id: Int = taskId): Boolean {
            if (released || finishing || destination != Destination.OVERVIEW ||
                id != taskId && split?.contains(id) != true) return false
            val sample = history.snapshot() ?: return false
            stopAnimator()
            clearPreview()
            resuming = true
            fromTask = true
            destination = Destination.APP
            settle(sample.copy(blur = 0f, blurVelocity = 0f))
            return true
        }

        fun interrupt() {
            if (released) return
            val goal = destination
            dispose()
            if (!remote && !finishing) fallback(goal)
        }

        fun finishStatusAnimation(target: StatusTarget) {
            if (statusTarget === target) complete(Destination.HOME)
        }

        fun attach(control: RecentsController, apps: List<AnimationTarget>, walls: List<AnimationTarget>, source: LaunchSource?) {
            main.removeCallbacks(timeout)
            controller = control
            targets.addAll(apps)
            targets.addAll(walls)
            runCatching {
                wallpapers = walls.filterNot { it.dividerBackground || it.divider }.map { it.leash }
                val status = apps.firstOrNull { it.element && !it.dividerBackground }
                element = status?.leash
                elementRadius = status?.elementRadius ?: 0f
                val launch = source != null
                desktop = apps.firstOrNull { isHome(it) && !it.element }?.leash
                val mode = if (launch) 0 else 1
                fun candidate(it: AnimationTarget) = !it.element && !it.divider && !it.dividerBackground &&
                    it.mode == mode && it.id >= 0 && !isHome(it)
                val selected = side?.let { gesture ->
                    apps.firstOrNull { candidate(it) && it.id == gesture.closingId }
                        ?: apps.firstOrNull { candidate(it) && gesture.closingBounds.contains(it.bounds.centerX(), it.bounds.centerY()) }
                }
                val target = selected ?: apps.firstOrNull(::candidate)
                if (target == null) {
                    complete(if (remote && !launch) Destination.HOME else Destination.APP)
                    return
                }
                val splitLayers = apps + walls.filter { it.dividerBackground || it.divider }
                setupTask(target, source, splitLayers)
                val pkg = packageName
                if (status != null && pkg != null && status.bounds.height() < screen.height() / 3) {
                    app.systemUi.updateIsland(pkg, status.bounds)
                }
                app.transitions.endRecents(runner)
                transaction = SurfaceControl.Transaction()
                setupDivider(splitLayers, launch)
                if (BuildConfig.DEBUG) Log.d(TAG, "Attached task=$taskId launch=$launch remote=$remote corners=$corners " +
                    "inherited=${inherited != null} desktop=${desktop?.isValid == true} element=${element?.isValid == true}")
                if (remote) {
                    if (launch) open(source, inherited)
                    else {
                        val frame = inherited ?: WindowSample(WindowPose.frame(RectF(screen), corners, 1f), 1f)
                        frame.pose.writeBounds(current)
                        history.record(frame.pose, frame.blur)
                        destination = Destination.HOME
                        settle()
                    }
                } else {
                    RecentsNavigation.update(runner, RecentsNavigation.DRAG)
                    bar.change(GestureBar.ATTACHED)
                    bar.change(GestureBar.READY)
                    val shift = slideFraction
                    if (shift == null) move(dragX, dragUp, fingerY) else slide(shift)
                    if (destination != null) settle()
                }
            }.onFailure {
                val goal = destination
                Log.w(TAG, "Cannot animate gesture", it)
                if (remote) complete(if (source == null) Destination.HOME else Destination.APP)
                else {
                    cancel()
                    fallback(goal)
                }
            }
        }

        private fun isHome(target: AnimationTarget): Boolean =
            target.home || target.component?.className == Launcher::class.java.name

        private fun setupDivider(entries: List<AnimationTarget>, opening: Boolean) {
            val tx = transaction ?: return
            for (entry in entries) if (entry.dividerBackground) divider.add(entry.leash)
            if (BuildConfig.DEBUG && entries.size > 1) {
                val layers = entries.joinToString { "${it.windowType}:${it.mode}:${it.bounds.toShortString()}" }
                Log.d(TAG, "Transition layers: $layers")
            }
            if (!divider.present) return
            // setup_divider_bg_layers places Home below the dim, the island
            // just above it, and task windows in reverse target order.
            val count = entries.size.coerceAtLeast(2)
            for ((index, entry) in entries.withIndex()) {
                if (!entry.leash.isValid || entry.dividerBackground) continue
                val layer = when {
                    entry.element -> count + 1
                    isHome(entry) -> count - index - 1
                    else -> count * 2 - index
                }
                tx.setLayer(entry.leash, layer)
            }
            divider.attach(tx, count, opening)
        }

        private fun setupTask(
            target: AnimationTarget, source: LaunchSource? = null, entries: List<AnimationTarget> = emptyList(),
        ) {
            require(target.leash.isValid && !target.bounds.isEmpty)
            val group = if (side == null) SplitSurfaces.from(target, entries) else null
            if (group == null || split?.contains(target.id) != true) transaction?.let { split?.hide(it) }
            split = group
            runningTask = target.task
            taskId = target.id
            origin = target.component
            originUser = target.userId
            packageName = origin?.packageName
            screen.set(group?.bounds ?: target.bounds)
            rotation = if (group == null && side == null && !tablet) {
                val orientation = if (screen.width() > screen.height()) target.displayRotation else 0
                WindowRotation.resolve(app, target.task, screen, orientation)
            } else null
            leash = target.leash
            geometry = WindowSurface(screen)
            corners = app.screenCorners(target.task, rotation?.rootRotation)
            taskRadius = corners.taskRadius(density)
            anchor = if (group != null) group.destination(app.transitions)
                else app.transitions.iconTarget(taskId, packageName, originUser,
                    runningTask?.baseIntent?.component ?: origin, source)
            icon = anchor?.bounds
            inherited = app.transitions.inherit(taskId)?.let { rotation?.toDisplay(it) ?: it }
        }

        private fun open(source: LaunchSource?, carried: WindowSample?) {
            fromTask = source?.fromTask == true
            if (source != null && !source.fromTask) icon = source.bounds
            val bounds = source?.bounds ?: icon
            if (carried == null && (bounds == null || bounds.isEmpty || !Rect.intersects(bounds, rotation?.homeScreen ?: screen))) {
                complete(Destination.APP)
                return
            }
            val initial = carried ?: run {
                val small = RectF(requireNotNull(bounds))
                val corner = if (fromTask) WindowCorners(app.cardRadius(taskRadius, small.width() / screen.width()))
                    else WindowCorners(minOf(small.width(), small.height()) * (anchor?.widget?.rounding ?: ICON_ROUNDING))
                val pose = WindowPose.frame(small, corner, if (fromTask) 1f else 0f)
                val start = if (fromTask) rotation?.taskCard(pose) else rotation?.toDisplay(pose)
                WindowSample(start ?: pose, 0f)
            }
            initial.pose.writeBounds(current)
            resuming = true
            destination = Destination.APP
            settle(initial)
        }

        fun merge(appeared: List<AnimationTarget>, mergeId: Int, source: LaunchSource?) {
            targets.addAll(appeared)
            lastMergeId = mergeId
            val next = appeared.firstOrNull { !it.element && !it.divider && !it.dividerBackground &&
                it.id >= 0 && !isHome(it) && it.mode != 1 }
            if (appeared.any { it.dividerBackground }) setupDivider(appeared, next != null)
            val home = appeared.firstOrNull { !it.element && isHome(it) }
            if (BuildConfig.DEBUG) Log.d(TAG, "Merge id=$mergeId task=$taskId next=${next?.id} home=${home != null} launch=${source != null}")
            if (home?.leash?.isValid == true) desktop = home.leash
            if (next == null && home == null) return
            finishing = false
            val requested = requestedSlide
            if (requested != null && next != null && requested.id == next.id) {
                receiveSlide(next, requested)
                return
            }
            val sample = stopFollowing() ?: history.snapshot()
            if (next != null && next.id != taskId) parkReturn()
            stopAnimator()
            if (app.transitions.returning === this) app.transitions.returning = null
            clearDock()
            clearPreview()
            app.systemUi.finishReturn(statusTarget)
            statusTarget = null
            resuming = false
            fromTask = false
            if (next == null) {
                destination = Destination.HOME
                if (parked) complete(Destination.HOME) else settle(sample)
                return
            }
            val same = next.id == taskId && !parked
            releaseFlight()
            if (!same) {
                if (!parked) {
                    leash?.takeIf { it.isValid }?.let { transaction?.setVisibility(it, false) }
                    app.transitions.motion.clear(motionKey)
                    motionKey = Any()
                }
                history = WindowHistory()
                lastTarget = null
            }
            parked = false
            val prior = rotation
            setupTask(next, source, appeared)
            val carried = if (same && sample != null) {
                val homeFrame = prior?.toHome(sample) ?: sample
                rotation?.toDisplay(homeFrame) ?: homeFrame
            } else inherited
            open(source, carried)
        }

        // A different icon took the foreground. Transfer the old motion to Compose
        // and retire both compositor layers with the first frame of its replacement.
        override fun parkReturn(ready: (() -> Unit)?): Boolean {
            if (released || finishing || parked || destination != Destination.HOME || statusTarget != null) return false
            val target = lastTarget ?: return false
            val frame = history.snapshot() ?: return false
            val tx = SurfaceControl.Transaction()
            val compositor = flight != null
            stopAnimator(tx)
            // Freeze now. Waiting until the UI draw to stop SF would advance
            // the old window past the frame handed to the workspace.
            if (compositor) tx.apply()
            releaseFlight(tx)
            leash?.takeIf { it.isValid }?.let { tx.setVisibility(it, false) }
            val homeFrame = rotation?.toHome(frame) ?: frame
            val local = if (compositor) homeFrame.pose else anchor?.translated(homeFrame.pose, inverse = true) ?: homeFrame.pose
            app.transitions.motion.finishIcon(motionKey, homeFrame.copy(pose = local), rotation?.toHome(target) ?: target,
                rotation?.homeScreen ?: screen, anchor,
                app.state.value?.durationScale ?: 1f)
            motionKey = Any()
            parked = true
            if (app.transitions.returning === this) app.transitions.returning = null
            applyOnDraw(tx, ready)
            // A rejected launch still needs to finish the original return.
            main.postDelayed(timeout, 1100)
            return true
        }

        private fun applyOnDraw(tx: SurfaceControl.Transaction, ready: (() -> Unit)? = null) {
            if (ready != null) {
                var pending: (() -> Unit)? = ready
                val submit = Runnable {
                    val start = pending
                    pending = null
                    start?.invoke()
                }
                tx.addTransactionCommittedListener(service.mainExecutor) {
                    main.removeCallbacks(submit)
                    submit.run()
                }
                // A hidden or stopped view may never submit its next buffer.
                main.postDelayed(submit, 48L)
            }
            tx.use {
                val view = app.launcherWindow?.get()?.decorView
                if (view?.rootSurfaceControl?.applyTransactionOnDraw(tx) == true) view.invalidate()
                else tx.apply()
            }
        }

        fun finishReturn(syncWithWorkspace: Boolean) {
            if (released || parked || docking || destination != Destination.HOME || transaction == null) return
            if (syncWithWorkspace && statusTarget != null) return
            val tx = SurfaceControl.Transaction()
            stopAnimator(tx)
            releaseFlight(tx)
            leash?.takeIf { it.isValid }?.let { tx.setVisibility(it, false) }
            if (app.transitions.returning === this) app.transitions.returning = null
            if (!syncWithWorkspace) {
                app.transitions.motion.clear(motionKey)
                tx.use { it.apply() }
                complete(Destination.HOME)
                return
            }

            // Retire both leashes on the first frame drawn by the workspace. A new
            // launch can merge into this controller before that frame commits.
            app.transitions.motion.finishReturn(motionKey)
            RecentsNavigation.update(runner, RecentsNavigation.IDLE)
            parked = true
            motionKey = Any()
            val key = motionKey
            applyOnDraw(tx) {
                if (parked && motionKey === key && destination == Destination.HOME) complete(Destination.HOME)
            }
        }

        fun moveWithIcon() {
            if (released || destination != Destination.HOME || statusTarget != null) return
            val animation = flight ?: return
            val target = anchor ?: return
            if (!animation.running) return
            val tx = SurfaceControl.Transaction()
            runCatching {
                if (animation.moveWithIcon(tx, target.movement())) applyOnDraw(tx)
                else tx.close()
            }.onFailure {
                tx.close()
                Log.w(TAG, "Unable to offset the closing task", it)
            }
        }

        fun slide(fraction: Float) {
            if (released || animating) return
            slideFraction = fraction
            stopFollowing()
            if (leash == null) return
            current.set(screen)
            current.offset(fraction * (screen.width() + 9f * density), 0f)
            apply(WindowPose.frame(current, corners, 1f), 0f)
        }

        fun requestSlideTask(request: SlideTask): Boolean {
            if (released || finishing || requestedSlide != null || slideFraction == null || controller == null) return false
            requestedSlide = request
            dragX = 0f
            dragUp = 0f
            controller?.willFinishHome(false)
            main.postDelayed({
                if (requestedSlide === request && !released) {
                    requestedSlide = null
                    finishSlide(true)
                }
            }, 350L)
            return true
        }

        private fun receiveSlide(next: AnimationTarget, requested: SlideTask) {
            requestedSlide = null
            val tx = transaction ?: return
            leash?.takeIf { it.isValid }?.let { tx.setAlpha(it, 0f) }
            releaseFlight()
            app.transitions.motion.clear(motionKey)
            motionKey = Any()
            setupTask(next)
            history = WindowHistory()
            val at = RectF(screen).apply { offset(requested.offset, 0f) }
            val pose = WindowPose.frame(at, corners, 1f)
            history.accept(WindowSample(pose, 1f))
            slideFraction = null
            val x = requested.finger
            if (x == null) {
                destination = Destination.APP
                tx.addTransactionCommittedListener(app.mainExecutor) {
                    requested.ready()
                    if (!released && destination == Destination.APP) complete(Destination.APP)
                }
                apply(pose, 1f)
                if (!released) main.postDelayed(timeout, 500)
            } else {
                val goal = destination
                beginSlideDrag(x)
                move(dragX, dragUp, fingerY)
                requested.ready()
                if (goal != null) release(goal)
            }
        }

        private fun beginSlideDrag(x: Float) {
            inherited = history.snapshot()?.copy(blur = 1f, blurVelocity = 0f)
            slideFraction = null
            downX = x
            destination = null
            resuming = false
            started = SystemClock.uptimeMillis()
        }

        fun takeSlide(x: Float): Boolean {
            if (released || finishing || slideFraction == null) return false
            beginSlideDrag(x)
            return true
        }

        fun finishSlide(toHome: Boolean) {
            if (released) return
            controller?.finish(toHome)
            dispose()
        }

        private fun showDock() {
            if (split != null) return
            if (dock != null || checkedDock || !app.splitScreen.supportsDock || slideFraction != null) return
            val task = runningTask ?: return
            val pkg = packageName ?: return
            checkedDock = true
            if (!task.isFullscreenTask() || task.taskId < 0) return
            val split = runCatching {
                task.javaClass.getField("supportsSplitScreenMultiWindow").getBoolean(task)
            }.getOrDefault(app.splitScreen.available)
            val mini = supportsFreeform(service, pkg)
            if (!split && !mini) return
            dock = WindowDock(split, mini).also {
                it.pose = history.current?.pose
                app.overviewMotion.dock = it
            }
        }

        private fun updateDock() {
            val hints = dock ?: return
            val previous = hints.selected
            val x = downX + dragX - screen.left
            val y = fingerY - screen.top
            hints.track(x, y, screen.width().toFloat(), screen.height().toFloat(), SystemClock.uptimeMillis())
            if (previous != hints.selected && hints.selected != null) {
                app.haptics.play(HomeHaptics.Effect.RECENTS)
            }
        }

        private fun finishInCorner(): Boolean {
            val hints = dock ?: return false
            val chosen = hints.selected ?: return false
            val task = runningTask ?: return false
            val source = following ?: history.snapshot() ?: return false
            val target = app.splitScreen.dock(task, chosen) ?: return false
            val mini = chosen == DockSide.MINI
            if (BuildConfig.DEBUG) Log.d(TAG, "Dock task=$taskId side=$chosen target=${target.bounds} radius=${target.radius}")
            hints.finishing = target
            stopFollowing()
            clearPreview()
            releaseFlight()
            if (mini) bar.change(GestureBar.MINI)
            controller?.willFinishHome(mini)
            RecentsNavigation.update(runner, RecentsNavigation.CLOSE)
            app.wallpaperMotion.animateTo(WallpaperMotion.HOME)
            val finalGoal = if (mini) Destination.HOME else Destination.APP
            destination = finalGoal
            val durationScale = app.state.value?.durationScale ?: 1f
            // Retarget the workspace spring at release. The dock's shade
            // alone cannot drive the full-screen scene filter.
            if (mini) app.transitions.motion.begin(motionKey, source, away = false, durationScale = durationScale)
            val end = WindowPose.frame(target.bounds, target.radius, 1f)
            val spring = SpringMotion(.88, if (mini) .36 else .40)
            val start = source.pose
            val velocity = source.velocity
            val duration = if (mini) .57f else .64f
            val animator = ValueAnimator.ofFloat(0f, duration)
            finishAnimation = animator
            animator.duration = (1000f * duration * durationScale).toLong()
            animator.interpolator = LinearInterpolator()
            animator.addUpdateListener {
                val t = it.animatedValue as Float
                val progress = if (t >= duration) 1f else spring.progress(t)
                val impulse = if (t >= duration) 0f else spring.impulse(t)
                fun value(a: Float, b: Float, v: Float) = a + (b - a) * progress + v * impulse
                val width = value(start.width, end.width, velocity.width).coerceAtLeast(1f)
                val height = value(start.height, end.height, velocity.height).coerceAtLeast(1f)
                val corners = start.cornerRatios.combine(end.cornerRatios, velocity.cornerRatios, ::value)
                val next = WindowPose(value(start.x, end.x, velocity.x), value(start.y, end.y, velocity.y),
                    width, height, height / width, corners, 1f)
                hints.pose = next
                hints.settlement = progress.coerceIn(0f, 1f)
                apply(next, 1f - hints.settlement)
            }
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (finishAnimation === animation) complete(finalGoal)
                }
            })
            animator.start()
            if (!released) main.postDelayed(timeout, animator.duration + 400L)
            return true
        }

        private fun clearDock() {
            if (app.overviewMotion.dock === dock) app.overviewMotion.dock = null
            dock = null
            checkedDock = false
        }

        fun hold() {
            if (released || leash == null || taskId < 0 || destination != null) return
            showDock()
            updateDock()
            val preview = overviewDrag ?: OverviewDrag(taskId, rotation = overviewRotation, ios = iosRecents).also {
                overviewDrag = it
                app.overviewMotion.drag = it
            }
            preview.hold(SystemClock.uptimeMillis() - started)
            move(dragX, dragUp, fingerY)
        }

        fun move(dx: Float, up: Float, y: Float) {
            if (released || animating) return
            dragX = dx
            dragUp = up
            fingerY = y
            if (requestedSlide != null) return
            slideFraction = null
            if (leash == null) return
            if (up > screen.height() * .045f) bar.change(GestureBar.DRAG)
            if (up > screen.height() * .40f) showDock()
            if (up < 48f * density) clearDock()
            updateDock()
            val fraction = (up / screen.height()).coerceIn(0f, 1f)
            val scale = when {
                iosRecents -> iosGestureCardScale(fraction, fromHome = false)
                tablet -> padSwipeTaskScale(fraction)
                else -> swipeTaskScale(fraction)
            }
            val width = screen.width() * scale
            val mini = dock?.selected == DockSide.MINI
            val height = screen.height() * scale * if (mini) .8f else 1f
            val left = downX + dx - (downX - screen.left) * scale
            val bottom = if (iosRecents && !mini) {
                screen.top + screen.height() * iosGestureCardCenter(fraction, fromHome = false) + height * .5f
            } else screen.bottom - screen.height() * fraction * if (tablet) 1f else .85f
            val resolution = overviewDrag?.neighborOpacity ?: 0f
            val rounding = when {
                mini -> WindowCorners(corners.topLeft * scale)
                resolution <= 0f -> corners * scale
                else -> {
                    corners.map { (it + (taskRadius - it) * resolution) * scale }
                }
            }
            dragTarget = WindowPose.frame(RectF(left, bottom - height, left + width, bottom), rounding, 1f)
            val now = System.nanoTime()
            lastMove = now
            if (following == null) {
                following = inherited ?: WindowSample(WindowPose.frame(RectF(screen), corners, 1f), 1f)
                inherited = null
                val first = requireNotNull(following)
                app.transitions.motion.begin(motionKey, first, true, app.state.value?.durationScale ?: 1f)
                drawDrag(first)
            }
            if (frameTime == 0L && !released) {
                frameTime = now
                choreographer.postFrameCallback(dragFrame)
            }
            app.wallpaperMotion.animateTo(WallpaperMotion.APP + .4f * (fraction * 2f).coerceAtMost(1f), following = true)
        }

        private val choreographer = Choreographer.getInstance()
        private val dragFrame = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val previous = following ?: return
                val target = dragTarget ?: return
                val seconds = (frameTimeNanos - frameTime) / 1_000_000_000f
                val settled = frameTimeNanos - lastMove >= 240_000_000L
                val next = if (settled) WindowSample(target, 1f) else dragSpring.follow(seconds, previous, target)
                following = next
                frameTime = if (settled) 0L else maxOf(frameTimeNanos, frameTime)
                drawDrag(next)
                if (frameTime != 0L && !released) choreographer.postFrameCallback(this)
            }
        }

        private fun drawDrag(sample: WindowSample) {
            val pose = sample.pose
            pose.writeBounds(current)
            val elapsed = SystemClock.uptimeMillis() - started
            if (dragUp > screen.height() * .065f && taskId >= 0 && elapsed > 65L && overviewDrag == null) {
                overviewDrag = OverviewDrag(taskId, rotation = overviewRotation, ios = iosRecents).also { app.overviewMotion.drag = it }
            }
            overviewDrag?.let {
                it.fraction = (dragUp / screen.height()).coerceIn(0f, 1f)
                it.update(current, screen, elapsed)
            }
            dock?.pose = pose
            apply(pose, sample.blur)
        }

        private fun stopFollowing(): WindowSample? {
            if (frameTime != 0L) choreographer.removeFrameCallback(dragFrame)
            frameTime = 0L
            dragTarget = null
            val sample = following
            following = null
            return sample
        }

        fun release(goal: Destination): Boolean {
            if (released || finishing || destination != null) return false
            if (requestedSlide != null) {
                destination = goal
                return true
            }
            val confirmed = iosRecents && goal == Destination.OVERVIEW && overviewDrag?.held == true
            if (goal != Destination.APP && !confirmed) {
                updateDock()
                if (finishInCorner()) return true
            }
            clearDock()
            destination = goal
            if (leash != null) settle()
            return true
        }

        fun resumeDrag(nextX: Float): Boolean {
            if (released || finishing || docking || !animating || statusTarget != null || destination != Destination.APP) return false
            val sample = history.snapshot() ?: return false
            stopAnimator()
            inherited = sample
            RecentsNavigation.update(runner, RecentsNavigation.DRAG)
            app.transitions.motion.endContinuations()
            if (fromTask) {
                fromTask = false
                app.overviewMotion.close(animateWallpaper = false)
            }
            if (BuildConfig.DEBUG) Log.d(TAG, "Drag takeover task=$taskId width=${sample.pose.width}")
            downX = nextX
            started = SystemClock.uptimeMillis()
            destination = null
            resuming = false
            return true
        }

        fun acceptsLauncherInput() = !released && !docking && slideFraction == null &&
            (destination == Destination.HOME || destination == Destination.OVERVIEW)

        override fun targetAt(x: Float, y: Float): HomeTransitions.IconTarget? {
            if (released || docking || destination != Destination.HOME || statusTarget != null) return null
            val target = anchor ?: return null
            val delta = target.movement()
            val rect = target.bounds
            val side = minOf(rect.width(), rect.height())
            val px = x - delta.x
            val py = y - delta.y
            val insideCell = px >= rect.left - side * .18f && px <= rect.right + side * .18f &&
                py >= rect.top - side * .2f && py <= rect.bottom + side * .4f
            val pose = history.current?.pose?.let { rotation?.toHome(it) ?: it }
            val movingIcon = pose != null && pose.alpha < .35f && pose.width <= side * 2.2f &&
                kotlin.math.abs(px - pose.x) < pose.width * .5f && kotlin.math.abs(py - pose.y) < pose.height * .5f
            return target.takeIf { insideCell || movingIcon }
        }

        override fun launch(component: ComponentName, userId: Int): Boolean {
            if (released || finishing || destination != Destination.HOME || !animating) return false
            val task = runningTask
            val sameActivity = component == origin || component == task?.baseIntent?.component ||
                component == task?.origActivity || component == task?.topActivity
            val sameIcon = component.packageName == packageName && anchor != null &&
                app.catalog.value.entries.count { it.userId == userId && it.packageName == packageName } == 1
            if ((!sameActivity && !sameIcon) || userId != originUser || statusTarget != null) {
                if (statusTarget != null) complete(Destination.HOME)
                return false
            }
            if (anchor?.widget != null) return false
            return reopen()
        }

        override fun reopenWidget(id: Long): Boolean {
            if (released || finishing || destination != Destination.HOME || !animating ||
                anchor?.widget?.itemId != id || statusTarget != null) return false
            return reopen()
        }

        private fun reopen(): Boolean {
            if (BuildConfig.DEBUG) Log.d(TAG, "Reopening closing task $taskId")
            stopAnimator()
            resuming = true
            destination = Destination.APP
            app.transitions.returning = null
            settle()
            return true
        }

        private fun settle(carried: WindowSample? = null) {
            val goal = destination ?: return
            if (goal == Destination.OVERVIEW) divider.clearNow() else divider.animate(goal == Destination.APP)
            val home = goal == Destination.HOME
            clearDock()
            if (home) {
                val group = split
                anchor = if (group != null) group.destination(app.transitions)
                    else app.transitions.iconTarget(taskId, packageName, originUser, runningTask?.baseIntent?.component ?: origin)
                icon = anchor?.bounds
                if (icon == null) releaseFlight()
            }
            RecentsNavigation.update(runner,
                if (goal == Destination.APP) RecentsNavigation.OPEN else RecentsNavigation.CLOSE)
            if (home) {
                app.transitions.returning = this
                if (overviewDrag?.neighborOpacity == 0f) clearPreview()
            }
            if (!remote || inherited != null) {
                when (goal) {
                    Destination.HOME -> bar.change(GestureBar.HOME)
                    Destination.APP -> bar.change(GestureBar.APP)
                    Destination.OVERVIEW -> {
                        bar.change(GestureBar.OVERVIEW)
                        bar.change(GestureBar.CARDS)
                    }
                }
            }
            if (goal != Destination.APP) {
                controller?.willFinishHome(true)
                controller?.enableInput()
            } else if (resuming) controller?.willFinishHome(false)
            app.wallpaperMotion.animateTo(when (goal) {
                Destination.HOME -> WallpaperMotion.HOME
                Destination.APP -> WallpaperMotion.APP
                Destination.OVERVIEW -> WallpaperMotion.OVERVIEW
            })
            if (home) statusTarget = app.systemUi.beginReturn(packageName, screen)
            if (goal == Destination.OVERVIEW) {
                app.systemUi.showRecent(packageName)
                releaseFlight()
                app.transitions.motion.endContinuations()
            }
            val to = when (goal) {
                Destination.APP -> RectF(screen)
                Destination.HOME -> (statusTarget?.bounds ?: icon)?.let(::RectF)
                    ?: RectF().also { noSourcePose(screen, corners).writeBounds(it) }
                Destination.OVERVIEW -> {
                    val preview = overviewDrag ?: OverviewDrag(taskId, keyTasks, overviewRotation, iosRecents).also {
                        it.update(current, screen, SystemClock.uptimeMillis() - started)
                        overviewDrag = it
                        app.overviewMotion.drag = it
                    }
                    val target = app.overviewMotion.destination(preview, side?.recentsBounds() ?: screen)
                    app.overviewMotion.show(preview)
                    target
                }
            }
            val island = statusTarget?.island == true
            val relativeHeight = if (home && statusTarget == null) rotation?.homeScreen?.height() ?: screen.height() else screen.height()
            val curve = app.state.value?.animationCurve ?: com.miui.home.model.AnimationCurveConfig.Default
            val spring = TransitionMotion(!home, to.centerY() / relativeHeight,
                overview = goal == Destination.OVERVIEW, island = island,
                ios = iosRecents && (goal == Destination.OVERVIEW || fromTask), fromTask = fromTask, curve = curve)
            val speed = app.state.value?.durationScale ?: 1f
            val source = carried ?: stopFollowing() ?: history.snapshot() ?: WindowSample(WindowPose.frame(current, corners, 1f), 1f)
            fun target(): WindowPose {
                if (home && icon == null && statusTarget == null) {
                    val fallback = noSourcePose(rotation?.homeScreen ?: screen, corners)
                    return rotation?.toDisplay(fallback) ?: fallback
                }
                val fraction = if (statusTarget == null) anchor?.widget?.rounding ?: ICON_ROUNDING else .5f
                val corner = when (goal) {
                    Destination.HOME -> WindowCorners(
                        if (island && elementRadius > 0f) elementRadius else minOf(to.width(), to.height()) * fraction
                    )
                    Destination.APP -> corners
                    Destination.OVERVIEW -> WindowCorners(app.cardRadius(taskRadius, to.width() / screen.width()))
                }
                val pose = WindowPose.frame(to, corner, if (home) 0f else 1f)
                return if (home && statusTarget == null) rotation?.toDisplay(pose) ?: pose else pose
            }
            val end = target()
            lastTarget = end
            app.transitions.motion.begin(motionKey, source, !home, speed, fromTask, goal == Destination.OVERVIEW)
            if (runSurfaceAnimation(source, end, goal, spring, speed)) {
                clearPreview()
                return
            }
            val animator = ValueAnimator.ofFloat(0f, spring.duration)
            finishAnimation = animator
            animator.interpolator = LinearInterpolator()
            animator.duration = (spring.duration * speed * 1000).toLong()
            val status = statusTarget
            val surface = leash
            if (status?.island == true && surface != null) {
                status.exchange = IslandTransition(app, status, screen, surface, element, animator, ::apply) { toHome ->
                    complete(if (toHome) Destination.HOME else Destination.APP)
                }
            }
            val settleVelocity = if (goal == Destination.OVERVIEW) {
                val widthDelta = end.width - source.pose.width
                val heightDelta = end.height - source.pose.height
                when {
                    kotlin.math.abs(widthDelta) > 1f -> (source.velocity.width / widthDelta * speed).coerceIn(-4f, 6f)
                    kotlin.math.abs(heightDelta) > 1f -> (source.velocity.height / heightDelta * speed).coerceIn(-4f, 6f)
                    else -> 0f
                }
            } else 0f
            animator.addUpdateListener {
                val t = it.animatedValue as Float
                val destination = if (status != null) {
                    to.set(status.bounds)
                    target()
                } else end
                val base = spring.travel(t, source, destination, speed)
                val pose = if (home && status == null) anchor?.translated(base, rotation = rotation) ?: base else base
                if (goal == Destination.OVERVIEW) overviewDrag?.settling = spring.overviewSettle(t, settleVelocity)
                else if (t < .095f) overviewDrag?.retreat(1f - t / .095f)
                else clearPreview()
                apply(pose, spring.shade(t, source))
            }
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (finishAnimation !== animation) return
                    if (island && goal == Destination.HOME) {
                        // Let SystemUI replace its temporary element with the live
                        // island before Shell dismantles the transition root.
                        app.systemUi.finishReturn(status)
                        main.postDelayed({
                            if (finishAnimation === animation && destination == goal) complete(goal)
                        }, 150L)
                    } else if (goal == Destination.HOME && rotatingIcon != null) {
                        finishReturn(syncWithWorkspace = true)
                    } else complete(goal)
                }
            })
            animator.start()
            if (!released) main.postDelayed(timeout, animator.duration + 500)
        }

        private fun runSurfaceAnimation(
            source: WindowSample,
            end: WindowPose,
            goal: Destination,
            spring: TransitionMotion,
            speed: Float,
        ): Boolean {
            // SfAnimDelegate.canUseSfMode uses the local driver for rotation.
            if (split != null || statusTarget != null || fromTask || goal == Destination.OVERVIEW) return false
            val window = leash ?: return false
            val home = desktop ?: return false
            val pkg = packageName ?: return false
            val bounds = icon ?: return false
            val tx = transaction ?: return false
            if (rotation != null) {
                if (rotatingIcon == null) rotatingIcon = IconSurface.create(app, pkg, home, bounds, tx, anchor)
                return false
            }
            val animation = flight ?: SurfaceAnimation.create(app, pkg, window, home, bounds, tx, anchor) ?: return false
            flight = animation
            val item = anchor
            val id = taskId
            val key = motionKey
            val history = history
            val startNanos = System.nanoTime()
            fun record(sample: WindowSample) {
                val seconds = (System.nanoTime() - startNanos) / 1_000_000_000f / speed
                val blur = spring.shade(seconds, source)
                history.accept(sample.copy(blur = blur))
                // Size can settle before the position spring overshoots. Keep
                // one owner until the final SF callback, including its badge.
                app.transitions.motion.window(key, id, pkg, sample.pose, blur,
                    surfaceIcon = true, target = item)
            }
            return runCatching {
                for (wall in wallpapers) if (wall.isValid) tx.setVisibility(wall, true).setAlpha(wall, 1f)
                tx.setVisibility(home, true).setAlpha(home, 1f)
                record(source)
                animation.start(tx, source, end, goal == Destination.APP, speed, ::record) {
                    if (flight === animation && motionKey === key) {
                        if (goal == Destination.HOME) finishReturn(syncWithWorkspace = true) else complete(goal)
                    }
                }
                main.postDelayed(timeout, (spring.duration * 1000 * speed).toLong() + 650)
                true
            }.getOrElse {
                Log.w(TAG, "Falling back to window springs", it)
                releaseFlight()
                false
            }
        }

        private fun releaseFlight(tx: SurfaceControl.Transaction? = transaction) {
            if (tx == null) return
            rotatingIcon?.release(tx)
            rotatingIcon = null
            flight?.release(tx)
            flight = null
        }

        private fun complete(goal: Destination) {
            if (released || finishing) return
            val control = controller
            val toHome = goal != Destination.APP
            if (control != null && side != null && !docking && control.finishSplit(taskId, toHome)) {
                dispose()
                return
            }
            if (control != null && app.splitScreen.supportsDock && !docking) {
                val seen = lastMergeId
                finishing = true
                main.removeCallbacks(timeout)
                val sent = control.finishAfterMerge(toHome, seen) { accepted ->
                    if (released || !finishing || seen != lastMergeId) return@finishAfterMerge
                    if (accepted) dispose()
                    // A rejected finish is followed by onTasksAppeared, which owns the next animation.
                }
                if (sent) {
                    main.postDelayed({
                        if (!released && finishing && lastMergeId == seen) {
                            control.finish(toHome)
                            dispose()
                        }
                    }, 450L)
                    return
                }
                finishing = false
            }
            val finished = control?.finish(toHome) == true
            dispose()
            if (!finished) fallback(goal)
        }

        private fun apply(pose: WindowPose, shade: Float) {
            val tx = transaction ?: return
            val exchange = statusTarget?.exchange
            val target = (exchange?.appSurface ?: leash)?.takeIf { it.isValid } ?: return
            pose.writeBounds(current)
            val alpha = pose.alpha
            val blur = shade.coerceIn(0f, 1f)
            history.record(pose, blur)
            exchange?.sample(current, pose.radius, alpha)
            runCatching {
                for (wall in wallpapers) {
                    if (wall.isValid) tx.setVisibility(wall, true).setAlpha(wall, 1f)
                }
                desktop?.takeIf { it.isValid }?.let { home ->
                    tx.setVisibility(home, true).setAlpha(home, 1f)
                    if (slideFraction == null) {
                        val animateIcon = !docking && !fromTask && statusTarget == null && icon != null &&
                            (destination == Destination.HOME || resuming || alpha < 1f)
                        val iconPose = if (animateIcon) rotation?.toHome(pose) ?: pose else pose
                        app.transitions.motion.window(motionKey, taskId, if (animateIcon) packageName else null, iconPose,
                            blur, fromTask, surfaceIcon = flight != null || rotatingIcon != null, target = anchor)
                    }
                }
                rotation?.let { rotatingIcon?.rotate(tx, pose, it) }
                val iconLayer = flight
                if (iconLayer != null) iconLayer.drag(tx, pose)
                val islandLayer = (exchange?.elementSurface ?: element)?.takeIf { it.isValid }
                val opacity = when {
                    exchange != null && islandLayer == null -> 1f
                    iconLayer != null || rotation != null && !fromTask && icon != null && !docking &&
                        statusTarget == null && desktop?.isValid == true -> windowOpacity(alpha)
                    else -> alpha
                }
                val group = split
                if (group != null) {
                    group.place(tx, pose.copy(alpha = opacity))
                } else {
                    geometry?.place(tx, target, pose.copy(alpha = opacity), centered = dock?.selected == DockSide.MINI)
                    tx.setVisibility(target, true)
                }
                if (islandLayer != null) {
                    // The element is a full-size window supplied by SystemUI.
                    // It travels beneath the app, with the very same crop and
                    // transform. Only the foreground application fades away.
                    val show = exchange != null || destination == null && dock?.selected == null
                    tx.setVisibility(islandLayer, show)
                    if (show) {
                        desktop?.takeIf { it.isValid }?.let { tx.setLayer(it, 2) }
                        tx.setLayer(islandLayer, 3).setLayer(target, 4)
                        geometry?.place(tx, islandLayer, pose.copy(alpha = 1f))
                    }
                }
                tx.apply()
            }.onFailure { Log.w(TAG, "App surface invalidated", it); cancel() }
        }

        fun cancel() {
            if (released) return
            if (finishing) return dispose()
            if (docking) {
                complete(requireNotNull(destination))
                return
            }
            if (controller != null) app.wallpaperMotion.animateTo(WallpaperMotion.APP)
            controller?.finish(false)
            dispose()
        }

        private fun clearPreview() {
            val preview = overviewDrag ?: return
            if (app.overviewMotion.drag === preview) app.overviewMotion.drag = null
            overviewDrag = null
        }

        private fun stopAnimator(tx: SurfaceControl.Transaction? = transaction) {
            main.removeCallbacks(timeout)
            tx?.let { flight?.stop(it) }
            finishAnimation?.removeAllListeners()
            finishAnimation?.removeAllUpdateListeners()
            finishAnimation?.cancel()
            finishAnimation = null
        }

        private fun dispose() {
            if (released) return
            released = true
            requestedSlide?.ready?.invoke()
            requestedSlide = null
            stopFollowing()
            clearPreview()
            if (docking && destination == Destination.HOME) app.transitions.motion.finishReturn(motionKey)
            else app.transitions.motion.clear(motionKey)
            app.systemUi.finishReturn(statusTarget)
            app.transitions.endRecents(runner)
            if (runner.owner === this) runner.owner = null
            if (app.transitions.returning === this) app.transitions.returning = null
            if (session === this) {
                if (!docking && (destination == Destination.HOME || destination == Destination.OVERVIEW)) {
                    lastReturn = SystemClock.uptimeMillis()
                }
                session = null
                RecentsNavigation.update(runner, RecentsNavigation.IDLE)
            }
            clearDock()
            stopAnimator()
            transaction?.let { tx ->
                releaseFlight()
                divider.finish(tx)
                tx.apply()
                tx.close()
            }
            transaction = null
            targets.forEach(AnimationTarget::release)
            targets.clear()
            wallpapers = emptyList()
            element = null
            leash = null
            split = null
            desktop = null
            controller = null
        }

    }

    private companion object {
        const val TAG = "HomeSwipe"
        val barSupported by lazy { runCatching { Class.forName("android.view.IBarFollowAnimationRunner") }.isSuccess }
        const val START_RECENTS = 6
        const val START_RECENTS_HYPER = 9
    }
}
