package com.matrixsinergy.app.engine

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction

/**
 * Decodificador UTF-8 incremental: evita caracteres corruptos cuando un token BPE
 * parte una secuencia multibyte (acentos en espanol, emojis) entre dos chunks.
 */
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

/**
 * Puente JNI directo con libmatrix_engine.so.
 * Soporta despacho dinamico de backends (GPU Vulkan + variantes CPU armv8.0/8.2/8.6)
 * y montaje zero-copy de cualquier .gguf o .pak mediante ParcelFileDescriptor.
 */
class NativeEngine {

    companion object {
        init {
            System.loadLibrary("matrix_engine")
        }
    }

    interface NativeStreamCallback {
        fun onThinkingBytes(delta: ByteArray)
        fun onContentBytes(delta: ByteArray)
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

    private external fun nativeInit(backendDir: String)
    private external fun nativeGetTopology(): String
    private external fun nativeHasGpu(): Boolean
    private external fun nativeLoadFromFd(
        fd: Int,
        nCtx: Int,
        nBatch: Int,
        nUbatch: Int,
        useVulkan: Boolean,
        gpuLayers: Int,
        temperature: Float,
    ): String
    private external fun nativeGenerate(prompt: String, callback: NativeStreamCallback)
    private external fun nativeClearHistory()
    private external fun nativeCancel()
    private external fun nativeSleepIdle()
    private external fun nativeUnloadCold()
    private external fun nativeGetState(): Int

    fun init(context: Context) {
        val libDir = context.applicationInfo.nativeLibraryDir ?: ""
        nativeInit(libDir)
    }

    fun getTopologySummary(): String = nativeGetTopology()

    fun hasGpu(): Boolean = nativeHasGpu()

    fun getState(): EngineState = EngineState.fromCode(nativeGetState())

    suspend fun loadModelFromUri(
        context: Context,
        uri: Uri,
        displayName: String,
        nCtx: Int = 4096,
        nBatch: Int = 512,
        nUbatch: Int = 128,
        useVulkan: Boolean = true,
        gpuLayers: Int = 99,
        temperature: Float = 0.2f,
    ): Result<ModelDescriptor> = withContext(Dispatchers.IO) {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: return@withContext Result.failure(
                IllegalStateException("No se pudo abrir el descriptor del archivo")
            )
        val fd = pfd.detachFd()
        val raw = nativeLoadFromFd(fd, nCtx, nBatch, nUbatch, useVulkan, gpuLayers, temperature)
        if (raw.startsWith("OK:")) {
            val parts = raw.removePrefix("OK:").split("|")
            val entry = parts.getOrNull(0) ?: displayName
            val size = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            val tensors = parts.getOrNull(2)?.toLongOrNull() ?: 0L
            val usedGpu = parts.getOrNull(3) == "1"
            Result.success(
                ModelDescriptor(
                    uriString = uri.toString(),
                    displayName = displayName,
                    entryName = entry,
                    sizeBytes = size,
                    tensorCount = tensors,
                    nCtx = nCtx,
                    usedGpu = usedGpu,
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

    fun clearHistory() = nativeClearHistory()
    fun cancel() = nativeCancel()
    fun sleepIdle() = nativeSleepIdle()
    fun unloadCold() = nativeUnloadCold()
}
