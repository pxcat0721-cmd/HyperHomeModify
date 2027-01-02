package com.miui.home.launcher

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.LauncherApps
import android.os.Process
import android.os.UserHandle
import androidx.core.content.getSystemService
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import kotlinx.coroutines.launch
import org.json.JSONArray

/** The Store can deliver a scalar progress update or two parallel JSON arrays. */
internal fun progressUpdates(packages: String, statuses: String): Map<String, Int> {
    fun status(raw: String): Int? = raw.toIntOrNull() ?: when (raw.lowercase()) {
        "pending" -> -1
        "downloading" -> -2
        "paused" -> -3
        "installing" -> -4
        "failed", "cancelled", "installed" -> -100
        else -> null
    }
    if (!packages.trimStart().startsWith("[")) {
        if (packages.isBlank()) return emptyMap()
        return mapOf(packages to (status(statuses) ?: return emptyMap()))
    }
    return runCatching {
        val names = JSONArray(packages)
        val values = JSONArray(statuses)
        buildMap {
            for (index in 0 until minOf(names.length(), values.length())) {
                val pkg = names.optString(index).takeIf(String::isNotBlank) ?: continue
                put(pkg, status(values.optString(index)) ?: continue)
            }
        }
    }.getOrDefault(emptyMap())
}

fun badgeKey(pkg: String, profile: Long) = "$pkg@$profile"

class PackageUpdates(private val app: HomeApplication) : BroadcastReceiver() {
    private val sessions = mutableMapOf<Int, String>()
    private val installer = app.packageManager.packageInstaller
    private val callback = object : PackageInstaller.SessionCallback() {
        override fun onCreated(id: Int) {
            val session = installer.getSessionInfo(id) ?: return
            if (session.user != Process.myUserHandle()) return
            sessions[id] = session.appPackageName ?: return
            onProgressChanged(id, session.progress)
        }

        override fun onProgressChanged(id: Int, progress: Float) {
            val pkg = sessions[id] ?: return
            app.updateProgress(mapOf(pkg to (progress * 100).toInt().coerceIn(0, 99)))
        }

        override fun onFinished(id: Int, success: Boolean) {
            val pkg = sessions.remove(id) ?: return
            if (success) app.initialize(setOf(pkg))
            app.updateProgress(mapOf(pkg to -100))
        }

        override fun onBadgingChanged(id: Int) = onCreated(id)
        override fun onActiveChanged(id: Int, active: Boolean) {
            if (active && id !in sessions) onCreated(id)
        }
    }

    fun register() {
        app.registerReceiver(this, IntentFilter(AppWidgetManager.ACTION_APPWIDGET_HOST_RESTORED), Context.RECEIVER_NOT_EXPORTED)
        if (BuildConfig.FLAVOR != "system") return
        app.registerReceiver(this, IntentFilter(PROGRESS), "miui.permission.USE_INTERNAL_GENERAL_API",
            null, Context.RECEIVER_EXPORTED)
        app.registerReceiver(this, IntentFilter().apply {
            addAction(BADGE)
            addAction(CLEAR)
            addAction(BADGE_ALLOWED)
            addAction(HD_ICONS)
            addAction(THEME)
        }, Context.RECEIVER_EXPORTED)
        runCatching {
            installer.registerSessionCallback(callback)
            app.getSystemService<LauncherApps>()?.allPackageInstallerSessions?.forEach { info ->
                if (info.user != Process.myUserHandle()) return@forEach
                val pkg = info.appPackageName ?: return@forEach
                sessions[info.sessionId] = pkg
                callback.onProgressChanged(info.sessionId, info.progress)
            }
        }.onFailure { android.util.Log.d("HomePackages", "Installer sessions unavailable") }
    }

