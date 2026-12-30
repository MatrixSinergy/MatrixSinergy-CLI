package com.matrixsinergy.app.engine

sealed class StreamEvent {
    data class Thinking(val delta: String) : StreamEvent()
    data class Content(val delta: String) : StreamEvent()
    // stage: 0 = prefill (prompt), 1 = generating (tokens en vivo)
    data class Progress(
        val stage: Int,
        val done: Int,
        val total: Int,
        val tps: Double,
    ) : StreamEvent()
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
    CTX_2K("2K", "Ligero · 3-4 GB RAM", 2048, 256, 64),
    CTX_4K("4K", "Equilibrado · 6 GB RAM", 4096, 512, 128),
    CTX_8K("8K", "Amplio · Chats largos", 8192, 512, 128),
    CTX_16K("16K", "Extendido · Documentos", 16384, 512, 128),
    CTX_32K("32K", "Máximo · Depende del modelo", 32768, 512, 128),
}

enum class GpuProfile(val layers: Int, val title: String, val subtitle: String) {
    CPU_ONLY(0, "CPU ARM64", "Estable · 0 interferencia UI"),
    GPU_LIGHT(10, "GPU Ligero", "10 capas · Fluido con Android"),
    GPU_MEDIUM(18, "GPU Medio", "18 capas · Híbrido equilibrado"),
    GPU_FULL(99, "GPU Total", "Máximo Vulkan · Puede frenar UI");

    companion object {
        fun fromLayers(layers: Int): GpuProfile = when {
            layers <= 0 -> CPU_ONLY
            layers <= 12 -> GPU_LIGHT
            layers <= 24 -> GPU_MEDIUM
            else -> GPU_FULL
        }
    }
}

enum class AgentMode(val key: String, val title: String, val subtitle: String) {
    SINGLE("single", "Normal", "1 agente directo"),
    MULTI_AGENT("multi", "Multi-Agente", "Planificador → Ejecutor → Revisor (misma RAM)");

    companion object {
        fun fromKey(k: String?): AgentMode =
            entries.firstOrNull { it.key == k } ?: SINGLE
    }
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

data class EngineSettings(
    val preset: PerfPreset = PerfPreset.CTX_4K,
    val nCtx: Int = 4096,
    val nBatch: Int = 512,
    val nUbatch: Int = 128,
    val threadsOverride: Int = 0,
    val gpuProfile: GpuProfile = GpuProfile.CPU_ONLY,
    val agentMode: AgentMode = AgentMode.SINGLE,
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
    val isDirectAsset: Boolean = false,
    val nCtx: Int = 4096,
    val trainCtx: Int = 4096,
    val gpuLayers: Int = 0,
) {
    val usedGpu: Boolean get() = gpuLayers > 0
}
