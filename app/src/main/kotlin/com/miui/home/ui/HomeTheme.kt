package com.miui.home.ui

import android.app.Activity
import androidx.activity.ComponentActivity
import android.view.Window
import android.view.WindowManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import kotlin.math.roundToInt
import com.miui.home.BuildConfig
import com.miui.home.home
import com.miui.home.model.Preference
import com.miui.home.widget.WidgetMaterial
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.view.WindowCompat
import com.kyant.shapes.RoundedRectangle
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.glassPanel
import top.yukonga.miuix.kmp.material.EdgeStroke
import top.yukonga.miuix.kmp.material.GlassColorBlendMode
import top.yukonga.miuix.kmp.material.GlassColorLayer
import top.yukonga.miuix.kmp.material.GlassEdge
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterial
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassStyle
import top.yukonga.miuix.kmp.material.GlassStyles
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

internal val LocalGlassBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }
internal val LocalWorkspaceMaterial = staticCompositionLocalOf { WidgetMaterial.Glass }
internal val LocalPanelBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }
val LocalHomeInk = staticCompositionLocalOf { Color.White }
internal val LocalHomeDarkTheme = staticCompositionLocalOf<Boolean?> { null }
internal val LocalDrawerBarInk = staticCompositionLocalOf<MutableState<Boolean?>> { error("Missing HomeTheme") }

@Composable
internal fun isHomeDarkTheme(): Boolean = LocalHomeDarkTheme.current ?: isSystemInDarkTheme()

internal fun WallpaperManager.usesDarkText(): Boolean = runCatching {
    val hints = getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.colorHints ?: 0
    hints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0
}.getOrDefault(false)

@Composable
fun HomeTheme(wallpaper: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val manager = remember { context.getSystemService<WallpaperManager>()!! }
    val homeState by context.home.state.collectAsStateWithLifecycle()
    val forcedTheme = if (wallpaper) homeState?.get(Preference.LAYOUT_DARK_MODE) else null
    val dark = when (forcedTheme) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    var systemDarkText by remember(wallpaper, dark) {
        mutableStateOf(if (wallpaper) manager.usesDarkText() else !dark)
    }
    if (wallpaper) {
        DisposableEffect(manager, dark) {
            val listener = WallpaperManager.OnColorsChangedListener { colors, which ->
                if (which and WallpaperManager.FLAG_SYSTEM != 0 && colors != null) {
                    systemDarkText = colors.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0
                }
            }
            manager.addOnColorsChangedListener(listener, Handler(Looper.getMainLooper()))
            onDispose { manager.removeOnColorsChangedListener(listener) }
        }
    }
    val trial = if (wallpaper) context.home.trial else null
    val contrast = if (wallpaper && trial == null) context.home.wallpaperPalette.colors.collectAsStateWithLifecycle().value else null
    val darkText = when {
        trial != null -> false
        forcedTheme == "dark" -> false
        forcedTheme == "light" -> true
        else -> contrast?.darkText ?: systemDarkText
    }
    val status = when {
        trial != null -> false
        forcedTheme == "dark" -> false
        forcedTheme == "light" -> true
        else -> contrast?.statusBar(LocalConfiguration.current, darkText) ?: darkText
    }
    val drawerInk = remember { mutableStateOf<Boolean?>(null) }
    SystemBarColor(context, drawerInk.value ?: darkText, drawerInk.value ?: status)
    val palette = remember(dark) { if (dark) darkColorScheme() else lightColorScheme() }
    MiuixTheme(colors = palette) {
        CompositionLocalProvider(
            LocalHomeInk provides if (darkText) Color.Black else Color.White,
            LocalHomeDarkTheme provides dark,
            LocalDrawerBarInk provides drawerInk,
        ) {
            if (wallpaper) {
                val material by context.home.widgetMaterials.material.collectAsStateWithLifecycle()
                val wallpaperMotion = context.home.wallpaperMotion
                val systemBackdrop = BuildConfig.FLAVOR == "system" && trial == null
                val image = wallpaperSample(fullSize = true)
                val sampled = if (image == null) null else rememberLayerBackdrop { drawWallpaper(image) }
                // Sheets, dialogs and dropdowns can only replay the wallpaper when the
                // workspace contains native glass. Keep its layer outside the capture.
                val panelCapture = if (canRecordWorkspace) {
                    rememberLayerBackdrop { if (image != null) drawWallpaper(image) }
                } else null
                val icons = remember { WorkspaceIconPaints() }
                CompositionLocalProvider(LocalPanelBackdrop provides (panelCapture ?: sampled), LocalGlassBackdrop provides sampled,
                    LocalWorkspaceMaterial provides material, LocalWorkspaceIconPaints provides icons) {
                    Scaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0, 0, 0, 0)) {
                        if (sampled != null && image != null) {
                            Spacer(Modifier.fillMaxSize().layerBackdrop(sampled))
                        }
                        // The production window exposes the system wallpaper. Only
                        // standalone and fixed benchmark scenes own a static background.
                        if (!systemBackdrop && image != null && contrast?.blurred != true) {
                            Spacer(Modifier.fillMaxSize().graphicsLayer {
                                scaleX = wallpaperMotion.scale
                                scaleY = scaleX
                            }.drawBehind { drawWallpaper(image) })
                        }
                        val surface = Modifier.fillMaxSize()
                        Box(if (panelCapture == null) surface else surface.layerBackdrop(panelCapture)) { content() }
                    }
                }
            } else content()
        }
    }
}

