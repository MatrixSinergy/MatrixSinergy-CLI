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
    SINGLE("single", "Chat Individual", "1 modelo con configuración general"),
    MULTI_AGENT("multi", "Multi-Agente", "Cadena de roles configurables (misma RAM)");

    companion object {
        fun fromKey(k: String?): AgentMode =
            entries.firstOrNull { it.key == k } ?: SINGLE
    }
}

enum class ToolApprovalPolicy(val key: String, val label: String) {
    ASK_EVERY_TIME("ask", "Pedir permiso en cada consulta"),
    AUTO_ALL("auto", "Automático (continuar sin preguntar)");

    companion object {
        fun fromKey(k: String?): ToolApprovalPolicy =
            entries.firstOrNull { it.key == k } ?: ASK_EVERY_TIME
    }
}

data class AgentRoleConfig(
    val id: Int,
    val enabled: Boolean = true,
    val name: String,
    val instructions: String,
    val temperature: Float = 0.25f,
    val maxTokens: Int = 768,
    val allowShell: Boolean = false,
    val allowWeb: Boolean = false,
)

fun defaultMultiAgentRoles(): List<AgentRoleConfig> = listOf(
    AgentRoleConfig(
        id = 1,
        enabled = true,
        name = "Planificador",
        instructions = "Eres el Agente Planificador. Analiza el pedido del usuario y escribe un plan claro en 3 a 5 pasos concretos para que el siguiente agente lo ejecute.",
        temperature = 0.20f,
        maxTokens = 448,
        allowShell = false,
        allowWeb = true,
    ),
    AgentRoleConfig(
        id = 2,
        enabled = true,
        name = "Ejecutor",
        instructions = "Eres el Agente Ejecutor. Recibes el plan del Agente 1 y desarrollas la solución completa, código o comandos necesarios.",
        temperature = 0.25f,
        maxTokens = 1024,
        allowShell = true,
        allowWeb = true,
    ),
    AgentRoleConfig(
        id = 3,
        enabled = true,
        name = "Revisor Final",
        instructions = "Eres el Agente Revisor. Verificas la solución del Agente 2, corriges cualquier error y entregas la respuesta final clara y directa al usuario.",
        temperature = 0.15f,
        maxTokens = 768,
        allowShell = false,
        allowWeb = false,
    ),
)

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
    val repackWeights: Boolean = false,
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
    val repackWeights: Boolean = false,
) {
    val usedGpu: Boolean get() = gpuLayers > 0
}
