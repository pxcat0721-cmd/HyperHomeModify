package com.miui.home.settings

import android.animation.ValueAnimator
import android.graphics.RuntimeShader
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.miui.home.BuildConfig
import com.miui.home.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.VerticalScrollBar
import top.yukonga.miuix.kmp.basic.rememberScrollBarAdapter
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

private const val REPOSITORY = "https://github.com/NEORUAA/OpenMiuiHome"

@Composable
internal fun Modifier.benchmarkEntry(): Modifier {
    if (BuildConfig.BUILD_TYPE != "benchmark") return this
    val context = LocalContext.current
    val taps = remember { ArrayDeque<Long>() }
    return clickable(interactionSource = null, indication = null) {
        val time = SystemClock.uptimeMillis()
        while (taps.isNotEmpty() && time - taps.first() > 3000) taps.removeFirst()
        taps.addLast(time)
        if (taps.size == 7) {
            taps.clear()
            context.startActivity(android.content.Intent().setClassName(context, "com.miui.home.benchmark.BenchmarkActivity"))
        }
    }
}

@OptIn(ExperimentalScrollBarApi::class)
@Composable
internal fun AboutPage(tablet: Boolean, back: () -> Unit, open: (String) -> Unit) {
    var license by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    if (license) {
        BackHandler { license = false }
        LicensePage(tablet) { license = false }
        return
    }
    val colors = MiuixTheme.colorScheme
    val backdrop = rememberLayerBackdrop(backgroundColor = colors.surface)
    val scroll = MiuixScrollBehavior(canScroll = { false })
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val side = if (tablet) with(density) { settingsExtraPadding(window.width.toDp(), window.height.toDp()) } else 0.dp
    val name = stringResource(R.string.project_name)
    val version = stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
    val description = stringResource(R.string.about_description, name, version)
    var headerHeight by remember { mutableIntStateOf(0) }
    val gap = 218.dp
    val gapPx = with(density) { gap.roundToPx() }
    val progress: () -> Float = remember(list, gapPx) {
        {
            when {
                list.firstVisibleItemIndex > 0 -> 1f
                headerHeight == 0 -> 0f
                else -> (list.firstVisibleItemScrollOffset.toFloat() / (headerHeight + gapPx)).coerceIn(0f, 1f)
            }
        }
    }
    Scaffold(topBar = {
        GlassTopAppBar(
            title = stringResource(R.string.about),
            titleAlpha = progress,
            backdrop = backdrop,
            isContentScrolled = list.canScrollBackward,
            expandable = false,
            progressiveBlur = true,
            scrollBehavior = scroll,
            navigationIcon = {
                GlassIconButton(onClick = back) {
                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.ChevronBackward), stringResource(R.string.back),
                        Modifier.size(28.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f }, tint = colors.onSurface)
                }
            },
        )
    }) { insets ->
        val safeWidth = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        val padding = PaddingValues(start = side, end = side, top = insets.calculateTopPadding(),
            bottom = insets.calculateBottomPadding())
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
            AboutBackground(progress)
            Column(Modifier.fillMaxWidth().then(safeWidth).clearAndSetSemantics {}
                .padding(top = insets.calculateTopPadding() + 92.dp, start = 12.dp, end = 12.dp)
                .onSizeChanged { headerHeight = it.height }, horizontalAlignment = Alignment.CenterHorizontally) {
                val context = LocalContext.current
                Box(Modifier.size(88.dp).recede(progress, .35f), contentAlignment = Alignment.Center) {
                    Image(painterResource(context.applicationInfo.icon), null, Modifier.size(80.dp))
                }
                Text(name, Modifier.padding(top = 12.dp, bottom = 5.dp).recede(progress, .20f),
                    textAlign = TextAlign.Center, fontSize = 35.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                Text(version, Modifier.recede(progress, .05f), textAlign = TextAlign.Center,
                    fontSize = 14.sp, color = colors.onSurfaceVariantSummary)
            }
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().then(safeWidth).overScrollVertical().nestedScroll(scroll.nestedScrollConnection),
                overscrollEffect = null,
                contentPadding = padding,
            ) {
                item {
                    Spacer(Modifier.fillMaxWidth().height(with(density) { headerHeight.toDp() } + gap)
                        .benchmarkEntry()
                        .semantics { contentDescription = description })
                }
                item {
                    Column(Modifier.fillParentMaxHeight().fillMaxWidth()) {
                        SmallTitle(stringResource(R.string.about))
                        GlassCard(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                            ArrowPreference(title = stringResource(R.string.about_source),
                                summary = "NEORUAA/OpenMiuiHome", onClick = { open(REPOSITORY) })
                            ArrowPreference(title = stringResource(R.string.about_licenses),
                                summary = stringResource(R.string.about_license_name), onClick = { license = true })
                            ArrowPreference(title = stringResource(R.string.about_update),
                                summary = stringResource(R.string.about_update_summary),
                                onClick = { open("$REPOSITORY/releases/tag/prerelease") })
                        }
                    }
                }
            }
            VerticalScrollBar(
                adapter = rememberScrollBarAdapter(list),
                modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().then(safeWidth),
                trackPadding = padding,
            )
        }
    }
}

