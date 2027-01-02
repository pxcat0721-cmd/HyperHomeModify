package com.miui.home.launcher

import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import androidx.core.content.getSystemService
import com.miui.home.HomeApplication
import com.miui.home.R
import com.miui.home.model.Cell
import com.miui.home.model.HomeState
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import com.miui.home.model.packageName
import com.miui.home.model.parsedIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun Item.shortcutId(): String? {
    if (type != ItemType.DEEP_SHORTCUT) return null
    val request = parsedIntent() ?: return null
    return request.getStringExtra("shortcut_id") ?: request.getStringExtra("shortcutId")
}

class PinnedShortcuts(private val app: HomeApplication) {
    private val launcher = app.getSystemService<LauncherApps>()!!
    private val users = app.getSystemService<UserManager>()!!

    fun item(info: ShortcutInfo): Item {
        val request = Intent(Intent.ACTION_MAIN).setPackage(info.`package`).apply {
            component = info.activity
            putExtra("shortcut_id", info.id)
        }
        return Item(0, info.shortLabel?.toString().orEmpty(), request.toUri(0), ItemType.DEEP_SHORTCUT,
            profile = app.apps.serial(info.userHandle), icon = app.apps.shortcutIcon(info)?.compressed())
    }

    fun contains(state: HomeState, item: Item): Boolean {
        val id = item.shortcutId() ?: return false
        return state.workspace.items.any {
            it.profile == item.profile && it.shortcutId() == id && it.packageName() == item.packageName()
        }
    }

    private fun pinned(pkg: String, user: UserHandle): List<ShortcutInfo> {
        val query = LauncherApps.ShortcutQuery().setPackage(pkg)
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
        return requireNotNull(launcher.getShortcuts(query, user))
    }

    fun place(info: ShortcutInfo, target: Cell, combine: Boolean) {
        app.scope.launch {
            var previous: List<String>? = null
            val pkg = info.`package`
            val user = info.userHandle
            try {
                val item = item(info)
                app.change { state ->
                    if (state.locked || contains(state, item)) return@change state
                    val invisible = app.catalog.value.invisibleIds(state)
                    val layout = state.workspace.place(item, target, combine, invisible)
                    if (layout == state.workspace) return@change state
                    val pinned = pinned(pkg, user).map { it.id }
                    if (info.id !in pinned) {
                        launcher.pinShortcuts(pkg, pinned + info.id, user)
                        previous = pinned
                    }
                    state.copy(workspace = layout)
                }
            } catch (error: Exception) {
                previous?.let { ids ->
                    runCatching { launcher.pinShortcuts(pkg, ids, user) }
                        .onFailure { Log.w("HomeShortcuts", "Unable to roll back pinned IDs", it) }
                }
                Log.w("HomeShortcuts", "Cannot pin shortcut", error)
                withContext(Dispatchers.Main) { app.toast(R.string.save_failed) }
            }
        }
    }

    private data class Key(val pkg: String, val profile: Long, val id: String)

    private fun HomeState.keys(): Set<Key> = (sequenceOf(workspace) + savedLayouts.values.asSequence())
        .flatMap { it.items.asSequence() }.mapNotNull { item ->
            val id = item.shortcutId() ?: return@mapNotNull null
            val pkg = item.packageName() ?: return@mapNotNull null
            Key(pkg, item.profile, id)
        }.toSet()

    fun releaseRemoved(before: HomeState, after: HomeState) {
        val old = before.keys()
        if (old.isEmpty()) return
        val removed = old - after.keys()
        if (removed.isEmpty()) return
        app.scope.launch {
            val groups = (removed - app.load().keys()).groupBy { it.pkg to it.profile }
            for ((appId, keys) in groups) {
                val (pkg, profile) = appId
                val user = users.getUserForSerialNumber(profile) ?: continue
                runCatching {
                    val initial = pinned(pkg, user).map { it.id }
                    val retained = initial - keys.map { it.id }.toSet()
                    if (initial != retained) launcher.pinShortcuts(pkg, retained, user)
                }.onFailure { Log.d("HomeShortcuts", "Shortcut owner unavailable") }
            }
        }
    }

    fun refresh(pkg: String, user: UserHandle) {
        val profile = app.apps.serial(user)
        val present = app.state.value?.keys()?.any { it.pkg == pkg && it.profile == profile } == true
        if (!present) return
        app.scope.launch {
            runCatching {
                if (!launcher.hasShortcutHostPermission() || !launcher.isPackageEnabled(pkg, user) ||
                    users.isQuietModeEnabled(user)) return@launch
                val latest = pinned(pkg, user).associate { it.id to item(it) }
                app.change { state ->
                    state.updateLayouts { _, space ->
                        val expired = mutableSetOf<Long>()
                        val entries = space.items.map { old ->
                            val key = old.shortcutId()
                            if (key == null || old.profile != profile || old.packageName() != pkg) return@map old
                            val updated = latest[key]
                            if (updated == null) {
                                expired += old.id
                                old
                            } else {
                                val icon = updated.icon?.takeUnless { it.contentEquals(old.icon) } ?: old.icon
                                old.copy(title = updated.title, intent = updated.intent, icon = icon)
                            }
                        }
                        space.copy(items = entries).remove(expired, state.enabled(com.miui.home.model.Preference.FILL))
                    }
                }
            }.onFailure { Log.w("HomeShortcuts", "Unable to refresh shortcuts", it) }
        }
    }
}
