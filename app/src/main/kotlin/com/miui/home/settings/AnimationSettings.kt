package com.miui.home.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.miui.home.R
import com.miui.home.home
import com.miui.home.model.AnimationCurveConfig
import com.miui.home.model.HomeState
import com.miui.home.model.Preference
import com.miui.home.ui.LocalPanelBackdrop
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import kotlin.math.roundToInt

private val curveKeys = setOf(
    Preference.ANIM_GLOBAL_RATE,
    Preference.CURVE_OPEN_CLOSE_RATE,
    Preference.CURVE_OPEN_X_DAMPING,
    Preference.CURVE_OPEN_X_STIFFNESS,
    Preference.CURVE_OPEN_Y_DAMPING,
    Preference.CURVE_OPEN_Y_STIFFNESS,
    Preference.CURVE_OPEN_SCALE_DAMPING,
    Preference.CURVE_OPEN_SCALE_STIFFNESS,
    Preference.CURVE_CLOSE_X_START_DAMPING,
    Preference.CURVE_CLOSE_X_START_STIFFNESS,
    Preference.CURVE_CLOSE_Y_START_DAMPING,
    Preference.CURVE_CLOSE_Y_START_STIFFNESS,
    Preference.CURVE_CLOSE_SCALE_START_DAMPING,
    Preference.CURVE_CLOSE_SCALE_START_STIFFNESS,
    Preference.CURVE_CLOSE_X_END_DAMPING,
    Preference.CURVE_CLOSE_X_END_STIFFNESS,
    Preference.CURVE_CLOSE_Y_END_DAMPING,
    Preference.CURVE_CLOSE_Y_END_STIFFNESS,
    Preference.CURVE_CLOSE_SCALE_END_DAMPING,
    Preference.CURVE_CLOSE_SCALE_END_STIFFNESS,
)

private val wallpaperZoomKeys = setOf(
    Preference.WALLPAPER_ZOOM_DISABLE,
    Preference.WALLPAPER_ZOOM_FOLDER,
    Preference.WALLPAPER_ZOOM_SHORTCUT,
    Preference.WALLPAPER_ZOOM_UNLOCK,
    Preference.WALLPAPER_ZOOM_APP_MUL,
    Preference.WALLPAPER_ZOOM_RECENT_MUL,
    Preference.WALLPAPER_ZOOM_TIME,
    Preference.WALLPAPER_ZOOM_DAMPING,
    Preference.WALLPAPER_ZOOM_FOLDER_MUL,
    Preference.WALLPAPER_ZOOM_FOLDER_TIME,
    Preference.WALLPAPER_ZOOM_FOLDER_DAMPING,
    Preference.WALLPAPER_ZOOM_UNLOCK_MUL,
    Preference.WALLPAPER_ZOOM_UNLOCK_TIME,
    Preference.WALLPAPER_ZOOM_UNLOCK_DAMPING,
)

private val unlockTouchKeys = setOf(
    Preference.UNLOCK_STYLE,
    Preference.UNLOCK_RATE,
    Preference.UNLOCK_OFFSET_X,
    Preference.UNLOCK_OFFSET_Y,
    Preference.UNLOCK_OFFSET_Z,
    Preference.UNLOCK_SCALE,
    Preference.UNLOCK_DAMPING,
    Preference.UNLOCK_STIFFNESS,
    Preference.UNLOCK_ICON_BLUR,
    Preference.UNLOCK_WITH_BLUR,
    Preference.UNLOCK_BLUR_STYLE,
    Preference.UNLOCK_BLUR_RADIUS,
    Preference.UNLOCK_BLUR_TIME,
    Preference.UNLOCK_BLUR_DAMPING,
    Preference.UNLOCK_DIM_MUL,
    Preference.TOUCH_DISABLE_ICON_SCALE,
    Preference.TOUCH_DISABLE_ICON_MASK,
    Preference.TOUCH_DISABLE_FOLDER_SCALE,
    Preference.TOUCH_DISABLE_FOLDER_MASK,
    Preference.TOUCH_THIRD_PARTY_MASK_FIX,
)