private fun Modifier.recede(progress: () -> Float, start: Float) = graphicsLayer {
    val amount = ((progress() - start) / .15f).coerceIn(0f, 1f)
    alpha = 1f - amount
    scaleX = 1f - amount * .05f
    scaleY = scaleX
}

@Composable
private fun LicensePage(tablet: Boolean, back: () -> Unit) {
    val assets = LocalContext.current.assets
    val paragraphs by produceState(emptyList<String>(), assets) {
        value = withContext(Dispatchers.IO) {
            assets.open("LICENSE").bufferedReader().use { it.readText() }.trim().split(Regex("\\n\\s*\\n"))
        }
    }
    SettingsScaffold(stringResource(R.string.about_licenses), back, tablet = tablet, wideMargins = true) {
        items(paragraphs.size) { index ->
            SelectionContainer {
                Text(paragraphs[index].trimIndent(), Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 7.dp),
                    fontSize = 15.sp, lineHeight = 22.sp, color = MiuixTheme.colorScheme.onSurface)
            }
        }
    }
}

private const val ABOUT_BACKGROUND = """
uniform float2 viewport;
uniform float phase;
uniform float dark;

half4 main(float2 coord) {
    float2 p = coord / viewport;
    float2 drift = float2(cos(phase), sin(phase)) * 0.16;
    float a = smoothstep(0.0, 0.92, distance(p, float2(0.18, 0.18) + drift));
    float b = smoothstep(0.0, 0.84, distance(p, float2(0.88, 0.08) - drift));
    half3 sky = mix(half3(0.64, 0.77, 1.0), half3(0.07, 0.12, 0.37), dark);
    half3 rose = mix(half3(1.0, 0.81, 0.9), half3(0.31, 0.11, 0.32), dark);
    half3 violet = mix(half3(0.84, 0.81, 1.0), half3(0.13, 0.1, 0.26), dark);
    half3 rgb = mix(mix(rose, violet, b), sky, 1.0 - a);
    half opacity = (1.0 - smoothstep(0.06, 0.79, p.y)) * 0.86;
    return half4(rgb * opacity, opacity);
}
"""

@Composable
private fun AboutBackground(progress: () -> Float) {
    val owner = LocalLifecycleOwner.current
    val dark = isSystemInDarkTheme()
    val shader = remember(dark) { RuntimeShader(ABOUT_BACKGROUND).apply { setFloatUniform("dark", if (dark) 1f else 0f) } }
    val brush = remember(shader) { ShaderBrush(shader) }
    val visible by remember(progress) { derivedStateOf { progress() < 1f } }
    val phase = produceState(0f, owner, visible) {
        if (!visible || !ValueAnimator.areAnimatorsEnabled()) return@produceState
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                value = (SystemClock.uptimeMillis() % 21_000L) * (2f * Math.PI.toFloat() / 21_000f)
                delay(67L)
            }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize(.25f).graphicsLayer {
            compositingStrategy = CompositingStrategy.Offscreen
            scaleX = 4f
            scaleY = 4f
            alpha = 1f - progress()
        }) {
            if (progress() >= 1f) return@Canvas
            shader.setFloatUniform("viewport", size.width, size.height)
            shader.setFloatUniform("phase", phase.value)
            drawRect(brush)
        }
    }
}
