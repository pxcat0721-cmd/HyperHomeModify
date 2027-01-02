package com.miui.home.widget

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Resources
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.kyant.capsule.ContinuousCapsule
import com.kyant.shapes.RoundedRectangle
import com.miui.home.BuildConfig
import com.miui.home.R
import com.miui.home.home
import com.miui.home.launcher.badgeKey
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import com.miui.home.model.Preference
import com.miui.home.ui.Interactions
import com.miui.home.ui.Illustration
import com.miui.home.ui.isClock
import com.miui.home.ui.LocalHomeInk
import com.miui.home.ui.LocalWorkspaceMaterial
import com.miui.home.ui.widgetBloom
import java.lang.reflect.Proxy
import com.miui.home.ui.workspaceRadius
import dalvik.system.DelegateLastClassLoader
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.symbol.Symbol

private const val TAG = "HomeMaml"
// Each archive builds its own ScreenContext and resource tree. Allow a second
// widget to prepare while the first parses its assets. Views attach on Main.
private val loaderDispatcher = Dispatchers.IO.limitedParallelism(2)

/** MAML reports coordinates in its own viewport. Keep them relative to
 * the host so a grid or density change can move the return destination.
 */
internal class MamlLayer(val name: String, private val area: RectF, val rounding: Float?) {
    fun frame(host: Rect): Rect = Rect(
        host.left + (area.left * host.width()).roundToInt(),
        host.top + (area.top * host.height()).roundToInt(),
        host.left + (area.right * host.width()).roundToInt(),
        host.top + (area.bottom * host.height()).roundToInt(),
    )
}

/** The Android MAML runtime shipped with the system's widget picker.
 * Keep the runtime's dependencies isolated from the launcher's Compose libraries.
 */
