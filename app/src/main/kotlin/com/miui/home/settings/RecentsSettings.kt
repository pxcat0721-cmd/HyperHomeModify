package com.miui.home.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.miui.home.R
import com.miui.home.home
import com.miui.home.model.HomeState
import com.miui.home.model.Preference
import com.miui.home.ui.LocalPanelBackdrop
import com.miui.home.ui.ToggleSetting
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.SliderPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import kotlin.math.roundToInt

private val recentsTuningKeys = setOf(
    Preference.RECENTS_CARD_BLUR,
    Preference.RECENTS_FLAT_SWIPE,
    Preference.RECENTS_FREE_SCROLL,
    Preference.RECENTS_CENTER_FIRST,
    Preference.RECENTS_SCROLL_HAPTIC,
    Preference.RECENTS_TITLE_PADDING,
    Preference.RECENTS_TITLE_CENTER,
    Preference.RECENTS_CARD_RADIUS,
    Preference.RECENTS_CARD_SCALE,
    Preference.RECENTS_CARD_SCALE_LAND,
    Preference.RECENTS_CARD_SCALE_DELTA,
    Preference.RECENTS_ALPHA_THRESHOLD,
    Preference.RECENTS_ALPHA_RATE,
    Preference.RECENTS_DIM_THRESHOLD,
    Preference.RECENTS_DIM_RATE,
    Preference.RECENTS_DIM_MAX,
    Preference.RECENTS_SHADOW_THRESHOLD,
    Preference.RECENTS_SHADOW_RATE,
    Preference.RECENTS_CARD_OFFSET_Y,
    Preference.RECENTS_HIDE_CLEAR,
    Preference.RECENTS_CLEAR_ALPHA,
    Preference.RECENTS_CLEAR_BOTTOM,
    Preference.RECENTS_HIDE_STATUS_BAR,
    Preference.RECENTS_HIDE_STATUS_INSTANT,
)

private val hapticLabelIds = mapOf(
    "0" to R.string.setting_off,
    "tap_light" to R.string.haptic_tap_light,
    "mesh_light" to R.string.haptic_mesh_light,
    "popup_light" to R.string.haptic_popup_light,
    "scroll_edge" to R.string.haptic_scroll_edge,
    "hold" to R.string.haptic_hold,
    "trigger_drawer" to R.string.haptic_trigger_drawer,
    "flick_light" to R.string.haptic_flick_light,
    "pick_up" to R.string.haptic_pick_up,
)

