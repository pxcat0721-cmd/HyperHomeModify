package com.miui.home.benchmark

import com.miui.home.model.FolderStyle
import com.miui.home.model.Preference

internal const val PROTOCOL = "home-v2"
internal const val SEED = 0x4F4D4831
internal val slots = ('a'..'d').map { "io.github.neoruaa.fixture.$it" }
internal const val CANVAS = "io.github.neoruaa.fixture.CanvasActivity"

internal data class Appearance(val key: String, val recents: List<String>, val library: Boolean = false)

internal val appearances = listOf(
    Appearance("miuix", listOf("stack", "horizontal", "vertical", "waterfall", "ios_deck")),
)

internal data class Case(
    val route: String,
    val layout: String = "I",
    val style: String = "default",
    val tasks: Int = 8,
    val groups: Int = 4,
    val depth: Int = 4,
    val folders: Int = 8,
    val members: Int = 18,
    val folderStyle: FolderStyle = FolderStyle.Small,
    val gap: Int = 176,
    val next: Int = 96,
    val cycles: Int = 1,
    val effect: String = "slide",
    val mixed: Boolean = false,
    val idleMs: Int = 0,
    val updateHz: Int = 0,
    val orientation: Int = -1,
    val phase: Int = 0,
    val edge: Int = 0,
) {
    val live get() = route.startsWith("A") || route.startsWith("X") || route in listOf("F04", "W05", "R06")
    val key get() = listOf(route, layout, style, "T$tasks", "S$groups-$depth",
        "F$folders-$members", folderStyle.name, "g$gap", "d$next", cycles, effect,
        if (mixed) "mixed" else "plain", idleMs, "hz$updateHz", "rot$orientation", "phase$phase", "edge$edge").joinToString(".")
}

internal object Plan {
    val suites = listOf("smoke", "pr", "interrupt", "full", "energy", "stability", "confirm", "system")

    private val smoke = listOf(
        Case("P01"), Case("F01", "F"), Case("W01", "S"),
        Case("A01", tasks = 4), Case("R01"), Case("X02", tasks = 4, cycles = 4),
    )

    private fun pressure(route: String, g: Int = 176, d: Int = 96) =
        Case(route, if (route == "X03") "M+" else "I", tasks = 4, gap = g, next = d, cycles = 24)

    private fun overview(theme: Appearance, tablet: Boolean, add: (Case) -> Unit) {
        val styles = if (tablet) listOf("grid") else theme.recents
        for (style in styles) {
            for (count in listOf(0, 1, 2, 8)) add(Case("R01", style = style, tasks = count))
            for (count in listOf(8, 24, 48)) {
                for (mixed in listOf(false, true)) {
                    add(Case("R02", style = style, tasks = count, mixed = mixed, cycles = 6))
                }
            }
            for (route in listOf("R03", "R05", "R08")) add(Case(route, style = style))
            if (!theme.library && !tablet) add(Case("R04", style = style, mixed = true))
        }
        if (!theme.library && !tablet) {
            for (count in listOf(1, 2, 8)) {
                for (style in listOf("vertical", "waterfall")) add(Case("R07", style = style, tasks = count))
            }
        }
        add(Case("R06", tasks = 4))
    }

    private fun interruptions() = buildList {
        for (route in listOf("X01", "X02", "X03")) {
            for (g in listOf(96, 176, 320)) {
                for (d in listOf(48, 96, 192)) add(pressure(route, g, d))
            }
        }
        for (ms in listOf(48, 96, 192)) {
            add(Case("X04", tasks = 4, next = ms))
            add(Case("X05", "F", tasks = 4, next = ms))
        }
        for (percent in listOf(25, 50, 75)) {
            add(Case("X06", tasks = 4, phase = percent))
            add(Case("X06", tasks = 4, phase = -percent))
        }
        add(Case("X07", tasks = 4))
    }

    fun cases(suite: String, theme: Appearance, tablet: Boolean, selection: String = ""): List<Case> {
        val pr = listOf(
            Case("P01", cycles = 6), Case("P01", "M+", cycles = 6), Case("F01", "F", cycles = 6),
            Case("W01", "S", cycles = 3), Case("W02", "S", depth = 10, cycles = 12),
            Case("E01", "E", cycles = 4), Case("A01", tasks = 4, cycles = 6), Case("R01"),
            Case("R02", cycles = 6), pressure("X01"), pressure("X02"), pressure("X03"),
        )
        val cases = when (suite) {
            "smoke" -> smoke
            "pr" -> pr
            "interrupt" -> interruptions()
            "system" -> buildList {
                if (!tablet) for (direction in listOf(-1, 1)) add(Case("A05", tasks = 4, edge = direction))
                add(Case("Y01", cycles = 4))
                for (direction in listOf(-1, 1)) add(Case("Y02", edge = direction))
            }
            "energy" -> listOf("I", "M", "M+").map { Case("N01", it, idleMs = 180000) } +
                listOf(Case("P01"), Case("F01", "F"), Case("W01", "S"), pressure("X02").copy(layout = "M+"))
            "stability" -> listOf(pr[1], pr[2], pr[4], pr[8].copy(tasks = 24), pr.last())
            "full", "confirm" -> buildList {
                addAll(smoke)
                addAll(pr)
                add(Case("P02", "L"))
                add(Case("P03", "M", cycles = 6))
                add(Case("P05", "M"))
                add(Case("N04", "M", cycles = 50))
                if (!theme.library) {
                    for (effect in Preference.pageEffects.values) add(Case("P04", effect = effect))
                }
                for (count in listOf(1, 4, 8)) {
                    for (members in listOf(3, 9, 18, 36)) add(Case("F02", "F", folders = count, members = members))
                }
                if (!theme.library) {
                    for (size in FolderStyle.choices(tablet)) add(Case("F03", "F", folderStyle = size, folders = 1))
                }
                add(Case("F04", "F", tasks = 4))
                add(Case("F05", "F", cycles = 6))
                for (groups in listOf(1, 2, 4)) {
                    for (depth in listOf(2, 4, 10)) add(Case("W02", "S", groups = groups, depth = depth, cycles = 12))
                }
                add(Case("W03", "S", depth = 10))
                if (!theme.library) add(Case("W04", "S", depth = 10))
                add(Case("W05", "M", tasks = 4, cycles = 4))
                for (hz in listOf(0, 1, 30)) add(Case("W06", "M", updateHz = hz))
                add(Case("E02", "E"))
                add(Case("E03", "E"))
                add(Case("E04", "M"))
                add(Case("A01", "M", tasks = 4, cycles = 6))
                add(Case("A02", tasks = 4))
                add(Case("A03", tasks = 4))
                if (!tablet) {
                    add(Case("A04", tasks = 4, orientation = 0))
                    add(Case("A04", tasks = 4, orientation = 8))
                }
                add(Case("A07", tasks = 4))
                overview(theme, tablet) { add(it) }
                addAll(interruptions())
                if (theme.library) {
                    add(Case("I01", cycles = 6))
                    add(Case("I02"))
                    add(Case("I03"))
                } else {
                    add(Case("D01", cycles = 6))
                    add(Case("D02"))
                    add(Case("D03"))
                }
            }.distinct()
            else -> error("Unknown suite")
        }
        if (selection.isEmpty()) return cases
        val selected = selection.split(',').toSet()
        return cases.filter { it.route in selected || it.key in selected }
    }
}
