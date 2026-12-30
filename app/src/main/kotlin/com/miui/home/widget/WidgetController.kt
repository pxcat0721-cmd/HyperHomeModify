package com.miui.home.widget

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.SystemClock
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import com.kyant.shapes.RoundedRectangle
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.getSystemService
import com.miui.home.R
import com.miui.home.home
import com.miui.home.launcher.Launcher
import com.miui.home.model.AppEntry
import com.miui.home.model.Item
import com.miui.home.model.Grid
import com.miui.home.model.ItemType
import com.miui.home.model.MIUI_WIDGET_FLAG
import com.miui.home.model.parsedIntent
import com.miui.home.ui.WorkspaceGlass
import com.miui.home.ui.Geometry
import com.miui.home.ui.ClassicBlur
import com.miui.home.ui.workspaceRadius
import com.miui.home.ui.widgetDarkGlass
import com.miui.home.ui.widgetLightGlass
import com.miui.home.ui.Glass
import com.miui.home.ui.LocalWorkspaceMaterial
import com.miui.home.ui.LocalHomeInk
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.roundToInt

internal data class WidgetSpans(
    val preferred: Pair<Int, Int>, val horizontal: IntRange, val vertical: IntRange,
)

internal fun AppWidgetProviderInfo.widgetSpans(grid: Grid, context: Context): WidgetSpans {
    val density = context.resources.displayMetrics.density
    val defaultColumns = if (context.resources.configuration.smallestScreenWidthDp >= 600) 5 else 4
    val unitWidth = ((if (grid.columns > defaultColumns) 66 else 80) * density).roundToInt()
    val unitHeight = (74 * density).roundToInt()
    fun horizontal(pixels: Int) = widgetCells(pixels, unitWidth, density, grid.columns)
    fun vertical(pixels: Int) = widgetCells(pixels, unitHeight, density, grid.rows)
    val minX = horizontal(minResizeWidth)
    val minY = vertical(minResizeHeight)
    val maxX = if (maxResizeWidth > 0) horizontal(maxResizeWidth) else grid.columns
    val maxY = if (maxResizeHeight > 0) vertical(maxResizeHeight) else grid.rows
    val preferred = if (targetCellWidth in minX..maxX && targetCellHeight in minY..maxY) {
        targetCellWidth to targetCellHeight
    } else horizontal(minWidth) to vertical(minHeight)
    val columns = if (resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0) minX..maxOf(minX, maxX)
        else preferred.first..preferred.first
    val rows = if (resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0) minY..maxOf(minY, maxY)
        else preferred.second..preferred.second
    return WidgetSpans(preferred, columns, rows)
}

internal fun AppWidgetProviderInfo.homeSpan(grid: Grid, context: Context) = widgetSpans(grid, context).preferred

// Preserve the one-dp allowance used by DeviceConfig even at an exact cell boundary.
internal fun widgetCells(pixels: Int, unit: Int, density: Float, limit: Int): Int =
    (1L + (pixels.toLong().coerceAtLeast(0L) + density.roundToInt()) / unit.coerceAtLeast(1))
        .coerceIn(1, limit.toLong()).toInt()

internal fun AppWidgetProviderInfo.miuiMetadata(context: Context): Bundle? = runCatching {
    context.packageManager.getReceiverInfo(provider, PackageManager.GET_META_DATA).metaData
        ?.takeIf { it.getBoolean("miuiWidget") }
}.getOrNull()

internal fun AppWidgetProviderInfo.launcherFlags(context: Context) =
    if (miuiMetadata(context) != null) MIUI_WIDGET_FLAG else 0

internal fun AppWidgetProviderInfo.bindingOptions(context: Context): Bundle? = miuiMetadata(context)?.let { meta ->
    context.home.widgetMaterials.material.value.options(meta.getBoolean("supportBackgroundBlur"))
}

internal fun AppWidgetProviderInfo.requiresSetup(context: Context): Boolean {
    val optional = AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL or
        AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE
    return configure != null && widgetFeatures and optional != optional && miuiMetadata(context) == null
}

