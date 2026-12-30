package com.miui.home.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.miui.home.R
import com.miui.home.home
import com.miui.home.model.HomeState
import com.miui.home.model.Preference
import com.miui.home.ui.LocalPanelBackdrop
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import kotlin.math.roundToInt

private val layoutTuningKeys = setOf(
    Preference.LAYOUT_DOCK_MAX,
    Preference.LAYOUT_ICON_SCALE,
    Preference.LAYOUT_TOP_PADDING,
    Preference.LAYOUT_BOTTOM_MARGIN,
    Preference.LAYOUT_VERTICAL_SPACING,
    Preference.LAYOUT_DARK_MODE,
)

private val columnOptions = (3..8).toList()
private val rowOptions = (4..12).toList()

internal fun LazyListScope.layoutSettings(state: HomeState, singleLineMargin: PaddingValues) {
    settingsCard(R.string.layout_grid_section) {
        val home = LocalContext.current.home
        val grid = state.workspace.grid
        GlassDropdownPreference(
            backdrop = LocalPanelBackdrop.current,
            title = stringResource(R.string.layout_columns),
            items = columnOptions.map(Int::toString),
            selectedIndex = columnOptions.indexOf(grid.columns).coerceAtLeast(0),
            onSelectedIndexChange = { index ->
                home.set(Preference.GRID, "${columnOptions[index]}x${grid.rows}")
            },
        )
        GlassDropdownPreference(
            backdrop = LocalPanelBackdrop.current,
            title = stringResource(R.string.layout_rows),
            items = rowOptions.map(Int::toString),
            selectedIndex = rowOptions.indexOf(grid.rows).coerceAtLeast(0),
            onSelectedIndexChange = { index ->
                home.set(Preference.GRID, "${grid.columns}x${rowOptions[index]}")
            },
        )
        val dockChoices = Preference.choices.getValue(Preference.LAYOUT_DOCK_MAX)
        GlassDropdownPreference(
            backdrop = LocalPanelBackdrop.current,
            title = stringResource(R.string.layout_dock_max),
            items = dockChoices.map { if (it == "0") stringResource(R.string.default_style) else it },
            selectedIndex = dockChoices.indexOf(state.get(Preference.LAYOUT_DOCK_MAX)).coerceAtLeast(0),
            onSelectedIndexChange = { index -> home.set(Preference.LAYOUT_DOCK_MAX, dockChoices[index]) },
        )
        val themeChoices = Preference.choices.getValue(Preference.LAYOUT_DARK_MODE)
        val themeLabels = listOf(
            stringResource(R.string.follow_system),
            stringResource(R.string.light),
            stringResource(R.string.dark),
        )
        GlassDropdownPreference(
            backdrop = LocalPanelBackdrop.current,
            title = stringResource(R.string.layout_dark_mode),
            items = themeLabels,
            selectedIndex = themeChoices.indexOf(state.get(Preference.LAYOUT_DARK_MODE)).coerceAtLeast(0),
            onSelectedIndexChange = { index -> home.set(Preference.LAYOUT_DARK_MODE, themeChoices[index]) },
        )
    }

    settingsCard(R.string.layout_spacing_section) {
        val home = LocalContext.current.home
        FloatSettingSlider(state, Preference.LAYOUT_ICON_SCALE, R.string.layout_icon_scale, step = .02f) { v ->
            stringResource(R.string.usage_percent, (v * 100f).roundToInt())
        }
        FloatSettingSlider(state, Preference.LAYOUT_TOP_PADDING, R.string.layout_top_padding, step = 1f) { v ->
            val dp = v.roundToInt()
            if (dp > 0) stringResource(R.string.dock_bar_offset_positive, dp)
            else stringResource(R.string.dock_bar_dp, dp)
        }
        FloatSettingSlider(state, Preference.LAYOUT_BOTTOM_MARGIN, R.string.layout_bottom_margin, step = 1f) { v ->
            val dp = v.roundToInt()
            if (dp > 0) stringResource(R.string.dock_bar_offset_positive, dp)
            else stringResource(R.string.dock_bar_dp, dp)
        }
        FloatSettingSlider(state, Preference.LAYOUT_VERTICAL_SPACING, R.string.layout_vertical_spacing, step = 1f) { v ->
            val dp = v.roundToInt()
            if (dp > 0) stringResource(R.string.dock_bar_offset_positive, dp)
            else stringResource(R.string.dock_bar_dp, dp)
        }
        if (state.preferences.keys.any { it in layoutTuningKeys }) {
            BasicComponent(
                title = stringResource(R.string.layout_reset_defaults),
                insideMargin = singleLineMargin,
                onClick = {
                    home.edit { current ->
                        val resetDock = current.setting(Preference.LAYOUT_DOCK_MAX, "0") ?: current
                        resetDock.copy(preferences = resetDock.preferences - layoutTuningKeys)
                    }
                },
            )
        }
    }
}
