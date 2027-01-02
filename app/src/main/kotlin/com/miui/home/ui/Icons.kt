package com.miui.home.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RuntimeShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import com.kyant.capsule.ContinuousCapsule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.launcher.badgeKey
import com.miui.home.launcher.ToggleImage
import com.miui.home.launcher.toggleId
import com.miui.home.home
import com.miui.home.model.AppEntry
import com.miui.home.launcher.folderTitle
import androidx.compose.ui.platform.LocalResources
import com.miui.home.model.PredictionKey
import com.miui.home.model.folderPreviewOrder
import com.miui.home.model.predicts
import com.miui.home.model.packageName
import com.miui.home.model.Catalog
import com.miui.home.model.FolderStyle
import com.miui.home.model.Gadget
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import com.miui.home.model.ThemeIcons
import com.miui.home.widget.currentTime
import com.miui.home.model.parsedIntent
import com.miui.home.model.secondPackage
import com.miui.home.model.horizontalSplit
import com.miui.home.model.toIconBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Flashlight
import top.yukonga.miuix.kmp.symbol.Symbol

@Composable
fun itemTitle(item: Item, entry: AppEntry? = null): String {
    return when {
        item.isFolder -> LocalResources.current.folderTitle(item.title)
        item.isStack -> stringResource(R.string.widget_stack)
        item.isClock() -> stringResource(R.string.clock)
        item.gadget == Gadget.Clear -> stringResource(R.string.gadget_clear)
        item.gadget == Gadget.PowerClear -> stringResource(R.string.gadget_power_clear)
        item.gadget?.searchBar == true -> stringResource(R.string.search)
        item.type == ItemType.SERVICE_DELIVERY -> stringResource(R.string.xiaoai_suggestions)
        item.isWeather() -> stringResource(R.string.weather)
        item.isWidget -> remember(item) {
            item.parsedIntent()?.getStringExtra("appName") ?: item.label?.takeIf(String::isNotBlank)
                ?: item.title.takeIf(String::isNotBlank)
        } ?: stringResource(R.string.widget)
        item.label?.isNotBlank() == true -> item.label
        (item.type == ItemType.SHORTCUT || item.type == ItemType.DEEP_SHORTCUT) && item.title.isNotBlank() -> item.title
        entry != null -> entry.title
        else -> item.title
    }
}

fun Item.isClock() = gadget?.clockSize != null || isSyncClock

fun Item.isWeather() = type == ItemType.WEATHER ||
    (type == ItemType.MAML && (intent?.contains("maml_weather_2x2_new") == true ||
        attributes["product_id"] == WEATHER_PRODUCT))

// Updated Theme Market releases retain the product ID but replace the factory file URI.
private const val WEATHER_PRODUCT = "b8006e83-c497-4642-9815-f674b82842b0"

