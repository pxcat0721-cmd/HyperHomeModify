package com.rust.hyper_launcher.recents

import android.app.ActivityManager
import android.app.Service
import android.content.Intent
import android.graphics.Rect
import android.graphics.Region
import android.graphics.drawable.Icon
import android.os.Bundle
import android.content.res.Configuration
import com.miui.home.recents.LauncherProxy
import com.miui.home.recents.NavigationGestures
import android.os.IBinder
import androidx.core.content.getSystemService
import com.android.systemui.shared.recents.IOverviewProxy
import com.miui.home.home
import com.miui.home.model.isLauncherTablet
import com.miui.home.recents.RecentsActivity
import com.miui.home.recents.TaskRepository
import com.miui.home.recents.isExternalAppTask
import com.miui.home.recents.shouldUseInlineOverview
import com.miui.home.recents.taskActivityType
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

// SystemUI addresses this component by its full name, including the package.
class TouchInteractionService : Service() {
    private val gestures by lazy { NavigationGestures(this, ::openOverview) }
    private var assistantEnabled = false
    private var focusPackage: String? = null
    private var disabled = 0
    private var pendingOverview: Job? = null

    private val activityManager by lazy { getSystemService<ActivityManager>() }

    @Suppress("DEPRECATION")
    private fun isExternalAppForeground(): Boolean {
        val task = runCatching { activityManager?.getRunningTasks(1)?.firstOrNull() }.getOrNull() ?: return false
        val top = task.topActivity
        return isExternalAppTask(
            topPackage = top?.packageName,
            topClassName = top?.className,
            homePackage = packageName,
            activityType = task.taskActivityType(),
            isHomeBase = task.baseIntent.hasCategory(Intent.CATEGORY_HOME),
        )
    }

