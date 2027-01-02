package com.miui.home.settings

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import top.yukonga.miuix.kmp.squircle.squircleSurface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.miui.home.BuildConfig
import com.miui.home.R
import com.miui.home.home
import com.miui.home.model.Catalog
import com.miui.home.model.AppEntry
import com.miui.home.model.ShortcutVisibility
import com.miui.home.model.withHiddenIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.miui.home.model.DrawerCategory
import com.miui.home.model.HomeState
import com.miui.home.model.internationalBuild
import com.miui.home.model.isLauncherTablet
import com.miui.home.model.Preference
import com.miui.home.ui.*
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

class MiuiHomeSettingActivity : SettingsScreen(R.string.home)
class AboutActivity : SettingsScreen(R.string.about)
class IconCustomizeActivity : SettingsScreen(R.string.icon_style)
class SearchSettingsActivity : SettingsScreen(R.string.search_settings)
class LauncherPersonalAssistantSettingActivity : SettingsScreen(R.string.home_switch_personal_assistant)
class DockSettingsActivity : SettingsScreen(R.string.dock_bar)
class CustomLayoutSettingsActivity : SettingsScreen(R.string.custom_layout)
class AnimationCurveSettingsActivity : SettingsScreen(R.string.animation_curve_settings)
class WallpaperZoomSettingsActivity : SettingsScreen(R.string.wallpaper_zoom_settings)
class UnlockTouchSettingsActivity : SettingsScreen(R.string.unlock_touch_settings)
class AllAppsSettingsActivity : SettingsScreen(R.string.mode)
class AllHideAppActivity : SettingsScreen(R.string.hidden_apps)
class AllDeleteAppActivity : SettingsScreen(R.string.restore_apps)

