package com.miui.home.ui

import android.content.Context
import android.graphics.Outline
import android.graphics.RenderNode
import android.util.Log
import android.view.View
import android.view.ViewOutlineProvider
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.miui.home.BuildConfig
import top.yukonga.miuix.kmp.material.GlassStyle
import kotlin.math.roundToInt

/** The native filter adds a directional exponent and five press-light values
 * to the material fields exposed by Miuix. */
private fun GlassStyle.parameters() = floatArrayOf(
    blend.curveA, blend.curveB, blend.curveC, blend.curveD, blend.amount,
    blend.saturation, blend.brightness, blend.darker, blend.darkerStart, blend.darkerEnd,
    inner.bottom, inner.tint.red, inner.tint.green, inner.tint.blue, inner.tintStrength,
    inner.colorWhite, inner.colorMix, inner.colorPow, inner.alpha,
    edge.width, edge.pow, edge.thickness, edge.reflectOffset,
    reflect.lighten, reflect.strength, light.directionX, light.directionY, light.directionZ,
    light.intensity, light.oppositeIntensity, light.angleRange, if (this === recentsGlass) 1f else 1.15f,
    refract.ior, background.saturation, background.brightness, background.burn, background.unShade,
    0f, 0f, 0f, 0f, 0f,
).also { parameters ->
    if (this === recentsGlass) {
        parameters[37] = 1.3f
        parameters[38] = 1.4f
        parameters[39] = .08f
        parameters[40] = .08f
        parameters[41] = .08f
    }
}

private open class BlurApi {
    protected val int = Integer.TYPE
    protected val bool = java.lang.Boolean.TYPE
    protected val type = View::class.java
    val passWindow = type.getMethod("setPassWindowBlurEnabled", bool)
    val backgroundBlur = type.getMethod("setMiBackgroundBlurMode", int)
    val viewBlur = type.getMethod("setMiViewBlurMode", int)
}

private class ClassicApi : BlurApi() {
    val radius = type.getMethod("setMiBackgroundBlurRadius", int)
    val clear = type.getMethod("clearMiBackgroundBlendColor")
    val blend = type.getMethod("addMiBackgroundBlendColor", int, int)
}

private class GlassApi : BlurApi() {
    val mixEffect = type.getMethod("setMixEffectEnabled", bool)
    val radii = type.getMethod("setMiGlassBlurRadius", int, int)
    val material = type.getMethod("setMiViewMaterialType", int)
    val glass = type.getMethod("setMiGlass", FloatArray::class.java)
}

private class SceneBlurApi {
    private val type = RenderNode::class.java
    val passWindow = type.getMethod("setPassWindowBlurEnabled", java.lang.Boolean.TYPE)
    val backgroundBlur = type.getMethod("setBackgroundBlurMode", Integer.TYPE)
    val viewBlur = type.getMethod("setViewBlurMode", Integer.TYPE)
    val radius = type.getMethod("setBackgroundBlurRadius", Integer.TYPE)
    val clear = type.getMethod("clearBackgroundBlendColor")
    val blend = type.getMethod("addBackgroundBlendColor", Integer.TYPE, Integer.TYPE)
}

private val sceneBlurApi by lazy {
    if (BuildConfig.FLAVOR == "system") runCatching {
        val root = Class.forName("android.view.ViewRootImpl")
        if (root.getMethod("getSupportedMiBlur").invoke(null) == true) SceneBlurApi() else null
    }.getOrNull() else null
}

internal val sceneBlurSupported get() = sceneBlurApi != null

internal fun passWallpaperThrough(view: View, enabled: Boolean): Boolean = runCatching {
    View::class.java.getMethod("setPassWindowBlurEnabled", Boolean::class.javaPrimitiveType)
        .invoke(view, enabled) == true
}.getOrDefault(false)

/** Reuse the workspace under the recents filter without freezing its children.
 * RenderNode tracks their invalidations, including live widgets and icon returns.
 */
@Composable
internal fun Modifier.sceneSource(enabled: Boolean, reduced: () -> Boolean): Modifier {
    if (!enabled) return this
    val layer = rememberGraphicsLayer()
    val useLayer by remember(reduced) { derivedStateOf(reduced) }
    return drawWithContent {
        if (!useLayer || size.isEmpty()) {
            drawContent()
            return@drawWithContent
        }
        val target = IntSize((size.width / 4f).roundToInt().coerceAtLeast(1),
            (size.height / 4f).roundToInt().coerceAtLeast(1))
        val x = target.width / size.width
        val y = target.height / size.height
        layer.compositingStrategy = CompositingStrategy.Offscreen
        layer.record(size = target) {
            scale(x, y, Offset.Zero) { this@drawWithContent.drawContent() }
        }
        scale(1f / x, 1f / y, Offset.Zero) { drawLayer(layer) }
    }
}

internal enum class SceneFilter(val linear: Int, val lab: Int) {
    Recents(0x6B6B6B, 0x1AB300),
    FolderAndDrawer(0x828282, 0x1ACC00),
    Workbench(0x828282, 0x1ACC00),
}