internal class SystemMaml private constructor(
    private val loader: ClassLoader,
    private val runtimeContext: Context,
) {
    private fun type(name: String) = loader.loadClass("com.miui.maml.$name")

    fun importWidget(context: Context, product: String, directory: File): Boolean {
        val method = type("widget.edit.MamlutilKt").getMethod(
            "copyMamlResourceAndRight", Context::class.java, String::class.java, String::class.java,
        )
        val widgets = method.invoke(null, context, product, directory.path) as? List<*>
        return !widgets.isNullOrEmpty()
    }

    fun indexWidget(product: String, archive: File): Boolean {
        val parser = type("widget.edit.ParseMamlResource")
        val instance = parser.getField("INSTANCE").get(null)
        val method = parser.getMethod("importMamlResource", String::class.java, String::class.java)
        val directory = method.invoke(instance, product, archive.path) as? String ?: return false
        return File(directory).canonicalFile == File(archive.parentFile, product).canonicalFile
    }

    fun requestWidgetRights(
        context: Context, product: String, title: String, url: String?, version: Int, sizeKb: Int, directory: File,
    ): Int {
        val method = type("widget.edit.MamlutilKt").getMethod(
            "downloadAndCopyRight", Context::class.java, String::class.java, String::class.java, String::class.java,
            Integer.TYPE, Integer.TYPE, String::class.java, java.lang.Boolean.TYPE,
        )
        return method.invoke(null, context, product, title, url, version, sizeKb, directory.path, false) as Int
    }

    private val viewClass = type("component.MamlView").asSubclass(View::class.java)
    private val configClass = type("component.MamlView\$Config")
    private val rootClass = type("ScreenElementRoot")
    private val resourceClass = type("ResourceManager")
    private val contextClass = type("ScreenContext")
    private val zip = type("util.ZipResourceLoader").getConstructor(String::class.java, String::class.java)
    private val resources = resourceClass.getConstructor(type("ResourceLoader"))
    private val screen = contextClass.getConstructor(Context::class.java, resourceClass)
    private val constructor = rootClass.getConstructor(contextClass)
    private val create = viewClass.getConstructor(Context::class.java, rootClass)
    private val setConfig = rootClass.getMethod("setMamlViewConfig", configClass)
    private val resize = rootClass.getMethod("setResizeRadio", Float::class.javaPrimitiveType)
    private val load = rootClass.getMethod("load")
    private val loadLanguage by lazy {
        runCatching {
            type("LanguageHelper").getMethod("load", Locale::class.java, resourceClass, type("data.Variables"))
        }.getOrNull()
    }
    private val keep = rootClass.getMethod("setKeepResource", Boolean::class.javaPrimitiveType)
    private val finish = rootClass.getMethod("selfFinish")
    private val pause = viewClass.getMethod("onPause")
    private val resume = viewClass.getMethod("onResume")
    private val destroy = viewClass.getMethod("onDestroy")
    private val autoFinish = viewClass.getMethod("setAutoFinishRoot", Boolean::class.javaPrimitiveType)
    private val putNumber = viewClass.getMethod("putVariableNumber", String::class.java, Double::class.javaPrimitiveType)
    private val putString = viewClass.getMethod("putVariableString", String::class.java, String::class.java)
    private val putConfigString = runCatching {
        viewClass.getMethod("putVariableString", String::class.java, String::class.java, Integer.TYPE)
    }.getOrNull()
    private val restoreConfig by lazy {
        runCatching { type("widget.edit.WidgetEditSave").getMethod("restoreFromConfigPath", viewClass, String::class.java) }
            .getOrNull()
    }
    private val touchable = viewClass.getMethod("setTouchable", Boolean::class.javaPrimitiveType)
    private val update = viewClass.getMethod("requestUpdate")
    private val command = viewClass.getMethod("sendCommand", String::class.java)
    private val noClip = runCatching { viewClass.getMethod("disableCutRoundCorner") }.getOrNull()
    private val supportsBlur = runCatching { viewClass.getMethod("supportBackgroundBlur") }.getOrNull()
    private val layerInfo = runCatching { viewClass.getMethod("getMamlViewLayerInfo", String::class.java) }.getOrNull()
    private val materials by lazy { runCatching { MaterialLayers() }.getOrNull() }

    /** A token without createBlurContainer expects its host to supply the blur source.
     * LayerScreenElement computes the radii in doTick and applies the material in
     * doRender. Bind immediately after that draw, including after a mode change.
     */
    private inner class MaterialLayers {
        private val elements = rootClass.getMethod("getLayerElements")
        private val layerClass = type("elements.LayerScreenElement")
        private val getView = layerClass.getMethod("getView")
        private val toggle = layerClass.getMethod("setGlassBackgroundBlurEnabled", Boolean::class.javaPrimitiveType)
        private val holder = layerClass.getDeclaredField("mHyperMaterialHolder").apply { isAccessible = true }
        private val hasGlass = holder.type.getMethod("hasGlassConfig")
        private val ownsBlur = holder.type.getDeclaredField("createBlurContainer").apply { isAccessible = true }
        private val config = holder.type.getDeclaredField("blurConfig").apply { isAccessible = true }
        private val pass = config.type.getDeclaredField("passWindowBlurEnabled").apply { isAccessible = true }
        private val setPass = View::class.java.getMethod("setPassWindowBlurEnabled", Boolean::class.javaPrimitiveType)
        private val material = View::class.java.getDeclaredField("mMaterialType").apply { isAccessible = true }

        private fun bindBloom(token: Any, view: View, radius: Float) {
            val config = holder.type.getDeclaredField("bloomStrokeConfig").apply { isAccessible = true }
                .get(token) ?: return
            fun field(name: String) = config.javaClass.getDeclaredField(name).apply { isAccessible = true }
            val single = field("isSingleBloomStroke")
            if (!single.getBoolean(config) || field("uIsIconExp").get(config) != null) return
            val parameters = field("glassBloomParams")
            val disabled = field("disableBloomStroke")
            val enabled = holder.type.getDeclaredField("enableMaterial").apply { isAccessible = true }
            val notifier = holder.type.getDeclaredField("hyperMaterialNotifier").apply { isAccessible = true }
            val model = notifier.type.getMethod("getHyperMaterialModel")
            val available = model.returnType.getMethod("isEnableHyperMaterialGlassBloomStroke")
            val update = config.javaClass.getMethod("requestUpdate")

            // Keep the engine's expression evaluator. Its View renderer applies a
            // color power to the whole layer, while the launcher uses a light mask.
            single.setBoolean(config, false)
            view.foreground = object : ColorDrawable() {
                private var previous: FloatArray? = null
                private var width = 0
                private var height = 0
                private var fallback = false

                override fun draw(canvas: Canvas) {
                    if (fallback || !canvas.isHardwareAccelerated) return
                    try {
                        val light = parameters.get(config) as? FloatArray ?: return
                        val current = notifier.get(token)?.let { model.invoke(it) }
                        val shown = current != null && available.invoke(current) == 1 && enabled.getBoolean(token) &&
                            !disabled.getBoolean(config) && light.size == 12 && light[0] > 0f && light[1] > 0f
                        if (!shown) {
                            if (previous != null) view.setRenderEffect(null)
                            previous = null
                            return
                        }
                        if (light.contentEquals(previous) && width == view.width && height == view.height) return
                        width = view.width
                        height = view.height
                        val values = light.copyOf()
                        view.setRenderEffect(widgetBloom(width, height, radius, values))
                        previous = values
                    } catch (error: Exception) {
                        fallback = true
                        view.setRenderEffect(null)
                        runCatching {
                            single.setBoolean(config, true)
                            update.invoke(config)
                        }.onFailure { Log.w(TAG, "Cannot restore MAML bloom", it) }
                        view.invalidate()
                        Log.w(TAG, "Falling back to MAML lighting", error)
                    }
                }
            }
        }

        fun bind(root: Any, radius: Float) {
            val layers = elements.invoke(root) as? Map<*, *> ?: return
            for (ref in layers.values) {
                val layer = (ref as? WeakReference<*>)?.get() ?: continue
                if (!layerClass.isInstance(layer)) continue
                val token = holder.get(layer) ?: continue
                val view = getView.invoke(layer) as? View ?: continue
                if (view.foreground != null) continue
                if (hasGlass.invoke(token) != true) {
                    runCatching { bindBloom(token, view, radius) }
                        .onFailure { Log.d(TAG, "Using native MAML light", it) }
                    continue
                }
                if (ownsBlur.getBoolean(token)) continue
                val passWindow = config.get(token)?.let { pass.getBoolean(it) } == true
                view.foreground = object : ColorDrawable() {
                    private var active = false

                    override fun draw(canvas: Canvas) {
                        val glass = material.getInt(view) == 1
                        if (active == glass) return
                        active = glass
                        runCatching {
                            if (passWindow) setPass.invoke(view, glass)
                            toggle.invoke(layer, glass)
                            if (BuildConfig.DEBUG) Log.d(TAG, "Material active=$glass pass=$passWindow")
                        }.onFailure { Log.w(TAG, "Cannot update layer blur", it) }
                    }
                }
            }
        }
    }

    companion object {
        fun find(context: Context): SystemMaml? {
            if (context.checkSelfPermission(android.Manifest.permission.ACCESS_WIFI_STATE) !=
                PackageManager.PERMISSION_GRANTED) return null
            val manager = context.getSystemService(ActivityManager::class.java)
            // Package replacement can crash ActivityThread before Application.onCreate.
            // Only repeated failures in processes that loaded the engine qualify.
            val crashLoop = runCatching {
                val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
                val recent = manager.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                    .filter { it.processName == context.packageName && it.timestamp >= installed }
                    .take(2)
                recent.size == 2 && recent.all {
                    it.processStateSummary.contentEquals(engineMarker) && it.reason in crashReasons
                }
            }.getOrDefault(false)
            if (crashLoop) {
                Log.w(TAG, "Using fallback after repeated failures with the MAML runtime loaded")
                return null
            }
            val engine = loadRuntime(context) ?: return null
            runCatching { manager.setProcessStateSummary(engineMarker) }
                .onFailure { Log.w(TAG, "Cannot mark MAML runtime availability", it) }
            return engine
        }

        private val engineMarker = "home:maml".encodeToByteArray()
        private val crashReasons = setOf(
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
        )

        private fun loadRuntime(context: Context): SystemMaml? {
            runCatching { SystemMaml(context.classLoader, context.applicationContext) }.getOrNull()?.let { return it }
            if (BuildConfig.FLAVOR != "system") return null
            val flags = PackageManager.ApplicationInfoFlags.of(0x00200000L) // MATCH_FACTORY_ONLY
            for (pkg in listOf("com.miui.personalassistant", "com.android.thememanager", "com.android.systemui")) {
                val engine = runCatching {
                    val info = context.packageManager.getApplicationInfo(pkg, flags)
                    if (info.flags and ApplicationInfo.FLAG_SYSTEM == 0) return@runCatching null
                    val path = File(info.sourceDir).canonicalFile
                    if (!path.isFile || path.canWrite()) return@runCatching null
                    val loader = DelegateLastClassLoader(path.path, context.classLoader)
                    // The one-argument overload can pin the initial configuration. The
                    // calendar formatter retains this context across language changes.
                    val moduleResources = context.packageManager.getResourcesForApplication(info, null)
                    // DateTimeVariableUpdater and the material engine read resources
                    // compiled into their own module, even from worker threads.
                    val runtime = object : ContextWrapper(context.applicationContext) {
                        override fun getApplicationContext(): Context = this
                        override fun getResources(): Resources = moduleResources
                        override fun getAssets() = moduleResources.assets
                        override fun getClassLoader(): ClassLoader = loader
                    }
                    SystemMaml(loader, runtime)
                }.onFailure { Log.d(TAG, "$pkg has no compatible MAML runtime: ${it.message?.take(128)}") }
                    .getOrNull()
                if (engine != null) return engine
            }
            return null
        }
    }

    /** Prepare the resource tree off the main thread before creating its Android view. */
    fun prepare(context: Context, item: Item, size: IntSize, scale: Float): Host? {
        val file = item.mamlResource(context) ?: return null
        val locale = context.resources.configuration.locales[0]
        val widgetLocale: Locale
        val fields = ZipFile(file).use { archive ->
            if (archive.getEntry("manifest.xml") == null) return null
            widgetLocale = locale.mamlLocales().firstOrNull {
                archive.getEntry("strings/strings_$it.xml") != null
            } ?: locale
            val entry = archive.getEntry("var_config.xml")
            if (entry == null || entry.size !in 1..1_048_576) emptyList()
            else archive.getInputStream(entry).use { ThemeScene.options(it.readBytes(), locale) }
        }
        val settings = item.mamlConfig(context)
        val configFile = settings.takeIf { item.gadget == null && it.length() in 1..262144 }
        val values = if (configFile != null) {
            runCatching { ThemeScene.readConfiguration(settings.readBytes()) }.getOrDefault(emptyMap())
        } else emptyMap()
        val options = fields.map { option ->
            values[option.name]?.let { option.copy(selected = it) } ?: option
        }
        if (options.any { it.editor?.editsPhotos == true } && !item.canUseNativeGalleryWidget(context)) {
            val photos = item.widgetPhotos(context)
            if (photos.isNotEmpty()) return Host(null, options, configFile, values, photos)
        }
        val config = configClass.getConstructor().newInstance()
        configClass.getField("viewWidth").setInt(config, size.width)
        configClass.getField("viewHeight").setInt(config, size.height)
        configClass.getField("resizeScale").setFloat(config, scale)
        val resource = resources.newInstance(zip.newInstance(file.path, null))
        val screenContext = screen.newInstance(runtimeContext, resource)
        val root = constructor.newInstance(screenContext)
        val host = Host(root, options, configFile, values, emptyList())
        var ready = false
        try {
            setConfig.invoke(root, config)
            resize.invoke(root, scale)
            if (load.invoke(root) != true) return null
            // The vendor engine reads its own package configuration during load.
            // Resolve the host's archive locale before the first tick evaluates date expressions.
            if (widgetLocale != runtimeContext.resources.configuration.locales[0]) {
                runCatching {
                    loadLanguage?.invoke(null, widgetLocale, resource, contextClass.getField("mVariables").get(screenContext))
                }.onFailure { Log.w(TAG, "Cannot load localized widget strings", it) }
            }
            keep.invoke(root, true)
            ready = true
            return host
        } finally {
            if (!ready) host.release()
        }
    }

    inner class Host(
        private val root: Any?, val options: List<ThemeOption>,
        private val settings: File?, private val values: Map<String, String>,
        val photos: List<WidgetPhoto>,
    ) {
        private var current: View? = null
        private var resumed: Boolean? = null
        private var interactive: Boolean? = null
        private var lightWallpaper: Boolean? = null
        private var blurEnabled: Boolean? = null
        private var hiddenLayer: View? = null
        private var commandListener: Any? = null
        private var recommendationTarget = ""
        var recommendedPackages by mutableStateOf(emptySet<String>())
            private set
        val view get() = requireNotNull(current)
        var clipCorners = true
            private set
        var hasBackgroundBlur = false
            private set

        private fun setString(name: String, value: String) {
            if (putConfigString != null) putConfigString.invoke(view, name, value, 1)
            else putString.invoke(view, name, value)
        }

        fun attach(context: Context, item: Item, radius: Float, preview: Map<String, String>?) {
            val root = requireNotNull(root)
            val child = create.newInstance(context, root)
            current = child
            autoFinish.invoke(child, true)
            putNumber.invoke(child, "widget_radius", radius.toDouble())
            putNumber.invoke(child, "drawPagImageView", 1.0)
            setString("customEditLocalId", item.mamlLocalId)
            setString("isPreviewMode", (preview != null).toString())
            clipCorners = noClip?.invoke(child) != true
            hasBackgroundBlur = supportsBlur?.invoke(child) == true
            if (preview == null) settings?.let { file ->
                runCatching { restoreConfig?.invoke(null, child, file.path) }
                    .onFailure { Log.w(TAG, "Cannot restore MAML configuration", it) }
            }
            val configured = preview ?: item.readVariables(options)
            for ((name, value) in values + configured) setString(name, value)
            runCatching { materials?.bind(root, radius) }.onFailure { Log.w(TAG, "Cannot attach layer material", it) }
        }

        // MamlView holds its external listener weakly. Legacy clock archives
        // also use a named Button with no up trigger of its own.
        fun bindCommands(item: Item, openClock: () -> Unit) {
            val child = view
            fun listener(api: Class<*>) = Proxy.newProxyInstance(loader, arrayOf(api)) { proxy, method, args ->
                when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    "toString" -> "MamlCommandListener"
                    "onCommand", "onButtonUp" -> {
                        val name = args?.firstOrNull()
                        val value = args?.getOrNull(2) as? String
                        if (item.isClock() && name == "clock_button") child.post {
                            if (current === child && interactive == true && child.isAttachedToWindow) openClock()
                        }
                        if (item.isAppRecommendation && value != null) child.post {
                            if (current !== child) return@post
                            when (name) {
                                "recommendAppList" -> recommendedPackages =
                                    value.split(',').map(String::trim).filter(String::isNotEmpty).toSet()
                                "recommendCardItemDown" -> recommendationTarget = value.substringBefore(',').trim()
                            }
                        }
                        true
                    }
                    else -> false
                }
            }
            runCatching {
                val api = type("component.MamlView\$OnExternCommandListener")
                commandListener = listener(api)
                viewClass.getMethod("setOnExternCommandListener", api).invoke(child, commandListener)
            }.onFailure { Log.d(TAG, "Host commands unavailable", it) }
            if (!item.isClock()) return
            runCatching {
                val button = rootClass.getMethod("findElement", String::class.java).invoke(root, "clock_button")
                    ?: return@runCatching
                val actions = button.javaClass.getMethod("getTriggers").invoke(button)
                if (actions != null && actions.javaClass.getMethod("find", String::class.java)
                        .invoke(actions, "up") != null) return@runCatching
                val api = type("elements.ButtonScreenElement\$ButtonActionListener")
                button.javaClass.getMethod("setListener", api).invoke(button, listener(api))
            }.onFailure { Log.d(TAG, "Named clock button unavailable", it) }
        }

        fun updateBadges(badges: Map<String, Int>, profile: Long) {
            val child = current ?: return
            if (recommendedPackages.isEmpty()) return
            val json = JSONObject()
            for (pkg in recommendedPackages) {
                val count = badges[badgeKey(pkg, profile)] ?: 0
                json.put(pkg, when {
                    count > 999 -> "999+"
                    count > 0 -> count.toString()
                    else -> ""
                })
            }
            setString("recommend_apps_badge", json.toString())
            command.invoke(child, "recommendAppsBadge")
        }

        fun recommendationMenu(show: Boolean) {
            val child = current ?: return
            if (recommendationTarget.isBlank()) return
            setString("click_package", if (show) recommendationTarget else "")
            putNumber.invoke(child, "menu_dim", if (show) 1.0 else 0.0)
            command.invoke(child, if (show) "recommendCardMenuShow" else "recommendCardMenuDismiss")
            if (!show) recommendationTarget = ""
        }

        fun launchLayer(name: String): MamlLayer? = runCatching {
            val child = current ?: return null
            val info = layerInfo?.invoke(child, name) ?: return null
            val rect = info.javaClass.getMethod("getRect").invoke(info) as? Rect ?: return null
            val frame = Rect(rect)
            if (!frame.intersect(0, 0, child.width, child.height) || frame.isEmpty) return null
            val radius = info.javaClass.getMethod("getRadius").invoke(info) as? Float
            val rounding = radius?.let { (it / minOf(frame.width(), frame.height())).coerceIn(0f, .5f) }
            val width = child.width.toFloat()
            val height = child.height.toFloat()
            val area = RectF(frame.left / width, frame.top / height, frame.right / width, frame.bottom / height)
            MamlLayer(name, area, rounding)
        }.getOrNull()

        fun refresh() {
            val child = current ?: return
            command.invoke(child, "refresh_after_edit")
            update.invoke(child)
        }

        fun sync(active: Boolean, touch: Boolean, light: Boolean, blur: Boolean, hidden: String?) {
            val child = current ?: return
            val layer = hidden?.let { name ->
                runCatching {
                    val info = layerInfo?.invoke(child, name) ?: return@runCatching null
                    info.javaClass.getMethod("getView").invoke(info) as? View
                }.getOrNull()
            }
            if (layer !== hiddenLayer) {
                hiddenLayer?.transitionAlpha = 1f
                hiddenLayer = layer
                layer?.transitionAlpha = 0f
            }
            if (interactive != touch) {
                touchable.invoke(child, touch)
                interactive = touch
            }
            if (blurEnabled != blur) {
                putNumber.invoke(child, "enable_background_blur", if (blur) 1.0 else 0.0)
                blurEnabled = blur
                update.invoke(child)
            }
            if (lightWallpaper != light) {
                putNumber.invoke(child, "applied_light_wallpaper", if (light) 1.0 else 0.0)
                lightWallpaper = light
                update.invoke(child)
            }
            if (resumed == active) return
            resumed = active
            if (active) {
                resume.invoke(child)
                command.invoke(child, "resume")
                update.invoke(child)
            } else {
                pause.invoke(child)
                command.invoke(child, "pause")
            }
        }

        fun release() {
            val root = root ?: return
            val child = current
            current = null
            commandListener = null
            runCatching {
                keep.invoke(root, false)
                if (child != null) destroy.invoke(child) else finish.invoke(root)
            }.onFailure { Log.w(TAG, "Cannot release widget: ${it.javaClass.simpleName}") }
        }
    }
}

