package com.miui.home.ui

import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.delay
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.shapes.RoundedRectangle
import com.miui.home.R
import com.miui.home.model.*
import com.miui.home.settings.MiuiHomeSettingActivity
import kotlin.math.abs
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Wallpaper
import top.yukonga.miuix.kmp.icon.symbol.Theme
import top.yukonga.miuix.kmp.icon.symbol.Widget
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
private fun ShakeToAlign(ui: Interactions) {
    if (!ui.editing || ui.inModal || ui.folderId != null || ui.draggingId != null ||
        ui.selected.isNotEmpty() || ui.launcherState.locked) return
    LifecycleResumeEffect(ui) {
        val manager = ui.activity.getSystemService(SensorManager::class.java)
        val sensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            private var x = Float.NaN
            private var last = 0L
            private var count = 0

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

            override fun onSensorChanged(event: SensorEvent) {
                val value = event.values[0]
                val delta = abs(value - x)
                x = value
                val time = event.timestamp / 1_000_000
                val interval = time - last
                if (interval > 900 || delta <= 5f && interval > 600) count = 0
                if (delta <= 5f || delta.isNaN() || count > 0 && interval !in 301..599) return
                last = time
                if (++count == 3) {
                    count = 0
                    val screen = ui.activePage
                    val rtl = ui.activity.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
                    ui.home.layout { it.alignScreen(screen, rtl) }
                    ui.haptic()
                }
            }
        }
        if (sensor != null) manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onPauseOrDispose { manager.unregisterListener(listener) }
    }
}

private fun editSpring(damping: Float, response: Float, durationScale: Float) =
    spring<Float>(damping, 39.47842f / (response * response * durationScale * durationScale), .0001f)

// Write the pose directly from the pointer stream. Only crossing the menu
// threshold changes composition. The spring takes over at the last drawn pose.
@Stable
internal class EditZoom {
    var scale by mutableFloatStateOf(1f)
        private set
    var shift by mutableFloatStateOf(0f)
        private set
    var shade by mutableFloatStateOf(0f)
        private set
    var followProgress by mutableFloatStateOf(0f)
        private set
    var preview by mutableStateOf(false)
        private set
    var releases by mutableIntStateOf(0)
        private set
    private var following = false
    private var startScale = 1f
    private var startShift = 0f
    private var startShade = 0f
    private var startProgress = 0f

    fun follow(pinch: Float, metrics: Geometry) {
        if (!following) {
            following = true
            startScale = scale
            startShift = shift
            startShade = shade
            startProgress = followProgress
        }
        preview = pinch <= metrics.editScale
        val depth = (1f - pinch) * .5f
        val progress = (depth / (1f - metrics.editScale)).coerceIn(0f, 1f)
        // A second pinch takes over the returning pose and converges on the
        // normal pinch curve without adding the previous gesture's travel twice.
        val carry = 1f - progress
        scale = 1f - depth + (startScale - 1f) * carry
        shift = (metrics.pinchPivotY - metrics.size.height * .5f) * depth + startShift * carry
        followProgress = progress + startProgress * carry
        shade = (2f * progress + startShade * carry).coerceAtMost(1f)
    }

    fun release() {
        if (!following) return
        following = false
        preview = false
        releases++
    }

    suspend fun settle(editing: Boolean, metrics: Geometry, durationScale: Float) {
        if (following) return
        val release = releases
        val fromScale = scale
        val fromShift = shift
        val fromShade = shade
        val fromFollow = followProgress
        val targetScale = if (editing) metrics.editScale else 1f
        val targetShift = if (editing) metrics.editShift else 0f
        val targetShade = if (editing) 1f else 0f
        if (scale == targetScale && shift == targetShift && shade == targetShade && fromFollow == 0f) return
        val motion = when {
            editing -> editSpring(.68f, .4f, durationScale)
            fromFollow > 0f -> editSpring(.9f, .3f, durationScale)
            else -> editSpring(1f, .35f, durationScale)
        }
        animate(0f, 1f, animationSpec = motion) { amount, _ ->
            if (following || releases != release) return@animate
            scale = fromScale + (targetScale - fromScale) * amount
            shift = fromShift + (targetShift - fromShift) * amount
            shade = (fromShade + (targetShade - fromShade) * amount).coerceIn(0f, 1f)
            followProgress = fromFollow * (1f - amount).coerceIn(0f, 1f)
        }
    }
}

