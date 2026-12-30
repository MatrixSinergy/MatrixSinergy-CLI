package com.matrixsinergy.app.engine

import android.content.Context
import com.matrixsinergy.app.storage.AppPrefs
import com.matrixsinergy.app.ui.ChatMessage
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Estado y motor a nivel de proceso.
 * Si el usuario navega en otras apps y Android recrea MainActivity,
 * el modelo activo, el historial de mensajes y la generacion en curso
 * permanecen intactos en memoria sin recargar ni cerrar el chat.
 */
object EngineHolder {
    @Volatile
    private var instance: NativeEngine? = null

    val activeModelFlow = MutableStateFlow<ModelDescriptor?>(null)
    val messagesFlow = MutableStateFlow<List<ChatMessage>>(emptyList())
    val settingsFlow = MutableStateFlow(EngineSettings())
    val statusBannerFlow = MutableStateFlow("Sin modelo montado")
    val gpuCrashRevertedFlow = MutableStateFlow(false)

    fun get(context: Context): NativeEngine {
        return instance ?: synchronized(this) {
            instance ?: NativeEngine().also { eng ->
                val appCtx = context.applicationContext
                // Si el driver GPU crasheo en un intento previo, revertimos a CPU seguro
                val crashed = AppPrefs.consumeGpuCrashGuard(appCtx)
                if (crashed) {
                    gpuCrashRevertedFlow.value = true
                    statusBannerFlow.value = "Driver GPU inestable en este dispositivo; revertido a CPU seguro"
                }
                eng.init(appCtx, AppPrefs.isGpuRequested(appCtx))
                instance = eng
            }
        }
    }
}
