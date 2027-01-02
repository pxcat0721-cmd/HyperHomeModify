package com.miui.home

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.net.Uri
import android.database.ContentObserver
import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import android.os.Looper
import androidx.core.database.sqlite.transaction
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.getSystemService
import com.miui.home.launcher.badge.BadgeStore
import com.miui.home.launcher.PinnedShortcuts
import com.miui.home.launcher.InstallProgress
import com.miui.home.launcher.resolveInstallations
import com.miui.home.launcher.restoreDownloads
import com.miui.home.launcher.updateProgress
import com.miui.home.model.AppCatalog
import com.miui.home.model.AppKey
import com.miui.home.model.Catalog
import com.miui.home.model.DrawerCategories
import com.miui.home.model.HomeDatabase
import com.miui.home.model.FolderPredictions
import com.miui.home.model.HomeState
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import com.miui.home.model.LAPTOP
import com.miui.home.model.isLauncherTablet
import com.miui.home.model.populateLaptop
import com.miui.home.model.parsedIntent
import java.io.File
import com.miui.home.recents.HomeTransitions
import com.miui.home.recents.SystemUiConnection
import com.miui.home.recents.SwitchPreview
import com.miui.home.recents.NavigationActions
import com.miui.home.recents.OverviewMotion
import com.miui.home.recents.WallpaperMotion
import com.miui.home.settings.SystemPreferences
import com.miui.home.launcher.ToggleShortcuts
import com.miui.home.launcher.DesktopOrganizer
import com.miui.home.launcher.WallpaperPalette
import com.miui.home.widget.LauncherWidgetHost
import com.miui.home.widget.QuickSearchWidgets
import com.miui.home.widget.WidgetMaterials
import com.miui.home.widget.ServiceDelivery
import com.miui.home.widget.SystemMaml
import com.miui.home.widget.ThemeStore
import com.miui.home.widget.launcherFlags
import com.miui.home.widget.mamlConfig
import com.miui.home.widget.photoAlbum
import com.miui.home.widget.bindingOptions
import com.miui.home.widget.requiresSetup
import com.miui.home.widget.minuteUpdates
import com.miui.home.model.Preference
import com.miui.home.model.Workspace
import com.miui.home.model.appKey
import com.miui.home.model.packageName
import com.miui.home.model.secondPackage
import com.miui.home.model.syncGameSpace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val Context.home: HomeApplication get() = applicationContext as HomeApplication

class HomeApplication : Application() {
    private val trialState = if (BuildConfig.BUILD_TYPE == "benchmark") {
        androidx.compose.runtime.mutableStateOf<HomeTrial?>(null)
    } else null
    internal var trial: HomeTrial?
        get() = trialState?.value
        set(value) { trialState?.value = value }
    private val systemPreferences by lazy { SystemPreferences(this) }
    val transitions by lazy { HomeTransitions(this) }
    internal val backHook by lazy { com.miui.home.recents.BackHookBridge(this) }
    val systemUi by lazy { SystemUiConnection(this) }
    val navigationActions by lazy { NavigationActions(this) }
    val wallpaperMotion by lazy { WallpaperMotion(this) }
    internal val wallpaperPalette by lazy { WallpaperPalette(this) }
    val splitScreen = com.miui.home.recents.SplitScreen()
    internal val desktopWindows by lazy { com.miui.home.recents.DesktopWindows(this) }
    internal var appDock: com.miui.home.ui.AppDock? = null
    val apps by lazy { AppCatalog(this) }
    // Resolve the shared engine off the main thread. A transient lookup failure
    // can be retried when Home returns without replacing any attached host.
    internal var mamlRuntime by mutableStateOf(newMamlLookup())
        private set

    private fun newMamlLookup() = lazy { SystemMaml.find(this) }

    internal fun retryMissingMaml() {
        if (BuildConfig.FLAVOR == "system" && mamlRuntime.isInitialized() && mamlRuntime.value == null) {
            mamlRuntime = newMamlLookup()
        }
    }