// CameraLite uses a 120-degree horizontal field of view.
internal fun editProjection(width: Float, depth: Float): Float {
    val camera = width / (2f * kotlin.math.sqrt(3f))
    val distance = camera + depth
    return if (distance > 0f) (camera / distance).coerceAtMost(4f) else 0f
}

// EditModeGoogleAnim keeps Z and opacity independent when the pinch reverses.
@Composable
internal fun EditLayer(
    visible: Boolean, metrics: Geometry, durationScale: Float, dockZoom: EditZoom? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val dock = dockZoom != null
    val hiddenZ = if (dock) 30f else -150f
    val damping = when {
        dock && !visible -> .9f
        !dock && visible -> .8f
        else -> 1f
    }
    val response = when {
        dock && !visible -> .3f
        !dock && visible -> .5f
        else -> .35f
    }
    val alphaResponse = if (visible) response else if (dock) .15f else .18f
    val depth = animateFloatAsState(if (visible) 0f else 1f, editSpring(damping, response, durationScale),
        label = "Edit depth")
    val opacity = animateFloatAsState(if (visible) 1f else 0f, editSpring(damping, alphaResponse, durationScale),
        label = "Edit opacity")
    val drawing by remember(opacity) { derivedStateOf { opacity.value > .001f } }
    if (!visible && !drawing) return
    Box(Modifier.fillMaxSize().graphicsLayer {
        val follow = .3f * (dockZoom?.followProgress ?: 0f)
        scaleX = editProjection(size.width, hiddenZ * (follow + (1f - follow) * depth.value))
        scaleY = scaleX
        alpha = opacity.value.coerceIn(0f, 1f)
        val pivotX = if (dock) metrics.dockCenterX / size.width.coerceAtLeast(1f) else .5f
        transformOrigin = TransformOrigin(pivotX, .5f)
    }, content = content)
}

@Composable
fun EditControls(ui: Interactions, state: HomeState, catalog: Catalog, onPick: (Long) -> Unit) {
    ShakeToAlign(ui)
    val selected = ui.selected
    val moving = ui.draggingId
    val showPages = selected.isNotEmpty() || moving != null
    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 21.dp, vertical = 17.dp).height(36.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            val canGroup = selected.size >= 2 && moving == null && ui.folderId == null
            Box(Modifier.size(80.dp, 34.dp)) {
                val space = state.workspace
                val page = ui.activePage
                val spare = ui.showsSparePage && page == space.nextScreen
                if (selected.isEmpty() && moving == null && ui.folderId == null &&
                    (spare || space.canDeletePage(page))) {
                    EditAction(R.string.delete_empty_page, MiuixIcons.Symbol.Delete.toImageVector()) {
                        if (spare) {
                            ui.dismissedSparePage = true
                            onPick(space.screens.last())
                        } else {
                            ui.home.layout { it.deleteEmptyPage(page) }
                        }
                    }
                }
                if (canGroup) EditAction(R.string.new_folder, MiuixIcons.Symbol.Folder.toImageVector()) {
                    ui.home.layout { it.groupSelection(selected, page) }
                    ui.selected = emptySet()
                }
            }
            Box(Modifier.size(80.dp, 34.dp)) {
                val dragged = ui.drag
                if (selected.isNotEmpty() || dragged != null && !dragged.item.isFolder) {
                    val over = dragged != null && ui.overRemoveArea(dragged.center)
                    EditAction(R.string.remove, MiuixIcons.Symbol.Delete.toImageVector(), over) {
                        if (dragged == null) ui.remove(selected)
                    }
                }
            }
            Box(Modifier.size(80.dp, 34.dp).clip(ContinuousCapsule).background(Color(0xFF0089FF))
                .clickable { ui.homePressed() }, contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.done), color = Color.White, fontWeight = FontWeight.Medium, fontSize = 16.sp)
            }
        }
        Crossfade(showPages, Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            animationSpec = tween(206), label = "Desktop thumbnails") { thumbnails ->
            if (thumbnails) {
                Box(Modifier.fillMaxWidth().height(116.dp).padding(bottom = 14.dp), contentAlignment = Alignment.Center) {
                    EditThumbnails(ui, state, catalog, onPick)
                }
            } else EditEntries(ui)
        }
    }
}

