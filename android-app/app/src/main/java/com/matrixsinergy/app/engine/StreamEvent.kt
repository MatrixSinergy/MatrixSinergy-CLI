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
    val repackWeights: Boolean,
    val kvType: String,
) {
    ECO("Eco", "4 GB RAM · 2K ctx · Zero-copy puro", 2048, 256, 64, false, "q4_0"),
    BALANCED("Balanceado", "4K ctx · Repack L1/L2 NEON", 4096, 512, 128, true, "q4_0"),
    PRO("Pro 8K", "8K ctx · Repack L1/L2 NEON", 8192, 512, 128, true, "q4_0"),
}

data class EngineSettings(
    val preset: PerfPreset = PerfPreset.BALANCED,
    val nCtx: Int = 4096,
    val nBatch: Int = 512,
    val nUbatch: Int = 128,
    val threadsOverride: Int = 0, // 0 = auto big.LITTLE
    val repackWeights: Boolean = true,
    val enableThinking: Boolean = true,
    val kvType: String = "q4_0",
    val temperature: Float = 0.25f,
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
    val repackWeights: Boolean = true,
)
