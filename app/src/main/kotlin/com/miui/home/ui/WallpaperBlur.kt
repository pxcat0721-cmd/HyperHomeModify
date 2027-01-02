package com.miui.home.ui

import android.app.WallpaperManager
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import com.miui.home.BuildConfig
import com.miui.home.home
import com.miui.home.launcher.WallpaperPalette
import com.miui.home.model.foldableDevice
import kotlin.math.roundToInt

/** The system compositor samples the current wallpaper, including live wallpapers. */
private class WallpaperBlur(context: Context) : View(context) {
    private var layer: Drawable? = null
    private var setRadius: java.lang.reflect.Method? = null
    private var setCorner: java.lang.reflect.Method? = null
    private var radius = 0
    private var corner = 0f

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!context.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled) return
        layer = runCatching {
            val root = View::class.java.getMethod("getViewRootImpl").invoke(this)
            val drawable = root.javaClass.getMethod("createBackgroundBlurDrawable").invoke(root) as Drawable
            setRadius = drawable.javaClass.getMethod("setBlurRadius", Integer.TYPE)
            setCorner = drawable.javaClass.getMethod("setCornerRadius", Float::class.javaPrimitiveType)
            drawable
        }.getOrNull()
        background = layer
        updateLayer()
    }

    fun configure(blur: Int, corner: Float) {
        if (radius == blur && this.corner == corner) return
        radius = blur
        this.corner = corner
        updateLayer()
    }

    private fun updateLayer() {
        val drawable = layer ?: return
        runCatching {
            setCorner?.invoke(drawable, corner)
            setRadius?.invoke(drawable, radius)
        }.onFailure { background = null }
    }

    override fun onDetachedFromWindow() {
        background = null
        layer = null
        super.onDetachedFromWindow()
    }
}

@Composable
fun WallpaperBlurLayer(blur: Dp, corner: Dp, modifier: Modifier) {
    WallpaperBlurLayer(corner, modifier) { blur.value }
}

@Composable
fun WallpaperBlurLayer(corner: Dp, modifier: Modifier, radiusDp: () -> Float) {
    if (BuildConfig.FLAVOR != "system") return
    val density = LocalDensity.current.density
    AndroidView(factory = ::WallpaperBlur, modifier = modifier, update = {
        it.configure((radiusDp() * density).roundToInt(), corner.value * density)
    })
}

/** The downsampled layer uses the system wallpaper's display-space pivot. */
@Composable
internal fun WallpaperSample(
    layer: androidx.compose.ui.graphics.layer.GraphicsLayer,
    radiusDp: () -> Float,
    pivotY: () -> Float,
    zoom: () -> Float,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Spacer(Modifier.fillMaxSize(.25f).graphicsLayer {
            val radius = radiusDp()
            alpha = (radius / 4f).coerceIn(0f, 1f)
            val scale = if (alpha > 0f) zoom() else 1f
            translationY = (1f - scale) * (pivotY() - .5f) * size.height * 4f
            scaleX = 4f * scale
            scaleY = scaleX
            setHomeBlur(radius * .25f)
        }.drawBehind {
            if (!layer.isReleased && layer.size.width != 0 && layer.size.height != 0) {
                scale(size.width / layer.size.width, size.height / layer.size.height, Offset.Zero) {
                    drawLayer(layer)
                }
            }
        })
    }
}

@Composable
internal fun wallpaperImage(): ImageBitmap? = wallpaperSample(fullSize = false)

/** A bounded sample for refraction. Live wallpapers stay on the compositor path. */
@Composable
internal fun wallpaperSample(fullSize: Boolean): ImageBitmap? {
    val context = LocalContext.current
    context.home.trial?.let { return it.wallpaper }
    val manager = remember(context) { context.getSystemService(WallpaperManager::class.java) }
    val palette = context.home.wallpaperPalette
    val previewRevision by palette.previewRevision.collectAsStateWithLifecycle()
    val which = if (foldableDevice && LocalConfiguration.current.smallestScreenWidthDp < 600)
        WallpaperPalette.COVER_HOME else WallpaperManager.FLAG_SYSTEM
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(manager) {
        val listener = WallpaperManager.OnColorsChangedListener { _, which ->
            if (which and WallpaperManager.FLAG_SYSTEM != 0) revision++
        }
        manager.addOnColorsChangedListener(listener, android.os.Handler(android.os.Looper.getMainLooper()))
        onDispose { manager.removeOnColorsChangedListener(listener) }
    }
    val image by produceState<ImageBitmap?>(null, context, which, revision, previewRevision, fullSize) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (manager.wallpaperInfo != null) return@runCatching null
                // Personalization can update the MIUI image without replacing Android's cropped file.
                palette.openPreview(which)?.use { file ->
                    val staticHome = fullSize && palette.isStaticImage(which)
                    decodeWallpaper(file, staticHome)?.let { return@runCatching it }
                }
                if (context.checkSelfPermission(android.Manifest.permission.MANAGE_EXTERNAL_STORAGE) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED &&
                    context.checkSelfPermission("android.permission.READ_WALLPAPER_INTERNAL") !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED) return@runCatching null
                // Standalone has neither system permission and uses the live backdrop above.
                @android.annotation.SuppressLint("MissingPermission")
                val wallpaper = manager.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)
                wallpaper?.use { decodeWallpaper(it, false) }
            }.getOrNull()
        }
    }
    return image
}

private fun decodeWallpaper(file: ParcelFileDescriptor, fullSize: Boolean): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFileDescriptor(file.fileDescriptor, null, options)
    if (options.outHeight < 1 || options.outWidth < 1) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    val limit = if (fullSize) 4096 else 1792
    val pixels = options.outWidth.toLong() * options.outHeight
    while (maxOf(options.outHeight, options.outWidth) / options.inSampleSize > limit ||
        pixels / options.inSampleSize / options.inSampleSize > 5_000_000L) {
        options.inSampleSize *= 2
    }
    return BitmapFactory.decodeFileDescriptor(file.fileDescriptor, null, options)?.asImageBitmap()
}

internal fun DrawScope.drawWallpaper(image: ImageBitmap) {
    val scale = maxOf(size.width / image.width, size.height / image.height)
    val width = (image.width * scale).roundToInt()
    val height = (image.height * scale).roundToInt()
    val offset = IntOffset(((size.width - width) / 2).roundToInt(), ((size.height - height) / 2).roundToInt())
    drawImage(image, dstOffset = offset, dstSize = IntSize(width, height))
}
