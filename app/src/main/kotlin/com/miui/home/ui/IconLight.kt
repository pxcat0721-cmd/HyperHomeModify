package com.miui.home.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.util.Log
import android.util.LruCache
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp

/** The icon fill and the compositor snapshot use the same antialiased outline.
 * Badges and labels are separate layers and never contribute to the light mask.
 */
internal const val ICON_BLOOM_RADIUS = 16f / 60f

internal val LocalWorkspaceIconPaints = staticCompositionLocalOf<WorkspaceIconPaints?> { null }

/** Paths are immutable after creation. A workspace owns one lighting program
 * and supplies the image and physical corner dimensions at recording time. */
internal class WorkspaceIconPaints {
    private data class Outline(val size: Size, val corner: Float)
    private val outlines = LruCache<Outline, android.graphics.Path>(16)
    private val light by lazy(LazyThreadSafetyMode.NONE) {
        runCatching { RuntimeShader(ICON_LIGHT) }
            .onFailure { Log.w("HomeLight", "Cannot shade icon", it) }.getOrNull()
    }

    fun outline(size: Size, corner: Float): android.graphics.Path {
        val key = Outline(size, corner)
        return outlines[key] ?: continuousPath(size, corner).asAndroidPath().also { outlines.put(key, it) }
    }

    fun shade(image: BitmapShader, size: Size, corner: Float): Shader = light?.apply {
        setInputShader("image", image)
        setFloatUniform("halfSize", size.width / 2f, size.height / 2f)
        setFloatUniform("radius", corner)
    } ?: image
}

@Composable
internal fun IconImage(
    bitmap: Bitmap,
    radius: Dp,
    modifier: Modifier,
    bloom: Boolean,
) {
    val paints = LocalWorkspaceIconPaints.current ?: if (bloom) remember { WorkspaceIconPaints() } else null
    Spacer(modifier.drawWithCache {
        val corner = minOf(radius.toPx(), size.minDimension * .5f)
        val outline = paints?.outline(size, corner) ?: continuousPath(size, corner).asAndroidPath()
        val image = iconShader(bitmap, size)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        onDrawBehind {
            fill.shader = if (bloom && paints != null) paints.shade(image, size, corner) else image
            drawIntoCanvas { it.nativeCanvas.drawPath(outline, fill) }
        }
    })
}

internal fun surfaceIcon(bitmap: Bitmap, side: Int, height: Int): Bitmap {
    val full = fillIconCorners(bitmap)
    val picture = Picture()
    val canvas = picture.beginRecording(side, height)
    // Only the moving outline owns corners and highlights. Baking the desktop
    // bevel into this texture would leave a bright seam across the extension.
    val scale = side.toFloat()
    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        shader = iconShader(full, Size(scale, scale))
    }
    canvas.drawRect(0f, 0f, scale, height.toFloat(), paint)
    picture.endRecording()
    return Bitmap.createBitmap(picture, side, height, Bitmap.Config.HARDWARE)
}

/**
 * Extends interior opaque edge pixels into transparent rounded-corner cutouts and outer
 * anti-aliased/stroke fringes so vertical bottom-row clamping fills the full card width.
 */
internal fun fillIconCorners(bitmap: Bitmap): Bitmap {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 2 || h <= 2) return bitmap
    val readable = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap
        else bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return bitmap
    val pixels = IntArray(w * h)
    readable.getPixels(pixels, 0, w, 0, 0, w, h)
    if (!fillIconCornerPixels(pixels, w, h)) {
        if (readable !== bitmap) readable.recycle()
        return bitmap
    }
    if (readable !== bitmap) readable.recycle()
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, w, 0, 0, w, h)
    }
}

