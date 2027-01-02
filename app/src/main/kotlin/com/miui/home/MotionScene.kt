package com.miui.home

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log

/** HyperOS 4 ScenarioType and launcher-specific MiRIM events. */
internal enum class MotionScene(vararg val signals: Int) {
    LaunchRequest(1308, 312),
    LaunchResponse(296),
    OpenIcon(61, 321, 777),
    OpenWidget(61, 1378, 796),
    OpenTask(265, 776),
    Gesture(1293),
    SwipeHome(61, 319, 1351),
    CloseToHome(61, 319, 1352),
    HomeToOverview(258),
    AppToOverview(260),
    OverviewResponse(316),
    OverviewToHome(264),
    OverviewScroll(262),
    DismissTask(315, 269),
    ClearTasks(270),
    Switch(267),
    Folder(1282),
    DragStart(1311),
    Drop(1312),
    Unlock(297),
    Resume(1281);

    fun start(): AutoCloseable = active.start(this)

    companion object {
        private val active = SceneCounter { id, enabled -> MiRim.send(id, enabled) }
    }
}

/** MiRIM has one active bit per scenario. A parked return can outlive a new launch. */
internal class SceneCounter(private val emit: (Int, Boolean) -> Unit) {
    private val owners = mutableMapOf<Int, Int>()

    @Synchronized
    fun start(scene: MotionScene): AutoCloseable {
        for (id in scene.signals) {
            val count = owners[id] ?: 0
            owners[id] = count + 1
            if (count == 0) emit(id, true)
        }
        return object : AutoCloseable {
            private var closed = false

            override fun close() = synchronized(this@SceneCounter) {
                if (!closed) {
                    closed = true
                    for (id in scene.signals) {
                        val remaining = owners.getValue(id) - 1
                        if (remaining == 0) {
                            owners.remove(id)
                            emit(id, false)
                        } else {
                            owners[id] = remaining
                        }
                    }
                }
            }
        }
    }
}

private object MiRim {
    private class Api {
        private val type = Class.forName("miui.scenariorecognition.ScenarioRecognitionManager")
        private val manager = requireNotNull(type.getMethod("getInstance").invoke(null))
        private val simple = type.getMethod("setScenarioState", Long::class.javaPrimitiveType,
            Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        private val withThread = runCatching {
            val rim = Class.forName("miui.scenariorecognition.RimParameter")
            val from = rim.getMethod("from", Bundle::class.java)
            val set = type.getMethod("setScenarioState", Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, rim)
            from to set
        }.getOrNull()

        fun update(id: Int, enabled: Boolean) {
            val time = SystemClock.elapsedRealtime()
            if (withThread != null && id in threadScenes) {
                val (from, set) = withThread
                val params = Bundle().apply { putIntArray("tids", intArrayOf(Process.myPid())) }
                set.invoke(manager, id.toLong(), time, enabled, from.invoke(null, params))
            } else {
                simple.invoke(manager, id.toLong(), time, enabled)
            }
        }
    }

    private val threadScenes = setOf(265, 297, 319, 321, 1281)
    private val api by lazy { runCatching { Api() }.getOrNull() }

    fun send(id: Int, enabled: Boolean) {
        if (BuildConfig.FLAVOR != "system") return
        val service = api ?: return
        runCatching { service.update(id, enabled) }
            .onFailure { Log.w("HomeScene", "Cannot update MiRIM scene $id", it) }
    }
}
