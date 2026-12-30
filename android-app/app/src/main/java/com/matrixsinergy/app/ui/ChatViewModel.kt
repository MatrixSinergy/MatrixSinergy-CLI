package com.matrixsinergy.app.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.matrixsinergy.app.engine.EngineSettings
import com.matrixsinergy.app.engine.EngineState
import com.matrixsinergy.app.engine.ModelDescriptor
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
    val topology: String = "Detectando CPU ARM64...",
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

    fun attachService(context: Context, svc: ModelOrchestratorService) {
        appContext = context.applicationContext
        service = svc
        viewModelScope.launch {
            val (topo, st, packs, dirPath, chats) = withContext(Dispatchers.IO) {
                Quintuple(
                    svc.engine.getTopologySummary(),
                    svc.engine.getState(),
                    AssetPackBuilder.listPacks(context),
                    AssetPackBuilder.assetPackDir(context).absolutePath,
                    ChatRepository.listChats(context),
                )
            }
            _uiState.update {
                it.copy(
                    topology = topo,
                    engineState = st,
                    assetPacks = packs,
                    assetPackDirPath = dirPath,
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
                repackWeights = preset.repackWeights,
                kvType = preset.kvType,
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
            service?.engine?.updateRuntimeConfig(updated)
        }
    }

    fun refreshLocalData() {
        val ctx = appContext ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val packs = AssetPackBuilder.listPacks(ctx)
            val chats = ChatRepository.listChats(ctx)
            _uiState.update { it.copy(assetPacks = packs, savedChats = chats) }
        }
    }

    fun packGgufToAssetPack(context: Context, sourceUri: Uri, displayName: String) {
        if (_uiState.value.isPackingAsset || _uiState.value.isLoadingModel) return
        _uiState.update {
            it.copy(
                isPackingAsset = true,
                packProgress = 0.01f,
                packStage = "Preparando Asset Pack...",
                statusBanner = "Creando .pak en Android/data/.../assetpacks/",
            )
        }
        viewModelScope.launch {
            val res = AssetPackBuilder.packGgufFromUri(context, sourceUri, displayName) { p, stage ->
                _uiState.update { it.copy(packProgress = p, packStage = stage) }
            }
            res.onSuccess { pack ->
                val packs = withContext(Dispatchers.IO) { AssetPackBuilder.listPacks(context) }
                _uiState.update {
                    it.copy(
                        isPackingAsset = false,
                        packProgress = 1f,
                        packStage = "",
                        assetPacks = packs,
                        statusBanner = "Asset Pack guardado: ${pack.file.name} (${pack.sizeBytes / (1024 * 1024)} MB)",
                    )
                }
            }.onFailure { err ->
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
        val svc = service ?: return
        if (_uiState.value.isLoadingModel) return
        persistCurrentChat()
        val settings = _uiState.value.settings
        _uiState.update {
            it.copy(
                isLoadingModel = true,
                loadProgress = 0.02f,
                loadStage = "Abriendo ${file.name}...",
                statusBanner = "Montando ${file.name}...",
            )
        }
        viewModelScope.launch {
            val res = svc.engine.loadModelFromFile(file, settings) { p, stage ->
                _uiState.update { it.copy(loadProgress = p, loadStage = stage) }
            }
            handleLoadResult(ctx, svc, res)
        }
    }

    fun loadModel(context: Context, uri: Uri, displayName: String) {
        val svc = service ?: return
        if (_uiState.value.isLoadingModel) return
        persistCurrentChat()
        val settings = _uiState.value.settings
        _uiState.update {
            it.copy(
                isLoadingModel = true,
                loadProgress = 0.02f,
                loadStage = "Abriendo $displayName...",
                statusBanner = "Montando $displayName...",
            )
        }
        viewModelScope.launch {
            val res = svc.engine.loadModelFromUri(context, uri, displayName, settings) { p, stage ->
                _uiState.update { it.copy(loadProgress = p, loadStage = stage) }
            }
            handleLoadResult(context, svc, res)
        }
    }

    private suspend fun handleLoadResult(
        context: Context,
        svc: ModelOrchestratorService,
        res: Result<ModelDescriptor>,
    ) {
        res.onSuccess { desc ->
            // Cargar el chat persistente propio de este modelo y sincronizarlo con el motor C++
            val savedMsgs = withContext(Dispatchers.IO) {
                ChatRepository.loadChat(context, desc.displayName)
            }
            nextId = (savedMsgs.maxOfOrNull { it.id } ?: 0L) + 1L
            withContext(Dispatchers.IO) {
                val pairs = savedMsgs.map { m ->
                    (if (m.isUser) "user" else "assistant") to m.content
                }.filter { it.second.isNotBlank() }
                svc.engine.setHistory(pairs)
            }
            val modeTag = if (desc.repackWeights) "Repack L1/L2" else "Zero-Copy"
            val fmtTag = if (desc.isPak) ".pak 4KB" else "GGUF v${desc.ggufVersion}"
            svc.touchActivity("${desc.displayName} · ctx ${desc.nCtx}")
            val chats = withContext(Dispatchers.IO) { ChatRepository.listChats(context) }
            _uiState.update {
                it.copy(
                    isLoadingModel = false,
                    loadProgress = 1f,
                    loadStage = "",
                    activeModel = desc,
                    messages = savedMsgs,
                    savedChats = chats,
                    engineState = svc.engine.getState(),
                    statusBanner = "$fmtTag · $modeTag · ${desc.tensorCount} tensores · ctx ${desc.nCtx}",
                )
            }
        }.onFailure { err ->
            _uiState.update {
                it.copy(
                    isLoadingModel = false,
                    loadProgress = 0f,
                    loadStage = "",
                    engineState = svc.engine.getState(),
                    statusBanner = "Error al cargar: ${err.message}",
                )
            }
        }
    }

    fun cancelLoadOrGeneration() {
        service?.engine?.cancel()
        stopGeneration()
    }

    fun sendPrompt(prompt: String) {
        val clean = prompt.trim()
        val svc = service ?: return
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
        svc.touchActivity("Generando...")

        // Tecnica de motor de videojuegos: frame-pacing 30 Hz (33ms) para evitar recomposiciones por token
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
                svc.engine.generateStream(clean).collect { ev ->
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
                            svc.touchActivity("Activo · ${_uiState.value.activeModel?.displayName ?: "-"}")
                            _uiState.update {
                                it.copy(isGenerating = false, engineState = svc.engine.getState())
                            }
                            persistCurrentChat()
                        }
                        is StreamEvent.Error -> {
                            flushBuffers()
                            uiFlushJob?.cancel()
                            updateMessage(asstId) { m ->
                                m.copy(content = "Error: ${ev.message}", isStreaming = false)
                            }
                            _uiState.update {
                                it.copy(isGenerating = false, engineState = svc.engine.getState())
                            }
                        }
                    }
                }
            } finally {
                uiFlushJob?.cancel()
                flushBuffers()
            }
        }
    }

    fun newChat() {
        stopGeneration()
        val modelName = _uiState.value.activeModel?.displayName
        val ctx = appContext
        viewModelScope.launch(Dispatchers.IO) {
            service?.engine?.clearHistory()
            if (ctx != null && modelName != null) {
                ChatRepository.deleteChat(ctx, modelName)
                val chats = ChatRepository.listChats(ctx)
                _uiState.update { it.copy(savedChats = chats) }
            }
        }
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun stopGeneration() {
        service?.engine?.cancel()
        generationJob?.cancel()
        uiFlushJob?.cancel()
        _uiState.update { st ->
            st.copy(
                isGenerating = false,
                engineState = service?.engine?.getState() ?: EngineState.COLD_UNLOADED,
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
            service?.engine?.sleepIdle()
            service?.updateNotification("Reposo corto · Nivel 1")
            _uiState.update {
                it.copy(
                    engineState = EngineState.IDLE_SLEEPING,
                    statusBanner = "Nivel 1 (KV liberado, mmap listo)"
                )
            }
        }
    }

    fun coldSleep() {
        persistCurrentChat()
        stopGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            service?.engine?.unloadCold()
            service?.updateNotification("Descargado en frío · Nivel 2")
            _uiState.update {
                it.copy(
                    activeModel = null,
                    engineState = EngineState.COLD_UNLOADED,
                    statusBanner = "Modelo descargado (Nivel 2 · Frío)"
                )
            }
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

    private data class Quintuple<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
}
