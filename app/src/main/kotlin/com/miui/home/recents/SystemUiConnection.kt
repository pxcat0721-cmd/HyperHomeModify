package com.miui.home.recents

import android.graphics.Rect
import android.os.Build
import android.os.Process
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import com.android.systemui.shared.recents.ISystemUiProxy
import com.miui.home.HomeApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal class StatusTarget(
    val packageName: String,
    val userId: Int,
    val island: Boolean,
    @Volatile var bounds: Rect,
) {
    var exchange: IslandTransition? = null
    var reopening = false
}

class SystemUiConnection(private val app: HomeApplication) {
    @Volatile private var focused: StatusTarget? = null
    @Volatile private var island: StatusTarget? = null
    @Volatile private var active: StatusTarget? = null
    @Volatile private var remote: ISystemUiProxy? = null
    @Volatile private var miui: IBinder? = null
    @Volatile private var descriptor: String? = null
    private var listeners: Job? = null
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val gestureLine = MutableStateFlow(0f)
    private val modern = Build.VERSION.SDK_INT >= 37

    fun connect(params: Bundle?) {
        disconnect()
        val binder = params?.getBinder(ISystemUiProxy.DESCRIPTOR) ?: params?.getBinder("extra_sysui_proxy")
        remote = ISystemUiProxy.Stub.asInterface(binder)
        val vendor = params?.getBinder("com.miui.systemui.shared.recents.IMiuiSystemUiProxy")
            ?: params?.getBinder("extra_miui_sysui_proxy")
        miui = vendor
        descriptor = runCatching { vendor?.interfaceDescriptor }.getOrNull()
        Log.i(TAG, "Connected to SystemUI, proxy=${binder != null} vendor=${vendor != null}")
        listeners = app.scope.launch(io) {
            if (vendor != null) launch {
                gestureLine.collect { value -> callMiui(4) { writeFloat(value) } }
            }
            app.overview.collect { visible ->
                send {
                    when {
                        !modern && visible -> onOverviewShown(app.visible.value)
                        modern && visible -> onOverviewShownOnDisplay(Display.DEFAULT_DISPLAY)
                        modern -> onOverviewHiddenOnDisplay(Display.DEFAULT_DISPLAY)
                    }
                }
            }
        }
    }

    fun disconnect() {
        listeners?.cancel()
        listeners = null
        remote = null
        miui = null
        descriptor = null
        gestureLine.value = 0f
        active?.exchange?.stop()
        active = null
        focused = null
        island = null
    }

    fun updateFocus(pkg: String?, bounds: Rect?) {
        focused = target(pkg, bounds, false)
    }

    fun updateIsland(pkg: String?, bounds: Rect?) {
        island = target(pkg, bounds, true)
    }

    private fun target(pkg: String?, bounds: Rect?, dynamic: Boolean): StatusTarget? {
        if (pkg.isNullOrBlank() || bounds == null || bounds.isEmpty) return null
        val current = active
        if (current != null && current.island == dynamic && current.packageName == pkg) {
            current.bounds = Rect(bounds)
            return current
        }
        val user = (app.catalog.value.first(pkg)?.info?.applicationInfo?.uid ?: Process.myUid()) / 100000
        return StatusTarget(pkg, user, dynamic, Rect(bounds))
    }

    internal fun beginReturn(pkg: String?, screen: Rect): StatusTarget? {
        val target = island?.takeIf { it.packageName == pkg } ?: focused?.takeIf { it.packageName == pkg } ?: return null
        if (!Rect.intersects(target.bounds, screen)) return null
        active?.let(::finishReturn)
        target.reopening = false
        active = target
        app.scope.launch(io) {
            if (target.island) {
                callMiui(59) {}
                callMiui(62) { writeString(target.packageName); writeInt(target.userId) }
            } else {
                callMiui(55) {}
                callMiui(59) {}
            }
        }
        return target
    }

    internal fun finishReturn(target: StatusTarget?) {
        if (target == null) return
        target.exchange?.stop()
        target.exchange = null
        if (active !== target) return
        active = null
        if (target === island) island = null
        app.scope.launch(io) {
            if (target.island) {
                callMiui(60) {}
                callMiui(if (target.reopening) 66 else 63) { writeString(target.packageName); writeInt(target.userId) }
                callMiui(64) { writeBoolean(target.reopening); writeString(target.packageName); writeInt(target.userId) }
            } else {
                callMiui(60) {}
                callMiui(56) {}
            }
        }
    }