@Composable
fun IconLabel(
    text: String,
    size: Float,
    modifier: Modifier = Modifier,
    color: Color = LocalHomeInk.current,
    newInstall: Boolean = false,
    shadow: Boolean = true,
) {
    val font = with(LocalDensity.current) { size.toSp() }
    val style = TextStyle(shadow = if (shadow && color == Color.White) Shadow(Color(0x66000000),
        androidx.compose.ui.geometry.Offset(0f, 1f), 4f) else null)
    if (newInstall) {
        Row(modifier.wrapContentWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(4.5.dp).background(Color(0xFF35B4FE), ContinuousCapsule))
            Spacer(Modifier.width(3.dp))
            Text(text, modifier = Modifier.weight(1f, fill = false), fontSize = font, lineHeight = font * 1.3f,
                color = color, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
            Spacer(Modifier.width(7.5.dp))
        }
    } else {
        Text(text, modifier = modifier, fontSize = font, lineHeight = font * 1.3f,
            textAlign = TextAlign.Center, color = color, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
    }
}

@Composable
fun AppIcon(
    entry: AppEntry?,
    size: Dp,
    modifier: Modifier = Modifier,
    item: Item? = null,
    badge: Int = 0,
    progress: Int? = null,
    dynamic: Boolean = true,
    badgeAlpha: (() -> Float)? = null,
    highlight: Boolean = item != null,
) {
    val context = LocalContext.current
    val assets = context.home.apps
    if (item?.type == ItemType.PIN_APP) {
        PhonePinIcon(item, size, modifier)
        return
    }
    val toggle = if (item?.type == ItemType.SHORTCUT) remember(item.intent) { item.toggleId() } else null
    if (toggle != null && item != null) {
        val toggles = context.home.toggles
        val revision by toggles.revision.collectAsStateWithLifecycle()
        val icon by produceState<ToggleImage?>(null, toggle, revision) {
            value = withContext(Dispatchers.IO) { toggles.image(toggle) }
        }
        val current = icon
        Box(modifier.size(size).clip(RoundedRectangle(size * .255f)), contentAlignment = Alignment.Center) {
            if (current?.themed != true) {
                Illustration("toggle_bg.webp", Modifier.fillMaxSize()) {
                    Spacer(Modifier.fillMaxSize().background(Color(0xFFF2F2F7)))
                }
            }
            if (current != null) {
                val scale = if (current.themed) 1f else .65f
                Image(remember(current) { current.bitmap.asImageBitmap() }, null, Modifier.size(size * scale))
            } else if (toggle == 11) {
                Symbol(MiuixIcons.Symbol.Flashlight, null, Modifier.size(size * .61f), tint = Color.Black)
            } else Text(item.title.take(1), color = Color.Black)
        }
        return
    }
    if (item != null && entry != null && remember(item.intent) { item.secondPackage() != null }) {
        val catalog by context.home.catalog.collectAsStateWithLifecycle()
        val paired = remember(catalog, item.intent) { catalog.pairedWith(item) }
        if (paired != null) {
            val dark = androidx.compose.foundation.isSystemInDarkTheme()
            val background = if (dark) "pair_icon_bg_dark.svg" else "pair_icon_bg_light.svg"
            val horizontal = remember(item.intent) { item.horizontalSplit() != false }
            Box(modifier.size(size).clip(RoundedRectangle(size * (16f / 60))), contentAlignment = Alignment.Center) {
                Illustration(background, Modifier.fillMaxSize().graphicsLayer {
                    rotationZ = if (horizontal) 0f else 90f
                    scaleX = 1.1f
                    scaleY = 1.1f
                }, 252) {
                    Spacer(Modifier.fillMaxSize().background(if (dark) Color(0xFF373739) else Color.White))
                }
                val distance = size / 4
                val dx = if (horizontal) distance else 0.dp
                val dy = if (horizontal) 0.dp else distance
                AppIcon(entry, size * .38f, Modifier.offset(-dx, -dy))
                AppIcon(paired, size * .38f, Modifier.offset(dx, dy))
            }
            return
        }
    }
    val now = if (!dynamic) null else when (entry?.packageName) {
        "com.android.calendar", "com.android.deskclock", "com.xiaomi.calendar", "com.miui.weather2" -> currentTime()
        else -> remember { java.time.LocalDateTime.now() }
    }
    val minute = ThemeIcons.timeKey(entry?.packageName.orEmpty(), now)
    val large = item?.takeIf { it.isLargeIcon }
    val artwork = if (large != null && entry != null) {
        val state by context.home.state.collectAsStateWithLifecycle()
        val mode = state?.mode ?: "desktop"
        val shape = "${large.spanX}x${large.spanY}"
        val revision by ThemeIcons.largeIconRevision.collectAsStateWithLifecycle()
        val loaded by produceState<ThemeIcons.LargeArtwork?>(null, entry, mode, shape, revision, large.attributes["product_id"]) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    ThemeIcons.largeIcon(context, entry, mode, shape)?.let { art ->
                        if (entry.isDualApp) art.copy(image = assets.badgeIcon(art.image, entry.user)) else art
                    }
                }.getOrNull()
            }
        }
        loaded
    } else null
    val market = entry?.let { assets.marketIcons.lookup(it.packageName) }
    val background = assets.iconBackground
    val cached = remember(entry, item?.icon, minute, large, market, background) {
        if (entry != null && item?.icon == null && large == null) assets.cachedIcon(entry, now) else null
    }
    val bitmap = artwork?.image ?: cached ?: produceState<Bitmap?>(null, entry, item?.icon, item?.intent, minute, market, background) {
        val bytes = item?.icon?.takeUnless { entry?.isDualApp == true && item.type == ItemType.APP }
        value = when {
            bytes != null && bytes.isNotEmpty() -> withContext(Dispatchers.IO) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
            entry != null -> assets.icon(entry, now)
            item?.intent != null -> withContext(Dispatchers.IO) {
                runCatching {
                    val component = item.parsedIntent()?.component ?: return@runCatching null
                    val cache = context.createDeviceProtectedStorageContext().cacheDir
                    val restored = java.io.File(cache, "restore_icons/${component.packageName}.png")
                    if (restored.isFile && restored.parentFile?.canonicalFile == java.io.File(cache, "restore_icons").canonicalFile) {
                        BitmapFactory.decodeFile(restored.path)?.let { return@runCatching it }
                    }
                    context.packageManager.getActivityIcon(component).toIconBitmap()
                }.getOrNull()
            }
            else -> null
        }
    }.value
    val corner = if (large == null) size * ICON_BLOOM_RADIUS else workspaceRadius(large, size, size)
    val shape = remember(corner) { RoundedRectangle(corner) }
    Box(modifier.size(size)) {
        val image = bitmap
        when {
            artwork != null && !artwork.masked -> Image(
                artwork.image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.FillBounds,
            )
            image != null -> {
                val bloom = highlight && LocalWorkspaceMaterial.current.glass
                // Retain the full-size lit face, leaving badges and press effects live.
                // Miniatures already share a folder layer and should not allocate one each.
                val retain = bloom && item != null && (item.onDesktop || item.inDock)
                val artworkFace = if (retain) Modifier.fillMaxSize().graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                } else Modifier.fillMaxSize()
                IconImage(image, corner, artworkFace, bloom)
            }
            else -> Box(
                Modifier.fillMaxSize().background(Color.White.copy(alpha = .42f), shape),
                contentAlignment = Alignment.Center
            ) {
                val first = entry?.title?.firstOrNull() ?: item?.title?.firstOrNull()
                if (first != null) Text(
                    first.toString(), color = LocalHomeInk.current,
                    fontSize = with(LocalDensity.current) { (size * .42f).toSp() }
                )
            }
        }
        if (progress != null && progress in 0..99) {
            val displayed by animateFloatAsState(progress / 100f, tween(550, easing = LinearEasing), label = "Installation progress")
            val shader = remember { RuntimeShader(DOWNLOAD_PROGRESS) }
            val overlay = remember(shader) { ShaderBrush(shader) }
            Canvas(Modifier.fillMaxSize().clip(shape)) {
                shader.setFloatUniform("size", this.size.width, this.size.height)
                shader.setFloatUniform("progress", displayed)
                drawRect(overlay)
            }
        }
        if (badge > 0) {
            val motion = context.home.transitions.motion
            val covered by remember(motion, entry, item?.id) {
                derivedStateOf { item != null && motion.coversIcon(entry?.packageName, item.id) }
            }
            val scale by animateFloatAsState(
                if (covered) 0f else 1f,
                if (covered) snap() else tween(350, easing = messageEasing),
                label = "Badge restore",
            )
            Badge(badge, size, Modifier.graphicsLayer {
                alpha = badgeAlpha?.invoke() ?: 1f
                scaleX = scale
                scaleY = scale
            })
        }
    }
}

