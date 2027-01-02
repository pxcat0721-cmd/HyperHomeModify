package com.miui.home.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.model.HomeState
import com.miui.home.model.Preference
import com.miui.home.model.foldableDevice
import com.miui.home.model.internationalBuild
import com.miui.home.model.isLauncherTablet
import com.miui.home.model.populateLaptop
import com.miui.home.model.tabletGrid
import com.miui.home.model.tabletLayout
import com.miui.home.model.ShortcutVisibility
import com.miui.home.model.withHiddenIcons
import com.miui.home.model.predictionKey
import kotlin.math.roundToInt

private const val MONOCHROME = "key_monochrome"
private const val OPEN_PA_KEY = "open_personal_assistant"
internal const val SWITCH_PA_KEY = "switch_personal_assistant"
internal const val PA_MIUI = "personal_assistant_miui"
internal const val PA_GOOGLE = "personal_assistant_google"
internal const val PA_NONE = "personal_assistant_none"
private const val MONOCHROME_COLOR = "key_monochrome_color"

internal fun Context.setIconBackground(color: Int): Boolean = runCatching {
    val resolver = contentResolver
    val previous = Settings.System.getString(resolver, MONOCHROME_COLOR)
    if (!Settings.System.putInt(resolver, MONOCHROME_COLOR, color)) return false
    val enabled = if (color == 0) 0 else 1
    val applied = runCatching { Settings.System.putInt(resolver, MONOCHROME, enabled) }.getOrDefault(false)
    if (!applied && Settings.System.getInt(resolver, MONOCHROME_COLOR, 0) == color) {
        Settings.System.putString(resolver, MONOCHROME_COLOR, previous)
    }
    applied
}.getOrDefault(false)

fun Context.assistantSettings(): Intent? {
    val request = Intent(Intent.ACTION_VIEW, Uri.parse("pa://settings"))
        .setPackage("com.miui.personalassistant")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        .putExtra("is_simplified_key", true)
    if (request.resolveActivity(packageManager) != null) return request
    request.data = Uri.parse("pa://common_settings")
    request.putExtra("param_setting_key", "fragment_privacy_setting")
    return request.takeIf { it.resolveActivity(packageManager) != null }
}

// MI Settings owns the device-wide font, navigation and accessibility changes.
internal fun Context.requestSimpleMode(): Boolean {
    if (BuildConfig.FLAVOR != "system") return false
    val action = Intent("com.xiaomi.action.DESKTOP_LAUNCH_ELDERLY_MODE")
        .setClassName("com.xiaomi.misettings", "com.xiaomi.easymode.EasyModeReceiver")
    if (checkSelfPermission("com.xiaomi.misettings.permission.EASYMODE") == PackageManager.PERMISSION_GRANTED &&
        packageManager.queryBroadcastReceivers(action, 0).isNotEmpty()) {
        if (runCatching { sendBroadcast(action) }.isSuccess) return true
    }
    val page = Intent("com.xiaomi.action.ENTER_ELDERLY_MODE").setPackage("com.xiaomi.misettings")
    return runCatching { startActivity(page) }.isSuccess
}

/** Shared settings are also edited directly by Settings, Themes and App Vault. */
internal fun Context.contentCenterInstalled(): Boolean = runCatching {
    packageManager.getApplicationInfo("com.miui.newhome", 0).enabled
}.getOrDefault(false)

private fun Context.defaultSlideUpGesture(): String = when {
    !foldableDevice && contentCenterInstalled() -> "content_center"
    internationalBuild -> "global_search"
    else -> "no_action"
}

