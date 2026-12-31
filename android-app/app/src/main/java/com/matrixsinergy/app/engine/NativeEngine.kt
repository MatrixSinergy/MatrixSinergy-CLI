package com.matrixsinergy.app.engine

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.matrixsinergy.app.storage.AppPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction

private class IncrementalUtf8Decoder {
    private val decoder: CharsetDecoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val pending = ByteArrayOutputStream()

    fun decode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        pending.write(bytes)
        val all = pending.toByteArray()
        pending.reset()

        val inBuf = ByteBuffer.wrap(all)
        val outBuf = CharBuffer.allocate(all.size * 2 + 4)
        decoder.decode(inBuf, outBuf, false)
        if (inBuf.hasRemaining()) {
            val rem = ByteArray(inBuf.remaining())
            inBuf.get(rem)
            pending.write(rem)
        }
        outBuf.flip()
        return outBuf.toString()
    }

    fun flush(): String {
        if (pending.size() == 0) return ""
        val rem = pending.toByteArray()
        pending.reset()
        return String(rem, Charsets.UTF_8)
    }
}

class NativeEngine {

    companion object {
        init {
            System.loadLibrary("matrix_engine")
        }
    }

    interface LoadProgressCallback {
        fun onProgress(progress: Float, stage: String)
    }

    interface NativeStreamCallback {
        fun onThinkingBytes(delta: ByteArray)
        fun onContentBytes(delta: ByteArray)
        fun onProgress(stage: Int, done: Int, total: Int, tps: Double)
        fun onComplete(
            ttftMs: Double,
            totalMs: Double,
            promptTokens: Int,
            cachedTokens: Int,
            generatedTokens: Int,
            tokensPerSec: Double,
            cancelled: Boolean,
            usedGpu: Boolean,
        )
        fun onError(message: String)
    }