    internal val toggles by lazy { ToggleShortcuts(this) }
    internal val folderPredictions by lazy { FolderPredictions(this) }
    val pinnedShortcuts by lazy { PinnedShortcuts(this) }
    val database by lazy { HomeDatabase(createDeviceProtectedStorageContext()) }
    val categories by lazy { DrawerCategories(createDeviceProtectedStorageContext()) }
    internal val organizer by lazy { DesktopOrganizer(this) }
    val widgetHost by lazy { LauncherWidgetHost(this) }
    internal val quickSearchWidgets by lazy { QuickSearchWidgets(this) }
    internal val widgetMaterials by lazy { WidgetMaterials(this) }
    internal val serviceDelivery by lazy { ServiceDelivery(this) }
    internal val themeStore by lazy { ThemeStore(this) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    internal val clock by lazy { minuteUpdates() }
    private val current = MutableStateFlow<HomeState?>(null)
    private val persistentState = current.asStateFlow()
    val state get() = trial?.state ?: persistentState
    private val installed = MutableStateFlow(Catalog(emptyList()))
    private val installedCatalog = installed.asStateFlow()
    val catalog get() = trial?.catalog ?: installedCatalog
    val badgeStore by lazy { BadgeStore(this) }
    internal val haptics by lazy { HomeHaptics(this) }
    internal val relay by lazy { com.miui.home.launcher.Handoff(this) }
    internal val mirror by lazy { com.miui.home.launcher.MirrorApps(this) }
    val badges get() = trial?.badges ?: badgeStore.counts
    val downloads = MutableStateFlow<Map<String, InstallProgress>>(emptyMap())
    val activeScreen = MutableStateFlow(1L)
    val openPage = MutableStateFlow<Long?>(null)
    @Volatile var previewWindow: java.lang.ref.WeakReference<android.view.Window>? = null
    internal var launcherWindow: java.lang.ref.WeakReference<android.view.Window>? = null
    @Volatile internal var userPresent: java.lang.ref.WeakReference<com.miui.home.launcher.UserPresentAnimation>? = null
    val visible = MutableStateFlow(false)
    var resumed = false
    var launcherFocused = false
    var overviewWindowFocused = false
    var recentsResumed = false
    val overviewFocused get() = launcherFocused || overviewWindowFocused || recentsResumed
    internal var gestureLesson: ((android.view.MotionEvent) -> Boolean)? = null
    @Volatile internal var intentBallReady: ((String) -> android.os.Bundle?)? = null
    val desktopFocused get() = (resumed || transitions.returning != null) && !transitions.launching
    val overview = MutableStateFlow(false)
    internal val overviewMotion = OverviewMotion(this)
    internal val recentsKeyboard by lazy { com.miui.home.recents.RecentsKeyboard(this) }
    val switchPreview = MutableStateFlow<SwitchPreview?>(null)
    val coveringWindows = MutableStateFlow(emptySet<String>())
    val gestureOwners = MutableStateFlow(emptySet<String>())
    val systemUiFlags = MutableStateFlow(0L)
    val lastFailure = MutableStateFlow(false)
    private val lock = Any()
    private var undoWidgets = emptyList<Item>()

    override fun onCreate() {
        super.onCreate()
        if (getProcessName().endsWith(":safe_mode")) return
        systemPreferences.observe()
        if (BuildConfig.FLAVOR == "system") {
            wallpaperPalette.start()
            widgetMaterials.start()
            scope.launch {
                runCatching { organizer.resumeBackup() }
                    .onFailure { Log.w("HomeReorganize", "Cannot schedule backup cleanup", it) }
            }
            val uri = Uri.parse("content://com.miui.securitycenter.provider/update_privacyapps_icon")
            runCatching { contentResolver.registerContentObserver(uri, true, securityApps) }
                .onFailure { Log.d("OpenHome", "Security app visibility updates unavailable") }
        }
        navigationActions.observe()
        com.miui.home.launcher.PackageUpdates(this).register()
        badgeStore.start()
        getSystemService<LauncherApps>()?.registerCallback(packages)
        registerReceiver(changes, IntentFilter().apply {
            addAction(Intent.ACTION_USER_UNLOCKED)
            addAction(Intent.ACTION_LOCALE_CHANGED)
            addAction(Intent.ACTION_MANAGED_PROFILE_AVAILABLE)
            addAction(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE)
            addAction(Intent.ACTION_MANAGED_PROFILE_ADDED)
            addAction(Intent.ACTION_MANAGED_PROFILE_REMOVED)
        })
        initialize()
    }

    fun initialize() = initialize(emptySet())

    internal fun initialize(changedPackages: Set<String>, prune: Boolean = true) {
        apps.marketIcons.refresh()
        scope.launch {
            runCatching {
                refresh(changedPackages, prune)
                val loaded = change { state ->
                    restoreHostBindings(state).updateLayouts { _, space -> space.resolveInstallations(installed.value.entries) }
                }
                restoreDownloads(loaded)
                restoreMissingWidgets(loaded)
                if (BuildConfig.FLAVOR == "system") mirror.start()
                lastFailure.value = false
            }.onFailure {
                Log.e("OpenHome", "Failed to load the workspace", it)
                lastFailure.value = true
            }
        }
    }

    private fun restoreHostBindings(state: HomeState): HomeState {
        if (BuildConfig.FLAVOR != "system" || getSystemService<UserManager>()?.isUserUnlocked != true) return state
        val manager = getSystemService<AppWidgetManager>() ?: return state
        val bound = runCatching { widgetHost.appWidgetIds.toSet() }.getOrNull() ?: return state
        if (bound.isEmpty()) return state
        return state.updateLayouts { mode, layout ->
            // Pin and broadcast installs made by earlier builds may lack the
            // provider flag. Recover it before computing host bounds.
            val widgets = layout.items.filter { it.type == ItemType.WIDGET && it.widgetId > 0 }
            if (widgets.isEmpty()) return@updateLayouts layout
            val missing = widgets.filter { it.isStandardWidget && it.widgetId in bound }
            val restored = if (missing.isEmpty()) layout else {
                val flags = missing.associate { item ->
                    item.id to runCatching {
                        val info = manager.getAppWidgetInfo(item.widgetId)
                        if (info?.provider == item.provider?.let(ComponentName::unflattenFromString)) {
                            info?.launcherFlags(this) ?: 0
                        } else 0
                    }.getOrDefault(0)
                }
                if (flags.values.none { it != 0 }) layout
                else layout.copy(items = layout.items.map { item ->
                    val flag = flags[item.id] ?: 0
                    if (flag == 0) item else item.copy(flags = item.flags or flag)
                })
            }
            if (widgets.all { it.widgetId in bound }) return@updateLayouts restored
            runCatching {
                val replacements = database.stockWidgets(mode, layout.grid).filter { widget ->
                    if (widget.widgetId !in bound || state.ownsWidget(widget.widgetId)) return@filter false
                    val provider = manager.getAppWidgetInfo(widget.widgetId) ?: return@filter false
                    provider.provider == widget.provider?.let(ComponentName::unflattenFromString) &&
                        apps.serial(provider.profile) == widget.profile
                }
                restored.restoreWidgetBindings(bound, replacements)
            }.onFailure { Log.w("HomeWidgets", "Cannot reconcile $mode widget bindings", it) }.getOrDefault(restored)
        }
    }

    // A system launcher mode change can drop the entire host, leaving old IDs
    // in inactive layouts. Only bind providers that do not need a setup screen.
    private fun restoreMissingWidgets(state: HomeState) {
        if (BuildConfig.FLAVOR != "system" || getSystemService<UserManager>()?.isUserUnlocked != true) return
        val manager = getSystemService<AppWidgetManager>() ?: return
        val widgets = state.workspace.items.filter { it.type == ItemType.WIDGET && (it.widgetId > 0 || it.widgetId < -1) }
        if (widgets.isEmpty()) return
        val bound = runCatching { widgetHost.appWidgetIds.toSet() }.getOrNull() ?: return
        for (item in widgets) {
            if (item.widgetId in bound) continue
            runCatching {
                val name = item.provider?.let(ComponentName::unflattenFromString) ?: return@runCatching
                val user = getSystemService<UserManager>()?.getUserForSerialNumber(item.profile) ?: return@runCatching
                val info = manager.getInstalledProvidersForPackage(name.packageName, user)
                    .firstOrNull { it.provider == name } ?: return@runCatching
                if (info.requiresSetup(this)) return@runCatching
                val id = widgetHost.allocateAppWidgetId()
                try {
                    if (!manager.bindAppWidgetIdIfAllowed(id, user, name, info.bindingOptions(this))) return@runCatching
                    change { current ->
                        if (current.mode != state.mode || item !in current.workspace.items) current
                        else if (item.widgetId > 0) current.remapWidgets(mapOf(item.widgetId to id))
                        else current.copy(workspace = current.workspace.copy(items = current.workspace.items.map {
                            if (it.id == item.id) it.copy(widgetId = id) else it
                        }))
                    }
                } finally {
                    releaseUnusedWidget(id)
                }
            }.onFailure { Log.w("HomeWidgets", "Cannot restore missing widget binding", it) }
        }
    }

    fun load(): HomeState = synchronized(lock) {
        current.value ?: (database.load()?.let { persisted ->
            val synced = restoreMamlBindings(systemPreferences.initial(persisted))
            if (synced != persisted) database.save(persisted, synced)
            synced
        } ?: run {
            check(getSystemService<UserManager>()!!.isUserUnlocked)
            val catalog = installed.value.takeIf { it.entries.isNotEmpty() } ?: apps.scan()
            systemPreferences.initial(database.initialState(catalog)).also { database.save(null, it) }
        }).also { current.value = it }
    }

    private fun restoreMamlBindings(state: HomeState): HomeState {
        if (BuildConfig.FLAVOR != "system") return state
        return state.updateLayouts { mode, layout ->
            if (layout.items.none { it.type == ItemType.MAML && it.attributes["uri"] == null }) {
                return@updateLayouts layout
            }
            runCatching {
                val stock = database.stockWidgets(mode, layout.grid, ItemType.MAML)
                layout.restoreMamlBindings(stock) { it.mamlConfig(this).length() > 0L }
            }.onFailure { Log.w("HomeWidgets", "Cannot restore edited widgets for $mode", it) }.getOrDefault(layout)
        }
    }

    private fun notifyTable(table: String) {
        val uri = Uri.parse("content://$packageName.launcher.settings/$table")
        runCatching { contentResolver.notifyChange(uri, null) }
            .onFailure { Log.w("OpenHome", "Unable to notify $table observers", it) }
    }

    fun <T> updateTables(action: (SQLiteDatabase) -> T): T = synchronized(lock) {
        val prior = load()
        val db = database.writableDatabase
        var updated = prior
        val result = db.transaction {
            val result = action(this)
            updated = database.providerState(this)
            result
        }
        publish(prior, updated)
        result
    }

    fun change(transform: (HomeState) -> HomeState): HomeState = synchronized(lock) {
        val before = load()
        val updated = transform(before)
        val next = if (updated.workspace !== before.workspace) updated.clearMissingStackSelections() else updated
        if (before != next) {
            database.save(before, next)
            publish(before, next)
        }
        next
    }

    private fun publish(before: HomeState, after: HomeState) {
        current.value = after
        val old = before.workspace
        val active = after.workspace
        if (before.mode != after.mode) scope.launch { restoreMissingWidgets(after) }
        if (before.get(Preference.SEARCH) == "4" && after.get(Preference.SEARCH) != "4") {
            scope.launch {
                runCatching { quickSearchWidgets.unbindIfDisabled() }
                    .onFailure { Log.w("HomeSearch", "Unable to release search widget", it) }
            }
        }
        if (old.items != active.items || before.savedLayouts != after.savedLayouts) {
            releaseRemovedWidgets(before.widgetItems().toList(), after.widgetItems().toList())
            pinnedShortcuts.releaseRemoved(before, after)
        }
        if (old.items != active.items) notifyTable("favorites")
        if (old.screens != active.screens || old.screenMetadata != active.screenMetadata) notifyTable("screens")
        if (before.preferences != after.preferences || old.defaultScreen != active.defaultScreen || old.grid != active.grid) {
            runCatching { systemPreferences.sync(before, after) }
                .onFailure { Log.w("OpenHome", "Unable to mirror launcher settings", it) }
        }
    }

    private fun HomeState.widgetItems(): Sequence<Item> =
        (sequenceOf(workspace) + savedLayouts.values.asSequence()).flatMap { it.items.asSequence() }
            .filter { it.type == ItemType.WIDGET || it.type == ItemType.MAML }

    private fun Item.themePath(): String? = parsedIntent()?.getStringExtra("mamlUri")
        ?.let(Uri::parse)?.takeIf { it.scheme == "file" }?.path

    internal fun lastThemeWidgetId(): Int {
        val state = load()
        return (sequenceOf(state.workspace) + state.savedLayouts.values.asSequence())
            .flatMap { it.items.asSequence() }
            .filter { it.type == ItemType.MAML || it.type == ItemType.SERVICE_DELIVERY }
            .maxOfOrNull { it.widgetId } ?: 0
    }

    internal fun retainOrganizerWidgets(layout: Workspace?) = synchronized(lock) {
        val previous = undoWidgets
        undoWidgets = layout?.items.orEmpty()
            .filter { it.type == ItemType.WIDGET || it.type == ItemType.MAML }
            .map { it.copy(icon = null) }
        if (previous.isNotEmpty()) releaseRemovedWidgets(previous, undoWidgets)
    }

    internal fun ownsWidgetId(id: Int) = synchronized(lock) {
        load().ownsWidget(id) || undoWidgets.any { it.type == ItemType.WIDGET && it.widgetId == id }
    }

    fun releaseUnusedWidget(id: Int) {
        synchronized(lock) {
            if (id <= 0 || ownsWidgetId(id)) return
            runCatching {
                if (id in widgetHost.appWidgetIds) widgetHost.deleteAppWidgetId(id)
            }.onFailure { Log.w("HomeWidgets", "Unable to release widget binding", it) }
        }
    }

    // Recheck ownership after the commit. The undo window can outlive the
    // launcher process, a mode change, or a replacement of the entire widget.
    private fun releaseRemovedWidgets(before: List<Item>, after: List<Item>) {
        fun List<Item>.themes() = filter { it.type == ItemType.MAML }
        fun List<Item>.albums() = themes().mapNotNull { it.photoAlbum(this@HomeApplication) }.toSet()
        fun List<Item>.archives() = themes().mapNotNull { it.themePath() }.toSet()
        fun List<Item>.bindings() = filter { it.type == ItemType.WIDGET }.map { it.widgetId }.toSet()
        val albums = before.albums() - after.albums()
        val archives = before.archives() - after.archives()
        val bindings = before.bindings() - after.bindings()
        if (bindings.isEmpty() && albums.isEmpty() && archives.isEmpty()) return
        scope.launch {
            bindings.forEach(::releaseUnusedWidget)
            if (albums.isEmpty() && archives.isEmpty()) return@launch
            synchronized(lock) {
                val retained = load().widgetItems().toList() + undoWidgets
                for (album in albums - retained.albums()) album.deleteRecursively()
                val directory = File(createDeviceProtectedStorageContext().filesDir, "open_maml")
                for (path in archives - retained.archives()) {
                    val file = File(path)
                    if (file.parentFile == directory && file.name.startsWith("widget-") && file.extension == "mtz") {
                        file.delete()
                    }
                    val bundle = file.parentFile ?: continue
                    if (bundle.parentFile == directory && bundle.name.startsWith("widget-") && file.extension == "zip") {
                        runCatching {
                            if (bundle.canonicalFile.parentFile == directory.canonicalFile) bundle.deleteRecursively()
                        }.onFailure { Log.w("HomeWidgets", "Cannot release widget files", it) }
                    }
                }
            }
        }
    }

    fun edit(onSaved: ((HomeState) -> Unit)? = null, transform: (HomeState) -> HomeState) {
        trial?.let { session ->
            val next = session.edit(transform)
            onSaved?.invoke(next)
            return
        }
        scope.launch {
            runCatching { change(transform) }.onSuccess { saved ->
                if (onSaved != null) withContext(Dispatchers.Main) { onSaved(saved) }
            }.onFailure {
                Log.e("OpenHome", "Failed to update workspace", it)
                withContext(Dispatchers.Main) { toast(R.string.save_failed) }
            }
        }
    }

    fun layout(transform: (Workspace) -> Workspace) = edit { state ->
        if (state.locked) return@edit state
        var layout = transform(state.workspace)
        val newFolders = layout.items.filter { item ->
            item.isFolder && item.title.isBlank() && state.workspace.items.none { it.id == item.id }
        }
        for (folder in newFolders) {
            val members = layout.children(folder.id).mapNotNull(installed.value::resolve)
            val label = categories.suggestFolder(members) ?: continue
            layout = layout.rename(folder.id, label)
        }
        state.copy(workspace = layout)
    }

    fun markLaunched(key: AppKey) {
        if (trial != null) return
        badgeStore.launched(key)
        val state = current.value ?: return
        fun Workspace.hasNewApp() = items.any { it.isNewInstall && it.appKey() == key }
        if (!state.workspace.hasNewApp() && state.savedLayouts.values.none { it.hasNewApp() }) return
        edit { latest ->
            latest.updateLayouts { _, layout ->
                if (!layout.hasNewApp()) return@updateLayouts layout
                layout.copy(items = layout.items.map {
                    if (it.isNewInstall && it.appKey() == key) it.copy(flags = it.flags and (4 or 256).inv()) else it
                })
            }
        }
    }

    fun removeWidgets(component: ComponentName, profile: Long): Int {
        var count = 0
        change { state ->
            val ids = state.workspace.items.filter { item ->
                item.type == ItemType.WIDGET && item.profile == profile &&
                    item.provider?.let(ComponentName::unflattenFromString) == component
            }.mapTo(mutableSetOf()) { it.id }
            count = ids.size
            if (ids.isEmpty()) state
            else state.copy(workspace = state.workspace.remove(ids, false)).syncGameSpace(installed.value)
        }
        return count
    }

    fun set(key: String, value: String) = edit { it.setting(key, value) ?: it }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (BuildConfig.FLAVOR == "system" && state.value != null && isLauncherTablet()) {
            edit { systemPreferences.tabletState(it) }
        }
    }