internal fun LazyListScope.animationCurveSettings(state: HomeState, singleLineMargin: PaddingValues) {
    settingsCard(R.string.curve_rate_section) {
        val context = LocalContext.current
        val home = context.home
        FloatSettingSlider(state, Preference.ANIM_GLOBAL_RATE, R.string.anim_global_rate, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_OPEN_CLOSE_RATE, R.string.curve_open_close_rate, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        BasicComponent(
            title = stringResource(R.string.curve_export_clipboard),
            summary = stringResource(R.string.curve_export_summary),
            insideMargin = singleLineMargin,
            onClick = {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                val exported = state.animationCurve.exportClipboard()
                clipboard?.setPrimaryClip(ClipData.newPlainText("BackupData", exported))
                home.toast(R.string.curve_export_done)
            },
        )
        BasicComponent(
            title = stringResource(R.string.curve_import_clipboard),
            summary = stringResource(R.string.curve_import_summary),
            insideMargin = singleLineMargin,
            onClick = {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                val parsed = text?.let(AnimationCurveConfig::parseClipboard)
                if (parsed == null) {
                    home.toast(R.string.curve_import_invalid)
                } else {
                    home.edit { it.applyAnimationCurve(parsed) }
                    home.toast(R.string.curve_import_done)
                }
            },
        )
        if (state.preferences.keys.any { it in curveKeys }) {
            BasicComponent(
                title = stringResource(R.string.curve_reset_defaults),
                insideMargin = singleLineMargin,
                onClick = { home.edit { it.copy(preferences = it.preferences - curveKeys) } },
            )
        }
    }

    settingsCard(R.string.curve_open_section) {
        FloatSettingSlider(state, Preference.CURVE_OPEN_X_DAMPING, R.string.curve_open_x_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_OPEN_X_STIFFNESS, R.string.curve_open_x_stiffness, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_OPEN_Y_DAMPING, R.string.curve_open_y_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_OPEN_Y_STIFFNESS, R.string.curve_open_y_stiffness, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_OPEN_SCALE_DAMPING, R.string.curve_open_scale_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_OPEN_SCALE_STIFFNESS, R.string.curve_open_scale_stiffness, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
    }

    settingsCard(R.string.curve_close_start_section) {
        FloatSettingSlider(state, Preference.CURVE_CLOSE_X_START_DAMPING, R.string.curve_close_x_start_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_CLOSE_X_START_STIFFNESS, R.string.curve_close_x_start_stiffness, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_CLOSE_Y_START_DAMPING, R.string.curve_close_y_start_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_CLOSE_Y_START_STIFFNESS, R.string.curve_close_y_start_stiffness, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_CLOSE_SCALE_START_DAMPING, R.string.curve_close_scale_start_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_CLOSE_SCALE_START_STIFFNESS, R.string.curve_close_scale_start_stiffness, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
    }

    settingsCard(R.string.curve_close_end_section) {
        FloatSettingSlider(state, Preference.CURVE_CLOSE_X_END_DAMPING, R.string.curve_close_x_end_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_CLOSE_X_END_STIFFNESS, R.string.curve_close_x_end_stiffness, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_CLOSE_Y_END_DAMPING, R.string.curve_close_y_end_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_CLOSE_Y_END_STIFFNESS, R.string.curve_close_y_end_stiffness, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_CLOSE_SCALE_END_DAMPING, R.string.curve_close_scale_end_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.CURVE_CLOSE_SCALE_END_STIFFNESS, R.string.curve_close_scale_end_stiffness, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
    }
}

internal fun LazyListScope.wallpaperZoomSettings(state: HomeState, singleLineMargin: PaddingValues) {
    val disabled = state.enabled(Preference.WALLPAPER_ZOOM_DISABLE)

    settingsCard(R.string.wallpaper_zoom_switches) {
        val home = LocalContext.current.home
        SwitchPreference(
            title = stringResource(R.string.wallpaper_zoom_disable),
            summary = stringResource(R.string.wallpaper_zoom_disable_summary),
            checked = disabled,
            onCheckedChange = { home.set(Preference.WALLPAPER_ZOOM_DISABLE, it.toString()) },
        )
        if (!disabled) {
            SwitchPreference(
                title = stringResource(R.string.wallpaper_zoom_folder),
                summary = stringResource(R.string.wallpaper_zoom_folder_summary),
                checked = state.enabled(Preference.WALLPAPER_ZOOM_FOLDER),
                onCheckedChange = { home.set(Preference.WALLPAPER_ZOOM_FOLDER, it.toString()) },
            )
            SwitchPreference(
                title = stringResource(R.string.wallpaper_zoom_shortcut),
                summary = stringResource(R.string.wallpaper_zoom_shortcut_summary),
                checked = state.enabled(Preference.WALLPAPER_ZOOM_SHORTCUT),
                onCheckedChange = { home.set(Preference.WALLPAPER_ZOOM_SHORTCUT, it.toString()) },
            )
            SwitchPreference(
                title = stringResource(R.string.wallpaper_zoom_unlock),
                summary = stringResource(R.string.wallpaper_zoom_unlock_summary),
                checked = state.enabled(Preference.WALLPAPER_ZOOM_UNLOCK),
                onCheckedChange = { home.set(Preference.WALLPAPER_ZOOM_UNLOCK, it.toString()) },
            )
        }
        if (state.preferences.keys.any { it in wallpaperZoomKeys }) {
            BasicComponent(
                title = stringResource(R.string.wallpaper_zoom_reset_defaults),
                insideMargin = singleLineMargin,
                onClick = { home.edit { it.copy(preferences = it.preferences - wallpaperZoomKeys) } },
            )
        }
    }

    if (disabled) return

    settingsCard(R.string.wallpaper_zoom_general_section) {
        FloatSettingSlider(state, Preference.WALLPAPER_ZOOM_APP_MUL, R.string.wallpaper_zoom_app_mul, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.WALLPAPER_ZOOM_RECENT_MUL, R.string.wallpaper_zoom_recent_mul, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.WALLPAPER_ZOOM_TIME, R.string.wallpaper_zoom_time, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.WALLPAPER_ZOOM_DAMPING, R.string.wallpaper_zoom_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
    }

    if (state.enabled(Preference.WALLPAPER_ZOOM_FOLDER) || state.enabled(Preference.WALLPAPER_ZOOM_SHORTCUT)) {
        settingsCard(R.string.wallpaper_zoom_folder_section) {
            FloatSettingSlider(state, Preference.WALLPAPER_ZOOM_FOLDER_MUL, R.string.wallpaper_zoom_folder_mul, step = 1f) { v ->
                stringResource(R.string.usage_percent, v.roundToInt())
            }
            FloatSettingSlider(state, Preference.WALLPAPER_ZOOM_FOLDER_TIME, R.string.wallpaper_zoom_folder_time, step = 1f) { v ->
                stringResource(R.string.usage_percent, v.roundToInt())
            }
            FloatSettingSlider(state, Preference.WALLPAPER_ZOOM_FOLDER_DAMPING, R.string.wallpaper_zoom_folder_damping, step = 1f) { v ->
                stringResource(R.string.usage_percent, v.roundToInt())
            }
        }
    }

    if (state.enabled(Preference.WALLPAPER_ZOOM_UNLOCK)) {
        settingsCard(R.string.wallpaper_zoom_unlock_section) {
            FloatSettingSlider(state, Preference.WALLPAPER_ZOOM_UNLOCK_MUL, R.string.wallpaper_zoom_unlock_mul, step = 1f) { v ->
                stringResource(R.string.usage_percent, v.roundToInt())
            }
            FloatSettingSlider(state, Preference.WALLPAPER_ZOOM_UNLOCK_TIME, R.string.wallpaper_zoom_unlock_time, step = 1f) { v ->
                stringResource(R.string.usage_percent, v.roundToInt())
            }
            FloatSettingSlider(state, Preference.WALLPAPER_ZOOM_UNLOCK_DAMPING, R.string.wallpaper_zoom_unlock_damping, step = 1f) { v ->
                stringResource(R.string.usage_percent, v.roundToInt())
            }
        }
    }
}

internal fun LazyListScope.unlockTouchSettings(state: HomeState, singleLineMargin: PaddingValues) {
    val withBlur = state.enabled(Preference.UNLOCK_WITH_BLUR)
    val globalBlur = withBlur && state.get(Preference.UNLOCK_BLUR_STYLE) == "global"

    settingsCard(R.string.unlock_anim_section) {
        val home = LocalContext.current.home
        val styleChoices = Preference.choices.getValue(Preference.UNLOCK_STYLE)
        val styleLabels = listOf(
            stringResource(R.string.unlock_style_default),
            stringResource(R.string.unlock_style_fly_bounce),
            stringResource(R.string.unlock_style_pop_out),
            stringResource(R.string.unlock_style_float_out),
        )
        GlassDropdownPreference(
            backdrop = LocalPanelBackdrop.current,
            title = stringResource(R.string.unlock_style),
            items = styleLabels,
            selectedIndex = styleChoices.indexOf(state.get(Preference.UNLOCK_STYLE)).coerceAtLeast(0),
            onSelectedIndexChange = { index ->
                val style = styleChoices[index]
                home.edit { it.applyUnlockStyle(style) }
            },
        )
        FloatSettingSlider(state, Preference.UNLOCK_RATE, R.string.unlock_rate, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.UNLOCK_OFFSET_X, R.string.unlock_offset_x, step = 5f) { v ->
            v.roundToInt().toString()
        }
        FloatSettingSlider(state, Preference.UNLOCK_OFFSET_Y, R.string.unlock_offset_y, step = 5f) { v ->
            v.roundToInt().toString()
        }
        FloatSettingSlider(state, Preference.UNLOCK_OFFSET_Z, R.string.unlock_offset_z, step = 5f) { v ->
            v.roundToInt().toString()
        }
        FloatSettingSlider(state, Preference.UNLOCK_SCALE, R.string.unlock_scale, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.UNLOCK_DAMPING, R.string.unlock_damping, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.UNLOCK_STIFFNESS, R.string.unlock_stiffness, step = 1f) { v ->
            stringResource(R.string.usage_percent, v.roundToInt())
        }
        FloatSettingSlider(state, Preference.UNLOCK_ICON_BLUR, R.string.unlock_icon_blur, step = 1f) { v ->
            v.roundToInt().toString()
        }
    }

    settingsCard(R.string.unlock_blur_section) {
        val home = LocalContext.current.home
        SwitchPreference(
            title = stringResource(R.string.unlock_with_blur),
            summary = stringResource(R.string.unlock_with_blur_summary),
            checked = withBlur,
            onCheckedChange = { home.set(Preference.UNLOCK_WITH_BLUR, it.toString()) },
        )
        if (withBlur) {
            val blurChoices = Preference.choices.getValue(Preference.UNLOCK_BLUR_STYLE)
            val blurLabels = listOf(
                stringResource(R.string.unlock_blur_wallpaper),
                stringResource(R.string.unlock_blur_global),
            )
            GlassDropdownPreference(
                backdrop = LocalPanelBackdrop.current,
                title = stringResource(R.string.unlock_blur_style),
                items = blurLabels,
                selectedIndex = blurChoices.indexOf(state.get(Preference.UNLOCK_BLUR_STYLE)).coerceAtLeast(0),
                onSelectedIndexChange = { index -> home.set(Preference.UNLOCK_BLUR_STYLE, blurChoices[index]) },
            )
            FloatSettingSlider(state, Preference.UNLOCK_BLUR_RADIUS, R.string.unlock_blur_radius, step = 1f) { v ->
                stringResource(R.string.usage_percent, v.roundToInt())
            }
            FloatSettingSlider(state, Preference.UNLOCK_BLUR_TIME, R.string.unlock_blur_time, step = 1f) { v ->
                stringResource(R.string.usage_percent, v.roundToInt())
            }
            if (globalBlur) {
                FloatSettingSlider(state, Preference.UNLOCK_BLUR_DAMPING, R.string.unlock_blur_damping, step = 1f) { v ->
                    stringResource(R.string.usage_percent, v.roundToInt())
                }
                FloatSettingSlider(state, Preference.UNLOCK_DIM_MUL, R.string.unlock_dim_mul, step = 1f) { v ->
                    stringResource(R.string.usage_percent, v.roundToInt())
                }
            }
        }
    }

    settingsCard(R.string.icon_touch_section) {
        val home = LocalContext.current.home
        SwitchPreference(
            title = stringResource(R.string.touch_disable_icon_scale),
            summary = stringResource(R.string.touch_disable_icon_scale_summary),
            checked = state.enabled(Preference.TOUCH_DISABLE_ICON_SCALE),
            onCheckedChange = { home.set(Preference.TOUCH_DISABLE_ICON_SCALE, it.toString()) },
        )
        SwitchPreference(
            title = stringResource(R.string.touch_disable_icon_mask),
            summary = stringResource(R.string.touch_disable_icon_mask_summary),
            checked = state.enabled(Preference.TOUCH_DISABLE_ICON_MASK),
            onCheckedChange = { home.set(Preference.TOUCH_DISABLE_ICON_MASK, it.toString()) },
        )
        SwitchPreference(
            title = stringResource(R.string.touch_disable_folder_scale),
            summary = stringResource(R.string.touch_disable_folder_scale_summary),
            checked = state.enabled(Preference.TOUCH_DISABLE_FOLDER_SCALE),
            onCheckedChange = { home.set(Preference.TOUCH_DISABLE_FOLDER_SCALE, it.toString()) },
        )
        SwitchPreference(
            title = stringResource(R.string.touch_disable_folder_mask),
            summary = stringResource(R.string.touch_disable_folder_mask_summary),
            checked = state.enabled(Preference.TOUCH_DISABLE_FOLDER_MASK),
            onCheckedChange = { home.set(Preference.TOUCH_DISABLE_FOLDER_MASK, it.toString()) },
        )
        SwitchPreference(
            title = stringResource(R.string.touch_third_party_mask_fix),
            summary = stringResource(R.string.touch_third_party_mask_fix_summary),
            checked = state.enabled(Preference.TOUCH_THIRD_PARTY_MASK_FIX),
            onCheckedChange = { home.set(Preference.TOUCH_THIRD_PARTY_MASK_FIX, it.toString()) },
        )
        if (state.preferences.keys.any { it in unlockTouchKeys }) {
            BasicComponent(
                title = stringResource(R.string.unlock_touch_reset_defaults),
                insideMargin = singleLineMargin,
                onClick = { home.edit { it.copy(preferences = it.preferences - unlockTouchKeys) } },
            )
        }
    }
}