/** Keep edge-to-edge geometry without a configuration listener that resets wallpaper ink. */
@Suppress("DEPRECATION")
internal fun ComponentActivity.enableWallpaperEdges() {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.attributes = window.attributes.apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }
    window.statusBarColor = android.graphics.Color.TRANSPARENT
    window.navigationBarColor = android.graphics.Color.TRANSPARENT
    window.isStatusBarContrastEnforced = false
    window.isNavigationBarContrastEnforced = false
}

internal fun Window.setImeAdjustment(adjust: Int) {
    val mode = (attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST.inv()) or adjust
    // Window.setSoftInputMode(0) clears the override but leaves the old flags in LayoutParams.
    if (mode == WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED) {
        attributes.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
    }
    setSoftInputMode(mode)
}

@Composable
internal fun SearchWindowAdjustment(window: Window, adjustment: Int) {
    val focused = LocalWindowInfo.current.isWindowFocused
    DisposableEffect(window) {
        val previous = window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        onDispose { window.setImeAdjustment(previous) }
    }
    // ActivityThread can restore the DecorView's adjustment on forward navigation,
    // even when Window.attributes still reports the mode requested at creation.
    LaunchedEffect(window, focused, adjustment) {
        if (focused) window.setImeAdjustment(adjustment)
    }
}

@Composable
private fun SystemBarColor(context: Context, darkText: Boolean, darkStatusText: Boolean) {
    val window = (context as? Activity)?.window ?: return
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(window, focused, darkText, darkStatusText) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = darkStatusText
            isAppearanceLightNavigationBars = darkText
        }
    }
}

/** FolderBlurUtils and LauncherIndicatorState select the same two Medium Thin
 * tokens. Their edge profile and lighting differ from the generic UI presets.
 */
private fun workspaceStyle(high: Boolean): GlassStyle {
    val base = if (high) GlassStyles.CommonMediumThinHigh else GlassStyles.CommonMediumThinLow
    return base.copy(
        blend = base.blend.copy(
            amount = if (high) .20f else .16f,
            saturation = if (high) 1.5f else 1.4f,
            brightness = if (high) .24f else .21f,
            darker = if (high) .10f else .12f,
        ),
        inner = base.inner.copy(
            bottom = 0f, tintStrength = .10f,
            colorMix = if (high) .30f else .20f,
            colorPow = if (high) 1.2f else 1.4f,
        ),
        edge = GlassEdge(width = 36f, pow = 2.2f, thickness = 100f, reflectOffset = 200f),
        light = base.light.copy(
            intensity = if (high) 1.2f else 1.5f,
            oppositeIntensity = if (high) .6f else 1f,
        ),
    )
}

private val thinHigh = workspaceStyle(high = true)
private val thinLow = workspaceStyle(high = false)
internal fun workspaceGlassToken(darkText: Boolean): GlassStyle = if (darkText) thinHigh else thinLow
private val widgetEdge = GlassEdge(width = 36f, pow = 2.2f, thickness = 80f, reflectOffset = 200f)
internal val widgetLightGlass = GlassStyles.CommonMediumRegularHighLight.copy(edge = widgetEdge)
internal val widgetDarkGlass = GlassStyles.CommonMediumRegularDark.copy(
    edge = widgetEdge,
    blend = GlassStyles.CommonMediumRegularDark.blend.copy(darkerStart = .4f),
)
internal val editButtonGlass = GlassStyles.CommonSmallThin.copy(
    edge = GlassEdge(width = 30f, pow = 2.2f, thickness = 100f, reflectOffset = 200f),
    blur = GlassStyles.CommonMediumThinLow.blur,
)

// SearchBarContainerWidget uses Small Semibold even on dark wallpapers.
internal val searchBarGlass = GlassStyles.CommonSmallSemibold.run {
    copy(
        blend = blend.copy(brightness = .15f, darker = .10f),
        inner = inner.copy(tintStrength = .10f, colorPow = 1f),
        edge = edge.copy(width = 50f),
        reflect = reflect.copy(strength = 1f),
    )
}

// _RecentsGlassWidgetState.build supplies a separate filter. In particular,
// the backdrop saturation and the rim exponent occupy different arguments.
internal val recentsGlass = editButtonGlass.run {
    copy(
        blend = blend.copy(curveA = .42f, curveB = .22f, curveC = .24f, curveD = 0f,
            amount = .24f, saturation = 1.4f, brightness = .28f, darker = .4f, darkerEnd = 1f),
        inner = inner.copy(tintStrength = .1f, colorMix = .3f, colorPow = 1f, colorWhite = .2f),
        edge = edge.copy(thickness = 80f, pow = 1.6f),
        light = light.copy(intensity = 1.6f),
        reflect = reflect.copy(lighten = 1.2f, strength = 1f),
        refract = refract.copy(ior = 4f),
        background = background.copy(saturation = 2.6f),
        blur = blur.copy(small = 120f, big = 120f),
    )
}

