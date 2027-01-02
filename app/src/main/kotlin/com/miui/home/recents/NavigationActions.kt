package com.miui.home.recents

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.HomeHaptics
import com.miui.home.R
import com.miui.home.model.internationalBuild
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.xmlpull.v1.XmlPullParser

enum class NavTrigger(val key: String, val label: Int, val source: String) {
    LONG_PRESS("NavLongPress", R.string.nav_long_press, "long_press_fullscreen_gesture_line"),
    DOUBLE_TAP("NavDoubleClick", R.string.nav_double_tap, "double_click_full_screen_gesture_line"),
    EDGE_HOLD("SideSlideHold", R.string.nav_edge_hold, "home_intentional_ball");

    internal fun defaultAction(international: Boolean, voiceVersion: Int): String = when (this) {
        LONG_PRESS -> when {
            international -> "launch_google_search"
            voiceVersion >= 5 -> "VoiceAssistantVoiceInput"
            else -> "VoiceAssistantScreenRecognizer"
        }
        DOUBLE_TAP -> if (international) "" else "VoiceAssistant"
        EDGE_HOLD -> ""
    }
}

data class NavAction(
    val id: String, val label: String, val trigger: NavTrigger, val component: ComponentName? = null,
    val action: String = Intent.ACTION_ASSIST, val extras: Map<String, String> = emptyMap(),
)

data class NavOptions(
    val actions: List<NavAction> = emptyList(),
    val selected: Map<NavTrigger, String> = emptyMap(),
    val lineWidth: Float = 0f,
    val hidden: Boolean = false,
    val buttons: Boolean = false,
    val confirmation: Boolean = true,
) {
    fun selected(trigger: NavTrigger) = actions.find { it.trigger == trigger && it.id == selected[trigger] }
}

