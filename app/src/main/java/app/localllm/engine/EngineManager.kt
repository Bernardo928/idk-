package app.localllm.engine

import app.localllm.device.DeviceProfile
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import app.localllm.models.ModelRepository
import app.localllm.settings.AppSettings
import app.localllm.settings.EngineKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

sealed interface EngineState {
    data object Empty : EngineState
    data class Loading(val modelId: String) : EngineState
    data class Ready(val modelId: String, val engine: String, val ctx: Int, val threads: Int) : EngineState
    data class Error(val modelId: String, val message: String) : EngineState
}

/** Owns the loaded model. Chat and terminals share it, one model at a time. */
class EngineManager(
    private val repo: ModelRepository,
    private val device: DeviceProfile,
    llamaProvider: () -> LlamaCppEngine,
    val magnitude: MagnitudeEngine,
    /** Free RAM right now, in bytes (ActivityManager.MemoryInfo.availMem). */
    private val availRam: () -> Long = { Long.MAX_VALUE },
) {
    /** Created on first use (loads the native libraries), never on the main thread. */
    val llama: LlamaCppEngine by lazy(llamaProvider)

    private val mutex = Mutex()
    private val _state = MutableStateFlow<EngineState>(EngineState.Empty)
    val state: StateFlow<EngineState> = _state.asStateFlow()
    private var current: LlmEngine? = null
    private var loadedKey: String? = null

    /** Who used the engine last ("chat" or "term:<id>"). A new owner gets a fresh conversation. */
    var owner: String = "chat"
        private set

    fun paramsFile(id: String) = File(repo.dirOf(id), "params.json")

    fun params(id: String): ModelParams = runCatching {
        CatalogParser.json.decodeFromString(ModelParams.serializer(), paramsFile(id).readText())
    }.getOrDefault(ModelParams())

    fun saveParams(id: String, p: ModelParams) {
        paramsFile(id).writeText(CatalogParser.json.encodeToString(ModelParams.serializer(), p))
        loadedKey = null // reload with new params next time
    }

    fun systemPromptFor(id: String, s: AppSettings) = params(id).systemPrompt ?: s.systemPrompt

    /** Loads [model] if it is not loaded yet with the same settings. Returns the engine. */
    suspend fun ensureLoaded(model: InstalledModel, s: AppSettings): LlmEngine = withContext(Dispatchers.Default) { mutex.withLock {
        val p = params(model.id)
        // Normal mode copies part of the weights into extra RAM (repack, ~half the file) on
        // top of the mapped file. Without enough free RAM Android kills the app mid-load:
        // use lite mode for this load instead (weights stay in the reclaimable page cache).
        val modelBytes = repo.ggufOf(model).length()
        val lowRam = !s.liteMode && availRam() < modelBytes + modelBytes / 2 + 800_000_000L
        val lite = s.liteMode || lowRam
        val ctx = p.contextSize ?: s.contextSize.takeIf { it > 0 } ?: device.autoContext(lite)
        val temp = p.temperature ?: s.temperature
        val useMagnitude = s.engine == EngineKind.MAGNITUDE && magnitude.available
        val key = listOf(model.id, model.quant.file, ctx, temp, lite, useMagnitude).joinToString("|")
        current?.let { if (key == loadedKey) return@withLock it }

        _state.value = EngineState.Loading(model.id)
        app.localllm.CrashReport.note(
            "Último: carregando ${model.spec.name} ${model.quant.type} (${model.quant.sizeBytes / 1_000_000} MB), " +
                "contexto $ctx, ${device.inferenceThreads} threads, lite=$lite${if (lowRam) " (automático: pouca RAM livre, ${availRam() / 1_000_000} MB)" else ""}, motor=${if (useMagnitude) "magnitude" else "llama.cpp"}"
        )
        current?.unload()
        val engine: LlmEngine = if (useMagnitude) magnitude else llama
        try {
            engine.load(
                LoadConfig(
                    modelPath = repo.ggufOf(model).absolutePath,
                    contextSize = ctx,
                    threads = device.inferenceThreads,
                    temperature = temp,
                    liteMode = lite,
                    systemPrompt = systemPromptFor(model.id, s),
                )
            )
        } catch (e: Exception) {
            current = null; loadedKey = null
            _state.value = EngineState.Error(model.id, e.message ?: "Erro ao carregar")
            throw e
        }
        current = engine
        loadedKey = key
        owner = "" // nobody: the next claim replays its history
        _state.value = EngineState.Ready(model.id, engine.name, ctx, device.inferenceThreads)
        app.localllm.CrashReport.note(
            "Último: ${model.spec.name} ${model.quant.type} carregado e gerando, contexto $ctx, " +
                "${device.inferenceThreads} threads, lite=$lite"
        )
        engine
    } }

    /** Switches the conversation owner; resets the KV cache when it changes. */
    suspend fun claim(newOwner: String, systemPrompt: String, history: List<Pair<String, String>> = emptyList()) {
        if (newOwner != owner) {
            current?.resetChat(systemPrompt, history)
            owner = newOwner
        }
    }

    /** Starts an empty conversation for [newOwner]. */
    suspend fun resetConversation(newOwner: String, systemPrompt: String) {
        current?.resetChat(systemPrompt)
        owner = newOwner
    }

    /** Runs the speed test on [model]; the next chat or terminal turn replays its history. */
    suspend fun bench(model: InstalledModel, s: AppSettings, pp: Int, tg: Int, reps: Int): BenchNumbers? {
        val engine = ensureLoaded(model, s)
        return try { engine.bench(pp, tg, reps) } finally { owner = "" }
    }

    suspend fun unload() = mutex.withLock {
        current?.unload()
        current = null; loadedKey = null
        _state.value = EngineState.Empty
    }
}
