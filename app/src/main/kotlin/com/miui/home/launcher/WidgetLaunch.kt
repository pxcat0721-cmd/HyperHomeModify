package com.miui.home.launcher

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Intent
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.Picture
import android.graphics.Rect
import android.os.Bundle
import android.os.Parcel
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.lifecycle.lifecycleScope
import com.miui.home.BuildConfig
import com.miui.home.home
import com.miui.home.model.Item
import com.miui.home.recents.HomeTransitions
import com.miui.home.ui.Interactions
import com.miui.home.ui.workspaceRadius
import com.miui.home.widget.MamlLayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The task can outlive the composition that supplied its preview. */
internal class WidgetSnapshot(
    val itemId: Long,
    val memberId: Long,
    private val host: Rect,
    private val radius: Float,
) {
    var image by mutableStateOf<Bitmap?>(null)
        private set
    var bounds = host
        private set
    private var layer: MamlLayer? = null
    val partialLayer get() = if (bounds == host) null else layer?.name
    val rounding get() = layer?.rounding ?: (radius / minOf(bounds.width(), bounds.height())).coerceAtMost(.5f)

    fun destination(frame: Rect) = layer?.frame(frame) ?: frame

    // The intent resolves its target layer after DOWN. The snapshot may
    // already be ready, or arrive after this layer was selected.
    fun select(target: MamlLayer) {
        val area = target.frame(host)
        if (area.isEmpty) return
        layer = target
        bounds = area
        if (area != host) image?.let(::capture)
    }

    fun capture(bitmap: Bitmap) {
        if (bounds == host) {
            image = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap else bitmap.copy(Bitmap.Config.HARDWARE, false)
            return
        }
        // Record the subregion on the GPU without reading the full widget back.
        val picture = Picture()
        val canvas = picture.beginRecording(bounds.width(), bounds.height())
        val local = Rect(host).apply { offset(-bounds.left, -bounds.top) }
        canvas.drawBitmap(bitmap, null, local, null)
        picture.endRecording()
        image = Bitmap.createBitmap(picture)
    }
}

/** Capture on DOWN, before the widget processes an IntentCommand or a PendingIntent. */
internal class WidgetLaunch(private val ui: Interactions) {
    private val activity = ui.activity
    private val transitions = activity.home.transitions
    private var pending: WidgetSnapshot? = null
    private val expire = Runnable { cancel() }
    private var capture: Job? = null

    fun prepare(x: Float, y: Float) {
        cancel()
        if (ui.canGoBack || activity.pickingGrid || ui.home.overview.value) return
        val point = Offset(x, y)
        val item = ui.launcherState.workspace.items.firstOrNull {
            it.onDesktop && it.cell.screen == ui.activePage && (it.isWidget || it.isLargeIcon) &&
                ui.currentBounds(it.id)?.contains(point) == true
        } ?: return
        prepare(item)
    }

