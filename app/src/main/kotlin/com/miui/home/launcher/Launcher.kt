package com.miui.home.launcher

import com.miui.home.MotionScene

import android.app.ActivityOptions
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentSender
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import com.miui.home.model.Preference
import com.miui.home.recents.freeformOptions
import android.graphics.Rect
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.lifecycle.lifecycleScope
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.miui.home.recents.HomeTransitions
import com.miui.home.recents.RecentsNavigation
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.miui.home.ui.enableWallpaperEdges
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.getSystemService
import com.miui.home.R
import com.miui.home.home
import com.miui.home.model.AppEntry
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import com.miui.home.model.isLauncherTablet
import com.miui.home.model.foldableDevice
import com.miui.home.model.parsedIntent
import com.miui.home.model.secondPackage
import com.miui.home.model.horizontalSplit
import com.miui.home.ui.HomeScreen
import com.miui.home.ui.HomeTheme
import com.miui.home.widget.WidgetController
import com.miui.home.widget.AssistantWidgets
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.launch

open class Launcher : ComponentActivity() {
    val primary get() = this !is SecondaryDisplayLauncher && display?.displayId == android.view.Display.DEFAULT_DISPLAY
    private var wallpaperWindow: IBinder? = null
    internal var userPresent: UserPresentAnimation? = null
        private set
    internal var widgetLaunch: WidgetLaunch? = null
    private var splitLaunch: kotlinx.coroutines.Job? = null
    internal val assistant = AssistantOverlay(this)
    internal val search = SearchOverlay(this) { searchEvents++ }
    val assistantWidgets by lazy { AssistantWidgets(this) }
    var pickingGrid by mutableStateOf(false)
        private set
    var pickerEditing by mutableStateOf(false)
    val widgets by lazy { WidgetController(this) }
    var homeEvents by mutableIntStateOf(0)
        private set
    var searchEvents by mutableIntStateOf(0)
        private set
    var workEvents by mutableIntStateOf(0)
        private set
    var classicPickerEvents by mutableIntStateOf(0)
    var editEvents by mutableIntStateOf(0)
        private set
    var focusLostEvents by mutableIntStateOf(0)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updateHomeOrientation(resources.configuration, isInMultiWindowMode)
        enableWallpaperEdges()
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        widgets.restore(savedInstanceState)
        if (primary) userPresent = UserPresentAnimation(this)
        pickingGrid = savedInstanceState?.getBoolean(GRID_PICKER) ?: intent.getBooleanExtra(GRID_PICKER, false)
        if (intent.action == Intent.ACTION_SHOW_WORK_APPS) workEvents++
        setContent {
            HomeTheme { HomeScreen(this) }
        }
    }

    private val gridListener = SharedPreferences.OnSharedPreferenceChangeListener { _, name ->
        if (name == PREVIEW_CELLS && home.resumed) consumeGridRequest()
    }

    private fun consumeGridRequest() {
        val preferences = launcherPreferences
        if (!preferences.getBoolean(PREVIEW_CELLS, false)) return
        preferences.edit().putBoolean(PREVIEW_CELLS, false).apply()
        if (home.state.value?.locked == true) {
            home.toast(R.string.locked)
            return
        }
        search.close()
        assistant.close()
        home.overviewMotion.close()
        pickingGrid = true
    }

    override fun onStart() {
        super.onStart()
        assistant.state(1)
        if (primary) {
            launcherPreferences.registerOnSharedPreferenceChangeListener(gridListener)
            search.state(1)
            home.retryMissingMaml()
            widgets.start()
            home.launcherWindow = java.lang.ref.WeakReference(window)
            home.visible.value = true
        }
    }

    override fun onResume() {
        super.onResume()
        if (primary) {
            val scene = MotionScene.Resume.start()
            android.view.Choreographer.getInstance().postFrameCallback { scene.close() }
        }
        assistant.state(3)
        if (primary) {
            search.resume()
            assistantWidgets.finishEditing()
            home.apps.marketIcons.refresh()
            if (home.state.value?.laptop == true) home.desktopWindows.refresh()
            home.resumed = true
            home.launcherFocused = hasWindowFocus()
            if (home.launcherFocused && home.transitions.gestures?.active != true) {
                RecentsNavigation.setRecentsBehindSystemBars(true)
            }
            home.appDock?.onHome()
            consumeGridRequest()
            home.badgeStore.onAppResumed()
            userPresent?.onResume()
            home.transitions.resetWallpaper()
        }
        if (home.state.value?.enabled(Preference.ASSISTANT) == false) {
            window.decorView.postDelayed({
                if (hasWindowFocus() && home.state.value?.enabled(Preference.ASSISTANT) == false) assistant.release()
            }, 900)
        }
    }

    override fun onPause() {
        userPresent?.onPause()
        finishShadePull()
        search.pause()
        if (primary) {
            home.resumed = false
            home.launcherFocused = false
        }
        assistant.state(1)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (primary) home.launcherFocused = hasFocus
        if (hasFocus) {
            if (primary && home.transitions.gestures?.active != true) {
                RecentsNavigation.setRecentsBehindSystemBars(true)
            }
            userPresent?.show()
        } else {
            focusLostEvents++
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (primary) window.decorView.windowToken?.let {
            wallpaperWindow = it
            home.wallpaperMotion.attach(it)
        }
        assistant.attach()
        search.attach()
    }

    override fun onDetachedFromWindow() {
        finishShadePull()
        wallpaperWindow?.let { home.wallpaperMotion.detach(it) }
        wallpaperWindow = null
        super.onDetachedFromWindow()
    }

    private fun updateHomeOrientation(config: Configuration, multiWindow: Boolean) {
        if (!primary || isLauncherTablet()) return
        val largeFold = config.smallestScreenWidthDp >= 600 &&
            (foldableDevice || packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE))
        val orientation = if (multiWindow || largeFold) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (requestedOrientation != orientation) requestedOrientation = orientation
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateHomeOrientation(newConfig, isInMultiWindowMode)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        updateHomeOrientation(newConfig, isInMultiWindowMode)
        assistant.multiWindow(isInMultiWindowMode, newConfig)
        search.multiWindow(isInMultiWindowMode, newConfig)
    }

    override fun onStop() {
        splitLaunch?.cancel()
        if (primary) launcherPreferences.unregisterOnSharedPreferenceChangeListener(gridListener)
        widgetLaunch?.cancel()
        userPresent?.onStop()
        if (primary && !isChangingConfigurations) assistant.checkWidgetAccess()
        assistant.state(0)
        search.state(0)
        if (primary && home.launcherWindow?.get() === window) {
            home.launcherWindow = null
            home.launcherFocused = false
            home.visible.value = false
            home.wallpaperMotion.homeHidden()
            home.overviewMotion.close(animateWallpaper = false)
        }
        widgets.stop()
        super.onStop()
    }

    override fun onDestroy() {
        search.release()
        userPresent?.destroy()
        if (isFinishing) widgets.cancel()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        widgets.save(outState)
        outState.putBoolean(GRID_PICKER, pickingGrid)
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    @Deprecated("AppWidgetHost requires the request-code API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (!widgets.result(requestCode, resultCode)) super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(GRID_PICKER, false)) {
            search.close()
            assistant.close()
            pickingGrid = true
            return
        }
        pickingGrid = false
        if (intent.action == Intent.ACTION_SHOW_WORK_APPS) {
            workEvents++
        } else if (primary && home.overviewMotion.inline) {
            home.overviewMotion.close()
        } else if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            if (search.handleHomeIntent(intent) || assistant.handleHomeIntent(intent)) return
            // A task coming back to the foreground can already be STARTED.
            // Only a second Home press should dismiss the folder or change pages.
            if (hasWindowFocus() && intent.flags and Intent.FLAG_ACTIVITY_BROUGHT_TO_FRONT == 0) homeEvents++
        }
    }

    override fun startActivity(intent: Intent, options: Bundle?) {
        // MAML omits the location for commands with disableMotionAnim.
        val bounds = intent.getParcelableExtra(WidgetLaunch.LOCATION, Rect::class.java)
        val layer = if (bounds != null) intent.getStringExtra(WidgetLaunch.TARGET_LAYER) else null
        super.startActivity(intent, widgetLaunch?.options(bounds, options, layer) ?: options)
    }

    override fun startIntentSender(
        intent: IntentSender, fillInIntent: Intent?, flagsMask: Int, flagsValues: Int, extraFlags: Int, options: Bundle?,
    ) {
        val launch = widgetLaunch?.senderOptions(intent, fillInIntent?.sourceBounds, options)
        super.startIntentSender(intent, fillInIntent, flagsMask, flagsValues, extraFlags, launch ?: options)
    }

    fun finishGridPicker(apply: com.miui.home.model.Grid?) {
        val fromSettings = intent.getBooleanExtra(GRID_PICKER, false)
        intent.removeExtra(GRID_PICKER)
        if (apply == null) {
            pickingGrid = false
            if (fromSettings) open(Intent(this, com.miui.home.settings.MiuiHomeSettingActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            return
        }
        home.scope.launch {
            runCatching {
                val updated = home.change { state ->
                    if (state.locked) state else state.setting(Preference.GRID, apply.toString()) ?: state
                }
                if (updated.locked) home.toast(R.string.locked)
            }
                .onFailure { home.toast(R.string.save_failed) }
            mainExecutor.execute { pickingGrid = false }
        }
    }

    companion object {
        const val GRID_PICKER = "com.miui.home.extra.GRID_PICKER"
        internal const val PREVIEW_CELLS = "show_pre_screen_cells"
    }

    private var returningIcon: HomeTransitions.IconTarget? = null
    private var pressX = 0f
    private var pressY = 0f

    private var shadeDown: MotionEvent? = null
    private var forwardingShade = false

    // Keep a single route to SystemUI until UP or CANCEL. A slippery window can
    // otherwise transfer a second DOWN to the panel halfway through the drag.
    internal fun beginShadePull(): Boolean {
        val down = shadeDown ?: return false
        if (forwardingShade || !hasWindowFocus() || home.overview.value) return false
        if (!home.systemUi.dispatchShade(down)) return false
        forwardingShade = true
        returningIcon = null
        return true
    }

    private fun finishShadePull() {
        val down = shadeDown ?: return
        if (forwardingShade) {
            down.action = MotionEvent.ACTION_CANCEL
            home.systemUi.dispatchShade(down)
            forwardingShade = false
        }
        shadeDown = null
        down.recycle()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN && primary) {
            userPresent?.interrupt()
            finishShadePull()
            shadeDown = MotionEvent.obtainNoHistory(event)
            pressX = event.x
            pressY = event.y
            returningIcon = home.transitions.returning?.targetAt(pressX, pressY)
            if (returningIcon == null) widgetLaunch?.prepare(pressX, pressY) else widgetLaunch?.cancel()
        }
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            widgetLaunch?.track(event.x - pressX, event.y - pressY, event.eventTime - event.downTime)
        }
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) widgetLaunch?.cancel()
        val terminal = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
        if (forwardingShade) {
            home.systemUi.dispatchShade(event)
            if (terminal) forwardingShade = false
        }
        if (terminal) finishShadePull()
        val hit = returningIcon
        if (hit != null) {
            val slop = ViewConfiguration.get(this).scaledTouchSlop
            if (event.pointerCount != 1 || event.actionMasked == MotionEvent.ACTION_CANCEL ||
                event.eventTime - event.downTime > ViewConfiguration.getLongPressTimeout() ||
                kotlin.math.hypot(event.x - pressX, event.y - pressY) > slop) {
                returningIcon = null
            } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                returningIcon = null
                val item = home.state.value?.workspace?.items?.firstOrNull { it.id == hit.itemId }
                if (item != null && !home.overview.value &&
                    (hit.widget == null || home.transitions.returning?.reopenWidget(item.id) == true)) {
                    // The window and the icon can cross the pointer during a tap.
                    // Cancel child clicks before handing the same press back to the live task.
                    val cancel = MotionEvent.obtain(event)
                    try {
                        cancel.action = MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel)
                    } finally {
                        cancel.recycle()
                    }
                    if (hit.widget == null) launch(item, hit.bounds)
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        primary && home.recentsKeyboard.onKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_SEARCH -> searchEvents++
            KeyEvent.KEYCODE_MENU -> editEvents++
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    fun launch(item: Item, bounds: Rect?, floating: Boolean = false) {
        splitLaunch?.cancel()
        runCatching {
            if (item.type == ItemType.PIN_APP) {
                home.mirror.launch(item.phonePin())
                return
            }
            item.toggleId()?.let {
                home.toggles.trigger(it)
                return
            }
            val entry = home.catalog.value.resolve(item)
            val stage = home.splitScreen.homeStage.value
            if (primary && !floating && stage != null && entry != null && item.type == ItemType.APP && !item.isAppPair) {
                if (stage.resizing) return
                splitLaunch = lifecycleScope.launch {
                    val supported = home.splitScreen.supports(entry)
                    if (home.splitScreen.homeStage.value?.position != stage.position || !home.resumed) return@launch
                    if (supported == false) {
                        home.toast(R.string.unsupported_split)
                        home.splitScreen.exitBeforeLaunch()
                    }
                    if (home.resumed && !isDestroyed && !isFinishing) startApp(item, entry, bounds, null)
                }
                return
            }
            if (primary && !floating && home.state.value?.laptop == true && entry != null &&
                item.type == ItemType.APP && !item.isAppPair) {
                val start = { if (!isDestroyed && !isFinishing) startApp(item, entry, bounds, ActivityOptions.makeBasic()) }
                if (item.inDock) home.desktopWindows.hideOrLaunch(entry, start) else start()
                return
            }
            if (item.secondPackage() != null) {
                if (home.transitions.returning?.reopenWidget(item.id) == true) return
                val second = home.catalog.value.pairedWith(item)
                val horizontal = item.horizontalSplit()
                if (entry == null || second == null || !home.splitScreen.launch(this, entry, second, horizontal)) {
                    home.toast(R.string.not_available)
                }
                return
            }
            if (!floating && primary && entry != null && item.type == ItemType.APP &&
                home.transitions.returning?.launch(entry.key.component, entry.userId) == true) {
                home.markLaunched(entry.key)
                return
            }
            val options = if (floating) freeformOptions(this)
            else if (this is SecondaryDisplayLauncher) {
                ActivityOptions.makeBasic().setLaunchDisplayId(display?.displayId ?: android.view.Display.DEFAULT_DISPLAY)
            } else bounds?.let { rectangle ->
                widgetLaunch?.largeIconOptions(item)
                    ?: entry?.let { home.transitions.options(rectangle) }
                    ?: ActivityOptions.makeScaleUpAnimation(window.decorView, rectangle.left, rectangle.top,
                        rectangle.width(), rectangle.height())
            }
            val previous = home.transitions.returning
            if (previous != null && primary && !floating && entry != null && options != null &&
                item.type == ItemType.APP &&
                previous.parkReturn { startApp(item, entry, bounds, options) }) return
            startApp(item, entry, bounds, options)
        }.onFailure { home.toast(R.string.not_available) }
    }

    private fun startApp(item: Item, entry: AppEntry?, bounds: Rect?, options: ActivityOptions?) {
        runCatching {
            MotionScene.LaunchRequest.start().use { home.apps.start(item, entry, bounds, options) }
            if (entry != null && home.trial == null) {
                home.markLaunched(entry.key)
                val usage = home.getSharedPreferences("app_usage", MODE_PRIVATE)
                usage.edit().putLong(entry.key.key, usage.getLong(entry.key.key, 0) + 1L).apply()
                home.getSharedPreferences("app_last_open", MODE_PRIVATE).edit()
                    .putLong(entry.key.key, System.currentTimeMillis()).apply()
            }
        }.onFailure { home.toast(R.string.not_available) }
    }

    fun open(intent: Intent): Boolean = runCatching {
        startActivity(intent)
        true
    }.getOrDefault(false)

    fun openPackage(pkg: String) {
        val target = packageManager.getLaunchIntentForPackage(pkg)
        if (target == null || !open(target)) home.toast(R.string.not_available)
    }

    /** Security Center owns both the access check and the hidden applications. */
    internal fun showHiddenApps() {
        if (!primary || !hasWindowFocus() || isInMultiWindowMode || pickingGrid || home.overview.value) return
        val request = Intent("miui.intent.action.PRIVACY_APPS_HELPER").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val flags = android.content.pm.PackageManager.MATCH_SYSTEM_ONLY or android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
        val target = packageManager.resolveActivity(request, android.content.pm.PackageManager.ResolveInfoFlags.of(flags.toLong()))
            ?.activityInfo ?: return
        open(request.setClassName(target.packageName, target.name))
    }

    fun askXiaoAi(source: String) {
        val intent = Intent(Intent.ACTION_ASSIST)
            .setClassName("com.miui.voiceassist", "com.xiaomi.voiceassistant.VoiceService")
            .putExtra("mirim_service_boost", true)
            .putExtra("voice_assist_start_from_key", "home_search")
            .putExtra("from", source)
        if (runCatching { startService(intent) }.getOrNull() == null) home.toast(R.string.not_available)
    }

    fun showNotifications() {
        runCatching {
            val service = getSystemService("statusbar")
            service.javaClass.getMethod("expandNotificationsPanel").invoke(service)
        }.onFailure {
            home.toast(R.string.not_available)
        }
    }

    fun lockScreen() {
        val power = getSystemService<PowerManager>()!!
        if (checkSelfPermission("android.permission.DEVICE_POWER") == PackageManager.PERMISSION_GRANTED) {
            val success = runCatching {
                power.javaClass.getMethod("goToSleep", Long::class.javaPrimitiveType).invoke(power, SystemClock.uptimeMillis())
            }.isSuccess
            if (success) return
        }
        val policy = getSystemService<DevicePolicyManager>()!!
        val admin = ComponentName(this, LockAdmin::class.java)
        if (policy.isAdminActive(admin)) policy.lockNow()
        else open(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin))
    }

    fun wallpaper(effects: Boolean) {
        val action = if (effects) "miui.intent.action.THEME_WALLPAPER_EDITOR_PREVIEW"
            else "miui.intent.action.THEME_WALLPAPER_PICKER_PAGE"
        if (!open(Intent(action).setPackage("com.android.thememanager"))) {
            open(Intent(Intent.ACTION_SET_WALLPAPER))
        }
    }
}

class SecondaryDisplayLauncher : Launcher() {
    var panelDensity by mutableStateOf<androidx.compose.ui.unit.Density?>(null)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fitDisplay()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        fitDisplay()
    }

    @Suppress("DEPRECATION")
    private fun fitDisplay() {
        val device = display ?: return
        if (device.displayId == android.view.Display.DEFAULT_DISPLAY) return
        // HyperOS may give a secondary HOME task the built-in display's bounds.
        // Measure the display hosting this window independently of the activity.
        val metrics = android.util.DisplayMetrics().also(device::getRealMetrics)
        panelDensity = androidx.compose.ui.unit.Density(metrics.density, resources.configuration.fontScale)
        window.setGravity(Gravity.TOP or Gravity.START)
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        val mode = device.mode
        val turned = device.rotation == android.view.Surface.ROTATION_90 || device.rotation == android.view.Surface.ROTATION_270
        val width = if (turned) mode.physicalHeight else mode.physicalWidth
        val height = if (turned) mode.physicalWidth else mode.physicalHeight
        window.setLayout(width, height)
    }
}

class LockAdmin : android.app.admin.DeviceAdminReceiver()