private fun Drawable.blurBaseColor(): Int? = when (this) {
    is ColorDrawable -> color
    is GradientDrawable -> color?.let { it.getColorForState(state, it.defaultColor) }
    is DrawableWrapper -> drawable?.blurBaseColor()
    is LayerDrawable -> (numberOfLayers - 1 downTo 0).firstNotNullOfOrNull { getDrawable(it).blurBaseColor() }
    else -> current.takeUnless { it === this }?.blurBaseColor()
}

private class WidgetTint(val initial: Int) : ColorDrawable(initial)

/** AppWidgetHostViewState applies a light mask to the root and a stronger
 * one to opaque inner panels. Translucent child panels expose the glass.
 */
private fun View.applyWidgetTint(root: Boolean) {
    val fill = background ?: return
    if (fill is WidgetTint && fill.color == fill.initial) return
    val source = fill.blurBaseColor()
    val tint = source?.takeIf {
        val luminance = .299f * Color.red(it) + .587f * Color.green(it) + .114f * Color.blue(it)
        luminance > 127.5f && (root || Color.alpha(it) == 255 && fill.alpha == 255)
    }
    val alpha = if (root) .19f else .60f
    background = tint?.let {
        WidgetTint(Color.argb((alpha * 255f).roundToInt(), Color.red(it), Color.green(it), Color.blue(it)))
    }
}

private class LauncherAppWidgetHostView(
    context: Context,
    private val glass: Boolean,
) : AppWidgetHostView(context) {
    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        applyWidgetMasks()
    }

    override fun updateAppWidget(remoteViews: RemoteViews?) {
        super.updateAppWidget(remoteViews)
        // The host can redeliver an empty Glance tree after the initial bind
        // or a size change. Keep the provider's layout until content arrives.
        val initial = appWidgetInfo?.initialLayout ?: 0
        if (remoteViews != null && initial != 0 && initial != remoteViews.layoutId &&
            getChildAt(0)?.isEmptyFrame() == true) {
            super.updateAppWidget(null)
        }
        applyWidgetMasks()
    }

    override fun getDefaultView(): View {
        val view = super.getDefaultView()
        val launcher = context as? Launcher ?: return view
        if (!view.hasOnClickListeners() || launcher.widgetLaunch == null) return view
        // The framework default click starts the first launcher activity
        // directly through LauncherApps and otherwise loses our transition.
        view.setOnClickListener {
            val info = appWidgetInfo ?: return@setOnClickListener
            val apps = context.getSystemService<LauncherApps>() ?: return@setOnClickListener
            runCatching {
                val target = apps.getActivityList(info.provider.packageName, info.profile).firstOrNull()
                    ?: return@setOnClickListener
                val location = IntArray(2)
                getLocationOnScreen(location)
                val bounds = Rect(location[0], location[1], location[0] + width, location[1] + height)
                val options = launcher.widgetLaunch?.options(bounds, null)
                apps.startMainActivity(target.componentName, target.user, bounds, options)
            }.onFailure { launcher.home.toast(R.string.not_available) }
        }
        return view
    }

    private fun View.isEmptyFrame(): Boolean {
        if (this !is FrameLayout || javaClass != FrameLayout::class.java || background != null || foreground != null) {
            return false
        }
        for (i in 0 until childCount) if (!getChildAt(i).isEmptyFrame()) return false
        return true
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // The outer margin on a fixed-size root can push the last line out
        // of the host even though the provider's content fits the slot.
        val child = getChildAt(0) ?: return
        if (child.top > 0 && child.bottom > height && child.height <= height) {
            child.offsetTopAndBottom(-child.top)
        }
    }

    private fun applyWidgetMasks() {
        if (!glass) return
        val root = getChildAt(0) ?: return
        val frame = root.findViewById<View>(android.R.id.widget_frame)
        if (root.id == android.R.id.background || frame != null) root.applyWidgetTint(root = true)
        if (frame != null && frame !== root) frame.applyWidgetTint(root = false)
    }
}

