package app.localllm.engine

import app.localllm.CrashReport
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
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
        CrashReport.cpuNote = runBlocking(thread) { LlamaNative.nativeInit(nativeLibDir, safeCpu) }
    }

    override suspend fun load(cfg: LoadConfig) = withContext(thread) {
        if (loaded) LlamaNative.nativeUnload()
        loaded = false
        CrashReport.phase = "carregando"
        val rc = LlamaNative.nativeLoad(cfg.modelPath, cfg.contextSize, cfg.threads, cfg.liteMode)
        if (rc != 0) {
            CrashReport.phase = ""
            throw EngineException(
                when (rc) {
                    1 -> "Não consegui abrir esta IA. O arquivo pode ter vindo com defeito: apague e baixe de novo."
                    2 -> "Faltou memória para abrir esta IA. Feche outros apps ou ligue o Modo leve em Ajustes."
                    else -> "Não consegui abrir esta IA. Feche o app e abra de novo. Se repetir, apague a IA e baixe outra vez."
                }
            )
        }
        loaded = true
        CrashReport.phase = "pronto"
    }

    override fun generate(req: GenRequest): Flow<GenEvent> = callbackFlow {
        launch(thread) {
            // Closing with the error, instead of throwing it, still delivers the text already sent.
            fun fail(message: String) { channel.close(EngineException(message)) }
            if (!loaded) return@launch fail("A IA ainda não abriu. Toque em Refazer.")
            send(GenEvent.Reading(0))
            CrashReport.phase = "lendo a conversa (${req.messages.sumOf { it.content.length }} caracteres)"
            try {
                val progress = this@callbackFlow.launch(Dispatchers.Default) {
                    while (true) { delay(250); send(GenEvent.Reading(LlamaNative.nativePromptProgress())) }
                }
                val rc = try {
                    LlamaNative.nativeStartTurn(
                        req.messages.map { it.role }.toTypedArray(), req.messages.map { it.content }.toTypedArray(),
                        req.prefill, req.maxTokens, req.temperature, req.think, req.threads,
                    )
                } finally { progress.cancelAndJoin() }
                when (rc) {
                    0 -> Unit
                    3 -> return@launch fail(
                        if (req.prefill.isEmpty()) "Esta mensagem é longa demais para esta IA. Divida em partes menores."
                        else "Esta resposta já chegou ao tamanho máximo. Peça o resto em uma nova conversa, em partes menores."
                    )
                    4 -> { channel.close(); return@launch } // the collector is already gone
                    else -> return@launch fail("A IA não conseguiu ler a mensagem. Tente enviar de novo.")
                }
                var n = 0
                val t0 = System.nanoTime()
                while (true) {
                    ensureActive()
                    CrashReport.phase = "gerando token ${n + 1}"
                    val piece = LlamaNative.nativeNextToken() ?: break
                    n++
                    if (piece.isNotEmpty()) send(GenEvent.Text(piece))
                }
                val reason = when (LlamaNative.nativeFinishReason()) {
                    0 -> FinishReason.END
                    1 -> FinishReason.LENGTH
                    2 -> { channel.close(); return@launch }
                    else -> return@launch fail("A IA parou por um erro. Toque em Refazer para tentar de novo.")
                }
                val secs = (System.nanoTime() - t0) / 1e9
                send(GenEvent.Done(reason, n, if (secs > 0) n / secs else 0.0))
                channel.close()
            } finally {
                CrashReport.phase = "pronto"
            }
        }
        // Runs as soon as the collector is cancelled, while the native thread may be deep in a read.
        awaitClose { LlamaNative.nativeCancel() }
    }

    override suspend fun unload() = withContext(thread) {
        if (loaded) LlamaNative.nativeUnload()
        loaded = false
        CrashReport.phase = ""
    }

    override suspend fun bench(pp: Int, tg: Int, reps: Int, threads: Int): BenchNumbers? = withContext(thread) {
        if (!loaded) return@withContext null
        CrashReport.phase = "teste de velocidade"
        // The measurement blocks this thread: "Parar" reaches it through the native cancel flag.
        val stop = CoroutineScope(coroutineContext + Dispatchers.Default).launch {
            try { awaitCancellation() } finally { LlamaNative.nativeCancel() }
        }
        try {
            val r = LlamaNative.nativeBench(pp, tg, reps, threads) ?: return@withContext null
            BenchNumbers(r[0], r[1], r[2], r[3], r[4].toLong(), r[5].toLong())
        } finally { withContext(NonCancellable) { stop.cancelAndJoin() }; CrashReport.phase = "pronto" }
    }
}
