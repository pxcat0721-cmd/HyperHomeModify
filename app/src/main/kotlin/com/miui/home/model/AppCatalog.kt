package com.miui.home.model

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.Rect
import android.icu.text.AlphabeticIndex
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.getSystemService
import androidx.palette.graphics.Palette
import com.miui.home.BuildConfig
import com.miui.home.home
import java.text.Collator
import java.time.LocalDateTime
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AppKey(val component: ComponentName, val profile: Long) {
    val packageName get() = component.packageName
    val key = "${component.flattenToShortString()}@$profile"
}

data class AppEntry(
    val key: AppKey,
    val title: String,
    val info: LauncherActivityInfo,
    val initial: Char,
    val initials: String,
    val launcherOrder: Int,
) {
    val packageName get() = key.packageName
    val user get() = info.user
    val userId get() = info.applicationInfo.uid / 100000
    val isDualApp get() = userId == 999
    val category get() = info.applicationInfo.category
    val categoryKey = key.component.flattenToString() + "#" + userId

    fun matches(query: String): Boolean = query.isEmpty() || title.contains(query, ignoreCase = true) ||
        packageName.contains(query, ignoreCase = true) || initials.contains(query, ignoreCase = true)

    fun item(id: Long = 0) = Item(
        id, title, Intent.makeMainActivity(key.component).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            putExtra("profile", key.profile.toInt())
        }.toUri(0), profile = key.profile
    )
}

fun Item.parsedIntent(): Intent? = intent?.let { runCatching { Intent.parseUri(it, 0) }.getOrNull() }
fun Item.appKey(): AppKey? = launchKey

fun Item.secondPackage() = intent?.takeIf { "app_pair_package_name" in it }?.let {
    parsedIntent()?.getStringExtra("app_pair_package_name")?.takeIf(String::isNotBlank)
}

@Suppress("DEPRECATION")
internal fun Item.horizontalSplit(): Boolean? = when (val value = parsedIntent()?.extras?.get("app_pair_horizontal_split")) {
    is Boolean -> value
    "true", "1", 1 -> true
    "false", "0", 0 -> false
    else -> null
}
fun Item.packageName(): String? = parsedIntent()?.let {
    it.component?.packageName ?: it.`package` ?: it.getStringExtra("appPackage")?.takeUnless { value -> value == "null" }
} ?: provider?.substringBefore('/')

internal val RETAINED_PACKAGES = setOf("com.android.stk", "com.orange.update")

