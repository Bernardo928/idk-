package app.localllm.models

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A model repository found on Hugging Face or in the Ollama library. */
data class HubModel(
    val source: HubSource,
    val id: String,          // "author/repo" (HF) or "name" (Ollama)
    val downloads: Long? = null,
    val likes: Long? = null,
    val updated: String? = null,
    val note: String? = null,
) {
    val author get() = if (source == HubSource.HF) id.substringBefore('/') else "ollama"
    val name get() = id.substringAfter('/')
}

/** One downloadable GGUF: a file of an HF repo, or an Ollama tag. */
data class HubFile(val label: String, val file: String, val sizeBytes: Long, val url: String) {
    val quant get() = QuantType.fromFileName(label)
}

enum class HubSource(val label: String) { HF("Hugging Face"), OLLAMA("Ollama") }

class HubException(message: String) : Exception(message)

/** Hugging Face Hub API and the Ollama registry (OCI). Plain HTTPS, no SDK. */
object Hub {
    private const val HF = "https://huggingface.co"
    private const val OLLAMA = "https://registry.ollama.ai"

    /** Small models that run on phones, all text-only, as the Ollama library names them. */
    val ollamaPicks = listOf(
        HubModel(HubSource.OLLAMA, "qwen3", note = "0.6b · 1.7b · 4b"),
        HubModel(HubSource.OLLAMA, "llama3.2", note = "1b · 3b"),
        HubModel(HubSource.OLLAMA, "gemma3", note = "270m · 1b"),
        HubModel(HubSource.OLLAMA, "smollm2", note = "135m · 360m · 1.7b"),
        HubModel(HubSource.OLLAMA, "qwen2.5", note = "0.5b · 1.5b · 3b"),
        HubModel(HubSource.OLLAMA, "deepseek-r1", note = "1.5b"),
        HubModel(HubSource.OLLAMA, "phi4-mini", note = "3.8b"),
        HubModel(HubSource.OLLAMA, "granite3.3", note = "2b"),
    )

    private val ollamaTags = mapOf(
        "qwen3" to listOf("0.6b", "1.7b", "4b"),
        "llama3.2" to listOf("1b", "3b"),
        "gemma3" to listOf("270m", "1b"),
        "smollm2" to listOf("135m", "360m", "1.7b"),
        "qwen2.5" to listOf("0.5b", "1.5b", "3b"),
        "deepseek-r1" to listOf("1.5b"),
        "phi4-mini" to listOf("latest"),
        "granite3.3" to listOf("2b"),
    )