    fun toast(message: Int) = mainExecutor.execute {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private val securityHandler = Handler(Looper.getMainLooper())
    private val updateVisibility = Runnable { scope.launch { refresh() } }
    private val securityApps = object : ContentObserver(securityHandler) {
        override fun onChange(selfChange: Boolean) {
            securityHandler.removeCallbacks(updateVisibility)
            securityHandler.postDelayed(updateVisibility, 80L)
        }
    }

    private fun refresh(changedPackages: Set<String> = emptySet(), prune: Boolean = true) {
        val previous = installed.value.takeIf { changedPackages.isNotEmpty() }
        val catalog = apps.scan(previous, changedPackages)
        if (previous == null) apps.invalidate()
        // Repair existing rows before the tablet inventory or an install
        // callback can append the new component as a second icon.
        if (current.value == null) installed.value = catalog
        val unlocked = getSystemService<UserManager>()?.isUserUnlocked == true
        change { state ->
            val rebound = catalog.rebindApplications(state)
            if (prune && unlocked) catalog.pruneUnavailableApplications(rebound, apps::isRetainedActivity) else rebound
        }
        installed.value = catalog
        if (catalog.storedGames.isNotEmpty() || isLauncherTablet()) change { state ->
            val next = if (state.laptop) state else state.syncGameSpace(catalog)
            val inventory = next.savedLayouts[com.miui.home.model.LAPTOP_APPS]
            val filtered = inventory?.items.orEmpty().filter {
                it.type == ItemType.APP && it.appKey()?.component?.let(apps::excludes) == true
            }.mapTo(mutableSetOf()) { it.id }
            val clean = if (inventory == null || filtered.isEmpty()) next else next.copy(
                savedLayouts = next.savedLayouts + (com.miui.home.model.LAPTOP_APPS to inventory.remove(filtered, true)))
            clean.populateLaptop(catalog, resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL)
        }
        if (BuildConfig.DEBUG) {
            Log.d("OpenHome", "Storage profiles=${catalog.storedGames.size} games=${catalog.storedGames.values.sumOf { it.size }}")
        }
    }

    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = initialize()
    }