internal fun LazyListScope.recentsEnhancementSettings(state: HomeState, singleLineMargin: PaddingValues) {
    val stackStyle = state.get(Preference.RECENTS) == "stack"
    val iosStyle = state.iosRecents
    settingsCard(R.string.recents_enhancements) {
        val home = LocalContext.current.home
        val view = LocalView.current
        if (stackStyle) {
            SwitchPreference(
                title = stringResource(R.string.recents_ios_style),
                summary = stringResource(R.string.recents_ios_style_summary),
                checked = iosStyle,
                onCheckedChange = { home.set(Preference.RECENTS_IOS_STYLE, it.toString()) },
            )
        }
        if (iosStyle) {
            SwitchPreference(
                title = stringResource(R.string.recents_ios_icon_blur),
                summary = stringResource(R.string.recents_ios_icon_blur_summary),
                checked = state.enabled(Preference.RECENTS_IOS_ICON_BLUR),
                onCheckedChange = { home.set(Preference.RECENTS_IOS_ICON_BLUR, it.toString()) },
            )
            SwitchPreference(
                title = stringResource(R.string.recents_ios_card_blur),
                summary = stringResource(R.string.recents_ios_card_blur_summary),
                checked = state.enabled(Preference.RECENTS_IOS_CARD_BLUR),
                onCheckedChange = { home.set(Preference.RECENTS_IOS_CARD_BLUR, it.toString()) },
            )
        } else {
            SwitchPreference(
                title = stringResource(R.string.recents_card_blur),
                summary = stringResource(R.string.recents_card_blur_summary),
                checked = state.enabled(Preference.RECENTS_CARD_BLUR),
                onCheckedChange = { home.set(Preference.RECENTS_CARD_BLUR, it.toString()) },
            )
            SwitchPreference(
                title = stringResource(R.string.recents_flat_swipe),
                summary = stringResource(R.string.recents_flat_swipe_summary),
                checked = state.enabled(Preference.RECENTS_FLAT_SWIPE),
                onCheckedChange = { home.set(Preference.RECENTS_FLAT_SWIPE, it.toString()) },
            )
            SwitchPreference(
                title = stringResource(R.string.recents_free_scroll),
                summary = stringResource(R.string.recents_free_scroll_summary),
                checked = state.enabled(Preference.RECENTS_FREE_SCROLL),
                onCheckedChange = { home.set(Preference.RECENTS_FREE_SCROLL, it.toString()) },
            )
            SwitchPreference(
                title = stringResource(R.string.recents_center_first),
                summary = stringResource(R.string.recents_center_first_summary),
                checked = state.enabled(Preference.RECENTS_CENTER_FIRST),
                onCheckedChange = { home.set(Preference.RECENTS_CENTER_FIRST, it.toString()) },
            )
            val haptics = Preference.scrollHaptics
            val selectedHaptic = haptics.indexOf(state.get(Preference.RECENTS_SCROLL_HAPTIC)).coerceAtLeast(0)
            GlassDropdownPreference(
                backdrop = LocalPanelBackdrop.current,
                title = stringResource(R.string.recents_scroll_haptic),
                items = haptics.map { stringResource(hapticLabelIds[it] ?: R.string.setting_off) },
                selectedIndex = selectedHaptic,
                onSelectedIndexChange = { index ->
                    val picked = haptics[index]
                    home.set(Preference.RECENTS_SCROLL_HAPTIC, picked)
                    home.haptics.playScroll(view, picked)
                },
            )
            ToggleSetting(state, Preference.RECENTS_HIDE_STATUS_BAR, R.string.recents_hide_status_bar, singleLineMargin)
            SwitchPreference(
                title = stringResource(R.string.recents_hide_status_instant),
                summary = stringResource(R.string.recents_hide_status_instant_summary),
                enabled = state.enabled(Preference.RECENTS_HIDE_STATUS_BAR),
                checked = state.enabled(Preference.RECENTS_HIDE_STATUS_INSTANT),
                onCheckedChange = { home.set(Preference.RECENTS_HIDE_STATUS_INSTANT, it.toString()) },
            )
        }
    }
    if (iosStyle) return

    settingsCard(R.string.recents_card_tuning) {
        val home = LocalContext.current.home
        var group by rememberSaveable { mutableIntStateOf(0) }
        val groups = listOf(
            R.string.recents_group_none,
            R.string.recents_group_header,
            R.string.recents_group_geometry,
            R.string.recents_group_alpha,
            R.string.recents_group_shadow,
        )
        GlassDropdownPreference(
            backdrop = LocalPanelBackdrop.current,
            title = stringResource(R.string.recents_edit_group),
            items = groups.map { stringResource(it) },
            selectedIndex = group,
            onSelectedIndexChange = { group = it },
        )
        when (group) {
            1 -> {
                ToggleSetting(state, Preference.RECENTS_TITLE_CENTER, R.string.recents_title_center, singleLineMargin)
                FloatSettingSlider(state, Preference.RECENTS_TITLE_PADDING, R.string.recents_title_padding, step = 1f) { v ->
                    val dp = v.roundToInt()
                    if (dp > 0) stringResource(R.string.dock_bar_offset_positive, dp)
                    else stringResource(R.string.dock_bar_dp, dp)
                }
            }
            2 -> {
                FloatSettingSlider(state, Preference.RECENTS_CARD_RADIUS, R.string.recents_card_radius, step = 1f) { v ->
                    val dp = v.roundToInt()
                    if (dp == 0) stringResource(R.string.default_style) else stringResource(R.string.dock_bar_dp, dp)
                }
                FloatSettingSlider(state, Preference.RECENTS_CARD_SCALE, R.string.recents_card_scale, step = .01f) { v ->
                    stringResource(R.string.usage_percent, (v * 100f).roundToInt())
                }
                FloatSettingSlider(state, Preference.RECENTS_CARD_SCALE_LAND, R.string.recents_card_scale_land, step = .01f) { v ->
                    stringResource(R.string.usage_percent, (v * 100f).roundToInt())
                }
                FloatSettingSlider(state, Preference.RECENTS_CARD_SCALE_DELTA, R.string.recents_card_scale_delta, step = .01f) { v ->
                    stringResource(R.string.recents_decimal, v)
                }
                FloatSettingSlider(state, Preference.RECENTS_CARD_OFFSET_Y, R.string.recents_card_offset_y, step = 1f) { v ->
                    val dp = v.roundToInt()
                    if (dp > 0) stringResource(R.string.dock_bar_offset_positive, dp)
                    else stringResource(R.string.dock_bar_dp, dp)
                }
            }
            3 -> {
                FloatSettingSlider(state, Preference.RECENTS_ALPHA_THRESHOLD, R.string.recents_alpha_threshold, step = .01f) { v ->
                    stringResource(R.string.recents_decimal, v)
                }
                FloatSettingSlider(state, Preference.RECENTS_ALPHA_RATE, R.string.recents_alpha_rate, step = .5f) { v ->
                    stringResource(R.string.recents_decimal_one, v)
                }
            }
            4 -> {
                FloatSettingSlider(state, Preference.RECENTS_DIM_THRESHOLD, R.string.recents_dim_threshold, step = .01f) { v ->
                    stringResource(R.string.recents_decimal, v)
                }
                FloatSettingSlider(state, Preference.RECENTS_DIM_RATE, R.string.recents_dim_rate, step = .1f) { v ->
                    stringResource(R.string.recents_decimal_one, v)
                }
                FloatSettingSlider(state, Preference.RECENTS_DIM_MAX, R.string.recents_dim_max, step = .02f) { v ->
                    stringResource(R.string.usage_percent, (v * 100f).roundToInt())
                }
                FloatSettingSlider(state, Preference.RECENTS_SHADOW_THRESHOLD, R.string.recents_shadow_threshold, step = .01f) { v ->
                    stringResource(R.string.recents_decimal, v)
                }
                FloatSettingSlider(state, Preference.RECENTS_SHADOW_RATE, R.string.recents_shadow_rate, step = .5f) { v ->
                    stringResource(R.string.recents_decimal_one, v)
                }
            }
        }
        val customized = state.preferences.keys.any { it in recentsTuningKeys }
        if (customized) {
            BasicComponent(
                title = stringResource(R.string.recents_reset_defaults),
                insideMargin = singleLineMargin,
                onClick = { home.edit { current -> current.copy(preferences = current.preferences - recentsTuningKeys) } },
            )
        }
    }

    settingsCard(R.string.recents_clear_button) {
        ToggleSetting(state, Preference.RECENTS_HIDE_CLEAR, R.string.recents_hide_clear, singleLineMargin)
        if (!state.enabled(Preference.RECENTS_HIDE_CLEAR)) {
            FloatSettingSlider(state, Preference.RECENTS_CLEAR_ALPHA, R.string.recents_clear_alpha, step = .05f) { v ->
                stringResource(R.string.usage_percent, (v * 100f).roundToInt())
            }
            FloatSettingSlider(state, Preference.RECENTS_CLEAR_BOTTOM, R.string.recents_clear_bottom, step = 1f) { v ->
                stringResource(R.string.dock_bar_dp, v.roundToInt())
            }
        }
    }
}

@Composable
internal fun FloatSettingSlider(
    state: HomeState,
    key: String,
    titleId: Int,
    step: Float,
    format: @Composable (Float) -> String,
) {
    val home = LocalContext.current.home
    val (range, defaultValue) = Preference.floatRanges.getValue(key)
    val min = range.start
    val max = range.endInclusive
    val saved = state.floatSetting(key)
    var current by remember(saved) { mutableFloatStateOf(saved) }
    val defaultProgress = ((defaultValue - min) / (max - min)).coerceIn(0f, 1f)
    SliderPreference(
        title = stringResource(titleId),
        summary = format(current),
        value = ((current - min) / (max - min)).coerceIn(0f, 1f),
        onValueChange = { progress ->
            val raw = min + progress.coerceIn(0f, 1f) * (max - min)
            current = ((raw / step).roundToInt() * step).coerceIn(min, max)
        },
        keyPoints = listOf(defaultProgress),
        magnetThreshold = .05f,
        showKeyPoints = true,
        bottomAction = { Spacer(Modifier.height(8.dp)) },
        onValueChangeFinished = {
            val snapped = ((current / step).roundToInt() * step).coerceIn(min, max)
            home.set(key, snapped.toString())
        },
    )
}