private const val DOWNLOAD_PROGRESS = """
uniform float2 size;
uniform float progress;

half4 main(float2 pos) {
    float2 p = (pos - size * 0.5) / min(size.x, size.y);
    float distance = length(p);
    float angle = fract(atan(p.x, -p.y) / 6.2831853 + 1.0);
    float edge = 1.2 / size.x;
    float circle = 1.0 - smoothstep(.295 - edge, .295 + edge, abs(distance));
    float ring = 1.0 - smoothstep(.012, .012 + edge, abs(distance - .32));
    float pie = circle * (1.0 - smoothstep(progress - edge, progress + edge, angle));
    float coverage = max(pie, ring);
    return half4(half3(coverage), .44 + .56 * coverage);
}
"""

// ShortCutCommonMixin.updateIconMsgAnim drives the painter's center scale.
private val messageEasing = Easing { (.5 - .5 * kotlin.math.cos(kotlin.math.PI * it)).toFloat() }

@Composable
private fun BoxScope.Badge(
    count: Int,
    size: Dp,
    modifier: Modifier = Modifier,
    bubbleScale: Float? = null,
    overhangDp: Float = 6f,
) {
    val density = LocalDensity.current
    val unit = launcherDensity().density
    // MessageDecorationBox uses launcher units for the 20 dp minimum diameter
    // and overhang, proportional horizontal padding (0.3 * height), and 2 px vertical padding.
    val scale = bubbleScale ?: (size.value * density.density / (60f * unit)).coerceIn(.5f, 1f)
    val logical = (scale * unit / density.density).dp
    val pixel = (scale / density.density).dp
    val diameter = logical * 20
    val overhang = logical * overhangDp
    Box(Modifier.align(Alignment.TopEnd).offset(overhang, -overhang).then(modifier)
        .sizeIn(minWidth = diameter, minHeight = diameter)
        .background(colorResource(R.color.icon_notification_message_bg_color), ContinuousCapsule)
        .padding(horizontal = diameter * .3f, vertical = pixel * 2),
        contentAlignment = Alignment.Center,
    ) {
        val fontSize = with(density) { (logical * 12).toSp() }
        Text(if (count > 999) "999+" else count.toString(), color = Color.White,
            fontSize = fontSize, lineHeight = fontSize, fontWeight = FontWeight(350),
            maxLines = 1, style = TextStyle(
                platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
            ))
    }
}

