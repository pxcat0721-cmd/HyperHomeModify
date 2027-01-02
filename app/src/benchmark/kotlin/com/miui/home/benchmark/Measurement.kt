package com.miui.home.benchmark

import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil

/** Window submission and compositor presentation have different clocks and denominators. */
internal class Measurement(private val window: Window) : AutoCloseable {
    private val thread = HandlerThread("HomeFrameMetrics").apply { start() }
    private val frames = ArrayList<LongArray>()
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, skipped ->
        val frame = longArrayOf(
            android.os.SystemClock.elapsedRealtimeNanos(),
            metrics.getMetric(FrameMetrics.TOTAL_DURATION),
            metrics.getMetric(FrameMetrics.DEADLINE),
            metrics.getMetric(FrameMetrics.GPU_DURATION),
            skipped.toLong(),
        )
        synchronized(frames) { frames.add(frame) }
    }
    init {
        window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
    }

    fun result(sample: JSONObject): JSONObject {
        val start = sample.getLong("startNs")
        val end = sample.getLong("endNs")
        val selected = synchronized(frames) { frames.filter { it[0] in start..end && it[1] > 0 } }
        val valid = selected.filter { it[2] > 0 }
        val times = selected.map { it[1] / 1e6 }.sorted()
        val gpu = selected.mapNotNull { it[3].takeIf { value -> value > 0 }?.div(1e6) }.sorted()
        return JSONObject().put("frames", times.size).put("reportedDrops", selected.sumOf { it[4] })
            .put("deadlineFrames", valid.size).put("missed", valid.count { it[1] > it[2] })
            .put("p50Ms", times.percentile(.50)).put("p95Ms", times.percentile(.95))
            .put("p99Ms", times.percentile(.99)).put("gpuP95Ms", gpu.percentile(.95))
    }
    override fun close() {
        window.removeOnFrameMetricsAvailableListener(listener)
        thread.quitSafely()
    }
}

private fun List<Double>.percentile(p: Double): Double? = if (isEmpty()) null else get(ceil(size * p).toInt() - 1)

