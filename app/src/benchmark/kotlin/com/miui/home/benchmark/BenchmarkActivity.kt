package com.miui.home.benchmark

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.miui.home.R
import com.miui.home.home
import com.miui.home.model.isLauncherTablet
import com.miui.home.settings.SettingsScaffold
import com.miui.home.settings.settingsCard
import com.miui.home.ui.HomeTheme
import com.miui.home.ui.LocalPanelBackdrop
import com.miui.home.ui.launcherDensity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.preference.ArrowPreference
import java.io.File

class BenchmarkActivity : ComponentActivity() {
    private val tablet by lazy { isLauncherTablet() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) command(intent)
        enableEdgeToEdge()
        if (Benchmark.last.value == null) lifecycleScope.launch(Dispatchers.IO) {
            val json = runCatching { JSONObject(Benchmark.file(home).readText()) }.getOrNull()
            Benchmark.last.compareAndSet(null, json)
        }
        setContent {
            HomeTheme(wallpaper = false) {
                CompositionLocalProvider(LocalDensity provides launcherDensity()) { Panel() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        command(intent)
    }

    private fun command(intent: Intent) {
        val id = intent.getStringExtra("run") ?: return
        val request = Request(
            intent.getStringExtra("suite") ?: "smoke",
            intent.getStringExtra("theme") ?: appearances.first().key,
            intent.getStringExtra("only").orEmpty(),
            id, intent.getBooleanExtra("trace", true), intent.getIntExtra("warmups", 3),
            intent.getBooleanExtra("plan", false),
        )
        Benchmark.start(home, request)
    }

    private fun share() {
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) {
                val dir = File(cacheDir, "previews").apply { mkdirs() }
                Benchmark.file(home).copyTo(File(dir, "OpenMiuiHome-benchmark.json"), overwrite = true)
            }
            val uri = FileProvider.getUriForFile(this@BenchmarkActivity, "$packageName.fileprovider", report)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json")
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        }
    }

    @Composable
    private fun Panel() {
        val status by Benchmark.progress.collectAsState()
        val report by Benchmark.last.collectAsState()
        var suite by rememberSaveable { mutableIntStateOf(0) }
        var selected by rememberSaveable { mutableIntStateOf(0) }
        val labels = listOf(R.string.bench_smoke, R.string.bench_pr, R.string.bench_interrupt,
            R.string.bench_full, R.string.bench_energy, R.string.bench_stability, R.string.bench_confirm,
            R.string.bench_system)
        val look = appearances.first().key
        val routes = remember {
            Plan.cases("full", appearances.first(), tablet).map { it.route }.distinct().sorted()
        }
        val results = remember(report) {
            val rows = report?.optJSONArray("results")
            List(rows?.length() ?: 0) { rows!!.getJSONObject(it) }
        }
        BackHandler(enabled = status.active) { if (!status.paused) Benchmark.stop() }
        SettingsScaffold(stringResource(R.string.bench_benchmark),
            back = { if (status.active) Benchmark.stop() else finish() }, tablet = tablet,
            dialogs = {
                GlassDialog(
                    backdrop = LocalPanelBackdrop.current,
                    show = status.paused,
                    title = stringResource(R.string.bench_paused),
                    onDismissRequest = {},
                ) {
                    BasicComponent(title = stringResource(R.string.bench_progress, status.done, status.total))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        GlassDialogButton(onClick = Benchmark::stop, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.bench_end))
                        }
                        GlassDialogButton(onClick = Benchmark::retry, modifier = Modifier.weight(1f),
                            role = GlassDialogButtonRole.Primary) {
                            Text(stringResource(R.string.bench_retry))
                        }
                    }
                }
            }) {
            if (status.active) {
                settingsCard {
                    if (status.stopping) BasicComponent(title = stringResource(R.string.bench_stopping))
                    else if (status.waiting) BasicComponent(title = stringResource(R.string.bench_attach))
                    else BasicComponent(title = stringResource(R.string.bench_progress, status.done, status.total),
                        summary = status.current)
                    if (!status.stopping) ArrowPreference(title = stringResource(R.string.cancel), onClick = Benchmark::stop)
                }
            } else settingsCard {
                val backdrop = LocalPanelBackdrop.current
                GlassDropdownPreference(backdrop = backdrop, title = stringResource(R.string.bench_suite),
                    items = labels.map { stringResource(it) }, selectedIndex = suite, onSelectedIndexChange = { suite = it })
                val name = Plan.suites[suite]
                if (name == "confirm") {
                    GlassDropdownPreference(backdrop = backdrop, title = stringResource(R.string.bench_route),
                        items = routes, selectedIndex = selected, onSelectedIndexChange = { selected = it })
                }
                ArrowPreference(title = stringResource(R.string.bench_probe), onClick = {
                    Benchmark.start(home, Request("doctor", look))
                })
                ArrowPreference(title = stringResource(R.string.bench_start),
                    summary = stringResource(if (name == "energy") R.string.bench_power_hint else R.string.bench_hint),
                    onClick = {
                        val route = if (name == "confirm") routes[selected] else ""
                        Benchmark.start(home, Request(name, look, route))
                    })
            }
            if (!status.active && report != null) {
                settingsCard(R.string.bench_last) {
                    val info = report?.optJSONObject("capabilities")
                    val summary = when {
                        report?.optString("status") == "cancelled" -> stringResource(R.string.bench_cancelled, results.size)
                        report?.optString("status") != "complete" -> stringResource(R.string.bench_failed)
                        results.isNotEmpty() -> stringResource(R.string.bench_summary, results.size,
                            results.count { it.optString("status") == "ok" }, results.count { it.optString("status") == "observe" })
                        info != null -> stringResource(R.string.bench_sources, info.getJSONArray("services").length(),
                            info.getJSONArray("sources").length(), info.getJSONArray("events").length())
                        else -> stringResource(R.string.bench_unavailable)
                    }
                    ArrowPreference(title = stringResource(R.string.bench_share), summary = summary, onClick = ::share)
                }
                items(results.size) { index ->
                    val row = results[index]
                    val power = row.optJSONObject("energy")
                    val frames = row.optJSONObject("window")
                    val summary = when {
                        power?.has("meanW") == true -> stringResource(R.string.bench_power, power.getDouble("meanW"))
                        frames?.has("p95Ms") == true -> stringResource(R.string.bench_frame, frames.getDouble("p95Ms"), frames.getInt("missed"))
                        else -> stringResource(R.string.bench_unavailable)
                    }
                    ArrowPreference(title = row.getString("theme") + "  " + row.getString("key"), summary = summary, onClick = ::share)
                }
            }
        }
    }
}