data class Catalog(
    val entries: List<AppEntry>,
    val suppressed: Set<String> = emptySet(),
    val storedGames: Map<Long, Set<String>> = emptyMap(),
) {
    fun hidden(state: HomeState): Set<String> = if (suppressed.isEmpty()) state.hidden else state.hidden + suppressed

    private val keyed = entries.associateBy { it.key }
    private val packages = entries.groupBy { it.packageName to it.key.profile }

    // A package update can replace its launcher alias. Repair only a unique
    // successor in the same profile, and drop stale duplicate aliases when
    // the successor is already present in the layout.
    internal fun rebindApplications(state: HomeState): HomeState {
        val hidden = state.hidden.toMutableSet()
        val updated = state.updateLayouts { _, space ->
            if (space.items.none { it.type == ItemType.APP && it.appKey()?.let { key -> key !in keyed } == true }) {
                return@updateLayouts space
            }
            val occupied = space.items.mapNotNullTo(hashSetOf()) { it.appKey() }
            val duplicates = mutableSetOf<Long>()
            var changed = false
            val items = space.items.map { item ->
                if (item.type != ItemType.APP || item.isAppPair) return@map item
                val key = item.appKey() ?: return@map item
                if (key in keyed) return@map item
                val replacement = find(key) ?: return@map item
                if (!occupied.add(replacement.key)) {
                    duplicates += item.id
                    return@map item
                }
                val launch = item.parsedIntent() ?: return@map item
                launch.component = replacement.key.component
                if (key.key in state.hidden) {
                    hidden.remove(key.key)
                    hidden += replacement.key.key
                }
                changed = true
                item.copy(intent = launch.toUri(0), title = replacement.title)
            }
            val rebound = if (changed) space.copy(items = items) else space
            if (duplicates.isEmpty()) rebound else rebound.remove(duplicates, compact = false)
        }
        if (hidden == state.hidden) return updated
        return updated.copy(preferences = updated.preferences + (Preference.HIDDEN to hidden.joinToString("\n")))
    }

    // Matches stock LoaderTask.loadShortcut: prune uninstalled or removed app rows
    // while keeping hidden, retained, locked-profile, and disabled packages intact.
    internal fun pruneUnavailableApplications(state: HomeState, retained: (AppKey) -> Boolean): HomeState {
        if (entries.isEmpty()) return state
        val hidden = hidden(state)
        return state.updateLayouts { _, space ->
            val dead = space.items.filter { item ->
                if (item.type != ItemType.APP || item.isAppPair) return@filter false
                val key = item.appKey() ?: return@filter true
                if (key in keyed || key.key in hidden || key.packageName in RETAINED_PACKAGES) return@filter false
                !retained(key)
            }.mapTo(mutableSetOf()) { it.id }
            if (dead.isEmpty()) space else space.remove(dead, compact = false)
        }
    }

    internal fun isVisible(item: Item, hidden: Set<String>): Boolean {
        val key = item.appKey() ?: return item.type != ItemType.APP
        return key.key !in hidden && (item.type != ItemType.APP || key in keyed)
    }

    internal fun isItemVisible(state: HomeState, item: Item, hidden: Set<String> = hidden(state)): Boolean {
        if (item.isWidgetPlaceholder) return false
        if (!isVisible(item, hidden)) return false
        if (item.isFolder) {
            return state.workspace.children(item.id).any { isVisible(it, hidden) }
        }
        return true
    }

    internal fun invisibleIds(state: HomeState): Set<Long> {
        val hidden = hidden(state)
        val space = state.workspace
        val result = hashSetOf<Long>()
        for (item in space.items) {
            if (!isItemVisible(state, item, hidden)) result += item.id
        }
        return result
    }

    internal fun visibleChildren(state: HomeState, container: Long): List<Item> {
        val hidden = hidden(state)
        return state.workspace.children(container).filter { isItemVisible(state, it, hidden) }
    }

    fun find(key: AppKey?): AppEntry? = key?.let {
        keyed[it] ?: packages[it.packageName to it.profile]?.singleOrNull()
    }

    fun resolve(item: Item) = if (item.type == ItemType.PIN_APP) null else find(item.appKey())
    fun first(packageName: String) = entries.firstOrNull { it.packageName == packageName }
    fun pairedWith(item: Item): AppEntry? {
        val name = item.secondPackage() ?: return null
        val user = item.parsedIntent()?.getIntExtra("app_pair_user_id", -1) ?: -1
        return entries.firstOrNull { it.packageName == name && (user < 0 || it.userId == user) }
    }
}

internal val internationalBuild by lazy {
    runCatching { Class.forName("miui.os.Build").getField("IS_INTERNATIONAL_BUILD").getBoolean(null) }
        .getOrDefault(false)
}

internal val foldableDevice by lazy {
    runCatching {
        Class.forName("android.os.SystemProperties").getMethod("getInt", String::class.java, Integer.TYPE)
            .invoke(null, "persist.sys.muiltdisplay_type", 0) == 2
    }.getOrDefault(false)
}

internal fun Context.isLauncherTablet(): Boolean = runCatching {
    Class.forName("miui.os.Build").getField("IS_TABLET").getBoolean(null)
}.getOrElse {
    resources.configuration.smallestScreenWidthDp >= 600 && !foldableDevice &&
        !packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_SENSOR_HINGE_ANGLE)
}

class AppCatalog(private val context: Context) {
    internal val marketIcons by lazy { MarketIcons(context.home) }
    private val excluded by lazy {
        buildSet {
            add(ComponentName("com.google.android.documentsui", "com.android.documentsui.LauncherActivity"))
            if (!internationalBuild) {
                add(ComponentName("com.google.android.gms", "com.google.android.gms.app.settings.GoogleSettingsActivity"))
                add(ComponentName("com.google.android.gms", "com.google.android.gms.common.settings.GoogleSettingsActivity"))
            }
            add(ComponentName("com.qualcomm.qti.modemtestmode", "com.qualcomm.qti.modemtestmode.MbnFileActivate"))
            add(ComponentName("com.google.android.inputmethod.pinyin", "com.google.android.apps.inputmethod.libs.framework.core.LauncherActivity"))
            add(ComponentName("com.opera.max.oem.xiaomi", "com.opera.max.ui.v2.MainActivity"))
            add(ComponentName("com.google.android.inputmethod.latin", "com.android.inputmethod.latin.setup.SetupActivity"))
            if (context.isLauncherTablet() && runCatching {
                    Class.forName("android.os.SystemProperties").getMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
                        .invoke(null, "ro.radio.noril", false) == true
                }.getOrDefault(false)) {
                add(ComponentName("com.android.contacts", "com.android.contacts.activities.TwelveKeyDialer"))
                add(ComponentName("com.android.mms", "com.android.mms.ui.MmsTabActivity"))
            }
        }
    }