    internal fun shareIslandWindow(target: StatusTarget, frame: IslandFrame, failed: () -> Unit) {
        app.scope.launch(io) {
            if (target !== active) return@launch
            val accepted = callMiui(61) {
                frame.write(this)
                writeInt(target.userId)
            }
            if (!accepted) app.mainExecutor.execute(failed)
        }
    }

    internal fun beginIslandOpen(target: StatusTarget) {
        target.reopening = true
        app.scope.launch(io) {
            callMiui(65) { writeString(target.packageName); writeInt(target.userId) }
        }
    }

    internal fun beginIslandOpen(pkg: String, userId: Int, bounds: Rect): StatusTarget {
        active?.let(::finishReturn)
        val target = StatusTarget(pkg, userId, true, Rect(bounds)).apply { reopening = true }
        active = target
        app.scope.launch(io) {
            callMiui(65) { writeString(target.packageName); writeInt(target.userId) }
        }
        return target
    }

    internal fun interruptIslandClose() {
        app.mainExecutor.execute { active?.exchange?.yieldToSystemUi() }
    }

    internal fun resumeIslandWindow(frame: IslandFrame) {
        app.mainExecutor.execute {
            val current = active
            if (current?.exchange?.reopen(frame) == true) return@execute
            frame.release()
            val pkg = frame.packageName
            if (pkg.isBlank()) return@execute
            val user = current?.takeIf { it.packageName == pkg }?.userId
                ?: (app.catalog.value.first(pkg)?.info?.applicationInfo?.uid ?: Process.myUid()) / 100000
            continueLaunch(pkg, user)
        }
    }

    internal fun finishIslandInterrupt(toHome: Boolean) {
        app.mainExecutor.execute {
            active?.exchange?.settle(toHome)
            if (!toHome) island = null
        }
    }

    fun finishStatusAnimation(dynamic: Boolean) {
        val current = active ?: return
        if (current.island != dynamic) return
        app.mainExecutor.execute {
            current.exchange?.finishNow() ?: app.transitions.finishStatusAnimation(current)
        }
    }

    fun continueLaunch(pkg: String?, userId: Int? = null) {
        val name = pkg ?: focused?.packageName ?: return
        val current = active
        if (current != null && current.packageName == name) finishStatusAnimation(current.island)
        app.scope.launch(io) {
            if (userId == null) callMiui(58) {}
            else callMiui(69) { writeString(name); writeInt(userId) }
        }
    }

    fun showRecent(pkg: String?) {
        val target = island?.takeIf { it.packageName == pkg } ?: return
        island = null
        app.scope.launch(io) {
            callMiui(67) { writeString(target.packageName); writeInt(target.userId) }
        }
    }

    fun dispatchShade(event: MotionEvent): Boolean = send { onStatusBarMotionEvent(event) }

    fun dispatchBack(key: KeyEvent) {
        send {
            if (!modern) onBackEvent(key)
            else if (key.action == KeyEvent.ACTION_UP) onKeyEventOnDisplay(key.keyCode, Display.DEFAULT_DISPLAY)
        }
    }

    fun setGestureProgress(progress: Float) {
        val eased = 1f - (progress * 1.5f).coerceIn(0f, 1f)
        gestureLine.value = 1f - eased * eased
    }

    fun assistantProgress(value: Float) = send { onAssistantProgress(value.coerceIn(0f, 1f)) }

    fun launchAssistant(type: Int, fromCorner: Boolean = false) {
        app.scope.launch(io) {
            if (fromCorner && !callMiui(5) {} && modern) send { onAssistantGestureCompletion(0f) }
            val extras = Bundle().apply {
                putInt("invocation_type", type)
                if (fromCorner) putInt("triggered_by", 83)
            }
            send { startAssistant(extras) }
        }
    }

    private inline fun send(action: ISystemUiProxy.() -> Unit): Boolean {
        val service = remote ?: return false
        return try {
            service.action()
            true
        } catch (_: RemoteException) {
            if (remote === service) remote = null
            false
        }
    }

    // Xiaomi's extension uses synchronous transactions. Keep them off the input thread.
    private inline fun callMiui(code: Int, fill: Parcel.() -> Unit): Boolean {
        val service = miui ?: return false
        val name = descriptor ?: return false
        val data = Parcel.obtain(service)
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(name)
            data.fill()
            if (!service.transact(code, data, reply, 0)) return false
            reply.readException()
            true
        } catch (error: Exception) {
            Log.w(TAG, "SystemUI extension call $code failed", error)
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private companion object {
        const val TAG = "HomeQuickstep"
    }
}
