package com.matrixsinergy.app.engine

sealed class StreamEvent {
    data class Thinking(val delta: String) : StreamEvent()
    data class Content(val delta: String) : StreamEvent()
    data class Complete(
        val ttftMs: Double,
        val totalMs: Double,
        val promptTokens: Int,
        val generatedTokens: Int,
        val cancelled: Boolean,
    ) : StreamEvent()
    data class Error(val message: String) : StreamEvent()
}

enum class EngineState(val code: Int, val label: String) {
    COLD_UNLOADED(0, "Frío (Nivel 2)"),
    IDLE_SLEEPING(1, "Reposo (Nivel 1)"),
    READY_ACTIVE(2, "Activo"),
    GENERATING(3, "Generando");

    companion object {
        fun fromCode(code: Int): EngineState =
            entries.firstOrNull { it.code == code } ?: COLD_UNLOADED
    }
}

data class ModelDescriptor(
    val uriString: String,
    val displayName: String,
    val entryName: String,
    val sizeBytes: Long,
    val tensorCount: Long,
    val nCtx: Int = 8192,
)
