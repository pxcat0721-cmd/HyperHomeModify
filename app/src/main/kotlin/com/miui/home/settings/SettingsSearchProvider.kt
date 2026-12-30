package com.miui.home.settings

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import com.miui.home.R
import com.miui.home.provider.HomeProvider

class SettingsSearchProvider : HomeProvider() {
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val rows = MatrixCursor(arrayOf("title", "summaryOn", "summaryOff", "keywords", "iconResId",
            "intentAction", "intentTargetPackage", "intentTargetClass", "uriString", "extras", "other"))
        fun add(title: Int, action: String = ".Setting", root: Int? = null, vararg aliases: Int) {
            val label = app.getString(title)
            val summary = buildList {
                add(app.getString(R.string.home))
                if (root != null && title != root) add(app.getString(root))
            }.joinToString("/")
            val keywords = (listOf(label) + aliases.map(app::getString)).distinct().joinToString(";")
            rows.newRow().add("title", label).add("keywords", keywords)
                .add("summaryOn", summary)
                .add("iconResId", R.drawable.ic_launcher)
                .add("intentTargetPackage", app.packageName).add("intentAction", app.packageName + action)
        }
        add(R.string.home_settings)
        add(R.string.personal_assistant, ".action.LAUNCHER_PERSONAL_ASSISTANT_SETTING", null,
            R.string.home_switch_personal_assistant)
        add(R.string.fill_gaps)
        add(R.string.down)
        add(R.string.lock_full)
        add(R.string.double_tap)
        add(R.string.no_word)
        add(R.string.custom_layout)
        add(R.string.dock_bar)
        add(R.string.speed)
        val modes = ".action.ALL_APPS_SETTINGS"
        add(R.string.mode, modes)
        add(R.string.classic, modes, R.string.mode)
        add(R.string.drawer, modes, R.string.mode)
        add(R.string.simple, modes, R.string.mode)
        add(R.string.drawer_cats, ".action.CATEGORY_SETTINGS", R.string.drawer)
        add(R.string.drawer_bg, ".action.DRAWER_COLOR_SETTINGS", R.string.drawer)
        add(R.string.drawer_suggest, modes, R.string.drawer)
        add(R.string.drawer_add, modes, R.string.drawer)
        add(R.string.drawer_scroll, modes, R.string.drawer)
        add(R.string.drawer_color_search, modes, R.string.drawer)
        add(R.string.drawer_color_animation, modes, R.string.drawer)
        if (com.miui.home.model.internationalBuild) add(R.string.drawer_search, modes, R.string.drawer)
        add(R.string.search_settings, ".action.SEARCH_SETTINGS", null, R.string.search, R.string.global_search,
            R.string.search_min, R.string.search_large)
        add(R.string.icon_settings, ".action.ICON_CUSTOMIZE")
        add(R.string.hidden_apps, ".settings.action.ALL_HIDE_APP_SETTINGS")
        add(R.string.restore_apps, ".settings.action.DELETED_SYSTEM_APPS_SETTINGS")
        val recent = ".recents.task_stack_view_layout_style"
        add(R.string.recents_style, recent)
        add(R.string.show_memory, recent, R.string.recents_style)
        add(R.string.blur_preview, recent, R.string.recents_style)
        val navigation = ".action.navigation_bar_type_settings"
        add(R.string.system_navigation, navigation)
        add(R.string.gesture_navigation, navigation, R.string.system_navigation)
        add(R.string.buttons_navigation, navigation, R.string.system_navigation)
        add(R.string.nav_mistake, navigation, R.string.system_navigation)
        add(R.string.nav_hide, navigation, R.string.system_navigation)
        add(R.string.gesture_tutorial, navigation, R.string.system_navigation)
        for (trigger in app.navigationActions.options.value.actions.map { it.trigger }.distinct()) {
            add(trigger.label, navigation, R.string.system_navigation)
        }
        add(R.string.nav_position, ".action.navigation_position")
        return rows
    }
}
