package app.localllm.engine

import kotlinx.coroutines.flow.Flow

data class LoadConfig(
    val modelPath: String,
    val contextSize: Int,
    val threads: Int,
    val temperature: Float,
    val liteMode: Boolean,
    val systemPrompt: String,
)

/** One local inference backend. Only one model is loaded at a time. */
interface LlmEngine {
    val name: String
    suspend fun load(cfg: LoadConfig)
    /** Streams text pieces for one user turn. Cancel the collector to stop. */
    fun generate(prompt: String, maxTokens: Int): Flow<String>
    /** New conversation: system prompt plus earlier (role, content) messages, no generation. */
    suspend fun resetChat(systemPrompt: String, history: List<Pair<String, String>> = emptyList())
    suspend fun unload()
    /** llama-bench style speed test; null if this engine cannot run it. Clears the conversation. */
    suspend fun bench(pp: Int, tg: Int, reps: Int): BenchNumbers?
}

/** Mean and standard deviation of prompt (pp) and generation (tg) speed, in tokens per second. */
data class BenchNumbers(
    val ppTps: Double, val ppSd: Double, val tgTps: Double, val tgSd: Double,
    val modelBytes: Long, val params: Long,
)

class EngineException(message: String) : Exception(message)
