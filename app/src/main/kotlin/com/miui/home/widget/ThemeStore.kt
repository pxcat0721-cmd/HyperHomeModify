package com.miui.home.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import android.util.LruCache
import com.miui.home.BuildConfig
import com.miui.home.HomeApplication
import com.miui.home.model.Item
import com.miui.home.model.ItemType
import com.miui.home.model.parsedIntent
import com.miui.launcher.overlay.ILauncherOverlay
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val MARKET = "com.android.thememanager"
private const val DOWNLOAD = "com.android.thememanager.ACTION.maml.download"
private const val TAG = "HomeThemes"
private const val AUTH_INTERVAL = 12 * 60 * 60 * 1000L
private const val LAST_CHECK = "key_last_maml_auth_check_time"
private const val INTERVAL = "authority_interval"
private const val REMOVE_RESULTS = "authority_result_for_remove"
private val DEFAULT_REMOVE_RESULTS = setOf("DRM_ERROR_ASSET_NOT_MATCH")
private const val PROVIDER = "content://com.android.thememanager.theme_provider"

/** Match stock MaMlAuthManager: paid widgets strictly require DRM_SUCCESS;
 * free widgets only reject fatal asset mismatches (DRM_ERROR_ASSET_NOT_MATCH
 * by default) and do not block on non-fatal VAID/rights-object mismatches.
 */
internal fun acceptDrmResult(
    paid: Boolean,
    hasRights: Boolean,
    supportsRights: Boolean,
    result: String?,
    removeResults: Set<String> = DEFAULT_REMOVE_RESULTS,
): Boolean {
    if (!hasRights || !supportsRights) return !paid
    if (result == "DRM_SUCCESS") return true
    if (paid) return false
    return result !in removeResults
}

internal data class WidgetRetry(val attempt: Int, val next: Long?, val authorization: Boolean) {
    companion object {
        private val delays = longArrayOf(60_000L, 180_000L, 300_000L)

        fun after(attempt: Int, now: Long, authorization: Boolean): WidgetRetry {
            val delay = if (authorization) null else delays.getOrNull(attempt)
            return WidgetRetry(attempt + 1, delay?.let { now + it }, authorization)
        }
    }
}

private class WidgetAuthorizationException : IllegalStateException("Theme authorization unavailable")

/** Rights and content are a pair. Only publish the directory after Android validates it. */
internal class ThemeStore(private val app: HomeApplication) {
    private val storage = app.createDeviceProtectedStorageContext()
    private val preferences by lazy { storage.getSharedPreferences("open_home_maml", Context.MODE_PRIVATE) }
    private val audit = Mutex()
    private val transfers = Array(16) { Mutex() }
    private val retries = LruCache<String, WidgetRetry>(128)
    private val changes = MutableStateFlow(emptyMap<String, Long>())
    val revisions = changes.asStateFlow()
    private data class Check(val content: Long, val rights: Long, val time: Long, val accepted: Boolean)
    private val checked = LruCache<String, Check>(128)
    private val supportsRights by lazy {
        runCatching {
            app.packageManager.getApplicationInfo(MARKET, PackageManager.GET_META_DATA)
                .metaData?.getBoolean("supportPaidWidget") == true
        }.getOrDefault(false)
    }
    @Volatile
    private var removeResults: Set<String> = DEFAULT_REMOVE_RESULTS
    private val drm by lazy {
        runCatching {
            Class.forName("miui.drm.DrmManager").getMethod("isLegal", Context::class.java, File::class.java, File::class.java)
        }.getOrNull()
    }
    private val drmResults by lazy {
        runCatching {
            @Suppress("UNCHECKED_CAST")
            (Class.forName("miui.drm.DrmManager\$DrmResult").enumConstants as? Array<Enum<*>>)
                ?.associate { it.ordinal to it.name }
        }.getOrNull().orEmpty()
    }

    private val providerUri by lazy { Uri.parse(PROVIDER) }

    private fun provider(method: String, args: Bundle): Bundle? = runCatching {
        app.contentResolver.call(providerUri, method, null, args)
    }.onFailure { Log.w(TAG, "$method unavailable: ${it.javaClass.simpleName}") }.getOrNull()

