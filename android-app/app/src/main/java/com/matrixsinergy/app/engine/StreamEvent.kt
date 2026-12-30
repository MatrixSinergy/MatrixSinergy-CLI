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
        val usedGpu: Boolean,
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
    val useVulkan: Boolean,
    val gpuLayers: Int,
) {
    ECO("Eco", "4-6 GB RAM · Solo CPU · 2K ctx", 2048, 256, 64, false, 0),
    BALANCED("Balanceado", "Auto GPU/CPU · 4K ctx", 4096, 512, 128, true, 99),
    TURBO("Turbo 8K", "GPU Vulkan + 8K ctx", 8192, 512, 128, true, 99),
}

data class ModelDescriptor(
    val uriString: String,
    val displayName: String,
    val entryName: String,
    val sizeBytes: Long,
    val tensorCount: Long,
    val nCtx: Int = 4096,
    val usedGpu: Boolean = false,
)
