package com.miui.home.provider

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle

class DumpLogProvider : HomeProvider() {
    private fun summary(): String {
        val data = app.load()
        return buildString {
            appendLine("grid=${data.workspace.grid}")
            appendLine("mode=${data.mode}")
            appendLine("screens=${data.workspace.screens.size}")
            appendLine("items=${data.workspace.items.size}")
            appendLine("visible=${app.visible.value}")
            appendLine("resumed=${app.resumed}")
            appendLine("focused=${app.launcherFocused}")
            appendLine("overview=${app.overview.value}")
            appendLine("inline=${app.overviewMotion.inline}")
            appendLine("swipeActive=${app.transitions.gestures?.active == true}")
            appendLine("systemUiFlags=${app.systemUiFlags.value}")
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(arrayOf("log")).apply { addRow(arrayOf(summary())) }

    override fun call(method: String, arg: String?, extras: Bundle?) = Bundle().apply {
        putString("log", summary())
    }
}