/** Record a draw-only layer so icons remain touchable during a return. */
@Composable
internal fun SceneBlurLayer(
    modifier: Modifier, amount: () -> Float, style: SceneFilter = SceneFilter.Recents, unit: Float = 1f,
    onFailure: () -> Unit,
) {
    val api = sceneBlurApi ?: return
    val node = remember(style) { RenderNode("LauncherBlur") }
    val radius = when (style) {
        SceneFilter.Recents -> 120f
        SceneFilter.FolderAndDrawer -> 60f * unit
        SceneFilter.Workbench -> 26f * unit
    }
    Spacer(modifier.drawBehind {
        val progress = amount().coerceIn(0f, 1f)
        val canvas = drawContext.canvas.nativeCanvas
        if (progress <= 0f || !canvas.isHardwareAccelerated) return@drawBehind
        runCatching {
            if (node.setPosition(0, 0, size.width.roundToInt(), size.height.roundToInt()) || !node.hasDisplayList()) {
                node.beginRecording()
                node.endRecording()
                api.passWindow.invoke(node, true)
                api.backgroundBlur.invoke(node, 1)
                api.viewBlur.invoke(node, 1)
            }
            // The second color encodes the lower and upper Lab L bounds.
            val alpha = (progress * 255).roundToInt() shl 24
            api.radius.invoke(node, (radius * progress).roundToInt())
            api.clear.invoke(node)
            api.blend.invoke(node, alpha or style.linear, 100)
            api.blend.invoke(node, alpha or style.lab, 106)
            canvas.drawRenderNode(node)
        }.onFailure {
            Log.w("HomeGlass", "Scene blur unavailable", it)
            onFailure()
        }
    })
}

private val glassApi by lazy {
    if (BuildConfig.FLAVOR == "system") runCatching {
        val root = Class.forName("android.view.ViewRootImpl")
        if (root.getMethod("getSupportedBionicMaterial").invoke(null) == true) GlassApi() else null
    }.getOrNull() else null
}

// Replaying a native blur node in a translated or scaled backdrop changes its
// sample coordinates on the original surface, including other views sharing it.
internal val canRecordWorkspace get() = !sceneBlurSupported && glassApi == null

private class WorkspaceLayer<T : Any>(
    context: Context, private val api: BlurApi, private val fallback: () -> Unit, private val render: View.(T) -> Unit,
) : View(context) {
    private var applied: T? = null
    private var radius = 0f

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (width == 0 || height == 0) return
                outline.setRoundRect(0, 0, width, height, radius)
            }
        }
    }

    fun configure(style: T, corner: Float) {
        if (radius != corner) {
            radius = corner
            invalidateOutline()
        }
        if (applied === style) return
        applied = style
        if (isAttachedToWindow) applyStyle(style)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applied?.let(::applyStyle)
    }

    private fun applyStyle(style: T) {
        runCatching {
            api.passWindow.invoke(this, true)
            api.backgroundBlur.invoke(this, 1)
            api.viewBlur.invoke(this, 1)
            render(style)
        }.onFailure {
            Log.w("HomeGlass", "System glass unavailable", it)
            fallback()
        }
    }
}

@Composable
internal fun WorkspaceGlassLayer(
    modifier: Modifier,
    radius: Dp,
    token: GlassStyle,
    fallback: @Composable () -> Unit,
) {
    val api = glassApi
    var supported by remember { mutableStateOf(api != null) }
    if (!supported || api == null) {
        fallback()
        return
    }
    val corner = with(LocalDensity.current) { radius.toPx() }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WorkspaceLayer<GlassStyle>(context, api, { supported = false }) { style ->
                api.mixEffect.invoke(this, false)
                api.material.invoke(this, 1)
                api.radii.invoke(this, style.blur.small.toInt(), style.blur.big.toInt())
                api.glass.invoke(this, style.parameters())
            }
        },
        update = { it.configure(token, corner) },
    )
}

// Blend mode ids are part of the MIUI View contract (including Lab mode 106).
internal enum class ClassicBlur(val blur: Dp, val light: List<Pair<Int, Int>>, val dark: List<Pair<Int, Int>>) {
    Folder(50.dp,
        listOf(0xE6747474.toInt() to 15, 0x99525252.toInt() to 18, 0x33D1D1D1 to 3),
        listOf(0x66777777 to 19, 0x33747474 to 15, 0x33000000 to 3)),
    // GlassMaterials.popupViewGlass, using the corresponding MIUI blend mode IDs.
    Popup(60.dp,
        listOf(0x05000000 to 120, 0x99FFFFFF.toInt() to 21, 0x99FFFFFF.toInt() to 20),
        listOf(0x1A000000 to 120, 0x996C6C6C.toInt() to 28, 0x99060606.toInt() to 21)),
    Indicator(18.dp,
        listOf(0x80666666.toInt() to 15, 0x26F1F1F1 to 18, 0x1AD1D1D1 to 3),
        listOf(0x1A666666 to 19, 0x33585858 to 12, 0x33585858 to 16)),
    Widget(8.dp,
        listOf(0xFFADADAD.toInt() to 100, 0xFFEBFF00.toInt() to 106),
        listOf(0x80474747.toInt() to 100, 0xFF336B00.toInt() to 106, 0x663D3D3D to 3)),
}

private val classicApi by lazy {
    if (sceneBlurSupported) runCatching { ClassicApi() }.getOrNull() else null
}

@Composable
internal fun ClassicBlurLayer(
    modifier: Modifier, radius: Dp, token: ClassicBlur, dark: Boolean, fallback: @Composable () -> Unit,
) {
    val api = classicApi
    var supported by remember { mutableStateOf(api != null) }
    if (!supported || api == null) {
        fallback()
        return
    }
    val corner = with(LocalDensity.current) { radius.toPx() }
    // ShortcutMenu already provides the launcher density for its entire plate.
    val density = if (token == ClassicBlur.Popup) LocalDensity.current else launcherDensity()
    val blur = with(density) { token.blur.roundToPx() }
    val palette = if (dark) token.dark else token.light
    androidx.compose.runtime.key(blur) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                WorkspaceLayer<List<Pair<Int, Int>>>(context, api, { supported = false }) { colors ->
                    api.radius.invoke(this, blur)
                    api.clear.invoke(this)
                    for ((color, mode) in colors) api.blend.invoke(this, color, mode)
                }
            },
            update = { it.configure(palette, corner) },
        )
    }
}
