package com.miui.home.benchmark

import android.content.Intent
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Build
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import android.view.Window
import com.miui.home.HomeApplication
import com.miui.home.model.isLauncherTablet
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.UUID

internal data class Request(
    val suite: String,
    val theme: String,
    val only: String = "",
    val external: String? = null,
    val trace: Boolean = false,
    val warmups: Int = 3,
    val plan: Boolean = false,
) {
    val id = external ?: UUID.randomUUID().toString().replace("-", "")
    init {
        require(id.matches(Regex("[a-f0-9]{32}")))
        require(theme == "both" || appearances.any { it.key == theme })
        require(suite in Plan.suites || suite == "doctor")
        require(warmups in 0..3)
        require(only.length <= 256)
    }
}

private class Paused : Exception()

private class Driver(socket: LocalSocket) {
    private val input = DataInputStream(socket.inputStream.buffered())
    private val output = DataOutputStream(socket.outputStream.buffered())
    private val pause = MutableStateFlow<CompletableDeferred<Unit>?>(null)
    private var phase: Fixtures? = null

    fun interrupt(): Boolean = synchronized(output) {
        if (pause.value != null) return false
        pause.value = CompletableDeferred()
        phase?.abortPhase()
        output.writeInt(INTERRUPT)
        output.flush()
        true
    }

    fun retry() { pause.value?.complete(Unit) }

    suspend fun awaitRetry() {
        requireNotNull(pause.value).await()
        pause.value = null
    }

    fun checkpoint() {
        if (pause.value != null) throw Paused()
    }

    suspend fun rest(ms: Long) {
        if (withTimeoutOrNull(ms) { pause.first { it != null } } != null) throw Paused()
    }

    fun send(op: String, spec: JSONObject = JSONObject(), data: Fixtures? = null): JSONObject {
        val payload = spec.put("op", op).toString().toByteArray()
        val playback = op == "play" || op == "reset"
        val trigger = data?.takeIf { spec.has("phaseIndex") }
        synchronized(output) {
            if (playback) checkpoint()
            phase = trigger
            output.writeInt(payload.size)
            output.write(payload)
            output.flush()
        }
        if (trigger != null) {
            val crossed = trigger.awaitPhase()
            synchronized(output) {
                phase = null
                if (pause.value == null) {
                    output.writeInt(if (crossed) PHASE_READY else PHASE_TIMEOUT)
                    output.flush()
                }
            }
        }
        var size = input.readInt()
        // Configuration actions use the same device clock as touches, but stay in the host process.
        while (size < 0) {
            val row = spec.getJSONArray("script").getJSONArray(-size - 1)
            check(row.getString(1) == "switch")
            requireNotNull(data).switch(row.getString(2), row.getString(3))
            size = input.readInt()
        }
        require(size in 1..4_000_000)
        val reply = ByteArray(size)
        input.readFully(reply)
        if (playback) checkpoint()
        return JSONObject(reply.decodeToString())
    }
}

internal data class Progress(
    val active: Boolean = false,
    val current: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val waiting: Boolean = false,
    val paused: Boolean = false,
    val stopping: Boolean = false,
)

internal object Benchmark {
    val progress = MutableStateFlow(Progress())
    val last = MutableStateFlow<JSONObject?>(null)
    private var run: Job? = null
    @Volatile private var driver: Driver? = null
    @Volatile private var pending: LocalServerSocket? = null
    fun file(app: HomeApplication) = File(app.filesDir, "benchmark/latest.json")

    fun stop() {
        if (!progress.value.active || progress.value.stopping) return
        progress.update { it.copy(paused = false, stopping = true) }
        run?.cancel()
        pending?.close()
        runCatching { driver?.interrupt() }.onFailure { Log.w("HomeBench", "Driver already closed", it) }
    }

