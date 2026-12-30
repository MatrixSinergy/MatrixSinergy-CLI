package com.matrixsinergy.app.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.matrixsinergy.app.engine.EngineState
import com.matrixsinergy.app.engine.ModelDescriptor
import com.matrixsinergy.app.engine.StreamEvent
import com.matrixsinergy.app.service.ModelOrchestratorService
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatMessage(
    val id: Long,
    val isUser: Boolean,
    val thinking: String = "",
    val content: String = "",
    val stats: String = "",
    val isStreaming: Boolean = false,
)

data class ChatUiState(
    val topology: String = "Detectando CPU...",
    val activeModel: ModelDescriptor? = null,
    val engineState: EngineState = EngineState.COLD_UNLOADED,
    val messages: List<ChatMessage> = emptyList(),
    val isGenerating: Boolean = false,
    val statusBanner: String = "Selecciona cualquier modelo .gguf o .pak",
)

class ChatViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var service: ModelOrchestratorService? = null
    private var generationJob: Job? = null
    private var nextId = 1L

    fun attachService(svc: ModelOrchestratorService) {
        service = svc
        _uiState.update {
            it.copy(
                topology = svc.engine.getTopologySummary(),
                engineState = svc.engine.getState()
            )
        }
    }

    fun loadModel(context: Context, uri: Uri, displayName: String, nCtx: Int = 8192) {
        val svc = service ?: return
        _uiState.update { it.copy(statusBanner = "Montando zero-copy: $displayName...") }
        viewModelScope.launch {
            val res = svc.engine.loadModelFromUri(context, uri, displayName, nCtx = nCtx)
            res.onSuccess { desc ->
                svc.touchActivity("Activo: ${desc.displayName} (ctx ${desc.nCtx})")
                _uiState.update {
                    it.copy(
                        activeModel = desc,
                        engineState = svc.engine.getState(),
                        statusBanner = "Montado zero-copy: ${desc.displayName} (${desc.tensorCount} tensores)"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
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
        if (clean.isEmpty() || _uiState.value.isGenerating) return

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
                        val tokS = if (ev.totalMs > 1.0) ev.generatedTokens * 1000.0 / ev.totalMs else 0.0
                        val st = if (ev.cancelled) {
                            "Detenido · %.1fs".format(ev.totalMs / 1000.0)
                        } else {
                            "%.1fs (ttft %.0fms) · %d in / %d out · %.1f tok/s".format(
                                ev.totalMs / 1000.0, ev.ttftMs,
                                ev.promptTokens, ev.generatedTokens, tokS
                            )
                        }
                        updateMessage(asstId) { m -> m.copy(stats = st, isStreaming = false) }
                        svc.touchActivity("Activo: ${_uiState.value.activeModel?.displayName ?: "-"}")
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

    fun stopGeneration() {
        service?.engine?.cancel()
        generationJob?.cancel()
        _uiState.update {
            it.copy(
                isGenerating = false,
                engineState = service?.engine?.getState() ?: EngineState.COLD_UNLOADED
            )
        }
    }

    fun coldSleep() {
        service?.engine?.unloadCold()
        service?.updateNotification("Descargado en frío (Nivel 2)")
        _uiState.update {
            it.copy(
                activeModel = null,
                engineState = EngineState.COLD_UNLOADED,
                statusBanner = "Modelo descargado (Nivel 2 · Frío)"
            )
        }
    }

    private fun updateMessage(id: Long, transform: (ChatMessage) -> ChatMessage) {
        _uiState.update { st ->
            st.copy(messages = st.messages.map { if (it.id == id) transform(it) else it })
        }
    }
}
