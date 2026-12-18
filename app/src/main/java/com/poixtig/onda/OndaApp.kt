package com.poixtig.onda

import android.app.Application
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
import java.util.concurrent.TimeUnit

class OndaApp : Application(), ImageLoaderFactory {
    lateinit var preferences: OndaPreferences private set
    lateinit var httpClient: OkHttpClient private set
    lateinit var mediaHttpClient: OkHttpClient private set
    private lateinit var coilHttpClient: OkHttpClient
    lateinit var apiClient: BiliApiClient private set
    val lanLogServer = OndaLanLogServer()

    override fun onCreate() {
        super.onCreate()
        Thread {
            runCatching {
                val cutoff = System.currentTimeMillis() - 60L * 60_000L
                java.io.File(cacheDir, "updates/onda-update.apk").takeIf { it.exists() }?.delete()
                cacheDir.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.startsWith("onda-update-") && f.lastModified() < cutoff) f.delete()
                }
            }
        }.start()
        OndaDiagnostics.installCrashHandler(this)
        preferences = OndaPreferences(this)
        val dns = OndaDns { preferences.settings.value.dnsMode }
        val apiPool = ConnectionPool(8, 5, TimeUnit.MINUTES)
        val apiDispatcher = Dispatcher().apply {
            maxRequests = 24
            maxRequestsPerHost = 8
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
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
        apiClient = BiliApiClient(httpClient, preferences)
        OndaDiagnostics.log("App", "Onda v${BuildConfig.VERSION_NAME} started")
        Thread {
            runCatching {
                Thread.sleep(5_000L)
                enforceCacheQuota()
            }
        }.start()
    }

    private fun isManagedCacheFile(f: java.io.File): Boolean =
        f.isFile &&
            !f.name.startsWith("journal") &&
            !f.name.startsWith("onda-update-") &&
            !f.absolutePath.contains("${java.io.File.separator}onda_img_cache${java.io.File.separator}")

    fun getCacheSizeBytes(): Long = runCatching {
        cacheDir.walkTopDown().filter { isManagedCacheFile(it) }.sumOf { it.length() }
    }.getOrDefault(0L)

    fun enforceCacheQuota(): Long {
        val cap = preferences.settings.value.cacheLimitTier.effectiveCapBytes(cacheDir)
        val files = runCatching {
            cacheDir.walkTopDown().filter { isManagedCacheFile(it) }.toMutableList()
        }.getOrDefault(mutableListOf())
        var total = files.sumOf { it.length() }
        if (total <= cap) return total
        val target = (cap * 85L) / 100L
        files.sortBy { it.lastModified() }
        for (f in files) {
            if (total <= target) break
            val len = f.length()
            if (runCatching { f.delete() }.getOrDefault(false)) {
                total = (total - len).coerceAtLeast(0L)
            }
        }
        return total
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
                .directory(cacheDir.resolve("onda_img_cache"))
                .maxSizeBytes(capBytes)
                .build()
        }
        .build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_UI_HIDDEN) {
            runCatching { coil.Coil.imageLoader(this).memoryCache?.clear() }
            OndaDiagnostics.log("Memory", "onTrimMemory level=$level cleared image memory cache")
        }
    }
}