/** Preview bounds in physical pixels, shared by drawing, hit testing and the folder flight. */
internal class FolderSlots(
    private val type: Int,
    width: Float,
    height: Float,
    private val count: Int,
    unit: Float = 1f,
    tablet: Boolean = false,
    iconSize: Float = minOf(width, height),
) {
    private val style = FolderStyle.from(type)
    val small = style == FolderStyle.Small
    private val columns = if (small && tablet) 4 else style.columns
    private val rows = if (small) columns else style.rows
    private val capacity = rows * columns
    private val side: Float
    private val smallSide: Float
    private val startX: Float
    private val startY: Float
    private val gapX: Float
    private val gapY: Float

    init {
        if (small) {
            // FolderConfigHandler uses the desktop icon for the inner gap
            // even when the editor draws a larger preview.
            val background = minOf(width, height)
            val content = background * .7417f
            val gap = if (tablet) 1.16f * unit else maxOf(iconSize * .0333f, 2f)
            gapX = gap.coerceAtMost(content / columns)
            gapY = gapX
            side = (content - gapX * (columns - 1)) / columns
            smallSide = side
            startX = (width - content) / 2f
            startY = (height - content) / 2f
        } else {
            // BigFolderCommonStrategy sizes the short axis first. A wide
            // folder expands its gaps to keep the same inset on both axes.
            val (edge, inner, merged) = when (style) {
                FolderStyle.Wide -> Triple(.056f, .05f, .0125f)
                FolderStyle.Tall -> Triple(.08f, .025f, .029f)
                FolderStyle.Large -> Triple(.088f, .075f, .025f)
                FolderStyle.Dense -> Triple(.0625f, .044f, .022f)
                FolderStyle.Ten -> Triple(.058f, .028f, .007f)
                FolderStyle.Eighteen -> Triple(.035f, .0465f, .0055f)
                FolderStyle.TabletTen -> Triple(.049f, .033f, .007f)
                FolderStyle.TabletEighteen -> Triple(.04f, .054f, .005f)
                FolderStyle.Small -> error("Small folders have no merged slot")
            }
            val inset = maxOf(4 * unit, (if (columns == 1) height else width) * edge)
            val availableX = width - 2 * (if (columns == 1) maxOf(4 * unit, width * edge) else inset)
            val availableY = height - 2 * (if (rows == 1) 4 * unit else inset)
            val byWidth = (availableX - (columns - 1) * width * inner) / columns
            val gapBasis = if (columns >= 5 || columns == 1) height else width
            val byHeight = (availableY - (rows - 1) * gapBasis * inner) / rows
            side = minOf(byWidth, byHeight).coerceAtLeast(0f)
            smallSide = ((side - width * merged) / 2).coerceAtLeast(0f)
            startX = if (columns == 1) (width - side) / 2 else inset
            startY = if (rows == 1) (height - side) / 2 else inset
            gapX = if (columns > 1) (availableX - side * columns) / (columns - 1) else 0f
            gapY = if (rows > 1) (availableY - side * rows) / (rows - 1) else 0f
        }
    }
    val grouped = !small && count > capacity
    val visible = minOf(count, if (grouped) capacity + 3 else capacity)

    fun direct(index: Int) = !small && (index < capacity - 1 || count <= capacity)

    fun exposedCount(): Int = when {
        small -> 0
        grouped -> lastSlot.coerceAtLeast(0)
        else -> visible
    }

    fun foldZoneBounds(): Rect? {
        if (!grouped || lastSlot < 0) return null
        val origin = icon(lastSlot).topLeft
        return Rect(origin.x, origin.y, origin.x + groupSize, origin.y + groupSize)
    }

    // A 2x2 preview maps the lower-left position to the first cell
    // of the second row in the expanded grid.
    fun previewIndex(index: Int, gridColumns: Int): Int? {
        if (index < 0) return null
        if (type == ItemType.LARGE_FOLDER && count > 3) {
            if (index == gridColumns) return 2
            if (index == 2) return 3
            if (index > 2) return null
        }
        return index.takeIf { it < minOf(count, capacity) }
    }

    val groupSize get() = side
    val lastSlot get() = minOf(count, capacity) - 1

    fun icon(index: Int): Rect {
        val position = index.coerceAtMost(capacity - 1)
        var x = startX + (side + gapX) * (position % columns)
        var y = startY + (side + gapY) * (position / columns)
        val miniature = index >= capacity - 1 && grouped
        val size = if (miniature) smallSide else side
        if (miniature) {
            x += (side - size) * ((index - position) % 2)
            y += (side - size) * ((index - position) / 2)
        }
        return Rect(x, y, x + size, y + size)
    }
}