class NavigationActions(private val app: HomeApplication) {
    private val resolver get() = app.contentResolver
    private val current = MutableStateFlow(NavOptions())
    val options = current.asStateFlow()
    private val settings = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }
    @Volatile var recordAreaHeight = 0
        private set

    fun observe() {
        if (BuildConfig.FLAVOR != "system") return
        NavTrigger.entries.forEach {
            val uri = if (it == NavTrigger.EDGE_HOLD) Settings.Global.getUriFor(it.key) else Settings.Secure.getUriFor(it.key)
            resolver.registerContentObserver(uri, false, settings)
        }
        listOf("force_fsg_nav_bar", "hide_gesture_line", "decoration_bottom_width", "show_mistake_touch_toast").forEach {
            resolver.registerContentObserver(Settings.Global.getUriFor(it), false, settings)
        }
        refresh()
    }

    fun refresh() {
        if (BuildConfig.FLAVOR != "system") return
        app.scope.launch {
            val dock = SidebarOverlay.action(app)
            val voiceVersion = runCatching {
                app.packageManager.getApplicationInfo(VOICE, PackageManager.GET_META_DATA)
                    .metaData?.getInt("ShortcutKeyWakeUpVersion") ?: 0
            }.getOrDefault(0)
            val shortcuts = buildList {
                if (dock != null) add(dock)
                addAll(runCatching { readActions() }.getOrDefault(emptyList()))
                if (internationalBuild && supportsContextualSearch()) {
                    add(NavAction(CIRCLE, app.getString(R.string.nav_circle_search), NavTrigger.LONG_PRESS))
                }
            }
            val selected = NavTrigger.entries.associateWith { trigger ->
                if (trigger == NavTrigger.EDGE_HOLD) {
                    Settings.Global.getString(resolver, trigger.key) ?: dock?.id.orEmpty()
                } else Settings.Secure.getString(resolver, trigger.key)
                    ?: trigger.defaultAction(internationalBuild, voiceVersion)
            }
            val width = Settings.Global.getFloat(resolver, "decoration_bottom_width", 0f)
                .takeIf { it > 0 } ?: app.resources.displayMetrics.widthPixels * .33f
            current.value = NavOptions(shortcuts, selected, width,
                hidden = Settings.Global.getInt(resolver, "hide_gesture_line", 0) == 1,
                buttons = Settings.Global.getInt(resolver, "force_fsg_nav_bar", 1) == 0,
                confirmation = Settings.Global.getInt(resolver, "show_mistake_touch_toast", 1) != 0)
            if (current.value.selected(NavTrigger.LONG_PRESS)?.id == "VoiceAssistantVoiceInput") {
                recordAreaHeight = runCatching {
                    resolver.call(VOICE_PROVIDER, "getRecordAreaHeight", null, null)
                        ?.getInt("record_area_height_px", 0) ?: 0
                }.getOrDefault(0)
            }
        }
    }

    fun select(trigger: NavTrigger, id: String) {
        if (id != "none" && current.value.actions.none { it.id == id && it.trigger == trigger }) return
        val value = if (id == "none") "None" else id
        val saved = runCatching {
            if (trigger == NavTrigger.EDGE_HOLD) Settings.Global.putString(resolver, trigger.key, value)
            else Settings.Secure.putString(resolver, trigger.key, value)
        }.getOrDefault(false)
        if (!saved) app.toast(R.string.save_failed)
    }

    private fun readActions(): List<NavAction> {
        val resources = app.packageManager.getResourcesForApplication(VOICE)
        val xmlId = resources.getIdentifier("entity_config", "xml", VOICE)
        if (xmlId == 0) return emptyList()
        val result = mutableListOf<NavAction>()
        resources.getXml(xmlId).use { xml ->
            fun attr(name: String) = xml.getAttributeValue(null, name).orEmpty()
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != XmlPullParser.START_TAG || xml.name != "entity") continue
                val id = attr("entityType")
                if (id !in SUPPORTED || attr("launchType") != "Service") continue
                val region = attr("regionType")
                if (region.isNotEmpty() && region != "all" && region != if (internationalBuild) "global" else "cn") continue
                val trigger = NavTrigger.entries.find { it.key == attr("triggerType") } ?: continue
                val labelId = resources.getIdentifier(attr("title"), "string", VOICE)
                if (labelId == 0) continue
                val extras = attr("functionType").split('|').zip(attr("functionName").split('|'))
                    .filter { it.first.isNotBlank() }.toMap()
                if (xml.nextTag() != XmlPullParser.START_TAG || xml.name != "launchParams" || attr("packageName") != VOICE) continue
                val target = ComponentName.createRelative(VOICE, attr("className"))
                val info = runCatching { app.packageManager.getServiceInfo(target, 0) }.getOrNull() ?: continue
                if (!info.enabled || !info.exported) continue
                result += NavAction(id, resources.getString(labelId), trigger, target,
                    attr("actionName").ifBlank { Intent.ACTION_ASSIST }, extras)
            }
        }
        return result
    }

    fun invoke(action: NavAction): Boolean {
        if (app.systemUiFlags.value and (8L or 64L or 1024L) != 0L) return false
        if (action.id == CIRCLE && action.trigger == NavTrigger.LONG_PRESS) return contextualSearch()
        if (action.component?.packageName != VOICE) return false
        val request = Intent(action.action).setComponent(action.component)
            .putExtra("mirim_service_boost", true)
            .putExtra("triggerType", action.trigger.key)
            .putExtra("triggerFrom", "MiuiHome")
            .putExtra("voice_assist_start_from_key", action.trigger.source)
            .putExtra("gesture_event_timestamp", System.currentTimeMillis())
        action.extras.forEach { (name, value) -> request.putExtra(name, value) }
        return runCatching { app.startService(request) != null }
            .onFailure { Log.w("HomeGestures", "Navigation shortcut unavailable", it) }.getOrDefault(false)
    }

    // Matches HyperOS 4 (8.01.03.1675) IntentBallHelper::start_voice_service:
    // VoiceService dispatches home_intentional_ball / _up / _cancel via voice_assist_function_key
    // and correlates the xiaoai_ball_ready ContentProvider callback with voice_assist_session.
    fun invokeIntentBall(action: NavAction?, functionKey: String, session: String): Boolean {
        if (functionKey == INTENT_BALL_START && app.systemUiFlags.value and (8L or 64L or 1024L) != 0L) return false
        val target = action?.component?.takeIf { it.packageName == VOICE } ?: VOICE_SERVICE
        val intentAction = action?.action?.ifBlank { Intent.ACTION_ASSIST } ?: Intent.ACTION_ASSIST
        val request = Intent(intentAction).setComponent(target)
            .putExtra("mirim_service_boost", true)
            .putExtra("triggerType", NavTrigger.EDGE_HOLD.key)
            .putExtra("triggerFrom", "MiuiHome")
            .putExtra("voice_assist_start_from_key", INTENT_BALL_START)
            .putExtra("voice_assist_function_key", functionKey)
            .putExtra("voice_assist_session", session)
            .putExtra("gesture_event_timestamp", System.currentTimeMillis())
        return runCatching { app.startService(request) != null }
            .onFailure { Log.w("HomeGestures", "Intent ball service unavailable ($functionKey)", it) }
            .getOrDefault(false)
    }

    private fun supportsContextualSearch() =
        app.packageManager.hasSystemFeature("android.software.contextualsearch") ||
            app.packageManager.hasSystemFeature("com.google.android.feature.CONTEXTUAL_SEARCH")

    private fun contextualSearch(): Boolean = runCatching {
        if (!supportsContextualSearch() || app.systemUiFlags.value == 1342177284L) return false
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        if (app.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName !=
            app.packageName) return false
        val activity = app.launcherWindow?.get()?.context as? android.app.Activity
        if (activity?.isInMultiWindowMode == true) return false
        val type = Class.forName("android.app.contextualsearch.ContextualSearchManager")
        val service = app.getSystemService(type) ?: return false
        val entry = type.getField("ENTRYPOINT_LONG_PRESS_NAV_HANDLE").getInt(null)
        type.getMethod("startContextualSearch", Integer.TYPE).invoke(service, entry)
        app.haptics.play(HomeHaptics.Effect.LIGHT)
        true
    }.onFailure { Log.w("HomeGestures", "Contextual search unavailable", it) }.getOrDefault(false)

    // The assistant owns the voice session. Home only relays the finger's region and lift.
    fun sendRegion(action: String, inside: Boolean) {
        val event = Bundle().apply {
            putString("action", action)
            putBoolean("in_record_area", inside)
            putLong("gesture_event_timestamp", System.currentTimeMillis())
        }
        app.scope.launch {
            runCatching { resolver.call(VOICE_PROVIDER, "gestureLineRecordEvent", null, event) }
                .onFailure { Log.w("HomeGestures", "Assistant gesture event unavailable", it) }
        }
    }

    companion object {
        const val INTENT_BALL_ID = "VoiceAssistantIntentBall"
        const val INTENT_BALL_START = "home_intentional_ball"
        const val INTENT_BALL_UP = "home_intentional_ball_up"
        const val INTENT_BALL_CANCEL = "home_intentional_ball_cancel"
        private const val VOICE = "com.miui.voiceassist"
        private val VOICE_SERVICE = ComponentName(VOICE, "com.xiaomi.voiceassistant.VoiceService")
        private const val CIRCLE = "launch_google_search"
        private val VOICE_PROVIDER = Uri.parse("content://com.miui.voiceassist.contentprovider.GlobalContentProvider")
        private val SUPPORTED = setOf("VoiceAssistant", "VoiceAssistantVoiceInput", "VoiceAssistantScreenRecognizer", INTENT_BALL_ID)
    }
}