    private val Intent.isPaid get() = getLongExtra("mamlPriceCent", 0L) > 0L
    private val Intent.supportsAuth get() = getIntExtra("mamlFlag", 0) and 1 == 1

    private fun productLock(product: String) = transfers[product.hashCode() and transfers.lastIndex]

    private fun refresh(product: String) {
        changes.update { versions -> versions + (product to (versions.getOrDefault(product, 0L) + 1L)) }
    }

    fun checkAuthority(overlay: ILauncherOverlay?) {
        if (BuildConfig.FLAVOR != "system") return
        val items = app.state.value?.workspace?.items ?: return
        app.scope.launch(Dispatchers.IO) {
            if (!audit.tryLock()) return@launch
            try {
                if (!supportsRights || !app.getSystemService(UserManager::class.java).isUserUnlocked) return@launch
                val now = System.currentTimeMillis()
                val interval = preferences.getLong(INTERVAL, AUTH_INTERVAL)
                if (now - preferences.getLong(LAST_CHECK, 0L) in 0 until interval) return@launch
                val eligible = items.filter { it.type == ItemType.MAML && it.themeProduct != null }
                    .distinctBy { Triple(it.profile, it.themeProduct, it.parsedIntent()?.getIntExtra("mamlVer", 0)) }
                if (eligible.isEmpty()) return@launch
                val config = runCatching { overlay?.call("authority_config", null, null) }.getOrNull()
                config?.getIntArray(REMOVE_RESULTS)?.let { codes ->
                    val mapped = buildSet { for (code in codes) drmResults[code]?.let(::add) }
                    if (mapped.isNotEmpty() || codes.isEmpty()) removeResults = mapped
                }
                @Suppress("DEPRECATION")
                val next = (config?.get(INTERVAL) as? Number)?.toLong()?.takeIf { it > 0L }
                    ?: if (config == null) interval else 6 * 60 * 60 * 1000L
                for (item in eligible) {
                    val intent = item.parsedIntent() ?: continue
                    if (intent.getIntExtra("status", 0) != 1 && !intent.isPaid && !intent.supportsAuth) continue
                    val product = item.themeProduct ?: continue
                    val changed = productLock(product).withLock {
                        val file = item.installedTheme(app, intent) ?: return@withLock renew(item, intent, product)
                        if (authorized(file, intent, recheck = true)) return@withLock false
                        renew(item, intent, product)
                        true
                    }
                    if (changed) refresh(product)
                }
                preferences.edit().putLong(INTERVAL, next).putLong(LAST_CHECK, now).apply()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(TAG, "Widget validation unavailable: ${error.javaClass.simpleName}")
            } finally {
                audit.unlock()
            }
        }
    }

    fun authorized(archive: File, intent: Intent, recheck: Boolean = false): Boolean {
        val paid = intent.isPaid
        val rights = File(archive.parentFile, archive.nameWithoutExtension + ".right")
        if (!rights.isFile || !supportsRights) {
            return acceptDrmResult(paid, rights.isFile, supportsRights, result = null, removeResults = removeResults)
        }
        val now = SystemClock.elapsedRealtime()
        val contentStamp = archive.lastModified()
        val rightsStamp = rights.lastModified()
        val verified = checked[archive.path]
        if (!recheck && verified != null && verified.content == contentStamp && verified.rights == rightsStamp) {
            val interval = if (verified.accepted) AUTH_INTERVAL else 60_000L
            if (now - verified.time in 0 until interval) return verified.accepted
        }
        val result = runCatching { (drm?.invoke(null, app, archive, rights) as? Enum<*>)?.name }
            .onFailure { Log.w(TAG, "Theme validation unavailable: ${it.javaClass.simpleName}") }.getOrNull()
        if (BuildConfig.DEBUG) Log.d(TAG, "Platform validation: ${result ?: "unavailable"}")
        val accepted = acceptDrmResult(paid, hasRights = true, supportsRights = true, result = result, removeResults = removeResults)
        checked.put(archive.path, Check(contentStamp, rightsStamp, now, accepted))
        return accepted
    }