    @Suppress("DEPRECATION") // A single key carries either a scalar value or a batch on different store versions.
    override fun onReceive(context: Context, intent: Intent) {
        val system = sentFromUid == Process.SYSTEM_UID || sentFromUid == Process.myUid()
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_HOST_RESTORED -> {
                if (intent.getIntExtra(AppWidgetManager.EXTRA_HOST_ID, -1) != 1024) return
                val old = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_OLD_IDS) ?: return
                val new = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: return
                if (old.size != new.size || new.isEmpty()) return
                val pending = goAsync()
                app.scope.launch {
                    try {
                        val owned = app.widgetHost.appWidgetIds.toSet()
                        val mapping = old.zip(new).filter { it.first > 0 && it.second in owned }.toMap()
                        if (mapping.isNotEmpty()) app.change { it.remapWidgets(mapping) }
                    } catch (error: Exception) {
                        android.util.Log.w("HomeWidgets", "Cannot restore widget bindings", error)
                    } finally {
                        pending.finish()
                    }
                }
            }
            PROGRESS -> {
                val values = intent.extras ?: return
                val packages = values[PROGRESS_PACKAGE]
                val statuses = values["android.intent.extra.update_progress_status"]
                val titles = values["android.intent.extra.update_application_progress_title"]
                val icons = values["android.intent.extra.update_application_progress_icon_uri"]
                val owner = values.getString("com.miui.home.extra.server_name") ?: sentFromPackage
                fun field(source: Any?, index: Int): String? = when (source) {
                    is String -> source.takeIf { index == 0 }
                    is Array<*> -> source.getOrNull(index) as? String
                    else -> null
                }
                val batch = mutableMapOf<String, Int>()
                val names = mutableMapOf<String, String>()
                val uris = mutableMapOf<String, String>()
                val size = if (packages is Array<*>) packages.size else 1
                for (index in 0 until size) {
                    val pkg = field(packages, index)?.takeIf { it.isNotBlank() } ?: continue
                    val status = when (statuses) {
                        is Int -> statuses
                        is IntArray -> statuses.getOrNull(index)
                        else -> null
                    } ?: continue
                    batch[pkg] = status
                    field(titles, index)?.takeIf { it.isNotBlank() }?.let { names[pkg] = it }
                    field(icons, index)?.takeIf { it.isNotBlank() }?.let { uris[pkg] = it }
                }
                app.updateProgress(batch, owner, names, uris)
            }
            BADGE, CLEAR, BADGE_ALLOWED -> {
                val sender = sentFromPackage ?: runCatching { miuiSender?.invoke(intent) as? String }.getOrNull()
                val systemUi = sender == "com.android.systemui"
                if (intent.action == BADGE_ALLOWED) {
                    if (!system && !systemUi) return
                    val pkg = intent.getStringExtra("app_packageName") ?: return
                    if (intent.getBooleanExtra("canShowNotify", true)) app.badgeStore.requestBadges(pkg)
                    else app.badgeStore.setCount(pkg, app.apps.serial(Process.myUserHandle()), 0)
                    return
                }
                val raw = intent.getStringExtra("android.intent.extra.update_application_component_name")
                    ?: intent.getStringExtra("appComponentName") ?: return
                val pkg = ComponentName.unflattenFromString(raw)?.packageName ?: raw.substringBefore('/')
                if (!system && !systemUi && sender != pkg) return
                val user = intent.getIntExtra("userId", -1)
                val owner = if ((system || systemUi) && user >= 0) UserHandle.getUserHandleForUid(user * 100000)
                    else Process.myUserHandle()
                val value = intent.getStringExtra("android.intent.extra.update_application_message_text").orEmpty()
                val count = when {
                    intent.action == CLEAR || value.isBlank() -> 0
                    !intent.getBooleanExtra("miui.intent.extra.application_show_corner", true) -> 0
                    value == "999+" -> 1000
                    else -> value.trimEnd('+').toIntOrNull() ?: 1
                }
                if (!app.badgeStore.accepts(pkg)) app.badgeStore.setCount(pkg, app.apps.serial(owner), count)
            }
            THEME, HD_ICONS -> if (system || sentFromPackage in setOf("com.xiaomi.market", "com.android.thememanager")) {
                app.initialize()
            }
        }
    }

    companion object {
        private const val PROGRESS = "miui.intent.action.APPLICATION_PROGRESS_UPDATE"
        private const val BADGE = "android.intent.action.APPLICATION_MESSAGE_UPDATE"
        private const val BADGE_ALLOWED = "com.android.systemui.CAN_SHOW_BADGE"
        private val miuiSender by lazy { runCatching { Intent::class.java.getMethod("getSender") }.getOrNull() }
        private const val CLEAR = "action_home_clear_application_message"
        private const val HD_ICONS = "com.xiaomi.market.ACTION_HD_ICON_UPDATE"
        private const val THEME = "miui.intent.action.THEME_CHANGED"
    }
}