@Composable
private fun EditAction(label: Int, icon: ImageVector, over: Boolean = false, action: () -> Unit) {
    val title = stringResource(label)
    WorkspaceGlass(Modifier.fillMaxSize().semantics { contentDescription = title }.pressScale(action),
        17.dp, ContinuousCapsule, editButtonGlass) {
        if (over) Spacer(Modifier.fillMaxSize().background(Color(0xFFE83739), ContinuousCapsule))
        val name = if (label == R.string.new_folder) "group" else "delete"
        Illustration("menu_on_top_${name}_new.svg", Modifier.align(Alignment.Center).size(28.dp), 112) {
            Icon(icon, null, Modifier.align(Alignment.Center).size(23.dp), tint = Color.White)
        }
    }
}

@Composable
private fun EditEntries(ui: Interactions) {
    CompositionLocalProvider(LocalDensity provides launcherDensity()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 336.dp
            val dual = ui.activity.assistant.overlap
            val gap = when {
                compact -> 14.dp
                dual && maxWidth >= 840.dp -> 72.dp
                dual -> 36.dp
                maxWidth >= 600.dp -> 48.66.dp
                else -> 16.dp
            }
            val slot = minOf(72.dp, (maxWidth - gap * 3) / 4)
            val size = minOf(slot, if (compact) 54.dp else 60.dp)
            val height = if (compact) 108.dp else 120.dp
            Row(Modifier.align(Alignment.BottomCenter).height(height),
                horizontalArrangement = Arrangement.spacedBy(gap)) {
                EditButton(R.string.wallpaper, "wallpaper", MiuixIcons.Symbol.Wallpaper.toImageVector(), slot, size) {
                    ui.activity.wallpaper(false)
                }
                EditButton(R.string.wallpaper_effect, "wallpaper_effect", MiuixIcons.Symbol.Theme.toImageVector(), slot, size) {
                    ui.activity.wallpaper(true)
                }
                EditButton(R.string.widget, "widget_pick_add", MiuixIcons.Symbol.Widget.toImageVector(), slot, size) {
                    if (!ui.activity.assistantWidgets.openPicker()) ui.panel = Panel.WIDGETS
                }
                EditButton(R.string.home_settings, "setting", MiuixIcons.Symbol.Settings.toImageVector(), slot, size) {
                    ui.panel = Panel.SETTINGS
                }
            }
        }
    }
}

