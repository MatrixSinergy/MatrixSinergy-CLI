package com.matrixsinergy.app.engine

import android.content.Context
import com.matrixsinergy.app.service.ModelOrchestratorService
import com.matrixsinergy.app.storage.AppPrefs
import com.matrixsinergy.app.storage.ChatRepository
import com.matrixsinergy.app.tools.ShellTool
import com.matrixsinergy.app.tools.WebTool
import com.matrixsinergy.app.ui.ChatMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Orquestador y estado a nivel de proceso.
 *
 * Clave de persistencia:
 * - Todas las generaciones (Normal, Agente con Shell/Web, Multi-Agente) corren en [engineScope]
 *   (a nivel de proceso) respaldadas por ModelOrchestratorService (ForegroundService + WakeLock).
 * - Salir de la app o cambiar a otras apps NO corta la generacion ni pierde el chat.
 */
object EngineHolder {
    @Volatile
    private var instance: NativeEngine? = null

    @Volatile
    private var serviceRef: ModelOrchestratorService? = null

    val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val activeModelFlow = MutableStateFlow<ModelDescriptor?>(null)
    val messagesFlow = MutableStateFlow<List<ChatMessage>>(emptyList())
    val settingsFlow = MutableStateFlow(EngineSettings())
    val engineStateFlow = MutableStateFlow(EngineState.COLD_UNLOADED)
    val isGeneratingFlow = MutableStateFlow(false)
    val statusBannerFlow = MutableStateFlow("Sin modelo montado")
    val gpuCrashRevertedFlow = MutableStateFlow(false)

    private val idCounter = AtomicLong(1L)
    private var generationJob: Job? = null
    private var uiFlushJob: Job? = null

    private val shellTagRegex = Regex("(?is)\\[SHELL\\](.*?)\\[/SHELL\\]")
    private val webTagRegex = Regex("(?is)\\[WEB\\](.*?)\\[/WEB\\]")

    fun nextMsgId(): Long = idCounter.getAndIncrement()

    fun syncIdCounter(messages: List<ChatMessage>) {
        val maxId = messages.maxOfOrNull { it.id } ?: 0L
        while (true) {
            val cur = idCounter.get()
            if (cur > maxId) break
            if (idCounter.compareAndSet(cur, maxId + 1L)) break
        }
    }

    fun attachService(svc: ModelOrchestratorService?) {
        serviceRef = svc
    }

    fun get(context: Context): NativeEngine {
        return instance ?: synchronized(this) {
            instance ?: NativeEngine().also { eng ->
                val appCtx = context.applicationContext
                val crashed = AppPrefs.consumeGpuCrashGuard(appCtx)
                if (crashed) {
                    gpuCrashRevertedFlow.value = true
                    statusBannerFlow.value = "Driver GPU inestable; revertido a CPU seguro"
                }
                val gpuLayers = AppPrefs.getGpuProfile(appCtx).layers
                eng.init(appCtx, gpuLayers > 0)
                engineStateFlow.value = eng.getState()
                instance = eng
            }
        }
    }

    fun buildToolAugmentedSystemPrompt(
        basePrompt: String,
        shellEnabled: Boolean,
        webEnabled: Boolean,
        roleInstruction: String? = null,
    ): String {
        val sb = StringBuilder(basePrompt.trim())
        if (!roleInstruction.isNullOrBlank()) {
            sb.append("\n\n").append(roleInstruction)
        }
        if (shellEnabled || webEnabled) {
            sb.append("\n\nHerramientas autónomas disponibles:")
            if (shellEnabled) {
                sb.append("\n- Para ejecutar un comando en la terminal local Android (igual que Termux), escribe exactamente: [SHELL]comando[/SHELL]. Recibirás la salida real para continuar.")
            }
            if (webEnabled) {
                sb.append("\n- Para buscar en internet o leer una URL, escribe exactamente: [WEB]consulta o url[/WEB]. Recibirás el contenido web para responder.")
            }
            sb.append("\nUsa herramientas solo cuando necesites datos reales del sistema o de internet.")
        }
        return sb.toString()
    }

