package com.miui.home.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.model.Item
import com.miui.home.model.parsedIntent
import com.miui.home.widget.CroppedPhoto
import com.miui.home.widget.PhotoCrop
import com.miui.home.widget.SystemMamlWidget
import com.miui.home.widget.ThemeOption
import com.miui.home.widget.ThemeWidget
import com.miui.home.widget.Weather
import com.miui.home.widget.WeatherCard
import com.miui.home.widget.WidgetPhoto
import com.miui.home.widget.canUseNativeGalleryWidget
import com.miui.home.widget.currentWeather
import com.miui.home.widget.editsPhotos
import com.miui.home.widget.mamlLocalId
import com.miui.home.widget.movePhoto
import com.miui.home.widget.moveSelectedPhotoIndex
import com.miui.home.widget.photoIndex
import com.miui.home.widget.readVariables
import com.miui.home.widget.saveThemeChoices
import com.miui.home.widget.saveWidgetPhotos
import com.miui.home.widget.themePackage
import com.miui.home.widget.widgetPhoto
import com.miui.home.widget.widgetPhotos
import com.miui.home.widget.withAlbum
import java.time.LocalDateTime
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class EditablePhoto(
    val id: String,
    val uri: Uri,
    val crop: PhotoCrop = PhotoCrop(),
) {
    fun toWidgetPhoto() = WidgetPhoto(uri, crop.normalized())
}

private val EditablePhotoListSaver = listSaver<List<EditablePhoto>, Any>(
    save = { list ->
        buildList(list.size * 5) {
            for (entry in list) {
                add(entry.id)
                add(entry.uri.toString())
                add(entry.crop.scale)
                add(entry.crop.offsetX)
                add(entry.crop.offsetY)
            }
        }
    },
    restore = { flat ->
        buildList(flat.size / 5) {
            var i = 0
            while (i + 4 < flat.size) {
                val id = flat[i] as String
                val uri = Uri.parse(flat[i + 1] as String)
                val crop = PhotoCrop(
                    scale = flat[i + 2] as Float,
                    offsetX = flat[i + 3] as Float,
                    offsetY = flat[i + 4] as Float,
                ).normalized()
                add(EditablePhoto(id, uri, crop))
                i += 5
            }
        }
    },
)

