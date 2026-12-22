package app.localllm.engine

import kotlinx.coroutines.flow.Flow

data class LoadConfig(
    val modelPath: String,
    val contextSize: Int,
    val threads: Int,
    val liteMode: Boolean,
)

/** One message of a conversation. [role] is "system", "user" or "assistant". */
data class ChatMsg(val role: String, val content: String)

/**
 * One reply. [messages] is the whole conversation, ending with the person's message: engines keep
 * no conversation of their own. [prefill] is the start of the reply, to continue one that was cut.
 */
data class GenRequest(
    val messages: List<ChatMsg>,
    val maxTokens: Int,
    val temperature: Float,
    val think: Boolean,
    val threads: Int,
    val prefill: String = "",
)

enum class FinishReason { END, LENGTH }

sealed interface GenEvent {
    /** The model file is being opened (only when it was not loaded yet). */
    data object Loading : GenEvent
    /** Reading the conversation, 0..100. */
    data class Reading(val percent: Int) : GenEvent
    data class Text(val piece: String) : GenEvent
    /** Always the last event, unless the flow fails or is cancelled. */
    data class Done(val reason: FinishReason, val tokens: Int, val tokensPerSec: Double) : GenEvent
}

/** One local inference backend. Only one model is loaded at a time. */
interface LlmEngine {
    val name: String
    suspend fun load(cfg: LoadConfig)
    /** Cancel the collector to stop, at any point. */
    fun generate(req: GenRequest): Flow<GenEvent>
    suspend fun unload()
    /** llama-bench style speed test; null if this engine cannot run it. */
    suspend fun bench(pp: Int, tg: Int, reps: Int, threads: Int): BenchNumbers?
}

/** Mean and standard deviation of prompt (pp) and generation (tg) speed, in tokens per second. */
data class BenchNumbers(
    val ppTps: Double, val ppSd: Double, val tgTps: Double, val tgSd: Double,
    val modelBytes: Long, val params: Long,
)

class EngineException(message: String) : Exception(message)