    private val packages = object : LauncherApps.Callback() {
        override fun onPackageAdded(packageName: String, user: UserHandle) {
            scope.launch {
                refresh(setOf(packageName))
                val profile = apps.serial(user)
                change { state ->
                    val candidates = installed.value.entries.filter {
                        it.packageName == packageName && it.key.profile == profile
                    }
                    state.updateLayouts { mode, space ->
                        val restored = space.resolveInstallations(candidates)
                        if (mode == LAPTOP || mode == "drawer" && !state.enabled(Preference.ADD_TO_HOME)) return@updateLayouts restored
                        val existing = restored.items.mapNotNull { it.appKey() }.toSet()
                        candidates.filterNot { it.key in existing }.fold(restored) { layout, entry ->
                            layout.add(entry.item().copy(flags = 4), layout.screens.last())
                        }
                    }
                }
                if (user == android.os.Process.myUserHandle()) updateProgress(mapOf(packageName to -100))
            }
        }

        override fun onPackageRemoved(packageName: String, user: UserHandle) {
            scope.launch {
                refresh(setOf(packageName), prune = false)
                val profile = apps.serial(user)
                if (profile < 0 || apps.isInstalled(packageName, user)) return@launch
                badgeStore.setCount(packageName, profile, 0, persist = true)
                if (user == android.os.Process.myUserHandle()) updateProgress(mapOf(packageName to -100))
                change { state ->
                    state.updateLayouts { _, space ->
                        val removed = space.items.filter {
                            it.type != ItemType.PIN_APP && it.profile == profile &&
                                (it.packageName() == packageName || it.secondPackage() == packageName)
                        }.mapTo(mutableSetOf()) { it.id }
                        if (removed.isEmpty()) space else space.remove(removed, state.enabled(Preference.FILL))
                    }
                }
            }
        }

        override fun onPackageChanged(packageName: String, user: UserHandle) {
            if (packageName == "com.miui.voiceassist") navigationActions.refresh()
            scope.launch {
                refresh(setOf(packageName))
                val progress = downloads.value[packageName]
                if (user == android.os.Process.myUserHandle() && progress?.percent == 100) {
                    updateProgress(mapOf(packageName to -100))
                }
            }
        }

        override fun onShortcutsChanged(packageName: String, shortcuts: List<ShortcutInfo>, user: UserHandle) {
            pinnedShortcuts.refresh(packageName, user)
        }

        override fun onPackagesSuspended(packageNames: Array<out String>, user: UserHandle) = initialize(packageNames.toSet())

        override fun onPackagesUnsuspended(packageNames: Array<out String>, user: UserHandle) = initialize(packageNames.toSet())

        override fun onPackagesAvailable(names: Array<out String>, user: UserHandle, replacing: Boolean) =
            initialize(names.toSet())

        override fun onPackagesUnavailable(names: Array<out String>, user: UserHandle, replacing: Boolean) {
            if (!replacing) initialize(names.toSet(), prune = false)
        }
    }
}
