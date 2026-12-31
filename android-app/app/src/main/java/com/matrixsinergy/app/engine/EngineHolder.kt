package com.matrixsinergy.app.engine

import android.content.Context
import com.matrixsinergy.app.service.ModelOrchestratorService
import com.matrixsinergy.app.storage.AppPrefs
import com.matrixsinergy.app.storage.ChatRepository
import com.matrixsinergy.app.tools.ShellOutputLine
import com.matrixsinergy.app.tools.ShellRunState
import com.matrixsinergy.app.tools.ShellTool
import com.matrixsinergy.app.tools.WebTool
import com.matrixsinergy.app.ui.ChatMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Orquestador y estado a nivel de proceso:
 *  - Generación persistente en segundo plano sin congelar UI al volver (flush 80ms + mutex no bloqueante)
 *  - Confirmación interactiva o automática para Shell y Web
 *  - Shell en vivo con stdout/stderr coloreado, botón Detener, Re-ejecutar y entrada stdin
 *  - Cadena Multi-Agente con roles, prompts, temperatura y permisos independientes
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
    val multiAgentRolesFlow = MutableStateFlow(defaultMultiAgentRoles())
    val engineStateFlow = MutableStateFlow(EngineState.COLD_UNLOADED)
    val isGeneratingFlow = MutableStateFlow(false)
    val statusBannerFlow = MutableStateFlow("Sin modelo montado")
    val gpuCrashRevertedFlow = MutableStateFlow(false)
    val gpuProbeStatusFlow = MutableStateFlow("No probado")

    private val idCounter = AtomicLong(1L)
    private var generationJob: Job? = null
    private var uiFlushJob: Job? = null

    private val pendingApprovals = ConcurrentHashMap<Long, CompletableDeferred<Boolean>>()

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
                gpuProbeStatusFlow.value = eng.getGpuProbeStatus()
                engineStateFlow.value = eng.getState()
                instance = eng
            }
        }
    }

    fun approveTool(msgId: Long, allow: Boolean) {
        pendingApprovals.remove(msgId)?.complete(allow)
    }

    fun sendShellInput(msgId: Long, input: String) {
        ShellTool.sendInput(msgId, input)
    }

    fun stopShell(msgId: Long) {
        ShellTool.stopSession(msgId)
    }

    fun rerunShellCard(context: Context, msgId: Long, command: String, allowWebInShell: Boolean) {
        val appCtx = context.applicationContext
        engineScope.launch {
            updateMsg(msgId) {
                it.copy(
                    shellState = ShellRunState.RUNNING,
                    shellLines = emptyList(),
                    stats = "Ejecutando...",
                    isStreaming = true,
                )
            }
            val res = ShellTool.runInteractive(
                sessionId = msgId,
                command = command,
                workingDir = appCtx.filesDir,
                allowWebInShell = allowWebInShell,
            ) { line ->
                updateMsg(msgId) { m -> m.copy(shellLines = m.shellLines + line) }
            }
            val finalState = when {
                res.stoppedByUser -> ShellRunState.STOPPED
                res.exitCode == 0 -> ShellRunState.COMPLETED
                else -> ShellRunState.FAILED
            }
            updateMsg(msgId) {
                it.copy(
                    shellState = finalState,
                    stats = "Shell · exit ${res.exitCode}",
                    isStreaming = false,
                )
            }
            persistChat(appCtx)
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
            sb.append("\n\nHerramientas disponibles:")
            if (shellEnabled) {
                sb.append("\n- Para ejecutar un comando en la terminal local Android, escribe exactamente: [SHELL]comando[/SHELL].")
                if (webEnabled) {
                    sb.append(" Dentro del shell también tienes el comando `web \"url o consulta\"` para consultar internet.")
                }
            }
            if (webEnabled) {
                sb.append("\n- Para buscar en internet o leer una URL directamente, escribe exactamente: [WEB]consulta o url[/WEB].")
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
        approvalPolicy: ToolApprovalPolicy,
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
                    executeMultiAgentPipeline(
                        appCtx = appCtx,
                        eng = eng,
                        baseSettings = settings,
                        roles = multiAgentRolesFlow.value,
                        userPrompt = modelPrompt,
                        globalShellEnabled = shellEnabled,
                        globalWebEnabled = webEnabled,
                        approvalPolicy = approvalPolicy,
                    )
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
                        approvalPolicy = approvalPolicy,
                    )
                }
                if (finalAnswer.isNotBlank() && onFinishedSpeak != null) {
                    onFinishedSpeak(finalAnswer)
                }
            } finally {
                uiFlushJob?.cancel()
                pendingApprovals.values.forEach { it.complete(false) }
                pendingApprovals.clear()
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
        baseSettings: EngineSettings,
        roles: List<AgentRoleConfig>,
        userPrompt: String,
        globalShellEnabled: Boolean,
        globalWebEnabled: Boolean,
        approvalPolicy: ToolApprovalPolicy,
    ): String {
        val activeRoles = roles.filter { it.enabled }.ifEmpty { defaultMultiAgentRoles().take(1) }
        var previousOutput = ""
        val total = activeRoles.size

        for ((index, role) in activeRoles.withIndex()) {
            if (!isGeneratingFlow.value) break
            val stepNum = index + 1
            val promptForRole = if (index == 0) {
                "Solicitud del usuario:\n$userPrompt"
            } else {
                val prevName = activeRoles[index - 1].name
                "Solicitud original del usuario:\n$userPrompt\n\n[APORTE DEL AGENTE ANTERIOR ($prevName)]\n$previousOutput\n[/APORTE]\n\nContinúa con tu rol."
            }
            val roleSettings = baseSettings.copy(
                temperature = role.temperature,
                maxTokens = role.maxTokens,
            )
            previousOutput = executeAgenticSingle(
                appCtx = appCtx,
                eng = eng,
                settings = roleSettings,
                initialPrompt = promptForRole,
                roleLabel = "${role.name} ($stepNum/$total)",
                roleInstruction = role.instructions,
                shellEnabled = globalShellEnabled && role.allowShell,
                webEnabled = globalWebEnabled && role.allowWeb,
                approvalPolicy = approvalPolicy,
            )
        }
        return previousOutput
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
        approvalPolicy: ToolApprovalPolicy,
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
            messagesFlow.update {
                it + ChatMessage(
                    id = asstId,
                    isUser = false,
                    agentRole = label,
                    liveProgress = "Iniciando inferencia...",
                    isStreaming = true,
                )
            }

            val turnResult = runSingleModelTurn(eng, asstId, currentPrompt)
            lastContent = turnResult.content
            if (turnResult.cancelled || turnResult.error != null) {
                return lastContent
            }

            val shellMatch = if (shellEnabled) shellTagRegex.find(lastContent) else null
            val webMatch = if (webEnabled && shellMatch == null) webTagRegex.find(lastContent) else null

            if (shellMatch != null) {
                val cmd = shellMatch.groupValues[1].trim()
                val toolId = nextMsgId()
                val needAsk = (approvalPolicy == ToolApprovalPolicy.ASK_EVERY_TIME)
                messagesFlow.update {
                    it + ChatMessage(
                        id = toolId,
                        isUser = false,
                        agentRole = "Shell en vivo",
                        shellCommand = cmd,
                        shellState = if (needAsk) ShellRunState.PENDING_PERMISSION else ShellRunState.RUNNING,
                        isStreaming = !needAsk,
                    )
                }

                if (needAsk) {
                    val def = CompletableDeferred<Boolean>()
                    pendingApprovals[toolId] = def
                    serviceRef?.touchActivity("Esperando permiso para Shell...")
                    val approved = def.await()
                    if (!approved) {
                        updateMsg(toolId) {
                            it.copy(
                                shellState = ShellRunState.STOPPED,
                                shellLines = listOf(ShellOutputLine("Ejecución rechazada por el usuario.", isError = true)),
                                stats = "Rechazado",
                                isStreaming = false,
                            )
                        }
                        currentPrompt = "[SHELL RECHAZADO POR EL USUARIO]\nNo se ejecutó `$cmd`. Responde al usuario sin ejecutar ese comando."
                        continue
                    }
                    updateMsg(toolId) { it.copy(shellState = ShellRunState.RUNNING, isStreaming = true) }
                }

                serviceRef?.touchActivity("Shell: $cmd")
                val res = ShellTool.runInteractive(
                    sessionId = toolId,
                    command = cmd,
                    workingDir = appCtx.filesDir,
                    allowWebInShell = webEnabled,
                ) { line ->
                    updateMsg(toolId) { m -> m.copy(shellLines = m.shellLines + line) }
                }
                val finalState = when {
                    res.stoppedByUser -> ShellRunState.STOPPED
                    res.exitCode == 0 -> ShellRunState.COMPLETED
                    else -> ShellRunState.FAILED
                }
                updateMsg(toolId) {
                    it.copy(
                        shellState = finalState,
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
                val needAsk = (approvalPolicy == ToolApprovalPolicy.ASK_EVERY_TIME)
                messagesFlow.update {
                    it + ChatMessage(
                        id = toolId,
                        isUser = false,
                        agentRole = "Consulta Web",
                        shellCommand = query,
                        isWebTool = true,
                        shellState = if (needAsk) ShellRunState.PENDING_PERMISSION else ShellRunState.RUNNING,
                        content = if (needAsk) "El modelo solicita consultar: `$query`" else "Consultando `$query`...",
                        isStreaming = !needAsk,
                    )
                }

                if (needAsk) {
                    val def = CompletableDeferred<Boolean>()
                    pendingApprovals[toolId] = def
                    serviceRef?.touchActivity("Esperando permiso para Web...")
                    val approved = def.await()
                    if (!approved) {
                        updateMsg(toolId) {
                            it.copy(
                                shellState = ShellRunState.STOPPED,
                                content = "Consulta web rechazada por el usuario.",
                                stats = "Web · Rechazado",
                                isStreaming = false,
                            )
                        }
                        currentPrompt = "[WEB RECHAZADA POR EL USUARIO]\nNo se consultó `$query`. Responde usando tu conocimiento local."
                        continue
                    }
                    updateMsg(toolId) {
                        it.copy(shellState = ShellRunState.RUNNING, content = "Consultando `$query`...", isStreaming = true)
                    }
                }

                serviceRef?.touchActivity("Web: $query")
                val webOut = WebTool.fetchOrSearch(query)
                updateMsg(toolId) {
                    it.copy(
                        shellState = ShellRunState.COMPLETED,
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

        // Flush a 80ms (~12 Hz) para mantener la UI super fluida al volver de segundo plano
        uiFlushJob?.cancel()
        uiFlushJob = engineScope.launch {
            while (isActive) {
                delay(80L)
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
        pendingApprovals.values.forEach { it.complete(false) }
        pendingApprovals.clear()
        generationJob?.cancel()
        uiFlushJob?.cancel()
        isGeneratingFlow.value = false
        serviceRef?.releaseWakeLock()
        messagesFlow.update { list ->
            list.map { m ->
                if (m.isStreaming || m.shellState == ShellRunState.PENDING_PERMISSION || m.shellState == ShellRunState.RUNNING) {
                    if (m.shellCommand != null) ShellTool.stopSession(m.id)
                    m.copy(
                        isStreaming = false,
                        liveProgress = "",
                        shellState = if (m.shellCommand != null) ShellRunState.STOPPED else m.shellState,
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