@Composable
private fun wallpaperBackdrop(): Backdrop? {
    val source = LocalGlassBackdrop.current
    val motion = LocalContext.current.home.transitions.motion
    // A workspace transition moves the glass and its sample together.
    return remember(source, motion) {
        source?.let {
            object : Backdrop by it {
                override val isCoordinatesDependent get() = !motion.animating
            }
        }
    }
}

@Composable
internal fun WorkspaceGlass(
    modifier: Modifier,
    radius: Dp,
    shape: Shape = RoundedRectangle(radius),
    token: GlassStyle = if (LocalHomeInk.current == Color.Black) thinHigh else thinLow,
    classic: ClassicBlur = ClassicBlur.Folder,
    dark: Boolean = isHomeDarkTheme(),
    compactFolder: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val material = LocalWorkspaceMaterial.current
    if (!material.enabled) {
        val tint = when (classic) {
            ClassicBlur.Indicator -> if (dark) Color(0x991A1A1A) else Color(0x99EEEEEE)
            else -> when {
                dark -> Color(0x80161616)
                compactFolder -> Color(0x80FFFFFF)
                else -> Color(0x80F3F3F3)
            }
        }
        Box(modifier.background(tint, shape), content = content)
        return
    }
    if (!material.glass) {
        Box(modifier) {
            ClassicBlurLayer(Modifier.matchParentSize().smoothMask(shape), radius, classic, dark) {
                Glass(Modifier.matchParentSize(), radius, shape, opacity = .24f, light = !dark, blur = classic.blur) {}
            }
            content()
        }
        return
    }
    val backdrop = wallpaperBackdrop()
    val silhouette = remember(radius) { GlassShape(radius) }
    Box(modifier) {
        WorkspaceGlassLayer(Modifier.matchParentSize().smoothMask(shape), radius, token) {
            if (backdrop == null) {
                Glass(Modifier.matchParentSize(), radius, shape, opacity = .27f, blur = 12.dp) {}
            } else {
                Spacer(Modifier.matchParentSize().glassPanel(
                    backdrop = backdrop, shape = silhouette, style = token, shadow = null,
                ))
            }
        }
        content()
    }
}

@Composable
fun Glass(
    modifier: Modifier = Modifier,
    radius: Dp = 24.dp,
    shape: Shape = RoundedRectangle(radius),
    opacity: Float = .32f,
    light: Boolean = LocalHomeInk.current == Color.Black,
    blur: Dp = 0.dp,
    stroke: EdgeStroke = if (light) GlassEdgeStrokes.MiddleLight else GlassEdgeStrokes.MiddleDark,
    content: @Composable BoxScope.() -> Unit,
) {
    val backdrop = wallpaperBackdrop()
    val glassShape = remember(radius) { GlassShape(radius) }
    val popup = opacity > .5f
    val color = if (light) Color.White else Color(0xFF22232A)
    val material = remember(light, blur, opacity) {
        if (popup) GlassMaterials.popupViewGlass(!light)
        else GlassMaterial(
            blurRadius = if (blur > 0.dp) blur else 20.dp,
            first = GlassColorLayer(color.copy(alpha = opacity * if (light) .7f else 1.1f), GlassColorBlendMode.SrcOver),
        )
    }
    val style = if (radius >= 36.dp) GlassStyles.CommonLargeRegular else GlassStyles.CommonSmallRegular
    Box(modifier.clip(shape).glassPanel(
        backdrop = backdrop,
        shape = glassShape,
        style = style,
        material = material,
        stroke = stroke,
        shadow = null,
        shading = !popup,
        fallback = Modifier.clip(shape),
    )) {
        if (backdrop == null) {
            if (blur > 0.dp) WallpaperBlurLayer(blur, radius, Modifier.matchParentSize())
            Spacer(Modifier.matchParentSize().background(color.copy(alpha = opacity)))
        }
        content()
    }
}

private val effects = android.util.LruCache<Int, androidx.compose.ui.graphics.RenderEffect>(48)

private fun blurEffect(radius: Int) = effects[radius] ?:
    RenderEffect.createBlurEffect(radius.toFloat(), radius.toFloat(), Shader.TileMode.CLAMP)
        .asComposeRenderEffect().also { effects.put(radius, it) }

internal fun androidx.compose.ui.graphics.GraphicsLayerScope.setHomeBlur(radiusDp: Float) {
    val radius = (radiusDp * density).roundToInt()
    renderEffect = if (radius < 1) null else blurEffect(radius)
}

fun Modifier.homeBlur(radius: Dp): Modifier = if (radius <= 0.dp) this else graphicsLayer {
    setHomeBlur(radius.value)
}