class LauncherWidgetHost(context: Context, hostId: Int = 1024) : AppWidgetHost(context, hostId) {
    private var clients = 0
    private val exposures = mutableMapOf<Int, Long>()

    override fun onCreateView(context: Context, appWidgetId: Int, appWidget: AppWidgetProviderInfo): AppWidgetHostView {
        val metadata = appWidget.miuiMetadata(context)
        val glass = metadata?.getBoolean("usingFolderGlassStyle") == true
        val background = metadata?.getBoolean("supportBackgroundBlur") == true &&
            context.home.widgetMaterials.material.value.enabled
        return LauncherAppWidgetHostView(context, glass || background)
    }

    fun refreshOnExposure(context: Context, id: Int, info: AppWidgetProviderInfo) {
        if (info.profile != android.os.Process.myUserHandle()) return
        val meta = info.miuiMetadata(context) ?: return
        if (meta.getString("miuiWidgetRefresh") != "exposure") return
        val interval = meta.getInt("miuiWidgetRefreshMinInterval")
        val now = SystemClock.elapsedRealtime()
        val previous = exposures[id]
        if (interval <= 0 || previous != null && now - previous < interval) return
        val request = Intent("miui.appwidget.action.APPWIDGET_UPDATE")
            .setComponent(info.provider).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(id))
        runCatching { context.sendBroadcast(request) }.onSuccess { exposures[id] = now }
            .onFailure { android.util.Log.d("HomeWidgets", "Provider refresh unavailable") }
    }
    var revision by mutableIntStateOf(0)
        private set

    fun attach() {
        if (clients == 0) startListening()
        clients++
    }

    fun detach() {
        if (clients == 0) return
        clients--
        if (clients == 0) stopListening()
    }

    override fun onProvidersChanged() {
        super.onProvidersChanged()
        revision++
    }

    override fun onProviderChanged(appWidgetId: Int, appWidget: AppWidgetProviderInfo) {
        super.onProviderChanged(appWidgetId, appWidget)
        revision++
    }

    override fun onAppWidgetRemoved(appWidgetId: Int) {
        exposures.remove(appWidgetId)
        super.onAppWidgetRemoved(appWidgetId)
        revision++
    }
}

