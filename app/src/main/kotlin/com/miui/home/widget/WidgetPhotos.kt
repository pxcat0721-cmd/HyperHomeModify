package com.miui.home.widget

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.content.FileProvider
import com.miui.home.BuildConfig
import com.miui.home.model.Item
import com.miui.home.model.parsedIntent
import com.miui.home.ui.Interactions
import com.miui.home.ui.pressScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

private const val ALBUM = "open_home.photoAlbum"
private const val INDEX = "open_home.photoIndex"
private const val COVER = "stock.png"
private const val CROPS = "crops.json"
private const val GALLERY_PACKAGE = "com.miui.gallery"
private const val GALLERY_QUERY_IMAGE = "content://com.miui.gallery.widget/maml/queryImage"
private val galleryAccessCache = ConcurrentHashMap<String, Boolean>()
internal const val MAX_PHOTO_CROP_SCALE = 5f

internal data class PhotoDrawBounds(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

/** Non-destructive per-photo framing within a widget viewport.
 * `scale` >= 1f zooms beyond base center-crop fill (`1f` = exact fill).
 * `offsetX` and `offsetY` are normalized in `-1f..1f`: `0f` is centered,
 * `+1f` aligns the left/top edge of the photo with the viewport, and
 * `-1f` aligns the right/bottom edge.
 */
internal data class PhotoCrop(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    val isDefault: Boolean
        get() = abs(scale - 1f) < 0.005f && abs(offsetX) < 0.005f && abs(offsetY) < 0.005f

    fun normalized(): PhotoCrop = PhotoCrop(
        scale = if (scale.isFinite()) scale.coerceIn(1f, MAX_PHOTO_CROP_SCALE) else 1f,
        offsetX = if (offsetX.isFinite()) offsetX.coerceIn(-1f, 1f) else 0f,
        offsetY = if (offsetY.isFinite()) offsetY.coerceIn(-1f, 1f) else 0f,
    )

    fun drawBounds(imageWidth: Int, imageHeight: Int, viewWidth: Float, viewHeight: Float): PhotoDrawBounds {
        if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) {
            return PhotoDrawBounds(0f, 0f, viewWidth.coerceAtLeast(0f), viewHeight.coerceAtLeast(0f))
        }
        val crop = normalized()
        val imgW = imageWidth.toFloat()
        val imgH = imageHeight.toFloat()
        val baseScale = maxOf(viewWidth / imgW, viewHeight / imgH)
        val drawW = imgW * baseScale * crop.scale
        val drawH = imgH * baseScale * crop.scale
        val maxTx = ((drawW - viewWidth) * 0.5f).coerceAtLeast(0f)
        val maxTy = ((drawH - viewHeight) * 0.5f).coerceAtLeast(0f)
        val left = (viewWidth - drawW) * 0.5f + crop.offsetX * maxTx
        val top = (viewHeight - drawH) * 0.5f + crop.offsetY * maxTy
        return PhotoDrawBounds(left, top, drawW, drawH)
    }

    fun transform(
        imageWidth: Int,
        imageHeight: Int,
        viewWidth: Float,
        viewHeight: Float,
        zoomChange: Float,
        panX: Float,
        panY: Float,
        centroidX: Float,
        centroidY: Float,
    ): PhotoCrop {
        if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) return normalized()
        val current = normalized()
        val imgW = imageWidth.toFloat()
        val imgH = imageHeight.toFloat()
        val baseScale = maxOf(viewWidth / imgW, viewHeight / imgH)
        val oldMaxX = ((imgW * baseScale * current.scale - viewWidth) * 0.5f).coerceAtLeast(0f)
        val oldMaxY = ((imgH * baseScale * current.scale - viewHeight) * 0.5f).coerceAtLeast(0f)
        val oldTx = current.offsetX * oldMaxX
        val oldTy = current.offsetY * oldMaxY
        val safeZoom = if (zoomChange.isFinite() && zoomChange > 0f) zoomChange else 1f
        val newScale = (current.scale * safeZoom).coerceIn(1f, MAX_PHOTO_CROP_SCALE)
        val ratio = newScale / current.scale
        val fx = centroidX - viewWidth * 0.5f
        val fy = centroidY - viewHeight * 0.5f
        val newTx = fx - (fx - oldTx) * ratio + if (panX.isFinite()) panX else 0f
        val newTy = fy - (fy - oldTy) * ratio + if (panY.isFinite()) panY else 0f
        val newMaxX = ((imgW * baseScale * newScale - viewWidth) * 0.5f).coerceAtLeast(0f)
        val newMaxY = ((imgH * baseScale * newScale - viewHeight) * 0.5f).coerceAtLeast(0f)
        val newOx = if (newMaxX > 0.5f) (newTx / newMaxX).coerceIn(-1f, 1f) else 0f
        val newOy = if (newMaxY > 0.5f) (newTy / newMaxY).coerceIn(-1f, 1f) else 0f
        return PhotoCrop(newScale, newOx, newOy).normalized()
    }
}