    fun runPromptInBackground(
        context: Context,
        displayUserText: String,
        modelPrompt: String,
        retryPayload: String,
        shellEnabled: Boolean,
        webEnabled: Boolean,
        onFinishedSpeak: ((String) -> Unit)? = null,
    ) {
        val appCtx = context.applicationContext
        val eng = get(appCtx)
        if (isGeneratingFlow.value) return

        val userMsg = ChatMessage(
            id = nextMsgId(),
            isUser = true,
            content = displayUserText,
            retryPrompt = retryPayload,
        )
        messagesFlow.update { it + userMsg }

        isGeneratingFlow.value = true
        engineStateFlow.value = EngineState.GENERATING
        serviceRef?.acquireWakeLock()
        serviceRef?.touchActivity("Procesando prompt...")

        val settings = settingsFlow.value
        val isMulti = settings.agentMode == AgentMode.MULTI_AGENT

        generationJob?.cancel()
        generationJob = engineScope.launch {
            try {
                val finalAnswer: String = if (isMulti) {
                    executeMultiAgentPipeline(appCtx, eng, settings, modelPrompt, shellEnabled, webEnabled)
                } else {
                    executeAgenticSingle(
                        appCtx = appCtx,
                        eng = eng,
                        settings = settings,
                        initialPrompt = modelPrompt,
                        roleLabel = "MatrixSinergy",
                        roleInstruction = null,
                        shellEnabled = shellEnabled,
                        webEnabled = webEnabled,
                    )
                }
                if (finalAnswer.isNotBlank() && onFinishedSpeak != null) {
                    onFinishedSpeak(finalAnswer)
                }
            } finally {
                uiFlushJob?.cancel()
                isGeneratingFlow.value = false
                engineStateFlow.value = eng.getState()
                serviceRef?.releaseWakeLock()
                serviceRef?.touchActivity("Activo · ${activeModelFlow.value?.displayName ?: "-"}")
                persistChat(appCtx)
            }
        }
    }

    private suspend fun executeMultiAgentPipeline(
        appCtx: Context,
        eng: NativeEngine,
        settings: EngineSettings,
        userPrompt: String,
        shellEnabled: Boolean,
        webEnabled: Boolean,
    ): String {
        // 1) Agente Planificador
        val plan = executeAgenticSingle(
            appCtx = appCtx,
            eng = eng,
            settings = settings.copy(maxTokens = settings.maxTokens.coerceAtMost(512)),
            initialPrompt = "Tarea del usuario:\n$userPrompt\n\nCrea un plan técnico breve y concreto (3-5 pasos) para resolverla.",
            roleLabel = "Planificador (1/3)",
            roleInstruction = "Eres el Agente Planificador. Analiza el objetivo y da pasos claros y breves.",
            shellEnabled = false,
            webEnabled = webEnabled,
        )
        if (!isGeneratingFlow.value) return plan

        // 2) Agente Ejecutor (con acceso a Shell y Web)
        val execution = executeAgenticSingle(
            appCtx = appCtx,
            eng = eng,
            settings = settings,
            initialPrompt = "Ejecuta el siguiente plan para resolver la solicitud del usuario:\n\n[PLAN]\n$plan\n[/PLAN]\n\n[SOLICITUD]\n$userPrompt",
            roleLabel = "Ejecutor (2/3)",
            roleInstruction = "Eres el Agente Ejecutor. Desarrolla la solución completa, código o comandos necesarios.",
            shellEnabled = shellEnabled,
            webEnabled = webEnabled,
        )
        if (!isGeneratingFlow.value) return execution

        // 3) Agente Revisor / Sintetizador
        return executeAgenticSingle(
            appCtx = appCtx,
            eng = eng,
            settings = settings.copy(maxTokens = settings.maxTokens.coerceAtMost(768)),
            initialPrompt = "Revisa la solución del Ejecutor frente a la solicitud original, corrige cualquier fallo y entrega la respuesta final clara y directa.\n\n[SOLICITUD]\n$userPrompt\n\n[SOLUCIÓN]\n$execution",
            roleLabel = "Revisor Final (3/3)",
            roleInstruction = "Eres el Agente Revisor. Verifica precisión, corrige errores y presenta la respuesta final limpia.",
            shellEnabled = false,
            webEnabled = false,
        )
    }

