package com.matrixsinergy.app.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.matrixsinergy.app.engine.EngineState
import com.matrixsinergy.app.engine.ModelDescriptor
import com.matrixsinergy.app.engine.PerfPreset
import com.matrixsinergy.app.engine.StreamEvent
import com.matrixsinergy.app.service.ModelOrchestratorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatMessage(
    val id: Long,
    val isUser: Boolean,
    val thinking: String = "",
    val content: String = "",
    val stats: String = "",
    val isStreaming: Boolean = false,
)

data class ChatUiState(
    val topology: String = "Inicializando aceleradores (GPU/CPU)...",
    val hasGpu: Boolean = false,
    val preset: PerfPreset = PerfPreset.BALANCED,
    val temperature: Float = 0.2f,
    val activeModel: ModelDescriptor? = null,
    val engineState: EngineState = EngineState.COLD_UNLOADED,
    val messages: List<ChatMessage> = emptyList(),
    val isLoadingModel: Boolean = false,
    val isGenerating: Boolean = false,
    val statusBanner: String = "Sin modelo montado",
)

class ChatViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var service: ModelOrchestratorService? = null
    private var generationJob: Job? = null
    private var nextId = 1L

    fun attachService(svc: ModelOrchestratorService) {
        service = svc
        viewModelScope.launch {
            val (topo, gpu, st) = withContext(Dispatchers.IO) {
                Triple(svc.engine.getTopologySummary(), svc.engine.hasGpu(), svc.engine.getState())
            }
            _uiState.update {
                it.copy(
                    topology = topo,
                    hasGpu = gpu,
                    engineState = st,
                )
            }
        }
    }

    fun selectPreset(preset: PerfPreset) {
        _uiState.update { it.copy(preset = preset) }
    }

    fun setTemperature(temp: Float) {
        _uiState.update { it.copy(temperature = temp.coerceIn(0.0f, 1.2f)) }
    }

    fun loadModel(context: Context, uri: Uri, displayName: String) {
        val svc = service ?: return
        val cur = _uiState.value
        val p = cur.preset
        _uiState.update {
            it.copy(
                isLoadingModel = true,
                statusBanner = "Montando zero-copy: $displayName (${p.title})..."
            )
        }
        viewModelScope.launch {
            val res = svc.engine.loadModelFromUri(
                context = context,
                uri = uri,
                displayName = displayName,
                nCtx = p.nCtx,
                nBatch = p.nBatch,
                nUbatch = p.nUbatch,
                useVulkan = p.useVulkan,
                gpuLayers = p.gpuLayers,
                temperature = cur.temperature,
            )
            res.onSuccess { desc ->
                val accel = if (desc.usedGpu) "Vulkan GPU" else "CPU NEON"
                svc.touchActivity("${desc.displayName} · $accel · ctx ${desc.nCtx}")
                _uiState.update {
                    it.copy(
                        isLoadingModel = false,
                        activeModel = desc,
                        engineState = svc.engine.getState(),
                        statusBanner = "$accel · ${desc.tensorCount} tensores · ctx ${desc.nCtx}"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingModel = false,
                        engineState = svc.engine.getState(),
                        statusBanner = "Error al montar: ${err.message}"
                    )
                }
            }
        }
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
                engineState = EngineState.GENERATING
            )
        }
        svc.touchActivity("Generando...")

        generationJob?.cancel()
        generationJob = viewModelScope.launch {
            svc.engine.generateStream(clean).collect { ev ->
                when (ev) {
                    is StreamEvent.Thinking -> updateMessage(asstId) { m ->
                        m.copy(thinking = m.thinking + ev.delta)
                    }
                    is StreamEvent.Content -> updateMessage(asstId) { m ->
                        m.copy(content = m.content + ev.delta)
                    }
                    is StreamEvent.Complete -> {
                        val hw = if (ev.usedGpu) "GPU" else "CPU"
                        val cacheInfo = if (ev.cachedTokens > 0) " (${ev.cachedTokens} KV)" else ""
                        val st = if (ev.cancelled) {
                            "Detenido · %.1fs · %d tok".format(ev.totalMs / 1000.0, ev.generatedTokens)
                        } else {
                            "$hw · %.1fs · ttft %.1fs · %d in$cacheInfo / %d out · %.1f tok/s".format(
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
                    }
                    is StreamEvent.Error -> {
                        updateMessage(asstId) { m ->
                            m.copy(content = "Error: ${ev.message}", isStreaming = false)
                        }
                        _uiState.update {
                            it.copy(isGenerating = false, engineState = svc.engine.getState())
                        }
                    }
                }
            }
        }
    }

    fun newChat() {
        stopGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            service?.engine?.clearHistory()
        }
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun stopGeneration() {
        service?.engine?.cancel()
        generationJob?.cancel()
        _uiState.update { st ->
            st.copy(
                isGenerating = false,
                engineState = service?.engine?.getState() ?: EngineState.COLD_UNLOADED,
                messages = st.messages.map { m ->
                    if (m.isStreaming) m.copy(isStreaming = false, stats = m.stats.ifEmpty { "Detenido" }) else m
                }
            )
        }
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

    private fun updateMessage(id: Long, transform: (ChatMessage) -> ChatMessage) {
        _uiState.update { st ->
            st.copy(messages = st.messages.map { if (it.id == id) transform(it) else it })
        }
    }
}
