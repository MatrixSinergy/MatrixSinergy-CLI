package com.matrixsinergy.app.tools

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File

data class SystemTelemetry(
    val sysAvailMb: Long = 0L,
    val sysTotalMb: Long = 0L,
    val appRssMb: Long = 0L,
    val appAnonMb: Long = 0L,
    val appFileMb: Long = 0L,
    val appSwapMb: Long = 0L,
    val cpuCores: Int = Runtime.getRuntime().availableProcessors(),
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
)

/**
 * Lector ligero de telemetria en vivo desde /proc/self/status y ActivityManager.
 * Permite ver exactamente cuanta RAM anonima (RssAnon) ahorra el modo Asset Zero-Copy
 * frente al cache de paginas limpio (RssFile) que Android puede reclamar sin swap.
 */
object SystemMonitor {

    fun sample(context: Context): SystemTelemetry {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val availMb = mi.availMem / (1024L * 1024L)
        val totalMb = mi.totalMem / (1024L * 1024L)

        var rssKb = 0L
        var anonKb = 0L
        var fileKb = 0L
        var swapKb = 0L
        try {
            File("/proc/self/status").forEachLine { line ->
                when {
                    line.startsWith("VmRSS:") -> rssKb = parseKb(line)
                    line.startsWith("RssAnon:") -> anonKb = parseKb(line)
                    line.startsWith("RssFile:") -> fileKb = parseKb(line)
                    line.startsWith("VmSwap:") -> swapKb = parseKb(line)
                }
            }
        } catch (_: Exception) {
        }

        return SystemTelemetry(
            sysAvailMb = availMb,
            sysTotalMb = totalMb,
            appRssMb = rssKb / 1024L,
            appAnonMb = anonKb / 1024L,
            appFileMb = fileKb / 1024L,
            appSwapMb = swapKb / 1024L,
            cpuCores = Runtime.getRuntime().availableProcessors(),
        )
    }

    private fun parseKb(line: String): Long {
        val parts = line.trim().split(Regex("\\s+"))
        return parts.getOrNull(1)?.toLongOrNull() ?: 0L
    }
}