@Composable
internal fun folderPreview(folder: Item, children: List<Item>, catalog: Catalog, prediction: Boolean? = null): List<Item> {
    val app = LocalContext.current.home
    val state by app.state.collectAsStateWithLifecycle()
    if (folder.type == ItemType.FOLDER || !(prediction ?: (state?.predicts(folder) == true))) return children
    val ranks by app.folderPredictions.ranks.collectAsStateWithLifecycle()
    return remember(folder.id, children, ranks, catalog) {
        folderPreviewOrder(folder.id, children, ranks) { item ->
            item.packageName()?.let { PredictionKey(it, catalog.resolve(item)?.isDualApp == true) }
        }
    }
}

internal data class FolderBadges(
    val whole: Int = 0,
    val exposed: Map<Long, Int> = emptyMap(),
    val foldZone: Int = 0,
)

internal fun folderBadges(
    slots: FolderSlots,
    preview: List<Item>,
    children: List<Item>,
    badges: Map<String, Int>,
    perApp: Boolean = !slots.small,
    resolve: (Item) -> Pair<String, Long>?,
): FolderBadges {
    if (badges.isEmpty() || children.isEmpty()) return FolderBadges()
    fun sumUnique(items: Iterable<Item>): Int = items.mapNotNull(resolve)
        .distinct()
        .sumOf { (pkg, profile) -> badges[badgeKey(pkg, profile)]?.coerceAtMost(1000) ?: 0 }
    if (!perApp || slots.small) return FolderBadges(whole = sumUnique(children))
    val exposedCount = slots.exposedCount().coerceAtMost(preview.size)
    val exposedItems = preview.take(exposedCount)
    val exposedIds = exposedItems.mapTo(HashSet(exposedCount)) { it.id }
    val exposed = buildMap {
        for (item in exposedItems) {
            val (pkg, profile) = resolve(item) ?: continue
            val count = badges[badgeKey(pkg, profile)] ?: 0
            if (count > 0) put(item.id, count)
        }
    }
    val foldZone = if (slots.grouped) sumUnique(children.filter { it.id !in exposedIds }) else 0
    return FolderBadges(exposed = exposed, foldZone = foldZone)
}