    internal fun excludes(component: ComponentName) =
        component in excluded || component.className == "android.app.AppDetailsActivity"
    private val launcher = context.getSystemService<LauncherApps>()!!
    private val users = context.getSystemService<UserManager>()!!
    // Old decodes can finish after a replacement. The activity instance keeps
    // their pixels separate even when the new APK exports the same component.
    private data class IconKey(val app: AppKey, val source: LauncherActivityInfo, val variant: String, val background: Int)
    private val icons = object : LruCache<IconKey, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: IconKey, value: Bitmap) = value.allocationByteCount
    }
    private val iconDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val colors = LruCache<IconKey, Int>(1024)
    internal var iconBackground by mutableIntStateOf(0)
        private set

    internal fun iconBackgroundChanged(color: Int) {
        if (color == iconBackground) return
        colors.evictAll()
        iconBackground = color
    }

    fun scan(): Catalog = scan(null, emptySet())

    internal fun scan(previous: Catalog?, changedPackages: Set<String>): Catalog {
        val locale = Locale.getDefault()
        val collator = Collator.getInstance(locale)
        val alphabet = AlphabeticIndex<String>(locale).addLabels(Locale.ENGLISH).buildImmutableIndex()
        fun firstLetter(label: String): Char {
            val bucket = alphabet.getBucket(alphabet.getBucketIndex(label))
            return bucket?.label?.firstOrNull()?.uppercaseChar()?.takeIf(Char::isLetter) ?: '#'
        }
        val suppressed = mutableSetOf<String>()
        val storedGames = mutableMapOf<Long, Set<String>>()
        val entries = launcher.profiles.flatMap { user ->
            val profile = users.getSerialNumberForUser(user)
            val activities = runCatching { launcher.getActivityList(null, user) }.getOrDefault(emptyList())
            val hidden = activities.firstOrNull()?.let {
                val userId = it.applicationInfo.uid / 100000
                val games = securityPackages("getAllGameStorageApps", userId)
                if (games != null) storedGames[profile] = games
                games.orEmpty() + securityPackages("getAllPrivacyApps", userId).orEmpty()
            }.orEmpty()
            val visible = activities.filterNot { info ->
                val pkg = info.componentName.packageName
                if (pkg in hidden) suppressed.add(AppKey(info.componentName, profile).key)
                pkg == context.packageName || pkg == "com.miui.home" || pkg in hidden || excludes(info.componentName)
            }
            // Re-query membership and privacy rules for every profile. Only
            // unchanged components can reuse their labels and icon sources.
            val retained = previous?.entries?.filter {
                it.user == user && it.key.profile == profile && it.packageName !in changedPackages
            }?.associateBy { it.key.component }.orEmpty()
            visible.mapIndexed { index, info ->
                val old = retained[info.componentName]
                if (old != null) {
                    return@mapIndexed if (old.launcherOrder == index) old else old.copy(launcherOrder = index)
                }
                val label = info.label.toString()
                val initials = buildString {
                    for (ch in label) {
                        if (ch.isLetterOrDigit()) append(if (ch.code < 128) ch.uppercaseChar() else firstLetter(ch.toString()))
                    }
                }
                AppEntry(AppKey(info.componentName, profile), label, info, firstLetter(label), initials, index)
            }
        }.distinctBy { it.key }.sortedWith(compareBy<AppEntry> { it.initial }.thenComparator { a, b -> collator.compare(a.title, b.title) })
        return Catalog(entries, suppressed, storedGames)
    }

    // An unavailable profile must not be mistaken for a successful switch to flat mode.
    private fun securityPackages(method: String, user: Int): Set<String>? {
        if (BuildConfig.FLAVOR != "system") return null
        val service = context.getSystemService("security") ?: return null
        return runCatching {
            val values = service.javaClass.getMethod(method, Integer.TYPE).invoke(service, user) as? List<*>
            values?.filterIsInstance<String>()?.toSet()
        }.getOrNull()
    }

    fun canManageIcon(entry: AppEntry): Boolean = runCatching {
        val metadata = entry.info.applicationInfo.metaData ?: launcher.getApplicationInfo(
            entry.packageName, android.content.pm.PackageManager.GET_META_DATA, entry.user
        ).metaData ?: return false
        val flag = if (internationalBuild) "global_app_hide_enable" else "app_hide_enable"
        val exclusions = metadata.getString("prohibit_hide_activities").orEmpty().split(';')
        metadata.getBoolean(flag) && entry.key.component.className !in exclusions
    }.getOrDefault(false)

    fun invalidate() {
        icons.evictAll()
        colors.evictAll()
    }

    suspend fun colorIndex(entry: AppEntry, now: LocalDateTime): Int {
        val key = cacheKey(entry, now, marketIcons.lookup(entry.packageName), iconBackground)
        colors[key]?.let { return it }
        val image = icon(entry, now) ?: return 0
        return withContext(iconDispatcher) {
            val source = if (image.config == Bitmap.Config.HARDWARE) image.copy(Bitmap.Config.ARGB_8888, false) else image
            val index = source?.let(::paletteIndex) ?: 0
            colors.put(key, index)
            index
        }
    }

    private fun cacheKey(entry: AppEntry, time: LocalDateTime?, rule: MarketIconEntry?, background: Int): IconKey {
        val variant = rule?.id ?: ThemeIcons.timeKey(entry.packageName, time).toString()
        return IconKey(entry.key, entry.info, variant, background)
    }

    fun cachedIcon(entry: AppEntry, time: LocalDateTime?): Bitmap? =
        context.home.trial?.icon(entry) ?: icons[cacheKey(entry, time, marketIcons.lookup(entry.packageName), iconBackground)]

    // PackageManager may stamp a badge directly into a mutable BitmapDrawable.
    // Never pass it the primary profile's cached pixels.
    internal fun badgeIcon(bitmap: Bitmap, user: UserHandle): Bitmap {
        val image = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        image.density = context.resources.displayMetrics.densityDpi
        val base = BitmapDrawable(context.resources, image)
        val result = context.packageManager.getUserBadgedIcon(base, user)
        if (result === base) return image
        if (result is BitmapDrawable) return result.bitmap
        val output = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        result.setBounds(0, 0, image.width, image.height)
        result.draw(Canvas(output))
        return output
    }

    suspend fun icon(entry: AppEntry, time: LocalDateTime?): Bitmap? = withContext(iconDispatcher) {
        context.home.trial?.icon(entry)?.let { return@withContext it }
        val rule = marketIcons.lookup(entry.packageName)
        val background = iconBackground
        val key = cacheKey(entry, time, rule, background)
        icons[key] ?: runCatching {
            val owner = Process.myUserHandle()
            val clone = entry.isDualApp && entry.user != owner
            val primary = if (clone) context.home.catalog.value.find(AppKey(entry.key.component, serial(owner))) else null
            val density = context.resources.displayMetrics.densityDpi
            val image = if (clone || entry.user == owner) {
                val source = primary ?: entry
                val themed = primary?.let { cachedIcon(it, time) }
                    ?: rule?.let { marketIcons.bitmap(it, source.info) }
                    ?: if (background != 0) ThemeIcons.monochrome(context, source.info, background) else null
                val base = themed ?: ThemeIcons.load(context, source.info, time) ?: ThemeIcons.render(source.info.getIcon(density))
                if (clone) runCatching { badgeIcon(base, entry.user) }
                    .getOrElse { entry.info.getBadgedIcon(density).toIconBitmap() }
                else base
            } else {
                val base = ThemeIcons.render(entry.info.getIcon(density))
                runCatching { badgeIcon(base, entry.user) }
                    .getOrElse { entry.info.getBadgedIcon(density).toIconBitmap() }
            }
            image.also { icons.put(key, it) }
        }.getOrNull()
    }

    fun shortcuts(entry: AppEntry): List<ShortcutInfo> {
        if (!launcher.hasShortcutHostPermission()) return emptyList()
        val query = LauncherApps.ShortcutQuery().setPackage(entry.packageName)
            .setActivity(entry.key.component)
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
        return runCatching {
            launcher.getShortcuts(query, entry.user).orEmpty()
                .filter { it.isEnabled && (it.activity == null || it.activity == entry.key.component) }
                .sortedWith(compareByDescending<ShortcutInfo> { it.isDeclaredInManifest }.thenBy { it.rank })
                .take(4)
        }.getOrDefault(emptyList())
    }

    fun shortcutIcon(info: ShortcutInfo): Bitmap? = runCatching {
        launcher.getShortcutIconDrawable(info, context.resources.displayMetrics.densityDpi)?.toIconBitmap()
    }.getOrNull()

    fun launchShortcut(info: ShortcutInfo, bounds: Rect?) {
        launcher.startShortcut(info, bounds, null)
    }

    fun start(item: Item, entry: AppEntry?, bounds: Rect?, options: ActivityOptions?) {
        context.home.trial?.let { trial ->
            if (entry != null) trial.launch(context, entry, bounds, options)
            return
        }
        val target = item.parsedIntent() ?: error("Missing launch intent")
        val user = entry?.user ?: users.getUserForSerialNumber(item.profile) ?: error("Unknown profile")
        val shortcutId = target.getStringExtra("shortcut_id") ?: target.getStringExtra("shortcutId")
        if (item.type == ItemType.DEEP_SHORTCUT && shortcutId != null) {
            val pkg = target.`package` ?: target.component?.packageName ?: error("Missing shortcut package")
            launcher.startShortcut(pkg, shortcutId, bounds, options?.toBundle(), user)
        } else if (item.type == ItemType.APP && entry != null) {
            if (user == Process.myUserHandle()) context.home.mirror.notifyActivity(Intent.makeMainActivity(entry.key.component))
            val link = if (!item.isLargeIcon && item.id > 0) marketIcons.consume(entry) else null
            if (link != null) {
                link.sourceBounds = bounds
                if (runCatching { context.startActivity(link, options?.toBundle()) }.isSuccess) return
            }
            launcher.startMainActivity(entry.key.component, user, bounds, options?.toBundle())
        } else {
            require(user == Process.myUserHandle() && target.component?.packageName != context.packageName)
            target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            target.sourceBounds = bounds
            context.startActivity(target, options?.toBundle())
        }
    }

    fun details(entry: AppEntry, bounds: Rect?) {
        launcher.startAppDetailsActivity(entry.key.component, entry.user, bounds, null)
    }

    fun serial(user: UserHandle) = users.getSerialNumberForUser(user)

    fun isInstalled(packageName: String, user: UserHandle): Boolean = try {
        launcher.getApplicationInfo(packageName, 0, user)
        true
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        false
    } catch (_: SecurityException) {
        // A locked or unavailable profile is not an uninstall.
        true
    }

    internal fun isRetainedActivity(key: AppKey): Boolean {
        if (key.packageName in RETAINED_PACKAGES) return true
        if (key.packageName == context.packageName || key.packageName == "com.miui.home" || excludes(key.component)) {
            return false
        }
        val restored = java.io.File(context.createDeviceProtectedStorageContext().cacheDir, "restore_icons/${key.packageName}.png")
        if (restored.isFile) return true
        val user = users.getUserForSerialNumber(key.profile) ?: return false
        if (!users.isUserUnlocked(user)) return true
        val appInfo = try {
            launcher.getApplicationInfo(key.packageName, 0, user)
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            if (user == Process.myUserHandle()) {
                val external = runCatching {
                    @Suppress("DEPRECATION")
                    context.packageManager.getApplicationInfo(
                        key.packageName,
                        android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES,
                    )
                }.getOrNull()
                if (external != null && (external.flags and android.content.pm.ApplicationInfo.FLAG_EXTERNAL_STORAGE) != 0) {
                    return true
                }
            }
            return false
        } catch (_: SecurityException) {
            return true
        }
        if (!appInfo.enabled || (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_SUSPENDED) != 0) {
            return true
        }
        if (user == Process.myUserHandle()) {
            return try {
                @Suppress("DEPRECATION")
                context.packageManager.getActivityInfo(
                    key.component,
                    android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS,
                )
                true
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                false
            } catch (_: Exception) {
                true
            }
        }
        return true
    }
}