@Composable
internal fun ThemeWidgetEditor(
    ui: Interactions, item: Item, fields: List<ThemeOption>, now: LocalDateTime, weather: Weather?,
) {
    val isWeather = item.isWeather()
    var values by remember(item, fields) { mutableStateOf(item.readVariables(fields)) }
    var previewRevision by remember { mutableIntStateOf(0) }
    val instance = item.profile to item.widgetId
    val isPhotoWidget = fields.any { it.editor?.editsPhotos == true }
    val nativeGallery by produceState<Boolean?>(if (isPhotoWidget) null else false, instance, isPhotoWidget) {
        value = if (isPhotoWidget) withContext(Dispatchers.IO) { item.canUseNativeGalleryWidget(ui.activity) } else false
    }
    val useNativeGallery = nativeGallery ?: return
    val local = isPhotoWidget && !useNativeGallery
    val available by produceState<List<WidgetPhoto>?>(if (local) ui.mamlHosts[item.id]?.photos else emptyList(), instance, local) {
        if (value == null) value = withContext(Dispatchers.IO) { item.widgetPhotos(ui.activity) }
    }
    val existing = available ?: return
    var photos by rememberSaveable(instance, stateSaver = EditablePhotoListSaver) {
        mutableStateOf(existing.map { EditablePhoto(UUID.randomUUID().toString(), it.uri, it.crop) })
    }
    var selected by rememberSaveable(instance) {
        val shown = ui.displayedPhotos[instance]?.takeIf { it.first == item.intent }?.second
        mutableIntStateOf((shown ?: item.photoIndex).coerceIn(0, photos.lastIndex.coerceAtLeast(0)))
    }
    val choosePhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { picked ->
        if (picked.isNotEmpty()) {
            val seen = photos.mapTo(hashSetOf()) { it.uri }
            val added = picked.filter(seen::add).map { uri ->
                EditablePhoto(UUID.randomUUID().toString(), uri)
            }
            if (added.isNotEmpty()) {
                val first = photos.size
                photos = photos + added
                selected = first
            } else {
                selected = photos.indexOfFirst { it.uri == picked.first() }.coerceAtLeast(0)
            }
        }
    }
    fun addPhotos() {
        val pick = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        runCatching { choosePhotos.launch(pick) }.onFailure { ui.home.toast(R.string.not_available) }
    }
    val chooseContent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // The provider updates its data by local ID and can return an empty intent.
        previewRevision++
        ui.mamlHosts[item.id]?.refresh()
    }
    var localId by rememberSaveable(item.widgetId) {
        mutableStateOf(item.parsedIntent()?.getStringExtra(LOCATION_KEY))
    }
    val chooseCity = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            localId = result.data?.getStringExtra("localId") ?: result.data?.data?.getQueryParameter("localId")
                ?: item.widgetId.toString()
        }
    }
    val previewWeather = if (isWeather && localId != null) currentWeather(localId) else weather
    val host = if (item.onDesktop) item else ui.launcherState.workspace.items.firstOrNull {
        it.id == item.cell.container
    } ?: item
    val rect = ui.geometry.slotBounds(host, false)
    val scale = maxOf(ui.geometry.density, rect.height / 260f)
    var shown by remember(item.id) { mutableStateOf(true) }
    val height = (ui.geometry.size.height / ui.geometry.density).dp
    GlassBottomSheet(
        show = shown,
        title = stringResource(R.string.edit_widget),
        insideMargin = DpSize(0.dp, 0.dp),
        backdrop = LocalPanelBackdrop.current,
        onDismissRequest = { shown = false },
        onDismissFinished = { if (ui.customize?.id == item.id) ui.customize = null },
        startAction = {
            Icon(MiuixIcons.Symbol.Back.toImageVector(), stringResource(R.string.cancel),
                Modifier.padding(start = 10.dp).size(44.dp).pressScale { shown = false }.padding(10.dp),
                tint = MiuixTheme.colorScheme.onSurface)
        },
    ) { padding ->
        Column(Modifier.fillMaxWidth().height((height * .95f - 72.dp).coerceAtLeast(168.dp))
            .padding(padding).navigationBarsPadding()) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
                val preview = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 16.dp)
                    .size((rect.width / scale).dp, (rect.height / scale).dp)
                if (isWeather) {
                    WeatherCard(previewWeather, preview)
                    Spacer(Modifier.height(22.dp))
                    PreferenceRow(stringResource(R.string.select_city)) {
                        val uri = Uri.parse("weather://details/edit").buildUpon()
                            .appendQueryParameter("localId", localId ?: item.widgetId.toString())
                            .appendQueryParameter("from", "home")
                            .appendQueryParameter("type", "${item.spanX}x${item.spanY}").build()
                        val request = Intent(Intent.ACTION_EDIT, uri).setPackage(item.themePackage() ?: "com.miui.weather2")
                        runCatching { chooseCity.launch(request) }.onFailure { ui.home.toast(R.string.not_available) }
                    }
                } else if (photos.isNotEmpty()) {
                    val activeIndex = selected.coerceIn(photos.indices)
                    val activePhoto = photos[activeIndex]
                    val previewShape = RoundedRectangle(24.dp)
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PhotoCropPreview(
                            photo = activePhoto,
                            title = item.title,
                            shape = previewShape,
                            modifier = Modifier.padding(top = 12.dp)
                                .size((rect.width / scale).dp, (rect.height / scale).dp),
                            onCropChange = { updated ->
                                photos = photos.map { entry ->
                                    if (entry.id == activePhoto.id) entry.copy(crop = updated) else entry
                                }
                            },
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.widget_photo_crop_hint),
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                            )
                            if (!activePhoto.crop.isDefault) {
                                Text(
                                    text = stringResource(R.string.widget_photo_reset_crop),
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.clip(ContinuousCapsule)
                                        .clickable {
                                            photos = photos.map { entry ->
                                                if (entry.id == activePhoto.id) entry.copy(crop = PhotoCrop()) else entry
                                            }
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    PhotoStrip(
                        photos = photos,
                        selected = activeIndex,
                        add = ::addPhotos,
                        choose = { selected = it },
                        move = { from, to ->
                            photos = photos.movePhoto(from, to)
                            selected = moveSelectedPhotoIndex(selected, from, to)
                        },
                        remove = { index ->
                            photos = photos.filterIndexed { i, _ -> i != index }
                            selected = when {
                                index < selected -> selected - 1
                                else -> selected.coerceAtMost(photos.lastIndex.coerceAtLeast(0))
                            }
                        },
                    )
                } else key(previewRevision) {
                    SystemMamlWidget(ui, item, preview, values) { surface, loading ->
                        ThemeWidget(ui, item, now, weather, surface, values, loading)
                    }
                }
                val actions = fields.filter {
                    it.choices.isNotEmpty() || it.editor != null && !isWeather && (!it.editor.editsPhotos || photos.isEmpty())
                }
                if (actions.isNotEmpty()) PreferencesGroup {
                    for (field in actions) {
                        val editor = field.editor
                        if (editor != null) {
                            PreferenceRow(field.title) {
                                if (editor.editsPhotos && local) {
                                    addPhotos()
                                    return@PreferenceRow
                                }
                                val request = Intent(editor.action)
                                val provider = editor.provider?.takeIf { it.isNotEmpty() } ?: item.themePackage()
                                if (provider != null) {
                                    if (editor.activity.isNullOrEmpty()) request.setPackage(provider)
                                    else request.setClassName(provider, editor.activity)
                                }
                                editor.uri?.let { uri ->
                                    val data = if (uri.endsWith("localId=", ignoreCase = true)) uri + item.mamlLocalId else uri
                                    request.data = Uri.parse(data)
                                }
                                request.putExtra("appWidgetId", item.widgetId)
                                request.putExtra("isLargeScreenMode", ui.activity.assistant.overlap ||
                                    ui.activity.resources.configuration.smallestScreenWidthDp >= 600)
                                request.putExtra("openSource", "home")
                                runCatching { chooseContent.launch(request) }
                                    .onFailure {
                                        if (editor.editsPhotos) addPhotos()
                                        else ui.home.toast(R.string.not_available)
                                    }
                            }
                        } else {
                            val index = field.choices.indexOfFirst { it.first == values[field.name] }
                            GlassDropdownPreference(
                                backdrop = LocalPanelBackdrop.current,
                                title = field.title,
                                items = field.choices.map { it.second },
                                selectedIndex = index.coerceAtLeast(0),
                                onSelectedIndexChange = { values = values + (field.name to field.choices[it].first) },
                            )
                        }
                    }
                }
                for (field in fields) {
                    if (field.editor != null || field.choices.isNotEmpty()) continue
                    Text(field.title, fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantActions)
                    if (field.colors.isNotEmpty()) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (color in field.colors) {
                                val selected = color == (values[field.name] ?: field.colors.first())
                                val ring = if (selected) MiuixTheme.colorScheme.primary else Color.Transparent
                                Box(Modifier.size(40.dp).selectable(selected, role = Role.RadioButton) {
                                    values = values + (field.name to color)
                                }.semantics { contentDescription = color }
                                    .border(2.dp, ring, ContinuousCapsule).padding(5.dp)
                                    .background(Color(android.graphics.Color.parseColor(color)), ContinuousCapsule)
                                    .border(.5.dp, Color.Black.copy(.1f), ContinuousCapsule))
                            }
                        }
                    } else PreferencesGroup {
                        val flags = values[field.name]?.takeIf { it.length == field.switches.size }
                            ?: "1".padEnd(field.switches.size, '0')
                        field.switches.forEachIndexed { index, label ->
                            ToggleRow(label, flags[index] == '1') { enabled ->
                                val updated = flags.replaceRange(index, index + 1, if (enabled) "1" else "0")
                                values = values + (field.name to updated)
                            }
                        }
                    }
                }
            }
            TextButton(
                text = stringResource(R.string.apply),
                onClick = {
                    val edited = photos.map { it.toWidgetPhoto() }
                    val index = selected.takeIf { photos.isNotEmpty() }
                    ui.saveTheme(item, fields, values, localId, if (edited == existing) emptyList() else edited, index)
                    shown = false
                },
                modifier = Modifier.padding(horizontal = 26.dp, vertical = 13.dp).fillMaxWidth(),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

internal const val LOCATION_KEY = "open_home.config.customEditLocalId"

@Composable
private fun PhotoCropPreview(
    photo: EditablePhoto,
    title: String,
    shape: androidx.compose.ui.graphics.Shape,
    modifier: Modifier,
    onCropChange: (PhotoCrop) -> Unit,
) {
    val context = LocalContext.current
    var loaded by remember { mutableStateOf<Pair<Uri, ImageBitmap>?>(null) }
    var lastCrop by remember { mutableStateOf(photo.crop) }
    LaunchedEffect(photo.uri) {
        if (loaded?.first == photo.uri) return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            runCatching { widgetPhoto(context, photo.uri, 2048).asImageBitmap() }.getOrNull()
        }
        if (decoded != null) {
            loaded = photo.uri to decoded
            lastCrop = photo.crop
        } else {
            loaded = null
            lastCrop = photo.crop
        }
    }
    LaunchedEffect(photo.uri, photo.crop) {
        if (loaded?.first == photo.uri) lastCrop = photo.crop
    }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var adjusting by remember { mutableStateOf(false) }
    val gridAlpha by animateFloatAsState(
        targetValue = if (adjusting) 1f else 0f,
        animationSpec = tween(durationMillis = if (adjusting) 90 else 220),
        label = "cropGrid",
    )
    val latestPhoto = rememberUpdatedState(photo)
    val latestBitmap = rememberUpdatedState(loaded?.takeIf { it.first == photo.uri }?.second)
    val latestCallback = rememberUpdatedState(onCropChange)
    var lastTapTime by remember(photo.id) { mutableLongStateOf(0L) }
    var lastTapPos by remember(photo.id) { mutableStateOf(Offset.Zero) }

    Box(
        modifier
            .clip(shape)
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .onSizeChanged { viewport = it }
            .pointerInput(photo.id) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downPos = down.position
                    val downTime = down.uptimeMillis
                    var moved = false
                    var cancelled = false
                    var multiTouch = false
                    val slop = viewConfiguration.touchSlop
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                if (event.changes.none { it.changedToUp() }) cancelled = true
                                break
                            }
                            if (pressed.size > 1) multiTouch = true
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = true)
                            if (!moved) {
                                val dist = (pressed.first().position - downPos).getDistance()
                                if (multiTouch || abs(zoom - 1f) > 0.01f || dist > slop * 0.5f) {
                                    moved = true
                                    adjusting = true
                                }
                            }
                            if (moved && centroid != Offset.Unspecified) {
                                val image = latestBitmap.value
                                val vw = viewport.width.toFloat()
                                val vh = viewport.height.toFloat()
                                if (image != null && vw > 0f && vh > 0f) {
                                    val updated = latestPhoto.value.crop.transform(
                                        imageWidth = image.width,
                                        imageHeight = image.height,
                                        viewWidth = vw,
                                        viewHeight = vh,
                                        zoomChange = zoom,
                                        panX = pan.x,
                                        panY = pan.y,
                                        centroidX = centroid.x,
                                        centroidY = centroid.y,
                                    )
                                    latestCallback.value(updated)
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    } finally {
                        if (moved) adjusting = false
                    }
                    if (!moved && !cancelled) {
                        val now = SystemClock.uptimeMillis()
                        if (now - downTime > viewConfiguration.longPressTimeoutMillis) return@awaitEachGesture
                        if (now - lastTapTime <= 300L && (downPos - lastTapPos).getDistance() < slop * 3f) {
                            lastTapTime = 0L
                            val current = latestPhoto.value.crop
                            val image = latestBitmap.value
                            val vw = viewport.width.toFloat()
                            val vh = viewport.height.toFloat()
                            val next = if (!current.isDefault || image == null || vw <= 0f || vh <= 0f) {
                                PhotoCrop()
                            } else {
                                current.transform(
                                    imageWidth = image.width,
                                    imageHeight = image.height,
                                    viewWidth = vw,
                                    viewHeight = vh,
                                    zoomChange = 2f,
                                    panX = 0f,
                                    panY = 0f,
                                    centroidX = downPos.x,
                                    centroidY = downPos.y,
                                )
                            }
                            latestCallback.value(next)
                        } else {
                            lastTapTime = now
                            lastTapPos = downPos
                        }
                    }
                }
            },
    ) {
        val displayed = loaded
        if (displayed != null) {
            val crop = if (displayed.first == photo.uri) photo.crop else lastCrop
            CroppedPhoto(
                bitmap = displayed.second,
                crop = crop,
                contentDescription = title,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (gridAlpha > 0.01f) {
            Canvas(Modifier.fillMaxSize()) {
                val shadow = Color.Black.copy(alpha = 0.28f * gridAlpha)
                val line = Color.White.copy(alpha = 0.65f * gridAlpha)
                val shadowWidth = 1.75.dp.toPx()
                val strokeWidth = 0.85.dp.toPx()
                for (step in 1..2) {
                    val x = size.width * step / 3f
                    val y = size.height * step / 3f
                    drawLine(shadow, Offset(x, 0f), Offset(x, size.height), strokeWidth = shadowWidth)
                    drawLine(line, Offset(x, 0f), Offset(x, size.height), strokeWidth = strokeWidth)
                    drawLine(shadow, Offset(0f, y), Offset(size.width, y), strokeWidth = shadowWidth)
                    drawLine(line, Offset(0f, y), Offset(size.width, y), strokeWidth = strokeWidth)
                }
            }
            Box(Modifier.fillMaxSize().border(1.5.dp, Color.White.copy(alpha = 0.85f * gridAlpha), shape))
        }
    }
}

@Composable
private fun PhotoStrip(
    photos: List<EditablePhoto>,
    selected: Int,
    add: () -> Unit,
    choose: (Int) -> Unit,
    move: (Int, Int) -> Unit,
    remove: (Int) -> Unit,
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val state = rememberLazyListState()
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    var dragPointerX by remember { mutableFloatStateOf(0f) }
    var rowWidthPx by remember { mutableIntStateOf(0) }
    val latestPhotos = rememberUpdatedState(photos)
    val latestChoose = rememberUpdatedState(choose)
    val latestMove = rememberUpdatedState(move)
    val stepPx = with(density) { (68.dp + 7.dp).toPx() }
    val edgeZonePx = with(density) { 48.dp.toPx() }
    val dir = if (rtl) -1f else 1f

    fun applySwaps(id: String) {
        val list = latestPhotos.value
        var currentIndex = list.indexOfFirst { it.id == id }
        if (currentIndex < 0) return
        var logical = dragOffsetX * dir
        while (logical > stepPx * 0.5f && currentIndex < list.lastIndex) {
            val firstIdx = state.firstVisibleItemIndex
            val firstOff = state.firstVisibleItemScrollOffset
            latestMove.value(currentIndex, currentIndex + 1)
            state.requestScrollToItem(firstIdx, firstOff)
            currentIndex++
            logical -= stepPx
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        while (logical < -stepPx * 0.5f && currentIndex > 0) {
            val firstIdx = state.firstVisibleItemIndex
            val firstOff = state.firstVisibleItemScrollOffset
            latestMove.value(currentIndex, currentIndex - 1)
            state.requestScrollToItem(firstIdx, firstOff)
            currentIndex--
            logical += stepPx
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        val minLogical = if (currentIndex == 0) -stepPx * 0.25f else Float.NEGATIVE_INFINITY
        val maxLogical = if (currentIndex == list.lastIndex) stepPx * 0.25f else Float.POSITIVE_INFINITY
        dragOffsetX = logical.coerceIn(minLogical, maxLogical) * dir
    }

    LaunchedEffect(draggingId) {
        val activeId = draggingId ?: return@LaunchedEffect
        while (isActive && draggingId == activeId) {
            val width = rowWidthPx.toFloat()
            val px = dragPointerX
            val speed = when {
                width <= 0f -> 0f
                px < edgeZonePx -> -((edgeZonePx - px) / edgeZonePx) * 18f * density.density
                px > width - edgeZonePx -> ((px - (width - edgeZonePx)) / edgeZonePx) * 18f * density.density
                else -> 0f
            }
            if (speed != 0f) {
                val consumed = state.scrollBy(speed * dir)
                if (consumed != 0f) {
                    dragOffsetX += consumed * dir
                    applySwaps(activeId)
                }
            }
            delay(16L)
        }
    }

    LaunchedEffect(selected, photos.size, draggingId) {
        if (draggingId != null) return@LaunchedEffect
        val target = selected + 1
        val layout = state.layoutInfo
        val tile = layout.visibleItemsInfo.firstOrNull { it.index == target }
        if (tile == null || tile.offset < 0 || tile.offset + tile.size > layout.viewportEndOffset) {
            state.animateScrollToItem(maxOf(0, target - 2))
        }
    }
    val shape = RoundedRectangle(14.dp)
    LazyRow(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { rowWidthPx = it.width }
            .pointerInput(rtl) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { start ->
                        if (latestPhotos.value.size <= 1) return@detectDragGesturesAfterLongPress
                        val layout = state.layoutInfo
                        val logicalX = if (rtl) (rowWidthPx - start.x) else start.x
                        val contentX = logicalX - layout.beforeContentPadding
                        val hit = layout.visibleItemsInfo.firstOrNull { info ->
                            info.index > 0 && contentX >= info.offset && contentX <= info.offset + info.size
                        } ?: return@detectDragGesturesAfterLongPress
                        val photoIndex = hit.index - 1
                        val entry = latestPhotos.value.getOrNull(photoIndex) ?: return@detectDragGesturesAfterLongPress
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        latestChoose.value(photoIndex)
                        draggingId = entry.id
                        dragOffsetX = 0f
                        dragPointerX = start.x
                    },
                    onDrag = { change, dragAmount ->
                        val activeId = draggingId ?: return@detectDragGesturesAfterLongPress
                        change.consume()
                        dragPointerX = change.position.x
                        dragOffsetX += dragAmount.x
                        applySwaps(activeId)
                    },
                    onDragEnd = {
                        draggingId = null
                        dragOffsetX = 0f
                    },
                    onDragCancel = {
                        draggingId = null
                        dragOffsetX = 0f
                    },
                )
            },
        state = state,
        userScrollEnabled = draggingId == null,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item(key = "add_photo_button") {
            Box(Modifier.size(58.dp).clip(shape).background(MiuixTheme.colorScheme.surfaceContainer)
                .clickable(onClick = add), contentAlignment = Alignment.Center) {
                Icon(MiuixIcons.Symbol.Add.toImageVector(), stringResource(R.string.widget_add_photo),
                    Modifier.size(25.dp), tint = MiuixTheme.colorScheme.onSurface)
            }
        }
        itemsIndexed(photos, key = { _, entry -> entry.id }) { index, entry ->
            val photo by produceState<ImageBitmap?>(null, entry.uri) {
                value = withContext(Dispatchers.IO) {
                    runCatching { widgetPhoto(context, entry.uri, 320).asImageBitmap() }.getOrNull()
                }
            }
            val active = index == selected
            val isDragging = draggingId == entry.id
            val scale by animateFloatAsState(
                targetValue = if (isDragging) 1.08f else 1f,
                animationSpec = tween(140),
                label = "thumbScale",
            )
            val label = stringResource(R.string.widget_photo_position, index + 1, photos.size)
            val border = if (active) MiuixTheme.colorScheme.primary else Color.Transparent
            Box(
                Modifier
                    .then(if (isDragging) Modifier else Modifier.animateItem())
                    .zIndex(if (isDragging) 10f else 0f)
                    .graphicsLayer {
                        translationX = if (isDragging) dragOffsetX else 0f
                        scaleX = scale
                        scaleY = scale
                    }
                    .size(68.dp),
            ) {
                Box(Modifier.fillMaxSize().selectable(active, role = Role.RadioButton) { choose(index) }
                    .semantics { contentDescription = label }
                    .border(2.5.dp, border, RoundedRectangle(17.dp)).padding(5.dp).clip(shape)
                    .background(MiuixTheme.colorScheme.surfaceContainer)) {
                    photo?.let {
                        CroppedPhoto(
                            bitmap = it,
                            crop = entry.crop,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                if (photos.size > 1 && !isDragging) {
                    Box(Modifier.align(Alignment.TopEnd).offset(5.dp, (-5).dp).size(30.dp)
                        .clickable(interactionSource = null, indication = null) { remove(index) },
                        contentAlignment = Alignment.Center) {
                        Icon(MiuixIcons.Symbol.Close1.toImageVector(), stringResource(R.string.stack_remove_member, label),
                            Modifier.size(18.dp).background(Color.Black.copy(.64f), ContinuousCapsule).padding(4.dp),
                            tint = Color.White)
                    }
                }
            }
        }
    }
}

private fun Interactions.saveTheme(
    item: Item, fields: List<ThemeOption>, changes: Map<String, String>, location: String?,
    photos: List<WidgetPhoto>, selected: Int?,
) {
    val app = home
    val mode = launcherState.mode
    app.scope.launch {
        var album: java.io.File? = null
        try {
            if (photos.isNotEmpty()) album = item.saveWidgetPhotos(app, photos)
            app.change { state ->
                check(!state.locked && state.mode == mode)
                val layout = state.workspace
                val original = layout.items.first {
                    it.id == item.id && it.widgetId == item.widgetId && it.profile == item.profile
                }
                check(original.intent == item.intent)
                val intent = requireNotNull(original.parsedIntent())
                if (item.isWeather() && location != null) intent.putExtra(LOCATION_KEY, location)
                for (field in fields) changes[field.name]?.let { intent.putExtra(field.key, it) }
                intent.withAlbum(album, selected)
                val updated = original.copy(intent = intent.toUri(Intent.URI_INTENT_SCHEME))
                state.copy(workspace = layout.copy(items = layout.items.map { if (it === original) updated else it }))
            }
        } catch (error: Exception) {
            album?.deleteRecursively()
            app.toast(R.string.save_failed)
            return@launch
        }
        if (selected != null) withContext(Dispatchers.Main.immediate) {
            val current = app.state.value?.workspace?.items?.firstOrNull {
                it.id == item.id && it.widgetId == item.widgetId && it.profile == item.profile
            }
            if (current != null) displayedPhotos[item.profile to item.widgetId] = current.intent to current.photoIndex
        }
        val selections = fields.filter { it.choices.isNotEmpty() }.mapNotNull { field ->
            changes[field.name]?.let { field.name to it }
        }.toMap()
        runCatching { item.saveThemeChoices(app, selections) }
            .onFailure { android.util.Log.w("HomeWidgets", "Cannot persist widget choices", it) }
    }
}
