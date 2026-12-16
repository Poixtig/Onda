package com.poixtig.onda.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.poixtig.onda.BuildConfig
import com.poixtig.onda.data.prefs.OndaUpdateChannel
import com.poixtig.onda.diag.OndaDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class OndaUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val notes: String,
    val apkUrl: String,
    val sourceLabel: String,
    val winnerPrefix: String = "",
    val isBeta: Boolean = false
)

private suspend fun Call.awaitCancellable(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}

object OndaUpdater {
    private const val RAW_BASE = "https://raw.githubusercontent.com/Poixtig/Onda/main/"
    private val MIRROR_PREFIXES = listOf(
        "gh-proxy.org" to "https://gh-proxy.org/",
        "hk.gh-proxy.org" to "https://hk.gh-proxy.org/",
        "cdn.gh-proxy.org" to "https://cdn.gh-proxy.org/",
        "edgeone.gh-proxy.org" to "https://edgeone.gh-proxy.org/",
        "gh-proxy.com" to "https://gh-proxy.com/",
        "gh-proxy.net" to "https://gh-proxy.net/",
        "ghfast.top" to "https://ghfast.top/",
        "ghproxy.net" to "https://ghproxy.net/",
        "ghproxy.cc" to "https://ghproxy.cc/",
        "mirror.ghproxy.com" to "https://mirror.ghproxy.com/",
        "gh.llkk.cc" to "https://gh.llkk.cc/",
        "gh.ddlc.top" to "https://gh.ddlc.top/",
        "github.moeyy.xyz" to "https://github.moeyy.xyz/",
        "GitHub 直连" to ""
    )

    @Volatile
    private var lastFastPrefix: String = "https://gh-proxy.org/"

