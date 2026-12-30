package com.matrixsinergy.app.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Acceso web ligero para el chat:
 *  - Si el parametro es una URL (http:// o https://), descarga y extrae el texto principal.
 *  - Si es una consulta, busca en DuckDuckGo Lite y devuelve los resultados en texto limpio.
 */
object WebTool {

    private const val TIMEOUT_MS = 9000
    private const val MAX_CHARS = 3800

    suspend fun fetchOrSearch(queryOrUrl: String): String = withContext(Dispatchers.IO) {
        val trimmed = queryOrUrl.trim()
        if (trimmed.isEmpty()) return@withContext "Consulta web vacia."
        val isUrl = trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        val targetUrl = if (isUrl) {
            trimmed
        } else {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            "https://lite.duckduckgo.com/lite/?q=$encoded"
        }
        try {
            val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MatrixSinergy-Android/0.5")
                setRequestProperty("Accept", "text/html, text/plain, application/json;q=0.9")
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { br ->
                    val sb = StringBuilder()
                    val buf = CharArray(4096)
                    var total = 0
                    while (total < 120_000) {
                        val n = br.read(buf)
                        if (n <= 0) break
                        sb.append(buf, 0, n)
                        total += n
                    }
                    sb.toString()
                }
            }.orEmpty()
            conn.disconnect()

            if (code !in 200..299) {
                return@withContext "Error HTTP $code consultando $targetUrl"
            }
            val clean = stripHtml(body).take(MAX_CHARS)
            if (clean.isBlank()) "Sin contenido legible en $targetUrl" else clean
        } catch (e: Exception) {
            "Error de red: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun stripHtml(html: String): String {
        return html
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?is)<noscript[^>]*>.*?</noscript>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</li>|</tr>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("[ \\t\\r]+"), " ")
            .replace(Regex("\\n\\s*\\n+"), "\n")
            .trim()
    }
}
