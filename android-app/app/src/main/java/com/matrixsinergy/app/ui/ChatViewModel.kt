package com.matrixsinergy.app.ui

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.PowerManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.matrixsinergy.app.engine.AttachmentItem
import com.matrixsinergy.app.engine.EngineHolder
import com.matrixsinergy.app.engine.EngineSettings
import com.matrixsinergy.app.engine.EngineState
import com.matrixsinergy.app.engine.ModelDescriptor
import com.matrixsinergy.app.engine.NativeEngine
import com.matrixsinergy.app.engine.PerfPreset
import com.matrixsinergy.app.engine.StreamEvent
import com.matrixsinergy.app.service.ModelOrchestratorService
import com.matrixsinergy.app.storage.AppPrefs
import com.matrixsinergy.app.storage.AppThemeMode
import com.matrixsinergy.app.storage.AssetPackBuilder
import com.matrixsinergy.app.storage.ChatRepository
import com.matrixsinergy.app.storage.LocalAssetPack
import com.matrixsinergy.app.storage.SavedChatSummary
import com.matrixsinergy.app.tools.AttachmentHelper
import com.matrixsinergy.app.tools.ShellTool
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
    val thinking: String = "",
    val content: String = "",
    val stats: String = "",
    val isStreaming: Boolean = false,
)

data class ChatUiState(
    val themeMode: AppThemeMode = AppThemeMode.MATRIX,
    val topology: String = "Inicializando motor Asset ARM64...",
    val ramSummary: String = "",
    val batteryUnrestricted: Boolean = false,
    val localAdbAvailable: Boolean = false,
    val gpuCrashReverted: Boolean = false,
    val webEnabled: Boolean = true,
    val shellEnabled: Boolean = true,
    val autoTtsEnabled: Boolean = false,
    val isSpeaking: Boolean = false,
    val settings: EngineSettings = EngineHolder.settingsFlow.value,
    val activeModel: ModelDescriptor? = EngineHolder.activeModelFlow.value,
    val engineState: EngineState = EngineState.COLD_UNLOADED,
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
    val isGenerating: Boolean = false,
    val statusBanner: String = EngineHolder.statusBannerFlow.value,
)

class ChatViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var service: ModelOrchestratorService? = null
    private var appContext: Context? = null
    private var voiceManager: VoiceManager? = null
    private var generationJob: Job? = null
    private var uiFlushJob: Job? = null
    private var nextId = (EngineHolder.messagesFlow.value.maxOfOrNull { it.id } ?: 0L) + 1L

    private fun engineOrNull(): NativeEngine? = appContext?.let { EngineHolder.get(it) }

    fun initialize(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (voiceManager == null) {
            voiceManager = VoiceManager(ctx).also { vm ->
                viewModelScope.launch {
                    vm.isSpeaking.collect { speaking ->
                        _uiState.update { it.copy(isSpeaking = speaking) }
                    }
                }
            }
        }
        viewModelScope.launch {
            val data = withContext(Dispatchers.IO) {
                val eng = EngineHolder.get(ctx)
                val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val mi = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                val availMb = mi.availMem / (1024 * 1024)
                val totalMb = mi.totalMem / (1024 * 1024)
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
                val unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName)
                val autoPreset = if (totalMb <= 4400) PerfPreset.CTX_2K else PerfPreset.CTX_4K
                InitData(
                    theme = AppPrefs.getTheme(ctx),
                    webEnabled = AppPrefs.isWebEnabled(ctx),
                    shellEnabled = AppPrefs.isShellEnabled(ctx),
                    autoTts = AppPrefs.isAutoTtsEnabled(ctx),
                    useVulkan = AppPrefs.isGpuRequested(ctx),
                    gpuCrashReverted = EngineHolder.gpuCrashRevertedFlow.value,
                    localAdb = ShellTool.isLocalAdbAvailable(),
                    topology = eng.getTopologySummary(),
                    state = eng.getState(),
                    ramSummary = "RAM libre: $availMb MB / $totalMb MB",
                    batteryUnrestricted = unrestricted,
                    packs = AssetPackBuilder.listPacks(ctx),
                    dirPath = AssetPackBuilder.assetPackDir(ctx).absolutePath,
                    chats = ChatRepository.listChats(ctx),
                    autoPreset = autoPreset,
                )
            }
            val existingModel = EngineHolder.activeModelFlow.value
            val existingMessages = EngineHolder.messagesFlow.value
            val baseSettings = if (existingModel != null) {
                EngineHolder.settingsFlow.value.copy(useVulkan = data.useVulkan)
            } else {
                EngineHolder.settingsFlow.value.copy(
                    preset = data.autoPreset,
                    nCtx = data.autoPreset.nCtx,
                    nBatch = data.autoPreset.nBatch,
                    nUbatch = data.autoPreset.nUbatch,
                    useVulkan = data.useVulkan,
                )
            }
            EngineHolder.settingsFlow.value = baseSettings
            nextId = (existingMessages.maxOfOrNull { it.id } ?: 0L) + 1L

            _uiState.update { cur ->
                cur.copy(
                    themeMode = data.theme,
                    webEnabled = data.webEnabled,
                    shellEnabled = data.shellEnabled,
                    autoTtsEnabled = data.autoTts,
                    gpuCrashReverted = data.gpuCrashReverted,
                    localAdbAvailable = data.localAdb,
                    topology = data.topology,
                    engineState = data.state,
                    ramSummary = data.ramSummary,
                    batteryUnrestricted = data.batteryUnrestricted,
                    assetPacks = data.packs,
                    assetPackDirPath = data.dirPath,
                    savedChats = data.chats,
                    activeModel = existingModel,
                    messages = existingMessages,
                    settings = baseSettings,
                    statusBanner = EngineHolder.statusBannerFlow.value,
                )
            }
        }
    }

    fun attachService(svc: ModelOrchestratorService) {
        service = svc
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

    fun setAutoTtsEnabled(enabled: Boolean) {
        val ctx = appContext ?: return
        AppPrefs.setAutoTtsEnabled(ctx, enabled)
        _uiState.update { it.copy(autoTtsEnabled = enabled) }
    }

    fun setUseVulkan(enabled: Boolean) {
        val ctx = appContext ?: return
        AppPrefs.setGpuRequested(ctx, enabled)
        updateSettings { it.copy(useVulkan = enabled) }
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
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val availMb = mi.availMem / (1024 * 1024)
            val totalMb = mi.totalMem / (1024 * 1024)
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            val unrestricted = pm.isIgnoringBatteryOptimizations(ctx.packageName)
            val packs = AssetPackBuilder.listPacks(ctx)
            val chats = ChatRepository.listChats(ctx)
            _uiState.update {
                it.copy(
                    ramSummary = "RAM libre: $availMb MB / $totalMb MB",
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
        setStatus("Creando .pak en Android/data/.../assetpacks/")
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
                setStatus("Asset Pack creado: ${pack.file.name}. Montando...")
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
                setStatus("Error creando .pak: ${err.message}")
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
        setStatus("Montando ${file.name} (Zero-Copy)...")
        _uiState.update {
            it.copy(
                isLoadingModel = true,
                loadProgress = 0.02f,
                loadStage = "Montando Asset ${file.name}...",
            )
        }
        viewModelScope.launch {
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
        setStatus("Montando $displayName (Zero-Copy)...")
        _uiState.update {
            it.copy(
                isLoadingModel = true,
                loadProgress = 0.02f,
                loadStage = "Abriendo $displayName...",
            )
        }
        viewModelScope.launch {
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
        res.onSuccess { desc ->
            val savedMsgs = withContext(Dispatchers.IO) {
                ChatRepository.loadChat(context, desc.displayName)
            }
            nextId = (savedMsgs.maxOfOrNull { it.id } ?: 0L) + 1L
            withContext(Dispatchers.IO) {
                val pairs = savedMsgs.map { m ->
                    (if (m.isUser) "user" else "assistant") to m.content
                }.filter { it.second.isNotBlank() }
                eng.setHistory(pairs)
            }
            val fmtTag = if (desc.isPak) "Asset .pak 4KB" else "GGUF Zero-Copy"
            val accelTag = if (desc.usedGpu) "GPU Vulkan" else "CPU ARM64"
            val banner = "$fmtTag · $accelTag · KV q4_0 · ctx ${desc.nCtx}/${desc.trainCtx}"
            service?.touchActivity("${desc.displayName} · $accelTag · ctx ${desc.nCtx}")
            val chats = withContext(Dispatchers.IO) { ChatRepository.listChats(context) }
            EngineHolder.activeModelFlow.value = desc
            EngineHolder.messagesFlow.value = savedMsgs
            EngineHolder.statusBannerFlow.value = banner
            _uiState.update {
                it.copy(
                    isLoadingModel = false,
                    loadProgress = 1f,
                    loadStage = "",
                    activeModel = desc,
                    messages = savedMsgs,
                    savedChats = chats,
                    topology = eng.getTopologySummary(),
                    engineState = eng.getState(),
                    statusBanner = banner,
                )
            }
            refreshSystemStatus()
        }.onFailure { err ->
            val banner = "Error al montar: ${err.message}"
            EngineHolder.statusBannerFlow.value = banner
            _uiState.update {
                it.copy(
                    isLoadingModel = false,
                    loadProgress = 0f,
                    loadStage = "",
                    engineState = eng.getState(),
                    statusBanner = banner,
                )
            }
        }
    }

    fun cancelLoadOrGeneration() {
        engineOrNull()?.cancel()
        stopGeneration()
    }

    fun sendPrompt(rawPrompt: String) {
        val clean = rawPrompt.trim()
        val attachments = _uiState.value.pendingAttachments
        if ((clean.isEmpty() && attachments.isEmpty()) || _uiState.value.isGenerating || _uiState.value.isLoadingModel) {
            return
        }
        _uiState.update { it.copy(pendingAttachments = emptyList()) }

        // Comando /sh <cmd> (ejecucion local en shell de Android)
        if (clean.startsWith("/sh ") || clean == "/sh") {
            if (!_uiState.value.shellEnabled) {
                appendSystemMessage("Shell local desactivado. Activalo en el menu lateral > Herramientas.")
                return
            }
            val cmd = clean.removePrefix("/sh").trim()
            runShellCommandInChat(cmd)
            return
        }

        // Comando /web <url|consulta>
        if (clean.startsWith("/web ") || clean == "/web") {
            if (!_uiState.value.webEnabled) {
                appendSystemMessage("Acceso Web desactivado. Activalo en el menu lateral > Herramientas.")
                return
            }
            val query = clean.removePrefix("/web").trim()
            runWebQueryInChat(query)
            return
        }

        val attachDisplay = if (attachments.isNotEmpty()) {
            val names = attachments.joinToString(", ") { it.displayName }
            if (clean.isEmpty()) "[Adjuntos: $names]" else "$clean\n\n📎 $names"
        } else {
            clean
        }
        val attachContext = AttachmentHelper.formatForPrompt(attachments)
        val fullPrompt = if (attachContext.isNotEmpty()) {
            "$attachContext\n$clean".trim()
        } else {
            clean
        }

        dispatchToModel(displayUserText = attachDisplay, modelPrompt = fullPrompt)
    }

    private fun runShellCommandInChat(cmd: String) {
        val userMsg = ChatMessage(id = nextId++, isUser = true, content = "/sh $cmd")
        val outId = nextId++
        val pendingMsg = ChatMessage(id = outId, isUser = false, content = "Ejecutando `$cmd`...", isStreaming = true)
        appendMessages(listOf(userMsg, pendingMsg))

        viewModelScope.launch {
            val res = ShellTool.runCommand(cmd, appContext?.filesDir)
            val body = "```sh\n$ $cmd\n${res.output}\n```"
            val stat = "Shell · exit ${res.exitCode}"
            updateMessage(outId) { it.copy(content = body, stats = stat, isStreaming = false) }
            persistCurrentChat()
        }
    }

    private fun runWebQueryInChat(query: String) {
        val userMsg = ChatMessage(id = nextId++, isUser = true, content = "/web $query")
        val outId = nextId++
        val pendingMsg = ChatMessage(id = outId, isUser = false, content = "Consultando web: `$query`...", isStreaming = true)
        appendMessages(listOf(userMsg, pendingMsg))

        viewModelScope.launch {
            val webText = WebTool.fetchOrSearch(query)
            if (_uiState.value.activeModel == null) {
                updateMessage(outId) {
                    it.copy(
                        content = "### Resultado Web\n$webText",
                        stats = "Web · sin modelo activo",
                        isStreaming = false,
                    )
                }
            } else {
                updateMessage(outId) {
                    it.copy(
                        thinking = "Web consultada (${webText.length} caracteres). Sintetizando respuesta...",
                        content = "",
                        isStreaming = true,
                    )
                }
                val promptWithWeb = "Usa la siguiente informacion obtenida de internet para responder con precision en espanol.\n\n[FUENTE WEB]\n$webText\n[/FUENTE WEB]\n\nConsulta del usuario: $query"
                streamIntoExistingMessage(outId, promptWithWeb)
            }
        }
    }

    private fun dispatchToModel(displayUserText: String, modelPrompt: String) {
        if (_uiState.value.activeModel == null) {
            appendSystemMessage("Monta un modelo .pak o .gguf primero (o usa /web y /sh desde herramientas).")
            return
        }
        val userMsg = ChatMessage(id = nextId++, isUser = true, content = displayUserText)
        val asstId = nextId++
        val asstMsg = ChatMessage(id = asstId, isUser = false, isStreaming = true)
        appendMessages(listOf(userMsg, asstMsg))
        streamIntoExistingMessage(asstId, modelPrompt)
    }

    private fun streamIntoExistingMessage(asstId: Long, modelPrompt: String) {
        val eng = engineOrNull() ?: return
        _uiState.update {
            it.copy(isGenerating = true, engineState = EngineState.GENERATING)
        }
        service?.acquireWakeLock()
        service?.touchActivity("Generando...")

        val thinkBuf = StringBuilder()
        val contentBuf = StringBuilder()
        val bufLock = Any()
        var dirty = false

        fun flushBuffers() {
            val tDelta: String
            val cDelta: String
            synchronized(bufLock) {
                if (!dirty) return
                tDelta = thinkBuf.toString()
                cDelta = contentBuf.toString()
                thinkBuf.setLength(0)
                contentBuf.setLength(0)
                dirty = false
            }
            if (tDelta.isNotEmpty() || cDelta.isNotEmpty()) {
                updateMessage(asstId) { m ->
                    m.copy(
                        thinking = if (tDelta.isNotEmpty()) m.thinking + tDelta else m.thinking,
                        content = if (cDelta.isNotEmpty()) m.content + cDelta else m.content,
                    )
                }
            }
        }

        uiFlushJob?.cancel()
        uiFlushJob = viewModelScope.launch {
            while (isActive) {
                delay(33L)
                flushBuffers()
            }
        }

        generationJob?.cancel()
        generationJob = viewModelScope.launch {
            try {
                eng.generateStream(modelPrompt).collect { ev ->
                    when (ev) {
                        is StreamEvent.Thinking -> synchronized(bufLock) {
                            thinkBuf.append(ev.delta)
                            dirty = true
                        }
                        is StreamEvent.Content -> synchronized(bufLock) {
                            contentBuf.append(ev.delta)
                            dirty = true
                        }
                        is StreamEvent.Complete -> {
                            flushBuffers()
                            uiFlushJob?.cancel()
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
                            updateMessage(asstId) { m -> m.copy(stats = st, isStreaming = false) }
                            service?.releaseWakeLock()
                            service?.touchActivity("Activo · ${_uiState.value.activeModel?.displayName ?: "-"}")
                            _uiState.update {
                                it.copy(isGenerating = false, engineState = eng.getState())
                            }
                            persistCurrentChat()
                            refreshSystemStatus()
                            if (_uiState.value.autoTtsEnabled && !ev.cancelled) {
                                val finalTxt = _uiState.value.messages.firstOrNull { it.id == asstId }?.content.orEmpty()
                                if (finalTxt.isNotBlank()) speakText(finalTxt)
                            }
                        }
                        is StreamEvent.Error -> {
                            flushBuffers()
                            uiFlushJob?.cancel()
                            service?.releaseWakeLock()
                            updateMessage(asstId) { m ->
                                m.copy(content = "Error: ${ev.message}", isStreaming = false)
                            }
                            _uiState.update {
                                it.copy(isGenerating = false, engineState = eng.getState())
                            }
                        }
                    }
                }
            } finally {
                uiFlushJob?.cancel()
                flushBuffers()
                service?.releaseWakeLock()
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
        _uiState.update { it.copy(messages = emptyList(), pendingAttachments = emptyList()) }
    }

    fun stopGeneration() {
        engineOrNull()?.cancel()
        generationJob?.cancel()
        uiFlushJob?.cancel()
        service?.releaseWakeLock()
        _uiState.update { st ->
            val updated = st.messages.map { m ->
                if (m.isStreaming) m.copy(isStreaming = false, stats = m.stats.ifEmpty { "Detenido" }) else m
            }
            EngineHolder.messagesFlow.value = updated
            st.copy(
                isGenerating = false,
                engineState = engineOrNull()?.getState() ?: EngineState.COLD_UNLOADED,
                messages = updated,
            )
        }
        persistCurrentChat()
    }

    fun idleSleep() {
        stopGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            engineOrNull()?.sleepIdle()
            service?.updateNotification("Reposo corto · Nivel 1")
            val banner = "Nivel 1 (KV liberado, mmap Asset listo)"
            EngineHolder.statusBannerFlow.value = banner
            _uiState.update {
                it.copy(
                    engineState = EngineState.IDLE_SLEEPING,
                    statusBanner = banner
                )
            }
            refreshSystemStatus()
        }
    }

    fun coldSleep() {
        persistCurrentChat()
        stopGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            engineOrNull()?.unloadCold()
            service?.updateNotification("Descargado en frío · Nivel 2")
            val banner = "Modelo descargado (Nivel 2 · Frío)"
            EngineHolder.activeModelFlow.value = null
            EngineHolder.statusBannerFlow.value = banner
            _uiState.update {
                it.copy(
                    activeModel = null,
                    engineState = EngineState.COLD_UNLOADED,
                    statusBanner = banner
                )
            }
            refreshSystemStatus()
        }
    }

    private fun setStatus(text: String) {
        EngineHolder.statusBannerFlow.value = text
        _uiState.update { it.copy(statusBanner = text) }
    }

    private fun appendSystemMessage(text: String) {
        val msg = ChatMessage(id = nextId++, isUser = false, content = text)
        appendMessages(listOf(msg))
    }

    private fun appendMessages(newMsgs: List<ChatMessage>) {
        _uiState.update { st ->
            val updated = st.messages + newMsgs
            EngineHolder.messagesFlow.value = updated
            st.copy(messages = updated)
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

    private fun updateMessage(id: Long, transform: (ChatMessage) -> ChatMessage) {
        _uiState.update { st ->
            val updated = st.messages.map { if (it.id == id) transform(it) else it }
            EngineHolder.messagesFlow.value = updated
            st.copy(messages = updated)
        }
    }

    override fun onCleared() {
        voiceManager?.shutdown()
        voiceManager = null
        super.onCleared()
    }

    private data class InitData(
        val theme: AppThemeMode,
        val webEnabled: Boolean,
        val shellEnabled: Boolean,
        val autoTts: Boolean,
        val useVulkan: Boolean,
        val gpuCrashReverted: Boolean,
        val localAdb: Boolean,
        val topology: String,
        val state: EngineState,
        val ramSummary: String,
        val batteryUnrestricted: Boolean,
        val packs: List<LocalAssetPack>,
        val dirPath: String,
        val chats: List<SavedChatSummary>,
        val autoPreset: PerfPreset,
    )
}