@Composable
private fun EditButton(
    label: Int, asset: String, fallback: ImageVector,
    slot: Dp, size: Dp, onClick: () -> Unit,
) {
    Column(Modifier.width(slot).fillMaxHeight().pressScale(onClick).padding(top = 12.25.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.75.dp)) {
        WorkspaceGlass(Modifier.size(size), size / 2, ContinuousCapsule, editButtonGlass) {
            Illustration("edit_mode_thumbnail_item_$asset.webp", Modifier.fillMaxSize()) {
                Icon(fallback, null, modifier = Modifier.align(Alignment.Center).size(size * .4f), tint = Color.White)
            }
        }
        Text(stringResource(label), color = LocalHomeInk.current, fontSize = if (size < 60.dp) 11.sp else 12.sp,
            lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun QuickSettings(ui: Interactions, state: HomeState, pager: PagerState, first: Int) {
    if (ui.panel == Panel.EFFECTS) {
        CompositionLocalProvider(LocalDensity provides launcherDensity()) {
            EffectPicker(ui, state, pager, first)
        }
        return
    }
    Sheet(stringResource(R.string.home_settings), ui::back) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PreferencesGroup {
                PreferenceRow(stringResource(R.string.transition)) { ui.panel = Panel.EFFECTS }
                PreferenceRow(stringResource(R.string.set_home_page)) { ui.panel = Panel.PAGES }
                val choices = state.settingChoices(Preference.NO_WORD)
                GlassDropdownPreference(
                    backdrop = LocalPanelBackdrop.current,
                    title = stringResource(R.string.no_word),
                    items = choices.map { settingLabel(Preference.NO_WORD, it) },
                    selectedIndex = choices.indexOf(state.get(Preference.NO_WORD)).coerceAtLeast(0),
                    onSelectedIndexChange = { ui.home.set(Preference.NO_WORD, choices[it]) },
                )
                ToggleSetting(state, Preference.FILL, R.string.fill_gaps)
                ToggleSetting(state, Preference.LOCK, R.string.lock_layout)
            }
            PreferencesGroup {
                Text(stringResource(R.string.more_settings), color = MiuixTheme.colorScheme.primary,
                    fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable {
                        ui.panel = Panel.NONE
                        ui.activity.open(Intent(ui.activity, MiuiHomeSettingActivity::class.java))
                    }.padding(15.dp))
            }
        }
    }
}

@Composable
private fun EffectPicker(ui: Interactions, state: HomeState, pager: PagerState, first: Int) {
    val choices = state.settingChoices(Preference.EFFECT)
    var current by remember { mutableStateOf(state.get(Preference.EFFECT)) }
    var shown by remember { mutableStateOf(true) }
    val origin = remember(pager) { pager.currentPage }
    val list = rememberLazyListState()
    var play by remember { mutableIntStateOf(0) }
    DisposableEffect(ui, pager) {
        onDispose {
            ui.previewEffect = null
            if (play > 0 && origin in 0 until pager.pageCount) pager.requestScrollToPage(origin)
        }
    }
    LaunchedEffect(play, shown) {
        if (play == 0 || !shown) return@LaunchedEffect
        val last = first + state.workspace.screens.lastIndex
        val target = if (origin < last) origin + 1 else origin - 1
        if (target !in first..last) return@LaunchedEffect
        ui.previewEffect = current
        val motion = tween<Float>(500, easing = androidx.compose.animation.core.EaseOutCubic)
        pager.animateScrollToPage(target, animationSpec = motion)
        delay(200)
        pager.animateScrollToPage(origin, animationSpec = motion)
    }
    val primary = MiuixTheme.colorScheme.primary
    val neutral = MiuixTheme.colorScheme.onSurface
    GlassBottomSheet(
        show = shown,
        backdrop = LocalPanelBackdrop.current,
        onDismissRequest = { shown = false },
        onDismissFinished = { if (ui.panel == Panel.EFFECTS) ui.panel = Panel.NONE },
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Text(stringResource(R.string.transition), color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                fontSize = 14.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp))
            GlassCard(Modifier.fillMaxWidth()) {
                LazyRow(state = list, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
                    items(choices, key = { it }) { choice ->
                        val active = choice == current
                        val shape = RoundedRectangle(12.dp)
                        Column(Modifier.width(92.dp).clip(shape).selectable(active, role = Role.RadioButton,
                            onClick = {
                                current = choice
                                play++
                            }), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.fillMaxWidth().height(116.dp)
                                .border(2.5.dp, if (active) primary else Color.Transparent, shape)
                                .clip(shape).background(neutral.copy(.026f)), contentAlignment = Alignment.Center) {
                                val name = when (choice) {
                                    "slide" -> "classic_no_over_shoot"
                                    "fade" -> "fade_out"
                                    "carousel" -> "fall_down"
                                    "page" -> "left_page"
                                    else -> choice
                                }
                                val mode = if (isSystemInDarkTheme()) "_dark" else ""
                                Illustration("transition_effect_$name$mode.svg", Modifier.size(81.dp, 106.dp), 264) {
                                    EffectSample(choice)
                                }
                            }
                            Text(settingLabel(Preference.EFFECT, choice), fontSize = 15.sp,
                                color = if (active) primary else neutral,
                                modifier = Modifier.padding(top = 10.dp, bottom = 8.dp))
                        }
                    }
                }
            }
            TextButton(stringResource(R.string.done), modifier = Modifier.fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 26.dp), colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = {
                    ui.home.set(Preference.EFFECT, current)
                    shown = false
                })
        }
    }
}

@Composable
private fun EffectSample(effect: String) {
    val shade = Color(0xFFCCD0DF)
    val sides = when (effect) {
        "slide" -> listOf(0)
        "rotate" -> listOf(-1, 0, 1)
        else -> listOf(-1, 1)
    }
    sides.forEach { side ->
        Box(Modifier.size(if (side == 0) 50.dp else 43.dp, 64.dp).graphicsLayer {
            cameraDistance = size.width * 1.4f
            translationX = side * (if (effect == "stack") 9.dp else 24.dp).toPx()
            when (effect) {
                "fade", "stack" -> alpha = if (side < 0) .37f else .9f
                "carousel" -> { rotationZ = side * 8f; alpha = if (side < 0) .48f else 1f }
                "page" -> rotationY = -side * 43f
                "cube" -> rotationY = side * 42f
                "rotate" -> { rotationY = -side * 58f; alpha = if (side == 0) .9f else .32f }
            }
        }.background(shade, RoundedRectangle(4.dp)))
    }
}
