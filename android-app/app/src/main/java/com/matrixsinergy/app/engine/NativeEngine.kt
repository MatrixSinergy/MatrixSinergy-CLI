package com.matrixsinergy.app.engine

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Puente JNI directo con libmatrix_engine.so.
 * Monta cualquier .gguf o .pak mediante ParcelFileDescriptor (zero-copy mmap, sin copias a disco).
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
            generatedTokens: Int,
            cancelled: Boolean,
        )
        fun onError(message: String)
    }

    private external fun nativeGetTopology(): String
    private external fun nativeLoadFromFd(
        fd: Int,
        nCtx: Int,
        nBatch: Int,
        nUbatch: Int,
        useVulkan: Boolean,
    ): String
    private external fun nativeGenerate(prompt: String, callback: NativeStreamCallback)
    private external fun nativeCancel()
    private external fun nativeSleepIdle()
    private external fun nativeUnloadCold()
    private external fun nativeGetState(): Int

    fun getTopologySummary(): String = nativeGetTopology()

    fun getState(): EngineState = EngineState.fromCode(nativeGetState())

    suspend fun loadModelFromUri(
        context: Context,
        uri: Uri,
        displayName: String,
        nCtx: Int = 8192,
        nBatch: Int = 512,
        nUbatch: Int = 128,
        useVulkan: Boolean = true,
    ): Result<ModelDescriptor> = withContext(Dispatchers.IO) {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: return@withContext Result.failure(IllegalStateException("No se pudo abrir el descriptor del archivo"))
        val fd = pfd.detachFd()
        val raw = nativeLoadFromFd(fd, nCtx, nBatch, nUbatch, useVulkan)
        if (raw.startsWith("OK:")) {
            val parts = raw.removePrefix("OK:").split("|")
            val entry = parts.getOrNull(0) ?: displayName
            val size = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            val tensors = parts.getOrNull(2)?.toLongOrNull() ?: 0L
            Result.success(
                ModelDescriptor(
                    uriString = uri.toString(),
                    displayName = displayName,
                    entryName = entry,
                    sizeBytes = size,
                    tensorCount = tensors,
                    nCtx = nCtx,
                )
            )
        } else {
            Result.failure(IllegalStateException(raw.removePrefix("ERROR:")))
        }
    }

    fun generateStream(prompt: String): Flow<StreamEvent> = callbackFlow {
        val cb = object : NativeStreamCallback {
            override fun onThinkingBytes(delta: ByteArray) {
                trySend(StreamEvent.Thinking(String(delta, Charsets.UTF_8)))
            }

            override fun onContentBytes(delta: ByteArray) {
                trySend(StreamEvent.Content(String(delta, Charsets.UTF_8)))
            }

            override fun onComplete(
                ttftMs: Double,
                totalMs: Double,
                promptTokens: Int,
                generatedTokens: Int,
                cancelled: Boolean,
            ) {
                trySend(StreamEvent.Complete(ttftMs, totalMs, promptTokens, generatedTokens, cancelled))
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

    fun cancel() = nativeCancel()
    fun sleepIdle() = nativeSleepIdle()
    fun unloadCold() = nativeUnloadCold()
}