internal data class WidgetPhoto(
    val uri: Uri,
    val crop: PhotoCrop = PhotoCrop(),
)

private val cropObjectRegex = Regex("\\{[^{}]*\\}")
private val cropScaleRegex = Regex("\"s\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)")
private val cropXRegex = Regex("\"x\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)")
private val cropYRegex = Regex("\"y\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)")

internal fun encodePhotoCrops(crops: List<PhotoCrop>): String = crops.joinToString(
    separator = ",",
    prefix = "[",
    postfix = "]",
) { crop ->
    val c = crop.normalized()
    "{\"s\":${c.scale},\"x\":${c.offsetX},\"y\":${c.offsetY}}"
}

internal fun decodePhotoCrops(raw: String, count: Int): List<PhotoCrop> {
    if (count <= 0) return emptyList()
    val parsed = cropObjectRegex.findAll(raw).map { match ->
        val entry = match.value
        PhotoCrop(
            scale = cropScaleRegex.find(entry)?.groupValues?.get(1)?.toFloatOrNull() ?: 1f,
            offsetX = cropXRegex.find(entry)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f,
            offsetY = cropYRegex.find(entry)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f,
        ).normalized()
    }.toList()
    return List(count) { index -> parsed.getOrElse(index) { PhotoCrop() } }
}

internal fun <T> List<T>.movePhoto(from: Int, to: Int): List<T> {
    if (from == to || from !in indices || to !in indices) return this
    val copy = toMutableList()
    val moved = copy.removeAt(from)
    copy.add(to, moved)
    return copy
}

internal fun moveSelectedPhotoIndex(selected: Int, from: Int, to: Int): Int = when {
    from == to -> selected
    selected == from -> to
    from < to && selected in (from + 1)..to -> selected - 1
    to < from && selected in to until from -> selected + 1
    else -> selected
}

internal val Item.photoIndex get() = parsedIntent()?.getIntExtra(INDEX, 0) ?: 0

internal val ThemeEditorAction.editsPhotos: Boolean
    get() = action == "com.miui.gallery.action.WIDGET_EDIT" &&
        uri?.let(Uri::parse)?.takeIf { it.isHierarchical }?.getQueryParameter("widgetType") == "custom"

internal fun preferNativeGalleryWidget(
    signatureMatches: Boolean,
    providerOpenAllowed: Boolean?,
): Boolean = signatureMatches || providerOpenAllowed == true

/** Check through official Android/Gallery APIs whether com.miui.gallery authorizes
 * this launcher to read and edit custom photo widgets natively. Falls back to the
 * local photo album only when Gallery rejects a non-platform signing key.
 */
