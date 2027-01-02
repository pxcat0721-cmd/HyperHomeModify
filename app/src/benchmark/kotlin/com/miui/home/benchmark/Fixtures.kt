package com.miui.home.benchmark

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.miui.home.HomeTrial
import com.miui.home.launcher.badgeKey
import com.miui.home.model.*
import com.miui.home.recents.RecentTask
import com.miui.home.ui.Interactions
import com.miui.home.ui.pressScale
import com.miui.home.widget.SystemMamlWidget
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class Fixtures(
    val case: Case,
    val theme: Appearance,
    val tablet: Boolean,
    private val template: AppEntry,
    val width: Int,
    val height: Int,
    private val images: Images,
) : HomeTrial {
    override var ui: Interactions? = null
    override val liveTasks = case.live
    fun warmup() = Fixtures(case.copy(cycles = if (case.route == "X02" || case.route == "X03") 2 else 1),
        theme, tablet, template, width, height, images)
    val events = ConcurrentLinkedQueue<Pair<Long, String>>()
    private val gate = if (case.phase == 0) null else CountDownLatch(1)
    @Volatile private var measuring = false
    @Volatile private var sourceArea = Float.NaN
    private var targetArea = 0f
    override val windowSample: ((Float, Float) -> Unit)? = gate?.let { signal ->
        { w, h ->
            if (measuring) {
                // Closing starts at the live hand-off pose, frequently far below fullscreen.
                if (sourceArea.isNaN()) sourceArea = w * h
                val progress = ((w * h - sourceArea) / (targetArea - sourceArea)).coerceIn(0f, 1f)
                if (progress * 100 >= kotlin.math.abs(case.phase)) {
                    measuring = false
                    stage("phase.cross.${(progress * 1000).toInt()}")
                    signal.countDown()
                }
            }
        }
    }

    fun awaitPhase() = gate?.await(5, TimeUnit.SECONDS) == true
    fun abortPhase() = gate?.countDown()

    fun switch(key: String, value: String) {
        require(key == Preference.MODE)
        edit { before -> requireNotNull(before.setting(key, value)) }
        stage("switch.$value")
    }

    override fun stage(name: String) {
        if (gate != null && gate.count != 0L && name.startsWith("motion.")) {
            val requested = if (case.phase > 0) name.endsWith(".OpenIcon")
                else name.endsWith(".SwipeHome") || name.endsWith(".CloseToHome")
            if (requested) {
                val side = ui?.geometry?.icon ?: 0f
                targetArea = if (case.phase > 0) (width * height).toFloat() else side * side
                sourceArea = Float.NaN
            }
            measuring = requested
        }
        events.add(SystemClock.elapsedRealtimeNanos() to name)
    }

    private val entries = List(if (case.layout == "L" || case.layout == "M+") 1024 else 384) { index ->
        val pkg = slots.getOrNull(index) ?: "io.github.neoruaa.sample.p$index"
        val title = when {
            index < 4 -> ('A' + index).toString()
            index in 120..131 -> "Bench12-$index"
            else -> ('A' + index % 26).toString() + "-" + index.toString().padStart(3, '0')
        }
        AppEntry(AppKey(ComponentName(pkg, CANVAS), template.key.profile), title, template.info,
            title.first(), title, index)
    }
    override val catalog = MutableStateFlow(Catalog(entries))
    override val badges = MutableStateFlow(entries.filter { it.launcherOrder % 8 < 2 }.associate {
        badgeKey(it.packageName, it.key.profile) to listOf(1, 9, 99, 100)[it.launcherOrder / 8 % 4]
    })
    override val wallpaper = images.wallpaper
    private val cards = MutableList(case.tasks) { index ->
        val entry = entries[index]
        RecentTask(index + 1, entry.key.component, entry.title, entry, systemLocked = case.mixed && index % 8 == 0)
    }
    override val tasks get() = synchronized(cards) { cards.toList() }
    override fun dismiss(id: Int): Boolean {
        val removed = synchronized(cards) { cards.removeAll { it.id == id && !it.systemLocked } }
        if (removed) stage("dismiss.$id")
        return removed
    }

    override fun canLaunch(entry: AppEntry) = case.live && entry.packageName in slots
    override fun launch(context: Context, entry: AppEntry, bounds: android.graphics.Rect?, options: ActivityOptions?) {
        if (!canLaunch(entry)) return
        stage("launch." + entry.launcherOrder)
        val intent = Intent().setComponent(entry.key.component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            .putExtra("orientation", case.orientation)
        intent.sourceBounds = bounds
        try {
            context.startActivity(intent, options?.toBundle())
        } catch (failure: RuntimeException) {
            stage("launchFailure." + failure.javaClass.simpleName)
            throw failure
        }
    }

    @Synchronized
    override fun edit(transform: (HomeState) -> HomeState): HomeState {
        val before = state.value
        val next = transform(before)
        if (next.preferences != before.preferences) {
            for (stack in next.workspace.items.filter { it.isStack }) {
                if (next.stackTop(stack.id)?.id != before.stackTop(stack.id)?.id) stage("stack.${stack.id}")
            }
        }
        state.value = next
        return next
    }

    override fun icon(entry: AppEntry) = if (entry.packageName.startsWith("io.github.neoruaa.")) {
        images.icon(entry.launcherOrder)
    } else null

    override fun preview(id: Int): Bitmap {
        val landscape = case.mixed && id % 8 == 2
        val w = if (landscape) height else width
        val h = if (landscape) width else height
        return images.panel(w / 2, h / 2, id, case.mixed)
    }

    private val grid = if (tablet && width > height) Grid(6, 4, 4) else Grid(4, 6, 4)
    val center = if (case.layout == "L" || case.route.startsWith("I") || case.route == "Y01") 1L else 2L
    val pages = if (case.layout == "L") 9 else if (case.route.startsWith("I")) 1 else 3
    private val items = mutableListOf<Item>()
    private var index = 4
    private var nextId = 1000L
    val anchors = linkedMapOf<String, Item>()
    private fun add(key: String, item: Item) {
        items.add(item)
        anchors[key] = item
    }

    private fun populate(page: Long) {
        val current = page == center
        val layout = when {
            case.layout == "L" -> listOf("I", "F", "S", "M")[(page.toInt() - 1) % 4]
            current -> case.layout
            else -> "I"
        }
        val mixed = layout.startsWith("M")
        val occupied = hashSetOf<Pair<Int, Int>>()
        fun occupy(x: Int, y: Int, w: Int, h: Int) {
            for (i in x until x + w) for (j in y until y + h) {
                check(i < grid.columns && j < grid.rows && occupied.add(i to j))
            }
        }
        fun stack(id: Int, x: Int, y: Int) {
            val count = if (layout == "M+") 10 else case.depth
            val stack = Item(nextId++, "S$id", type = ItemType.STACK, cell = Cell(page, x, y), spanX = 2, spanY = 2)
            occupy(x, y, 2, 2)
            add("S$page.$id", stack)
            repeat(count) { rank ->
                items.add(Item(nextId++, "S$id-$rank", type = ItemType.MAML,
                    cell = Cell(page, rank, 0, stack.id), spanX = 2, spanY = 2))
            }
        }
        fun folder(id: Int, x: Int, y: Int) {
            val style = case.folderStyle
            val folder = Item(nextId++, "F$id", type = style.type, cell = Cell(page, x, y),
                spanX = style.columnsOnGrid(tablet), spanY = style.rowsOnGrid(tablet))
            occupy(x, y, folder.spanX, folder.spanY)
            add("F$page.$id", folder)
            val count = when (layout) {
                "M+" -> 36
                "M" -> 12
                else -> case.members
            }
            repeat(count) { rank ->
                val source = if (case.layout == "F" && case.live && id == 1 && rank == 0) 0 else index++
                items.add(entries[source].item(nextId++).copy(cell = Cell(page, rank, 0, folder.id)))
            }
        }
        if (layout == "F") repeat(case.folders) { folder(it + 1, it % 4, it / 4) }
        if (mixed) {
            occupy(0, 0, 2, 2)
            val source = if (case.route == "W06") images.maml(case.updateHz) else null
            add("W$page", Item(nextId++, "W", source, type = ItemType.MAML, widgetId = -1006,
                cell = Cell(page, 0, 0), spanX = 2, spanY = 2))
            repeat(4) { folder(it + 1, 2 + it % 2, it / 2) }
        }
        if (layout == "S" || mixed || layout == "E") {
            val n = if (mixed) 2 else if (layout == "E") 1 else case.groups
            repeat(n) {
                val x = (it % 2) * 2
                val y = if (mixed || layout == "E") 2 else (it / 2) * 2
                stack(it + 1, x, y)
            }
        }
        for (y in 0 until grid.rows) for (x in 0 until grid.columns) {
            if (x to y in occupied) continue
            val slot = if (grid.rows == 4) (if (x == 4) y else -1) else (if (y == 4) x else -1)
            val app = current && slot in 0..3 && !(case.live && layout == "F" && slot == 0)
            if (!app && (mixed && y == 5 || case.layout == "E" && (x >= 2 || y >= 2))) continue
            val entry = entries[if (app && case.route != "A02") slot else index++]
            add(if (app) ('A' + slot).toString() else "p$page.$x.$y", entry.item(nextId++).copy(cell = Cell(page, x, y)))
        }
    }

    override val state: MutableStateFlow<HomeState>
    init {
        val screens = (1L..pages.toLong()).toList()
        screens.forEach(::populate)
        repeat(4) {
            val entry = entries[if (case.route == "A02") it else index++]
            add("dock$it", entry.item(nextId++).copy(cell = Cell(it.toLong(), it, 0, HOTSEAT)))
        }
        val workspace = Workspace(grid, screens, items.toList(), center)
        val prefs = mapOf(
            Preference.MODE to if (case.route.startsWith("D")) "drawer" else "desktop",
            Preference.ASSISTANT to (case.route == "Y01").toString(),
            Preference.EFFECT to case.effect,
            Preference.RECENTS to when (case.style) {
                "waterfall" -> "vertical"
                "default", "ios_deck" -> "stack"
                else -> case.style
            },
            Preference.RECENTS_IOS_STYLE to (case.style == "ios_deck").toString(),
            Preference.BLURRED to tasks.filter { case.mixed && it.id % 8 in listOf(3, 6) }.joinToString("\n") { it.packageName },
            Preference.LEGACY_WATERFALL to (case.style == "waterfall").toString(),
        )
        state = MutableStateFlow(HomeState(workspace, prefs))
    }

    @Composable
    override fun Widget(owner: Interactions, item: Item, modifier: Modifier, visible: Boolean) {
        if (case.route == "W06" && item.widgetId == -1006) {
            SystemMamlWidget(owner, item, modifier, pageVisible = visible) { _, _ -> }
            return
        }
        val image = remember(item.id) { images.panel(320, 320, item.id.toInt(), false).asImageBitmap() }
        val shape = remember { com.kyant.capsule.ContinuousRoundedRectangle(24.dp) }
        Image(image, null, modifier.clip(shape).pressScale {
            if (case.route == "W05") {
                val intent = android.content.Intent().setComponent(entries.first().key.component)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                owner.activity.widgetLaunch?.open(item, intent)
            }
        }, contentScale = ContentScale.Crop)
    }
}

internal class Images(private val context: Context) {
    private val archives = mutableMapOf<Int, File>()

    fun maml(hz: Int): String {
        val file = archives.getOrPut(hz) {
            val dir = File(context.createDeviceProtectedStorageContext().filesDir, "open_maml")
            dir.mkdirs()
            val path = File.createTempFile("benchmark-", ".zip", dir)
            val xml = """
                <Widget screenWidth="1080" width="440" height="440" version="2" frameRate="$hz">
                    <Rectangle w="440" h="440" cornerRadius="85" fillColor="#FF20417A" />
                    <Circle x="112" y="114" r="52" fillColor="#FFFBDB6A" />
                    <Rectangle x="50" y="240" w="340" h="32" cornerRadius="16" fillColor="#558AC8FF" />
                    <Rectangle x="50" y="240" w="164" h="32" cornerRadius="16" fillColor="#FFFFFFFF" />
                    <Rectangle x="50" y="310" w="246" h="32" cornerRadius="16" fillColor="#FF73ADF7" />
                </Widget>
            """.trimIndent()
            ZipOutputStream(path.outputStream()).use {
                it.putNextEntry(ZipEntry("manifest.xml"))
                it.write(xml.toByteArray())
                it.closeEntry()
            }
            path
        }
        return Intent().putExtra("mamlUri", Uri.fromFile(file).toString()).toUri(0)
    }

    fun release() {
        archives.values.forEach { it.delete() }
        archives.clear()
        icons.evictAll()
    }

    private val icons = LruCache<Int, Bitmap>(128)
    private fun color(id: Int) = Color.HSVToColor(floatArrayOf(((id * 137 + SEED) % 360).toFloat(), .72f, .89f))

    val wallpaper = Bitmap.createBitmap(1080, 2160, Bitmap.Config.ARGB_8888).apply {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 1080f, 2160f, 0xff0d2e58.toInt(), 0xff814470.toInt(), Shader.TileMode.CLAMP)
        val canvas = Canvas(this)
        canvas.drawPaint(paint)
        paint.shader = null
        paint.color = 0x28ffffff
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5f
        repeat(86) { canvas.drawCircle(930f, 800f, 60f + it * 21f, paint) }
    }.asImageBitmap()

    fun icon(index: Int): Bitmap = icons[index] ?: Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888).apply {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val canvas = Canvas(this)
        paint.shader = LinearGradient(0f, 0f, 140f, 192f, color(index), color(index + 8), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(0f, 0f, 192f, 192f, 44f, 44f, paint)
        paint.shader = null
        paint.color = Color.WHITE
        canvas.rotate((index % 8) * 11f, 96f, 96f)
        when (index % 4) {
            0 -> canvas.drawCircle(96f, 96f, 49f, paint)
            1 -> canvas.drawRoundRect(41f, 48f, 151f, 144f, 15f, 15f, paint)
            2 -> repeat(6) { canvas.drawRect(41f + it * 20, 55f, 50f + it * 20, 137f, paint) }
            else -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 18f
                canvas.drawCircle(96f, 96f, 47f, paint)
            }
        }
        icons.put(index, this)
    }

    fun panel(w: Int, h: Int, id: Int, mixed: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(color(id))
        if (mixed && id % 8 == 5) return bitmap
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.WHITE
        canvas.drawCircle(.18f * w, .18f * h, .09f * minOf(w, h), paint)
        val count = if (w == h) 4 else 10
        repeat(count) { row ->
            val y = (.32f + .6f * row / count) * h
            val edge = (.63f + ((id + row) % 6) * .05f) * w
            canvas.drawRoundRect(.09f * w, y, edge, y + .28f / count * h, w / 45f, w / 45f, paint)
        }
        return bitmap
    }
}
