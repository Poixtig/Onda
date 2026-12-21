package com.poixtig.onda.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class OndaUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val notes: String,
    val apkUrl: String,
    val sourceLabel: String,
    val winnerPrefix: String = "",
    val isBeta: Boolean = false,
    val sha256: String = ""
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
    private const val MAX_MANIFEST_BYTES = 256 * 1024
    private const val MAX_APK_BYTES = 120L * 1024L * 1024L
    private const val MIN_APK_BYTES = 512L * 1024L
    private val SAFE_VERSION_REGEX = Regex("[^a-zA-Z0-9._-]")
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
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

    internal fun isTrustedApkUrl(apkUrl: String): Boolean =
        apkUrl.endsWith(".apk") && (
            apkUrl.startsWith("https://github.com/Poixtig/Onda/releases/download/") ||
                apkUrl.startsWith("https://objects.githubusercontent.com/")
            )

    private fun bytesToHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    private fun readBoundedText(resp: Response, maxBytes: Int): String {
        val body = resp.body ?: error("empty body")
        val cl = body.contentLength()
        if (cl > maxBytes) error("manifest too large ($cl bytes)")
        val buf = ByteArray(4096)
        val out = java.io.ByteArrayOutputStream()
        body.byteStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > maxBytes) error("manifest too large")
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name()).trim()
    }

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

        val ch = Channel<Result<OndaUpdateInfo>>(candidates.size)
        for ((idx, cand) in candidates.withIndex()) {
            val (label, url, prefix) = cand
            launch(Dispatchers.IO) {
                if (idx >= 4) delay(1_200L)
                val res = try {
                    val req = Request.Builder().url(url).get()
                        .header("User-Agent", "Onda/${BuildConfig.VERSION_NAME}")
                        .header("Cache-Control", "no-cache")
                        .build()
                    quick.newCall(req).awaitCancellable().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val bodyText = readBoundedText(resp, MAX_MANIFEST_BYTES)
                        if (!bodyText.startsWith("{")) error("non-JSON response")
                        val obj = JSONObject(bodyText)
                        val code = obj.optInt("versionCode", 0)
                        val ver = obj.optString("versionName").ifBlank { obj.optString("version") }.trim()
                        if (code <= 0 || ver.isBlank()) error("invalid $manifestFile")
                        val notes = obj.optString("releaseNotes")
                            .ifBlank { obj.optString("notes") }
                            .ifBlank { "包含体验优化与问题修复" }
                        val apkUrl = obj.optString("apkUrl").ifBlank { obj.optString("downloadUrl") }.trim()
                        if (!isTrustedApkUrl(apkUrl)) error("untrusted apkUrl")
                        val sha256 = obj.optString("sha256").trim().lowercase(Locale.ROOT)
                        val displayVer = if (isBeta && !ver.contains("beta", true)) "$ver (Beta)" else ver
                        Result.success(OndaUpdateInfo(code, displayVer, notes, apkUrl, label, prefix, isBeta, sha256))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Result.failure(e)
                }
                ch.trySend(res)
            }
        }
        var best: OndaUpdateInfo? = null
        var lastErr: Throwable = IllegalStateException("所有更新镜像均不可用")
        var remaining = candidates.size
        // Wait for first success, then allow a brief grace window if versionCode <= local so a stale CDN cannot mask newer updates.
        while (remaining > 0) {
            val r = if (best == null) {
                ch.receive()
            } else {
                val graceMs = if (best.versionCode > BuildConfig.VERSION_CODE) 250L else 1_800L
                withTimeoutOrNull(graceMs) { ch.receive() } ?: break
            }
            remaining--
            if (r.isSuccess) {
                val info = r.getOrNull() ?: continue
                if (best == null || info.versionCode > best.versionCode) {
                    best = info
                    if (info.winnerPrefix.isNotEmpty()) lastFastPrefix = info.winnerPrefix
                }
            } else {
                lastErr = r.exceptionOrNull() ?: lastErr
            }
        }
        coroutineContext.cancelChildren()
        if (best != null) {
            OndaDiagnostics.log(
                "Update",
                "File=$manifestFile Winner=${best.sourceLabel} remote=${best.versionName}(${best.versionCode}) local=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})"
            )
            Result.success(best)
        } else {
            Result.failure(lastErr)
        }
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
                val ok = try {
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
                        totalFromRange > MIN_APK_BYTES || len > MIN_APK_BYTES
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    false
                }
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

    internal fun updatesDir(context: Context): File =
        File(context.cacheDir, "updates").also { if (!it.exists()) it.mkdirs() }

    suspend fun downloadApk(
        context: Context,
        httpClient: OkHttpClient,
        info: OndaUpdateInfo,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!isTrustedApkUrl(info.apkUrl)) {
            return@withContext Result.failure(IllegalArgumentException("不受信任的安装包地址"))
        }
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

        val dir = updatesDir(context)
        val safeName = info.versionName.replace(SAFE_VERSION_REGEX, "_")
        val partFile = File(dir, "onda-update-$safeName.apk.part")
        val outFile = File(dir, "onda-update-$safeName.apk")

        var lastErr: Throwable = IllegalStateException("下载失败")
        for (prefix in orderedPrefixes) {
            partFile.delete()
            val url = if (prefix.isEmpty()) info.apkUrl else "$prefix${info.apkUrl}"
            val r = try {
                OndaDiagnostics.log("Update", "Downloading via ${prefix.ifBlank { "direct" }}")
                val req = Request.Builder().url(url).get()
                    .header("User-Agent", "Onda/${BuildConfig.VERSION_NAME}")
                    .header("Cache-Control", "no-cache")
                    .build()
                val digest = MessageDigest.getInstance("SHA-256")
                dlClient.newCall(req).awaitCancellable().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val ct = resp.header("Content-Type").orEmpty()
                    if (ct.contains("text/html", true) || ct.contains("text/plain", true)) {
                        error("非 APK 响应 ($ct)")
                    }
                    val body = resp.body ?: error("empty body")
                    val total = body.contentLength()
                    if (total > MAX_APK_BYTES) error("安装包体积超限 ($total bytes)")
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
                                if (n < 0) break
                                if (n == 0) continue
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
                                read += n
                                if (read > MAX_APK_BYTES) error("安装包体积超限")
                                digest.update(buf, 0, n)
                                output.write(buf, 0, n)
                                if (total > 0L) {
                                    val pct = ((read * 100L) / total).toInt().coerceIn(0, 99)
                                    if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                                }
                            }
                        }
                    }
                    val partLen = partFile.length()
                    if (partLen < MIN_APK_BYTES) {
                        partFile.delete()
                        error("安装包体积异常 ($partLen bytes)")
                    }
                    if (info.sha256.isNotBlank()) {
                        val actualSha = bytesToHex(digest.digest())
                        if (!actualSha.equals(info.sha256, ignoreCase = true)) {
                            partFile.delete()
                            error("安装包 SHA-256 校验失败")
                        }
                    }
                    val pkgInfo = runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            context.packageManager.getPackageArchiveInfo(
                                partFile.absolutePath,
                                PackageManager.PackageInfoFlags.of(0)
                            )
                        } else {
                            @Suppress("DEPRECATION")
                            context.packageManager.getPackageArchiveInfo(partFile.absolutePath, 0)
                        }
                    }.getOrNull()
                    if (pkgInfo == null) {
                        partFile.delete()
                        error("安装包解析失败，文件可能已损坏")
                    }
                    if (pkgInfo.packageName != context.packageName) {
                        partFile.delete()
                        error("安装包签名/包名不匹配 (${pkgInfo.packageName})")
                    }
                    val archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        pkgInfo.longVersionCode
                    } else {
                        @Suppress("DEPRECATION")
                        pkgInfo.versionCode.toLong()
                    }
                    if (archiveVersionCode < info.versionCode.toLong()) {
                        partFile.delete()
                        error("安装包版本过旧 ($archiveVersionCode < ${info.versionCode})")
                    }
                    outFile.delete()
                    if (!partFile.renameTo(outFile)) {
                        partFile.copyTo(outFile, overwrite = true)
                        partFile.delete()
                    }
                    onProgress(100)
                    Result.success(outFile)
                }
            } catch (e: CancellationException) {
                partFile.delete()
                throw e
            } catch (e: Throwable) {
                partFile.delete()
                Result.failure(e)
            }
            if (r.isSuccess) return@withContext r
            lastErr = r.exceptionOrNull() ?: lastErr
            OndaDiagnostics.log("Update", "Download fail ${prefix.ifBlank { "direct" }}: ${lastErr.message?.take(60)}")
        }
        Result.failure(lastErr)
    }

    fun launchInstaller(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            runCatching {
                val permIntent = Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(permIntent)
            }.onFailure {
                OndaDiagnostics.log("Update", "Unknown-source settings launch failed: ${it.message}")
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
