package com.miui.home.benchmark

import android.content.Context
import android.hardware.input.InputManager
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import com.miui.home.recents.listenToMotion

// The injector and remote-control tools may share the virtual touchscreen ID.
// Keep the input source, pressure, coordinates and pointer IDs identical to a normal swipe.
internal const val REPLAY_AXIS = MotionEvent.AXIS_GENERIC_16
internal const val REPLAY_MARK = .71875f

/** Observe the test display only while the app is running a benchmark. */
internal class TouchPause(context: Context, pause: () -> Boolean) : AutoCloseable {
    private val input = requireNotNull(context.getSystemService(InputManager::class.java))
    private val monitor = requireNotNull(input.javaClass
        .getMethod("monitorGestureInput", String::class.java, Integer.TYPE)
        .invoke(input, "Home benchmark pause", Display.DEFAULT_DISPLAY))
    private val receiver = try {
        val channel = requireNotNull(monitor.javaClass.getMethod("getInputChannel").invoke(monitor))
        listenToMotion(context, channel) { event ->
            val down = event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
            if (down && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) &&
                event.getAxisValue(REPLAY_AXIS, event.actionIndex) != REPLAY_MARK && pause()) {
                // Keep the tap that stopped playback out of the app and the pause dialog.
                runCatching { monitor.javaClass.getMethod("pilferPointers").invoke(monitor) }
                    .onFailure { android.util.Log.w("HomeBench", "Could not intercept pause contact", it) }
                true
            } else false
        }
    } catch (error: Throwable) {
        dispose(monitor)
        throw error
    }

    private fun dispose(target: Any) {
        runCatching { target.javaClass.getMethod("dispose").invoke(target) }
            .onFailure { android.util.Log.w("HomeBench", "Could not release touch monitor", it) }
    }

    override fun close() {
        dispose(receiver)
        dispose(monitor)
    }
}
