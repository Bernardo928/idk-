package app.localllm.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** GGUF quantization types, ordered from lowest to highest quality. */
enum class QuantType(val label: String, val bitsPerWeight: Double, val note: String) {
    Q2_K("Q2_K", 2.6, "Mínima. Perde muita qualidade."),
    UD_Q2_K_XL("UD-Q2_K_XL", 3.0, "Mínima dinâmica (Unsloth). Perde qualidade."),
    Q3_K_M("Q3_K_M", 3.9, "Pequena. Para pouca RAM."),
    Q4_0("Q4_0", 4.5, "Rápida em ARM (repack automático)."),
    Q4_K_M("Q4_K_M", 4.8, "Ponto ideal entre qualidade e velocidade."),
    Q5_K_M("Q5_K_M", 5.7, "Mais qualidade, um pouco mais lenta."),
    Q6_K("Q6_K", 6.6, "Quase sem perda. Pesada para celular."),
    Q8_0("Q8_0", 8.5, "Sem perda prática. Muito pesada.");

    /** The name a person sees: size and speed trade-offs in plain words. */
    val friendly: String get() = when (this) {
        Q2_K, UD_Q2_K_XL -> "Mínima"
        Q3_K_M -> "Pequena"
        Q4_0 -> "Rápida"
        Q4_K_M -> "Equilibrada"
        Q5_K_M -> "Caprichada"
        Q6_K -> "Quase original"
        Q8_0 -> "Original"
    }

    companion object {
        fun parse(s: String): QuantType? = entries.firstOrNull { it.label.equals(s, ignoreCase = true) }

        /** Finds the quant type in a GGUF file name, e.g. "Model-Q4_K_M.gguf". */
        fun fromFileName(name: String): QuantType? =
            entries.sortedByDescending { it.label.length }
                .firstOrNull { name.contains(it.label, ignoreCase = true) }
    }
}

@Serializable
data class QuantFile(val type: String, val file: String, val sizeBytes: Long, val url: String? = null) {
    val quant: QuantType? get() = QuantType.parse(type)
}

@Serializable
data class ModelSpec(
    val id: String,
    val name: String,
    val family: String,
    val params: String,
    val summary: String,
    val license: String,
    val preinstalled: Boolean = false,
    val moe: Boolean = false,
    val layers: Int = 32,
    val kvHeads: Int = 8,
    val headDim: Int = 128,
    val repo: String,
    val quants: List<QuantFile>,
    /** One everyday sentence about what this AI is good for (catalog field "plain"). */
    val plain: String = "",
    /** Two-word comparison shown on the card, e.g. "Mais rápida" (catalog field "tagline"). */
    val tagline: String = "",
) {
    fun url(q: QuantFile) = q.url ?: "https://huggingface.co/$repo/resolve/main/${q.file}"
}

@Serializable
data class Catalog(val version: Int, val models: List<ModelSpec>)

object CatalogParser {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }
    fun parse(text: String): Catalog = json.decodeFromString(Catalog.serializer(), text)
}