abstract class SettingsScreen(private val titleId: Int) : ComponentActivity() {
    protected val tablet by lazy { applicationContext.isLauncherTablet() }
    private val singleLineMargin by lazy {
        if (tablet) PaddingValues(horizontal = 16.dp, vertical = 14.dp) else BasicComponentDefaults.InsideMargin
    }
    private var multiWindow by mutableStateOf(false)

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        multiWindow = isInMultiWindowMode
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        multiWindow = isInMultiWindowMode
        enableEdgeToEdge()
        setContent {
            HomeTheme(wallpaper = false) {
                val state by home.state.collectAsStateWithLifecycle()
                val catalog by home.catalog.collectAsStateWithLifecycle()
                CompositionLocalProvider(LocalDensity provides launcherDensity()) {
                    state?.let { Screen(it, catalog) }
                }
            }
        }
    }

    private fun route(activity: Class<*>) {
        startActivity(Intent(this, activity))
    }

    fun launchSettings(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure { home.toast(R.string.not_available) }
    }

    @Composable
    private fun Screen(state: HomeState, catalog: Catalog) {
        if (titleId == R.string.about) {
            AboutPage(tablet, ::finish) { url -> launchSettings(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            return
        }
        if (state.simple && BuildConfig.FLAVOR == "system" &&
            (titleId == R.string.home || titleId == R.string.mode) &&
            Settings.System.getInt(contentResolver, "elderly_mode", 0) == 1) {
            LaunchedEffect(Unit) { finish() }
            return
        }
        val drawerOnly = titleId == R.string.mode && intent.getBooleanExtra("is_drawer_setting", false)
        val drawerPage = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) finish()
        }
        var category by remember { mutableStateOf<DrawerCategory?>(null) }
        var removeShortcut by remember { mutableStateOf<AppEntry?>(null) }
        val groups = if (titleId == R.string.drawer_cats) drawerCategories(catalog) else emptyList()
        var privacy by rememberSaveable { mutableStateOf(false) }
        fun openPrivacy() {
            val target = privacySettings()
            if (target == null) privacy = true else launchSettings(target)
        }
        if (privacy) {
            BackHandler { privacy = false }
            SettingsScaffold(stringResource(R.string.blur_preview), { privacy = false }) {
                privacyApps(state, catalog)
            }
            return
        }
        if (titleId == R.string.drawer_cats && category?.id == 0) {
            CategoryEditor(requireNotNull(category), groups, catalog) { category = null }
            return
        }
        val wideMargins = when (titleId) {
            R.string.home, R.string.mode, R.string.system_navigation, R.string.nav_position -> true
            else -> false
        }
        if (tablet && wideMargins && multiWindow) {
            SettingsScaffold("", { finish() }, tablet = true) {
                item {
                    Box(Modifier.fillParentMaxSize().padding(30.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        Text(stringResource(R.string.settings_fullscreen))
                    }
                }
            }
            return
        }
        val iconColors = if (titleId == R.string.icon_style && BuildConfig.FLAVOR == "system" &&
            (tablet || internationalBuild)) remember { IconColorMenu(home) } else null
        val heading = when {
            drawerOnly -> R.string.drawer_settings
            tablet && iconColors != null -> R.string.icon_background_color
            else -> titleId
        }
        SettingsScaffold(stringResource(heading), ::finish,
            tablet = tablet, wideMargins = wideMargins,
            showBack = !tablet || titleId != R.string.home && iconColors == null,
            expandTitle = titleId == R.string.recents_style || titleId == R.string.search_settings,
            bottomBar = {
            if (titleId == R.string.drawer_cats && state.enabled(Preference.DRAWER_CATEGORIES)) {
                ResetCategories { category = DrawerCategory(-1, "", emptySet()) }
            }
        }, dialogs = {
            iconColors?.Popup()
            val entry = removeShortcut
            GlassDialog(
                backdrop = LocalPanelBackdrop.current,
                show = entry != null,
                title = stringResource(R.string.remove_icon, entry?.title.orEmpty()),
                onDismissRequest = { removeShortcut = null },
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    GlassDialogButton(onClick = { removeShortcut = null }, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.cancel))
                    }
                    GlassDialogButton(onClick = {
                        if (entry != null) home.edit { it.withHiddenIcons(it.hidden + entry.key.key, catalog) }
                        removeShortcut = null
                    }, modifier = Modifier.weight(1f), role = GlassDialogButtonRole.Primary) {
                        Text(stringResource(R.string.confirm))
                    }
                }
            }
            if (titleId == R.string.drawer_cats) CategoryConfirmation(category, onConfirm = {
                if (category?.id == -1) {
                    setResult(RESULT_OK)
                    finish()
                }
            }) { category = null }
        }) {
            when (titleId) {
                R.string.home -> homeSettings(state, ::openPrivacy)
                R.string.mode -> modeSettings(state, drawerOnly) { action ->
                    drawerPage.launch(Intent("$packageName.action.$action").setPackage(packageName))
                }
                R.string.search_settings -> item { SearchStyle(state) }
                R.string.home_switch_personal_assistant -> personalAssistantSettings(state)
                R.string.dock_bar -> item { DockSettings(state, catalog) }
                R.string.custom_layout -> layoutSettings(state, singleLineMargin)
                R.string.animation_curve_settings -> animationCurveSettings(state, singleLineMargin)
                R.string.wallpaper_zoom_settings -> wallpaperZoomSettings(state, singleLineMargin)
                R.string.unlock_touch_settings -> unlockTouchSettings(state, singleLineMargin)
                R.string.icon_style -> {
                    if (!tablet || iconColors == null) item { IconStyle(state, catalog) }
                    if (iconColors != null) settingsCard { iconColors.Preference() }
                }
                R.string.hidden_apps -> settingsCard { ShortcutList(state, catalog) { removeShortcut = it } }
                R.string.restore_apps -> item { Box(Modifier.padding(horizontal = 12.dp)) { RemovedApps() } }
                R.string.drawer_bg -> item {
                    DrawerAppearance(state, Modifier.fillParentMaxHeight()) {
                        setResult(RESULT_OK)
                        finish()
                    }
                }
                R.string.drawer_cats -> {
                    settingsCard {
                        SwitchPreference(
                            title = stringResource(R.string.app_group),
                            summary = stringResource(R.string.app_group_summary),
                            checked = state.enabled(Preference.DRAWER_CATEGORIES),
                            onCheckedChange = { home.set(Preference.DRAWER_CATEGORIES, it.toString()) },
                        )
                    }
                    if (state.enabled(Preference.DRAWER_CATEGORIES)) item {
                        Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            CategoryList(groups, catalog) { category = it }
                        }
                    }
                }
                R.string.recents_style -> {
                    if (tablet || !state.iosRecents) item {
                        val styles = if (tablet) Preference.tabletTaskStyles else Preference.taskStyles
                        StylePreviews(
                            Preference.RECENTS, styles, state.get(Preference.RECENTS), tablet = tablet,
                            legacyWaterfall = !tablet && state.enabled(Preference.LEGACY_WATERFALL),
                        ) {
                            home.set(Preference.RECENTS, it)
                        }
                    }
                    settingsCard {
                        if (!tablet && state.get(Preference.RECENTS) == "vertical") {
                            SwitchPreference(
                                title = stringResource(R.string.legacy_waterfall),
                                summary = stringResource(R.string.legacy_waterfall_summary),
                                checked = state.enabled(Preference.LEGACY_WATERFALL),
                                onCheckedChange = { home.set(Preference.LEGACY_WATERFALL, it.toString()) },
                            )
                        }
                        ToggleSetting(state, Preference.MEMORY, R.string.show_memory, singleLineMargin)
                        ArrowPreference(
                            title = stringResource(R.string.blur_preview),
                            summary = stringResource(R.string.blur_preview_summary),
                            onClick = ::openPrivacy,
                        )
                    }
                    if (!tablet) recentsEnhancementSettings(state, singleLineMargin)
                }
                else -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        AdditionalSettings(state, catalog)
                    }
                }
            }
        }
    }

    @Composable
    private fun Choice(state: HomeState, key: String, title: Int) {
        val values = state.settingChoices(key)
        if (values.isEmpty()) return
        GlassDropdownPreference(
            backdrop = LocalPanelBackdrop.current,
            title = stringResource(title),
            items = values.map { settingLabel(key, it) },
            selectedIndex = values.indexOf(state.get(key)).coerceAtLeast(0),
            onSelectedIndexChange = { index -> home.set(key, values[index]) },
        )
    }

    @Composable
    protected open fun AdditionalSettings(state: HomeState, catalog: Catalog) = Unit

    private fun LazyListScope.homeSettings(
        state: HomeState, openPrivacy: () -> Unit,
    ) {
        settingsCard(R.string.home_settings) {
            if (!state.laptop) PreferenceRow(stringResource(R.string.mode), settingLabel(Preference.MODE, state.mode)) {
                route(AllAppsSettingsActivity::class.java)
            }
            if (tablet) {
                ToggleSetting(state, Preference.DOCK_SEARCH, R.string.search_settings, singleLineMargin)
                ToggleSetting(state, Preference.DOCK_ASSISTANT, R.string.nav_assistant, singleLineMargin)
            } else {
                val assistantOn = state.enabled(Preference.ASSISTANT)
                PreferenceRow(stringResource(R.string.personal_assistant),
                    stringResource(if (assistantOn) R.string.on else R.string.off)) {
                    val target = if (BuildConfig.FLAVOR == "system" && !internationalBuild) assistantSettings() else null
                    when {
                        target != null -> launchSettings(target)
                        BuildConfig.FLAVOR == "system" -> route(LauncherPersonalAssistantSettingActivity::class.java)
                        else -> home.set(Preference.ASSISTANT, (!assistantOn).toString())
                    }
                }
                Choice(state, Preference.DOWN, R.string.down)
                PreferenceRow(stringResource(R.string.search_settings),
                    settingLabel(Preference.SEARCH, state.get(Preference.SEARCH))) {
                    route(SearchSettingsActivity::class.java)
                }
                Choice(state, Preference.SPEED, R.string.speed)
                PreferenceRow(stringResource(R.string.animation_curve_settings)) {
                    route(AnimationCurveSettingsActivity::class.java)
                }
                PreferenceRow(stringResource(R.string.wallpaper_zoom_settings)) {
                    route(WallpaperZoomSettingsActivity::class.java)
                }
                PreferenceRow(stringResource(R.string.unlock_touch_settings)) {
                    route(UnlockTouchSettingsActivity::class.java)
                }
            }
            ToggleSetting(state, Preference.DOUBLE_TAP, R.string.double_tap, singleLineMargin)
        }
        settingsCard(R.string.layout_title) {
            ToggleSetting(state, Preference.FILL, R.string.fill_gaps, singleLineMargin)
            ToggleSetting(state, Preference.LOCK, R.string.lock_full, singleLineMargin)
            if (tablet) {
                ToggleRow(stringResource(R.string.no_word), state.get(Preference.NO_WORD) == "all", singleLineMargin) { enabled ->
                    home.set(Preference.NO_WORD, if (enabled) "all" else "off")
                }
            } else {
                Choice(state, Preference.NO_WORD, R.string.no_word)
                if (!state.simple) {
                    PreferenceRow(
                        stringResource(R.string.custom_layout),
                        settingLabel(Preference.GRID, state.get(Preference.GRID)),
                    ) { route(CustomLayoutSettingsActivity::class.java) }
                    PreferenceRow(
                        stringResource(R.string.dock_bar),
                        stringResource(if (state.dockBar) R.string.on else R.string.off),
                    ) { route(DockSettingsActivity::class.java) }
                }
            }
        }
        settingsCard(R.string.other) {
            val gestures = Settings.Global.getInt(contentResolver, "force_fsg_nav_bar", 0) == 1
            PreferenceRow(stringResource(R.string.system_navigation),
                stringResource(if (gestures) R.string.gesture_navigation else R.string.buttons_navigation)) {
                launchSettings(Intent("${packageName}.action.navigation_bar_type_settings").setPackage(packageName))
            }
            if (tablet) {
                ArrowPreference(
                    title = stringResource(R.string.recent_blur_preview),
                    summary = stringResource(R.string.blur_preview_summary),
                    onClick = openPrivacy,
                )
            } else {
                val recentsLabel = if (state.iosRecents) stringResource(R.string.recents_ios_style)
                    else settingLabel(Preference.RECENTS, state.get(Preference.RECENTS))
                PreferenceRow(stringResource(R.string.recents_style), recentsLabel) {
                    launchSettings(Intent("${packageName}.recents.task_stack_view_layout_style").setPackage(packageName))
                }
            }
            if (BuildConfig.FLAVOR == "standalone") {
                PreferenceRow(stringResource(R.string.icon_style)) { route(IconCustomizeActivity::class.java) }
                PreferenceRow(stringResource(R.string.hidden_apps)) { route(AllHideAppActivity::class.java) }
                PreferenceRow(stringResource(R.string.restore_apps)) { route(AllDeleteAppActivity::class.java) }
                PreferenceRow(stringResource(R.string.default_launcher)) {
                    launchSettings(Intent(Settings.ACTION_HOME_SETTINGS))
                }
            }
        }
        settingsCard {
            ArrowPreference(title = stringResource(R.string.about), onClick = { route(AboutActivity::class.java) })
        }
    }

    private fun LazyListScope.modeSettings(
        state: HomeState, drawerOnly: Boolean, open: (String) -> Unit,
    ) {
        if (!drawerOnly) item {
            val modes = Preference.choices.getValue(Preference.MODE)
            StylePreviews(Preference.MODE, if (tablet) modes.take(2) else modes, state.mode, tablet = tablet) { mode ->
                if (mode != "elderlyMan" || !requestSimpleMode()) home.set(Preference.MODE, mode)
            }
        }
        if (drawerOnly || state.drawer) settingsCard {
            SwitchPreference(
                title = stringResource(R.string.drawer_suggest),
                summary = stringResource(R.string.drawer_suggest_summary),
                checked = state.enabled(Preference.SHOW_SUGGESTIONS),
                onCheckedChange = { home.set(Preference.SHOW_SUGGESTIONS, it.toString()) },
            )
            PreferenceRow(stringResource(R.string.drawer_cats)) {
                open("CATEGORY_SETTINGS")
            }
            PreferenceRow(stringResource(R.string.drawer_bg),
                settingLabel(Preference.DRAWER_COLOR, state.get(Preference.DRAWER_COLOR))) {
                open("DRAWER_COLOR_SETTINGS")
            }
            Choice(state, Preference.DRAWER_SCROLL, R.string.drawer_scroll)
            ToggleSetting(state, Preference.ADD_TO_HOME, R.string.drawer_add)
            ToggleSetting(state, Preference.COLOR_FILTER, R.string.drawer_color_search)
            SwitchPreference(
                title = stringResource(R.string.drawer_color_animation),
                enabled = state.enabled(Preference.COLOR_FILTER),
                checked = state.enabled(Preference.COLOR_ANIMATION),
                onCheckedChange = { home.set(Preference.COLOR_ANIMATION, it.toString()) },
            )
            if (BuildConfig.FLAVOR == "standalone" || internationalBuild) {
                ToggleSetting(state, Preference.AUTO_SEARCH, R.string.drawer_search)
            }
        } else if (BuildConfig.FLAVOR == "standalone") settingsCard {
            Choice(state, Preference.UP, R.string.up)
        }
    }

    private fun LazyListScope.personalAssistantSettings(state: HomeState) {
        item {
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            var revision by remember { mutableIntStateOf(0) }
            DisposableEffect(lifecycle) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) revision++
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer) }
            }
            val hasGoogle = remember(revision) {
                internationalBuild && runCatching {
                    packageManager.getApplicationInfo("com.google.android.googlequicksearchbox", 0).enabled
                }.getOrDefault(false)
            }
            val selected = remember(revision, state.enabled(Preference.ASSISTANT), hasGoogle) {
                if (!state.enabled(Preference.ASSISTANT)) PA_NONE
                else {
                    val saved = runCatching {
                        Settings.System.getString(contentResolver, SWITCH_PA_KEY)
                    }.getOrNull()
                    when {
                        saved == PA_NONE -> PA_NONE
                        saved == PA_GOOGLE && hasGoogle -> PA_GOOGLE
                        else -> PA_MIUI
                    }
                }
            }
            fun choose(choice: String) {
                val enabled = choice != PA_NONE
                if (BuildConfig.FLAVOR == "system") {
                    runCatching { Settings.System.putString(contentResolver, SWITCH_PA_KEY, choice) }
                        .onFailure { home.toast(R.string.save_failed) }
                }
                home.set(Preference.ASSISTANT, enabled.toString())
                revision++
            }
            val options = buildList {
                add(PA_MIUI to R.string.personal_assistant)
                if (hasGoogle) add(PA_GOOGLE to R.string.personal_assistant_google)
                add(PA_NONE to R.string.personal_assistant_none)
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PreferencesGroup {
                    for ((value, label) in options) {
                        RadioButtonPreference(
                            title = stringResource(label),
                            selected = selected == value,
                            onClick = { choose(value) },
                        )
                    }
                }
                val external = if (BuildConfig.FLAVOR == "system" && selected == PA_MIUI) assistantSettings() else null
                if (external != null) {
                    PreferencesGroup {
                        ArrowPreference(
                            title = stringResource(R.string.personal_assistant),
                            onClick = { launchSettings(external) },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun SearchStyle(state: HomeState) {
        val style = state.get(Preference.SEARCH)
        Column {
            PreferencesGroup(Modifier.padding(horizontal = 12.dp)) {
                SwitchPreference(
                    title = stringResource(R.string.search_settings),
                    insideMargin = singleLineMargin,
                    checked = style != "0",
                    onCheckedChange = { home.set(Preference.SEARCH, if (it) "2" else "0") },
                )
            }
            androidx.compose.animation.AnimatedVisibility(style != "0") {
                val types = if (internationalBuild) listOf("2", "4", "1") else listOf("2", "3", "1")
                StylePreviews(Preference.SEARCH, types, style) { home.set(Preference.SEARCH, it) }
            }
            if (BuildConfig.FLAVOR == "standalone") PreferencesGroup(Modifier.padding(12.dp)) {
                Choice(state, Preference.UP, R.string.up)
                Choice(state, Preference.DOWN, R.string.down)
            }
        }
    }

    @Composable
    private fun ShortcutList(state: HomeState, catalog: Catalog, remove: (AppEntry) -> Unit) {
        val hidden = state.hidden
        val eligible by produceState<List<AppEntry>?>(null, hidden, catalog) {
            value = withContext(Dispatchers.IO) { ShortcutVisibility.managedApps(catalog, state, home.apps) }
        }
        val entries = eligible ?: return
        if (entries.isEmpty()) BasicComponent(title = stringResource(R.string.no_results))
        for (entry in entries) {
            val visible = entry.key.key !in hidden
            SwitchPreference(
                title = entry.title,
                checked = visible,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 20.dp),
                startAction = { AppIcon(entry, 36.dp, Modifier.padding(end = 12.dp)) },
                onCheckedChange = { checked ->
                    if (checked) home.edit { it.withHiddenIcons(it.hidden - entry.key.key, catalog) }
                    else remove(entry)
                },
            )
        }
    }

    private fun privacySettings(): Intent? {
        if (BuildConfig.FLAVOR != "system") return null
        return listOf("com.miui.securitycenter", "com.android.settings").firstNotNullOfOrNull { name ->
            val intent = Intent("$name.action.PRIVACY_THUMBNAIL_BLUR_SETTING").setPackage(name)
            intent.takeIf { it.resolveActivity(packageManager) != null }
        }
    }

    private fun LazyListScope.privacyApps(state: HomeState, catalog: Catalog) {
        val packages = catalog.entries.distinctBy { it.packageName }
        val hidden = state.entries(Preference.BLURRED)
        itemsIndexed(packages, key = { _, app -> app.packageName }) { index, app ->
            val top = if (index == 0) CardDefaults.CornerRadius else 0.dp
            val bottom = if (index == packages.lastIndex) CardDefaults.CornerRadius else 0.dp
            SwitchPreference(
                title = app.title,
                modifier = Modifier.padding(horizontal = 12.dp)
                    .squircleSurface(MiuixTheme.colorScheme.surfaceContainer, top, top, bottom, bottom),
                checked = app.packageName in hidden,
                startAction = { AppIcon(app, 36.dp, Modifier.padding(end = 12.dp)) },
                onCheckedChange = { checked ->
                    home.edit { latest ->
                        if (checked == (app.packageName in latest.entries(Preference.BLURRED))) latest
                        else latest.toggleEntry(Preference.BLURRED, app.packageName)
                    }
                },
            )
        }
    }
}