internal fun folderBadges(
    slots: FolderSlots,
    preview: List<Item>,
    children: List<Item>,
    badges: Map<String, Int>,
    catalog: Catalog,
    perApp: Boolean = !slots.small,
): FolderBadges = folderBadges(slots, preview, children, badges, perApp) { item ->
    catalog.resolve(item)?.let { it.packageName to it.key.profile }
}

@Composable
fun FolderIcon(
    folder: Item,
    children: List<Item>,
    catalog: Catalog,
    width: Dp,
    height: Dp,
    metrics: Geometry,
    modifier: Modifier = Modifier,
    interaction: Interactions? = null,
    badges: Map<String, Int> = emptyMap(),
    prediction: Boolean? = null,
    onOpen: () -> Unit
) {
    val preview = folderPreview(folder, children, catalog, prediction)
    val density = LocalDensity.current.density
    val slots = remember(folder.type, width, height, children.size, density, metrics.unit, metrics.tablet, metrics.icon) {
        FolderSlots(folder.type, width.value * density, height.value * density, children.size,
            metrics.unit, metrics.tablet, metrics.icon)
    }
    if (interaction != null) {
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        DisposableEffect(interaction, folder.id, slots, preview, density, rtl) {
            val positions = buildMap {
                repeat(slots.visible) { index ->
                    val icon = slots.icon(index)
                    val side = icon.width.roundToInt()
                    val inset = icon.left.roundToInt()
                    val x = if (rtl) (width.value * density).roundToInt() - inset - side else inset
                    val y = icon.top.roundToInt()
                    put(preview[index].id, Rect(x.toFloat(), y.toFloat(), (x + side).toFloat(), (y + side).toFloat()))
                }
            }
            interaction.folderPreviews[folder.id] = positions
            onDispose { interaction.folderPreviews.remove(folder.id, positions) }
        }
    }
    val perAppBadges = !slots.small
    val folderBadges = remember(slots, preview, children, badges, catalog, perAppBadges) {
        folderBadges(slots, preview, children, badges, catalog, perApp = perAppBadges)
    }
    val touch = interaction?.launcherState?.iconTouch ?: com.miui.home.model.IconTouchConfig.Default
    val pressed = slots.small && !touch.disableFolderMask && interaction != null && interaction.isPressed(folder)
    Box(modifier.size(width, height)) {
        val editing = interaction?.editing == true
        val corner = workspaceRadius(folder, width, height)
        val radius = if (editing) animateDpAsState(corner, spring(.85f, 510f), label = "Folder radius").value
            else corner
        val folderContent: @Composable BoxScope.() -> Unit = {
            // Keep the glass live while repeated translations reuse the miniature artwork.
            Box(Modifier.fillMaxSize().graphicsLayer {
                if (slots.small) compositingStrategy = CompositingStrategy.Offscreen
            }) {
                repeat(slots.visible) { index ->
                    val goal = slots.icon(index)
                    val rect = if (editing) animateRectAsState(goal, spring(.85f, 510f), label = "Folder preview").value
                        else goal
                    val item = preview[index]
                    val entry = remember(item, catalog) { catalog.resolve(item) }
                    val direct = slots.direct(index) && interaction != null && !interaction.editing && interaction.folderId == null
                    val tint = if (direct && !touch.disableIconMask) {
                        val selected by remember(interaction, item.id) { derivedStateOf { interaction.pressedPreviewId == item.id } }
                        animateFloatAsState(if (selected) previewPressAlpha else 0f, previewPressSpring, label = "Preview press")
                    } else null
                    val position = Modifier.offset((rect.left / density).dp, (rect.top / density).dp).graphicsLayer {
                        alpha = if (interaction?.home?.transitions?.motion?.coversIcon(entry?.packageName, item.id) == true) 0f else 1f
                        val shade = tint?.value ?: 0f
                        colorFilter = when {
                            pressed -> shortcutPressMask
                            shade > 0f -> ColorFilter.tint(Color(0, 0, 0, (shade * 255).toInt()), BlendMode.SrcAtop)
                            else -> null
                        }
                    }
                    val action = if (direct) {
                        val title = itemTitle(item, entry)
                        val target = position.itemBounds(interaction, item)
                        target.clickable(interactionSource = null, indication = null) { interaction.open(item) }
                            .semantics { contentDescription = title }
                    } else position
                    AppIcon(entry, (rect.width / density).dp, action, item)
                }
            }
        }
        // The default 1x1 plate receives a separate overlay only without background blur.
        val shadePlate = pressed && !LocalWorkspaceMaterial.current.enabled
        val shape = RoundedRectangle(radius)
        WorkspaceGlass(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = onOpen),
            radius, shape, compactFolder = slots.small) {
            folderContent()
            if (shadePlate) Spacer(Modifier.matchParentSize().background(shortcutPressTint, shape))
        }
        if (folderBadges.whole > 0) {
            Badge(folderBadges.whole, minOf(60.dp, width, height))
        } else if (perAppBadges && !editing) {
            val bubbleScale = metrics.folderBadgeBubbleScale
            val exposedCount = slots.exposedCount().coerceAtMost(preview.size)
            for (index in 0 until exposedCount) {
                val item = preview[index]
                val count = folderBadges.exposed[item.id] ?: continue
                key(item.id) {
                    val rect = slots.icon(index)
                    val entry = remember(item, catalog) { catalog.resolve(item) }
                    val motion = interaction?.home?.transitions?.motion
                    val covered by remember(motion, entry, item.id) {
                        derivedStateOf { motion?.coversIcon(entry?.packageName, item.id) == true }
                    }
                    val badgeScale by animateFloatAsState(
                        if (covered) 0f else 1f,
                        if (covered) snap() else tween(350, easing = messageEasing),
                        label = "Folder icon badge restore",
                    )
                    Box(Modifier.offset((rect.left / density).dp, (rect.top / density).dp)
                        .size((rect.width / density).dp, (rect.height / density).dp)) {
                        Badge(
                            count = count,
                            size = (rect.width / density).dp,
                            modifier = Modifier.graphicsLayer {
                                scaleX = badgeScale
                                scaleY = badgeScale
                            },
                            bubbleScale = bubbleScale,
                            overhangDp = 2.5f,
                        )
                    }
                }
            }
            if (folderBadges.foldZone > 0) {
                slots.foldZoneBounds()?.let { foldRect ->
                    Box(Modifier.offset((foldRect.left / density).dp, (foldRect.top / density).dp)
                        .size((foldRect.width / density).dp, (foldRect.height / density).dp)) {
                        Badge(
                            count = folderBadges.foldZone,
                            size = (foldRect.width / density).dp,
                            bubbleScale = bubbleScale,
                            overhangDp = 2.5f,
                        )
                    }
                }
            }
        }
    }
}
