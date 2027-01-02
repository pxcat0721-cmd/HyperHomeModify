package com.miui.home.launcher.badge

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.home
import com.miui.home.launcher.badgeKey
import com.miui.home.model.AppKey
import com.miui.home.model.Preference
import com.miui.home.provider.HomeProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class BadgeContentProvider : HomeProvider() {
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "setBadge" || arg == null) return null
        val packages = app.packageManager.getPackagesForUid(Binder.getCallingUid()) ?: return null
        if (arg !in packages || !app.badgeStore.accepts(arg)) return null
        val count = extras?.getInt("badge_count", 0)?.coerceAtLeast(0) ?: 0
        val user = Binder.getCallingUserHandle()
        val token = Binder.clearCallingIdentity()
        try {
            app.badgeStore.setCount(arg, app.apps.serial(user), count, persist = true)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
        return Bundle().apply { putBoolean("success", true) }
    }
}

class BadgeStore(private val app: HomeApplication) {
    private val storage = app.createDeviceProtectedStorageContext().getSharedPreferences("open_badges", Context.MODE_PRIVATE)
    private val current = MutableStateFlow(emptyMap<String, Int>())
    val counts = current.asStateFlow()
    private var notifications = emptyMap<String, Int>()
    private val messages = mutableMapOf<String, Int>()
    private var listener: BadgeListener? = null
    private var subscription: Job? = null
    private var lastLaunch: AppKey? = null
    internal val systemBadges by lazy {
        BuildConfig.FLAVOR == "system" && runCatching {
            app.packageManager.getApplicationInfo("com.android.systemui", PackageManager.GET_META_DATA)
                .metaData?.getBoolean("miui.sendBadgeBroadcastToLauncher") == true
        }.getOrDefault(false)
    }
    @Volatile private var providers = emptySet<String>()
    // Cloud policy and the initial SystemUI query are independent of the
    // workspace. Keep policy refreshes ordered on their own IO dispatcher.
    private val policyUpdates = Dispatchers.IO.limitedParallelism(1)
    private val cloud = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { app.scope.launch(policyUpdates) { loadProviders() } }
    }

    fun start() {
        if (BuildConfig.FLAVOR != "system") return
        app.scope.launch(policyUpdates) {
            loadProviders()
            requestBadges()
        }
        runCatching {
            val uri = Uri.parse("content://com.android.settings.cloud.CloudSettings/cloud_all_data/notify")
            app.contentResolver.registerContentObserver(uri, false, cloud)
        }.onFailure { Log.d("HomeBadges", "Cloud badge policy unavailable") }
    }

    private fun loadProviders() {
        val allowed = runCatching {
            val type = Class.forName("android.provider.MiuiSettings\$SettingsCloudData")
            val resolver = ContentResolver::class.java
            val text = String::class.java
            val enabled = type.getMethod("getCloudDataBoolean", resolver, text, text, java.lang.Boolean.TYPE)
                .invoke(null, app.contentResolver, "BadgeDecoupling", "enable", false) == true
            if (!enabled) return@runCatching emptySet<String>()
            val value = type.getMethod("getCloudDataString", resolver, text, text, text)
                .invoke(null, app.contentResolver, "BadgeDecoupling", "whitelist", "") as? String
            if (value.isNullOrBlank()) {
                setOf("com.facebook.katana", "com.facebook.wakizashi", "com.instagram.android", "com.whatsapp")
            } else value.split(',').map(String::trim).filter(String::isNotBlank).toSet()
        }.getOrDefault(emptySet())
        synchronized(this) {
            messages.keys.removeAll { it.substringBeforeLast('@') in providers }
            providers = allowed
            for ((key, count) in storage.all) {
                if (key.substringBeforeLast('@') in allowed && count is Int && count > 0) messages[key] = count
            }
            publish()
        }
    }

    fun accepts(pkg: String) = pkg in providers

    // IconSuperscriptManager requests the initial counts from SystemUI. Its
    // badge policy includes the per-app switch and the ROM's cloud rules.
    internal fun requestBadges(changedPackage: String? = null) {
        if (!systemBadges) return
        val intent = Intent("android.intent.action.APPLICATION_MESSAGE_QUERY")
            .setPackage("com.android.systemui")
            .putExtra("com.miui.extra_update_request_first_time", true)
        if (changedPackage != null) intent.putExtra("changed_show_badge_pkg", changedPackage)
        runCatching { app.sendBroadcast(intent) }
            .onFailure { Log.w("HomeBadges", "Badge query unavailable", it) }
    }

    internal fun launched(key: AppKey) {
        if (systemBadges) lastLaunch = key
    }

    internal fun onAppResumed() {
        val key = lastLaunch ?: return
        lastLaunch = null
        if (!accepts(key.packageName)) setCount(key.packageName, key.profile, 0)
    }

    @Synchronized
    fun setCount(pkg: String, profile: Long, count: Int, persist: Boolean = false) {
        val key = badgeKey(pkg, profile)
        if (count > 0) messages[key] = count else messages.remove(key)
        if (persist) {
            val editor = storage.edit()
            if (count > 0) editor.putInt(key, count) else editor.remove(key)
            editor.apply()
        }
        publish()
    }

    @Synchronized
    fun updateNotifications(values: Map<String, Int>) {
        notifications = values
        publish()
    }

    private fun publish() {
        current.value = notifications.filterKeys { it.substringBeforeLast('@') !in providers } + messages
    }

    fun connect() {
        if (subscription != null || BuildConfig.FLAVOR != "system" || systemBadges) return
        if (app.checkSelfPermission("android.permission.STATUS_BAR_SERVICE") != PackageManager.PERMISSION_GRANTED) return
        val component = ComponentName(app, BadgeListener::class.java)
        if (app.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component)) return
        subscription = app.scope.launch(Dispatchers.Main.immediate) {
            app.state.filterNotNull().map { it.enabled(Preference.BADGES) }.distinctUntilChanged().collect { enabled ->
                if (enabled) listener = BadgeListener().takeIf { it.attach(app, component) }
                else detach()
            }
        }
    }

    private fun detach() {
        listener?.detach()
        listener = null
    }

    fun disconnect() {
        subscription?.cancel()
        subscription = null
        detach()
    }
}

