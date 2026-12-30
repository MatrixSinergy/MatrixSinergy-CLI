package com.matrixsinergy.app.engine

sealed class StreamEvent {
    data class Thinking(val delta: String) : StreamEvent()
    data class Content(val delta: String) : StreamEvent()
    data class Complete(
        val ttftMs: Double,
        val totalMs: Double,
        val promptTokens: Int,
        val cachedTokens: Int,
        val generatedTokens: Int,
        val tokensPerSec: Double,
        val cancelled: Boolean,
    ) : StreamEvent()
    data class Error(val message: String) : StreamEvent()
}

enum class EngineState(val code: Int, val label: String) {
    COLD_UNLOADED(0, "Frío · Nivel 2"),
    IDLE_SLEEPING(1, "Reposo · Nivel 1"),
    READY_ACTIVE(2, "Activo"),
    GENERATING(3, "Generando");

    companion object {
        fun fromCode(code: Int): EngineState =
            entries.firstOrNull { it.code == code } ?: COLD_UNLOADED
    }
}

enum class PerfPreset(
    val title: String,
    val subtitle: String,
    val nCtx: Int,
    val nBatch: Int,
    val nUbatch: Int,
) {
    ECO("2K · Eco", "4 GB RAM (CAT S52) · Zero-copy Asset", 2048, 256, 64),
    BALANCED("4K · Asset", "6 GB RAM · Zero-copy Asset", 4096, 512, 128),
    PRO("8K · Largo", "Sesiones largas · Zero-copy Asset", 8192, 512, 128),
}

/**
 * Solo expone ajustes 100% compatibles con el sistema Asset Zero-Copy:
 * internamente el motor SIEMPRE aplica --no-repack, KV q4_0, flash_attn,
 * -b 512 -ub 128, poll=0 y afinidad big.LITTLE (exactamente igual al CLI Termux).
 */
data class EngineSettings(
    val preset: PerfPreset = PerfPreset.BALANCED,
    val nCtx: Int = 4096,
    val nBatch: Int = 512,
    val nUbatch: Int = 128,
    val threadsOverride: Int = 0,
    val repackWeights: Boolean = false,
    val enableThinking: Boolean = true,
    val kvType: String = "q4_0",
    val temperature: Float = 0.20f,
    val topP: Float = 0.90f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.10f,
    val maxTokens: Int = 1024,
    val systemPrompt: String = "Eres MatrixSinergy, un asistente claro, preciso y conciso en espanol.",
)

data class ModelDescriptor(
    val uriString: String,
    val displayName: String,
    val entryName: String,
    val sizeBytes: Long,
    val tensorCount: Long,
    val ggufVersion: Int = 3,
    val isPak: Boolean = false,
    val nCtx: Int = 4096,
    val repackWeights: Boolean = false,
)