    private fun openOverview() {
        home.scope.launch(Dispatchers.Main) {
            if (disabled and DISABLE_RECENT != 0) return@launch
            val external = !home.overviewFocused && isExternalAppForeground()
            if (shouldUseInlineOverview(home.visible.value, home.overviewFocused, external)) {
                if (!home.overviewMotion.inline) home.overviewMotion.show()
            } else {
                if (external && home.overviewMotion.inline) home.overviewMotion.close(animateWallpaper = false)
                startActivity(Intent(this@TouchInteractionService, RecentsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
    }

    private fun showFromSystem() {
        if (disabled and DISABLE_RECENT != 0 || pendingOverview?.isActive == true) return
        val external = !home.overviewFocused && isExternalAppForeground()
        if (home.overview.value) {
            if (external && home.transitions.gestures?.active != true) {
                home.overviewMotion.close(animateWallpaper = false)
                home.overview.value = false
            } else return
        }
        if (shouldUseInlineOverview(home.visible.value, home.overviewFocused, external)) {
            openOverview()
            return
        }
        // Unlike a swipe, the recent-apps key has no movement phase to load
        // the adjacent task before Shell hands us the live window.
        pendingOverview = home.scope.launch(Dispatchers.Main.immediate) {
            val repository = TaskRepository(this@TouchInteractionService)
            val tasks = try {
                repository.tasks()
            } finally {
                repository.release()
            }
            if (disabled and DISABLE_RECENT != 0 || home.overview.value) return@launch
            val externalNow = !home.overviewFocused && isExternalAppForeground()
            val inline = shouldUseInlineOverview(home.visible.value, home.overviewFocused, externalNow)
            if (inline || home.transitions.gestures?.showFromKey(tasks) != true) openOverview()
        }
    }

    private fun hideOverview() {
        pendingOverview?.cancel()
        home.recentsKeyboard.cancel()
        if (home.overviewMotion.inline) home.overviewMotion.close() else home.overview.value = false
    }

    private val proxy = object : IOverviewProxy.Stub() {
        override fun onInitialize(params: Bundle?) {
            mainExecutor.execute {
                home.systemUi.connect(params)
                home.badgeStore.connect()
                home.transitions.connect(params)
                home.splitScreen.connect(params, home.isLauncherTablet())
                home.desktopWindows.connect(params)
                gestures.connect(params)
            }
        }

        override fun onOverviewToggle() {
            mainExecutor.execute {
                if (home.recentsKeyboard.suppressToggle) return@execute
                val stale = home.overview.value && !home.overviewFocused &&
                    home.transitions.gestures?.active != true && isExternalAppForeground()
                if (!stale && (home.overview.value || pendingOverview?.isActive == true)) hideOverview()
                else showFromSystem()
            }
        }

        override fun onOverviewShown(fromAltTab: Boolean) = mainExecutor.execute {
            if (disabled and DISABLE_RECENT == 0 && (!fromAltTab || !home.recentsKeyboard.begin())) showFromSystem()
        }

        override fun onOverviewHidden(fromAltTab: Boolean, fromHome: Boolean) {
            mainExecutor.execute {
                if (!fromAltTab || fromHome || !home.recentsKeyboard.release()) hideOverview()
            }
        }

        override fun onSystemUiStateChanged(flags: Long) {
            home.systemUiFlags.value = flags
        }

        override fun disable(displayId: Int, state1: Int, state2: Int, animate: Boolean) {
            if (displayId == 0) disabled = state1
        }

        override fun onAssistantAvailable(available: Boolean, longPressEnabled: Boolean) {
            assistantEnabled = available && longPressEnabled
        }

        override fun onAssistantOverrideInvoked(type: Int) {
            if (!assistantEnabled) return
            home.systemUi.launchAssistant(type)
        }

        override fun onTaskbarToggled() = onOverviewToggle()

        override fun onFocusedNotifUpdate(packageName: String?, icon: Icon?, bounds: Rect?) {
            focusPackage = packageName
            home.systemUi.updateFocus(packageName, bounds?.takeIf { icon != null })
        }

        override fun onFocusIconClicked(packageName: String?) {
            focusPackage = packageName
        }

        override fun onFocusNotifClicked() {
            home.systemUi.continueLaunch(focusPackage)
        }

        override fun onStatusBarLaunchAnimFinish() {
            home.systemUi.finishStatusAnimation(dynamic = false)
        }

        override fun onFocusNotifyAnimFinish() {
            home.systemUi.finishStatusAnimation(dynamic = false)
        }

        override fun enterStageSplitFromRunningApp(leftOrTop: Boolean) {
            home.scope.launch {
                val app = TaskRepository(this@TouchInteractionService).tasks().firstOrNull()
                if (app == null || !home.splitScreen.start(app.id, leftOrTop)) openOverview()
            }
        }

        override fun onAssistantVisibilityChanged(visibility: Float) {
            mainExecutor.execute { gestures.assistantVisible = visibility > 0f }
        }
        override fun onActiveNavBarRegionChanges(activeRegion: Region?) {
            mainExecutor.execute { gestures.navRegion = activeRegion }
        }
        override fun onNavigationBarLumaSamplingEnabled(displayId: Int, enabled: Boolean) = Unit
        override fun onNavButtonsDarkIntensityChanged(intensity: Float) = Unit
        override fun onRotationProposal(rotation: Int, valid: Boolean) = Unit
        override fun onSystemBarAttributesChanged(displayId: Int, behavior: Int) = Unit
    }

    private val launcherProxy by lazy {
        LauncherProxy(home, proxy, { mainExecutor.execute { gestures.stop() } },
            { mainExecutor.execute { gestures.refresh() } })
    }

    override fun onBind(intent: Intent): IBinder? {
        if (intent.action != "android.intent.action.QUICKSTEP_SERVICE") return null
        home.recentsKeyboard.connect(::showFromSystem)
        gestures.start()
        return launcherProxy
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        gestures.refresh()
    }

    override fun onDestroy() {
        home.recentsKeyboard.disconnect()
        pendingOverview?.cancel()
        home.badgeStore.disconnect()
        home.systemUi.disconnect()
        home.desktopWindows.connect(null)
        gestures.stop()
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent): Boolean {
        home.recentsKeyboard.disconnect()
        pendingOverview?.cancel()
        gestures.stop()
        home.transitions.disconnect()
        home.splitScreen.connect(null)
        home.badgeStore.disconnect()
        home.systemUi.disconnect()
        home.systemUiFlags.value = 0
        return false
    }

    companion object {
        private const val DISABLE_RECENT = 0x01000000
    }
}
