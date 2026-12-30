package com.matrixsinergy.app.storage

import android.content.Context

enum class AppThemeMode(val key: String, val label: String) {
    MATRIX("matrix", "Matrix Oscuro"),
    OLED_BLACK("oled", "Negro Puro"),
    LIGHT("light", "Blanco Claro");

    companion object {
        fun fromKey(k: String?): AppThemeMode =
            entries.firstOrNull { it.key == k } ?: MATRIX
    }
}

object AppPrefs {
    private const val FILE = "matrix_app_prefs"

    private fun sp(context: Context) =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getTheme(context: Context): AppThemeMode =
        AppThemeMode.fromKey(sp(context).getString("theme", AppThemeMode.MATRIX.key))

    fun setTheme(context: Context, mode: AppThemeMode) {
        sp(context).edit().putString("theme", mode.key).apply()
    }

    fun isWebEnabled(context: Context): Boolean = sp(context).getBoolean("tool_web", true)
    fun setWebEnabled(context: Context, v: Boolean) {
        sp(context).edit().putBoolean("tool_web", v).apply()
    }

    fun isShellEnabled(context: Context): Boolean = sp(context).getBoolean("tool_shell", true)
    fun setShellEnabled(context: Context, v: Boolean) {
        sp(context).edit().putBoolean("tool_shell", v).apply()
    }

    fun isRootShellEnabled(context: Context): Boolean = sp(context).getBoolean("tool_root_shell", false)
    fun setRootShellEnabled(context: Context, v: Boolean) {
        sp(context).edit().putBoolean("tool_root_shell", v).apply()
    }

    fun isAutoTtsEnabled(context: Context): Boolean = sp(context).getBoolean("auto_tts", false)
    fun setAutoTtsEnabled(context: Context, v: Boolean) {
        sp(context).edit().putBoolean("auto_tts", v).apply()
    }

    // Safe-mode guard para GPU Vulkan: si el driver GPU crashea durante la carga,
    // el proximo arranque detecta la bandera y revierte automaticamente a CPU.
    fun isGpuRequested(context: Context): Boolean = sp(context).getBoolean("use_gpu_vulkan", false)
    fun setGpuRequested(context: Context, v: Boolean) {
        sp(context).edit().putBoolean("use_gpu_vulkan", v).apply()
    }

    fun markGpuProbePending(context: Context, pending: Boolean) {
        sp(context).edit().putBoolean("gpu_probe_pending", pending).commit()
    }

    fun consumeGpuCrashGuard(context: Context): Boolean {
        val crashed = sp(context).getBoolean("gpu_probe_pending", false)
        if (crashed) {
            sp(context).edit()
                .putBoolean("gpu_probe_pending", false)
                .putBoolean("use_gpu_vulkan", false)
                .apply()
        }
        return crashed
    }
}