    private fun pause(app: HomeApplication): Boolean {
        val state = progress.value
        if (!state.active || state.stopping || state.paused) return false
        if (runCatching { driver?.interrupt() }.getOrNull() != true) return false
        progress.update { it.copy(paused = true) }
        app.startActivity(Intent(app, BenchmarkActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        return true
    }

    fun retry() {
        driver?.retry()
    }

    private fun completedTraces(results: JSONArray): JSONArray {
        val files = JSONArray()
        for (i in 0 until results.length()) {
            val sample = results.getJSONObject(i).optJSONObject("sample") ?: continue
            if (sample.has("trace")) files.put(sample.getString("trace"))
        }
        return files
    }

    fun start(app: HomeApplication, request: Request) {
        if (progress.value.active) return
        progress.value = Progress(true)
        run = CoroutineScope(Dispatchers.IO).launch {
            val results = JSONArray()
            val report = JSONObject().put("protocol", PROTOCOL).put("seed", SEED).put("id", request.id)
                .put("suite", request.suite).put("theme", request.theme).put("api", Build.VERSION.SDK_INT)
                .put("model", Build.MODEL).put("warmups", request.warmups).put("results", results)
            val resolver = app.contentResolver
            val settings = JSONObject()
            for (key in listOf("animator_duration_scale", "transition_animation_scale", "window_animation_scale",
                "force_fsg_nav_bar", "hide_gesture_line", "low_power")) {
                settings.put(key, android.provider.Settings.Global.getString(resolver, key))
            }
            for (key in listOf("screen_brightness", "screen_brightness_mode", "peak_refresh_rate", "min_refresh_rate")) {
                settings.put(key, android.provider.Settings.System.getString(resolver, key))
            }
            report.put("settings", settings)
            var child: Process? = null
            val pendingFile = File(app.filesDir, "benchmark/waiting")
            try {
                pendingFile.delete()
                val source = File(app.applicationInfo.sourceDir)
                report.put("apk", source.readBytes().sha256())
                LocalServerSocket("omh.bench.${request.id}").use { server ->
                    pending = server
                    if (request.external == null) {
                        val path = source.absolutePath
                        require('\'' !in path)
                        val cmd = "CLASSPATH='$path' app_process /system/bin com.miui.home.benchmark.Playback ${request.id}"
                        val sink = File("/dev/null")
                        child = runCatching {
                            ProcessBuilder("su", "-c", cmd).redirectOutput(sink).redirectError(sink).start()
                        }.getOrNull()
                        if (child == null || child.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                            pendingFile.parentFile?.mkdirs()
                            pendingFile.writeText(request.id)
                            progress.value = Progress(active = true, waiting = true)
                        }
                    }
                    val deadline = launch(Dispatchers.IO) {
                        delay(if (request.external == null) 90000 else 30000)
                        server.close()
                    }
                    val socket = try {
                        server.accept()
                    } finally {
                        deadline.cancel()
                        pending = null
                    }
                    socket.use {
                        check(socket.peerCredentials.uid == 0)
                        pendingFile.delete()
                        progress.value = Progress(active = true)
                        ensureActive()
                        socket.soTimeout = 340000
                        val client = Driver(socket)
                        driver = client
                        try {
                            report.put("capabilities", client.send("probe"))
                            ensureActive()
                            if (request.suite != "doctor") execute(app, request, client, report, results)
                        } finally {
                            val cleanup = client.send("finish", JSONObject().put("traces", completedTraces(results)))
                            report.put("cleanup", cleanup)
                            check(cleanup.getJSONArray("remaining").length() == 0)
                        }
                    }
                }
                report.put("status", "complete")
            } catch (failure: Exception) {
                if (isActive) Log.e("HomeBench", "Benchmark interrupted", failure)
                report.put("status", if (isActive) "failed" else "cancelled")
                if (isActive) report.put("error", failure.javaClass.simpleName)
            } finally {
                pending = null
                pendingFile.delete()
                driver = null
                child?.let { process ->
                    if (!process.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)) process.destroy()
                }
                val file = AtomicFile(file(app))
                runCatching {
                    val stream = file.startWrite()
                    try {
                        stream.write(report.toString().toByteArray())
                        file.finishWrite(stream)
                    } catch (error: Exception) {
                        file.failWrite(stream)
                        throw error
                    }
                }.onFailure { Log.e("HomeBench", "Report write failed", it) }
                last.value = report
                progress.value = Progress()
                if (!isActive) {
                    app.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .setPackage(app.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else if (request.external == null) {
                    app.startActivity(Intent(app, BenchmarkActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                }
            }
        }
    }

    private suspend fun execute(
        app: HomeApplication, request: Request, driver: Driver, report: JSONObject, results: JSONArray,
    ) {
        val tablet = app.isLauncherTablet()
        val schedule = appearances.filter { request.theme == "both" || request.theme == it.key }.flatMap { theme ->
            Plan.cases(request.suite, theme, tablet, request.only).map { theme to it }
        }
        val energy = request.suite == "energy"
        require(schedule.isNotEmpty()) { "No matching cases" }
        val stress = request.suite == "stability"
        report.put("plan", JSONArray(schedule.map { (theme, case) -> theme.key + "/" + case.key }))
        if (request.plan) return
        if (schedule.any { it.second.live }) report.put("fixtures", driver.send("install"))
        currentCoroutineContext().ensureActive()
        driver.send("reset")
        val window = withTimeout(12000) {
            while (app.launcherWindow?.get() == null || !app.resumed || app.catalog.value.entries.isEmpty()) delay(100)
            requireNotNull(app.launcherWindow?.get())
        }
        val template = app.catalog.value.entries.first { it.user == android.os.Process.myUserHandle() }
        val display = window.decorView.display
        val width = window.decorView.width
        val height = window.decorView.height
        check(width > 0 && height > 0 && display.displayId == 0)
        report.put("width", width).put("height", height).put("density", app.resources.displayMetrics.densityDpi)
            .put("displayHz", display.refreshRate).put("tablet", tablet)
            .put("locale", app.resources.configuration.locales[0].toLanguageTag())
        val keepScreen = window.decorView.keepScreenOn
        val oldPage = app.activeScreen.value
        val images = Images(app)
        var monitor: TouchPause? = null
        try {
            withContext(Dispatchers.Main) {
                window.decorView.keepScreenOn = true
                monitor = TouchPause(app) { pause(app) }
            }
            var started = SystemClock.elapsedRealtime()
            val interruptions = JSONArray()
            report.put("interruptions", interruptions)
            do {
                for ((theme, spec) in schedule) {
                    currentCoroutineContext().ensureActive()
                    progress.update { it.copy(current = "${theme.key} ${spec.key}", done = results.length(), total = schedule.size) }
                    while (true) {
                        try {
                            driver.checkpoint()
                            val fixtures = Fixtures(spec, theme, tablet, template, width, height, images)
                            val sample = measure(app, driver, window, fixtures, request, energy)
                            driver.checkpoint()
                            results.put(sample)
                            break
                        } catch (_: Paused) {
                            currentCoroutineContext().ensureActive()
                            val since = SystemClock.elapsedRealtime()
                            interruptions.put("${theme.key}/${spec.key}")
                            driver.awaitRetry()
                            started += SystemClock.elapsedRealtime() - since
                            progress.update { it.copy(paused = false) }
                        }
                    }
                    if (stress && SystemClock.elapsedRealtime() - started >= 1_200_000) break
                }
            } while (stress && SystemClock.elapsedRealtime() - started < 1_200_000)
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                monitor?.close()
                app.trial?.ui?.homePressed()
                app.overviewMotion.close(animateWallpaper = false)
                app.trial = null
                app.activeScreen.value = oldPage
                app.openPage.value = oldPage
                window.decorView.keepScreenOn = keepScreen
            }
            images.release()
        }
    }

    private suspend fun measure(
        app: HomeApplication, driver: Driver, window: Window, fixture: Fixtures, request: Request, energy: Boolean,
    ): JSONObject {
        val case = fixture.case
        val theme = fixture.theme
        val warmups = if (case.idleMs > 0) 0 else request.warmups
        for (index in 0..warmups) {
            val warm = index < warmups
            val data = if (warm) fixture.warmup() else fixture
            driver.send("reset")
            driver.rest(380)
            withContext(Dispatchers.Main) {
                app.overviewMotion.close(animateWallpaper = false)
                app.trial = data
            }
            withTimeout(7000) {
                while (data.ui == null || app.activeScreen.value != data.center || !app.resumed) driver.rest(50)
            }
            driver.rest(if (warm) 400 else 750)
            val trajectory = withContext(Dispatchers.Main) {
                val ui = requireNotNull(data.ui)
                check(ui.geometry.size.width == data.width && ui.geometry.size.height == data.height)
                if (case.route == "W06" && data.anchors.getValue("W${data.center}").id !in ui.mamlHosts) {
                    return@withContext null
                }
                Trajectory(data, ui)
            } ?: return JSONObject().put("key", case.key).put("route", case.route).put("theme", theme.key)
                .put("status", "unsupported").put("reason", "maml").put("expected", 2).put("peak", 0)
                .put("sample", JSONObject())
            val script = withContext(Dispatchers.Main) { trajectory.script() }
            val cycle = trajectory.duration
            var duration = cycle
            var repeats = 1
            if (energy && !warm) {
                driver.rest(60000)
                val length = script.length()
                while (duration < 180000) {
                    duration += 1600
                    for (i in 0 until length) {
                        val item = JSONArray(script.getJSONArray(i).toString())
                        item.put(0, duration + item.getInt(0))
                        script.put(item)
                    }
                    duration += cycle
                    repeats++
                }
            }
            val command = JSONObject().put("script", script).put("ms", duration + if (warm) 850 else 2000)
                .put("energy", energy && !warm).put("trace", request.trace && !warm && !energy)
            if (case.phase != 0) command.put("phaseIndex", if (case.phase > 0) 1 else 2)
            data.events.clear()
            if (warm) {
                driver.send("play", command, data)
                continue
            }
            val meter = if (energy) null else withContext(Dispatchers.Main) { Measurement(window) }
            val result = try {
                val raw = driver.send("play", command, data)
                driver.rest(80)
                val metrics = meter?.result(raw)
                val result = analyze(data, raw, script, repeats).put("window", metrics)
                if (metrics != null && metrics.optInt("frames") == 0 && result.optString("status") == "ok") {
                    result.put("status", "no-frames")
                }
                result
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { meter?.close() }
            }
            if (data.liveTasks && !app.resumed) driver.send("reset")
            return result.put("theme", theme.key).put("cycles", repeats)
                .put("pathHash", script.toString().toByteArray().sha256())
        }
        error("Missing measured run")
    }
}
