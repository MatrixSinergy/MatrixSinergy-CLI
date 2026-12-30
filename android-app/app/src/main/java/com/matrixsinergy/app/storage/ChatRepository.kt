package com.matrixsinergy.app.storage

import android.content.Context
import com.matrixsinergy.app.ui.ChatMessage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class SavedChatSummary(
    val modelKey: String,
    val modelName: String,
    val messageCount: Int,
    val updatedAtMs: Long,
)

/**
 * Persistencia de chats aislada por modelo en filesDir/chats/<modelKey>.json
 * para que cada modelo conserve su propio historial sin mezclarse.
 */
object ChatRepository {

    private fun chatsDir(context: Context): File {
        val d = File(context.filesDir, "chats")
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun keyForModel(displayName: String): String =
        displayName.lowercase()
            .replace(Regex("[^a-z0-9._-]"), "_")
            .take(80)
            .ifBlank { "default" }

    fun saveChat(context: Context, modelName: String, messages: List<ChatMessage>) {
        try {
            val key = keyForModel(modelName)
            val root = JSONObject()
            root.put("modelKey", key)
            root.put("modelName", modelName)
            root.put("updatedAtMs", System.currentTimeMillis())
            val arr = JSONArray()
            messages.filter { !it.isStreaming && (it.content.isNotBlank() || it.thinking.isNotBlank()) }
                .forEach { m ->
                    val o = JSONObject()
                    o.put("id", m.id)
                    o.put("isUser", m.isUser)
                    o.put("thinking", m.thinking)
                    o.put("content", m.content)
                    o.put("stats", m.stats)
                    arr.put(o)
                }
            root.put("messages", arr)
            val f = File(chatsDir(context), "$key.json")
            f.writeText(root.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    fun loadChat(context: Context, modelName: String): List<ChatMessage> {
        val f = File(chatsDir(context), "${keyForModel(modelName)}.json")
        if (!f.isFile) return emptyList()
        return try {
            val root = JSONObject(f.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("messages") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        ChatMessage(
                            id = o.optLong("id", (i + 1).toLong()),
                            isUser = o.optBoolean("isUser", false),
                            thinking = o.optString("thinking", ""),
                            content = o.optString("content", ""),
                            stats = o.optString("stats", ""),
                            isStreaming = false,
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun listChats(context: Context): List<SavedChatSummary> {
        val d = chatsDir(context)
        return (d.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".json") }
            .mapNotNull { f ->
                try {
                    val root = JSONObject(f.readText(Charsets.UTF_8))
                    val arr = root.optJSONArray("messages")
                    SavedChatSummary(
                        modelKey = root.optString("modelKey", f.nameWithoutExtension),
                        modelName = root.optString("modelName", f.nameWithoutExtension),
                        messageCount = arr?.length() ?: 0,
                        updatedAtMs = root.optLong("updatedAtMs", f.lastModified()),
                    )
                } catch (_: Exception) {
                    null
                }
            }
            .sortedByDescending { it.updatedAtMs }
    }

    fun deleteChat(context: Context, modelName: String) {
        File(chatsDir(context), "${keyForModel(modelName)}.json").delete()
    }
}
