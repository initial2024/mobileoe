package app.mobilemoe.chat.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Keeps every conversation in memory (text only, so this stays small) and mirrors each one to
 * `files/chats/<id>.json`. Streaming updates only touch the in-memory copy; [persist] is called
 * when a turn finishes.
 */
class ChatRepository(context: Context) {
    private val dir = File(context.filesDir, "chats").apply { mkdirs() }
    private val writeLock = Any()

    private val _all = MutableStateFlow<List<Conversation>>(emptyList())
    val all: StateFlow<List<Conversation>> = _all.asStateFlow()

    suspend fun load() {
        val loaded = withContext(Dispatchers.IO) {
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: emptyArray<File>()
            val list = ArrayList<Conversation>()
            for (f in files) {
                try {
                    val c = Conversation.fromJson(JSONObject(f.readText(Charsets.UTF_8)))
                    list.add(c.sanitized())
                } catch (e: Exception) {
                    // skip unreadable file
                }
            }
            list.sortByDescending { it.updatedAt }
            list
        }
        _all.update { current ->
            val known = current.map { it.id }.toSet()
            current + loaded.filter { it.id !in known }
        }
    }

    fun get(id: String): Conversation? = _all.value.firstOrNull { it.id == id }

    fun add(c: Conversation) {
        _all.update { listOf(c) + it }
    }

    fun update(id: String, transform: (Conversation) -> Conversation) {
        _all.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    suspend fun persist(id: String) {
        val c = get(id) ?: return
        withContext(Dispatchers.IO) {
            synchronized(writeLock) {
                val target = File(dir, "$id.json")
                val tmp = File(dir, "$id.json.tmp")
                tmp.writeText(c.toJson().toString(), Charsets.UTF_8)
                if (!tmp.renameTo(target)) {
                    target.delete()
                    tmp.renameTo(target)
                }
            }
        }
    }

    suspend fun delete(id: String) {
        _all.update { list -> list.filter { it.id != id } }
        withContext(Dispatchers.IO) {
            synchronized(writeLock) {
                File(dir, "$id.json").delete()
            }
        }
    }
}
