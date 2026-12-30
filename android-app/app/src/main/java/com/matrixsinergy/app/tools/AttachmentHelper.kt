package com.matrixsinergy.app.tools

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.matrixsinergy.app.engine.AttachmentItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.util.UUID

/**
 * Lector SAF para adjuntos (archivos de texto/codigo/JSON/CSV/logs e imagenes/media).
 * Los archivos de texto hasta 12 KB se inyectan directamente en el contexto del prompt.
 */
object AttachmentHelper {

    private const val MAX_TEXT_BYTES = 12 * 1024

    private val textExtensions = setOf(
        "txt", "md", "json", "xml", "csv", "log", "kt", "java", "py", "c", "cpp", "h",
        "hpp", "js", "ts", "html", "css", "sh", "yaml", "yml", "toml", "ini", "gradle",
        "kts", "sql", "rs", "go", "properties"
    )

    suspend fun inspectUri(context: Context, uri: Uri): AttachmentItem? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        var name = "archivo"
        var size = 0L
        try {
            resolver.query(uri, null, null, null, null)?.use { c ->
                val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (c.moveToFirst()) {
                    if (nIdx >= 0) name = c.getString(nIdx) ?: name
                    if (sIdx >= 0) size = c.getLong(sIdx)
                }
            }
        } catch (_: Exception) {
        }

        val ext = name.substringAfterLast('.', "").lowercase()
        val isImage = mime.startsWith("image/")
        val isText = mime.startsWith("text/") ||
            mime.contains("json") ||
            mime.contains("xml") ||
            mime.contains("javascript") ||
            ext in textExtensions

        var extracted: String? = null
        if (isText) {
            try {
                resolver.openInputStream(uri)?.use { raw ->
                    val bis = BufferedInputStream(raw)
                    val buf = ByteArray(MAX_TEXT_BYTES)
                    var total = 0
                    while (total < MAX_TEXT_BYTES) {
                        val n = bis.read(buf, total, MAX_TEXT_BYTES - total)
                        if (n <= 0) break
                        total += n
                    }
                    extracted = String(buf, 0, total, Charsets.UTF_8)
                }
            } catch (_: Exception) {
            }
        }

        AttachmentItem(
            id = UUID.randomUUID().toString(),
            displayName = name,
            mimeType = mime,
            uriString = uri.toString(),
            sizeBytes = size,
            isImage = isImage,
            extractedText = extracted,
        )
    }

    fun formatForPrompt(attachments: List<AttachmentItem>): String {
        if (attachments.isEmpty()) return ""
        val sb = StringBuilder()
        for (a in attachments) {
            if (a.extractedText != null) {
                sb.append("\n[Archivo adjunto: ${a.displayName} (${a.mimeType})]\n")
                sb.append("```\n")
                sb.append(a.extractedText)
                if (a.sizeBytes > MAX_TEXT_BYTES) {
                    sb.append("\n... (truncado a 12 KB)")
                }
                sb.append("\n```\n")
            } else if (a.isImage) {
                val kb = (a.sizeBytes / 1024L).coerceAtLeast(1L)
                sb.append("\n[Imagen adjunta: ${a.displayName}, tipo=${a.mimeType}, tamaño=${kb} KB. Nota: el motor GGUF actual es solo texto; responde indicando lo que necesites o pide descripcion.]\n")
            } else {
                val kb = (a.sizeBytes / 1024L).coerceAtLeast(1L)
                sb.append("\n[Media/Archivo binario adjunto: ${a.displayName}, tipo=${a.mimeType}, tamaño=${kb} KB]\n")
            }
        }
        return sb.toString()
    }
}
