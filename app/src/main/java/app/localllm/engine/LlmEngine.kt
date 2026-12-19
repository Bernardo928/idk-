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
    suspend fun bench(): String
}

class EngineException(message: String) : Exception(message)