class WidgetController(
    private val activity: ComponentActivity,
    private val onPinBound: ((Int?) -> Unit)? = null,
) {
    private val host get() = activity.home.widgetHost
    private val manager by lazy { activity.getSystemService<AppWidgetManager>()!! }
    private var pending: Bundle? = null
    private var attached = false
    val binding get() = pending != null
    val revision get() = host.revision
    private val bind = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) configure() else cancel()
    }

    fun restore(saved: Bundle?) {
        pending = saved?.getBundle(PENDING)
    }

    fun save(out: Bundle) {
        out.putBundle(PENDING, pending)
    }

    fun start() {
        if (attached) return
        attached = runCatching { host.attach() }
            .onFailure { android.util.Log.w("HomeWidgets", "Host unavailable", it) }.isSuccess
    }

    fun stop() {
        if (!attached) return
        attached = false
        runCatching { host.detach() }.onFailure { android.util.Log.d("HomeWidgets", "Host already closed") }
    }

    fun offersWidgets(entry: AppEntry): Boolean = runCatching {
        manager.getInstalledProvidersForPackage(entry.packageName, entry.user).any {
            it.miuiMetadata(activity) != null
        }
    }.getOrDefault(false)

    fun providers(): List<AppWidgetProviderInfo> {
        val profiles = activity.getSystemService<android.content.pm.LauncherApps>()?.profiles.orEmpty()
        return profiles.flatMap { user ->
            runCatching { manager.getInstalledProvidersForProfile(user) }.getOrDefault(emptyList())
        }.filter { it.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN != 0 }
            .sortedBy { it.loadLabel(activity.packageManager) }
    }

    fun bind(info: AppWidgetProviderInfo, page: Long, replace: Long = -1) {
        if (pending != null) return
        val id = runCatching { host.allocateAppWidgetId() }.getOrNull()?.takeIf { it > 0 }
        if (id == null) {
            activity.home.toast(R.string.not_available)
            onPinBound?.invoke(null)
            return
        }
        pending = Bundle().apply {
            putInt(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
            putLong("page", page)
            putLong("replace", replace)
            putString("mode", activity.home.state.value?.mode)
        }
        runCatching {
            val options = info.bindingOptions(activity)
            if (manager.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, options)) {
                configure()
            } else {
                bind.launch(Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile))
            }
        }.onFailure { cancel(); activity.home.toast(R.string.not_available) }
    }

    private fun boundProvider(request: Bundle): AppWidgetProviderInfo? {
        val id = request.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID)
        if (id <= 0 || id !in host.appWidgetIds) return null
        val info = manager.getAppWidgetInfo(id) ?: return null
        val provider = request.getParcelable(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, ComponentName::class.java)
        val user = request.getParcelable(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, android.os.UserHandle::class.java)
        return info.takeIf { it.provider == provider && it.profile == user }
    }

    private fun configure() {
        val request = pending ?: return
        val id = request.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID)
        val info = boundProvider(request) ?: return cancel()
        if (onPinBound != null) {
            pending = null
            onPinBound.invoke(id)
            return
        }
        if (!info.requiresSetup(activity)) {
            finish()
        } else {
            runCatching { host.startAppWidgetConfigureActivityForResult(activity, id, 0, CONFIGURE, null) }
                .onFailure { cancel(); activity.home.toast(R.string.not_available) }
        }
    }

    fun result(request: Int, result: Int): Boolean {
        if (request == RECONFIGURE) return true
        if (request != CONFIGURE) return false
        if (result == Activity.RESULT_OK) finish() else cancel()
        return true
    }

    private fun editUri(item: Item): Uri? = runCatching {
        manager.getAppWidgetOptions(item.widgetId).getString("miuiEditUri")
            ?.takeIf { it.isNotBlank() }?.let(Uri::parse)
    }.getOrNull()

    fun editable(item: Item): Boolean {
        val provider = info(item) ?: return false
        return provider.configure != null || editUri(item) != null
    }

    fun reconfigure(item: Item) {
        val info = info(item) ?: return
        val uri = editUri(item)
        if (uri != null) {
            val destination = if (uri.scheme == "pa") "com.miui.personalassistant" else info.provider.packageName
            val params = Bundle().apply {
                putInt("appWidgetId", item.widgetId)
                putInt("spanX", item.spanX)
                putInt("spanY", item.spanY)
                putString("appPackageName", info.provider.packageName)
                putParcelable("providerInfo", info)
                putString("implUniqueCode", item.parsedIntent()?.getStringExtra("pickerID"))
                val version = runCatching {
                    activity.packageManager.getPackageInfo(info.provider.packageName, 0).longVersionCode.toInt()
                }.getOrDefault(0)
                putInt("appVersionCode", version)
            }
            val request = Intent(Intent.ACTION_VIEW, uri).setPackage(destination)
                .putExtra("appWidgetId", item.widgetId).putExtra("editItemInfo", params).putExtra("openSource", 2)
            if (runCatching { activity.startActivity(request) }.isSuccess) return
        }
        if (info.configure == null) {
            activity.home.toast(R.string.not_available)
            return
        }
        runCatching { host.startAppWidgetConfigureActivityForResult(activity, item.widgetId, 0, RECONFIGURE, null) }
            .onFailure { activity.home.toast(R.string.not_available) }
    }

    fun cancel() {
        val id = pending?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID) ?: return
        pending = null
        activity.home.scope.launch { activity.home.releaseUnusedWidget(id) }
        onPinBound?.invoke(null)
    }

    private fun finish() {
        val data = pending ?: return
        val id = data.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID)
        val info = boundProvider(data) ?: return cancel()
        val mode = data.getString("mode")
        val page = data.getLong("page")
        val replace = data.getLong("replace")
        pending = null
        val title = info.loadLabel(activity.packageManager)
        val profile = activity.home.apps.serial(info.profile)
        val flags = info.launcherFlags(activity)
        activity.home.scope.launch {
            runCatching {
                val saved = activity.home.change { state ->
                    if (state.locked || mode != null && mode != state.mode) return@change state
                    val space = state.workspace
                    val provider = info.provider.flattenToShortString()
                    val existing = space.items.firstOrNull { it.id == replace && it.type == ItemType.WIDGET }
                    if (replace >= 0 && existing == null) return@change state
                    if (existing != null) {
                        if (existing.provider?.let(ComponentName::unflattenFromString) != info.provider ||
                            existing.profile != profile || this@WidgetController.info(existing) != null) return@change state
                        val updated = space.items.map {
                            if (it.id == replace) it.copy(widgetId = id, provider = provider, profile = profile, flags = it.flags or flags) else it
                        }
                        state.copy(workspace = space.copy(items = updated))
                    } else {
                        val (columns, rows) = info.homeSpan(space.grid, activity)
                        val widget = Item(
                            id = 0, title = title, type = ItemType.WIDGET, provider = provider,
                            profile = profile, widgetId = id,
                            spanX = columns, spanY = rows, label = title, flags = flags
                        )
                        state.copy(workspace = space.add(widget, page))
                    }
                }
                saved.workspace.items.firstOrNull { it.onDesktop && it.type == ItemType.WIDGET && it.widgetId == id }
                    ?.let { activity.home.openPage.value = it.cell.screen }
            }.onFailure {
                android.util.Log.e("OpenHome", "Unable to save app widget", it)
                activity.runOnUiThread { activity.home.toast(R.string.save_failed) }
            }
            activity.home.releaseUnusedWidget(id)
        }
    }

    fun title(item: Item): String {
        item.label?.takeIf { it.isNotBlank() }?.let { return it }
        val info = info(item)
        if (info != null) {
            val appName = runCatching {
                activity.getSystemService<android.content.pm.LauncherApps>()!!
                    .getApplicationInfo(info.provider.packageName, 0, info.profile)
                    .loadLabel(activity.packageManager).toString()
            }.getOrNull()
            if (!appName.isNullOrBlank()) return appName
        }
        return item.parsedIntent()?.getStringExtra("appName") ?: item.title
    }

    fun info(item: Item): AppWidgetProviderInfo? {
        if (item.widgetId <= 0 || item.widgetId !in host.appWidgetIds) return null
        val info = manager.getAppWidgetInfo(item.widgetId) ?: return null
        if (activity.home.apps.serial(info.profile) != item.profile) return null
        return info.takeIf { item.provider == null || it.provider == ComponentName.unflattenFromString(item.provider) }
    }

    fun rebind(item: Item) {
        val provider = item.provider?.let(ComponentName::unflattenFromString)
        val info = providers().find { it.provider == provider && activity.home.apps.serial(it.profile) == item.profile }
        if (info == null) activity.home.toast(R.string.widget_gone)
        else bind(info, item.cell.screen, item.id)
    }

    companion object {
        private const val PENDING = "pending_widget"
        private const val CONFIGURE = 1024
        private const val RECONFIGURE = 1025
    }
}

