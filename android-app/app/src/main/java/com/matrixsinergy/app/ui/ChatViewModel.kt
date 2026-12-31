package com.matrixsinergy.app.ui

import android.content.Context
import android.net.Uri
import android.os.PowerManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.matrixsinergy.app.engine.AgentMode
import com.matrixsinergy.app.engine.AgentRoleConfig
import com.matrixsinergy.app.engine.AttachmentItem
import com.matrixsinergy.app.engine.EngineHolder
import com.matrixsinergy.app.engine.EngineSettings
import com.matrixsinergy.app.engine.EngineState
import com.matrixsinergy.app.engine.GpuProfile
import com.matrixsinergy.app.engine.ModelDescriptor
import com.matrixsinergy.app.engine.NativeEngine
import com.matrixsinergy.app.engine.PerfPreset
import com.matrixsinergy.app.engine.ToolApprovalPolicy
import com.matrixsinergy.app.engine.defaultMultiAgentRoles
import com.matrixsinergy.app.service.ModelOrchestratorService
import com.matrixsinergy.app.storage.AppPrefs
import com.matrixsinergy.app.storage.AppThemeMode
import com.matrixsinergy.app.storage.AssetPackBuilder
import com.matrixsinergy.app.storage.ChatRepository
import com.matrixsinergy.app.storage.LocalAssetPack
import com.matrixsinergy.app.storage.SavedChatSummary
import com.matrixsinergy.app.tools.AttachmentHelper
import com.matrixsinergy.app.tools.ShellOutputLine
import com.matrixsinergy.app.tools.ShellRunState
import com.matrixsinergy.app.tools.ShellTool
import com.matrixsinergy.app.tools.SystemMonitor
import com.matrixsinergy.app.tools.SystemTelemetry
import com.matrixsinergy.app.tools.VoiceManager
import com.matrixsinergy.app.tools.WebTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ChatMessage(
    val id: Long,
    val isUser: Boolean,
    val agentRole: String = "MatrixSinergy",
    val thinking: String = "",
    val content: String = "",
    val liveProgress: String = "",
    val stats: String = "",
    val isStreaming: Boolean = false,
    val failed: Boolean = false,
    val retryPrompt: String? = null,
    // Campos para Shell en vivo / Confirmación de herramienta
    val shellCommand: String? = null,
    val isWebTool: Boolean = false,
    val shellState: ShellRunState? = null,
    val shellLines: List<ShellOutputLine> = emptyList(),
)

data class ChatUiState(
    val themeMode: AppThemeMode = AppThemeMode.MATRIX,
    val topology: String = "Inicializando motor Asset ARM64...",
    val gpuProbeStatus: String = EngineHolder.gpuProbeStatusFlow.value,
    val telemetry: SystemTelemetry = SystemTelemetry(),
    val batteryUnrestricted: Boolean = false,
    val localAdbAvailable: Boolean = false,
    val gpuCrashReverted: Boolean = false,
    val webEnabled: Boolean = true,
    val shellEnabled: Boolean = true,
    val toolApprovalPolicy: ToolApprovalPolicy = ToolApprovalPolicy.ASK_EVERY_TIME,
    val autoTtsEnabled: Boolean = false,
    val isSpeaking: Boolean = false,
    val settings: EngineSettings = EngineHolder.settingsFlow.value,
    val multiAgentRoles: List<AgentRoleConfig> = EngineHolder.multiAgentRolesFlow.value,
    val activeModel: ModelDescriptor? = EngineHolder.activeModelFlow.value,
    val engineState: EngineState = EngineHolder.engineStateFlow.value,
    val messages: List<ChatMessage> = EngineHolder.messagesFlow.value,
    val pendingAttachments: List<AttachmentItem> = emptyList(),
    val isLoadingModel: Boolean = false,
    val loadProgress: Float = 0f,
    val loadStage: String = "",
    val isPackingAsset: Boolean = false,
    val packProgress: Float = 0f,
    val packStage: String = "",
    val assetPacks: List<LocalAssetPack> = emptyList(),
    val assetPackDirPath: String = "",
    val savedChats: List<SavedChatSummary> = emptyList(),
    val isGenerating: Boolean = EngineHolder.isGeneratingFlow.value,
    val statusBanner: String = EngineHolder.statusBannerFlow.value,
)

class ChatViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var service: ModelOrchestratorService? = null
    private var appContext: Context? = null
    private var voiceManager: VoiceManager? = null
    private var telemetryJob: Job? = null
    private var observersStarted = false

    private fun engineOrNull(): NativeEngine? = appContext?.let { EngineHolder.get(it) }

    fun initialize(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx

        if (!observersStarted) {
            observersStarted = true
            startProcessObservers()
        }

        if (voiceManager == null) {
            voiceManager = VoiceManager(ctx).also { vm ->
                viewModelScope.launch {
                    vm.isSpeaking.collect { speaking ->
                        _uiState.update { it.copy(isSpeaking = speaking) }
                    }
                }
            }
        }

        startTelemetryLoop(ctx)

        viewModelScope.launch {
            val data = withContext(Dispatchers.IO) {
                val eng = EngineHolder.get(ctx)
                val tel = SystemMonitor.sample(ctx)
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
                val unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName)
                val autoPreset = if (tel.sysTotalMb <= 4400) PerfPreset.CTX_2K else PerfPreset.CTX_4K
                InitData(
                    theme = AppPrefs.getTheme(ctx),
                    webEnabled = AppPrefs.isWebEnabled(ctx),
                    shellEnabled = AppPrefs.isShellEnabled(ctx),
                    approvalPolicy = AppPrefs.getToolApprovalPolicy(ctx),
                    autoTts = AppPrefs.isAutoTtsEnabled(ctx),
                    gpuProfile = AppPrefs.getGpuProfile(ctx),
                    repackTurbo = AppPrefs.isRepackTurboEnabled(ctx),
                    agentMode = AppPrefs.getAgentMode(ctx),
                    roles = AppPrefs.getMultiAgentRoles(ctx),
                    gpuCrashReverted = EngineHolder.gpuCrashRevertedFlow.value,
                    gpuProbeStatus = eng.getGpuProbeStatus(),
                    localAdb = ShellTool.isLocalAdbAvailable(),
                    topology = eng.getTopologySummary(),
                    state = eng.getState(),
                    telemetry = tel,
                    batteryUnrestricted = unrestricted,
                    packs = AssetPackBuilder.listPacks(ctx),
                    dirPath = AssetPackBuilder.assetPackDir(ctx).absolutePath,
                    chats = ChatRepository.listChats(ctx),
                    autoPreset = autoPreset,
                )
            }
            val existingModel = EngineHolder.activeModelFlow.value
            val baseSettings = if (existingModel != null) {
                EngineHolder.settingsFlow.value.copy(
                    gpuProfile = data.gpuProfile,
                    repackWeights = data.repackTurbo,
                    agentMode = data.agentMode,
                )
            } else {
                EngineHolder.settingsFlow.value.copy(
                    preset = data.autoPreset,
                    nCtx = data.autoPreset.nCtx,
                    nBatch = data.autoPreset.nBatch,
                    nUbatch = data.autoPreset.nUbatch,
                    gpuProfile = data.gpuProfile,
                    repackWeights = data.repackTurbo,
                    agentMode = data.agentMode,
                )
            }
            EngineHolder.settingsFlow.value = baseSettings
            EngineHolder.multiAgentRolesFlow.value = data.roles
            EngineHolder.gpuProbeStatusFlow.value = data.gpuProbeStatus

            _uiState.update { cur ->
                cur.copy(
                    themeMode = data.theme,
                    webEnabled = data.webEnabled,
                    shellEnabled = data.shellEnabled,
                    toolApprovalPolicy = data.approvalPolicy,
                    autoTtsEnabled = data.autoTts,
                    gpuCrashReverted = data.gpuCrashReverted,
                    gpuProbeStatus = data.gpuProbeStatus,
                    localAdbAvailable = data.localAdb,
                    topology = data.topology,
                    engineState = data.state,
                    telemetry = data.telemetry,
                    batteryUnrestricted = data.batteryUnrestricted,
                    assetPacks = data.packs,
                    assetPackDirPath = data.dirPath,
                    savedChats = data.chats,
                    activeModel = existingModel,
                    messages = EngineHolder.messagesFlow.value,
                    settings = baseSettings,
                    multiAgentRoles = data.roles,
                    isGenerating = EngineHolder.isGeneratingFlow.value,
                    statusBanner = EngineHolder.statusBannerFlow.value,
                )
            }
        }
    }

    private fun startProcessObservers() {
        viewModelScope.launch {
            EngineHolder.messagesFlow.collect { msgs ->
                _uiState.update { it.copy(messages = msgs) }
            }
        }
        viewModelScope.launch {
            EngineHolder.isGeneratingFlow.collect { gen ->
                _uiState.update { it.copy(isGenerating = gen) }
            }
        }
        viewModelScope.launch {
            EngineHolder.engineStateFlow.collect { st ->
                _uiState.update { it.copy(engineState = st) }
            }
        }
        viewModelScope.launch {
            EngineHolder.activeModelFlow.collect { m ->
                _uiState.update { it.copy(activeModel = m) }
            }
        }
        viewModelScope.launch {
            EngineHolder.statusBannerFlow.collect { b ->
                _uiState.update { it.copy(statusBanner = b) }
            }
        }
        viewModelScope.launch {
            EngineHolder.gpuProbeStatusFlow.collect { s ->
                _uiState.update { it.copy(gpuProbeStatus = s) }
            }
        }
        viewModelScope.launch {
            EngineHolder.multiAgentRolesFlow.collect { roles ->
                _uiState.update { it.copy(multiAgentRoles = roles) }
            }
        }
    }

    private fun startTelemetryLoop(ctx: Context) {
        telemetryJob?.cancel()
        telemetryJob = viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                val sample = SystemMonitor.sample(ctx)
                _uiState.update { it.copy(telemetry = sample) }
                delay(2500L)
            }
        }
    }

    fun attachService(svc: ModelOrchestratorService) {
        service = svc
        EngineHolder.attachService(svc)
    }

    fun setThemeMode(mode: AppThemeMode) {
        val ctx = appContext ?: return
        AppPrefs.setTheme(ctx, mode)
        _uiState.update { it.copy(themeMode = mode) }
    }

    fun setWebEnabled(enabled: Boolean) {
        val ctx = appContext ?: return
        AppPrefs.setWebEnabled(ctx, enabled)
        _uiState.update { it.copy(webEnabled = enabled) }
    }

    fun setShellEnabled(enabled: Boolean) {
        val ctx = appContext ?: return
        AppPrefs.setShellEnabled(ctx, enabled)
        _uiState.update { it.copy(shellEnabled = enabled) }
    }

    fun setToolApprovalPolicy(policy: ToolApprovalPolicy) {
        val ctx = appContext ?: return
        AppPrefs.setToolApprovalPolicy(ctx, policy)
        _uiState.update { it.copy(toolApprovalPolicy = policy) }
    }

    fun setAutoTtsEnabled(enabled: Boolean) {
        val ctx = appContext ?: return
        AppPrefs.setAutoTtsEnabled(ctx, enabled)
        _uiState.update { it.copy(autoTtsEnabled = enabled) }
    }

    fun setGpuProfile(profile: GpuProfile) {
        val ctx = appContext ?: return
        AppPrefs.setGpuProfile(ctx, profile)
        updateSettings { it.copy(gpuProfile = profile) }
    }

    fun setRepackTurbo(enabled: Boolean) {
        val ctx = appContext ?: return
        AppPrefs.setRepackTurboEnabled(ctx, enabled)
        updateSettings { it.copy(repackWeights = enabled) }
    }

    fun setAgentMode(mode: AgentMode) {
        val ctx = appContext ?: return
        AppPrefs.setAgentMode(ctx, mode)
        updateSettings { it.copy(agentMode = mode) }
    }

    fun updateAgentRole(roleId: Int, transform: (AgentRoleConfig) -> AgentRoleConfig) {
        val ctx = appContext ?: return
        val updated = _uiState.value.multiAgentRoles.map { if (it.id == roleId) transform(it) else it }
        AppPrefs.setMultiAgentRoles(ctx, updated)
        EngineHolder.multiAgentRolesFlow.value = updated
    }

    fun resetAgentRoles() {
        val ctx = appContext ?: return
        val defs = defaultMultiAgentRoles()
        AppPrefs.setMultiAgentRoles(ctx, defs)
        EngineHolder.multiAgentRolesFlow.value = defs
    }

    fun approveTool(msgId: Long, allow: Boolean) {
        EngineHolder.approveTool(msgId, allow)
    }

    fun sendShellInput(msgId: Long, text: String) {
        EngineHolder.sendShellInput(msgId, text)
    }

    fun stopShell(msgId: Long) {
        EngineHolder.stopShell(msgId)
    }

    fun rerunShell(msgId: Long, command: String) {
        val ctx = appContext ?: return
        EngineHolder.rerunShellCard(ctx, msgId, command, _uiState.value.webEnabled)
    }

    fun speakText(text: String) {
        voiceManager?.speak(text)
    }

    fun stopSpeaking() {
        voiceManager?.stop()
    }

    fun addAttachment(context: Context, uri: Uri) {
        val ctx = context.applicationContext
        viewModelScope.launch {
            val item = AttachmentHelper.inspectUri(ctx, uri) ?: return@launch
            _uiState.update { it.copy(pendingAttachments = it.pendingAttachments + item) }
        }
    }

    fun removeAttachment(id: String) {
        _uiState.update { st ->
            st.copy(pendingAttachments = st.pendingAttachments.filterNot { it.id == id })
        }
    }

    fun refreshSystemStatus() {
        val ctx = appContext ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val tel = SystemMonitor.sample(ctx)
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            val unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName)
            val packs = AssetPackBuilder.listPacks(ctx)
            val chats = ChatRepository.listChats(ctx)
            _uiState.update {
                it.copy(
                    telemetry = tel,
                    batteryUnrestricted = unrestricted,
                    assetPacks = packs,
                    savedChats = chats,
                )
            }
        }
    }

    fun selectPreset(preset: PerfPreset) {
        updateSettings {
            it.copy(
                preset = preset,
                nCtx = preset.nCtx,
                nBatch = preset.nBatch,
                nUbatch = preset.nUbatch,
            )
        }
    }

    fun updateSettings(transform: (EngineSettings) -> EngineSettings) {
        var updated = _uiState.value.settings
        _uiState.update { st ->
            updated = transform(st.settings)
            st.copy(settings = updated)
        }
        EngineHolder.settingsFlow.value = updated
        viewModelScope.launch(Dispatchers.IO) {
            engineOrNull()?.updateRuntimeConfig(updated)
        }
    }

    fun reloadActiveModel() {
        val ctx = appContext ?: return
        val active = _uiState.value.activeModel ?: return
        val uri = Uri.parse(active.uriString)
        if (uri.scheme == "file") {
            val f = File(uri.path ?: return)
            if (f.isFile) loadModelFromFile(f)
        } else {
            loadModel(ctx, uri, active.displayName)
        }
    }

    fun packAndMountGguf(context: Context, sourceUri: Uri, displayName: String) {
        val ctx = context.applicationContext
        appContext = ctx
        if (_uiState.value.isPackingAsset || _uiState.value.isLoadingModel) return
        service?.acquireWakeLock()
        EngineHolder.statusBannerFlow.value = "Creando .pak en Android/data/.../assetpacks/"
        _uiState.update {
            it.copy(
                isPackingAsset = true,
                packProgress = 0.01f,
                packStage = "Preparando Asset Pack 4KB...",
            )
        }
        viewModelScope.launch {
            val res = AssetPackBuilder.packGgufFromUri(ctx, sourceUri, displayName) { p, stage ->
                _uiState.update { it.copy(packProgress = p, packStage = stage) }
            }
            res.onSuccess { pack ->
                val packs = withContext(Dispatchers.IO) { AssetPackBuilder.listPacks(ctx) }
                EngineHolder.statusBannerFlow.value = "Asset Pack creado: ${pack.file.name}. Montando..."
                _uiState.update {
                    it.copy(
                        isPackingAsset = false,
                        packProgress = 1f,
                        packStage = "",
                        assetPacks = packs,
                    )
                }
                loadModelFromFile(pack.file)
            }.onFailure { err ->
                service?.releaseWakeLock()
                EngineHolder.statusBannerFlow.value = "Error creando .pak: ${err.message}"
                _uiState.update {
                    it.copy(
                        isPackingAsset = false,
                        packProgress = 0f,
                        packStage = "",
                    )
                }
            }
        }
    }

    fun deleteAssetPack(pack: LocalAssetPack) {
        val ctx = appContext ?: return
        viewModelScope.launch(Dispatchers.IO) {
            pack.file.delete()
            val packs = AssetPackBuilder.listPacks(ctx)
            _uiState.update { it.copy(assetPacks = packs) }
        }
    }

    fun loadModelFromFile(file: File) {
        val ctx = appContext ?: return
        val eng = EngineHolder.get(ctx)
        if (_uiState.value.isLoadingModel) return
        persistCurrentChat()
        service?.acquireWakeLock()
        val settings = _uiState.value.settings
        EngineHolder.statusBannerFlow.value = "Montando ${file.name} (Zero-Copy Directo)..."
        _uiState.update {
            it.copy(
                isLoadingModel = true,
                loadProgress = 0.02f,
                loadStage = "Montando Asset ${file.name}...",
            )
        }
        EngineHolder.engineScope.launch {
            val res = eng.loadModelFromFile(file, settings) { p, stage ->
                _uiState.update { it.copy(loadProgress = p, loadStage = stage) }
            }
            handleLoadResult(ctx, eng, res)
        }
    }

    fun loadModel(context: Context, uri: Uri, displayName: String) {
        val ctx = context.applicationContext
        appContext = ctx
        val eng = EngineHolder.get(ctx)
        if (_uiState.value.isLoadingModel) return
        persistCurrentChat()
        service?.acquireWakeLock()
        val settings = _uiState.value.settings
        EngineHolder.statusBannerFlow.value = "Montando $displayName (Zero-Copy)..."
        _uiState.update {
            it.copy(
                isLoadingModel = true,
                loadProgress = 0.02f,
                loadStage = "Abriendo $displayName...",
            )
        }
        EngineHolder.engineScope.launch {
            val res = eng.loadModelFromUri(ctx, uri, displayName, settings) { p, stage ->
                _uiState.update { it.copy(loadProgress = p, loadStage = stage) }
            }
            handleLoadResult(ctx, eng, res)
        }
    }

    private suspend fun handleLoadResult(
        context: Context,
        eng: NativeEngine,
        res: Result<ModelDescriptor>,
    ) {
        service?.releaseWakeLock()
        EngineHolder.gpuProbeStatusFlow.value = eng.getGpuProbeStatus()
        res.onSuccess { desc ->
            val savedMsgs = withContext(Dispatchers.IO) {
                ChatRepository.loadChat(context, desc.displayName)
            }
            EngineHolder.syncIdCounter(savedMsgs)
            withContext(Dispatchers.IO) {
                val pairs = savedMsgs.map { m ->
                    (if (m.isUser) "user" else "assistant") to m.content
                }.filter { it.second.isNotBlank() }
                eng.setHistory(pairs)
            }
            val fmtTag = when {
                desc.isPak && desc.isDirectAsset -> "Asset .pak Directo"
                desc.isPak -> "Asset .pak SAF"
                desc.isDirectAsset -> "GGUF Directo"
                else -> "GGUF SAF"
            }
            val accelTag = if (desc.gpuLayers > 0) "GPU (${desc.gpuLayers}L)" else "CPU ARM64"
            val banner = "$fmtTag · $accelTag · KV q4_0 · ctx ${desc.nCtx}/${desc.trainCtx}"
            service?.touchActivity("${desc.displayName} · $accelTag · ctx ${desc.nCtx}")
            val chats = withContext(Dispatchers.IO) { ChatRepository.listChats(context) }
            EngineHolder.activeModelFlow.value = desc
            EngineHolder.messagesFlow.value = savedMsgs
            EngineHolder.engineStateFlow.value = eng.getState()
            EngineHolder.statusBannerFlow.value = banner
            _uiState.update {
                it.copy(
                    isLoadingModel = false,
                    loadProgress = 1f,
                    loadStage = "",
                    savedChats = chats,
                    topology = eng.getTopologySummary(),
                )
            }
            refreshSystemStatus()
        }.onFailure { err ->
            EngineHolder.engineStateFlow.value = eng.getState()
            EngineHolder.statusBannerFlow.value = "Error al montar: ${err.message}"
            _uiState.update {
                it.copy(
                    isLoadingModel = false,
                    loadProgress = 0f,
                    loadStage = "",
                )
            }
        }
    }

    fun cancelLoadOrGeneration() {
        engineOrNull()?.cancel()
        stopGeneration()
    }

    fun retryPrompt(prompt: String) {
        if (prompt.isBlank()) return
        sendPrompt(prompt)
    }

    fun sendPrompt(rawPrompt: String) {
        val ctx = appContext ?: return
        val clean = rawPrompt.trim()
        val attachments = _uiState.value.pendingAttachments
        if ((clean.isEmpty() && attachments.isEmpty()) || _uiState.value.isGenerating || _uiState.value.isLoadingModel) {
            return
        }
        _uiState.update { it.copy(pendingAttachments = emptyList()) }

        // Atajo manual /sh (en tarjeta interactiva en vivo)
        if (clean.startsWith("/sh ") || clean == "/sh") {
            val cmd = clean.removePrefix("/sh").trim()
            val userMsg = ChatMessage(id = EngineHolder.nextMsgId(), isUser = true, content = "/sh $cmd", retryPrompt = "/sh $cmd")
            val outId = EngineHolder.nextMsgId()
            val card = ChatMessage(
                id = outId,
                isUser = false,
                agentRole = "Shell en vivo",
                shellCommand = cmd,
                shellState = ShellRunState.RUNNING,
                isStreaming = true,
            )
            EngineHolder.messagesFlow.update { it + userMsg + card }
            EngineHolder.rerunShellCard(ctx, outId, cmd, _uiState.value.webEnabled)
            return
        }

        // Atajo manual /web
        if (clean.startsWith("/web ") || clean == "/web") {
            val query = clean.removePrefix("/web").trim()
            runManualWeb(ctx, query)
            return
        }

        if (_uiState.value.activeModel == null) {
            val msg = ChatMessage(
                id = EngineHolder.nextMsgId(),
                isUser = false,
                content = "Monta un modelo `.pak` o `.gguf` primero para ejecutar este prompt.",
                failed = true,
                retryPrompt = clean,
            )
            EngineHolder.messagesFlow.update { it + msg }
            return
        }

        val attachDisplay = if (attachments.isNotEmpty()) {
            val names = attachments.joinToString(", ") { it.displayName }
            if (clean.isEmpty()) "[Adjuntos: $names]" else "$clean\n\nAdjuntos: $names"
        } else {
            clean
        }
        val attachContext = AttachmentHelper.formatForPrompt(attachments)
        val fullPrompt = if (attachContext.isNotEmpty()) "$attachContext\n$clean".trim() else clean

        EngineHolder.runPromptInBackground(
            context = ctx,
            displayUserText = attachDisplay,
            modelPrompt = fullPrompt,
            retryPayload = clean,
            shellEnabled = _uiState.value.shellEnabled,
            webEnabled = _uiState.value.webEnabled,
            approvalPolicy = _uiState.value.toolApprovalPolicy,
            onFinishedSpeak = { finalTxt ->
                if (_uiState.value.autoTtsEnabled) speakText(finalTxt)
            },
        )
    }

    private fun runManualWeb(ctx: Context, query: String) {
        if (_uiState.value.activeModel == null) {
            val userMsg = ChatMessage(id = EngineHolder.nextMsgId(), isUser = true, content = "/web $query", retryPrompt = "/web $query")
            val outId = EngineHolder.nextMsgId()
            val pending = ChatMessage(id = outId, isUser = false, agentRole = "Web", content = "Consultando `$query`...", isStreaming = true)
            EngineHolder.messagesFlow.update { it + userMsg + pending }
            EngineHolder.engineScope.launch {
                val webText = WebTool.fetchOrSearch(query)
                EngineHolder.messagesFlow.update { list ->
                    list.map {
                        if (it.id == outId) it.copy(
                            content = "### Resultado Web\n$webText",
                            stats = "Web · sin modelo activo",
                            isStreaming = false,
                        ) else it
                    }
                }
            }
        } else {
            EngineHolder.engineScope.launch {
                val webText = WebTool.fetchOrSearch(query)
                val prompt = "Usa esta información web para responder en español:\n\n[WEB]\n$webText\n[/WEB]\n\nConsulta: $query"
                EngineHolder.runPromptInBackground(
                    context = ctx,
                    displayUserText = "/web $query",
                    modelPrompt = prompt,
                    retryPayload = "/web $query",
                    shellEnabled = _uiState.value.shellEnabled,
                    webEnabled = _uiState.value.webEnabled,
                    approvalPolicy = _uiState.value.toolApprovalPolicy,
                    onFinishedSpeak = { finalTxt ->
                        if (_uiState.value.autoTtsEnabled) speakText(finalTxt)
                    },
                )
            }
        }
    }

    fun newChat() {
        stopGeneration()
        stopSpeaking()
        val modelName = _uiState.value.activeModel?.displayName
        val ctx = appContext
        viewModelScope.launch(Dispatchers.IO) {
            engineOrNull()?.clearHistory()
            if (ctx != null && modelName != null) {
                ChatRepository.deleteChat(ctx, modelName)
                val chats = ChatRepository.listChats(ctx)
                _uiState.update { it.copy(savedChats = chats) }
            }
        }
        EngineHolder.messagesFlow.value = emptyList()
        _uiState.update { it.copy(pendingAttachments = emptyList()) }
    }

    fun stopGeneration() {
        EngineHolder.stopGeneration(appContext)
    }

    fun idleSleep() {
        stopGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            engineOrNull()?.sleepIdle()
            service?.updateNotification("Reposo corto · Nivel 1")
            EngineHolder.engineStateFlow.value = EngineState.IDLE_SLEEPING
            EngineHolder.statusBannerFlow.value = "Nivel 1 (KV y Page Cache liberados)"
            refreshSystemStatus()
        }
    }

    fun coldSleep() {
        persistCurrentChat()
        stopGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            engineOrNull()?.unloadCold()
            service?.updateNotification("Descargado en frío · Nivel 2")
            EngineHolder.activeModelFlow.value = null
            EngineHolder.engineStateFlow.value = EngineState.COLD_UNLOADED
            EngineHolder.statusBannerFlow.value = "Modelo descargado (Nivel 2 · Frío)"
            refreshSystemStatus()
        }
    }

    private fun persistCurrentChat() {
        val ctx = appContext ?: return
        val modelName = _uiState.value.activeModel?.displayName ?: return
        val msgs = _uiState.value.messages
        viewModelScope.launch(Dispatchers.IO) {
            ChatRepository.saveChat(ctx, modelName, msgs)
            val chats = ChatRepository.listChats(ctx)
            _uiState.update { it.copy(savedChats = chats) }
        }
    }

    override fun onCleared() {
        telemetryJob?.cancel()
        voiceManager?.shutdown()
        voiceManager = null
        super.onCleared()
    }

    private data class InitData(
        val theme: AppThemeMode,
        val webEnabled: Boolean,
        val shellEnabled: Boolean,
        val approvalPolicy: ToolApprovalPolicy,
        val autoTts: Boolean,
        val gpuProfile: GpuProfile,
        val repackTurbo: Boolean,
        val agentMode: AgentMode,
        val roles: List<AgentRoleConfig>,
        val gpuCrashReverted: Boolean,
        val gpuProbeStatus: String,
        val localAdb: Boolean,
        val topology: String,
        val state: EngineState,
        val telemetry: SystemTelemetry,
        val batteryUnrestricted: Boolean,
        val packs: List<LocalAssetPack>,
        val dirPath: String,
        val chats: List<SavedChatSummary>,
        val autoPreset: PerfPreset,
    )
}
