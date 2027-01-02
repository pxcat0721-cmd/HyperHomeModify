package com.miui.home.recents

import android.app.Service
import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import com.miui.home.home
import java.lang.reflect.Proxy

internal fun listenToMotion(context: Context, channel: Any, receive: (MotionEvent) -> Boolean): Any {
    val type = Class.forName("android.view.BatchedInputEventReceiver\$SimpleBatchedInputEventReceiver")
    val listener = Class.forName(type.name + "\$InputEventListener")
    val handler = Proxy.newProxyInstance(context.classLoader, arrayOf(listener)) { proxy, method, arguments ->
        when (method.name) {
            "onInputEvent" -> (arguments?.firstOrNull() as? MotionEvent)?.let(receive) ?: false
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === arguments?.firstOrNull()
            "toString" -> "HomeGestureListener"
            else -> null
        }
    }
    return type.getConstructor(Class.forName("android.view.InputChannel"), Looper::class.java,
        Choreographer::class.java, listener).newInstance(channel, Looper.getMainLooper(),
        Choreographer.getInstance(), handler)
}

/** During a transient recents launch WM routes Home touches through this channel. */
internal class RecentsInput(private val service: Service, private val accepting: () -> Boolean) {
    private val token = Binder()
    private var manager: Any? = null
    private var receiver: Any? = null
    private var sequence = false

    fun register() {
        if (receiver != null) return
        runCatching {
            val wm = Class.forName("android.view.WindowManagerGlobal")
                .getMethod("getWindowManagerService").invoke(null) ?: return
            val name = "recents_animation_input_consumer"
            val create = wm.javaClass.methods.first {
                it.name == "createInputConsumer" && it.parameterCount in 3..4
            }
            val channel = if (create.parameterCount == 3) {
                create.invoke(wm, token, name, 0)
            } else {
                Class.forName("android.view.InputChannel").getConstructor().newInstance().also {
                    create.invoke(wm, token, name, 0, it)
                }
            } ?: return
            manager = wm
            receiver = listenToMotion(service, channel, ::dispatch)
        }.onFailure {
            release()
            Log.w("HomeSwipe", "Recents input channel unavailable", it)
        }
    }

    private fun dispatch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            sequence = accepting() && service.home.visible.value
        }
        if (!sequence) return false
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            sequence = false
        }
        val decor = service.home.launcherWindow?.get()?.decorView ?: return false
        if (!decor.isAttachedToWindow || !decor.isShown) return false
        val copy = MotionEvent.obtain(event)
        return try {
            decor.dispatchTouchEvent(copy)
        } finally {
            copy.recycle()
        }
    }

    fun release() {
        sequence = false
        val wm = manager
        manager = null
        if (wm != null) runCatching {
            wm.javaClass.getMethod("destroyInputConsumer", IBinder::class.java, Integer.TYPE).invoke(wm, token, 0)
        }.onFailure { Log.d("HomeSwipe", "Recents input channel already closed") }
        val attached = receiver
        receiver = null
        if (attached != null) runCatching { attached.javaClass.getMethod("dispose").invoke(attached) }
            .onFailure { Log.d("HomeSwipe", "Recents input receiver already closed") }
    }
}
