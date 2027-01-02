package com.miui.home.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import com.miui.home.R
import android.util.Log
import android.view.MotionEvent
import androidx.core.content.getSystemService
import com.miui.home.home
import com.miui.home.launcher.Launcher
import com.miui.home.launcher.compressed
import com.miui.home.model.Cell
import com.miui.home.model.Gadget
import com.miui.home.model.MAX_STACK_WIDGETS
import com.miui.home.model.parsedIntent
import org.json.JSONArray
import org.json.JSONObject
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import com.miui.home.model.Workspace
import com.miui.home.ui.Geometry
import java.io.File
import kotlin.math.roundToInt

class AssistantWidgets(private val launcher: Launcher) {
    private val app = launcher.home
    private val manager = launcher.getSystemService<AppWidgetManager>()!!
    private var drag: Bundle? = null
    private data class Addition(val item: Item, val started: Long, var finished: Boolean = false)
    private val additions = mutableMapOf<String, Addition>()
    @Volatile var editing = false
    private var dragPlacement: Item? = null
    @Volatile var geometry: Geometry? = null

    fun openStackPicker(stack: Item): Boolean {
        val style = when (stack.spanX to stack.spanY) {
            2 to 2 -> 1
            4 to 2 -> 2
            4 to 1 -> 3
            4 to 4 -> 4
            1 to 2 -> 5
            2 to 1 -> 6
            2 to 3 -> 7
            else -> return false
        }
        if (!stack.isStack || stack.id !in 1..Int.MAX_VALUE.toLong()) return false
        val intent = Intent().setClassName(ASSISTANT, "$ASSISTANT.picker.business.home.pages.PickerHomeActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("openSource", 2)
            .putExtra("picker_tip_source", 23)
            .putExtra("routerFrom", "/addStack")
            .putExtra("stack_add_stack_id", stack.id.toInt())
            .putExtra("stack_add_card_style", style)
            .putExtra("stack_add_callback_type", 2)
        launcher.assistant.bind()
        return launcher.open(intent)
    }

    private val themeEditor = ThemeEditor(launcher)

    fun editTheme(item: Item, fallback: () -> Unit) = themeEditor.open(item, fallback)

    fun finishEditing() = themeEditor.onResume()

    fun canReplace(item: Item): Boolean {
        if (item.type != ItemType.MAML && item.type != ItemType.WIDGET && item.type != ItemType.SERVICE_DELIVERY) return false
        if (item.widgetId <= 0 || item.spanX == 1 && item.spanY == 1) return false
        val data = item.parsedIntent() ?: return false
        return data.getIntExtra("status", 1) == 1 && !data.getStringExtra("pickerID").isNullOrBlank()
    }

    fun replace(item: Item): Boolean {
        if (!canReplace(item)) return false
        val uri = Uri.parse("widget://filter/replace").buildUpon()
            .appendQueryParameter("openSource", "2")
            .appendQueryParameter("pickerTipSource", "21")
            .appendQueryParameter("miuiWidgetId", item.widgetId.toString())
            .appendQueryParameter("itemType", item.type.toString())
            .appendQueryParameter("implUniqueCode", item.parsedIntent()?.getStringExtra("pickerID"))
            .appendQueryParameter("packageName", item.themePackage() ?: item.provider?.substringBefore('/').orEmpty())
            .appendQueryParameter("spanX", item.spanX.toString())
            .appendQueryParameter("spanY", item.spanY.toString())
            .build()
        launcher.assistant.bind()
        return launcher.open(Intent(Intent.ACTION_VIEW, uri).setPackage(ASSISTANT))
    }

    fun openPicker(pkg: String? = null, label: String? = null): Boolean {
        if (launcher.checkSelfPermission("miui.personalassistant.ACCESS_PROVIDER") != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        // PickerHomeActivity is the exported router for both home and detail URLs.
        val intent = Intent(Intent.ACTION_VIEW)
            .setClassName(ASSISTANT, "$ASSISTANT.picker.business.home.pages.PickerHomeActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra("openSource", 2)
            .putExtra("picker_tip_source", if (pkg == null) 10 else 3)
        if (pkg != null) {
            intent.data = Uri.parse("widget://picker/detail").buildUpon()
                .appendQueryParameter("packageName", pkg).appendQueryParameter("appName", label.orEmpty())
                .appendQueryParameter("openSource", "2").appendQueryParameter("picker_tip_source", "3").build()
        }
        launcher.assistant.bind()
        return launcher.open(intent)
    }

    private fun ownsOverlay(): Boolean {
        val uid = Binder.getCallingUid()
        return uid == Process.myUid() || app.packageManager.getPackagesForUid(uid)?.contains(ASSISTANT) == true
    }

    @Synchronized
    fun call(method: String?, extras: Bundle?): Bundle? {
        if (!ownsOverlay()) return null
        val identity = Binder.clearCallingIdentity()
        return try {
            when (method) {
                "get_maml_list" -> themeList()
                "support_picker_drop_target_switch" -> Bundle().apply { putBoolean("picker_drop_target_switch_support", true) }
                "support_picker_continue_add" -> Bundle().apply { putBoolean("picker_continue_add_support", true) }
                "prepare_add_widget", "add_widget" -> {
                    val added = extras?.let { add(it, finish = method == "add_widget") }
                    Bundle().apply { putParcelable("available_drop_rect", added?.let(::bounds) ?: Rect()) }
                }
                "drag_widget_drop_location" -> {
                    val source = drag ?: extras ?: return null
                    val candidate = candidate(app.load().workspace, source, extras?.dragEvent())
                    Bundle().apply { putParcelable("available_drop_rect", bounds(candidate)) }
                }
                "dragging_with_result" -> Bundle().apply {
                    val page = if (drag == null) -1 else app.load().workspace.screens.indexOf(app.activeScreen.value)
                    putInt("drop_result", page)
                }
                "drag_end_prepare", "drag_end_with_result" -> {
                    val event = extras?.dragEvent()
                    val source = drag
                    val placed = dragPlacement ?: if (source != null && event?.actionMasked == MotionEvent.ACTION_UP) {
                        place(source, event)
                    } else null
                    drag = null
                    dragPlacement = if (method == "drag_end_prepare") placed else null
                    Bundle().apply {
                        putInt("drop_result", placed?.widgetId ?: -1)
                        putParcelable("available_drop_rect", placed?.let(::bounds) ?: Rect())
                    }
                }
                else -> null
            }
        } catch (error: Exception) {
            Log.w("HomeWidgets", "Cannot process $method", error)
            null
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    @Synchronized
    fun invoke(method: String?, extras: Bundle?) {
        if (!ownsOverlay()) return
        when (method) {
            "pa_scroll_blur" -> launcher.assistant.setBlur(extras?.getInt("scroll_blur", 3) ?: 3)
            "open_classic_picker" -> launcher.runOnUiThread { launcher.classicPickerEvents++ }
            "drag_start" -> {
                drag = extras
                dragPlacement = null
            }
            "drag_cancel", "drag_end" -> {
                drag = null
                dragPlacement = null
            }
            "stack_widget_selected" -> {
                val id = extras?.getInt("stack_id", -1)?.toLong() ?: return
                if (id <= 0) return
                val token = Binder.clearCallingIdentity()
                try {
                    val selected = runCatching { place(extras, stackId = id) }.onFailure {
                        Log.w("HomeWidgets", "Cannot add selected widget to stack", it)
                    }.getOrNull()
                    if (selected == null) app.toast(R.string.save_failed)
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
            }
            "add_widget" -> {
                if (extras == null) return
                val token = Binder.clearCallingIdentity()
                try {
                    val item = runCatching { add(extras, finish = true) }.onFailure {
                        Log.w("HomeWidgets", "Cannot finish widget addition", it)
                    }.getOrNull()
                    if (item == null) app.toast(if (app.load().locked) R.string.locked else R.string.save_failed)
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
            }
            "edit_mode_change" -> launcher.runOnUiThread {
                launcher.pickerEditing = extras?.getBoolean("state_open") == true
            }
            "replace_widget" -> {
                if (extras == null || extras.getInt("replace_widget_id", -1) <= 0) return
                val token = Binder.clearCallingIdentity()
                try {
                    place(extras)
                } catch (error: Exception) {
                    Log.w("HomeWidgets", "Cannot replace widget", error)
                } finally {
                    Binder.restoreCallingIdentity(token)
                }
            }
        }
    }

    // Some picker routes send only the final add. On two-phase routes the
    // rectangle must refer to the same committed item that the animation reveals.
    private fun add(data: Bundle, finish: Boolean): Item? {
        val now = SystemClock.uptimeMillis()
        additions.entries.removeAll { now - it.value.started > 15000L }
        val key = data.getString("picker_id")?.takeIf { it.isNotBlank() }
            ?: data.getString("maml_product_id")
            ?: data.getParcelable("widget_info", AppWidgetProviderInfo::class.java)?.provider?.flattenToShortString()
            ?: data.getString("widget_info_name") ?: data.getString("widget_title").orEmpty()
        val previous = additions[key]
        if (previous != null && (finish || !previous.finished)) {
            val current = app.load().workspace.items.firstOrNull {
                it.id == previous.item.id && it.widgetId == previous.item.widgetId && it.type == previous.item.type
            }
            if (current != null) {
                previous.finished = finish
                if (current.onDesktop) app.openPage.value = current.cell.screen
                return current
            }
            additions.remove(key)
        }
        val item = place(data) ?: return null
        additions[key] = Addition(item, now, finish)
        return item
    }

    private fun themeList(): Bundle {
        val items = app.load().workspace.items.filter { item ->
            if (item.type != ItemType.MAML) return@filter false
            val intent = item.parsedIntent() ?: return@filter false
            runCatching { item.installedTheme(app, intent) }.getOrNull() != null
        }
        val versions = items.groupBy { it.attributes["product_id"] }
        val list = JSONArray()
        for ((product, themes) in versions) {
            if (product.isNullOrBlank()) continue
            fun version(item: Item) = item.parsedIntent()?.getIntExtra("mamlVer", 0) ?: 0
            val latest = themes.maxBy(::version)
            list.put(JSONObject().put("maml_product_id", product)
                .put("maml_version", version(latest)).put("maml_title", latest.title))
        }
        return Bundle().apply { putString("maml_list", list.toString()) }
    }

    private fun Bundle.dragEvent() = getParcelable("drag_event", MotionEvent::class.java)

    private fun candidate(space: Workspace, extras: Bundle, event: MotionEvent? = null): Item {
        val maxColumns = if (extras.getInt("widget_type") == 5) minOf(4, space.grid.columns) else space.grid.columns
        val configured = MamlSize(extras.getInt("widget_config_span_x", 2), extras.getInt("widget_config_span_y", 2))
        val fallback = if (extras.getInt("widget_type") == 2 && geometry?.tablet == true) configured.tabletSpan else configured
        val width = (extras.getInt("widget_span_x").takeIf { it > 0 } ?: fallback.x).coerceIn(1, maxColumns)
        val height = (extras.getInt("widget_span_y").takeIf { it > 0 } ?: fallback.y).coerceIn(1, space.grid.rows)
        val page = app.activeScreen.value.takeIf { it in space.screens } ?: space.defaultScreen
        val item = Item(space.nextId, "", type = ItemType.WIDGET, spanX = width, spanY = height)
        val target = event?.let {
            val point = androidx.compose.ui.geometry.Offset(it.rawX, it.rawY)
            geometry?.itemTarget(point, page, item, editing)
        }
        val location = target ?: Cell(page, -1, -1)
        return space.copy(items = space.items + item.copy(cell = location)).arrange().items.first { it.id == item.id }
    }

    private fun bounds(item: Item): Rect {
        val display = geometry ?: return Rect()
        val rect = display.slotBounds(item, editing)
        return Rect(rect.left.roundToInt(), rect.top.roundToInt(), rect.right.roundToInt(), rect.bottom.roundToInt())
    }

    private fun place(extras: Bundle, event: MotionEvent? = null, stackId: Long? = null): Item? {
        val initial = app.load()
        if (initial.locked) return null
        val candidate = candidate(initial.workspace, extras, event)
        val replaceId = extras.getInt("replace_widget_id", -1)
        val replaceType = extras.getInt("replace_widget_type", -1)
        if (stackId != null) {
            val stack = initial.workspace.items.firstOrNull { it.id == stackId && it.isStack } ?: return null
            if (stack.spanX != candidate.spanX || stack.spanY != candidate.spanY ||
                initial.workspace.children(stackId).size >= MAX_STACK_WIDGETS) return null
        }
        val original = initial.workspace.items.firstOrNull {
            replaceId > 0 && it.widgetId == replaceId && it.type == replaceType && it.isWidget
        }
        if (replaceId > 0 && (original == null || candidate.spanX > original.spanX || candidate.spanY > original.spanY)) {
            return null
        }
        val allocated = mutableListOf<Int>()
        val resources = mutableListOf<File>()
        var result: Item? = null
        var committed = false
        try {
            @Suppress("DEPRECATION")
            val cards = extras.getParcelableArray("stack_cards")?.takeIf { it.isNotEmpty() }
                ?.map { it as Bundle } ?: listOf(extras)
            require(cards.size in 1..MAX_STACK_WIDGETS)
            val items = cards.map { data -> build(data, candidate, allocated, resources) }
            app.change { state ->
                if (state.locked || state.mode != initial.mode) return@change state
                val space = state.workspace
                if (stackId != null) {
                    val widget = items.singleOrNull() ?: return@change state
                    val updated = space.addToStack(stackId, widget)
                    if (updated === space) return@change state
                    result = updated.items.first { it.id == space.nextId }
                    return@change state.copy(workspace = updated).selectStackWidget(stackId, space.nextId)
                }
                if (original != null) {
                    if (items.size != 1 || original !in space.items) return@change state
                    var replacement = items.single().copy(id = original.id, cell = original.cell)
                    if (original.cell.container > 0) {
                        replacement = replacement.copy(spanX = original.spanX, spanY = original.spanY)
                    }
                    result = replacement
                    return@change state.copy(workspace = space.copy(items = space.items.map {
                        if (it.id == original.id) replacement else it
                    }))
                }
                val cell = candidate.cell
                val id = space.nextId
                val next = if (items.size == 1) listOf(items.first().copy(id = id, cell = cell)) else {
                    val group = Item(id, "", type = ItemType.STACK, cell = cell, spanX = candidate.spanX, spanY = candidate.spanY)
                    listOf(group) + items.mapIndexed { i, widget ->
                        widget.copy(id = id + i + 1, cell = Cell(-1, i, 0, id))
                    }
                }
                val pages = if (cell.screen in space.screens || cell.container > 0) space.screens else space.screens + cell.screen
                val updated = space.copy(screens = pages, items = space.items + next).arrange()
                result = updated.items.first { it.id == id }
                state.copy(workspace = updated)
            }
            committed = result != null
            result?.takeIf { it.onDesktop }?.let { app.openPage.value = it.cell.screen }
            return result
        } finally {
            allocated.forEach(app::releaseUnusedWidget)
            if (!committed) resources.forEach { it.deleteRecursively() }
        }
    }

    private fun build(data: Bundle, shape: Item, allocated: MutableList<Int>, resources: MutableList<File>): Item {
        val requested = data.getInt("widget_id", -1)
        val widgetType = data.getInt("widget_type", -1)
        val provider = data.getParcelable("widget_info", AppWidgetProviderInfo::class.java)
            ?: requested.takeIf { widgetType == 1 && it > 0 }?.let(manager::getAppWidgetInfo) ?: run {
            val pkg = data.getString("widget_app_package")
            val name = data.getString("widget_info_name")
            if (pkg == null || name == null) null else {
                val component = ComponentName.createRelative(pkg, name)
                manager.installedProviders.firstOrNull { it.provider == component }
            }
        }
        val pkg = data.getString("widget_app_package") ?: provider?.provider?.packageName
        val title = data.getString("widget_title") ?: data.getString("maml_title")
            ?: provider?.loadLabel(app.packageManager) ?: data.getString("widget_app_name").orEmpty()
        val attrs = buildMap {
            data.getString("maml_product_id")?.let { put("product_id", it) }
            put("widgetConfigSpanX", data.getInt("widget_config_span_x", shape.spanX).toString())
            put("widgetConfigSpanY", data.getInt("widget_config_span_y", shape.spanY).toString())
            put("originWidgetId", data.getInt("widget_origin_id", -1).toString())
        }
        val intent = Intent().putExtra("pickerID", data.getString("picker_id"))
            .putExtra("appPackage", pkg).putExtra("appName", data.getString("widget_app_name"))
            .putExtra("source", data.getInt("add_source"))
        if (widgetType == 5) {
            val name = app.getString(R.string.xiaoai_suggestions)
            intent.putExtra("appName", name)
                .putExtra("ver", data.getInt("widget_app_version"))
                .putExtra("verName", data.getString("widget_package_version_name"))
                .putExtra("status", data.getInt("widget_status", 1))
                .putExtra("default_source", data.getInt("default_source"))
                .putExtra("service_delivery_weather_local_id", data.getInt("service_delivery_weather_local_id"))
            return shape.copy(title = name, label = name, type = ItemType.SERVICE_DELIVERY, widgetId = nextLocalId(),
                intent = intent.toUri(0), flags = 160, attributes = attrs)
        }
        if (provider != null) {
            if (data.getBoolean("widget_support_blur")) intent.putExtra("widget_support_blur", true)
            val available = requested > 0 && requested in app.widgetHost.appWidgetIds && !app.ownsWidgetId(requested)
            val existing = if (available) manager.getAppWidgetInfo(requested) else null
            val id = if (existing != null && existing.provider == provider.provider && existing.profile == provider.profile) {
                requested
            } else {
                val fresh = app.widgetHost.allocateAppWidgetId()
                allocated += fresh
                val options = data.getBundle("widgetExtraData")?.let(::Bundle) ?: Bundle()
                val support = provider.miuiMetadata(app)?.getBoolean("supportBackgroundBlur") == true ||
                    data.getBoolean("widget_support_blur")
                app.widgetMaterials.material.value.options(support, options)
                require(manager.bindAppWidgetIdIfAllowed(fresh, provider.profile, provider.provider, options))
                fresh
            }
            return shape.copy(title = title, widgetId = id, provider = provider.provider.flattenToString(),
                profile = app.apps.serial(provider.profile), intent = intent.toUri(0), flags = provider.launcherFlags(app), label = title, attributes = attrs)
        }
        if (widgetType == 3) {
            val gadget = Gadget.from(data.getInt("gadget_id"))
            if (gadget != null && gadget != Gadget.Theme) {
                return shape.copy(title = title, type = ItemType.GADGET, widgetId = gadget.id,
                    intent = intent.toUri(0), attributes = attrs)
            }
        }
        val source = data.getParcelable("maml_uri", Uri::class.java)
            ?: data.getParcelable("gadget_uri", Uri::class.java)
        val product = data.getString("maml_product_id")
        val rights = data.getParcelable("maml_rights_uri", Uri::class.java)
        val config = data.getParcelable("maml_config_uri", Uri::class.java)
        val customEdit = data.getString("maml_custom_edit_uri")
        val price = data.getLong("maml_price_cent", 0L)
        val remote = marketThemeUrl(data.getString("maml_download_url"))?.toString()
        intent.putExtra("mamlVer", data.getInt("maml_version"))
            .putExtra("mamlConfigSpanX", data.getInt("widget_config_span_x").takeIf { it > 0 } ?: shape.spanX)
            .putExtra("mamlConfigSpanY", data.getInt("widget_config_span_y").takeIf { it > 0 } ?: shape.spanY)
            .putExtra("mamlType", data.getString("maml_type"))
            .putExtra("mamlTagCategory", data.getString("maml_tag_category"))
            .putExtra("mamlSize", data.getLong("maml_mtz_file_size", 0L))
            .putExtra("mamlFlag", data.getInt("maml_flag", 0))
            .putExtra("mamlPriceCent", price)
            .putExtra("ver", data.getInt("widget_app_version"))
            .putExtra("verName", data.getString("widget_package_version_name"))
            .putExtra("status", data.getInt("widget_status", 1))
            .putExtra("default_source", data.getInt("default_source"))
            .putExtra("previewLight", data.getString("preview_light_url"))
            .putExtra("previewDark", data.getString("preview_dark_url"))
            .putExtra("iconUri", data.getString("widget_app_icon_preview_url"))
            .putExtra("uri", data.getString("widget_download_uri"))
            .putExtra("mamlCustomEditUri", customEdit)
            .putExtra("mamlEditable", data.getBoolean("maml_editable") || config != null || !customEdit.isNullOrBlank())
        val item = shape.copy(title = data.getString("maml_title") ?: title, type = ItemType.MAML,
            widgetId = nextLocalId(), flags = 160, attributes = attrs)
        val local = if (source == null && !product.isNullOrBlank()) {
            app.load().workspace.items.firstOrNull {
                it.type == ItemType.MAML && it.attributes["product_id"] == product &&
                    (it.parsedIntent()?.getIntExtra("mamlVer", 0) ?: 0) >= data.getInt("maml_version")
            }?.parsedIntent()?.getStringExtra("mamlUri")?.takeIf { it.startsWith("file:") }
        } else null
        val theme = source?.let { uri ->
            val file = if (item.themeProduct != null) {
                app.themeStore.fromPicker(item, intent, uri, rights)?.also { resources += requireNotNull(it.parentFile) }
            } else {
                require(price == 0L && rights == null)
                copyTheme(uri).also { resources += it }
            }
            file?.let { Uri.fromFile(it).toString() }
        } ?: local
        val preview = data.getParcelable("preview_content", Bitmap::class.java)
        val resource = theme ?: remote
        require(resource != null || widgetType == 2 && item.themeProduct != null) { "Missing resources for widget type $widgetType" }
        intent.putExtra("mamlUri", resource)
            .putExtra("open_home.fetchTheme", price == 0L && remote != null && resource == remote)
            .putExtra("open_home.downloadUrl", remote)
        if (config?.scheme == "content") {
            app.contentResolver.openInputStream(config)?.use { input ->
                val configBytes = input.readNBytes(256 * 1024 + 1)
                require(configBytes.size <= 256 * 1024)
                if (configBytes.isNotEmpty()) {
                    val file = item.mamlConfig(app)
                    check(!file.exists())
                    file.writeConfig(configBytes)
                    resources += file
                    runCatching { ThemeScene.readConfiguration(configBytes) }.getOrDefault(emptyMap()).forEach { (name, value) ->
                        intent.putExtra("open_home.config.$name", value)
                    }
                }
            }
        }
        return item.copy(intent = intent.toUri(0), icon = preview?.compressed())
    }

    private fun nextLocalId(): Int {
        val prefs = app.createDeviceProtectedStorageContext().getSharedPreferences("open_maml", Context.MODE_PRIVATE)
        val last = app.lastThemeWidgetId()
        var next = maxOf(last, prefs.getInt("nextId", app.applicationInfo.uid % 100000 * 10000 + 1000))
        val configs = File(app.createDeviceProtectedStorageContext().filesDir, "maml/config")
        do {
            next = Math.incrementExact(next)
        } while (File(configs, "config_$next").exists())
        prefs.edit().putInt("nextId", next).apply()
        return next
    }

    private fun copyTheme(source: Uri): File {
        require(source.scheme == "content")
        val directory = File(app.createDeviceProtectedStorageContext().filesDir, "open_maml").also { it.mkdirs() }
        val file = File.createTempFile("widget-", ".mtz", directory)
        try {
            requireNotNull(app.contentResolver.openInputStream(source)).use { input ->
                copyThemeArchive(input, file)
            }
            return file
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    private companion object {
        const val ASSISTANT = "com.miui.personalassistant"
    }
}
