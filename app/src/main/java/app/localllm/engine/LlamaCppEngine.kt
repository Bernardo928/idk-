package app.localllm.engine

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.util.concurrent.Executors

/**
 * llama.cpp through JNI. Every native call runs on one dedicated thread, so
 * the UI thread never blocks and the native state is never touched twice at once.
 */
class LlamaCppEngine(nativeLibDir: String) : LlmEngine {
    override val name = "llama.cpp"

    private val thread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "llama").apply { priority = Thread.MAX_PRIORITY }
    }.asCoroutineDispatcher()

    private var loaded = false

    init {
        runBlocking(thread) { LlamaNative.nativeInit(nativeLibDir) }
    }

    override suspend fun load(cfg: LoadConfig) = withContext(thread) {
        if (loaded) LlamaNative.nativeUnload()
        val rc = LlamaNative.nativeLoad(cfg.modelPath, cfg.contextSize, cfg.threads, cfg.temperature, cfg.liteMode)
        if (rc != 0) throw EngineException(
            when (rc) {
                1 -> "Não foi possível abrir o modelo. O arquivo pode estar corrompido."
                2 -> "Memória insuficiente para o contexto. Ative o Modo leve ou reduza o contexto."
                else -> "Falha ao carregar o modelo (código $rc)."
            }
        )
        loaded = true
        if (LlamaNative.nativeSetSystemPrompt(cfg.systemPrompt) != 0) throw EngineException("Prompt de sistema longo demais.")
    }

    override fun generate(prompt: String, maxTokens: Int): Flow<String> = flow {
        if (!loaded) throw EngineException("Nenhum modelo carregado.")
        if (LlamaNative.nativeStartTurn(prompt, maxTokens) != 0) throw EngineException("Falha ao processar a mensagem.")
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val piece = LlamaNative.nativeNextToken() ?: break
                if (piece.isNotEmpty()) emit(piece)
            }
        } finally {
            LlamaNative.nativeEndTurn()
        }
    }.flowOn(thread)

    override suspend fun resetChat(systemPrompt: String, history: List<Pair<String, String>>) = withContext(thread) {
        if (!loaded) return@withContext
        LlamaNative.nativeSetSystemPrompt(systemPrompt)
        // Keep only what fits comfortably: the most recent messages.
        history.takeLast(12).forEach { (role, content) -> LlamaNative.nativeAppendHistory(role, content) }
    }

    override suspend fun unload() = withContext(thread) {
        if (loaded) LlamaNative.nativeUnload()
        loaded = false
    }

    override suspend fun bench(): String = withContext(thread) {
        if (!loaded) "Carregue um modelo primeiro." else LlamaNative.nativeBench(128, 32)
    }

    fun systemInfo(): String = runBlocking(thread) { LlamaNative.nativeSystemInfo() }
}
