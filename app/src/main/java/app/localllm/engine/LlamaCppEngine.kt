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
class LlamaCppEngine(nativeLibDir: String, safeCpu: Boolean = false) : LlmEngine {
    override val name = "llama.cpp"

    // 64 MB stack: chat templates are rendered by a recursive Jinja engine, and the default
    // ~1 MB of an Android thread overflows on the big templates of newer models (SIGSEGV).
    private val thread = Executors.newSingleThreadExecutor { r ->
        Thread(null, r, "llama", 64L shl 20).apply { priority = Thread.MAX_PRIORITY }
    }.asCoroutineDispatcher()

    private var loaded = false

    init {
        val cpu = runBlocking(thread) { LlamaNative.nativeInit(nativeLibDir, safeCpu) }
        app.localllm.CrashReport.cpuNote = cpu
    }

    override suspend fun load(cfg: LoadConfig) = withContext(thread) {
        if (loaded) LlamaNative.nativeUnload()
        app.localllm.CrashReport.phase = "carregando"
        val rc = LlamaNative.nativeLoad(cfg.modelPath, cfg.contextSize, cfg.threads, cfg.temperature, cfg.liteMode)
        if (rc != 0) throw EngineException(
            when (rc) {
                1 -> "Não foi possível abrir o modelo. O arquivo pode estar corrompido."
                2 -> "Memória insuficiente para o contexto. Ative o Modo leve ou reduza o contexto."
                else -> "Falha ao carregar o modelo (código $rc)."
            }
        )
        loaded = true
        app.localllm.CrashReport.phase = "pronto"
        if (LlamaNative.nativeSetSystemPrompt(cfg.systemPrompt) != 0) throw EngineException("Prompt de sistema longo demais.")
    }

    override fun generate(prompt: String, maxTokens: Int): Flow<String> = flow {
        if (!loaded) throw EngineException("Nenhum modelo carregado.")
        app.localllm.CrashReport.phase = "lendo a mensagem (${prompt.length} caracteres)"
        if (LlamaNative.nativeStartTurn(prompt, maxTokens) != 0) throw EngineException("Falha ao processar a mensagem.")
        var n = 0
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                app.localllm.CrashReport.phase = "gerando token ${++n}"
                val piece = LlamaNative.nativeNextToken() ?: break
                if (piece.isNotEmpty()) emit(piece)
            }
        } finally {
            LlamaNative.nativeEndTurn()
            app.localllm.CrashReport.phase = "pronto"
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
        app.localllm.CrashReport.phase = ""
    }

    override suspend fun bench(pp: Int, tg: Int, reps: Int): BenchNumbers? = withContext(thread) {
        if (!loaded) return@withContext null
        val r = LlamaNative.nativeBench(pp, tg, reps) ?: return@withContext null
        BenchNumbers(r[0], r[1], r[2], r[3], r[4].toLong(), r[5].toLong())
    }

    fun systemInfo(): String = runBlocking(thread) { LlamaNative.nativeSystemInfo() }
}
