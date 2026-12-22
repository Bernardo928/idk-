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
    }

    private fun get(path: String): Int =
        (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).run {
            connectTimeout = 500; readTimeout = 500
            responseCode.also { disconnect() }
        }

    override fun generate(req: GenRequest): Flow<GenEvent> = flow {
        val msgs = buildJsonArray {
            req.messages.forEach { add(buildJsonObject { put("role", it.role); put("content", it.content) }) }
            if (req.prefill.isNotEmpty()) add(buildJsonObject { put("role", "assistant"); put("content", req.prefill) })
        }
        val body = buildJsonObject {
            put("model", "local"); put("stream", true); put("max_tokens", req.maxTokens)
            put("temperature", req.temperature); put("messages", msgs)
        }.toString()
        val conn = (URL("http://127.0.0.1:$port/v1/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        conn.outputStream.use { it.write(body.toByteArray()) }
        var n = 0
        var reason = FinishReason.END
        val t0 = System.nanoTime()
        try {
            conn.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    currentCoroutineContext().ensureActive()
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val choice = runCatching { Json.parseToJsonElement(data).jsonObject["choices"]!!.jsonArray[0].jsonObject }
                        .getOrNull() ?: continue
                    if (choice["finish_reason"]?.jsonPrimitive?.contentOrNull == "length") reason = FinishReason.LENGTH
                    val piece = choice["delta"]?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
                    if (!piece.isNullOrEmpty()) { n++; emit(GenEvent.Text(piece)) }
                }
            }
        } finally {
            conn.disconnect()
        }
        emit(GenEvent.Done(reason, n, n / ((System.nanoTime() - t0) / 1e9).coerceAtLeast(0.001)))
    }.flowOn(Dispatchers.IO)

    override suspend fun unload() = withContext(Dispatchers.IO) {
        process?.destroy()
        process?.waitFor()
        process = null
    }

    override suspend fun bench(pp: Int, tg: Int, reps: Int, threads: Int): BenchNumbers? = null
}