internal fun fillIconCornerPixels(pixels: IntArray, width: Int, height: Int): Boolean {
    if (width <= 2 || height <= 2 || pixels.size < width * height) return false
    fun alpha(pixel: Int) = (pixel ushr 24) and 0xFF
    val opaqueThreshold = 245
    // Fast path: all four corners are already opaque (full-bleed square icon).
    if (alpha(pixels[0]) >= opaqueThreshold &&
        alpha(pixels[width - 1]) >= opaqueThreshold &&
        alpha(pixels[(height - 1) * width]) >= opaqueThreshold &&
        alpha(pixels[height * width - 1]) >= opaqueThreshold
    ) return false

    val minSpan = maxOf(1, width / 8)
    val left = IntArray(height) { -1 }
    val right = IntArray(height) { -1 }
    var firstRow = -1
    var lastRow = -1
    for (y in 0 until height) {
        val row = y * width
        var l = -1
        var r = -1
        for (x in 0 until width) {
            if (alpha(pixels[row + x]) >= opaqueThreshold) {
                if (l < 0) l = x
                r = x
            }
        }
        if (l >= 0 && r - l + 1 >= minSpan) {
            left[y] = l
            right[y] = r
            if (firstRow < 0) firstRow = y
            lastRow = y
        }
    }
    if (firstRow < 0 || lastRow < firstRow) return false

    val inset = (minOf(width, height) / 48).coerceIn(2, 5)
    val sampleTop = (firstRow + inset).coerceAtMost(lastRow)
    val sampleBottom = (lastRow - inset).coerceAtLeast(sampleTop)

    fun blendOverOpaque(fg: Int, bg: Int): Int {
        val a = alpha(fg)
        if (a >= opaqueThreshold) return fg or (0xFF shl 24)
        if (a == 0) return bg
        val inv = 255 - a
        val r = (((fg ushr 16) and 0xFF) * a + ((bg ushr 16) and 0xFF) * inv + 127) / 255
        val g = (((fg ushr 8) and 0xFF) * a + ((bg ushr 8) and 0xFF) * inv + 127) / 255
        val b = ((fg and 0xFF) * a + (bg and 0xFF) * inv + 127) / 255
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    for (y in sampleTop..sampleBottom) {
        val l = left[y]
        val r = right[y]
        if (l < 0 || r < l) continue
        val row = y * width
        val innerL = (l + inset).coerceAtMost(r)
        val innerR = (r - inset).coerceAtLeast(l)
        val leftColor = pixels[row + innerL] or (0xFF shl 24)
        val rightColor = pixels[row + innerR] or (0xFF shl 24)
        if (l > 0) {
            for (x in 0 until innerL) pixels[row + x] = leftColor
        } else {
            for (x in 0 until innerL) {
                if (alpha(pixels[row + x]) < opaqueThreshold) pixels[row + x] = blendOverOpaque(pixels[row + x], leftColor)
            }
        }
        if (r < width - 1) {
            for (x in (innerR + 1) until width) pixels[row + x] = rightColor
        } else {
            for (x in (innerR + 1) until width) {
                if (alpha(pixels[row + x]) < opaqueThreshold) pixels[row + x] = blendOverOpaque(pixels[row + x], rightColor)
            }
        }
    }

    val topSrc = sampleTop * width
    for (y in 0 until sampleTop) {
        System.arraycopy(pixels, topSrc, pixels, y * width, width)
    }
    val bottomSrc = sampleBottom * width
    for (y in (sampleBottom + 1) until height) {
        System.arraycopy(pixels, bottomSrc, pixels, y * width, width)
    }
    return true
}

internal fun iconShader(bitmap: Bitmap, size: Size? = null) =
    BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        if (size != null) setLocalMatrix(Matrix().apply { setScale(size.width / bitmap.width, size.height / bitmap.height) })
    }

// IconPainter and the MAML bloom mask use the same continuous bevel.
// The geometry, including the edge width, is expressed in physical pixels.
private const val LIGHT_GEOMETRY = """
uniform shader image;
uniform float2 halfSize;
uniform float radius;

float distanceToEdge(float2 p) {
    if (radius >= .99 * (min(halfSize.x, halfSize.y) + .5)) {
        float2 q = abs(p) - halfSize - .5 + radius;
        return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;
    }
    float k = max(1.52866495 * radius, 0.001);
    float2 q = abs(p) - halfSize - 0.5 + k;
    if (min(q.x, q.y) <= 0.0) return max(q.x, q.y) - k;
    float2 uv = q / k;
    float s = min(uv.x, uv.y) / max(uv.x, uv.y);
    float len = length(uv);
    float curve = (((-0.73911971 * s + 2.40349269) * s - 2.49073195) * s + 0.47687089) * s + 0.47478476;
    return k * (len - 1.0 / (1.0 - s * s * min(len, 1.0) * curve));
}

float profile(float depth) {
    if (depth >= edgePx * .85) return 1.0;
    float x = 0.5 + 0.5 * sqrt(max(depth, 0.0) / edgePx);
    float f = x * x * x * (x * (6.0 * x - 15.0) + 10.0);
    return 1.0 - pow(max(2.0 - 2.0 * f, 0.0), edgePower);
}

float heightAt(float2 p) {
    float d = distanceToEdge(p);
    return d >= 0.0 ? d : -edgePx * profile(-d);
}

float3 bevelNormal(float2 p) {
    float2 dx = float2(1.0, 0.0);
    float2 dy = dx.yx;
    return normalize(float3(heightAt(p + dx) - heightAt(p - dx),
        heightAt(p - dy) - heightAt(p + dy), 2.0));
}
"""

