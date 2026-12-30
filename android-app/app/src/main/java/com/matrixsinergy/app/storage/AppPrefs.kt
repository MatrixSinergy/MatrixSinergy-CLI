package com.matrixsinergy.app.storage

import android.content.Context
import com.matrixsinergy.app.engine.AgentMode
import com.matrixsinergy.app.engine.GpuProfile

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

    fun isAutoTtsEnabled(context: Context): Boolean = sp(context).getBoolean("auto_tts", false)
    fun setAutoTtsEnabled(context: Context, v: Boolean) {
        sp(context).edit().putBoolean("auto_tts", v).apply()
    }

    fun getAgentMode(context: Context): AgentMode =
        AgentMode.fromKey(sp(context).getString("agent_mode", AgentMode.SINGLE.key))

    fun setAgentMode(context: Context, mode: AgentMode) {
        sp(context).edit().putString("agent_mode", mode.key).apply()
    }

    fun getGpuProfile(context: Context): GpuProfile {
        val layers = sp(context).getInt("gpu_layers", 0)
        return GpuProfile.fromLayers(layers)
    }

    fun setGpuProfile(context: Context, profile: GpuProfile) {
        sp(context).edit().putInt("gpu_layers", profile.layers).apply()
    }

    fun markGpuProbePending(context: Context, pending: Boolean) {
        sp(context).edit().putBoolean("gpu_probe_pending", pending).commit()
    }

    fun consumeGpuCrashGuard(context: Context): Boolean {
        val crashed = sp(context).getBoolean("gpu_probe_pending", false)
        if (crashed) {
            sp(context).edit()
                .putBoolean("gpu_probe_pending", false)
                .putInt("gpu_layers", 0)
                .apply()
        }
        return crashed
    }
}