class BadgeListener : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())
    private var owner: HomeApplication? = null
    private val app get() = owner ?: home
    private val update = Runnable { refresh() }

    fun attach(application: HomeApplication, component: ComponentName): Boolean {
        owner = application
        return runCatching {
            NotificationListenerService::class.java.getMethod("registerAsSystemService",
                Context::class.java, ComponentName::class.java, Integer.TYPE)
                .invoke(this, application, component, Process.myUid() / 100000)
        }.onFailure { Log.w("HomeBadges", "Badge listener unavailable", it) }.isSuccess
    }

    fun detach() {
        main.removeCallbacks(update)
        runCatching {
            NotificationListenerService::class.java.getMethod("unregisterAsSystemService").invoke(this)
        }.onFailure { Log.d("HomeBadges", "Badge listener already disconnected") }
        app.badgeStore.updateNotifications(emptyMap())
    }

    override fun onListenerConnected() {
        Log.d("HomeBadges", "Notification ranking connected")
        schedule()
    }

    override fun onListenerDisconnected() {
        main.removeCallbacks(update)
        app.badgeStore.updateNotifications(emptyMap())
    }

    override fun onNotificationPosted(notification: StatusBarNotification) = schedule()
    override fun onNotificationRemoved(notification: StatusBarNotification) = schedule()
    override fun onNotificationRankingUpdate(rankingMap: RankingMap) = schedule()

    private fun schedule() {
        main.removeCallbacks(update)
        main.postDelayed(update, 80)
    }

    private fun refresh() {
        if (app.badgeStore.systemBadges) return
        val ranking = Ranking()
        val order = currentRanking ?: return
        val visible = runCatching { activeNotifications }.getOrNull() ?: return
        val counts = mutableMapOf<String, Int>()
        for (notice in visible) {
            if (!notice.isClearable || notice.isOngoing || notice.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) continue
            if (!order.getRanking(notice.key, ranking) || !ranking.canShowBadge()) continue
            val key = badgeKey(notice.packageName, app.apps.serial(notice.user))
            val amount = notice.notification.number.coerceIn(1, 1000)
            counts[key] = ((counts[key] ?: 0) + amount).coerceAtMost(1000)
        }
        app.badgeStore.updateNotifications(counts)
    }
}