    private external fun nativeInit(backendDir: String, allowGpu: Boolean)
    private external fun nativeHasGpu(): Boolean
    private external fun nativeGetTopology(): String
    private external fun nativeGetGpuProbeStatus(): String
    private external fun nativeLoadFromFd(
        fd: Int,
        nCtx: Int,
        nBatch: Int,
        nUbatch: Int,
        threadsOverride: Int,
        gpuLayers: Int,
        repackWeights: Boolean,
        enableThinking: Boolean,
        kvType: String,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        maxTokens: Int,
        systemPrompt: String,
        progressCb: LoadProgressCallback?,
    ): String
    private external fun nativeUpdateRuntimeConfig(
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        maxTokens: Int,
        enableThinking: Boolean,
        systemPrompt: String,
    )
    private external fun nativeGenerate(prompt: String, callback: NativeStreamCallback)
    private external fun nativeClearHistory()
    private external fun nativeSetHistory(roles: Array<String>, contents: Array<String>)
    private external fun nativeCancel()
    private external fun nativeSleepIdle()
    private external fun nativeUnloadCold()
    private external fun nativeGetState(): Int

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context, allowGpu: Boolean = false) {
        val ctx = context.applicationContext
        appContext = ctx
        val libDir = ctx.applicationInfo.nativeLibraryDir ?: ""
        if (allowGpu) {
            AppPrefs.markGpuProbePending(ctx, true)
        }
        try {
            nativeInit(libDir, allowGpu)
        } finally {
            if (allowGpu) {
                AppPrefs.markGpuProbePending(ctx, false)
            }
        }
    }

    fun hasGpuBackend(): Boolean = nativeHasGpu()
    fun getTopologySummary(): String = nativeGetTopology()
    fun getGpuProbeStatus(): String = nativeGetGpuProbeStatus()
    fun getState(): EngineState = EngineState.fromCode(nativeGetState())

    fun updateRuntimeConfig(s: EngineSettings, systemPromptOverride: String? = null) {
        nativeUpdateRuntimeConfig(
            temperature = s.temperature,
            topP = s.topP,
            topK = s.topK,
            repeatPenalty = s.repeatPenalty,
            maxTokens = s.maxTokens,
            enableThinking = s.enableThinking,
            systemPrompt = systemPromptOverride ?: s.systemPrompt,
        )
    }

    suspend fun loadModelFromFile(
        file: File,
        settings: EngineSettings,
        onProgress: (Float, String) -> Unit,
    ): Result<ModelDescriptor> = withContext(Dispatchers.IO) {
        if (!file.isFile) {
            return@withContext Result.failure(IllegalStateException("Archivo no encontrado: ${file.name}"))
        }
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        loadFromPfd(pfd, Uri.fromFile(file).toString(), file.name, isDirect = true, settings, onProgress)
    }

    suspend fun loadModelFromUri(
        context: Context,
        uri: Uri,
        displayName: String,
        settings: EngineSettings,
        onProgress: (Float, String) -> Unit,
    ): Result<ModelDescriptor> = withContext(Dispatchers.IO) {
        val pfd = try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (e: Exception) {
            return@withContext Result.failure(
                IllegalStateException("Error abriendo archivo SAF: ${e.message}")
            )
        } ?: return@withContext Result.failure(
            IllegalStateException("No se pudo abrir el descriptor del archivo")
        )
        loadFromPfd(pfd, uri.toString(), displayName, isDirect = false, settings, onProgress)
    }

    private fun loadFromPfd(
        pfd: ParcelFileDescriptor,
        uriStr: String,
        displayName: String,
        isDirect: Boolean,
        s: EngineSettings,
        onProgress: (Float, String) -> Unit,
    ): Result<ModelDescriptor> {
        val fd = pfd.detachFd()
        val cb = object : LoadProgressCallback {
            override fun onProgress(progress: Float, stage: String) {
                onProgress(progress, stage)
            }
        }
        val ctx = appContext
        val reqLayers = s.gpuProfile.layers
        if (reqLayers > 0 && ctx != null) {
            AppPrefs.markGpuProbePending(ctx, true)
        }
        val raw = try {
            nativeLoadFromFd(
                fd = fd,
                nCtx = s.nCtx,
                nBatch = s.nBatch,
                nUbatch = s.nUbatch,
                threadsOverride = s.threadsOverride,
                gpuLayers = reqLayers,
                repackWeights = s.repackWeights,
                enableThinking = s.enableThinking,
                kvType = s.kvType,
                temperature = s.temperature,
                topP = s.topP,
                topK = s.topK,
                repeatPenalty = s.repeatPenalty,
                maxTokens = s.maxTokens,
                systemPrompt = s.systemPrompt,
                progressCb = cb,
            )
        } finally {
            if (reqLayers > 0 && ctx != null) {
                AppPrefs.markGpuProbePending(ctx, false)
            }
        }
        return if (raw.startsWith("OK:")) {
            val parts = raw.removePrefix("OK:").split("|")
            val entry = parts.getOrNull(0) ?: displayName
            val size = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            val tensors = parts.getOrNull(2)?.toLongOrNull() ?: 0L
            val ggufV = parts.getOrNull(3)?.toIntOrNull() ?: 3
            val fmt = parts.getOrNull(4)?.toIntOrNull() ?: 1
            val gpuLayers = parts.getOrNull(5)?.toIntOrNull() ?: 0
            val trainCtx = parts.getOrNull(6)?.toIntOrNull() ?: s.nCtx
            val effCtx = parts.getOrNull(7)?.toIntOrNull() ?: s.nCtx
            Result.success(
                ModelDescriptor(
                    uriString = uriStr,
                    displayName = displayName,
                    entryName = entry,
                    sizeBytes = size,
                    tensorCount = tensors,
                    ggufVersion = ggufV,
                    isPak = (fmt == 2),
                    isDirectAsset = isDirect,
                    nCtx = effCtx,
                    trainCtx = trainCtx,
                    gpuLayers = gpuLayers,
                    repackWeights = s.repackWeights,
                )
            )
        } else {
            Result.failure(IllegalStateException(raw.removePrefix("ERROR:")))
        }
    }

    fun generateStream(prompt: String): Flow<StreamEvent> = callbackFlow {
        val thinkDec = IncrementalUtf8Decoder()
        val contentDec = IncrementalUtf8Decoder()

        val cb = object : NativeStreamCallback {
            override fun onThinkingBytes(delta: ByteArray) {
                val txt = thinkDec.decode(delta)
                if (txt.isNotEmpty()) trySend(StreamEvent.Thinking(txt))
            }

            override fun onContentBytes(delta: ByteArray) {
                val txt = contentDec.decode(delta)
                if (txt.isNotEmpty()) trySend(StreamEvent.Content(txt))
            }

            override fun onProgress(stage: Int, done: Int, total: Int, tps: Double) {
                trySend(StreamEvent.Progress(stage, done, total, tps))
            }

            override fun onComplete(
                ttftMs: Double,
                totalMs: Double,
                promptTokens: Int,
                cachedTokens: Int,
                generatedTokens: Int,
                tokensPerSec: Double,
                cancelled: Boolean,
                usedGpu: Boolean,
            ) {
                val remThink = thinkDec.flush()
                if (remThink.isNotEmpty()) trySend(StreamEvent.Thinking(remThink))
                val remContent = contentDec.flush()
                if (remContent.isNotEmpty()) trySend(StreamEvent.Content(remContent))
                trySend(
                    StreamEvent.Complete(
                        ttftMs = ttftMs,
                        totalMs = totalMs,
                        promptTokens = promptTokens,
                        cachedTokens = cachedTokens,
                        generatedTokens = generatedTokens,
                        tokensPerSec = tokensPerSec,
                        cancelled = cancelled,
                        usedGpu = usedGpu,
                    )
                )
                close()
            }

            override fun onError(message: String) {
                trySend(StreamEvent.Error(message))
                close()
            }
        }
        nativeGenerate(prompt, cb)
        awaitClose { nativeCancel() }
    }.flowOn(Dispatchers.IO)

    fun setHistory(pairs: List<Pair<String, String>>) {
        val roles = pairs.map { it.first }.toTypedArray()
        val contents = pairs.map { it.second }.toTypedArray()
        nativeSetHistory(roles, contents)
    }

    fun clearHistory() = nativeClearHistory()
    fun cancel() = nativeCancel()
    fun sleepIdle() = nativeSleepIdle()
    fun unloadCold() = nativeUnloadCold()
}