class SystemPreferences(private val app: HomeApplication) {
    private val resolver get() = app.contentResolver
    private val tablet by lazy { app.isLauncherTablet() }
    private val launcherPrefs by lazy {
        app.createDeviceProtectedStorageContext().getSharedPreferences("launcher_sharedpreference", Context.MODE_PRIVATE)
    }
    private val mapping = mapOf(
        "miui_home_lock_screen_cells" to Preference.LOCK,
        "lock_screen_mode" to Preference.DOUBLE_TAP,
        "miui_recents_show_mem_info" to Preference.MEMORY,
        "miui_home_enable_auto_fill_empty_cells" to Preference.FILL,
        OPEN_PA_KEY to Preference.ASSISTANT,
        "com.miui.home.preferences.launcher_slideup_gesture" to Preference.UP,
        "com.miui.home.preferences.launcher_pulldown_gesture" to Preference.DOWN,
        Preference.SEARCH to Preference.SEARCH,
        Preference.DOCK_ASSISTANT to Preference.DOCK_ASSISTANT,
        Preference.DOCK_SEARCH to Preference.DOCK_SEARCH,
        Preference.SPEED to Preference.SPEED
    )
    private val drawerPrefs by lazy {
        app.createDeviceProtectedStorageContext().getSharedPreferences("allapps", Context.MODE_PRIVATE)
    }
    private val drawerKeys = mapOf(
        "recommend_app_enable" to Preference.SHOW_SUGGESTIONS,
        "app_category_enable" to Preference.DRAWER_CATEGORIES,
        "auto_add_app_shortcut" to Preference.ADD_TO_HOME,
        Preference.COLOR_FILTER to Preference.COLOR_FILTER,
        Preference.COLOR_ANIMATION to Preference.COLOR_ANIMATION,
    )
    private val keys = mapping.keys + listOf(ALL_LABELS, WIDGET_LABELS, ShortcutVisibility.KEY,
        BLUR_PACKAGES, TASK_STYLE, RECOMMEND_APPS, ELDERLY_MODE, DESKTOP_MODE)
    private val assistantMirrors = mapOf(
        "consistency_open_personal_assistant" to OPEN_PA_KEY,
        "consistency_switch_personal_assistant" to SWITCH_PA_KEY,
    )
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            val key = uri?.lastPathSegment ?: return
            if (key == MONOCHROME || key == MONOCHROME_COLOR) return refreshIconBackground()
            // Global App Vault publishes changes through the consistency keys.
            assistantMirrors[key]?.let { target ->
                val source = Settings.System.getString(resolver, key) ?: return
                if (Settings.System.getString(resolver, target) != source) {
                    runCatching { Settings.System.putString(resolver, target, source) }
                        .onFailure { Log.w("HomeSettings", "Cannot mirror App Vault selection", it) }
                }
                return
            }
            if (app.state.value == null) return
            if (key == SWITCH_PA_KEY) {
                val enabled = when (Settings.System.getString(resolver, key)) {
                    PA_NONE -> false
                    PA_MIUI, PA_GOOGLE -> true
                    else -> return
                }
                app.set(Preference.ASSISTANT, enabled.toString())
                return
            }
            if (key !in keys) return
            app.edit { state ->
                val next = read(state, key)
                if (key == ELDERLY_MODE) read(next, DESKTOP_MODE) else next
            }
        }
    }

    private fun refreshIconBackground() {
        val color = if (Settings.System.getInt(resolver, MONOCHROME, 0) == 1) {
            Settings.System.getLong(resolver, MONOCHROME_COLOR, 0L).toInt()
        } else 0
        app.apps.iconBackgroundChanged(color)
    }

    fun observe() {
        if (BuildConfig.FLAVOR != "system") return
        val visibility = Uri.parse("content://com.miui.securitycenter.provider/update_privacyapps_icon")
        resolver.registerContentObserver(visibility, true, object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = app.initialize()
        })
        for (key in keys + assistantMirrors.keys + listOf(SWITCH_PA_KEY, MONOCHROME, MONOCHROME_COLOR)) {
            val uri = when (key) {
                ShortcutVisibility.KEY -> Settings.Secure.getUriFor(key)
                TASK_STYLE, RECOMMEND_APPS -> Settings.Global.getUriFor(key)
                else -> Settings.System.getUriFor(key)
            }
            resolver.registerContentObserver(uri, false, observer)
        }
        refreshIconBackground()
    }

    fun initial(state: HomeState): HomeState {
        if (BuildConfig.FLAVOR != "system") return state
        val synchronized = keys.fold(state, ::read)
        if (synchronized.simple != state.simple) syncSimpleNavigation(state, synchronized)
        if (tablet) syncLaptopNavigation(synchronized.laptop)
        val stock = app.createDeviceProtectedStorageContext()
            .getSharedPreferences("launcher_sharedpreference", Context.MODE_PRIVATE)
        val preferences = synchronized.preferences.toMutableMap()
        val provider = Settings.System.getString(resolver, SWITCH_PA_KEY)
            ?: Settings.System.getString(resolver, "consistency_switch_personal_assistant")
        if (provider == PA_NONE) {
            preferences[Preference.ASSISTANT] = "false"
        }
        if (tablet) {
            for (key in listOf(Preference.DOCK_ASSISTANT, Preference.DOCK_SEARCH)) {
                val enabled = stock.all["${key}_sp_mirror"] as? Boolean ?: continue
                preferences.putIfAbsent(key, enabled.toString())
            }
        }
        (stock.all[PULL_DOWN_MIRROR] as? String)
            ?.takeIf { it in Preference.choices.getValue(Preference.DOWN) }
            ?.let { preferences.putIfAbsent(Preference.DOWN, it) }
        Preference.pageEffects[stock.all[PAGE_EFFECT]?.toString()]?.let { preferences[Preference.EFFECT] = it }
        val options = drawerPrefs.all
        for ((key, name) in drawerKeys) {
            val enabled = options[key] as? Boolean ?: continue
            preferences.putIfAbsent(name, enabled.toString())
        }
        (options["letter_fast_scroller_enable"] as? Boolean)?.let { letters ->
            preferences.putIfAbsent(Preference.DRAWER_SCROLL, if (letters) "letters" else "bar")
        }
        (options["color_mode"] as? String)?.lowercase()?.takeIf {
            it in Preference.choices.getValue(Preference.DRAWER_COLOR)
        }?.let { mode ->
            preferences.putIfAbsent(Preference.DRAWER_COLOR, mode)
            val alpha = (options["background_alpha"] as? Int)?.coerceIn(0, 255)
            if (mode != "system" && alpha != null) preferences.putIfAbsent(Preference.DRAWER_ALPHA, (alpha / 255f).toString())
        }
        for (space in listOf(state.workspace) + state.savedLayouts.values) {
            for (item in space.items) {
                if (!item.isFolder) continue
                val key = predictionKey(item.id)
                if (key !in preferences && stock.contains(key)) {
                    preferences[key] = stock.all[key].toString()
                }
            }
        }
        return synchronized.copy(preferences = preferences)
    }

    private fun read(state: HomeState, key: String): HomeState {
        if (key == DESKTOP_MODE) return tabletState(state)
        if (key == ELDERLY_MODE) {
            val enabled = Settings.System.getInt(resolver, key, 0) == 1
            if (enabled == state.simple) return state
            if (enabled && state.laptop) return read(tabletState(state, leave = true), key)
            if (!enabled) {
                val previous = state.preferences[Preference.BEFORE_SIMPLE]
                    ?: if (state.savedLayouts["desktop"] == null && "drawer" in state.savedLayouts) "drawer" else "desktop"
                val restored = state.setting(Preference.MODE, previous) ?: return state
                return restored.copy(preferences = restored.preferences - BEFORE_NAVIGATION)
            }
            // Old builds saved a reflowed desktop in place of the separate
            // contacts workspace. Prefer the phone's own layout on migration.
            val legacy = state.savedLayouts["elderlyMan"]?.quickCallPage == null
            val imported = if (legacy) app.database.stockSimpleLayout() else null
            val source = if (imported == null) state else state.copy(
                savedLayouts = state.savedLayouts + ("elderlyMan" to imported))
            val activated = source.setting(Preference.MODE, "elderlyMan") ?: return state
            val navigation = Settings.Global.getInt(resolver, GESTURE_NAVIGATION, -1)
            if (navigation !in 0..1) return activated
            return activated.copy(preferences = activated.preferences + (BEFORE_NAVIGATION to navigation.toString()))
        }
        if (key == ShortcutVisibility.KEY) {
            val value = Settings.Secure.getString(resolver, key) ?: return state
            val hidden = ShortcutVisibility.parse(value) ?: return state
            val current = if (key in state.preferences) state.copy(preferences = state.preferences - key) else state
            return current.withHiddenIcons(hidden, app.catalog.value)
        }
        if (key == RECOMMEND_APPS) {
            val flag = Settings.Global.getInt(resolver, key, -1)
            if (flag !in 0..1) return state
            return state.setting(Preference.SHOW_SUGGESTIONS, (flag == 1).toString()) ?: state
        }
        if (key == TASK_STYLE) {
            val index = Settings.Global.getInt(resolver, key, -1)
            val style = if (tablet) Preference.tabletTaskStyles.getOrElse(index) { "vertical" }
                else Preference.taskStyles.getOrNull(index) ?: return state
            return state.setting(Preference.RECENTS, style) ?: state
        }
        val value = Settings.System.getString(resolver, key)
            ?: if (mapping[key] == Preference.UP) app.defaultSlideUpGesture() else return state
        if (key == BLUR_PACKAGES) {
            val names = value.split(',').map(String::trim).filter(String::isNotEmpty).toSet()
            if (names == state.entries(Preference.BLURRED)) return state
            return state.copy(preferences = state.preferences + (Preference.BLURRED to names.joinToString("\n")))
        }
        if (key == ALL_LABELS || key == WIDGET_LABELS) {
            val mode = when {
                Settings.System.getInt(resolver, ALL_LABELS, 0) == 1 -> "all"
                Settings.System.getInt(resolver, WIDGET_LABELS, 0) == 1 -> "widget_only"
                else -> "off"
            }
            return state.setting(Preference.NO_WORD, mode) ?: state
        }
        val name = mapping[key] ?: return state
        val decoded = if (name in Preference.toggles) (value == "1" || value == "true").toString() else value
        return state.setting(name, decoded) ?: state
    }

    internal fun tabletState(state: HomeState, leave: Boolean = false): HomeState {
        if (state.simple || BuildConfig.FLAVOR != "system" || !tablet && !state.laptop) return state
        val config = app.resources.configuration
        val landscape = config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val rtl = config.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val enabled = !leave && tablet && Settings.System.getInt(resolver, DESKTOP_MODE, 0) != 0
        val grid = tabletGrid(landscape, enabled)
        val next = state.tabletLayout(enabled, grid, rtl) { app.database.stockLaptopLayout(grid, rtl) }
        return if (next.laptop) next.populateLaptop(app.catalog.value, rtl) else next
    }

    // Persist both settings before changing either. A process restart in workbench mode
    // must restore the original navigation pair, including the previously hidden handle.
    private fun syncLaptopNavigation(active: Boolean) {
        if (!tablet) return
        val saved = launcherPrefs.contains(LAPTOP_SAVED)
        if (!active && !saved) return
        runCatching {
            val current = Settings.Global.getInt(resolver, GESTURE_NAVIGATION, 1)
            val line = Settings.Global.getInt(resolver, HIDE_LINE, 0)
            if (active && !saved) {
                check(launcherPrefs.edit().putBoolean(LAPTOP_SAVED, true)
                    .putBoolean(RESET_BUTTONS, current == 0).putBoolean(LINE_BEFORE_LAPTOP, line == 1).commit())
            }
            val gesture = if (!active && launcherPrefs.getBoolean(RESET_BUTTONS, false)) 0 else 1
            val hidden = if (active || launcherPrefs.getBoolean(LINE_BEFORE_LAPTOP, false)) 1 else 0
            if (active && hidden != line) check(Settings.Global.putInt(resolver, HIDE_LINE, hidden))
            if (gesture != current) check(Settings.Global.putInt(resolver, GESTURE_NAVIGATION, gesture))
            if (!active) {
                if (hidden != line) check(Settings.Global.putInt(resolver, HIDE_LINE, hidden))
                launcherPrefs.edit().remove(LAPTOP_SAVED).putBoolean(RESET_BUTTONS, false).apply()
            }
        }.onFailure { Log.w("HomeSettings", "Unable to synchronize workbench navigation", it) }
    }

    private fun syncSimpleNavigation(old: HomeState, updated: HomeState) {
        val previous = (if (updated.simple) updated else old).preferences[BEFORE_NAVIGATION]?.toIntOrNull() ?: return
        val mode = if (updated.simple) 0 else previous
        if (mode !in 0..1 || Settings.Global.getInt(resolver, GESTURE_NAVIGATION, -1) == mode) return
        runCatching { Settings.Global.putInt(resolver, GESTURE_NAVIGATION, mode) }
            .onFailure { Log.w("HomeSettings", "Unable to update simple mode navigation", it) }
    }

    fun sync(old: HomeState, updated: HomeState) {
        if (BuildConfig.FLAVOR != "system" || old.preferences == updated.preferences && old.workspace.grid == updated.workspace.grid) return
        val identity = Binder.clearCallingIdentity()
        try {
            if (old.laptop != updated.laptop) syncLaptopNavigation(updated.laptop)
            if (old.simple != updated.simple) syncSimpleNavigation(old, updated)
            syncDrawer(old, updated)
            for ((key, name) in mapping) {
                if (old.get(name) == updated.get(name)) continue
                val value = updated.get(name)
                if (name == Preference.UP && Settings.System.getString(resolver, key) == null &&
                    value == app.defaultSlideUpGesture()) continue
                if (name in Preference.toggles) {
                    val enabled = value == "true"
                    if (name == Preference.ASSISTANT && enabled && Settings.System.getString(resolver, SWITCH_PA_KEY) == PA_NONE) {
                        Settings.System.putString(resolver, SWITCH_PA_KEY, PA_MIUI)
                    }
                    if (name == Preference.DOCK_ASSISTANT || name == Preference.DOCK_SEARCH) {
                        launcherPrefs.edit().putBoolean("${name}_sp_mirror", enabled).apply()
                    }
                    if (Settings.System.getInt(resolver, key, -1) == (if (enabled) 1 else 0)) continue
                    putBoolean(key, enabled)
                    if (name == Preference.ASSISTANT) {
                        app.sendBroadcast(Intent("com.miui.home.action.PERSONAL_ASSISTANT_STATUS_CHANGED")
                            .setPackage("com.miui.personalassistant").putExtra("extra_pa_enabled", enabled))
                    }
                } else {
                    if (name == Preference.DOWN) {
                        launcherPrefs.edit().putString(PULL_DOWN_MIRROR, value).apply()
                    }
                    Settings.System.putString(resolver, key, value)
                }
            }
            if (old.get(Preference.RECENTS) != updated.get(Preference.RECENTS)) {
                val index = Preference.taskStyles.indexOf(updated.get(Preference.RECENTS))
                if (index >= 0 && index != Settings.Global.getInt(resolver, TASK_STYLE, -1)) {
                    Settings.Global.putInt(resolver, TASK_STYLE, index)
                }
            }
            if (old.get(Preference.BLURRED) != updated.get(Preference.BLURRED)) {
                val packages = updated.entries(Preference.BLURRED).joinToString(",")
                if (Settings.System.getString(resolver, BLUR_PACKAGES) != packages) {
                    Settings.System.putString(resolver, BLUR_PACKAGES, packages)
                }
            }
            if (old.hidden != updated.hidden) {
                val key = ShortcutVisibility.KEY
                val previous = Settings.Secure.getString(resolver, key)
                if (previous?.let(ShortcutVisibility::parse).orEmpty() != updated.hidden) {
                    Settings.Secure.putString(resolver, key, ShortcutVisibility.encode(updated.hidden, previous))
                }
                resolver.notifyChange(Uri.parse("content://${app.packageName}.app.hide/update_miui_hide_app_list"), null)
            }
            val labels = updated.get(Preference.NO_WORD)
            if (old.get(Preference.NO_WORD) != labels) {
                putBoolean(ALL_LABELS, labels == "all")
                if (!tablet) putBoolean(WIDGET_LABELS, labels == "widget_only")
            }
            if (old.get(Preference.EFFECT) != updated.get(Preference.EFFECT)) {
                val current = updated.get(Preference.EFFECT)
                val code = Preference.pageEffects.entries.first { it.value == current }.key
                app.createDeviceProtectedStorageContext()
                    .getSharedPreferences("launcher_sharedpreference", Context.MODE_PRIVATE)
                    .edit().putString(PAGE_EFFECT, code).apply()
            }
            if (old.mode != updated.mode && !updated.simple && !updated.laptop) {
                app.createDeviceProtectedStorageContext()
                    .getSharedPreferences("launcher_sharedpreference", Context.MODE_PRIVATE)
                    .edit().putBoolean("is_all_apps_drawer_mode_enable", updated.drawer).apply()
            }
            if (!updated.simple && !updated.laptop && (old.workspace.grid != updated.workspace.grid || old.iconScale != updated.iconScale)) {
                val values = app.createDeviceProtectedStorageContext()
                    .getSharedPreferences("launcher_sharedpreference", Context.MODE_PRIVATE).edit()
                if (old.workspace.grid != updated.workspace.grid && updated.workspace.grid.columns in 4..5) {
                    values.putInt("pref_key_layout_type", if (updated.workspace.grid.columns == 5) 2 else 1)
                }
                values.putFloat("icon_size_scale", updated.iconScale).apply()
            }
        } catch (error: SecurityException) {
            Log.w("HomeSettings", "System settings unavailable", error)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun syncDrawer(old: HomeState, updated: HomeState) {
        if (old.preferences == updated.preferences) return
        val editor = drawerPrefs.edit()
        for ((key, name) in drawerKeys) {
            if (old.enabled(name) != updated.enabled(name)) editor.putBoolean(key, updated.enabled(name))
        }
        if (old.get(Preference.DRAWER_SCROLL) != updated.get(Preference.DRAWER_SCROLL)) {
            val letters = updated.get(Preference.DRAWER_SCROLL) == "letters"
            editor.putBoolean("letter_fast_scroller_enable", letters)
            editor.putString("fast_scroller_style", if (letters) "preference_with_popup_item2" else "preference_with_popup_item1")
        }
        if (old.get(Preference.DRAWER_COLOR) != updated.get(Preference.DRAWER_COLOR) ||
            old.get(Preference.DRAWER_ALPHA) != updated.get(Preference.DRAWER_ALPHA)) {
            val mode = updated.get(Preference.DRAWER_COLOR)
            val opacity = updated.get(Preference.DRAWER_ALPHA).toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
            editor.putString("color_mode", mode.uppercase())
            editor.putInt("background_alpha", if (mode == "system") 0 else (opacity * 255).roundToInt())
        }
        editor.apply()
        if (old.enabled(Preference.SHOW_SUGGESTIONS) != updated.enabled(Preference.SHOW_SUGGESTIONS)) {
            val flag = if (updated.enabled(Preference.SHOW_SUGGESTIONS)) 1 else 0
            if (Settings.Global.getInt(resolver, RECOMMEND_APPS, -1) != flag) {
                Settings.Global.putInt(resolver, RECOMMEND_APPS, flag)
            }
        }
    }

    private fun putBoolean(name: String, enabled: Boolean) {
        Settings.System.putInt(resolver, name, if (enabled) 1 else 0)
    }

    companion object {
        private const val GESTURE_NAVIGATION = "force_fsg_nav_bar"
        private const val HIDE_LINE = "hide_gesture_line"
        private const val DESKTOP_MODE = "miui_dkt_mode"
        private const val LAPTOP_SAVED = "open_home_saved_laptop_navigation"
        private const val RESET_BUTTONS = "need_reset_to_navigation_bar_when_exit_laptop"
        private const val LINE_BEFORE_LAPTOP = "hide_gesture_line_before_laptop"
        private const val BEFORE_NAVIGATION = "navigation_before_simple"
        private const val PAGE_EFFECT = "pref_key_transformation_type"
        private const val ELDERLY_MODE = "elderly_mode"
        private const val RECOMMEND_APPS = "com.miui.home.setting_recommend_app"
        private const val TASK_STYLE = "task_stack_view_layout_style"
        private const val BLUR_PACKAGES = "miui_recents_privacy_thumbnail_blur"
        private const val ALL_LABELS = "miui_home_no_word_model"
        private const val WIDGET_LABELS = "miui_home_only_widget_no_word_model"
        private const val PULL_DOWN_MIRROR = "launcher_pulldown_gesture_sp_mirror"
    }
}
