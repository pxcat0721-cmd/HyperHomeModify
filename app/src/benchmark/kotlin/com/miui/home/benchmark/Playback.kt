package com.miui.home.benchmark

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.math.min

// Positive sizes frame JSON requests. Control words can also arrive between two requests.
internal const val INTERRUPT = 0
internal const val PHASE_READY = -1
internal const val PHASE_TIMEOUT = -2
private class InterruptedSample : Exception()

/** Standalone entry in the benchmark APK. Only device-local commands from the launcher are accepted. */
object Playback {
    @JvmStatic
    @Suppress("DEPRECATION") // app_process starts without an application main looper.
    fun main(args: Array<String>) {
        check(Os.getuid() == 0)
        Looper.prepareMainLooper()
        val id = args.single()
        require(id.matches(Regex("[a-f0-9]{32}")))
        val address = LocalSocketAddress("omh.bench.$id")
        val deadline = SystemClock.uptimeMillis() + 20000
        val socket = LocalSocket()
        while (true) {
            try {
                socket.connect(address)
                break
            } catch (failure: java.io.IOException) {
                if (SystemClock.uptimeMillis() >= deadline) throw failure
                SystemClock.sleep(100)
            }
        }
        socket.use {
            val peer = it.peerCredentials
            val source = File(requireNotNull(System.getenv("CLASSPATH")))
            val userId = peer.uid / 100000
            val apk = command("pm", "path", "--user", userId.toString(), "com.miui.home")
            check(apk.lineSequence().any { line -> line == "package:" + source.absolutePath })
            check(Os.stat("/data/user/$userId/com.miui.home").st_uid == peer.uid)
            check(File("/proc/${peer.pid}/cmdline").readText().substringBefore('\u0000') == "com.miui.home")
            check(File("/proc/${peer.pid}").let { dir -> Os.stat(dir.path).st_uid == peer.uid })
            val input = DataInputStream(it.inputStream.buffered())
            val device = Device(id, peer.pid, peer.uid, source, input, it.fileDescriptor)
            val out = DataOutputStream(it.outputStream.buffered())
            try {
                while (true) {
                    val size = input.readInt()
                    if (size in PHASE_TIMEOUT..INTERRUPT) continue
                    require(size in 1..2_000_000)
                    val bytes = ByteArray(size)
                    input.readFully(bytes)
                    val request = JSONObject(bytes.decodeToString())
                    val op = request.getString("op")
                    val response = when (op) {
                        "probe" -> device.probe()
                        "install" -> device.install()
                        "play" -> device.play(request, out)
                        "reset" -> device.reset()
                        "finish" -> device.clean(request.optJSONArray("traces"))
                        else -> error("Unknown command")
                    }
                    val payload = response.toString().toByteArray()
                    out.writeInt(payload.size)
                    out.write(payload)
                    out.flush()
                    if (op == "finish") break
                }
            } finally {
                device.clean()
            }
        }
    }
}

private fun command(vararg args: String): String {
    val proc = ProcessBuilder(*args).redirectErrorStream(true).start()
    val result = proc.inputStream.bufferedReader().use { it.readText() }
    proc.waitFor()
    return result.trim()
}

internal fun ByteArray.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

