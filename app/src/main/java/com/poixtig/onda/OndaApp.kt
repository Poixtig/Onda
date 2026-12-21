package com.poixtig.onda

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.poixtig.onda.data.api.BiliApiClient
import com.poixtig.onda.data.api.OndaDns
import com.poixtig.onda.data.prefs.OndaPreferences
import com.poixtig.onda.diag.OndaDiagnostics
import com.poixtig.onda.diag.OndaLanLogServer
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class OndaApp : Application(), ImageLoaderFactory {
    lateinit var preferences: OndaPreferences private set
    lateinit var httpClient: OkHttpClient private set
    lateinit var mediaHttpClient: OkHttpClient private set
    private lateinit var coilHttpClient: OkHttpClient
    lateinit var apiClient: BiliApiClient private set
    val lanLogServer = OndaLanLogServer()
    private val bgExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "onda-bg-maint").apply { isDaemon = true }
    }

    override fun onCreate() {
        super.onCreate()
        OndaDiagnostics.installCrashHandler(this)
        preferences = OndaPreferences(this)
        val dns = OndaDns { preferences.settings.value.dnsMode }
        val apiPool = ConnectionPool(8, 5, TimeUnit.MINUTES)
        val apiDispatcher = Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 6
        }
        httpClient = OkHttpClient.Builder()
            .connectionPool(apiPool)
            .dispatcher(apiDispatcher)
            .dns(dns)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
        val mediaPool = ConnectionPool(6, 5, TimeUnit.MINUTES)
        val mediaDispatcher = Dispatcher().apply {
            maxRequests = 16
            maxRequestsPerHost = 8
        }
        mediaHttpClient = OkHttpClient.Builder()
            .connectionPool(mediaPool)
            .dispatcher(mediaDispatcher)
            .dns(dns)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
        val imageDispatcher = Dispatcher().apply {
            maxRequests = 6
            maxRequestsPerHost = 3
        }
        val imagePool = ConnectionPool(4, 3, TimeUnit.MINUTES)
        coilHttpClient = httpClient.newBuilder()
            .connectionPool(imagePool)
            .dispatcher(imageDispatcher)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
        apiClient = BiliApiClient(httpClient, preferences)
        OndaDiagnostics.log("App", "Onda v${BuildConfig.VERSION_NAME} started")
        bgExecutor.execute {
            runCatching {
                val cutoff = System.currentTimeMillis() - 60L * 60_000L
                val updatesDir = File(cacheDir, "updates")
                updatesDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.startsWith("onda-update-") && f.lastModified() < cutoff) f.delete()
                }
                cacheDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.startsWith("onda-update-") && f.lastModified() < cutoff) f.delete()
                }
            }
        }
        bgExecutor.schedule({ runCatching { enforceCacheQuota() } }, 5L, TimeUnit.SECONDS)
    }

    private fun isManagedCacheFile(f: File): Boolean =
        f.isFile && !f.name.startsWith("journal") && !f.name.startsWith("onda-update-")

    private fun imgCacheDir(): File = File(cacheDir, "onda_img_cache")

    fun getCacheSizeBytes(): Long = runCatching {
        val other = cacheDir.walkTopDown()
            .onEnter { it.name != "onda_img_cache" && it.name != "updates" }
            .filter { isManagedCacheFile(it) }
            .sumOf { it.length() }
        val imgDir = imgCacheDir()
        val imgBytes = if (imgDir.exists()) {
            imgDir.walkTopDown()
                .filter { it.isFile && !it.name.startsWith("journal") }
                .sumOf { it.length() }
        } else 0L
        other + imgBytes
    }.getOrDefault(0L)

    fun enforceCacheQuota(): Long {
        val cap = preferences.settings.value.cacheLimitTier.effectiveCapBytes(cacheDir)
        val imgBytes = runCatching {
            val imgDir = imgCacheDir()
            if (imgDir.exists()) imgDir.walkTopDown().filter { it.isFile && !it.name.startsWith("journal") }.sumOf { it.length() } else 0L
        }.getOrDefault(0L)
        val entries = runCatching {
            cacheDir.walkTopDown()
                .onEnter { it.name != "onda_img_cache" && it.name != "updates" }
                .filter { isManagedCacheFile(it) }
                .map { Triple(it, it.length(), it.lastModified()) }
                .toMutableList()
        }.getOrDefault(mutableListOf())
        var otherTotal = entries.sumOf { it.second }
        if (otherTotal + imgBytes <= cap) return otherTotal + imgBytes
        val targetOther = ((cap * 85L) / 100L - imgBytes).coerceAtLeast(0L)
        entries.sortBy { it.third }
        for ((f, len, _) in entries) {
            if (otherTotal <= targetOther) break
            if (runCatching { f.delete() }.getOrDefault(false)) {
                otherTotal = (otherTotal - len).coerceAtLeast(0L)
            }
        }
        return otherTotal + imgBytes
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(coilHttpClient)
        .bitmapConfig(Bitmap.Config.RGB_565)
        .crossfade(false)
        .respectCacheHeaders(false)
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(0.14)
                .build()
        }
        .diskCache {
            val capBytes = preferences.settings.value.cacheLimitTier.effectiveCapBytes(cacheDir)
            DiskCache.Builder()
                .directory(imgCacheDir())
                .maxSizeBytes(capBytes)
                .build()
        }
        .build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == 15 /* TRIM_MEMORY_RUNNING_CRITICAL */) {
            runCatching { coil.Coil.imageLoader(this).memoryCache?.clear() }
            OndaDiagnostics.log("Memory", "onTrimMemory level=$level cleared image memory cache")
        }
    }
}
