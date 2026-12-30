package com.matrixsinergy.app.ui

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.PowerManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.matrixsinergy.app.engine.EngineHolder
import com.matrixsinergy.app.engine.EngineSettings
import com.matrixsinergy.app.engine.EngineState
import com.matrixsinergy.app.engine.ModelDescriptor
import com.matrixsinergy.app.engine.NativeEngine
import com.matrixsinergy.app.engine.PerfPreset
import com.matrixsinergy.app.engine.StreamEvent
import com.matrixsinergy.app.service.ModelOrchestratorService
import com.matrixsinergy.app.storage.AssetPackBuilder
import com.matrixsinergy.app.storage.ChatRepository
import com.matrixsinergy.app.storage.LocalAssetPack
import com.matrixsinergy.app.storage.SavedChatSummary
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
    val topology: String = "Inicializando motor Asset ARM64...",
    val ramSummary: String = "",
    val batteryUnrestricted: Boolean = false,
    val settings: EngineSettings = EngineSettings(),
    val activeModel: ModelDescriptor? = null,
    val engineState: EngineState = EngineState.COLD_UNLOADED,
    val messages: List<ChatMessage> = emptyList(),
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
    val statusBanner: String = "Sin modelo montado",
)

class ChatViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var service: ModelOrchestratorService? = null
    private var appContext: Context? = null
    private var generationJob: Job? = null
    private var uiFlushJob: Job? = null
    private var nextId = 1L

    private fun engineOrNull(): NativeEngine? = appContext?.let { EngineHolder.get(it) }

    fun initialize(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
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
                // Auto-seleccionar preset seguro segun RAM fisica (ej. 4GB CAT S52 -> Eco 2K)
                val autoPreset = when {
                    totalMb <= 4400 -> PerfPreset.ECO
                    else -> PerfPreset.BALANCED
                }
                InitData(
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
            _uiState.update { cur ->
                val usePreset = if (cur.activeModel == null) data.autoPreset else cur.settings.preset
                cur.copy(
                    topology = data.topology,
                    engineState = data.state,
                    ramSummary = data.ramSummary,
                    batteryUnrestricted = data.batteryUnrestricted,
                    assetPacks = data.packs,
                    assetPackDirPath = data.dirPath,
                    savedChats = data.chats,
                    settings = cur.settings.copy(
                        preset = usePreset,
                        nCtx = usePreset.nCtx,
                        nBatch = usePreset.nBatch,
                        nUbatch = usePreset.nUbatch,
                    )
                )
            }
        }
    }

    fun attachService(svc: ModelOrchestratorService) {
        service = svc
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
        viewModelScope.launch(Dispatchers.IO) {
            engineOrNull()?.updateRuntimeConfig(updated)
        }
    }

    fun packAndMountGguf(context: Context, sourceUri: Uri, displayName: String) {
        val ctx = context.applicationContext
        appContext = ctx
        if (_uiState.value.isPackingAsset || _uiState.value.isLoadingModel) return
        service?.acquireWakeLock()
        _uiState.update {
            it.copy(
                isPackingAsset = true,
                packProgress = 0.01f,
                packStage = "Preparando Asset Pack 4KB...",
                statusBanner = "Creando .pak en Android/data/.../assetpacks/",
            )
        }
        viewModelScope.launch {
            val res = AssetPackBuilder.packGgufFromUri(ctx, sourceUri, displayName) { p, stage ->
                _uiState.update { it.copy(packProgress = p, packStage = stage) }
            }
            res.onSuccess { pack ->
                val packs = withContext(Dispatchers.IO) { AssetPackBuilder.listPacks(ctx) }
                _uiState.update {
                    it.copy(
                        isPackingAsset = false,
                        packProgress = 1f,
                        packStage = "",
                        assetPacks = packs,
                        statusBanner = "Asset Pack creado: ${pack.file.name}. Montando...",
                    )
                }
                // Auto-montar el Asset Pack recien creado en zero-copy
                loadModelFromFile(pack.file)
            }.onFailure { err ->
                service?.releaseWakeLock()
                _uiState.update {
                    it.copy(
                        isPackingAsset = false,
                        packProgress = 0f,
                        packStage = "",
                        statusBanner = "Error creando .pak: ${err.message}",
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
        _uiState.update {
            it.copy(
                isLoadingModel = true,
                loadProgress = 0.02f,
                loadStage = "Montando Asset ${file.name}...",
                statusBanner = "Montando ${file.name} (Zero-Copy)...",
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
        _uiState.update {
            it.copy(
                isLoadingModel = true,
                loadProgress = 0.02f,
                loadStage = "Abriendo $displayName...",
                statusBanner = "Montando $displayName (Zero-Copy)...",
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
            service?.touchActivity("${desc.displayName} · ctx ${desc.nCtx}")
            val chats = withContext(Dispatchers.IO) { ChatRepository.listChats(context) }
            _uiState.update {
                it.copy(
                    isLoadingModel = false,
                    loadProgress = 1f,
                    loadStage = "",
                    activeModel = desc,
                    messages = savedMsgs,
                    savedChats = chats,
                    engineState = eng.getState(),
                    statusBanner = "$fmtTag · KV q4_0 · ${desc.tensorCount} tensores · ctx ${desc.nCtx}",
                )
            }
            refreshSystemStatus()
        }.onFailure { err ->
            _uiState.update {
                it.copy(
                    isLoadingModel = false,
                    loadProgress = 0f,
                    loadStage = "",
                    engineState = eng.getState(),
                    statusBanner = "Error al montar: ${err.message}",
                )
            }
        }
    }

    fun cancelLoadOrGeneration() {
        engineOrNull()?.cancel()
        stopGeneration()
    }

    fun sendPrompt(prompt: String) {
        val clean = prompt.trim()
        val eng = engineOrNull() ?: return
        if (clean.isEmpty() || _uiState.value.isGenerating || _uiState.value.isLoadingModel) return

        val userMsg = ChatMessage(id = nextId++, isUser = true, content = clean)
        val asstId = nextId++
        val asstMsg = ChatMessage(id = asstId, isUser = false, isStreaming = true)

        _uiState.update {
            it.copy(
                messages = it.messages + userMsg + asstMsg,
                isGenerating = true,
                engineState = EngineState.GENERATING,
            )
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
                eng.generateStream(clean).collect { ev ->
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
                            val st = if (ev.cancelled) {
                                "Detenido · %.1fs · %d tok".format(ev.totalMs / 1000.0, ev.generatedTokens)
                            } else {
                                "%.1fs · ttft %.1fs · %d in$cacheInfo / %d out · %.1f tok/s".format(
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
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun stopGeneration() {
        engineOrNull()?.cancel()
        generationJob?.cancel()
        uiFlushJob?.cancel()
        service?.releaseWakeLock()
        _uiState.update { st ->
            st.copy(
                isGenerating = false,
                engineState = engineOrNull()?.getState() ?: EngineState.COLD_UNLOADED,
                messages = st.messages.map { m ->
                    if (m.isStreaming) m.copy(isStreaming = false, stats = m.stats.ifEmpty { "Detenido" }) else m
                }
            )
        }
        persistCurrentChat()
    }

    fun idleSleep() {
        stopGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            engineOrNull()?.sleepIdle()
            service?.updateNotification("Reposo corto · Nivel 1")
            _uiState.update {
                it.copy(
                    engineState = EngineState.IDLE_SLEEPING,
                    statusBanner = "Nivel 1 (KV liberado, mmap Asset listo)"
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
            _uiState.update {
                it.copy(
                    activeModel = null,
                    engineState = EngineState.COLD_UNLOADED,
                    statusBanner = "Modelo descargado (Nivel 2 · Frío)"
                )
            }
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

    private fun updateMessage(id: Long, transform: (ChatMessage) -> ChatMessage) {
        _uiState.update { st ->
            st.copy(messages = st.messages.map { if (it.id == id) transform(it) else it })
        }
    }

    private data class InitData(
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