internal fun analyze(data: Fixtures, sample: JSONObject, script: JSONArray, repeats: Int): JSONObject {
    val start = sample.getLong("startNs")
    val end = sample.getLong("endNs")
    val result = JSONObject()
    val events = JSONArray()
    val active = mutableSetOf<String>()
    val backends = mutableSetOf<String>()
    var peak = 0
    var switches = 0
    var launches = 0
    var returns = 0
    var previousPage: String? = null
    var pages = 0
    var folders = 0
    var cards = 0
    var edits = 0
    var pans = 0
    var switchesApplied = 0
    var stackChanges = 0
    for ((ts, name) in data.events) {
        if (ts !in start..end) continue
        events.put(JSONArray().put(ts - start).put(name))
        when {
            name.startsWith("motion.") -> {
                val token = name.substringAfter('.').substringBefore('.')
                val phase = name.substringAfterLast('.')
                if (phase == "end") active.remove(token)
                else {
                    if (!active.add(token)) switches++
                    if (phase in listOf("OpenIcon", "OpenTask", "OpenWidget")) launches++
                    if (phase == "SwipeHome" || phase == "CloseToHome") returns++
                }
                peak = maxOf(peak, active.size)
            }
            name.startsWith("backend.") -> backends += name.substringAfter('.')
            name.startsWith("page.") -> {
                if (previousPage != name) pages++
                previousPage = name
            }
            name.startsWith("folder.") && name != "folder.0" -> folders++
            name == "overview.true" -> cards++
            name == "editing.true" -> edits++
            name == "carousel.drag" || name == "grid.drag" -> pans++
            name.startsWith("configured.") -> switchesApplied++
            name.startsWith("stack.") -> stackChanges++
        }
    }
    val before = sample.getJSONObject("before")
    val after = sample.getJSONObject("after")
    val initialFaults = before.getJSONArray("faults")
    val newFaults = after.getJSONArray("faults")
    val existing = (0 until initialFaults.length()).map { initialFaults.getString(it) }.toSet()
    val changed = (0 until newFaults.length()).map { newFaults.getString(it) }.filterNot { it in existing }
    result.put("newSystemFaults", JSONArray(changed))
    if (sample.has("phaseInputNs")) {
        val crossing = data.events.firstOrNull { it.second.startsWith("phase.cross.") }
        if (crossing != null) {
            result.put("phaseDispatchMs", (sample.getLong("phaseInputNs") - crossing.first) / 1e6)
        }
    }
    fun delta(field: String): Double? {
        if (!before.has(field) || !after.has(field)) return null
        return after.getDouble(field) - before.getDouble(field)
    }
    val stamps = sample.getJSONArray("stamps")
    val errors = (0 until stamps.length()).map { index ->
        val row = stamps.getJSONArray(index)
        abs(row.getDouble(1) - row.getDouble(0))
    }.sorted()
    val spec = data.case
    val requested = repeats * when (spec.route) {
        "P01", "P03", "P04" -> spec.cycles * 2
        "P02" -> 16
        "P05" -> 4
        "N04" -> 2 * spec.cycles
        "F02" -> minOf(2, spec.folders)
        "F05" -> 2 * spec.cycles
        "W01" -> spec.groups * 2 * spec.cycles
        "W02" -> 2 * spec.cycles
        "R02" -> 2 * spec.cycles
        "R08", "W06", "X07" -> 2
        "X06" -> if (spec.phase > 0) 1 else 2
        "R04" -> spec.tasks - (spec.tasks + 7) / 8
        "A07" -> 2
        else -> spec.cycles
    }
    val completed = when (spec.route) {
        "P01", "P02", "P03", "P04", "W06" -> pages
        "P05", "N04" -> switchesApplied
        "F01", "F02", "F03", "F05" -> folders
        "F04", "X05" -> minOf(folders, launches, returns, pages)
        "X04" -> minOf(launches, returns, pages)
        "X07" -> if (cards >= repeats && pans >= repeats) minOf(launches, returns) else 0
        "W01", "W02" -> stackChanges
        "E01" -> edits
        "R01", "R05", "R07", "R08" -> cards
        "R02" -> pans
        "R03", "R04" -> spec.tasks - data.tasks.size
        "A01", "A02", "A04", "W05", "X01", "X02", "X03", "X06" -> minOf(launches, returns)
        "N01" -> 1
        else -> null
    }
    result.put("route", spec.route).put("key", spec.key).put("theme", data.theme.key)
        .put("events", events).put("inputs", script).put("sample", sample)
        .put("inputP95Ms", errors.percentile(.95)).put("inputMaxMs", errors.lastOrNull())
        .put("sent", stamps.length()).put("expected", requested).put("completed", completed)
        .put("launches", launches).put("returns", returns).put("peak", peak).put("retargets", switches)
        .put("pending", active.size).put("backends", JSONArray(backends))
        .put("durationMs", (end - start) / 1e6)
        .put("cpuMs", delta("cpuMs")?.takeIf { it >= 0 })
        .put("gpuMs", delta("gpuActiveNs")?.takeIf { it >= 0 }?.div(1e6))
        .put("pssDeltaKiB", delta("pssKiB"))
        .put("status", when {
            sample.optBoolean("phaseTimeout") -> "phase-timeout"
            stamps.length() != script.length() -> "input-error"
            changed.isNotEmpty() -> "system-fault"
            active.isNotEmpty() -> "pending"
            completed == null -> "observe"
            completed < requested -> "missed"
            else -> "ok"
        })
    val battery = sample.getJSONArray("battery")
    if (battery.length() > 0) result.put("energy", energy(battery, end - start, completed))
    return result
}

private fun energy(values: JSONArray, durationNs: Long, completed: Int?): JSONObject {
    val result = JSONObject().put("source", "battery.current_now+voltage_now")
    var last = 0L
    var lastPower = 0.0
    var energy = 0.0
    var covered = 0L
    var changes = 0
    for (i in 0 until values.length()) {
        val row = values.getJSONArray(i)
        if (row.optString(3) != "Discharging") return result.put("status", "external-power")
        val now = row.getLong(0)
        val current = row.optDouble(1)
        val voltage = row.optDouble(2)
        if (!current.isFinite() || voltage !in 2e6..12e6) return result.put("status", "units-unknown")
        val power = current * voltage * 1e-12
        val dt = now - last
        if (last != 0L && dt in 1..750_000_000L) {
            if (lastPower != power) changes++
            energy += (lastPower + power) / 2 * dt * 1e-9
            covered += dt
        }
        lastPower = power
        last = now
    }
    result.put("coverage", covered.toDouble() / durationNs)
    if (covered < .95 * durationNs || changes < 2) return result.put("status", "insufficient-samples")
    val joules = abs(energy)
    return result.put("status", "estimated").put("joules", joules).put("meanW", joules * 1e9 / covered)
        .put("sampleSign", if (energy > 0) "positive" else "negative")
        .put("mJPerSuccess", completed?.takeIf { it > 0 }?.let { joules * 1000 / it })
}