    private fun copy(uri: Uri, destination: File) {
        require(uri.scheme == "content")
        requireNotNull(app.contentResolver.openInputStream(uri)).use { copyThemeArchive(it, destination) }
    }

    private fun stage(item: Item, intent: Intent, product: String, content: Uri, rights: Uri?, dir: File): File {
        check(dir.mkdirs())
        try {
            val archive = File(dir, "$product.zip")
            copy(content, archive)
            if (rights != null) copy(rights, File(dir, "$product.right"))
            ZipFile(archive).use { zip ->
                require(zip.getEntry("manifest.xml") != null || zip.widgetEntry(app, item.mamlSize(intent)) != null)
            }
            if (!authorized(archive, intent)) throw WidgetAuthorizationException()
            return archive
        } catch (error: Throwable) {
            dir.deleteRecursively()
            throw error
        }
    }

    fun fromPicker(item: Item, intent: Intent, content: Uri, rights: Uri?): File? {
        val product = requireNotNull(item.themeProduct)
        val dir = File(storage.filesDir, "open_maml/widget-${UUID.randomUUID()}")
        retries.remove(cached(item, intent, product).path)
        return try {
            stage(item, intent, product, content, rights, dir)
        } catch (_: WidgetAuthorizationException) {
            // Commit the picker slot and its preview while the market renews
            // the resource. The unverified staging directory is already gone.
            null
        }
    }

    private fun query(method: String, product: String, version: Int = 0): List<Uri> {
        val args = Bundle().apply {
            putString("id", product)
            if (version > 0) putInt("version", version)
        }
        return provider(method, args)?.getStringArrayList("list").orEmpty()
            .map(Uri::parse).filter { it.scheme == "content" }
    }

    fun cached(item: Item, intent: Intent, product: String): File {
        val version = intent.getIntExtra("mamlVer", 0)
        return File(storage.cacheDir, "widget_store/${item.profile}-$product-$version/$product.zip")
    }

    private fun publish(staging: File, target: File): Boolean {
        if (!target.exists()) return staging.renameTo(target)
        val previous = File(target.parentFile, "old-${UUID.randomUUID()}")
        if (!target.renameTo(previous)) return false
        if (!staging.renameTo(target)) {
            previous.renameTo(target)
            return false
        }
        previous.deleteRecursively()
        return true
    }