@Composable
internal fun SystemMamlWidget(
    ui: Interactions, item: Item, modifier: Modifier, preview: Map<String, String>? = null,
    pageVisible: Boolean = true, corner: androidx.compose.ui.unit.Dp? = null,
    fallback: @Composable (Modifier, Boolean) -> Unit,
) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val systemUiFlags by context.home.systemUiFlags.collectAsStateWithLifecycle()
    val page = if (item.onDesktop) item.cell.screen else {
        ui.launcherState.workspace.items.firstOrNull { it.id == item.cell.container }?.cell?.screen
    }
    val shadeExpanded = preview == null && com.miui.home.recents.systemShadeVisible(systemUiFlags)
    val active = pageVisible && !shadeExpanded && lifecycle.isAtLeast(Lifecycle.State.STARTED) &&
        (preview != null || page == ui.activePage)
    val interactive = active && preview == null && !ui.editing && !ui.inModal && ui.draggingId == null
    val light = LocalHomeInk.current == Color.Black
    val clockRevision = item.gadget?.clockSize?.let { gadgetClockRevision(it) }
    val product = item.themeProduct
    val revision = if (product != null && item.type == ItemType.MAML) {
        val store = context.home.themeStore
        val revisions by store.revisions.collectAsStateWithLifecycle()
        revisions[product] ?: 0L
    } else 0L
    val scale = ui.geometry.mamlScale(item.spanX, item.spanY, item.gadget != null)
    BoxWithConstraints(modifier) {
        val pixels = ui.geometry.mamlViewport(constraints.maxWidth, constraints.maxHeight)
        val radius = corner ?: workspaceRadius(item, maxWidth, maxHeight)
        val radiusPx = radius.value * ui.geometry.density * ui.geometry.density / ui.geometry.unit
        key(item.id, item.widgetId, item.intent, item.mamlLocalId, item.attributes["product_id"], pixels, config,
            scale, radiusPx, preview, clockRevision, revision, config.locales) {
            var host by remember { mutableStateOf<SystemMaml.Host?>(null) }
            var loading by remember { mutableStateOf(true) }
            val engine = context.home.mamlRuntime
            LaunchedEffect(engine) {
                loading = true
                var loaded: SystemMaml.Host? = null
                try {
                    withContext(loaderDispatcher) {
                        loaded = engine.value?.prepare(context, item, pixels, scale)
                    }
                    val ready = loaded ?: return@LaunchedEffect
                    if (ready.photos.isEmpty()) {
                        ready.attach(context, item, radiusPx, preview)
                        if (preview == null && (item.isClock() || item.isAppRecommendation)) ready.bindCommands(item) {
                            val clock = Intent().setClassName("com.android.deskclock", "com.android.deskclock.DeskClockTabActivity")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                            ui.openWidget(item, "com.android.deskclock", clock.takeIf {
                                context.packageManager.resolveActivity(it, 0) != null
                            })
                        }
                    }
                    // MamlView owns the click. An IntentCommand can be dispatched
                    // asynchronously even when the root returns false from onTouch.
                    host = ready
                    if (BuildConfig.DEBUG) Log.d(TAG, "Ready ${item.id} ${pixels.width}x${pixels.height} scale=$scale")
                    awaitCancellation()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Throwable) {
                    val cause = generateSequence(failure) { it.cause }.last()
                    Log.w(TAG, "Load ${item.id}: ${cause.javaClass.simpleName} ${cause.message?.take(144)}")
                } finally {
                    loading = false
                    loaded?.release()
                }
            }
            val live = host
            if (live == null) {
                val standard = remember(item, preview) { if (preview == null) item.dateTimeTile() else null }
                if (standard != null) {
                    SystemDateTimeTile(standard, item, radius, active, interactive) { ui.open(item) }
                } else {
                    fallback(Modifier.fillMaxSize(), loading)
                }
                if (!loading && preview == null && item.type == ItemType.MAML && product != null) {
                    PendingWidget(ui, item, active, interactive, standard == null)
                }
            } else {
                if (preview == null && pageVisible) DisposableEffect(ui, live) {
                    ui.mamlHosts[item.id] = live
                    if (live.options.isNotEmpty()) ui.themeOptions[item.id] = live.options
                    onDispose {
                        ui.mamlHosts.remove(item.id, live)
                        if (ui.themeOptions[item.id] === live.options) ui.themeOptions.remove(item.id)
                    }
                }
                if (preview == null && pageVisible && item.isAppRecommendation) {
                    val enabled = ui.launcherState.enabled(Preference.BADGES)
                    val badges by ui.home.badges.collectAsStateWithLifecycle()
                    LaunchedEffect(live, enabled, badges, live.recommendedPackages) {
                        runCatching { live.updateBadges(if (enabled) badges else emptyMap(), item.profile) }
                            .onFailure { Log.w(TAG, "Cannot update suggestion badges", it) }
                    }
                    if (ui.menu?.id == item.id) DisposableEffect(live) {
                        live.recommendationMenu(true)
                        onDispose { live.recommendationMenu(false) }
                    }
                }
                val clip = if (live.clipCorners && clockRevision == null) Modifier.clip(RoundedRectangle(radius)) else Modifier
                val blur = live.hasBackgroundBlur && LocalWorkspaceMaterial.current.enabled
                if (blur) WidgetBackground(Modifier.matchParentSize(), radius)
                if (live.photos.isNotEmpty()) {
                    val variables = preview ?: item.readVariables(live.options)
                    val interval = variables["varConfigRefreshInterval"]?.toLongOrNull()?.coerceAtLeast(1000L) ?: 180000L
                    WidgetPhotos(ui, item, live.photos, interval, active && ui.customize?.widgetId != item.widgetId,
                        clip.fillMaxSize(), previewIndex = if (preview != null) item.photoIndex else null)
                } else AndroidView(
                    factory = { live.view },
                    modifier = clip.fillMaxSize().hostViewport(pixels),
                    update = {
                        val hidden = if (preview == null) ui.home.transitions.motion.hiddenLayer(item.id) else null
                        live.sync(active, interactive, light, blur, hidden)
                    },
                )
            }
        }
    }
}

