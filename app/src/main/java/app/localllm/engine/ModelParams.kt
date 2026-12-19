package app.localllm.engine

import kotlinx.serialization.Serializable

/** Per-model overrides set from that model's terminal ("set temp 0.5"). Null = use app setting. */
@Serializable
data class ModelParams(
    val temperature: Float? = null,
    val contextSize: Int? = null,
    val systemPrompt: String? = null,
)
