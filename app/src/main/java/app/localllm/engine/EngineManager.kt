package app.localllm.engine

import app.localllm.CrashReport
import app.localllm.device.DeviceProfile
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import app.localllm.models.ModelRepository
import app.localllm.settings.AppSettings
import app.localllm.settings.EngineKind
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

sealed interface EngineState {
    data object Empty : EngineState
    data class Loading(val modelId: String) : EngineState
    data class Ready(val modelId: String, val engine: String, val ctx: Int, val threads: Int) : EngineState
    data class Error(val modelId: String, val message: String) : EngineState
}

/** Owns the loaded model. Chat, terminals and the speed test share it and take turns. */
class EngineManager(
    private val repo: ModelRepository,
    private val device: DeviceProfile,
    llamaProvider: () -> LlmEngine,
    val magnitude: MagnitudeEngine,
    /** Free RAM right now, in bytes (ActivityManager.MemoryInfo.availMem). */
    private val availRam: () -> Long = { Long.MAX_VALUE },
) {
    /** Created on first use (loads the native libraries), never on the main thread. */
    private val llama: LlmEngine by lazy(llamaProvider)

    /** Held for a whole load, reply, test or unload: the engine does one thing at a time. */
    private val mutex = Mutex()
    private val _state = MutableStateFlow<EngineState>(EngineState.Empty)
    val state: StateFlow<EngineState> = _state.asStateFlow()
    private val _replying = MutableStateFlow(false)
    /** A reply (chat or terminal) is being written: whoever asks now waits for it. */
    val replying: StateFlow<Boolean> = _replying.asStateFlow()
    private var current: LlmEngine? = null
    private var loadedKey: String? = null
    private var idleUnload: Job? = null

    private fun paramsFile(id: String) = File(repo.dirOf(id), "params.json")

    fun params(id: String): ModelParams = runCatching {
        CatalogParser.json.decodeFromString(ModelParams.serializer(), paramsFile(id).readText())
    }.getOrDefault(ModelParams())

    fun saveParams(id: String, p: ModelParams) =
        paramsFile(id).writeText(CatalogParser.json.encodeToString(ModelParams.serializer(), p))

    fun threads(s: AppSettings) = s.threads.takeIf { it > 0 } ?: device.inferenceThreads

    /**
     * Writes one reply to [messages] (user and assistant only: the system prompt is added here).
     * Loads the model first if needed. Waits for its turn if the engine is busy.
     */
    fun generate(
        model: InstalledModel,
        s: AppSettings,
        messages: List<ChatMsg>,
        maxTokens: Int = s.maxTokens,
        prefill: String = "",
    ): Flow<GenEvent> = flow {
        mutex.withLock {
            val p = params(model.id)
            val engine = load(model, s, p) { emit(GenEvent.Loading) }
            val system = (p.systemPrompt ?: s.systemPrompt).trim()
            _replying.value = true
            try { emitAll(
                engine.generate(
                    GenRequest(
                        messages = if (system.isEmpty()) messages else listOf(ChatMsg("system", system)) + messages,
                        // Reasoning is not part of the answer the person asked for: give it room of its own.
                        maxTokens = if (s.think) maxTokens + THINK_TOKENS else maxTokens,
                        temperature = p.temperature ?: s.temperature,
                        think = s.think,
                        threads = threads(s),
                        prefill = prefill,
                    )
                )
            ) } finally { _replying.value = false }
        }
    }.flowOn(Dispatchers.Default)

    /** Opens the model ahead of time (the person started typing). Failures show up in [state] only. */
    suspend fun warmUp(model: InstalledModel, s: AppSettings) = withContext(Dispatchers.Default) {
        mutex.withLock {
            try { load(model, s, params(model.id)) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
        Unit
    }

    /** Call with [mutex] held. Not cancellable once started: a half-loaded engine would be unusable. */
    private suspend fun load(
        model: InstalledModel, s: AppSettings, p: ModelParams, onLoading: suspend () -> Unit = {},
    ): LlmEngine {
        // Normal mode copies part of the weights into extra RAM (repack, ~half the file) on
        // top of the mapped file. Without enough free RAM Android kills the app mid-load:
        // use lite mode for this load instead (weights stay in the reclaimable page cache).
        val modelBytes = repo.ggufOf(model).length()
        val useMagnitude = s.engine == EngineKind.MAGNITUDE && magnitude.available
        fun key(lite: Boolean) = listOf(model.id, model.quant.file, context(p, s, lite), lite, useMagnitude).joinToString("|")
        // A model already loaded stays as it is, even if free RAM changed meanwhile.
        current?.let { if (loadedKey == key(s.liteMode) || (!s.liteMode && loadedKey == key(true))) return it }

        onLoading()
        return withContext(NonCancellable) {
            _state.value = EngineState.Loading(model.id)
            current?.unload()
            current = null; loadedKey = null
            val lowRam = !s.liteMode && availRam() < modelBytes + modelBytes / 2 + 800_000_000L
            val lite = s.liteMode || lowRam
            val ctx = context(p, s, lite)
            val about = "${model.spec.name} ${model.quant.type} (${model.quant.sizeBytes / 1_000_000} MB), contexto $ctx, " +
                "${threads(s)} threads, lite=$lite${if (lowRam) " (automático: pouca RAM livre, ${availRam() / 1_000_000} MB)" else ""}, " +
                "motor=${if (useMagnitude) "magnitude" else "llama.cpp"}"
            CrashReport.note("Último: carregando $about")
            val engine = if (useMagnitude) magnitude else llama
            try {
                engine.load(LoadConfig(repo.ggufOf(model).absolutePath, ctx, threads(s), lite))
            } catch (e: Exception) {
                _state.value = EngineState.Error(model.id, e.message ?: "Erro ao carregar")
                CrashReport.note(NOTHING_OPEN)
                throw e
            }
            current = engine
            loadedKey = key(lite)
            _state.value = EngineState.Ready(model.id, engine.name, ctx, threads(s))
            CrashReport.note("Último: carregado $about")
            engine
        }
    }

    private fun context(p: ModelParams, s: AppSettings, lite: Boolean) =
        p.contextSize ?: s.contextSize.takeIf { it > 0 } ?: device.autoContext(lite)

    /** Runs the speed test on [model]. Null if the engine in use cannot run it. */
    suspend fun bench(
        model: InstalledModel, s: AppSettings, pp: Int, tg: Int, reps: Int, threads: Int = threads(s),
    ): BenchNumbers? = withContext(Dispatchers.Default) {
        mutex.withLock { load(model, s, params(model.id)).bench(pp, tg, reps, threads) }
    }

    /** Frees the model's memory, after the reply in progress (if any) ends. */
    suspend fun unload() = mutex.withLock {
        withContext(NonCancellable) {
            current?.unload()
            current = null; loadedKey = null
            _state.value = EngineState.Empty
            // From here on the AI has nothing to do with a closing: Android ends idle apps all the time.
            CrashReport.note(NOTHING_OPEN)
        }
    }

    /** The app left the screen: give the memory back unless the person returns within [graceMs]. */
    fun onBackground(scope: CoroutineScope, graceMs: Long) {
        idleUnload?.cancel()
        idleUnload = scope.launch { delay(graceMs); unload() }
    }

    fun onForeground() { idleUnload?.cancel(); idleUnload = null }

    companion object {
        /** Extra room for the reasoning when "Pensar antes de responder" is on. */
        const val THINK_TOKENS = 1024

        private const val NOTHING_OPEN = "Nenhuma IA aberta."
    }
}
