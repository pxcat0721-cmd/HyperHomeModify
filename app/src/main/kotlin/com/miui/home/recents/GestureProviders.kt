package com.miui.home.recents

import android.app.ActivityManager
import android.content.ComponentName
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import com.miui.home.provider.HomeProvider
import kotlinx.coroutines.flow.update

/** The app-facing gesture protocol also covers pickers that never own a recents card. */
internal object AppGestureOwners {
    private val assistant = buildSet {
        for (pkg in listOf("com.miui.personalassistant", "com.mi.globalminusscreen")) {
            add("$pkg.picker.business.home.pages.PickerHomeActivity")
            add("$pkg.picker.business.home.pages.PickerSearchActivity")
            add("$pkg.picker.business.list.activity.PickerAppListActivity")
            add("$pkg.picker.business.list.activity.PickerMaMlListActivity")
            add("$pkg.picker.business.detail.PickerDetailActivity")
            add("$pkg.maml.EditMamlWidgetActivity")
        }
    }
    private val phone = assistant + setOf(
        "com.miui.personalassistant.maml.edit.EditMamlActivity",
        "com.miui.personalassistant.picker.business.filter.PickerReplaceWidgetActivity",
        "com.personalizedEditor.activity.WallpaperEffectDialogActivity",
        "com.android.thememanager.activity.LargeIconPickerActivity",
        "com.android.thememanager.activity.ai.AiWallpaperListHomeEditPickerActivity",
        "com.android.thememanager.activity.SuperWallpaperListHomeEditPickerActivity",
        "com.android.thememanager.settings.WallpaperMiuiTabHomeEditPickerActivity",
        "com.android.thememanager.settings.ThemeAndWallpaperHomeEditPickerSettingActivity",
    )
    private val tablet = assistant.filterTo(mutableSetOf()) { it.startsWith("com.miui.personalassistant.") } + setOf(
        "com.xiaomi.voiceassistant.mainui.home.FloatActivity",
        "com.android.thememanager.settings.ThemeAndWallpaperHomeEditDialogActivity",
        "com.android.thememanager.settings.SettingsMineWallpaperTabHomeEditDialogActivity",
        "com.android.thememanager.settings.AiWallpaperListHomeEditDialogActivity",
        "com.personalizedEditor.activity.WallpaperEffectDialogActivity",
        "com.miui.keyguard.editor.EditorActivity",
    )

    fun owner(task: ActivityManager.RunningTaskInfo, large: Boolean, registered: Set<String>): ComponentName? {
        val top = task.topActivity ?: return null
        val name = top.className
        if (name in registered || top.flattenToString() in registered || top.packageName in registered) return top
        if (name in (if (large) tablet else phone) || name in RecentCardPolicy.phoneSearch) return top
        val gallery = name == "com.miui.gallery.picker.PickGalleryActivity"
        if (!gallery && name != "com.miui.gallery.picker.PickFeaturedAlbumActivity") return null
        fun routes(cls: String?) = cls == "com.miui.gallery.gallerywidget.ui.CustomDispatchActivity" ||
            if (large) gallery && cls == "com.android.thememanager.settings.ThemeAndWallpaperHomeEditDialogActivity"
            else cls == "com.miui.personalassistant.maml.edit.EditMamlActivity"
        return top.takeIf { routes(task.baseActivity?.className) || routes(task.baseIntent.component?.className) }
    }
}

class WindowVisibilityProvider : HomeProvider() {
    override fun insert(uri: Uri, values: ContentValues?, extras: Bundle?): Uri? {
        if (!trustedCaller()) return null
        val source = extras?.getString("type_from") ?: values?.getAsString("type_from") ?: return null
        val entered = extras?.getBoolean("isEnter") ?: values?.getAsBoolean("isEnter") ?: false
        app.coveringWindows.update { if (entered) it + source else it - source }
        return uri
    }

    override fun insert(uri: Uri, values: ContentValues?) = insert(uri, values, null)

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != METHOD_XIAOAI_BALL_READY) return null
        if (!trustedCaller()) return null
        val session = extras?.getString("session")?.takeIf { it.isNotEmpty() } ?: return null
        return app.intentBallReady?.invoke(session)
    }

    private companion object {
        const val METHOD_XIAOAI_BALL_READY = "xiaoai_ball_ready"
    }
}

class AppHandleGestureProvider : HomeProvider() {
    override fun insert(uri: Uri, values: ContentValues?, extras: Bundle?): Uri? {
        if (!trustedCaller()) return null
        val names = extras?.getStringArrayList("key_add_app_handle_gesture_activities") ?: return null
        app.gestureOwners.update { it + names }
        return uri
    }

    override fun delete(uri: Uri, extras: Bundle?): Int {
        if (!trustedCaller()) return 0
        val names = extras?.getStringArrayList("key_delete_app_handle_gesture_activities") ?: return 0
        val before = app.gestureOwners.value
        app.gestureOwners.update { it - names.toSet() }
        return before.size - app.gestureOwners.value.size
    }
}