    private suspend fun raceManifest(
        quick: OkHttpClient,
        manifestFile: String,
        isBeta: Boolean
    ): Result<OndaUpdateInfo> = coroutineScope {
        val rawUrl = "$RAW_BASE$manifestFile"
        val candidates = buildList {
            for ((label, prefix) in MIRROR_PREFIXES) {
                val url = if (prefix.isEmpty()) rawUrl else "$prefix$rawUrl"
                add(Triple(label, url, prefix))
            }
            add(Triple("jsDelivr CDN", "https://cdn.jsdelivr.net/gh/Poixtig/Onda@main/$manifestFile", ""))
            add(Triple("Fastly jsDelivr", "https://fastly.jsdelivr.net/gh/Poixtig/Onda@main/$manifestFile", ""))
        }

        val wonOnce = java.util.concurrent.atomic.AtomicBoolean(false)
        val ch = Channel<Result<OndaUpdateInfo>>(candidates.size)
        for ((idx, cand) in candidates.withIndex()) {
            val (label, url, prefix) = cand
            launch(Dispatchers.IO) {
                if (idx >= 4) delay(1_200L)
                val res = runCatching {
                    val req = Request.Builder().url(url).get()
                        .header("User-Agent", "Onda/${BuildConfig.VERSION_NAME}")
                        .header("Cache-Control", "no-cache")
                        .build()
                    quick.newCall(req).awaitCancellable().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val bodyText = resp.body?.string().orEmpty().trim()
                        if (!bodyText.startsWith("{")) error("non-JSON response")
                        val obj = JSONObject(bodyText)
                        val code = obj.optInt("versionCode", 0)
                        val ver = obj.optString("versionName").ifBlank { obj.optString("version") }.trim()
                        if (code <= 0 || ver.isBlank()) error("invalid $manifestFile")
                        val notes = obj.optString("releaseNotes")
                            .ifBlank { obj.optString("notes") }
                            .ifBlank { "包含体验优化与问题修复" }
                        val apkUrl = obj.optString("apkUrl").ifBlank { obj.optString("downloadUrl") }.trim()
                        val isTrustedApk = apkUrl.endsWith(".apk") && (
                            apkUrl.startsWith("https://github.com/Poixtig/Onda/releases/download/") ||
                                apkUrl.startsWith("https://objects.githubusercontent.com/")
                            )
                        if (!isTrustedApk) error("untrusted apkUrl")
                        if (wonOnce.compareAndSet(false, true)) {
                            if (prefix.isNotEmpty()) lastFastPrefix = prefix
                            OndaDiagnostics.log(
                                "Update",
                                "File=$manifestFile Winner=$label remote=$ver($code) local=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})"
                            )
                        }
                        val displayVer = if (isBeta && !ver.contains("beta", true)) "$ver (Beta)" else ver
                        OndaUpdateInfo(code, displayVer, notes, apkUrl, label, prefix, isBeta)
                    }
                }
                ch.trySend(res)
            }
        }
        var lastErr: Throwable = IllegalStateException("所有更新镜像均不可用")
        repeat(candidates.size) {
            val r = ch.receive()
            if (r.isSuccess) {
                coroutineContext.cancelChildren()
                return@coroutineScope r
            } else {
                lastErr = r.exceptionOrNull() ?: lastErr
            }
        }
        Result.failure(lastErr)
    }

    /** Dual-channel parallel race: Stable checks latest.json; Beta checks both beta.json & latest.json picking highest versionCode. */
    suspend fun checkLatest(
        httpClient: OkHttpClient,
        channel: OndaUpdateChannel = OndaUpdateChannel.STABLE
    ): Result<OndaUpdateInfo?> = withContext(Dispatchers.IO) {
        val quick = httpClient.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
        val chosen: OndaUpdateInfo = if (channel == OndaUpdateChannel.BETA) {
            coroutineScope {
                val sDef = async { raceManifest(quick, "latest.json", isBeta = false) }
                val bDef = async { raceManifest(quick, "beta.json", isBeta = true) }
                val s = sDef.await().getOrNull()
                val b = bDef.await().getOrNull()
                when {
                    s != null && b != null -> if (b.versionCode > s.versionCode) b else s
                    b != null -> b
                    s != null -> s
                    else -> null
                }
            } ?: return@withContext Result.failure(IllegalStateException("所有更新镜像均不可用"))
        } else {
            raceManifest(quick, "latest.json", isBeta = false)
                .getOrElse { return@withContext Result.failure(it) }
        }
        Result.success(if (chosen.versionCode > BuildConfig.VERSION_CODE) chosen else null)
    }

    private suspend fun probeFastestPrefix(httpClient: OkHttpClient, canonicalApkUrl: String): String? = coroutineScope {
        val probeClient = httpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        val ch = Channel<String?>(MIRROR_PREFIXES.size)
        for ((idx, item) in MIRROR_PREFIXES.withIndex()) {
            val (label, prefix) = item
            launch(Dispatchers.IO) {
                if (idx >= 4) delay(900L)
                val url = if (prefix.isEmpty()) canonicalApkUrl else "$prefix$canonicalApkUrl"
                val ok = runCatching {
                    val req = Request.Builder().url(url).get()
                        .header("Range", "bytes=0-0")
                        .header("User-Agent", "Onda/${BuildConfig.VERSION_NAME}")
                        .header("Cache-Control", "no-cache")
                        .build()
                    probeClient.newCall(req).awaitCancellable().use { resp ->
                        if (resp.code != 200 && resp.code != 206) return@use false
                        val ct = resp.header("Content-Type").orEmpty()
                        if (ct.contains("text/html", true) || ct.contains("text/plain", true)) return@use false
                        val totalFromRange = resp.header("Content-Range")
                            ?.substringAfterLast("/")?.toLongOrNull() ?: -1L
                        val len = resp.body?.contentLength() ?: -1L
                        totalFromRange > 500_000L || (resp.code == 206 && len == 1L) || len > 500_000L
                    }
                }.getOrDefault(false)
                if (ok) OndaDiagnostics.log("Update", "APK probe winner candidate=$label")
                ch.trySend(if (ok) prefix else null)
            }
        }
        repeat(MIRROR_PREFIXES.size) {
            val winner = ch.receive()
            if (winner != null) {
                coroutineContext.cancelChildren()
                return@coroutineScope winner
            }
        }
        null
    }

    suspend fun downloadApk(
        context: Context,
        httpClient: OkHttpClient,
        info: OndaUpdateInfo,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val fastestPrefix = probeFastestPrefix(httpClient, info.apkUrl)
        val orderedPrefixes = LinkedHashSet<String>().apply {
            fastestPrefix?.let { add(it) }
            if (info.winnerPrefix.isNotEmpty()) add(info.winnerPrefix)
            if (lastFastPrefix.isNotEmpty()) add(lastFastPrefix)
            for ((_, p) in MIRROR_PREFIXES) add(p)
        }.toList()

        val dlClient = httpClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()

        val safeName = info.versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val partFile = File(context.cacheDir, "onda-update-$safeName.apk.part")
        val outFile = File(context.cacheDir, "onda-update-$safeName.apk")

        var lastErr: Throwable = IllegalStateException("下载失败")
        for (prefix in orderedPrefixes) {
            partFile.delete()
            val url = if (prefix.isEmpty()) info.apkUrl else "$prefix${info.apkUrl}"
            val r = runCatching {
                OndaDiagnostics.log("Update", "Downloading via ${prefix.ifBlank { "direct" }}")
                val req = Request.Builder().url(url).get()
                    .header("User-Agent", "Onda/${BuildConfig.VERSION_NAME}")
                    .header("Cache-Control", "no-cache")
                    .build()
                dlClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val ct = resp.header("Content-Type").orEmpty()
                    if (ct.contains("text/html", true) || ct.contains("text/plain", true)) {
                        error("非 APK 响应 ($ct)")
                    }
                    val body = resp.body ?: error("empty body")
                    val total = body.contentLength()
                    var headerChecked = false
                    val headerBytes = ByteArray(2)
                    var headerFill = 0
                    body.byteStream().use { input ->
                        partFile.outputStream().use { output ->
                            val buf = ByteArray(32768)
                            var read = 0L
                            var lastPct = -1
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n <= 0) break
                                if (!headerChecked) {
                                    val need = minOf(2 - headerFill, n)
                                    System.arraycopy(buf, 0, headerBytes, headerFill, need)
                                    headerFill += need
                                    if (headerFill == 2) {
                                        if (headerBytes[0] != 0x50.toByte() || headerBytes[1] != 0x4B.toByte()) {
                                            error("APK 文件头校验失败")
                                        }
                                        headerChecked = true
                                    }
                                }
                                output.write(buf, 0, n)
                                read += n
                                if (total > 0L) {
                                    val pct = ((read * 100L) / total).toInt().coerceIn(0, 99)
                                    if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                                }
                            }
                        }
                    }
                    if (partFile.length() < 500_000L) error("APK 文件不完整")
                    outFile.delete()
                    if (partFile.length() < 512L * 1024L) {
                        partFile.delete()
                        error("安装包体积异常 (${partFile.length()} bytes)")
                    }
                    val pkgInfo = runCatching {
                        context.packageManager.getPackageArchiveInfo(partFile.absolutePath, 0)
                    }.getOrNull()
                    if (pkgInfo != null && pkgInfo.packageName != context.packageName) {
                        partFile.delete()
                        error("安装包签名/包名不匹配 (${pkgInfo.packageName})")
                    }
                    if (!partFile.renameTo(outFile)) {
                        partFile.copyTo(outFile, overwrite = true)
                        partFile.delete()
                    }
                    onProgress(100)
                    outFile
                }
            }
            if (r.isSuccess) return@withContext r
            val ex = r.exceptionOrNull()
            if (ex is CancellationException) throw ex
            lastErr = ex ?: lastErr
            OndaDiagnostics.log("Update", "Download fail ${prefix.ifBlank { "direct" }}: ${lastErr.message?.take(60)}")
        }
        Result.failure(lastErr)
    }

    fun launchInstaller(context: Context, apkFile: File): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            runCatching {
                val permIntent = Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(permIntent)
            }
            OndaDiagnostics.log("Update", "Guided user to grant REQUEST_INSTALL_PACKAGES")
            return false
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.onFailure {
            OndaDiagnostics.log("Update", "launchInstaller failed: ${it.message}")
        }.getOrDefault(false)
    }
}
