package com.miui.home.benchmark

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.miui.home.model.Preference
import com.miui.home.ui.FolderLayout
import com.miui.home.ui.Interactions
import com.miui.home.ui.folderCellBounds
import org.json.JSONArray
import kotlin.math.max
import kotlin.math.roundToInt

/** Coordinates are resolved once before measurement. All event times are absolute offsets in ms. */
internal class Trajectory(private val data: Fixtures, private val ui: Interactions) {
    private val spec = data.case
    private val geometry = ui.geometry
    private val width = geometry.size.width.toFloat()
    private val height = geometry.size.height.toFloat()
    private val density = geometry.density
    private val rtl = ui.activity.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
    private val commands = JSONArray()
    private var t = 0
    private val grid get() = spec.style == "vertical" || spec.style == "waterfall"

    fun script(): JSONArray {
        if (spec.idleMs > 0) waitFor(spec.idleMs)
        else repeat(spec.cycles) { cycle -> route(cycle) }
        return commands
    }

    val duration get() = t
    private fun waitFor(ms: Int) { t += ms }
    private fun switch(key: String, value: String) {
        commands.put(JSONArray().put(t).put("switch").put(key).put(value))
        waitFor(1200)
    }
    private fun point(x: Float, y: Float) = Offset(
        width * (if (rtl) 1 - x else x),
        geometry.status + (height - geometry.status - geometry.navigation) * y,
    )
    private fun bar(x: Float = .5f) = Offset(x * width, height - 4 * density)
    private fun bounds(key: String): Rect {
        val item = data.anchors.getValue(key)
        return ui.workspaceBounds(item) ?: geometry.slotBounds(item, false)
    }
    private fun touch(start: Offset, vararg steps: Pair<Int, Offset>, second: Pair<Offset, Offset>? = null) {
        val row = JSONArray().put(t).put("touch")
        fun append(p: Offset) {
            row.put(p.x.roundToInt().coerceIn(1, width.toInt() - 2))
            row.put(p.y.roundToInt().coerceIn(1, height.toInt() - 2))
        }
        append(start)
        if (second != null) {
            if (steps.size == 2) t += 32
            row.put(2)
            append(second.first)
            append(second.second)
        } else row.put(1)
        for ((ms, target) in steps) {
            require(ms > 0)
            row.put(ms)
            append(target)
            t += ms
        }
        commands.put(row)
    }
    private fun tap(p: Offset, hold: Int = 48) = touch(p, hold to p)
    private fun key(code: Int) {
        commands.put(JSONArray().put(t).put("key").put(code))
        waitFor(48)
    }
    private fun back() = key(4)
    private fun home() = key(3)
    private fun page(reverse: Boolean = false) {
        val start = if (reverse) .18f else .82f
        touch(point(start, .52f), 240 to point(1 - start, .52f))
    }
    private fun up() = touch(bar(), 144 to point(.5f, .61f))
    private fun overview() = touch(bar(), 288 to point(.5f, .55f), 320 to point(.5f, .55f))
    private fun scroll(reverse: Boolean = false) {
        val first = if (grid) point(.29f, .74f) else point(.76f, .53f)
        val last = if (grid) point(.29f, .28f) else point(.24f, .53f)
        if (reverse) touch(last, 224 to first) else touch(first, 224 to last)
    }
    private fun stepStack(index: Int, reverse: Boolean) {
        val card = bounds("S${data.center}.$index")
        val distance = max(120 * density, card.height * .68f) * (if (reverse) -1f else 1f)
        val start = card.center + Offset(0f, card.height * if (reverse) -.34f else .34f)
        touch(start, 112 to (start - Offset(0f, distance)))
    }
    private fun folder(index: Int = 1) {
        val rect = bounds("F${data.center}.$index")
        val tapAt = if (spec.folderStyle == com.miui.home.model.FolderStyle.Small) rect.center
            else rect.topLeft + Offset(rect.width * .82f, rect.height * .82f)
        tap(tapAt)
    }
    private fun launch(slot: Int = 0) = tap(bounds(('A' + slot).toString()).center)
    private fun firstFolderApp(): Offset {
        val folder = data.anchors.getValue("F${data.center}.1")
        val center = geometry.top + (folder.cell.y + folder.spanY * .5f) * geometry.rowHeight
        val layout = FolderLayout(geometry, geometry.unit, center, spec.members, keyboard = 0)
        val left = (width - layout.gridWidth) * .5f
        val grid = Rect(left, layout.gridTop, left + layout.gridWidth, layout.gridTop + layout.gridHeight)
        return folderCellBounds(grid, 0, layout.columns, layout.stride, geometry.icon, 0f, rtl, layout.iconInset).center
    }
    private fun closeFolder() = tap(point(.5f, .06f))
    private fun revealDrawer() = touch(point(.5f, .76f), 256 to point(.5f, .27f))
    private fun route(cycle: Int) {
        when (spec.route) {
            "P01", "P04", "W06" -> {
                page()
                waitFor(if (spec.route == "W06") 20000 else 480)
                page(true)
                waitFor(480)
            }
            "P02" -> for (reverse in listOf(false, true)) repeat(8) {
                page(reverse)
                waitFor(80)
            }
            "P03" -> {
                touch(point(.82f, .52f), 136 to point(.43f, .52f), 96 to point(.79f, .52f), 48 to point(.79f, .52f))
                waitFor(96)
                page()
                waitFor(64)
                page(true)
                waitFor(560)
            }
            "P05", "N04" -> {
                if (spec.route == "P05") {
                    for (mode in listOf("drawer", "desktop", "elderlyMan", "desktop")) switch(Preference.MODE, mode)
                } else {
                    switch(Preference.MODE, "drawer")
                    switch(Preference.MODE, "desktop")
                }
                if (spec.route == "N04" && cycle + 1 in listOf(10, 25, 50)) waitFor(10000)
            }
            "F01", "F02", "F03" -> {
                for (index in listOf(1, spec.folders).distinct().take(if (spec.route == "F02") 2 else 1)) {
                    folder(index)
                    if (spec.route == "F03") {
                        waitFor(120)
                        touch(point(.55f, .78f), 240 to point(.55f, .23f))
                    }
                    waitFor(800)
                    closeFolder()
                    waitFor(800)
                }
            }
            "F04", "X05" -> {
                folder()
                waitFor(800)
                tap(firstFolderApp())
                waitFor(960)
                up()
                waitFor(spec.next)
                closeFolder()
                waitFor(spec.next)
                page()
            }
            "F05" -> {
                folder()
                waitFor(640)
                closeFolder()
                waitFor(80)
                folder()
                waitFor(160)
                closeFolder()
                waitFor(720)
            }
            "W01" -> for (id in 1..spec.groups) {
                stepStack(id, false)
                waitFor(400)
                stepStack(id, true)
                waitFor(400)
            }
            "W02" -> {
                stepStack(1, false)
                waitFor(80)
                if (cycle == spec.cycles - 1) repeat(spec.cycles) {
                    stepStack(1, true)
                    waitFor(80)
                }
            }
            "W03", "W04" -> {
                val rect = bounds("S${data.center}.3")
                val start = rect.center
                if (spec.route == "W03") {
                    touch(start, 152 to start.copy(y = start.y - .42f * rect.height),
                        120 to start.copy(y = start.y - .06f * rect.height), 80 to start)
                    waitFor(80)
                    stepStack(3, true)
                } else {
                    val end = start.copy(y = start.y - rect.height * 1.8f)
                    touch(start, 520 to end, 320 to end)
                    waitFor(800)
                    back()
                }
            }
            "E01" -> {
                val end = point(.43f, .47f)
                touch(point(.22f, .38f), 224 to end, 64 to end,
                    second = point(.78f, .62f) to point(.57f, .53f))
                waitFor(720)
                page()
                waitFor(480)
                page(true)
                waitFor(480)
                back()
                waitFor(680)
            }
            "E02", "E03" -> {
                val start = bounds(if (spec.route == "E02") "A" else "S${data.center}.1").center
                touch(start, 640 to start, 240 to start, 480 to start, 200 to point(.75f, .34f),
                    second = point(.82f, .27f) to point(.18f, .27f))
                waitFor(720)
                back()
            }
            "E04" -> for (key in listOf("A", "F${data.center}.1", "W${data.center}", "S${data.center}.1")) {
                tap(bounds(key).center, 640)
                waitFor(640)
                back()
                waitFor(640)
            }
            "A01", "A02", "W05" -> {
                when (spec.route) {
                    "A02" -> tap(bounds("dock0").center)
                    "W05" -> tap(bounds("W${data.center}").center)
                    else -> launch()
                }
                waitFor(960)
                up()
                waitFor(960)
            }
            "A04" -> {
                launch()
                waitFor(1500)
                val w = maxOf(width, height)
                val h = minOf(width, height)
                touch(Offset(w * .5f, h - 4 * density), 144 to Offset(w * .5f, h * .49f))
            }
            "A03" -> {
                launch()
                waitFor(960)
                for (left in listOf(true, false)) {
                    val end = Offset(if (left) 6 * density else width - 6 * density, height * .52f)
                    touch(end, 200 to Offset(width * if (left) .28f else .72f, height * .45f),
                        160 to end, 64 to end)
                    waitFor(800)
                }
                touch(Offset(4 * density, height * .52f), 312 to Offset(width * .52f, height * .45f))
            }
            "A05" -> {
                launch()
                waitFor(1200)
                val middle = point(.5f, .50f)
                val corner = point(if (spec.edge < 0) .10f else .90f, .09f)
                touch(bar(), 280 to middle, 176 to middle, 288 to corner, 176 to corner)
                waitFor(1300)
                home()
            }
            "A07" -> {
                launch()
                waitFor(960)
                up()
                waitFor(960)
                launch(1)
                waitFor(960)
                repeat(6) {
                    touch(bar(.27f), 176 to bar(.73f))
                    waitFor(320)
                    touch(bar(.73f), 176 to bar(.27f))
                    waitFor(320)
                }
                home()
            }
            "R01", "R07", "R08" -> repeat(if (spec.route == "R08") 2 else 1) {
                overview()
                waitFor(800)
                home()
                waitFor(960)
            }
            "R04" -> {
                overview()
                waitFor(800)
                tap(Offset(width * .5f, height - geometry.navigation - 46 * density))
                waitFor(1200)
                home()
            }
            "R06" -> {
                launch()
                waitFor(960)
                overview()
                waitFor(720)
                tap(point(.5f, .50f))
                waitFor(144)
                up()
                waitFor(96)
                overview()
                waitFor(800)
                home()
            }
            "R02" -> {
                if (cycle == 0) {
                    overview()
                    waitFor(800)
                }
                scroll()
                waitFor(256)
                scroll(true)
                waitFor(256)
                if (cycle == spec.cycles - 1) home()
            }
            "R03" -> {
                overview()
                waitFor(800)
                if (grid) touch(point(.72f, .43f), 160 to point(.98f, .43f))
                else touch(point(.5f, .50f), 160 to point(.5f, .07f))
                waitFor(1000)
                home()
            }
            "R05" -> {
                val held = point(.5f, .55f)
                touch(bar(), 288 to held, 320 to held, 224 to bar(), 80 to bar())
                waitFor(960)
                val end = point(.5f, .59f)
                touch(bar(), 288 to held, 320 to held, 112 to end, 80 to end)
                waitFor(800)
                home()
            }
            "X01", "X02", "X03" -> {
                val count = when (spec.route) {
                    "X01" -> 1
                    "X02" -> 2
                    else -> 4
                }
                launch(cycle % count)
                waitFor(spec.gap)
                up()
                if (cycle + 1 < spec.cycles) waitFor(spec.next)
            }
            "X04" -> {
                launch()
                waitFor(800)
                up()
                waitFor(spec.next)
                page()
            }
            "X06" -> {
                launch()
                if (spec.phase < 0) {
                    waitFor(960)
                    up()
                    launch(1)
                    waitFor(960)
                }
                up()
                waitFor(1000)
            }
            "X07" -> {
                overview()
                waitFor(640)
                scroll()
                waitFor(96)
                tap(point(.5f, .5f))
                waitFor(176)
                up()
                waitFor(96)
                launch(1)
                waitFor(176)
                up()
            }
            "Y01" -> {
                page(true)
                waitFor(800)
                page()
                waitFor(800)
            }
            "Y02" -> {
                val x = if (spec.edge < 0) .22f else .78f
                touch(Offset(width * x, 2 * density), 288 to Offset(width * x, .65f * height))
                waitFor(720)
                up()
                waitFor(960)
                home()
            }
            "D01", "I01" -> {
                if (cycle == 0 || spec.route == "I01") {
                    if (spec.route == "D01") revealDrawer() else page()
                    waitFor(720)
                }
                touch(point(.5f, .78f), 256 to point(.5f, .19f))
                waitFor(400)
                touch(point(.5f, .19f), 256 to point(.5f, .78f))
                waitFor(400)
                if (spec.route == "I01") page(true) else if (cycle == spec.cycles - 1) back()
                waitFor(640)
            }
            "D02", "D03", "I02", "I03" -> {
                if (data.theme.library) page() else revealDrawer()
                waitFor(720)
                when (spec.route) {
                    "D02" -> tap(point(.36f, .079f))
                    "I03" -> tap(point(.20f, .25f), 640)
                    else -> tap(point(.5f, if (data.theme.library) .09f else .953f))
                }
                waitFor(800)
                back()
                waitFor(640)
                home()
            }
            else -> error("Unknown trajectory")
        }
    }

}