    private fun renew(item: Item, intent: Intent, product: String): Boolean {
        val runtime = app.mamlRuntime.value ?: return false
        val target = requireNotNull(cached(item, intent, product).parentFile)
        val pending = File(target.parentFile, "renew-${UUID.randomUUID()}")
        try {
            if (!pending.mkdirs()) return false
            val copy = File(pending, "$product.zip")
            val source = item.installedVersion(app, intent, storage.filesDir.canonicalFile, product)
            if (source != null) {
                source.inputStream().use { copyThemeArchive(it, copy) }
                // The market SDK submits both the archive and per-size resource
                // fingerprints. Rebuild its normal folder layout in staging.
                if (!runtime.indexWidget(product, copy)) return false
            } else {
                if (!runtime.importWidget(app, product, pending) || !copy.isFile) return false
                if (authorized(copy, intent)) return publish(pending, target)
            }
            val url = intent.getStringExtra("open_home.downloadUrl") ?: intent.getStringExtra("mamlUri")
            val result = runtime.requestWidgetRights(
                app, product, item.title.ifBlank { item.label ?: product }, marketThemeUrl(url)?.toString(),
                source?.parentFile?.name?.toIntOrNull() ?: intent.getIntExtra("mamlVer", 0),
                intent.getLongExtra("mamlSize", 0L).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), pending,
            )
            if (BuildConfig.DEBUG) Log.d(TAG, "License refresh result: $result")
            if (result == 0) checked.remove(copy.path)
            return result == 0 && (!intent.isPaid || File(pending, "$product.right").isFile) &&
                authorized(copy, intent) && publish(pending, target)
        } catch (error: Exception) {
            Log.w(TAG, "Theme store renewal unavailable: ${error.javaClass.simpleName}")
            return false
        } finally {
            pending.deleteRecursively()
        }
    }

    private fun install(item: Item, intent: Intent, product: String): Boolean {
        val version = intent.getIntExtra("mamlVer", 0)
        val contents = query("queryMamlInfo", product, version)
        if (contents.isEmpty()) return false
        val rights = if (supportsRights) query("queryMamlRight", product) else emptyList()
        if (intent.isPaid && rights.isEmpty()) return false
        val target = requireNotNull(cached(item, intent, product).parentFile)
        var denied = false
        for ((index, uri) in contents.withIndex()) {
            val staging = File(target.parentFile, "download-${UUID.randomUUID()}")
            try {
                stage(item, intent, product, uri, rights.getOrNull(index) ?: rights.firstOrNull(), staging)
                return publish(staging, target)
            } catch (_: WidgetAuthorizationException) {
                denied = true
            } catch (error: Exception) {
                Log.w(TAG, "Cannot install a theme resource: ${error.javaClass.simpleName}")
            } finally {
                staging.deleteRecursively()
            }
        }
        if (denied) throw WidgetAuthorizationException()
        return false
    }

    private suspend fun download(item: Item, intent: Intent, product: String): Boolean {
        val url = marketThemeUrl(intent.getStringExtra("open_home.downloadUrl") ?: intent.getStringExtra("mamlUri"))
            ?: return false
        val paid = intent.isPaid
        if (paid && !supportsRights) return false
        val version = intent.getIntExtra("mamlVer", 0)
        val updates = Channel<Int>(Channel.BUFFERED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getStringExtra("onlineId") != product) return
                if (version > 0 && intent.getIntExtra("version", version) < version) return
                updates.trySend(intent.getIntExtra("state", -1))
            }
        }
        app.registerReceiver(receiver, IntentFilter(DOWNLOAD), Context.RECEIVER_EXPORTED)
        try {
            val method = if (supportsRights) "startDownloadMamlWidgetWithRight" else "startDownloadMamlWidget"
            val args = Bundle().apply {
                putString("id", product)
                putString("title", item.title)
                putString("url", url.toString())
                putInt("version", version)
                putInt("fileSizeKb", intent.getLongExtra("mamlSize", 0L).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())
            }
            val response = provider(method, args)
            if (response == null) return !paid && item.fetchTheme(app, intent) != null
            when (response.getInt("code", -1)) {
                1 -> return install(item, intent, product)
                0 -> Unit
                else -> return false
            }
            while (true) {
                val state = withTimeoutOrNull(60_000L) { updates.receive() } ?: return install(item, intent, product)
                when (state) {
                    2, 5 -> if (install(item, intent, product)) return true
                    3, 4, 6 -> return false
                }
            }
        } finally {
            app.unregisterReceiver(receiver)
            updates.close()
        }
    }

    // Match MamlWidgetGetxController's retry budget across page changes.
    // The caller owns the timer, so hidden pages never wake up to fetch data.
    suspend fun restore(item: Item, manual: Boolean = false): WidgetRetry? = withContext(Dispatchers.IO) {
        val product = item.themeProduct ?: return@withContext null
        val intent = item.parsedIntent() ?: return@withContext null
        if (!app.getSystemService(UserManager::class.java).isUserUnlocked) return@withContext null
        val key = cached(item, intent, product).path
        productLock(product).withLock {
            val last = retries[key]
            var denied = false
            try {
                if (item.installedTheme(app, intent) != null) {
                    if (retries.remove(key) != null) refresh(product)
                    return@withLock null
                }
                if (!manual && last != null && (last.next == null || last.next > SystemClock.elapsedRealtime())) {
                    return@withLock last
                }
                val local = try {
                    supportsRights && renew(item, intent, product) || install(item, intent, product)
                } catch (_: WidgetAuthorizationException) {
                    denied = true
                    false
                }
                if (local || download(item, intent, product)) {
                    retries.remove(key)
                    refresh(product)
                    return@withLock null
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: WidgetAuthorizationException) {
                denied = true
            } catch (error: Exception) {
                Log.w(TAG, "Widget recovery failed: ${error.javaClass.simpleName}")
            }
            val attempt = if (manual) 0 else last?.attempt ?: 0
            WidgetRetry.after(attempt, SystemClock.elapsedRealtime(), denied).also { retries.put(key, it) }
        }
    }
}