private class Device(
    val id: String,
    val pid: Int,
    val uid: Int,
    val apk: File,
    private val input: DataInputStream,
    socket: java.io.FileDescriptor,
) {
    private val poll = arrayOf(StructPollfd().apply {
        fd = socket
        events = OsConstants.POLLIN.toShort()
    })
    private var phase: Boolean? = null
    private var recording: File? = null
    private val traces = mutableListOf<File>()
    private val managerClass = Class.forName("android.hardware.input.InputManagerGlobal")
    private val manager = managerClass.getMethod("getInstance").invoke(null)
    private val inject = managerClass.getMethod("injectInputEvent", InputEvent::class.java, Integer.TYPE)
    private val setDisplay = InputEvent::class.java.getMethod("setDisplayId", Integer.TYPE)
    private val installed = linkedMapOf<String, String>()
    private val user = (uid / 100000).toString()
    private val pidDir = File("/proc/$pid")
    private val ticks = Os.sysconf(OsConstants._SC_CLK_TCK)
    private var sequence = 0
    private var trace: Process? = null
    private val battery = File("/sys/class/power_supply/battery")

    private fun File.number() = runCatching { readText().trim().toLong() }.getOrNull()
    private fun charge() = runCatching { battery.resolve("status").readText().trim() }.getOrDefault("unknown")
    private fun property(key: String) = command("getprop", key)

    private fun policies(): JSONObject {
        val result = JSONObject()
        val display = command("dumpsys", "-t", "2", "miui_fps_limit")
        val scene = command("dumpsys", "-t", "2", "scenariorecognition")
        val legacy = if ("RefreshRatePolicy:" in scene) "" else command("dumpsys", "-t", "2", "smartpower", "display")
        val fields = mapOf(
            "Current Refresh Rate" to "activeHz", "Total requests" to "limitRequests",
            "user refresh rate" to "userHz", "max refresh rate in policy" to "policyMaxHz",
            "min refresh rate in policy" to "policyMinHz", "current interact refresh rate" to "interactionHz",
            "pendingPowerKeeperFps" to "powerKeeperHz", "pendingThirdPartyFps" to "thirdPartyHz",
        )
        for (source in listOf(display, scene, legacy)) {
            for (line in source.lineSequence()) {
                val key = fields[line.substringBefore(':').trim()] ?: continue
                val value = line.substringAfter(':').trim().removeSuffix("Hz").toDoubleOrNull()
                if (value != null && value >= 0) result.put(key, value)
            }
        }
        val boost = command("dumpsys", "-t", "2", "turbosched")
        result.put("turboEnabled", Regex("TurboEnabled: (true|false)").find(boost)?.groupValues?.get(1)?.toBooleanStrictOrNull())
        return result
    }

    fun probe(): JSONObject {
        val services = command("dumpsys", "-l").lines().map { it.trim() }.toSet()
        val available = listOf("scenariorecognition", "smartpower", "perfshielder", "SchedBoostService",
            "turbosched", "thermalqos", "miui_fps_limit", "miui.stability.ims", "miui.stability.rms",
            "hyper.stability.sdk.service", "powerinsight.activity", "greezer", "powerstats")
        val events = listOf("/sys/kernel/tracing", "/sys/kernel/debug/tracing")
            .map { File(it, "available_events") }.firstOrNull { it.canRead() }
            ?.readLines()?.toSet().orEmpty()
        val probes = listOf("migt:flt_calibrate_frame_period", "migt:flt_preboost_freq", "power:gpu_work_period",
            "gpu_mem:gpu_mem_total", "sched:sched_switch", "thermal:thermal_temperature", "power:cpu_frequency",
            "kgsl:kgsl_gpubusy", "devfreq:devfreq_frequency", "qos_sched_events:qs_set_vip_sched")
        val perfetto = command("perfetto", "--query")
        val sources = listOf("android.surfaceflinger.frametimeline", "android.surfaceflinger.layers",
            "android.cpu_per_uid", "android.power", "android.gpu.memory", "linux.ftrace")
        val panels = File("/sys/class/mi_display").listFiles().orEmpty().filter { it.name.startsWith("disp-DSI-") }
        return JSONObject()
            .put("rom", property("ro.build.version.incremental"))
            .put("soc", property("ro.soc.model"))
            .put("kernel", Os.uname().release)
            .put("services", JSONArray(available.filter { it in services }))
            .put("events", JSONArray(probes.filter { it in events }))
            .put("sources", JSONArray(sources.filter { perfetto.contains(it) }))
            .put("policies", policies())
            .put("miPanels", JSONArray(panels.sortedBy { it.name }.map { dir ->
                JSONObject().put("name", dir.name).put("brightness", dir.resolve("brightness_clone").number())
                    .put("maxBrightness", dir.resolve("max_brightness_clone").number())
                    .put("dynamicHz", dir.resolve("dynamic_fps").number())
            }))
            .put("powerRailsDump", command("dumpsys", "-t", "2", "powerstats").isNotEmpty())
            .put("batteryStatus", charge())
            .put("sample", counters())
    }

    private fun counters(): JSONObject {
        val stat = pidDir.resolve("stat").readText().substringAfterLast(") ").split(' ')
        val memory = JSONObject()
        val fields = mapOf("Pss" to "pssKiB", "Rss" to "rssKiB", "SwapPss" to "swapPssKiB",
            "Private_Dirty" to "privateDirtyKiB")
        runCatching {
            pidDir.resolve("smaps_rollup").forEachLine { row ->
                fields[row.substringBefore(':')]?.let { key ->
                    memory.put(key, row.substringAfter(':').trim().substringBefore(' ').toLongOrNull())
                }
            }
        }.onFailure { memory.put("memoryStatus", "unavailable") }
        val gpu = command("dumpsys", "-t", "2", "gpu", "--gpuwork").lines()
            .map { it.trim().split(Regex("\\s+")) }
            .filter { it.size == 4 && it[1].toIntOrNull() == uid }
            .mapNotNull { it[2].toLongOrNull() }
        val thermal = command("dumpsys", "-t", "2", "thermalservice")
        val qos = command("dumpsys", "-t", "2", "thermalqos")
        val flags = command("dumpsys", "-t", "2", "miui.stability.ims")
        val faults = flags.lines().map { it.trim() }.filter {
            it.matches(Regex("is(Gesture|Key)(Home|Recent|Back)DisplayFault:true"))
        }
        val sensors = File("/sys/class/thermal/thermal_message")
        val gpuClock = File("/sys/kernel/gpu/gpu_clock").number()
        return memory
            .put("cpuMs", (stat[11].toLong() + stat[12].toLong()) * 1000.0 / ticks)
            .put("boardTempRaw", sensors.resolve("board_sensor_temp").number())
            .put("displayTempRaw", sensors.resolve("display_therm_temp").number())
            .put("gpuClockRaw", gpuClock)
            .put("fd", pidDir.resolve("fd").list()?.size)
            .put("threads", pidDir.resolve("task").list()?.size)
            .put("gpuActiveNs", gpu.takeIf { it.isNotEmpty() }?.sum())
            .put("thermal", Regex("Thermal Status: (\\d+)").find(thermal)?.groupValues?.get(1)?.toIntOrNull())
            .put("thermalQos", Regex("mQosLevel: (\\d+)").find(qos)?.groupValues?.get(1)?.toIntOrNull())
            .put("faults", JSONArray(faults))
            .put("tempDeciC", battery.resolve("temp").number())
            .put("level", battery.resolve("capacity").number())
            .put("chargeUah", battery.resolve("charge_counter").number())
            .put("tsNs", SystemClock.elapsedRealtimeNanos())
    }

    private fun packageFile(pkg: String): File? = command("pm", "path", "--user", user, pkg)
        .lines().firstOrNull { it.startsWith("package:") }?.removePrefix("package:")?.let(::File)

    fun install(): JSONObject {
        val result = JSONObject()
        ZipFile(apk).use { zip ->
            for (pkg in slots) {
                val slot = pkg.substringAfterLast('.')
                val entry = requireNotNull(zip.getEntry("assets/fixtures/fixtures-$slot-release.apk"))
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                val hash = bytes.sha256()
                if (packageFile(pkg) == null) {
                    val file = File.createTempFile("omh-$id-", ".apk", File("/data/local/tmp"))
                    try {
                        file.writeBytes(bytes)
                        val message = command("pm", "install", "--user", user, file.absolutePath)
                        check("Success" in message) { "Cannot prepare test app $slot: $message" }
                        installed[pkg] = hash
                    } finally {
                        file.delete()
                    }
                }
                check(packageFile(pkg)?.readBytes()?.sha256() == hash) { "Fixture conflict: $slot" }
                result.put(slot, hash)
            }
        }
        return result
    }

    fun clean(keep: JSONArray? = null): JSONObject {
        trace?.destroy()
        trace = null
        // A tap can invalidate a sample after Perfetto has already closed its file.
        val published = if (keep == null) emptySet() else (0 until keep.length()).mapTo(hashSetOf()) { keep.getString(it) }
        for (file in traces) if (file.name !in published) file.delete()
        traces.clear()
        val failed = JSONArray()
        for ((pkg, hash) in installed.toMap()) {
            if (packageFile(pkg)?.readBytes()?.sha256() == hash) command("pm", "uninstall", "--user", user, pkg)
            if (packageFile(pkg) == null) installed.remove(pkg) else failed.put(pkg)
        }
        return JSONObject().put("remaining", failed)
    }

    private fun send(event: InputEvent) {
        setDisplay.invoke(event, 0)
        check(inject.invoke(manager, event, 0) == true) { "Input rejected" }
    }

    private fun key(code: Int) {
        require(code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_BACK)
        val now = SystemClock.uptimeMillis()
        send(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        send(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    fun reset(): JSONObject {
        key(KeyEvent.KEYCODE_HOME)
        return JSONObject()
    }

    private fun control() {
        when (input.readInt()) {
            PHASE_READY -> phase = true
            PHASE_TIMEOUT -> phase = false
            INTERRUPT -> throw InterruptedSample()
            else -> error("Unexpected command during playback")
        }
    }

    /** Wake on the control socket even during a long hold or an idle power sample. */
    private fun until(deadline: Long) {
        while (true) {
            val wait = (deadline - SystemClock.uptimeMillis()).coerceAtLeast(0).toInt()
            if (input.available() == 0 && Os.poll(poll, wait) == 0) return
            control()
        }
    }

    private fun touch(row: JSONArray, down: Long) {
        val two = row.getInt(4) == 2
        val offset = if (two) 9 else 5
        val carry = two && row.length() - offset == 12
        val pointer = Array(2) { i -> MotionEvent.PointerProperties().apply {
            id = i
            toolType = MotionEvent.TOOL_TYPE_FINGER
        } }
        val coord = Array(2) {
            MotionEvent.PointerCoords().apply {
                pressure = 1f
                size = 1f
                setAxisValue(REPLAY_AXIS, REPLAY_MARK)
            }
        }
        coord[0].x = row.getInt(2).toFloat()
        coord[0].y = row.getInt(3).toFloat()
        if (two) {
            coord[1].x = row.getInt(5).toFloat()
            coord[1].y = row.getInt(6).toFloat()
        }
        var active = 1
        fun event(action: Int) {
            val ev = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, active, pointer, coord,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try {
                send(ev)
            } finally {
                ev.recycle()
            }
        }
        event(MotionEvent.ACTION_DOWN)
        try {
            var cursor = down
            for (i in offset until row.length() step 3) {
                val ms = row.getInt(i)
                val x = coord[0].x
                val y = coord[0].y
                val dx = row.getInt(i + 1) - x
                val dy = row.getInt(i + 2) - y
                val multi = two && i == offset + if (carry) 3 else 0
                if (multi) {
                    if (!carry) {
                        cursor += 16
                        until(cursor)
                    }
                    active = 2
                    event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
                }
                if (dx != 0f || dy != 0f || multi) {
                    var step = 0
                    while (step < ms) {
                        step = min(ms, step + 8)
                        until(cursor + step)
                        val f = step.toFloat() / ms
                        coord[0].x = x + dx * f
                        coord[0].y = y + dy * f
                        if (multi) {
                            coord[1].x = row.getInt(5) + (row.getInt(7) - row.getInt(5)) * f
                            coord[1].y = row.getInt(6) + (row.getInt(8) - row.getInt(6)) * f
                        }
                        event(MotionEvent.ACTION_MOVE)
                    }
                }
                cursor += ms
                until(cursor)
                if (active == 2 && (carry || i == row.length() - 3)) {
                    coord[1].pressure = 0f
                    event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
                    active = 1
                    if (!carry) {
                        cursor += 16
                        until(cursor)
                    }
                }
            }
            coord[0].pressure = 0f
            event(MotionEvent.ACTION_UP)
        } catch (e: Exception) {
            runCatching { event(MotionEvent.ACTION_CANCEL) }.onFailure(e::addSuppressed)
            throw e
        }
    }

    private fun capture(ms: Int): File {
        val output = File("/data/local/tmp/omh-$id-${sequence++}.pftrace")
        recording = output
        val config = """
            buffers { size_kb: 32768 fill_policy: RING_BUFFER }
            duration_ms: ${ms + 1550}
            data_sources { config { name: "android.surfaceflinger.frametimeline" } }
            data_sources { config { name: "linux.ftrace" ftrace_config {
              atrace_apps: "com.miui.home"
              atrace_apps: "system_server"
              ftrace_events: "power/cpu_frequency"
            } } }
        """.trimIndent()
        val process = ProcessBuilder("perfetto", "--txt", "-c", "-", "-o", "-")
            .redirectOutput(output).redirectError(File("/dev/null")).start()
        trace = process
        process.outputStream.use { it.write(config.toByteArray()) }
        until(SystemClock.uptimeMillis() + 500)
        return output
    }

    private var sampleWorker: Thread? = null

    fun play(request: JSONObject, output: DataOutputStream): JSONObject {
        phase = null
        return try {
            measure(request, output)
        } catch (_: InterruptedSample) {
            JSONObject().put("interrupted", true)
        } finally {
            sampleWorker?.interrupt()
            sampleWorker?.join()
            sampleWorker = null
            trace?.destroy()
            trace = null
            recording?.delete()
            recording = null
        }
    }

    private fun measure(request: JSONObject, output: DataOutputStream): JSONObject {
        val commands = request.getJSONArray("script")
        val duration = request.getInt("ms")
        val energy = request.optBoolean("energy")
        val result = JSONObject()
        val before = counters()
        val file = if (request.optBoolean("trace")) capture(duration) else null
        val stamps = JSONArray()
        val samples = JSONArray()
        val start = SystemClock.uptimeMillis() + 64
        val startNs = SystemClock.elapsedRealtimeNanos() + (start - SystemClock.uptimeMillis()) * 1000000L
        sampleWorker = if (energy) Thread {
            SystemClock.sleep((start - SystemClock.uptimeMillis()).coerceAtLeast(0))
            while (!Thread.currentThread().isInterrupted && SystemClock.uptimeMillis() < start + duration) {
                samples.put(JSONArray().put(SystemClock.elapsedRealtimeNanos())
                    .put(battery.resolve("current_now").number()).put(battery.resolve("voltage_now").number())
                    .put(charge()))
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }.apply { start() } else null
        var phaseDelay = 0L
        for (i in 0 until commands.length()) {
            val row = commands.getJSONArray(i)
            if (i == request.optInt("phaseIndex", -1)) {
                while (phase == null) control()
                if (phase != true) {
                    result.put("phaseTimeout", true)
                    break
                }
                phaseDelay = SystemClock.uptimeMillis() - start - row.getInt(0)
                result.put("phaseInputNs", SystemClock.elapsedRealtimeNanos())
            }
            val planned = start + row.getInt(0) + phaseDelay
            until(planned)
            check(pidDir.isDirectory) { "Launcher process changed during playback" }
            val actual = SystemClock.uptimeMillis()
            when (row.getString(1)) {
                "key" -> key(row.getInt(2))
                "touch" -> touch(row, actual)
                "switch" -> {
                    output.writeInt(-i - 1)
                    output.flush()
                }
                else -> error("Unknown action")
            }
            stamps.put(JSONArray().put(planned - start).put(actual - start).put(SystemClock.uptimeMillis() - start))
        }
        until(start + duration)
        sampleWorker?.interrupt()
        sampleWorker?.join()
        val endNs = SystemClock.elapsedRealtimeNanos()
        val after = counters()
        until(SystemClock.uptimeMillis())
        if (file != null) {
            val recorder = requireNotNull(trace)
            while (recorder.isAlive) until(SystemClock.uptimeMillis() + 32)
            if (recorder.exitValue() == 0 && file.length() > 0) {
                result.put("trace", file.name)
                traces.add(file)
                recording = null
            }
        }
        return result.put("startNs", startNs).put("endNs", endNs)
            .put("before", before).put("after", after).put("stamps", stamps).put("battery", samples)
    }
}