fun Drawable.toIconBitmap(): Bitmap {
    val size = maxOf(intrinsicWidth, intrinsicHeight).coerceIn(144, 256)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val original = copyBounds()
    setBounds(0, 0, size, size)
    draw(Canvas(bitmap))
    bounds = original
    return bitmap
}

/** Match IconPalette's population buckets and its exception for dark icons with a colored glyph. */
private fun paletteIndex(bitmap: Bitmap): Int {
    val swatches = Palette.from(bitmap).clearFilters()
        .addFilter { _, hsl -> hsl[2] > .05f && hsl[2] < .95f }.generate().swatches
    if (swatches.isEmpty()) return 6
    val colors = IntArray(7)
    for (swatch in swatches) {
        val (hue, saturation, lightness) = swatch.hsl
        val group = when {
            lightness > .8f -> continue
            lightness < .2f || saturation < .25f -> 6
            hue <= 28f || hue > 320f -> 1
            hue <= 75f -> 2
            hue <= 180f -> 3
            hue <= 250f -> 4
            else -> 5
        }
        colors[group] += swatch.population
    }
    val color = (5 downTo 1).maxBy { colors[it] }
    return when {
        colors[color] * 3 > colors[6] -> color
        colors[6] > 0 -> 6
        else -> 0
    }
}
