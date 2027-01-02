package com.miui.home.launcher

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.util.Log
import com.miui.home.HomeApplication
import com.miui.home.model.foldableDevice
import com.miui.miwallpaper.IMiuiWallpaperManagerCallback
import com.miui.miwallpaper.IMiuiWallpaperManagerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

internal data class WallpaperContrast(
    val darkText: Boolean? = null,
    val regions: Map<String, Int> = emptyMap(),
    val blurred: Boolean = false,
) {
    fun statusBar(configuration: Configuration, fallback: Boolean): Boolean {
        val name = when {
            !foldableDevice -> "status_bar_rect"
            configuration.smallestScreenWidthDp < 600 -> "status_bar_rect_small_screen"
            configuration.orientation == Configuration.ORIENTATION_LANDSCAPE -> "status_bar_rect_landscape"
            else -> "status_bar_rect"
        }
        return when (regions[name] ?: regions["status_bar_rect"]) {
            0 -> true
            1 -> false
            else -> fallback
        }
    }
}

/** A single wallpaper service connection supplies HOME and the public palette provider. */
internal class WallpaperPalette(private val app: HomeApplication) : ServiceConnection {
    // Keep callback ordering without waiting for the catalog scan and database
    // restore before announcing the first wallpaper preview to Home.
    private val updates = Dispatchers.IO.limitedParallelism(1)
    private val effectKey = "wallpaper_effect_type_${WallpaperManager.FLAG_SYSTEM}"
    private fun blurEffectSelected() = Settings.Secure.getInt(app.contentResolver, effectKey, 0) == 3
    private var observingEffects = false
    private val effectObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            previewChanges.update { it + 1 }
            app.scope.launch(updates) { refresh() }
        }
    }
    private val uri = Uri.parse("content://com.miui.launcher.wallpaper.palette")
    private val contrast = MutableStateFlow(WallpaperContrast())
    val colors = contrast.asStateFlow()
    // A new wallpaper can have exactly the same contrast and region hints.
    private val previewChanges = MutableStateFlow(0L)
    val previewRevision = previewChanges.asStateFlow()

    fun openPreview(which: Int): ParcelFileDescriptor? = runCatching {
        val controller = service ?: return null
        if (controller.isMiuiWallpaperComponentUsing(which)) controller.getMiuiWallpaperPreview(which) else null
    }.getOrNull()

    fun isStaticImage(which: Int): Boolean = runCatching {
        service?.getMiuiWallpaperType(which) == "image" &&
            Settings.Secure.getInt(app.contentResolver, "wallpaper_effect_type_$which", 0) == 0
    }.getOrDefault(false)

    @Volatile private var service: IMiuiWallpaperManagerService? = null
    private var bound = false
    private val listener = object : IMiuiWallpaperManagerCallback.Stub() {
        override fun onWallpaperChanged(colors: WallpaperColors?, type: String?, which: Int) {
            if (which and HOME_SCREENS != 0) previewChanges.update { it + 1 }
            app.scope.launch(updates) {
                if (which and WallpaperManager.FLAG_SYSTEM != 0) refresh(colors)
                runCatching { app.contentResolver.notifyChange(uri, null) }
                    .onFailure { Log.w("HomeWallpaper", "Palette notification failed", it) }
            }
        }

        override fun onPartColorComputeComplete(palette: MutableMap<Any?, Any?>?, modes: MutableMap<Any?, Any?>?, which: Int) {
            if (which and WallpaperManager.FLAG_SYSTEM == 0) return
            val areas = statusModes(modes)
            if (areas.isNotEmpty()) app.scope.launch(updates) { contrast.value = contrast.value.copy(regions = areas) }
        }

        override fun onWallpaperFirstFrameRendered(which: Int) {
            if (which and HOME_SCREENS != 0) previewChanges.update { it + 1 }
            if (which and WallpaperManager.FLAG_SYSTEM != 0) app.scope.launch(updates) { refresh() }
        }
        override fun onDrawFrameEnd() = Unit
    }

    fun start() {
        if (bound) return
        if (!observingEffects) {
            app.contentResolver.registerContentObserver(Settings.Secure.getUriFor(effectKey), false, effectObserver)
            observingEffects = true
            contrast.value = contrast.value.copy(blurred = blurEffectSelected())
        }
        val intent = Intent("android.service.wallpaper.WallPaperControllerService").setPackage("com.miui.miwallpaper")
        bound = runCatching { app.bindService(intent, this, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        val controller = IMiuiWallpaperManagerService.Stub.asInterface(binder)
        service = controller
        app.scope.launch(updates) {
            if (service !== controller) return@launch
            val hinged = app.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)
            runCatching { controller.registerWallpaperChangeListener(listener, if (hinged) 15 else 3, app.packageName) }
                .onFailure { Log.d("HomeWallpaper", "Wallpaper callback unavailable") }
            previewChanges.update { it + 1 }
            refresh()
        }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        service = null
        previewChanges.update { it + 1 }
        contrast.value = WallpaperContrast(blurred = blurEffectSelected())
    }

    override fun onBindingDied(name: ComponentName) {
        onServiceDisconnected(name)
        if (!bound) return
        app.unbindService(this)
        bound = false
        start()
    }

    override fun onNullBinding(name: ComponentName) {
        onServiceDisconnected(name)
        if (bound) app.unbindService(this)
        bound = false
    }

    companion object {
        const val COVER_HOME = 4
        private const val HOME_SCREENS = WallpaperManager.FLAG_SYSTEM or COVER_HOME
    }

    private fun statusModes(source: Map<*, *>?): Map<String, Int> = buildMap {
        source?.forEach { (name, mode) ->
            if (name is String && name.startsWith("status_bar_rect") && mode is Int && mode in 0..1) put(name, mode)
        }
    }

    fun refresh(changed: WallpaperColors? = null) {
        val selected = blurEffectSelected()
        val controller = service
        if (controller == null) {
            contrast.value = contrast.value.copy(blurred = selected)
            return
        }
        val system = WallpaperManager.FLAG_SYSTEM
        val blurred = selected || runCatching { controller.blurState(system) }.getOrDefault(false)
        val hints = runCatching {
            if (controller.isMiuiWallpaperComponentUsing(system)) {
                (changed ?: controller.getMiuiWallpaperColors(system))?.colorHints
            } else null
        }.getOrNull()
        val regions = runCatching { controller.getMiuiLockPartWallpaperIsDeep(system, false, null) }.getOrNull()
        if (service === controller) {
            contrast.value = WallpaperContrast(
                darkText = hints?.let { it and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0 },
                regions = statusModes(regions),
                blurred = blurred,
            )
        }
    }

    fun query(which: Int, rect: String?): String? {
        val controller = service ?: return null
        return runCatching {
            val regions = rect?.let(::parseRegions)
            val data = controller.getMiuiWallpaperPalette(which, regions != null, regions)
            if (data == null) "" else JSONObject(data).toString()
        }.getOrDefault("")
    }

    // Absent rect requests the global palette. An empty object requests the
    // ROM's default regions, including the status bar and clock.
    private fun parseRegions(raw: String): Map<String, Rect> {
        val obj = JSONObject(raw)
        return obj.keys().asSequence().associateWith { key ->
            val bounds = obj.getJSONObject(key)
            require(bounds.keys().asSequence().all { bounds.get(it) is Int })
            Rect(bounds.optInt("left"), bounds.optInt("top"), bounds.optInt("right"), bounds.optInt("bottom"))
        }
    }
}
