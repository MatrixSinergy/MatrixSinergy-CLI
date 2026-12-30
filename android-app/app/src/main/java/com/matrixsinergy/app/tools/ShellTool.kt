package com.matrixsinergy.app.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * Ejecutor de shell local de Android (/system/bin/sh) para diagnostico y automatizacion
 * dentro del espacio de usuario de la app o via ADB local si esta disponible.
 */
object ShellTool {

    private const val TIMEOUT_SEC = 15L
    private const val MAX_CHARS = 3800

    data class ShellResult(
        val exitCode: Int,
        val output: String,
    )

    fun isLocalAdbAvailable(): Boolean {
        val candidates = listOf("/system/bin/adb", "/data/data/com.termux/files/usr/bin/adb")
        return candidates.any { File(it).canExecute() }
    }

    suspend fun runCommand(command: String, workingDir: File? = null): ShellResult =
        withContext(Dispatchers.IO) {
            val trimmed = command.trim()
            if (trimmed.isEmpty()) {
                return@withContext ShellResult(0, "(comando vacio)")
            }
            try {
                val pb = ProcessBuilder("/system/bin/sh", "-c", trimmed)
                if (workingDir != null && workingDir.isDirectory) {
                    pb.directory(workingDir)
                }
                pb.redirectErrorStream(true)
                val proc = pb.start()
                val sb = StringBuilder()
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { br ->
                    val buf = CharArray(2048)
                    var total = 0
                    while (total < MAX_CHARS * 2) {
                        val n = br.read(buf)
                        if (n <= 0) break
                        sb.append(buf, 0, n)
                        total += n
                    }
                }
                val finished = proc.waitFor(TIMEOUT_SEC, TimeUnit.SECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    return@withContext ShellResult(
                        124,
                        sb.toString().take(MAX_CHARS) + "\n[Tiempo limite agotado (${TIMEOUT_SEC}s)]"
                    )
                }
                val out = sb.toString().trim().take(MAX_CHARS)
                ShellResult(proc.exitValue(), out.ifEmpty { "(sin salida)" })
            } catch (e: Exception) {
                ShellResult(-1, "Error ejecutando shell: ${e.message ?: e.javaClass.simpleName}")
            }
        }
}