private const val ICON_LIGHT = """
const float edgePx = 30.0;
const float edgePower = 4.45;
""" + LIGHT_GEOMETRY + """
float lightAt(float2 p) {
    float d = distanceToEdge(p);
    if (d >= 1.0 || d < -25.5) return 0.0;
    float3 normal = bevelNormal(p);
    float incidence = dot(normal.xy, normalize(float2(-0.46, 0.8)));
    float angle = acos(clamp(abs(incidence), 0.0, 1.0));
    float intensity = incidence > 0.0 ? 0.36 : 0.24;
    float light = abs(incidence) * intensity * max(1.0 - angle / (3.14159 * 0.57), 0.0);
    return light * smoothstep(0.0, profile(2.5), profile(-d)) * (1.0 - smoothstep(-1.0, 1.0, d));
}

// Increase OKLab lightness while retaining the original chroma.
float3 brighten(float3 rgb, float light) {
    float3 c = toLinearSrgb(rgb);
    float3 lms = float3(
        dot(c, float3(0.41222147, 0.53633254, 0.05144599)),
        dot(c, float3(0.21190350, 0.68069955, 0.10739696)),
        dot(c, float3(0.08830246, 0.28171884, 0.62997870)));
    float3 root = pow(max(lms, float3(0.0)), float3(1.0 / 3.0));
    float l = clamp(dot(root, float3(0.21045426, 0.79361779, -0.00407205)), 0.0, 1.0);
    float target = ((-1.60808325 * l + 2.40920210) * l - 0.00261688) * l + 0.70103598;
    float luminance = dot(rgb, float3(0.2126, 0.7152, 0.0722));
    float gain = mix(1.8, 1.0, smoothstep(0.05, 0.35, luminance));
    // The L column of the inverse OKLab transform is (1, 1, 1).
    root += (target - l) * min(light * gain, 1.0);
    lms = root * root * root;
    c = float3(
        dot(lms, float3(4.07674166, -3.30771159, 0.23096993)),
        dot(lms, float3(-1.26843800, 2.60975740, -0.34131940)),
        dot(lms, float3(-0.00419609, -0.70341861, 1.70761470)));
    return fromLinearSrgb(clamp(c, 0.0, 1.0));
}

half4 main(float2 point) {
    half4 pixel = image.eval(point);
    if (pixel.a <= 0.001) return pixel;
    float2 p = point - halfSize;
    float light = lightAt(p) * pixel.a;
    if (light <= 0.0001) return pixel;
    return half4(brighten(pixel.rgb / pixel.a, light) * pixel.a, pixel.a);
}
"""

internal fun widgetBloom(width: Int, height: Int, radius: Float, token: FloatArray): RenderEffect {
    val shader = RuntimeShader(WIDGET_LIGHT).apply {
        setFloatUniform("halfSize", width * .5f, height * .5f)
        setFloatUniform("radius", radius.coerceIn(0f, minOf(width, height) * .5f))
        setFloatUniform("edgePx", token[0])
        setFloatUniform("edgePower", token[1])
        setFloatUniform("direction", token[2], token[3], token[4])
        setFloatUniform("strength", token[5], token[6])
        setFloatUniform("angleRange", token[7])
        setFloatUniform("ambient", token[8])
        setFloatUniform("mainLength", token[9])
        setFloatUniform("transparent", token[11])
    }
    return RenderEffect.createRuntimeShaderEffect(shader, "image")
}

// The launcher combines the two directional lights as a mask. Its non-icon
// path applies the mask to luminance and preserves every unlit pixel.
private const val WIDGET_LIGHT = """
uniform float edgePx;
uniform float edgePower;
uniform float3 direction;
uniform float2 strength;
uniform float angleRange;
uniform float ambient;
uniform float mainLength;
uniform float transparent;
""" + LIGHT_GEOMETRY + """
float beam(float incidence, float intensity) {
    float angle = acos(clamp(incidence, -1.0, 1.0));
    float weight = max(1.0 - angle / max(3.14159 * angleRange, .0001), 0.0);
    return intensity * weight * pow(max(incidence, 0.0), max(mainLength, .0001));
}

half4 main(float2 point) {
    half4 pixel = image.eval(point);
    float2 p = point - halfSize;
    float d = distanceToEdge(p);
    if (d >= 0.0 || d < -edgePx || pixel.a <= .001) return pixel;
    float3 normal = bevelNormal(p);
    float3 axis = direction / max(length(direction), .0001);
    float light = beam(dot(normal, axis), strength.x)
        + beam(dot(normal, axis * float3(-1.0, -1.0, 1.0)), strength.y);
    light = clamp(light + ambient * length(normal.xy), 0.0, 1.0);
    light *= smoothstep(0.0, profile(2.5), profile(-d)) * (1.0 - smoothstep(-1.0, 1.0, d));
    if (transparent < .5) light *= pixel.a;
    if (light <= .0001) return pixel;
    float3 rgb = pixel.rgb;
    float luma = dot(rgb, float3(.2126, .7152, .0722));
    float response = mix(.2, 1.0, smoothstep(.2, 1.0, distance(float3(1.0), rgb)));
    float energy = pow(clamp(light * mix(.8, response, luma), 0.0, 1.0), .85);
    float tone = smoothstep(0.0, .5, luma);
    float peak = energy / (energy + mix(1.0, .7, tone));
    float gain = smoothstep(0.0, 1.0, peak) * mix(.75, .4, tone);
    float lift = mix(1.0 - luma, luma, tone);
    return half4(rgb + (rgb + lift) * gain, pixel.a);
}
"""
