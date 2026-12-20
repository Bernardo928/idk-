package app.localllm.engine

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * EXPERIMENTAL. Runs the Magnitude engine (github.com/magnitudedev/magnitude)
 * as a local process when the APK ships libmagnitude.so, and talks to its
 * OpenAI-compatible server on 127.0.0.1. Magnitude has no official Android
 * support: the binary only exists if the CI cross-compile job succeeded.
 */
class MagnitudeEngine(private val nativeLibDir: String, private val cacheDir: File) : LlmEngine {
    override val name = "Magnitude"
    private var process: Process? = null
    private var systemPrompt = ""
    private val history = mutableListOf<Pair<String, String>>()
    private val port = 27311

    val binary get() = File(nativeLibDir, "libmagnitude.so")
    val available get() = binary.exists()

    override suspend fun load(cfg: LoadConfig) = withContext(Dispatchers.IO) {
        if (!available) throw EngineException("Magnitude não está incluído neste APK. Use o llama.cpp.")
        unload()
        val pb = ProcessBuilder(
            binary.absolutePath,
            "--model", cfg.modelPath,
            "--host", "127.0.0.1", "--port", port.toString(),
            "--served-model", "local",
            "--context-tokens", cfg.contextSize.toString(),
            "--device", "cpu",
            "--cache-dir", File(cacheDir, "magnitude").apply { mkdirs() }.absolutePath,
        ).redirectErrorStream(true)
        process = pb.start()
        // Wait until /health answers (kernel tuning on first load can take a while).
        val deadline = System.currentTimeMillis() + 180_000
        while (System.currentTimeMillis() < deadline) {
            if (process?.isAlive != true) throw EngineException("Magnitude encerrou ao carregar o modelo.")
            if (runCatching { get("/health") == 200 }.getOrDefault(false)) break
            delay(500)
        }
        systemPrompt = cfg.systemPrompt
        history.clear()
    }

    private fun get(path: String): Int =
        (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).run {
            connectTimeout = 500; readTimeout = 500
            responseCode.also { disconnect() }
        }

    override fun generate(prompt: String, maxTokens: Int): Flow<String> = flow {
        val msgs = buildJsonArray {
            if (systemPrompt.isNotBlank()) add(buildJsonObject { put("role", "system"); put("content", systemPrompt) })
            history.forEach { (u, a) ->
                add(buildJsonObject { put("role", "user"); put("content", u) })
                add(buildJsonObject { put("role", "assistant"); put("content", a) })
            }
            add(buildJsonObject { put("role", "user"); put("content", prompt) })
        }
        val body = buildJsonObject {
            put("model", "local"); put("stream", true); put("max_tokens", maxTokens); put("messages", msgs)
        }.toString()
        val conn = (URL("http://127.0.0.1:$port/v1/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        conn.outputStream.use { it.write(body.toByteArray()) }
        val reply = StringBuilder()
        try {
            conn.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    currentCoroutineContext().ensureActive()
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val piece = runCatching {
                        Json.parseToJsonElement(data).jsonObject["choices"]!!.jsonArray[0]
                            .jsonObject["delta"]?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
                    }.getOrNull()
                    if (!piece.isNullOrEmpty()) { reply.append(piece); emit(piece) }
                }
            }
        } finally {
            conn.disconnect()
            history += prompt to reply.toString()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun resetChat(systemPrompt: String, history: List<Pair<String, String>>) {
        this.systemPrompt = systemPrompt
        this.history.clear()
        history.chunked(2).forEach { pair ->
            val u = pair.getOrNull(0)?.takeIf { it.first == "user" }?.second ?: return@forEach
            this.history += u to (pair.getOrNull(1)?.second ?: "")
        }
    }

    override suspend fun unload() = withContext(Dispatchers.IO) {
        process?.destroy()
        process?.waitFor()
        process = null
    }

    override suspend fun bench(pp: Int, tg: Int, reps: Int): BenchNumbers? = null
}
