package com.matrixsinergy.app.storage

import android.content.Context
import com.matrixsinergy.app.engine.AgentMode
import com.matrixsinergy.app.engine.AgentRoleConfig
import com.matrixsinergy.app.engine.GpuProfile
import com.matrixsinergy.app.engine.ToolApprovalPolicy
import com.matrixsinergy.app.engine.defaultMultiAgentRoles
import org.json.JSONArray
import org.json.JSONObject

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

    fun getToolApprovalPolicy(context: Context): ToolApprovalPolicy =
        ToolApprovalPolicy.fromKey(sp(context).getString("tool_approval", ToolApprovalPolicy.ASK_EVERY_TIME.key))

    fun setToolApprovalPolicy(context: Context, policy: ToolApprovalPolicy) {
        sp(context).edit().putString("tool_approval", policy.key).apply()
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

    fun getMultiAgentRoles(context: Context): List<AgentRoleConfig> {
        val raw = sp(context).getString("multi_agent_roles_json", null)
            ?: return defaultMultiAgentRoles()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        AgentRoleConfig(
                            id = o.optInt("id", i + 1),
                            enabled = o.optBoolean("enabled", true),
                            name = o.optString("name", "Agente ${i + 1}"),
                            instructions = o.optString("instructions", ""),
                            temperature = o.optDouble("temperature", 0.25).toFloat(),
                            maxTokens = o.optInt("maxTokens", 768),
                            allowShell = o.optBoolean("allowShell", false),
                            allowWeb = o.optBoolean("allowWeb", false),
                        )
                    )
                }
            }.ifEmpty { defaultMultiAgentRoles() }
        } catch (_: Exception) {
            defaultMultiAgentRoles()
        }
    }

    fun setMultiAgentRoles(context: Context, roles: List<AgentRoleConfig>) {
        val arr = JSONArray()
        roles.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("enabled", r.enabled)
                    put("name", r.name)
                    put("instructions", r.instructions)
                    put("temperature", r.temperature.toDouble())
                    put("maxTokens", r.maxTokens)
                    put("allowShell", r.allowShell)
                    put("allowWeb", r.allowWeb)
                }
            )
        }
        sp(context).edit().putString("multi_agent_roles_json", arr.toString()).apply()
    }

    fun getGpuProfile(context: Context): GpuProfile {
        val layers = sp(context).getInt("gpu_layers", 0)
        return GpuProfile.fromLayers(layers)
    }

    fun setGpuProfile(context: Context, profile: GpuProfile) {
        sp(context).edit().putInt("gpu_layers", profile.layers).apply()
    }

    fun isRepackTurboEnabled(context: Context): Boolean = sp(context).getBoolean("repack_turbo_neon", false)
    fun setRepackTurboEnabled(context: Context, v: Boolean) {
        sp(context).edit().putBoolean("repack_turbo_neon", v).apply()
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