@Composable
private fun PendingWidget(ui: Interactions, item: Item, active: Boolean, interactive: Boolean, placeholder: Boolean) {
    var failure by remember { mutableStateOf<WidgetRetry?>(null) }
    var manual by remember { mutableStateOf(false) }
    val store = ui.home.themeStore
    LaunchedEffect(active, manual) {
        if (!active) return@LaunchedEffect
        if (manual) {
            try {
                failure = store.restore(item, manual = true)
                failure?.let {
                    ui.home.toast(if (it.authorization) R.string.widget_verify_failed else R.string.widget_download_failed)
                }
            } finally {
                manual = false
            }
            return@LaunchedEffect
        }
        while (true) {
            failure = store.restore(item)
            val next = failure?.next ?: break
            delay((next - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
        }
    }
    if (failure == null || !placeholder) return
    val action = if (!interactive) Modifier else Modifier.clickable(
        interactionSource = null, indication = null, enabled = !manual, onClickLabel = stringResource(R.string.retry),
    ) { manual = true }
    val unit = (ui.geometry.unit / ui.geometry.density).dp
    Box(Modifier.fillMaxSize().then(action).padding(unit * 11), contentAlignment = Alignment.BottomEnd) {
        Box(Modifier.size(unit * 30).background(Color(0x99000000), ContinuousCapsule),
            contentAlignment = Alignment.Center) {
            Illustration("need_download_icon.svg", Modifier.size(unit * 12, unit * 18.18f), 48) {
                Symbol(MiuixIcons.Symbol.Download, null, Modifier.size(unit * 18), tint = Color.White)
            }
        }
    }
}
