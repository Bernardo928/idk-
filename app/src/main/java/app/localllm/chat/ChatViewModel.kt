package app.localllm.chat

import android.app.Application
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.localllm.LocalLlmApp
import app.localllm.cloud.CloudException
import app.localllm.cloud.CloudTarget
import app.localllm.cloud.Provider
import app.localllm.engine.ChatMsg
import app.localllm.engine.EngineException
import app.localllm.engine.EngineState
import app.localllm.engine.FinishReason
import app.localllm.engine.GenEvent
import app.localllm.models.InstalledModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

class ChatMessage(val id: Long, val role: String, text: String, cut: Boolean = false) {
    val text = mutableStateOf(text)
    /** The reply stopped early (size limit, or the person tapped stop) and can be continued. */
    val cut = mutableStateOf(cut)
}

/** What the AI is doing right now, for the line under the conversation. */
sealed interface ChatPhase {
    data object Idle : ChatPhase
    data object Opening : ChatPhase
    data class Reading(val percent: Int) : ChatPhase
    data object Thinking : ChatPhase
    data object Writing : ChatPhase
}

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val a = app as LocalLlmApp
    private val store = ConversationStore(a.filesDir)
    val settings = a.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val installed = a.models.installed
    val engineState = a.engines.state
    val conversations: StateFlow<List<Conversation>> = store.list

    val messages = mutableStateListOf<ChatMessage>()
    private val _phase = mutableStateOf<ChatPhase>(ChatPhase.Idle)
    val phase: State<ChatPhase> = _phase
    val generating: State<Boolean> = derivedStateOf { _phase.value != ChatPhase.Idle }
    val speed = mutableStateOf<String?>(null)
    val error = mutableStateOf<String?>(null)
    /** What the person has typed and not sent yet. Lives here so it survives a change of tab. */
    val draft = mutableStateOf("")
    /** The last question went back to the field to be changed; sending it takes the place of the old one. */
    val editing = mutableStateOf(false)
    /** The draft came from another app and nothing was sent yet: the chat offers what to do with it. */
    val received = mutableStateOf(false)
    /** Counts the texts that arrived from other apps, so the frame can bring the chat to the front. */
    val arrivals = mutableIntStateOf(0)
    private var draftBefore = ""
    val speaker = Speaker(app)
    private val _currentId = mutableStateOf(newId())
    val currentId: State<String> = _currentId

    // Test seams: a virtual clock, and a stand-in for the network.
    internal var clock: () -> Long = System::nanoTime
    internal var cloudStream: (CloudTarget, String, List<Pair<String, String>>, String) -> Flow<String> =
        { target, system, history, user -> a.cloudClient.stream(target, system, history, user) }

    /** The reply being written. [prior] is what the reply already had when it was continued. */
    private class Live(val reply: ChatMessage, prior: String, val key: String?) {
        val text = StringBuilder(prior)
    }

    private var live: Live? = null
    private var job: Job? = null
    private var warm: Job? = null
    /** One number per reply: whatever a stopped reply still does after that is ignored. */
    private var gen = 0L
    private var nextId = 0L
    private var openToken = 0L
    private var touched = false

    /** Disk writes run one after the other, in the order they were asked, even after this screen is gone. */
    private val saves = Channel<suspend () -> Unit>(Channel.UNLIMITED)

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
    private fun activeKey() = activeCloud.value?.key ?: activeModel.value?.id

    init {
        a.appScope.launch { for (op in saves) runCatching { op() } }
        // Another AI was picked (from any screen) while a reply is being written: that reply ends here.
        viewModelScope.launch { chatKey.collect { k -> if (live?.let { it.key != k } == true) stop() } }
        viewModelScope.launch {
            store.migrate()
            // Back in the app: pick up where the person left off, unless they already did something.
            if (!touched) store.list.value.firstOrNull()?.let { open(it.id) }
            touched = false
        }
    }

    fun selectModel(id: String) {
        if (id != activeKey()) stop()
        viewModelScope.launch { a.settings.setActiveModel(id) }
    }

    fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty() || generating.value || !canRun()) return
        touched = true
        // Only now does the old question go away, with its answer: until here the person could still give up.
        if (editing.value) {
            messages.indexOfLast { it.role == "user" }.let { if (it >= 0) messages.removeRange(it, messages.size) }
            cancelEdit() // what was being typed before the edit comes back
        }
        received.value = false
        messages += ChatMessage(nextId++, "user", t)
        val reply = ChatMessage(nextId++, "assistant", "")
        messages += reply
        start(reply, "")
    }

    /** Puts the last question back in the field. Nothing in the conversation changes until it is sent. */
    fun editLast() {
        if (generating.value || editing.value) return
        val q = messages.lastOrNull { it.role == "user" } ?: return
        draftBefore = draft.value
        draft.value = q.text.value
        editing.value = true
    }

    fun cancelEdit() {
        if (!editing.value) return
        editing.value = false
        draft.value = draftBefore
    }

    /** Text shared by another app. It waits in the field: only the person sends it. */
    fun receive(text: String) {
        cancelEdit()
        // A reply being written is not stopped for this; otherwise the text gets a conversation of its own.
        if (!generating.value) newChat()
        // What the person had typed stays: it may be the very question about this text.
        draft.value = if (draft.value.isBlank()) text else draft.value.trimEnd() + "\n\n" + text
        received.value = true
        arrivals.intValue++
    }

    /** Writes the last reply again. Also the way out after an error. */
    fun retry() {
        if (generating.value || !canRun()) return
        cancelEdit()
        if (messages.lastOrNull()?.role == "assistant") messages.removeAt(messages.lastIndex)
        if (messages.lastOrNull()?.role != "user") return
        touched = true
        val reply = ChatMessage(nextId++, "assistant", "")
        messages += reply
        start(reply, "")
    }

    /** Goes on writing a reply that stopped early. */
    fun continueReply() {
        val last = messages.lastOrNull() ?: return
        if (generating.value || !canRun() || last.role != "assistant" || !last.cut.value) return
        cancelEdit()
        touched = true
        start(last, last.text.value)
    }

    fun stop() {
        val l = live ?: return
        gen++
        job?.cancel(); job = null; live = null
        val raw = l.text.toString()
        l.reply.text.value = raw
        if (raw.isBlank()) messages.remove(l.reply) else l.reply.cut.value = true
        speed.value = null
        _phase.value = ChatPhase.Idle
        persist()
    }

    /** Opens the AI in the background so the first reply does not wait for it. */
    fun warmUp() {
        if (generating.value || warm?.isActive == true) return
        val m = activeModel.value ?: return
        val s = settings.value ?: return
        warm = viewModelScope.launch { a.engines.warmUp(m, s) }
    }

    fun newChat() {
        stop()
        speaker.stop()
        cancelEdit()
        received.value = false
        touched = true
        openToken++
        messages.clear()
        error.value = null
        speed.value = null
        _currentId.value = newId()
    }

    fun clear() = newChat()

    fun open(id: String) {
        if (id == currentId.value && messages.isNotEmpty()) return
        newChat()
        _currentId.value = id
        val token = openToken
        viewModelScope.launch {
            awaitSaved()
            val saved = store.load(id)
            if (token == openToken) saved.forEach { messages += ChatMessage(nextId++, it.role, it.text, it.cut) }
        }
    }

    /** Ids of the saved conversations that have [query] in any message. */
    suspend fun search(query: String): Set<String> { awaitSaved(); return store.search(query) }

    fun delete(id: String) {
        if (id == currentId.value) newChat()
        saves.trySend { store.delete(id) }
    }

    fun deleteAll() {
        newChat()
        saves.trySend { store.deleteAll() }
    }

    override fun onCleared() {
        stop()
        speaker.stop()
        saves.close()
    }

    internal suspend fun awaitSaved() {
        val done = CompletableDeferred<Unit>()
        saves.trySend { done.complete(Unit) }
        done.await()
    }

    // --- one reply, local or cloud ---

    private fun canRun() = settings.value != null && (activeCloud.value != null || activeModel.value != null)

    /** The conversation as the AI should read it: answers only (no reasoning), same speaker merged. */
    private fun historyBefore(end: Int): List<ChatMsg> {
        val out = ArrayList<ChatMsg>()
        for (i in 0 until end) {
            val m = messages[i]
            out.add(m.role, if (m.role == "assistant") Thinking.answer(m.text.value) else m.text.value)
        }
        return out
    }

    private fun MutableList<ChatMsg>.add(role: String, text: String) {
        if (text.isBlank()) return
        val last = lastOrNull()
        if (last?.role == role) this[lastIndex] = ChatMsg(role, last.content + "\n\n" + text) else add(ChatMsg(role, text))
    }

    /** Local and cloud look the same from here on: a flow of [GenEvent]. */
    private fun events(reply: ChatMessage, prior: String): Flow<GenEvent>? {
        val s = settings.value ?: return null
        val history = historyBefore(messages.indexOf(reply))
        if (history.lastOrNull()?.role != "user") return null
        val cloud = activeCloud.value
        if (cloud == null) {
            val model = activeModel.value ?: return null
            // The reply so far (reasoning included) goes in as the start of the next one.
            return a.engines.generate(model, s, history, prefill = prior)
        }
        val h = history.toMutableList()
        if (prior.isNotBlank()) {
            h.add("assistant", Thinking.answer(prior))
            h.add("user", CONTINUE)
        }
        return flow {
            // The cloud does not say why it stopped: treat the end as a normal one.
            emitAll(cloudStream(cloud, s.systemPrompt, h.dropLast(1).map { it.role to it.content }, h.last().content).map { GenEvent.Text(it) })
            emit(GenEvent.Done(FinishReason.END, 0, 0.0))
        }
    }

    private fun start(reply: ChatMessage, prior: String) {
        val source = events(reply, prior) ?: return
        speaker.stop()
        val l = Live(reply, prior, activeKey())
        val myGen = ++gen
        live = l
        error.value = null
        speed.value = null
        _phase.value = when {
            activeCloud.value != null -> ChatPhase.Thinking
            a.engines.state.value is EngineState.Loading -> ChatPhase.Opening
            else -> ChatPhase.Reading(0)
        }
        persist()
        job = viewModelScope.launch {
            val t0 = clock()
            var lastUi = t0 - UI_STEP_NS
            var lastSave = t0
            var done: GenEvent.Done? = null
            var failure: Exception? = null
            try {
                source.collect { ev ->
                    if (gen != myGen) return@collect
                    when (ev) {
                        GenEvent.Loading -> _phase.value = ChatPhase.Opening
                        is GenEvent.Reading -> _phase.value = ChatPhase.Reading(ev.percent)
                        is GenEvent.Text -> {
                            l.text.append(ev.piece)
                            val now = clock()
                            // ponytail: throttled on arrival, so a stall right after a skipped piece leaves the screen
                            // a piece behind until the next one or the end. Fine at phone speeds; add a timer if not.
                            if (now - lastUi >= UI_STEP_NS) { reply.text.value = l.text.toString(); lastUi = now }
                            if (_phase.value != ChatPhase.Writing) phaseOf(l.text.toString())?.let { _phase.value = it }
                            if (now - lastSave >= SAVE_EVERY_NS) { persist(); lastSave = now }
                        }
                        is GenEvent.Done -> done = ev
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
            if (gen == myGen) finish(l, done, failure)
        }
    }

    private fun phaseOf(raw: String): ChatPhase? =
        if (raw.isBlank()) null else if (Thinking.answer(raw).isEmpty()) ChatPhase.Thinking else ChatPhase.Writing

    private fun finish(l: Live, done: GenEvent.Done?, failure: Exception?) {
        val raw = l.text.toString()
        val reply = l.reply
        val reason = done?.reason ?: FinishReason.END
        reply.text.value = raw
        live = null; job = null
        _phase.value = ChatPhase.Idle
        when {
            failure != null -> {
                error.value = friendly(failure)
                if (raw.isBlank()) messages.remove(reply)
            }
            Thinking.answer(raw).isBlank() ->
                if (reason == FinishReason.LENGTH && raw.isNotBlank()) reply.cut.value = true // the reasoning used all the room
                else { messages.remove(reply); error.value = EMPTY_REPLY }
            else -> {
                reply.cut.value = reason == FinishReason.LENGTH
                done?.let { speed.value = speedText(it) }
            }
        }
        persist()
    }

    private fun speedText(d: GenEvent.Done): String? {
        if (d.tokens <= 0 || d.tokensPerSec <= 0.0) return null
        if (settings.value?.advanced == true) return String.format(Locale.ROOT, "%.1f tokens/s", d.tokensPerSec)
        val words = (d.tokensPerSec * WORDS_PER_TOKEN).roundToInt().coerceAtLeast(1)
        return if (words == 1) "1 palavra por segundo" else "$words palavras por segundo"
    }

    private fun friendly(e: Exception) = when {
        (e is EngineException || e is CloudException) && !e.message.isNullOrBlank() -> e.message!!
        else -> "A IA parou por um problema no app. Toque em Refazer. Se repetir, feche o app e abra de novo."
    }

    private fun persist() {
        val id = currentId.value
        val l = live
        val snapshot = messages.mapNotNull { m ->
            val writing = m === l?.reply
            val text = if (writing) l!!.text.toString() else m.text.value
            // A reply still being written is saved as cut: if the app dies now, it can be continued.
            if (m.role == "assistant" && text.isBlank()) null else SavedMessage(m.role, text, m.cut.value || writing)
        }
        if (snapshot.isNotEmpty()) saves.trySend { store.save(id, snapshot) }
    }

    private fun newId() = UUID.randomUUID().toString()

    private companion object {
        const val UI_STEP_NS = 1_000_000_000L / 15
        const val SAVE_EVERY_NS = 5_000_000_000L
        const val WORDS_PER_TOKEN = 0.75
        const val CONTINUE = "Continue de onde parou."
        const val EMPTY_REPLY = "A IA não respondeu. Toque em Refazer."
    }
}
