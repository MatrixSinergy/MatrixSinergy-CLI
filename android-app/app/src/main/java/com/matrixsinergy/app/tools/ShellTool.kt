package com.matrixsinergy.app.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

enum class ShellRunState {
    PENDING_PERMISSION,
    RUNNING,
    COMPLETED,
    FAILED,
    STOPPED,
}

data class ShellOutputLine(
    val text: String,
    val isError: Boolean = false,
    val isInput: Boolean = false,
)

/**
 * Shell interactivo en vivo para Android (/system/bin/sh):
 *  - Streaming en tiempo real separando stdout (normal) y stderr (errores en rojo)
 *  - Entrada interactiva (stdin) para responder si un programa pide datos
 *  - Control de ejecucion: detener en cualquier momento
 *  - Puente Web integrado (`web <url|consulta>`) usable dentro del shell incluso sin curl/wget
 */
object ShellTool {

    private const val MAX_LINES = 250
    private const val MAX_RETURN_CHARS = 3800

    private val activeSessions = ConcurrentHashMap<Long, ActiveProcess>()

    @Volatile
    private var webBridgePort: Int = -1
    private val webBridgeStarted = AtomicBoolean(false)

    private class ActiveProcess(
        val process: Process,
        val writer: BufferedWriter,
        val onInputEcho: (String) -> Unit,
    ) {
        @Volatile
        var stoppedByUser = false
    }

    data class ShellResult(
        val exitCode: Int,
        val output: String,
        val stoppedByUser: Boolean = false,
    )

    fun isLocalAdbAvailable(): Boolean {
        val candidates = listOf("/system/bin/adb", "/data/data/com.termux/files/usr/bin/adb")
        return candidates.any { File(it).canExecute() }
    }

    fun sendInput(sessionId: Long, text: String): Boolean {
        val sess = activeSessions[sessionId] ?: return false
        return try {
            sess.writer.write(text)
            sess.writer.newLine()
            sess.writer.flush()
            sess.onInputEcho(text)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stopSession(sessionId: Long): Boolean {
        val sess = activeSessions[sessionId] ?: return false
        sess.stoppedByUser = true
        return try {
            sess.process.destroy()
            sess.process.destroyForcibly()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun ensureLocalWebBridge(filesDir: File?): File? {
        if (webBridgeStarted.compareAndSet(false, true)) {
            Thread {
                try {
                    val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
                    webBridgePort = server.localPort
                    while (true) {
                        val sock = server.accept()
                        Thread {
                            try {
                                sock.use { s ->
                                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                                    val query = reader.readLine()?.trim().orEmpty()
                                    val result = if (query.isNotEmpty()) {
                                        runBlocking { WebTool.fetchOrSearch(query) }
                                    } else {
                                        "Uso: web <url o consulta>"
                                    }
                                    val out = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
                                    out.write(result)
                                    out.write("\n")
                                    out.flush()
                                }
                            } catch (_: Exception) {
                            }
                        }.start()
                    }
                } catch (_: Exception) {
                }
            }.apply {
                isDaemon = true
                name = "MatrixWebShellBridge"
                start()
            }
        }
        val dir = filesDir ?: return null
        val binDir = File(dir, "bin").apply { mkdirs() }
        val webBin = File(binDir, "web")
        val script = """
            #!/system/bin/sh
            Q="$*"
            if [ -z "${'$'}Q" ]; then
              echo "Uso: web <url o consulta>" >&2
              exit 1
            fi
            if [ -n "${'$'}MATRIX_WEB_PORT" ] && command -v toybox >/dev/null 2>&1; then
              printf '%s\n' "${'$'}Q" | toybox nc 127.0.0.1 "${'$'}MATRIX_WEB_PORT"
              exit $?
            fi
            if command -v curl >/dev/null 2>&1; then
              curl -sL --max-time 8 "${'$'}Q"
              exit $?
            fi
            echo "Error: puente web no disponible en este shell" >&2
            exit 1
        """.trimIndent() + "\n"
        try {
            webBin.writeText(script, Charsets.UTF_8)
            webBin.setExecutable(true, false)
        } catch (_: Exception) {
        }
        return binDir
    }

    suspend fun runInteractive(
        sessionId: Long,
        command: String,
        workingDir: File? = null,
        allowWebInShell: Boolean = true,
        onLine: (ShellOutputLine) -> Unit,
    ): ShellResult = withContext(Dispatchers.IO) {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) {
            return@withContext ShellResult(0, "(comando vacio)")
        }

        // Atajo directo si el comando es puramente `web <consulta|url>` (garantizado 100% sin depender de nc/curl)
        if (allowWebInShell && trimmed.startsWith("web ") && !trimmed.contains("|") && !trimmed.contains("&&") && !trimmed.contains(";")) {
            val arg = trimmed.removePrefix("web ").trim().trim('"', '\'')
            onLine(ShellOutputLine("Consultando web: $arg", isError = false))
            val res = WebTool.fetchOrSearch(arg)
            res.lines().take(MAX_LINES).forEach { line ->
                onLine(ShellOutputLine(line, isError = false))
            }
            return@withContext ShellResult(0, res.take(MAX_RETURN_CHARS))
        }

        val binDir = if (allowWebInShell) ensureLocalWebBridge(workingDir) else null
        val collected = StringBuilder()
        var lineCount = 0
        val lock = Any()

        fun emit(line: ShellOutputLine) {
            synchronized(lock) {
                if (lineCount < MAX_LINES) {
                    lineCount++
                    onLine(line)
                }
                if (collected.length < MAX_RETURN_CHARS) {
                    if (line.isError) collected.append("[stderr] ")
                    collected.append(line.text).append('\n')
                }
            }
        }

        try {
            val pb = ProcessBuilder("/system/bin/sh", "-c", trimmed)
            if (workingDir != null && workingDir.isDirectory) {
                pb.directory(workingDir)
            }
            val env = pb.environment()
            if (binDir != null) {
                val curPath = env["PATH"] ?: "/system/bin:/system/xbin"
                env["PATH"] = "${binDir.absolutePath}:$curPath"
            }
            if (allowWebInShell && webBridgePort > 0) {
                env["MATRIX_WEB_PORT"] = webBridgePort.toString()
            }

            val proc = pb.start()
            val writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
            val active = ActiveProcess(proc, writer) { echoed ->
                emit(ShellOutputLine("> $echoed", isInput = true))
            }
            activeSessions[sessionId] = active

            try {
                coroutineScope {
                    val outJob = launch(Dispatchers.IO) {
                        BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { br ->
                            while (true) {
                                val l = br.readLine() ?: break
                                emit(ShellOutputLine(l, isError = false))
                            }
                        }
                    }
                    val errJob = launch(Dispatchers.IO) {
                        BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8)).use { br ->
                            while (true) {
                                val l = br.readLine() ?: break
                                emit(ShellOutputLine(l, isError = true))
                            }
                        }
                    }
                    outJob.join()
                    errJob.join()
                }
                val code = proc.waitFor()
                val textOut = collected.toString().trim().take(MAX_RETURN_CHARS)
                ShellResult(
                    exitCode = code,
                    output = textOut.ifEmpty { "(sin salida)" },
                    stoppedByUser = active.stoppedByUser,
                )
            } finally {
                activeSessions.remove(sessionId)
                try { writer.close() } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            val msg = "Error ejecutando shell: ${e.message ?: e.javaClass.simpleName}"
            emit(ShellOutputLine(msg, isError = true))
            ShellResult(-1, msg)
        }
    }
}
