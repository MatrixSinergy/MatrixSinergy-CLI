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
        val usedGpu: Boolean = false,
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
    CTX_2K("2K", "Ligero · 4 GB RAM", 2048, 256, 64),
    CTX_4K("4K", "Equilibrado · 6 GB RAM", 4096, 512, 128),
    CTX_8K("8K", "Amplio · Chats largos", 8192, 512, 128),
    CTX_16K("16K", "Extendido · Documentos", 16384, 512, 128),
    CTX_32K("32K", "Máximo · Depende del modelo", 32768, 512, 128),
}

data class AttachmentItem(
    val id: String,
    val displayName: String,
    val mimeType: String,
    val uriString: String,
    val sizeBytes: Long,
    val isImage: Boolean,
    val extractedText: String? = null,
)

/**
 * Ajustes 100% compatibles con el sistema Asset Zero-Copy:
 * Internamente siempre aplica --no-repack, KV q4_0, flash_attn, kv_unified,
 * poll=0 y afinidad big.LITTLE.
 * El usuario puede elegir ventana de contexto (2K..32K, limitada por el modelo),
 * acelerador (CPU ARM64 optimizado o GPU Vulkan con protección anti-crash),
 * muestreo y system prompt.
 */
data class EngineSettings(
    val preset: PerfPreset = PerfPreset.CTX_4K,
    val nCtx: Int = 4096,
    val nBatch: Int = 512,
    val nUbatch: Int = 128,
    val threadsOverride: Int = 0,
    val useVulkan: Boolean = false,
    val enableThinking: Boolean = true,
    val kvType: String = "q4_0",
    val temperature: Float = 0.20f,
    val topP: Float = 0.90f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.10f,
    val maxTokens: Int = 1024,
    val systemPrompt: String = "Eres MatrixSinergy, un asistente claro, preciso y conciso en español.",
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
    val trainCtx: Int = 4096,
    val usedGpu: Boolean = false,
)
