package com.poixtig.onda.diag

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.poixtig.onda.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.ArrayDeque

object OndaDiagnostics {
    private const val MAX_LINES = 600
    private val ring = ArrayDeque<String>(MAX_LINES + 10)
    private val startElapsedMs = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
    @Volatile var lastCrash: String = ""
    @Volatile private var crashFile: File? = null
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun installCrashHandler(context: Context? = null) {
        if (context != null) {
            val f = File(context.filesDir, "onda_last_crash.txt")
            crashFile = f
            if (f.exists()) {
                val raw = runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("")
                val curVerTag = "VersionCode=${com.poixtig.onda.BuildConfig.VERSION_CODE}"
                if (raw.startsWith(curVerTag)) {
                    lastCrash = raw
                } else {
                    // Auto-clear stale crash report from older app versions
                    lastCrash = ""
                    runCatching { f.delete() }
                }
            }
        }
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
            val trace = "VersionCode=${com.poixtig.onda.BuildConfig.VERSION_CODE} | Time=$ts | Thread=${t.name}\n${e.stackTraceToString().take(3500)}"
            lastCrash = trace
            runCatching { crashFile?.writeText(trace, Charsets.UTF_8) }
            log("Crash", "${e.javaClass.simpleName}: ${e.message}")
            prev?.uncaughtException(t, e)
        }
    }

    fun log(tag: String, msg: String) {
        val th = Thread.currentThread().name.take(16)
        synchronized(ring) {
            val line = "${fmt.format(Date())} [$tag][$th] $msg"
            if (ring.size >= MAX_LINES) ring.removeFirst()
            ring.addLast(line)
        }
    }

    fun logError(tag: String, msg: String, err: Throwable) {
        val cause = err.cause?.let { " -> ${it.javaClass.simpleName}: ${it.message}" }.orEmpty()
        log(tag, "ERR $msg | ${err.javaClass.simpleName}: ${err.message}$cause")
    }

    fun recentLines(): List<String> = synchronized(ring) { ring.toList() }

    fun computeQoeSummary(lines: List<String>): String {
        var starts = 0; var errors = 0; var masks = 0; var sponsors = 0
        var ttffSum = 0L; var ttffCount = 0
        for (l in lines) {
            if (l.contains("[Player]") && l.contains("Start qn=")) starts++
            if (l.contains("[Player]") && l.contains("Error ")) errors++
            if (l.contains("[Player]") && l.contains("FirstFrame ")) {
                val ms = l.substringAfter("FirstFrame ").substringBefore("ms").toLongOrNull()
                if (ms != null && ms > 0L) { ttffSum += ms; ttffCount++ }
            }
            if (l.contains("[WebMask]") && l.contains("Found mask")) masks++
            if (l.contains("[SponsorBlock]") && l.contains("Found ")) sponsors++
        }
        val avgTtff = if (ttffCount > 0) "${ttffSum / ttffCount}ms" else "n/a"
        return "starts=$starts errors=$errors avgTtff=$avgTtff webMasks=$masks sponsorHits=$sponsors"
    }

    fun buildReport(): String = buildString {
        val rt = Runtime.getRuntime()
        val maxMb = rt.maxMemory() / (1024 * 1024)
        val totalMb = rt.totalMemory() / (1024 * 1024)
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val upSec = (SystemClock.elapsedRealtime() - startElapsedMs) / 1000L
        appendLine("================ Onda 诊断报告 ================")
        appendLine("应用版本 : v${BuildConfig.VERSION_NAME} (versionCode=${BuildConfig.VERSION_CODE})")
        appendLine("系统环境 : Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) | ABI=${Build.SUPPORTED_ABIS.joinToString(",")}")
        appendLine("内存状态 : 已用 ${usedMb}MB / 已分配 ${totalMb}MB / 堆上限 ${maxMb}MB")
        appendLine("运行时长 : ${upSec / 60}分${upSec % 60}秒")
        val snapshot = recentLines()
        appendLine("QoE 汇总 : ${computeQoeSummary(snapshot)}")
        appendLine("导出时间 : ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())}")
        appendLine("--------------------------------------------------")
        appendLine("【最近崩溃记录】")
        appendLine(if (lastCrash.isBlank()) "无崩溃记录" else lastCrash)
        appendLine("--------------------------------------------------")
        appendLine("【运行明细日志 (${snapshot.size} 条)】")
        snapshot.forEach { appendLine(it) }
    }

    fun exportToLocalFile(context: Context): Result<File> = runCatching {
        val dir = File(context.getExternalFilesDir(null) ?: context.cacheDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        val name = "onda-report-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"
        val out = File(dir, name)
        out.writeText(buildReport(), Charsets.UTF_8)
        log("Diag", "Exported report to ${out.absolutePath}")
        out
    }
}