internal fun Item.canUseNativeGalleryWidget(context: Context): Boolean {
    if (BuildConfig.FLAVOR != "system") return false
    val signatureMatches = runCatching {
        context.packageManager.checkSignatures(context.packageName, GALLERY_PACKAGE) ==
            PackageManager.SIGNATURE_MATCH
    }.getOrDefault(false)
    if (signatureMatches) return true
    val key = "$profile-$mamlLocalId"
    galleryAccessCache[key]?.let { return it }
    val size = parsedIntent()?.let { mamlSize(it) } ?: MamlSize(spanX, spanY)
    val widgetSize = "SIZE_${size.x}_${size.y}"
    val providerOpenAllowed = try {
        val queryUri = Uri.parse(GALLERY_QUERY_IMAGE).buildUpon()
            .appendQueryParameter("widgetId", mamlLocalId)
            .appendQueryParameter("widgetType", "custom")
            .appendQueryParameter("widgetSize", widgetSize)
            .appendQueryParameter("inPicker", "0")
            .appendQueryParameter("forceRefreshNotified", "0")
            .appendQueryParameter("isFirstRequest", "1")
            .appendQueryParameter("queryId", "0")
            .build()
        val imageUri = context.contentResolver.query(
            queryUri, arrayOf("widgetImageInfo"), null, null, null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) null else {
                val col = cursor.getColumnIndex("widgetImageInfo")
                if (col >= 0) cursor.getString(col)?.takeIf(String::isNotBlank) else null
            }
        }
        val parsed = imageUri?.let(Uri::parse)?.takeIf {
            it.scheme == "content" && it.authority == "com.miui.gallery.widget"
        }
        if (parsed == null) {
            null
        } else {
            val openUri = parsed.buildUpon()
                .appendQueryParameter("widgetId", mamlLocalId)
                .appendQueryParameter("w", "0")
                .appendQueryParameter("h", "0")
                .appendQueryParameter("widgetSize", widgetSize)
                .appendQueryParameter("inPicker", "0")
                .appendQueryParameter("widgetType", "custom")
                .build()
            context.contentResolver.openAssetFileDescriptor(openUri, "r")?.use { true } ?: false
        }
    } catch (_: SecurityException) {
        false
    } catch (_: Exception) {
        null
    }
    val allowed = preferNativeGalleryWidget(signatureMatches = false, providerOpenAllowed = providerOpenAllowed)
    if (providerOpenAllowed != null) galleryAccessCache[key] = allowed
    return allowed
}

internal fun Item.photoDirectory(context: Context) = File(context.filesDir, "widget_photos/$profile-$widgetId")

internal fun Item.photoAlbum(context: Context): File? {
    if (intent?.contains(ALBUM) != true) return null
    val id = parsedIntent()?.getStringExtra(ALBUM) ?: return null
    if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) return null
    return File(photoDirectory(context), id)
}

/** Each selection is private to one instance. A migrated preview stays
 * available until an entire new selection has been saved successfully.
 */
internal fun Item.widgetPhotos(context: Context): List<WidgetPhoto> {
    val album = photoAlbum(context)
    val files = album?.listFiles().orEmpty().filter {
        it.isFile && (it.extension == "webp" || it.extension == "png")
    }.sortedBy { it.name }
    if (files.isNotEmpty()) {
        val cropsFile = File(album, CROPS)
        val crops = if (cropsFile.isFile && cropsFile.length() in 1L..262_144L) {
            runCatching { decodePhotoCrops(cropsFile.readText(), files.size) }.getOrNull()
        } else null
        return files.mapIndexed { index, file ->
            WidgetPhoto(Uri.fromFile(file), crops?.getOrElse(index) { PhotoCrop() } ?: PhotoCrop())
        }
    }
    return listOfNotNull(
        File(photoDirectory(context), COVER).takeIf { it.isFile }?.let { WidgetPhoto(Uri.fromFile(it)) },
    )
}

internal fun widgetPhoto(context: Context, uri: Uri, limit: Int, forEncoding: Boolean = false): Bitmap {
    val source = if (uri.scheme == "file") ImageDecoder.createSource(File(requireNotNull(uri.path)))
        else ImageDecoder.createSource(context.contentResolver, uri)
    return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        if (forEncoding) decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val size = info.size
        val scale = limit.toFloat() / maxOf(size.width, size.height)
        if (scale < 1f) {
            decoder.setTargetSize((size.width * scale).roundToInt().coerceAtLeast(1),
                (size.height * scale).roundToInt().coerceAtLeast(1))
        }
    }
}

/** Decode while the picker grant is valid. Keep the previous album on
 * cancellation or an unreadable source, including a partial multi-select.
 */
