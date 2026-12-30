package com.matrixsinergy.app.engine

import android.content.Context

/**
 * Singleton de proceso para NativeEngine.
 * Garantiza que las acciones de UI (Montar, Empaquetar, Enviar, Detener)
 * SIEMPRE se ejecuten de inmediato sin depender de que ServiceConnection haya enlazado
 * (corrige el bug de acciones ignoradas en TB321FU).
 */
object EngineHolder {
    @Volatile
    private var instance: NativeEngine? = null

    fun get(context: Context): NativeEngine {
        return instance ?: synchronized(this) {
            instance ?: NativeEngine().also {
                it.init(context.applicationContext)
                instance = it
            }
        }
    }
}
