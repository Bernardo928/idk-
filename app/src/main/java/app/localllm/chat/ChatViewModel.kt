package app.localllm.chat

import android.app.Application
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.localllm.LocalLlmApp
import app.localllm.cloud.CloudTarget
import app.localllm.cloud.Provider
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

    /** A cloud model picked in the chat header, or null when a local model is in use. */
    val activeCloud: StateFlow<CloudTarget?> = combine(a.settings.flow, a.cloud.configs) { s, _ ->
        CloudTarget.parse(s.activeModelId)?.takeIf { a.cloud.isConnected(it.provider) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The active local model: the chosen one if still installed, else the first installed. */
    val activeModel: StateFlow<InstalledModel?> = combine(a.settings.flow, a.models.installed, activeCloud) { s, list, cloud ->
        if (cloud != null) null else list.firstOrNull { it.id == s.activeModelId } ?: list.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Connected cloud services, each with the model chosen for it. */
    val cloudTargets: StateFlow<List<CloudTarget>> = a.cloud.configs.map { cfgs ->
        Provider.entries.mapNotNull { p ->
            val m = cfgs[p]?.model ?: return@mapNotNull null
            CloudTarget(p, m).takeIf { a.cloud.isConnected(p) }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val chatKey: Flow<String?> = combine(activeModel, activeCloud) { m, c -> c?.key ?: m?.id }

    init {
        viewModelScope.launch {
            chatKey.distinctUntilChanged().collect { k -> if (k != loadedChatFor) restore(k) }
        }
    }

    private fun chatFile(key: String): File {
        val cloud = CloudTarget.parse(key)
        return if (cloud == null) File(a.models.dirOf(key), "chat.json")
        else File(a.filesDir, "cloud_chats/${cloud.provider.id}_${cloud.model.replace(Regex("[^A-Za-z0-9._-]"), "_")}.json")
            .also { it.parentFile?.mkdirs() }
    }

    private fun restore(key: String?) {
        stop()
        messages.clear()
        loadedChatFor = key
        if (key == null) return
        val saved = runCatching {
            CatalogParser.json.decodeFromString(ListSerializer(SavedMessage.serializer()), chatFile(key).readText())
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
        activeCloud.value?.let { return sendCloud(it, text) }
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

    private fun sendCloud(target: CloudTarget, text: String) {
        val s = settings.value ?: return
        if (text.isBlank() || generating.value) return
        val history = messages.map { it.role to if (it.role == "assistant") Thinking.answer(it.text.value) else it.text.value }
        messages += ChatMessage(nextId++, "user", text.trim())
        val reply = ChatMessage(nextId++, "assistant", "")
        messages += reply
        generating.value = true
        error.value = null
        speed.value = null
        job = viewModelScope.launch {
            val sb = StringBuilder()
            try {
                var lastUi = 0L
                a.cloudClient.stream(target, s.systemPrompt, history, text.trim()).collect { piece ->
                    sb.append(piece)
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
        val m = activeModel.value ?: return // cloud chats keep no state on the server
        val s = settings.value ?: return
        viewModelScope.launch { a.engines.resetConversation("chat", a.engines.systemPromptFor(m.id, s)) }
    }
}
