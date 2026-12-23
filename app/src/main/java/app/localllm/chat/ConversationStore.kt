package app.localllm.chat

import app.localllm.models.CatalogParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException
import java.text.Normalizer

@Serializable
data class SavedMessage(val role: String, val text: String, val cut: Boolean = false)

@Serializable
data class Conversation(val id: String, val title: String, val updated: Long)

/**
 * One file per conversation in `chats/<id>.json`, plus `chats/index.json` for the list.
 * The index is only a cache: it is reconciled with the files on first use, so a lost or
 * stale index (or an app killed between the two writes) loses nothing.
 */
class ConversationStore(
    private val filesDir: File,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val dir = File(filesDir, "chats")
    private val index = File(dir, "index.json")
    private val mutex = Mutex()
    private val json = CatalogParser.json
    private val messagesSer = ListSerializer(SavedMessage.serializer())
    private val indexSer = ListSerializer(Conversation.serializer())
    private val _list = MutableStateFlow<List<Conversation>>(emptyList())
    private var ready = false

    /** Most recent first. Filled on first use of the store. */
    val list: StateFlow<List<Conversation>> = _list.asStateFlow()

    suspend fun load(id: String): List<SavedMessage> = locked { readMessages(file(id)) ?: emptyList() }

    /** Ids of the conversations with [query] in any message; accents and capitals do not matter. */
    suspend fun search(query: String): Set<String> = withContext(Dispatchers.Default) {
        val q = fold(query.trim())
        if (q.isEmpty()) return@withContext emptySet()
        // One file per turn of the lock: a reply being saved does not wait for the whole search.
        locked { _list.value.map { it.id } }.filterTo(HashSet()) { id ->
            load(id).any { q in fold(if (it.role == "assistant") Thinking.answer(it.text) else it.text) }
        }
    }

    /** Creates or updates. An empty conversation is not worth a file. */
    suspend fun save(id: String, messages: List<SavedMessage>, updated: Long = now()) = locked {
        saveLocked(id, messages, updated)
    }

    suspend fun delete(id: String) = locked {
        file(id).delete()
        publish(_list.value.filter { it.id != key(id) })
    }

    suspend fun deleteAll() = locked {
        dir.listFiles()?.forEach { if (it.name.endsWith(".json")) it.delete() }
        publish(emptyList())
    }

    /** Moves the old per-model chat.json files and the cloud_chats files here. The old file goes only after the new one is written. */
    suspend fun migrate() = locked {
        val old = (File(filesDir, "models").listFiles().orEmpty().map { "model-${it.name}" to File(it, "chat.json") } +
            File(filesDir, "cloud_chats").listFiles().orEmpty().map { "cloud-${it.nameWithoutExtension}" to it })
            .filter { it.second.isFile && it.second.name.endsWith(".json") }
        // One at a time: a full phone must not stop the app from opening. What failed stays for the next time.
        for ((id, f) in old) runCatching {
            val msgs = readMessages(f) ?: return@runCatching // unreadable: leave it, never lose it
            if (msgs.isNotEmpty()) saveLocked(id, msgs, f.lastModified())
            f.delete()
        }
    }

    // --- everything below runs with the mutex held, off the main thread ---

    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock { ensure(); block() }
    }

    private fun key(id: String) = id.replace(Regex("[^A-Za-z0-9._-]"), "_")
    private fun file(id: String) = File(dir, key(id) + ".json")

    private fun readMessages(f: File): List<SavedMessage>? =
        runCatching { json.decodeFromString(messagesSer, f.readText()) }.getOrNull()

    private fun write(f: File, text: String) {
        dir.mkdirs()
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) throw IOException("could not replace ${f.name}")
    }

    private fun saveLocked(id: String, messages: List<SavedMessage>, updated: Long) {
        if (messages.isEmpty()) return
        write(file(id), json.encodeToString(messagesSer, messages))
        val c = Conversation(key(id), title(messages), updated)
        publish(_list.value.filter { it.id != c.id } + c)
    }

    private fun publish(list: List<Conversation>) {
        val sorted = list.sortedByDescending { it.updated }
        _list.value = sorted
        runCatching { write(index, json.encodeToString(indexSer, sorted)) }
    }

    /** First use: trust the index only for the files that are really there, and read the files it does not know. */
    private fun ensure() {
        if (ready) return
        ready = true
        dir.listFiles()?.forEach { if (it.name.endsWith(".tmp")) it.delete() }
        val known = runCatching { json.decodeFromString(indexSer, index.readText()) }.getOrNull().orEmpty().associateBy { it.id }
        val files = dir.listFiles().orEmpty().filter { it.name.endsWith(".json") && it != index }
        val found = files.mapNotNull { f ->
            val id = f.name.removeSuffix(".json")
            known[id] ?: readMessages(f)?.takeIf { it.isNotEmpty() }?.let { Conversation(id, title(it), f.lastModified()) }
        }
        _list.value = found.sortedByDescending { it.updated }
        if (found.toSet() != known.values.toSet()) runCatching { write(index, json.encodeToString(indexSer, _list.value)) }
    }

    private fun title(messages: List<SavedMessage>): String {
        val q = messages.firstOrNull { it.role == "user" }?.text.orEmpty().replace(Regex("\\s+"), " ").trim()
        return if (q.length > TITLE_MAX) q.take(TITLE_MAX).trimEnd() + "…" else q.ifEmpty { "Conversa" }
    }

    private companion object {
        const val TITLE_MAX = 40
        val ACCENTS = Regex("\\p{Mn}+")
        fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(ACCENTS, "").lowercase()
    }
}
