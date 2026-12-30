package com.matrixsinergy.app.storage

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class LocalAssetPack(
    val file: File,
    val name: String,
    val sizeBytes: Long,
)

/**
 * Crea Asset Packs (.pak / ZIP STORE alineado estrictamente a 4096 bytes)
 * dentro de Android/data/com.matrixsinergy.app/files/assetpacks/
 * para que sean visibles y montables zero-copy en cualquier Android.
 */
object AssetPackBuilder {

    private const val ALIGN = 4096
    private const val BUF_SIZE = 2 * 1024 * 1024 // 2 MiB

    fun assetPackDir(context: Context): File {
        val base = context.getExternalFilesDir("assetpacks")
            ?: File(context.filesDir, "assetpacks")
        if (!base.exists()) base.mkdirs()
        return base
    }

    fun listPacks(context: Context): List<LocalAssetPack> {
        val dir = assetPackDir(context)
        return (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".pak", ignoreCase = true) }
            .sortedBy { it.name.lowercase() }
            .map { LocalAssetPack(it, it.nameWithoutExtension, it.length()) }
    }

    suspend fun packGgufFromUri(
        context: Context,
        sourceUri: Uri,
        sourceName: String,
        onProgress: (Float, String) -> Unit,
    ): Result<LocalAssetPack> = withContext(Dispatchers.IO) {
        val cleanBase = sourceName
            .substringAfterLast('/')
            .removeSuffix(".gguf")
            .removeSuffix(".GGUF")
            .removeSuffix(".pak")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "modelo" }

        val dir = assetPackDir(context)
        val outFile = File(dir, "$cleanBase.pak")
        val tmpFile = File(dir, "$cleanBase.pak.tmp")

        try {
            val totalBytes = context.contentResolver.openFileDescriptor(sourceUri, "r")?.use {
                it.statSize.takeIf { sz -> sz > 0L }
            } ?: 0L

            onProgress(0.02f, "Calculando CRC32 y cabecera 4KB...")

            // Paso 1: calcular CRC32 y tamano exacto del GGUF (requerido por ZIP STORED)
            val crc = CRC32()
            var exactSize = 0L
            val buf = ByteArray(BUF_SIZE)
            context.contentResolver.openInputStream(sourceUri)?.use { inp ->
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    crc.update(buf, 0, n)
                    exactSize += n
                    if (totalBytes > 0L) {
                        val p = (exactSize.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) * 0.35f
                        onProgress(p, "Verificando integridad ${(p / 0.35f * 100).toInt()}%...")
                    }
                }
            } ?: return@withContext Result.failure(IllegalStateException("No se pudo leer el archivo origen"))

            if (exactSize <= 24L) {
                return@withContext Result.failure(IllegalStateException("Archivo GGUF vacio o invalido"))
            }

            val entryPath = "assets/$cleanBase.gguf"
            val manifestJson = """
                {
                  "format": "assetpack-obb-v1",
                  "asset": "$entryPath",
                  "size": $exactSize,
                  "align": $ALIGN,
                  "created_at": ${System.currentTimeMillis() / 1000L}
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)

            // Paso 2: escribir ZIP STORE con padding exacto en extra field para offset % 4096 == 0
            val fos = FileOutputStream(tmpFile)
            val countingOut = CountingOutputStream(BufferedOutputStream(fos, BUF_SIZE))
            ZipOutputStream(countingOut).use { zos ->
                zos.setMethod(ZipOutputStream.STORED)

                // 1) manifest.json
                val mCrc = CRC32().apply { update(manifestJson) }.value
                val mEntry = ZipEntry("manifest.json").apply {
                    method = ZipEntry.STORED
                    size = manifestJson.size.toLong()
                    compressedSize = manifestJson.size.toLong()
                    this.crc = mCrc
                }
                zos.putNextEntry(mEntry)
                zos.write(manifestJson)
                zos.closeEntry()
                zos.flush()

                // 2) Calcular padding para alinear datos del GGUF a 4096 bytes
                val curPos = countingOut.bytesWritten
                val nameBytes = entryPath.toByteArray(Charsets.UTF_8)
                val zip64 = exactSize >= 0xFFFFFFFFL || curPos >= 0xFFFFFFFFL
                val baseHdr = 30L + nameBytes.size + (if (zip64) 20L else 0L)
                val rem = ((curPos + baseHdr) % ALIGN).toInt()
                var padLen = (ALIGN - rem) % ALIGN
                if (padLen in 1..3) padLen += ALIGN

                val gEntry = ZipEntry(entryPath).apply {
                    method = ZipEntry.STORED
                    size = exactSize
                    compressedSize = exactSize
                    this.crc = crc.value
                    if (padLen >= 4) {
                        val ex = ByteArray(padLen)
                        val bb = ByteBuffer.wrap(ex).order(ByteOrder.LITTLE_ENDIAN)
                        bb.putShort(0xFFFF.toShort())
                        bb.putShort((padLen - 4).toShort())
                        extra = ex
                    }
                }
                zos.putNextEntry(gEntry)

                var copied = 0L
                context.contentResolver.openInputStream(sourceUri)?.use { inp ->
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        zos.write(buf, 0, n)
                        copied += n
                        val p = 0.35f + (copied.toFloat() / exactSize.toFloat()).coerceIn(0f, 1f) * 0.63f
                        onProgress(p, "Empaquetando .pak ${(copied * 100 / exactSize).toInt()}%...")
                    }
                }
                zos.closeEntry()
            }

            if (outFile.exists()) outFile.delete()
            if (!tmpFile.renameTo(outFile)) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            }
            onProgress(1.0f, "Asset Pack creado: ${outFile.name}")
            Result.success(LocalAssetPack(outFile, outFile.nameWithoutExtension, outFile.length()))
        } catch (e: Exception) {
            tmpFile.delete()
            Result.failure(e)
        }
    }

    private class CountingOutputStream(private val delegate: java.io.OutputStream) : java.io.OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }
}