@Composable
internal fun WidgetBackground(modifier: Modifier, radius: Dp, dark: Boolean = com.miui.home.ui.isHomeDarkTheme()) {
    WorkspaceGlass(modifier, radius, token = if (dark) widgetDarkGlass else widgetLightGlass,
        classic = ClassicBlur.Widget, dark = dark) {}
}

internal fun Modifier.hostViewport(pixels: IntSize): Modifier = layout { measurable, bounds ->
    val view = measurable.measure(Constraints.fixed(pixels.width, pixels.height))
    layout(bounds.maxWidth, bounds.maxHeight) {
        view.placeWithLayer(0, 0) {
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = bounds.maxWidth.toFloat() / pixels.width
            scaleY = bounds.maxHeight.toFloat() / pixels.height
        }
    }
}

@Composable
fun HostedWidget(
    item: Item, controller: WidgetController, width: Dp, height: Dp, modifier: Modifier, visible: Boolean,
    deliveryHost: LauncherWidgetHost? = null,
    geometry: Geometry? = null,
) {
    val context = LocalContext.current
    val host = deliveryHost ?: context.home.widgetHost
    val info = remember(host, item.widgetId, item.provider, host.revision) {
        if (deliveryHost == null) controller.info(item) else AppWidgetManager.getInstance(context)
            .getAppWidgetInfo(item.widgetId)?.takeIf { it.provider.flattenToString() == item.provider }
    }
    val material = LocalWorkspaceMaterial.current
    if (info == null) {
        if (deliveryHost != null) return
        Glass(modifier.clickable { controller.rebind(item) }) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.widget_bind), color = LocalHomeInk.current)
            }
        }
    } else androidx.compose.runtime.key(item.widgetId, info.provider, !item.isStandardWidget && material.enabled) {
        if (visible) {
            LifecycleResumeEffect(info) {
                host.refreshOnExposure(context, item.widgetId, info)
                onPauseOrDispose {}
            }
        }
        val metadata = remember(info, host.revision) { info.miuiMetadata(context) }
        val glass = metadata?.getBoolean("usingFolderGlassStyle") == true
        val darkOnly = metadata?.getBoolean("usingDarkGlassStyleOnly") == true
        val supportsBlur = metadata?.getBoolean("supportBackgroundBlur") == true ||
            remember(item.intent) { item.parsedIntent()?.getBooleanExtra("widget_support_blur", false) == true }
        val blur = material.enabled && supportsBlur
        if (metadata != null || supportsBlur) androidx.compose.runtime.LaunchedEffect(item.widgetId, info, material, supportsBlur) {
            val app = context.home
            app.scope.launch {
                runCatching { app.widgetMaterials.sync(item.widgetId, info, supportsBlur) }
                    .onFailure { android.util.Log.w("HomeWidgets", "Cannot synchronize widget material", it) }
            }
        }
        val defaultRadius = androidx.compose.ui.res.dimensionResource(android.R.dimen.system_app_widget_background_radius)
        val radius = if (metadata != null) workspaceRadius(item, width, height)
            else minOf(defaultRadius, minOf(width, height) * .5f)
        val dark = darkOnly || com.miui.home.ui.isHomeDarkTheme()
        val pad = geometry?.takeIf { it.tablet && metadata != null }
        // Use a full-size remote view in split mode. Only its final layer shrinks
        // with the stage, so the provider does not drop lines or change layouts.
        val viewport = if (pad != null) {
            val ratio = pad.density / (pad.unit * pad.widgetDensityScale * pad.widgetSplitScale)
            IntSize((width.value * pad.density * ratio).roundToInt().coerceAtLeast(1),
                (height.value * pad.density * ratio).roundToInt().coerceAtLeast(1))
        } else null
        Box(modifier) {
            when {
                glass -> WorkspaceGlass(Modifier.matchParentSize(), radius) {}
                blur -> WidgetBackground(Modifier.matchParentSize(), radius, dark)
            }
            AndroidView(
                factory = { context ->
                    host.createView(context, item.widgetId, info).apply {
                        setPadding(0, 0, 0, 0)
                    }
                },
                modifier = Modifier.fillMaxSize().clip(RoundedRectangle(radius))
                    .then(if (viewport != null) Modifier.hostViewport(viewport) else Modifier),
                update = { view ->
                    val dimensions = android.util.SizeF(width.value, height.value)
                    if (view.tag != dimensions) {
                        val options = if (metadata != null || supportsBlur) material.options(supportsBlur) else Bundle()
                        if (pad != null) {
                            options.putFloat("appWidgetHostDpr", pad.unit)
                            options.putFloat("appWidgetEffectiveDpr", pad.unit / pad.widgetDensityScale)
                            options.putBoolean("miuiLargeScreenDevice", true)
                        }
                        view.updateAppWidgetSize(options, listOf(dimensions))
                        view.tag = dimensions
                    }
                }
            )
        }
    }
}
