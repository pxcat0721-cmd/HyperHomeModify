package com.miui.home

import android.app.ActivityOptions
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import com.miui.home.model.AppEntry
import com.miui.home.model.Catalog
import com.miui.home.model.HomeState
import com.miui.home.model.Item
import com.miui.home.recents.RecentTask
import com.miui.home.ui.Interactions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Only the benchmark variant supplies a session. Never translate fixture IDs into WM tasks. */
internal interface HomeTrial {
    val state: MutableStateFlow<HomeState>
    val catalog: StateFlow<Catalog>
    val badges: StateFlow<Map<String, Int>>
    val wallpaper: ImageBitmap
    val tasks: List<RecentTask>
    val liveTasks: Boolean
    val windowSample: ((Float, Float) -> Unit)?
    var ui: Interactions?
    fun icon(entry: AppEntry): Bitmap?
    fun preview(id: Int): Bitmap
    fun dismiss(id: Int): Boolean
    fun canLaunch(entry: AppEntry): Boolean
    fun launch(context: Context, entry: AppEntry, bounds: Rect?, options: ActivityOptions?)
    fun edit(transform: (HomeState) -> HomeState): HomeState
    fun stage(name: String)

    @Composable
    fun Widget(owner: Interactions, item: Item, modifier: Modifier, visible: Boolean)
}