    private suspend fun executeAgenticSingle(
        appCtx: Context,
        eng: NativeEngine,
        settings: EngineSettings,
        initialPrompt: String,
        roleLabel: String,
        roleInstruction: String?,
        shellEnabled: Boolean,
        webEnabled: Boolean,
    ): String {
        val sysPrompt = buildToolAugmentedSystemPrompt(
            basePrompt = settings.systemPrompt,
            shellEnabled = shellEnabled,
            webEnabled = webEnabled,
            roleInstruction = roleInstruction,
        )
        eng.updateRuntimeConfig(settings, systemPromptOverride = sysPrompt)

        var currentPrompt = initialPrompt
        var lastContent = ""
        val maxToolSteps = 4

        for (step in 0 until maxToolSteps) {
            val asstId = nextMsgId()
            val label = if (step == 0) roleLabel else "$roleLabel · paso ${step + 1}"
            val asstMsg = ChatMessage(
                id = asstId,
                isUser = false,
                agentRole = label,
                liveProgress = "Iniciando inferencia...",
                isStreaming = true,
            )
            messagesFlow.update { it + asstMsg }

            val turnResult = runSingleModelTurn(eng, asstId, currentPrompt)
            lastContent = turnResult.content
            if (turnResult.cancelled || turnResult.error != null) {
                return lastContent
            }

            // Detectar si el modelo solicito ejecutar Shell o Web autonomamente
            val shellMatch = if (shellEnabled) shellTagRegex.find(lastContent) else null
            val webMatch = if (webEnabled && shellMatch == null) webTagRegex.find(lastContent) else null

            if (shellMatch != null) {
                val cmd = shellMatch.groupValues[1].trim()
                val toolId = nextMsgId()
                messagesFlow.update {
                    it + ChatMessage(
                        id = toolId,
                        isUser = false,
                        agentRole = "Shell Autónomo",
                        content = "Ejecutando `$cmd`...",
                        isStreaming = true,
                    )
                }
                val res = ShellTool.runCommand(cmd, appCtx.filesDir)
                updateMsg(toolId) {
                    it.copy(
                        content = "```sh\n$ $cmd\n${res.output}\n```",
                        stats = "Shell · exit ${res.exitCode}",
                        isStreaming = false,
                    )
                }
                currentPrompt = "[SALIDA SHELL (exit=${res.exitCode})]\n${res.output}\n[/SALIDA SHELL]\nContinúa y responde al usuario con base en esta salida real."
                continue
            }

            if (webMatch != null) {
                val query = webMatch.groupValues[1].trim()
                val toolId = nextMsgId()
                messagesFlow.update {
                    it + ChatMessage(
                        id = toolId,
                        isUser = false,
                        agentRole = "Web Autónoma",
                        content = "Consultando `$query`...",
                        isStreaming = true,
                    )
                }
                val webOut = WebTool.fetchOrSearch(query)
                updateMsg(toolId) {
                    it.copy(
                        content = "Consulta web completada (${webOut.length} caracteres).",
                        stats = "Web · $query",
                        isStreaming = false,
                    )
                }
                currentPrompt = "[RESULTADO WEB]\n$webOut\n[/RESULTADO WEB]\nUsa esta información para responder al usuario con precisión."
                continue
            }

            break
        }
        return lastContent
    }

    private data class TurnOutcome(
        val content: String,
        val cancelled: Boolean,
        val error: String?,
    )

