package app.localllm.chat

import android.app.Application
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.localllm.LocalLlmApp
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

@Serializable
data class SavedMessage(val role: String, val text: String)

class ChatMessage(val id: Long, val role: String, text: String) {
    val text = mutableStateOf(text)
}

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val a = app as LocalLlmApp
    val settings = a.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val installed = a.models.installed
    val engineState = a.engines.state

    val messages = mutableStateListOf<ChatMessage>()
    val generating = mutableStateOf(false)
    val speed = mutableStateOf<String?>(null)
    val error = mutableStateOf<String?>(null)

    private var job: Job? = null
    private var nextId = 0L
    private var loadedChatFor: String? = null

    /** The active model: the chosen one if still installed, else the first installed. */
    val activeModel: StateFlow<InstalledModel?> = combine(a.settings.flow, a.models.installed) { s, list ->
        list.firstOrNull { it.id == s.activeModelId } ?: list.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            activeModel.collect { m -> if (m?.id != loadedChatFor) restore(m) }
        }
    }

    private fun chatFile(id: String) = File(a.models.dirOf(id), "chat.json")

    private fun restore(m: InstalledModel?) {
        stop()
        messages.clear()
        loadedChatFor = m?.id
        if (m == null) return
        val saved = runCatching {
            CatalogParser.json.decodeFromString(ListSerializer(SavedMessage.serializer()), chatFile(m.id).readText())
        }.getOrDefault(emptyList())
        saved.forEach { messages += ChatMessage(nextId++, it.role, it.text) }
    }

    private fun persist() {
        val id = loadedChatFor ?: return
        val list = messages.map { SavedMessage(it.role, it.text.value) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                chatFile(id).writeText(CatalogParser.json.encodeToString(ListSerializer(SavedMessage.serializer()), list))
            }
        }
    }

    fun selectModel(id: String) = viewModelScope.launch { a.settings.setActiveModel(id) }

    fun send(text: String) {
        val model = activeModel.value ?: return
        val s = settings.value ?: return
        if (text.isBlank() || generating.value) return
        // Reasoning (<think>) is not fed back: it would only fill the context.
        val history = messages.map { it.role to if (it.role == "assistant") Thinking.answer(it.text.value) else it.text.value }
        messages += ChatMessage(nextId++, "user", text.trim())
        val reply = ChatMessage(nextId++, "assistant", "")
        messages += reply
        generating.value = true
        error.value = null
        speed.value = null
        job = viewModelScope.launch {
            val sb = StringBuilder()
            var pieces = 0
            val t0 = System.nanoTime()
            try {
                val engine = a.engines.ensureLoaded(model, s)
                a.engines.claim("chat", a.engines.systemPromptFor(model.id, s), history)
                // Coalesce tokens: update the UI at most ~30 times per second.
                var lastUi = 0L
                engine.generate(text.trim(), s.maxTokens).collect { piece ->
                    sb.append(piece); pieces++
                    val now = System.nanoTime()
                    if (now - lastUi > 33_000_000) { reply.text.value = sb.toString(); lastUi = now }
                }
            } catch (e: CancellationException) {
                // stopped by the user
            } catch (e: Exception) {
                error.value = e.message ?: "Erro"
            } finally {
                reply.text.value = sb.toString()
                if (sb.isEmpty() && error.value != null) messages.remove(reply)
                val secs = (System.nanoTime() - t0) / 1e9
                if (pieces > 0 && secs > 0) speed.value = "%.1f tokens/s".format(pieces / secs)
                generating.value = false
                persist()
            }
        }
    }

    fun stop() { job?.cancel(); job = null }

    fun clear() {
        stop()
        messages.clear()
        persist()
        val m = activeModel.value ?: return
        val s = settings.value ?: return
        viewModelScope.launch { a.engines.resetConversation("chat", a.engines.systemPromptFor(m.id, s)) }
    }
}
