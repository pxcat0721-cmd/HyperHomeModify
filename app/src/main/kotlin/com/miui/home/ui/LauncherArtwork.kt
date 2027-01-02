package com.miui.home.ui

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.rememberLottieComposition
import com.caverock.androidsvg.SVG
import java.io.InputStream
import java.util.zip.ZipFile
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Use the system image's illustrations when present. Only decode resources for visible pages. */
internal object FactoryArt {
    private const val MATCH_FACTORY_ONLY = 0x00200000L
    private const val ROOT = "assets/flutter_assets/assets/"
    private val images = object : LruCache<String, Bitmap>(5 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    private fun <T> fromFactory(context: Context, read: (ZipFile) -> T?): T? = runCatching {
        val flags = PackageManager.PackageInfoFlags.of(MATCH_FACTORY_ONLY)
        val path = context.packageManager.getPackageInfo("com.miui.home", flags).applicationInfo?.sourceDir
            ?: return null
        ZipFile(path).use(read)
    }.getOrNull()

    private fun <T> read(context: Context, file: String, decode: (InputStream) -> T): T? = fromFactory(context) { archive ->
        archive.getEntry(ROOT + file)?.let { archive.getInputStream(it).use(decode) }
    }

    fun backGesture(context: Context): Pair<Bitmap, Bitmap>? = fromFactory(context) { archive ->
        // GestureStubViewWindow uses the source pixels of the density variant.
        val dpi = context.resources.displayMetrics.densityDpi
        val variants = listOf(320 to "xhdpi", 440 to "440dpi", 480 to "xxhdpi")
        val folders = variants.sortedBy { kotlin.math.abs(it.first - dpi) }
            .map { "res/drawable-${it.second}-v4" } + "res/drawable"
        fun decode(path: String): Bitmap? = archive.getEntry(path)?.let {
            archive.getInputStream(it).use { input -> BitmapFactory.decodeStream(input) }
        }
        folders.firstNotNullOfOrNull { folder ->
            val background = decode("$folder/gesture_back_background.webp") ?: return@firstNotNullOfOrNull null
            val arrow = decode("$folder/gesture_back_arrow.webp") ?: return@firstNotNullOfOrNull null
            background to arrow
        }
    }

    fun animation(context: Context, name: String) = read(context, "lottie/$name.json") {
        it.bufferedReader().readText()
    }

    fun bitmap(context: Context, file: String, width: Int): Bitmap? {
        val vector = file.endsWith(".svg")
        val key = if (vector) "$file:$width" else file
        images.get(key)?.let { return it }
        val bitmap = read(context, "images/$file") { input ->
            if (vector) {
                val svg = SVG.getFromInputStream(input)
                val ratio = svg.documentAspectRatio.takeIf { it > 0f } ?: 1f
                val height = (width / ratio).roundToInt().coerceIn(1, 2048)
                val result = createBitmap(width, height)
                svg.documentWidth = width.toFloat()
                svg.documentHeight = height.toFloat()
                svg.renderToCanvas(Canvas(result))
                result
            } else BitmapFactory.decodeStream(input)
        } ?: return null
        if (bitmap.allocationByteCount <= images.maxSize()) images.put(key, bitmap)
        return bitmap
    }
}

@Composable
internal fun launcherIllustration(file: String?, width: Int = 432): Bitmap? {
    if (file == null) return null
    val context = LocalContext.current.applicationContext
    return key(file, width) {
        val bitmap by produceState<Bitmap?>(null) {
            value = withContext(Dispatchers.IO) { FactoryArt.bitmap(context, file, width) }
        }
        bitmap
    }
}

@Composable
internal fun Illustration(file: String?, modifier: Modifier, width: Int = 432, fallback: @Composable () -> Unit) {
    val bitmap = launcherIllustration(file, width)
    if (bitmap != null) Image(bitmap.asImageBitmap(), null, modifier, contentScale = ContentScale.FillBounds)
    else fallback()
}

@Composable
internal fun MotionIllustration(name: String, modifier: Modifier, fallback: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    key(name) {
        val data by produceState<String?>(null) {
            value = withContext(Dispatchers.IO) { FactoryArt.animation(context, name) }
        }
        val json = data
        val composition = if (json == null) null else rememberLottieComposition(
            LottieCompositionSpec.JsonString(json), cacheKey = "launcher:$name"
        ).value
        if (composition == null) fallback()
        else {
            val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
            LottieAnimation(composition, modifier, isPlaying = lifecycle.isAtLeast(Lifecycle.State.STARTED),
                iterations = LottieConstants.IterateForever, contentScale = ContentScale.FillBounds)
        }
    }
}
