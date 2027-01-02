package com.miui.home.recents

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Rect
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.miui.home.R
import com.miui.sidebar.ISidebarAnimCallback
import com.miui.sidebar.ISidebarOverlay
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/** Security Center supplies the sidebar window and the active-app eligibility policy. */
internal class SidebarOverlay(private val service: Service) : ServiceConnection {
    private val main = Handler(Looper.getMainLooper())
    private var remote: ISidebarOverlay? = null
    private var bound = false
    @Volatile private var visible = false
    private val pendingOpen = AtomicReference<(() -> Unit)?>(null)
    private val callback = object : ISidebarAnimCallback.Stub() {
        override fun onAnimStarted(animation: Int) {
            visible = animation == 0
            if (animation == 0) {
                val notify = pendingOpen.getAndSet(null) ?: return
                main.post(notify)
            }
        }
    }

    fun connect(enabled: Boolean) {
        if (enabled == bound) return
        if (!enabled) {
            remote = null
            visible = false
            pendingOpen.set(null)
            service.unbindService(this)
            bound = false
            return
        }
        val request = Intent(ACTION).setComponent(COMPONENT)
        bound = runCatching { service.bindService(request, this, Context.BIND_AUTO_CREATE) }
            .onFailure { Log.w(TAG, "Sidebar service unavailable", it) }.getOrDefault(false)
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (!bound || name != COMPONENT) return
        runCatching {
            if (binder.interfaceDescriptor != ISidebarOverlay.DESCRIPTOR) return
            val overlay = ISidebarOverlay.Stub.asInterface(binder)
            overlay.registerAnimCallback(callback)
            remote = overlay
            visible = overlay.isSidebarShowing
        }.onFailure { Log.w(TAG, "Sidebar connection failed", it) }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        remote = null
        visible = false
        pendingOpen.set(null)
    }

    override fun onBindingDied(name: ComponentName) {
        if (!bound) return
        connect(false)
        connect(true)
    }

    fun canShow(): Boolean {
        val overlay = remote ?: return false
        return runCatching { !overlay.isSidebarShowing && overlay.canShowSidebar() }.getOrDefault(false)
    }

    fun show(
        right: Boolean,
        centerY: Float,
        displayWidth: Int,
        displayHeight: Int,
        anchor: Rect? = null,
        radiusPx: Int? = null,
        onAnimStarted: (() -> Unit)? = null,
    ): Boolean {
        val overlay = remote ?: return false
        return runCatching {
            if (overlay.isSidebarShowing || !overlay.canShowSidebar()) return false
            val density = service.resources.displayMetrics.density
            val width = (anchor?.width() ?: (24f * density).roundToInt()).coerceAtLeast(1)
            val height = (anchor?.height() ?: (53f * density).roundToInt()).coerceAtLeast(1)
            val maxLeft = (displayWidth - width).coerceAtLeast(0)
            val maxTop = (displayHeight - height).coerceAtLeast(0)
            val left = (anchor?.left ?: if (right) displayWidth - width else 0).coerceIn(0, maxLeft)
            val top = (anchor?.top ?: (centerY.roundToInt() - height / 2)).coerceIn(0, maxTop)
            val radius = (radiusPx ?: (8f * density).roundToInt()).coerceIn(0, minOf(width, height) / 2)
            pendingOpen.set(onAnimStarted)
            overlay.showSidebar(left, top, width, height, radius)
            visible = true
            true
        }.onFailure {
            pendingOpen.set(null)
            Log.w(TAG, "Cannot display sidebar", it)
        }.getOrDefault(false)
    }

    fun hide(back: Boolean): Boolean {
        if (!visible) return false
        visible = false
        val overlay = remote ?: return false
        return runCatching {
            if (!overlay.isSidebarShowing) return false
            overlay.hideSidebarWithAnim(if (back) 1 else 0)
            true
        }.getOrDefault(false)
    }

    companion object {
        const val ID = "SecurityCenterGlobalDock"
        private const val TAG = "HomeSidebar"
        private const val ACTION = "com.miui.gamebooster.service.DockWindowService"
        private val COMPONENT = ComponentName("com.miui.securitycenter", "com.miui.gamebooster.service.DockWindowManagerService")

        fun action(context: Context): NavAction? = runCatching {
            val info = context.packageManager.getServiceInfo(COMPONENT, 0)
            if (!info.exported || !info.enabled) return null
            NavAction(ID, context.getString(R.string.nav_sidebar), NavTrigger.EDGE_HOLD, COMPONENT, ACTION, emptyMap())
        }.getOrNull()
    }
}