    private suspend fun runSingleModelTurn(
        eng: NativeEngine,
        asstId: Long,
        prompt: String,
    ): TurnOutcome {
        val thinkBuf = StringBuilder()
        val contentBuf = StringBuilder()
        val fullContent = StringBuilder()
        val bufLock = Any()
        var dirty = false
        var liveStatus = "Procesando prompt..."
        var cancelled = false
        var errorMsg: String? = null

        fun flush() {
            val tDelta: String
            val cDelta: String
            val statusSnap: String
            synchronized(bufLock) {
                if (!dirty) return
                tDelta = thinkBuf.toString()
                cDelta = contentBuf.toString()
                statusSnap = liveStatus
                thinkBuf.setLength(0)
                contentBuf.setLength(0)
                dirty = false
            }
            updateMsg(asstId) { m ->
                m.copy(
                    thinking = if (tDelta.isNotEmpty()) m.thinking + tDelta else m.thinking,
                    content = if (cDelta.isNotEmpty()) m.content + cDelta else m.content,
                    liveProgress = statusSnap,
                )
            }
        }

        uiFlushJob?.cancel()
        uiFlushJob = engineScope.launch {
            while (isActive) {
                delay(40L)
                flush()
            }
        }

        try {
            eng.generateStream(prompt).collect { ev ->
                when (ev) {
                    is StreamEvent.Thinking -> synchronized(bufLock) {
                        thinkBuf.append(ev.delta)
                        dirty = true
                    }
                    is StreamEvent.Content -> synchronized(bufLock) {
                        contentBuf.append(ev.delta)
                        fullContent.append(ev.delta)
                        dirty = true
                    }
                    is StreamEvent.Progress -> {
                        val txt = if (ev.stage == 0) {
                            val pct = if (ev.total > 0) (ev.done * 100 / ev.total) else 0
                            "Leyendo contexto: ${ev.done}/${ev.total} tok ($pct%)"
                        } else {
                            "Generando: ${ev.done} tok · %.1f tok/s".format(ev.tps)
                        }
                        synchronized(bufLock) {
                            liveStatus = txt
                            dirty = true
                        }
                        serviceRef?.touchActivity(txt)
                    }
                    is StreamEvent.Complete -> {
                        flush()
                        uiFlushJob?.cancel()
                        cancelled = ev.cancelled
                        val cacheInfo = if (ev.cachedTokens > 0) " (${ev.cachedTokens} KV)" else ""
                        val dev = if (ev.usedGpu) "GPU" else "CPU"
                        val st = if (ev.cancelled) {
                            "Detenido · $dev · %.1fs · %d tok".format(ev.totalMs / 1000.0, ev.generatedTokens)
                        } else {
                            "$dev · %.1fs · ttft %.1fs · %d in$cacheInfo / %d out · %.1f tok/s".format(
                                ev.totalMs / 1000.0,
                                ev.ttftMs / 1000.0,
                                ev.promptTokens,
                                ev.generatedTokens,
                                ev.tokensPerSec
                            )
                        }
                        updateMsg(asstId) { m ->
                            m.copy(stats = st, liveProgress = "", isStreaming = false, failed = ev.cancelled)
                        }
                    }
                    is StreamEvent.Error -> {
                        flush()
                        uiFlushJob?.cancel()
                        errorMsg = ev.message
                        updateMsg(asstId) { m ->
                            m.copy(
                                content = "Error: ${ev.message}",
                                liveProgress = "",
                                isStreaming = false,
                                failed = true,
                            )
                        }
                    }
                }
            }
        } finally {
            uiFlushJob?.cancel()
            flush()
        }
        return TurnOutcome(fullContent.toString(), cancelled, errorMsg)
    }

    fun stopGeneration(context: Context? = null) {
        instance?.cancel()
        generationJob?.cancel()
        uiFlushJob?.cancel()
        isGeneratingFlow.value = false
        serviceRef?.releaseWakeLock()
        messagesFlow.update { list ->
            list.map { m ->
                if (m.isStreaming) {
                    m.copy(
                        isStreaming = false,
                        liveProgress = "",
                        failed = true,
                        stats = m.stats.ifEmpty { "Detenido" },
                    )
                } else m
            }
        }
        engineStateFlow.value = instance?.getState() ?: EngineState.COLD_UNLOADED
        if (context != null) persistChat(context.applicationContext)
    }

    private fun updateMsg(id: Long, transform: (ChatMessage) -> ChatMessage) {
        messagesFlow.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun persistChat(appCtx: Context) {
        val modelName = activeModelFlow.value?.displayName ?: return
        ChatRepository.saveChat(appCtx, modelName, messagesFlow.value)
    }
}