    private fun prepare(item: Item): WidgetSnapshot? {
        val layer = ui.widgetLayers[item.id]?.takeUnless { it.isReleased } ?: return null
        val bounds = location(item) ?: return null
        val metrics = ui.geometry
        val side = minOf(bounds.width(), bounds.height()).toFloat()
        val radius = if (item.isStandardWidget) {
            activity.resources.getDimension(android.R.dimen.system_app_widget_background_radius)
        } else workspaceRadius(item, side, metrics.unit, metrics.grid.columns == 5,
            activity.resources.configuration.smallestScreenWidthDp >= 600, activity.assistant.overlap)
        val source = WidgetSnapshot(item.id, memberId(item), bounds, radius)
        pending = source
        activity.window.decorView.postDelayed(expire, 2000L)
        capture = activity.lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val bitmap = layer.toImageBitmap().asAndroidBitmap()
                source.capture(bitmap)
                if (BuildConfig.DEBUG) Log.d(TAG, "Captured ${item.id} ${bitmap.width}x${bitmap.height}")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                Log.w(TAG, "Widget preview unavailable", failure)
            }
        }
        return source
    }

    // WidgetTapTracker measures movement in launcher logical pixels.
    fun track(dx: Float, dy: Float, duration: Long) {
        if (pending == null) return
        val slop = 18f * ui.geometry.unit
        if (duration > 800L || dx * dx + dy * dy > slop * slop) cancel()
    }

    fun cancel() {
        if (pending == null) return
        activity.window.decorView.removeCallbacks(expire)
        pending = null
        capture?.cancel()
        capture = null
    }

    private fun memberId(item: Item) = if (item.isStack) ui.launcherState.stackTop(item.id)?.id ?: item.id else item.id

    private fun location(item: Item): Rect? {
        val bounds = ui.workspaceBounds(item) ?: return null
        if (bounds.isEmpty || bounds.left < 0 || bounds.right > ui.geometry.size.width ||
            bounds.top < 0 || bounds.bottom > ui.geometry.size.height) return null
        return Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
    }

    fun destination(source: WidgetSnapshot): HomeTransitions.IconTarget? {
        if (ui.canGoBack || activity.pickingGrid) return null
        val item = ui.launcherState.workspace.items.firstOrNull {
            it.id == source.itemId && (it.isWidget || it.isLargeIcon || it.isAppPair)
        } ?: return null
        if (memberId(item) != source.memberId) return null
        val bounds = source.destination(location(item) ?: return null)
        if (bounds.isEmpty) return null
        val origin = transitions.motion.scrollPixels
        return HomeTransitions.IconTarget(bounds, item.id, false, source) {
            Offset(origin - transitions.motion.scrollPixels, 0f)
        }
    }

    fun pairDestination(members: List<Pair<String, Int>>): HomeTransitions.IconTarget? {
        val catalog = ui.home.catalog.value
        val pair = ui.launcherState.workspace.items.firstOrNull { item ->
            if (!item.isAppPair || !item.onDesktop || item.cell.screen != ui.activePage) return@firstOrNull false
            val first = catalog.resolve(item) ?: return@firstOrNull false
            val second = catalog.pairedWith(item) ?: return@firstOrNull false
            (first.packageName to first.userId) in members && (second.packageName to second.userId) in members
        } ?: return null
        return destination(takeSource(pair) ?: return null)
    }

    fun largeIconOptions(item: Item): ActivityOptions? {
        if (!item.isLargeIcon || !item.onDesktop || ui.canGoBack || activity.pickingGrid) return null
        return takeSource(item)?.let(transitions::widgetOptions)
    }

    private fun takeSource(item: Item): WidgetSnapshot? {
        val source = pending?.takeIf { it.itemId == item.id && it.memberId == memberId(item) } ?: run {
            cancel()
            prepare(item) ?: return null
        }
        activity.window.decorView.removeCallbacks(expire)
        pending = null
        capture = null
        return source
    }

    fun senderOptions(sender: IntentSender, bounds: Rect?, original: Bundle?): Bundle? {
        if (bounds == null) return original
        // RemoteViews gives Activity an IntentSender. Its parcel carries the
        // same token as PendingIntent, which can distinguish in-widget actions.
        val parcel = Parcel.obtain()
        val opensActivity = try {
            IntentSender.writeIntentSenderOrNullToParcel(sender, parcel)
            parcel.setDataPosition(0)
            PendingIntent.readPendingIntentOrNullFromParcel(parcel)?.isActivity == true
        } catch (_: RuntimeException) {
            true
        } finally {
            parcel.recycle()
        }
        if (!opensActivity) {
            cancel()
            return original
        }
        return options(bounds, original)
    }

    fun options(bounds: Rect?, original: Bundle?, layer: String? = null): Bundle? {
        if (bounds == null || bounds.isEmpty || ui.canGoBack || activity.pickingGrid || ui.home.overview.value) {
            cancel()
            return original
        }
        val pressed = pending?.takeIf { Rect.intersects(bounds, it.bounds) }
        val item = ui.launcherState.workspace.items.firstOrNull {
            it.id == pressed?.itemId && it.onDesktop && it.cell.screen == ui.activePage && it.isWidget
        } ?: ui.launcherState.workspace.items.firstOrNull {
            it.isWidget && it.onDesktop && it.cell.screen == ui.activePage &&
                location(it)?.contains(bounds.centerX(), bounds.centerY()) == true
        } ?: return original
        val source = takeSource(item) ?: return original
        if (!layer.isNullOrEmpty()) {
            ui.mamlHosts[source.memberId]?.launchLayer(layer)?.let(source::select)
        }
        val rect = source.bounds
        val animation = transitions.widgetOptions(source) ?: ActivityOptions.makeScaleUpAnimation(
            activity.window.decorView, rect.left, rect.top, rect.width(), rect.height())
        if (BuildConfig.DEBUG) Log.d(TAG, "Launch ${source.itemId}/${source.memberId} bounds=$rect " +
            "radius=${source.rounding} cached=${source.image != null} partial=${source.partialLayer != null}")
        return original?.let { Bundle(it).apply { putAll(animation.toBundle()) } } ?: animation.toBundle()
    }

    fun open(item: Item, intent: Intent) {
        val parentId = if (item.onDesktop) item.id else item.cell.container
        val bounds = ui.bounds(parentId)
        intent.putExtra(LOCATION, bounds)
        activity.open(intent)
    }

    companion object {
        const val LOCATION = "maml_view_location_on_screen"
        const val TARGET_LAYER = "maml_view_target_layer"
        private const val TAG = "HomeWidgetLaunch"
    }
}