    suspend fun searchHf(query: String): List<HubModel> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val arr = get("$HF/api/models?search=$q&filter=gguf&sort=downloads&direction=-1&limit=40").jsonArray
        arr.mapNotNull { e ->
            val o = e.jsonObject
            val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            HubModel(
                HubSource.HF, id,
                downloads = o["downloads"]?.jsonPrimitive?.longOrNull,
                likes = o["likes"]?.jsonPrimitive?.longOrNull,
                updated = (o["lastModified"] ?: o["createdAt"])?.jsonPrimitive?.contentOrNull,
            )
        }
    }

    fun searchOllama(query: String): List<HubModel> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return ollamaPicks
        val picks = ollamaPicks.filter { q in it.id }
        // Any other library name can still be pulled by typing it exactly ("nome" or "nome:tag").
        val exact = HubModel(HubSource.OLLAMA, q.substringBefore(':'), note = "Baixar \"$q\" da biblioteca")
        return if (picks.any { it.id == exact.id }) picks else picks + exact
    }

    /** GGUF files of a repo (HF) or the tags of a model (Ollama), with sizes. */
    suspend fun files(m: HubModel, tagHint: String? = null): List<HubFile> = withContext(Dispatchers.IO) {
        when (m.source) {
            HubSource.HF -> hfFiles(m.id)
            HubSource.OLLAMA -> {
                val tags = tagHint?.let { listOf(it) } ?: ollamaTags[m.id] ?: listOf("latest")
                tags.mapNotNull { tag -> runCatching { ollamaFile(m.id, tag) }.getOrNull() }
                    .ifEmpty { throw HubException("\"${m.id}\" não foi encontrado na biblioteca do Ollama.") }
            }
        }
    }

    private fun hfFiles(repo: String): List<HubFile> {
        val arr = get("$HF/api/models/$repo/tree/main?recursive=true").jsonArray
        return arr.mapNotNull { e ->
            val o = e.jsonObject
            val path = o["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = path.substringAfterLast('/')
            // Vision projectors and split files (-00001-of-00003) are not single runnable models.
            if (!name.endsWith(".gguf", true) || name.contains("mmproj", true) ||
                Regex("""-\d{5}-of-\d{5}\.gguf$""").containsMatchIn(name)) return@mapNotNull null
            val size = o["lfs"]?.jsonObject?.get("size")?.jsonPrimitive?.longOrNull
                ?: o["size"]?.jsonPrimitive?.longOrNull ?: 0L
            HubFile(name.removeSuffix(".gguf"), name, size, "$HF/$repo/resolve/main/$path")
        }.sortedBy { it.sizeBytes }
    }

    private fun ollamaFile(name: String, tag: String): HubFile {
        val path = if ('/' in name) name else "library/$name"
        val manifest = get(
            "$OLLAMA/v2/$path/manifests/$tag",
            accept = "application/vnd.docker.distribution.manifest.v2+json",
        ).jsonObject
        val layer = manifest["layers"]?.jsonArray?.map { it.jsonObject }
            ?.firstOrNull { it["mediaType"]?.jsonPrimitive?.contentOrNull == "application/vnd.ollama.image.model" }
            ?: throw HubException("Sem pesos GGUF nesse modelo.")
        val digest = layer["digest"]!!.jsonPrimitive.content
        val size = layer["size"]?.jsonPrimitive?.longOrNull ?: 0L
        val safe = "${name.substringAfterLast('/')}-$tag".replace(Regex("[^A-Za-z0-9._-]"), "_")
        return HubFile("$name:$tag", "$safe.gguf", size, "$OLLAMA/v2/$path/blobs/$digest")
    }

    /** A spec the downloader and the model list understand. */
    fun toSpec(m: HubModel, f: HubFile): Pair<ModelSpec, QuantFile> {
        val q = f.quant
        // The owner is part of the id: two owners can publish a file with the same name. Never "." or "..", never a hidden folder.
        val id = when (m.source) {
            HubSource.HF -> m.author + "-" + f.file.removeSuffix(".gguf")
            HubSource.OLLAMA -> "ollama-" + f.label
        }.lowercase().replace(Regex("[^a-z0-9.]+"), "-").trim('-', '.').ifEmpty { "ia" }
        val qf = QuantFile(q?.label ?: if (m.source == HubSource.OLLAMA) "Q4_K_M" else "GGUF", f.file, f.sizeBytes, f.url)
        val spec = ModelSpec(
            id = id,
            name = if (m.source == HubSource.OLLAMA) f.label else m.name,
            family = m.author,
            params = "?",
            summary = if (m.source == HubSource.OLLAMA) "Da biblioteca do Ollama." else "Do Hugging Face: ${m.id}",
            license = "Veja a página do modelo",
            repo = m.id,
            quants = listOf(qf),
        )
        return spec to qf
    }

    private fun get(url: String, accept: String = "application/json"): JsonElement {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "LocalLLM-Android")
        }
        try {
            val code = conn.responseCode
            if (code == 404) throw HubException("Não encontrado.")
            if (code !in 200..299) throw HubException("Erro $code ao buscar.")
            return Json.parseToJsonElement(conn.inputStream.bufferedReader().use { it.readText() })
        } catch (e: IOException) {
            throw HubException(if (e is java.net.UnknownHostException) "Sem internet." else (e.message ?: "Falha de rede"))
        } finally {
            conn.disconnect()
        }
    }
}