internal suspend fun Item.saveWidgetPhotos(context: Context, entries: List<WidgetPhoto>): File = withContext(Dispatchers.IO) {
    val previous = widgetPhotos(context).mapTo(hashSetOf()) { it.uri }
    require(entries.isNotEmpty() && entries.all { it.uri.scheme == "content" || it.uri in previous })
    val folder = File(photoDirectory(context), UUID.randomUUID().toString())
    check(folder.mkdirs())
    try {
        val crops = ArrayList<PhotoCrop>(entries.size)
        for ((index, entry) in entries.withIndex()) {
            ensureActive()
            val name = index.toString().padStart(5, '0')
            crops += entry.crop.normalized()
            if (entry.uri in previous) {
                val retained = File(requireNotNull(entry.uri.path))
                retained.copyTo(File(folder, "$name.${retained.extension}"))
                continue
            }
            val bitmap = widgetPhoto(context, entry.uri, 2048, forEncoding = true)
            try {
                val file = File(folder, "$name.webp")
                file.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, 96, it)) }
            } finally {
                bitmap.recycle()
            }
        }
        File(folder, CROPS).writeText(encodePhotoCrops(crops))
        folder
    } catch (error: Throwable) {
        folder.deleteRecursively()
        throw error
    }
}

internal fun Intent.withAlbum(folder: File?, index: Int?) {
    if (folder != null) putExtra(ALBUM, folder.name)
    if (index != null) putExtra(INDEX, index)
}

@Composable
internal fun CroppedPhoto(
    bitmap: ImageBitmap,
    crop: PhotoCrop,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier.clipToBounds().let { base ->
            if (contentDescription != null) base.semantics { this.contentDescription = contentDescription } else base
        },
    ) {
        val bounds = crop.drawBounds(bitmap.width, bitmap.height, size.width, size.height)
        if (bounds.width <= 0f || bounds.height <= 0f) return@Canvas
        withTransform({
            translate(bounds.left, bounds.top)
            scale(bounds.width / bitmap.width, bounds.height / bitmap.height, pivot = Offset.Zero)
        }) {
            drawImage(bitmap, filterQuality = FilterQuality.High)
        }
    }
}

private data class LoadedPhoto(
    val uri: Uri,
    val crop: PhotoCrop,
    val limit: Int,
    val bitmap: ImageBitmap,
)

@Composable
internal fun WidgetPhotos(
    ui: Interactions, item: Item, sources: List<WidgetPhoto>, interval: Long,
    active: Boolean, modifier: Modifier, previewIndex: Int? = null,
) {
    val context = LocalContext.current
    if (sources.isEmpty()) return
    val key = item.profile to item.widgetId
    val slot = ui.geometry.slotBounds(item, false)
    val baseEdge = maxOf(slot.width, slot.height).roundToInt().coerceAtLeast(512)
    var selected by remember(key) { mutableStateOf<LoadedPhoto?>(null) }
    LaunchedEffect(key, sources, active, interval, previewIndex, item.intent, baseEdge) {
        val shown = ui.displayedPhotos[key]?.takeIf { it.first == item.intent }?.second
        var index = (previewIndex ?: shown ?: item.photoIndex).coerceIn(sources.indices)
        while (true) {
            val entry = sources[index]
            val decodeLimit = (baseEdge * entry.crop.normalized().scale).roundToInt().coerceIn(512, 2048)
            val current = selected
            if (current == null || current.uri != entry.uri || decodeLimit > current.limit) {
                val bitmap = withContext(Dispatchers.IO) {
                    runCatching { widgetPhoto(context, entry.uri, decodeLimit).asImageBitmap() }.getOrNull()
                }
                if (bitmap != null) selected = LoadedPhoto(entry.uri, entry.crop, decodeLimit, bitmap)
            } else if (current.crop != entry.crop) {
                selected = current.copy(crop = entry.crop)
            }
            if (previewIndex != null) break
            if (selected?.uri == entry.uri) ui.displayedPhotos[key] = item.intent to index
            if (!active || sources.size == 1) break
            delay(interval)
            index = (index + 1) % sources.size
        }
    }
    val current = selected ?: return
    val display = if (previewIndex != null) modifier else modifier.pressScale {
        val file = File(requireNotNull(current.uri.path))
        val content = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val request = Intent(Intent.ACTION_VIEW).setDataAndType(content, "image/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ui.openWidget(item, item.themePackage(), request)
    }
    Crossfade(
        targetState = current,
        modifier = display,
        animationSpec = tween(durationMillis = if (previewIndex != null) 120 else 360),
        label = "widgetPhoto",
    ) { photo ->
        CroppedPhoto(
            bitmap = photo.bitmap,
            crop = photo.crop,
            contentDescription = item.title,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
