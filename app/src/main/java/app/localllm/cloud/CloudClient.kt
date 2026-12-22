package app.localllm.cloud

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaThinkingConfigAdaptive
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class CloudException(message: String) : Exception(message)

/** Streams replies from cloud services. Reasoning comes wrapped in <think>…</think> like local models. */
class CloudClient(private val store: CloudStore) {
    private var claude: Pair<String, AnthropicClient>? = null

    private fun claudeClient(): AnthropicClient {
        val key = store.key(Provider.CLAUDE) ?: throw CloudException("Conecte o Claude na aba IAs.")
        claude?.let { (k, c) -> if (k == key) return c }
        return AnthropicOkHttpClient.builder().apiKey(key).build().also { claude = key to it }
    }

    /** Models the service offers to this key (or server). */
    suspend fun listModels(p: Provider): List<String> = withContext(Dispatchers.IO) {
        if (p == Provider.CLAUDE) {
            try {
                claudeClient().models().list().autoPager().map { it.id() }.toList()
            } catch (e: AnthropicServiceException) {
                throw CloudException(httpMessage(e.statusCode(), p))
            } catch (e: AnthropicIoException) {
                throw CloudException(netMessage(e, p))
            }
        } else {
            val body = http(p, "GET", "/models", null).use { it.readText() }
            Json.parseToJsonElement(body).jsonObject["data"]?.jsonArray.orEmpty()
                .mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull }
                .sorted().let(::chatModels)
        }
    }

    fun stream(
        target: CloudTarget,
        system: String,
        history: List<Pair<String, String>>,
        user: String,
    ): Flow<String> = when (target.provider) {
        Provider.CLAUDE -> claudeStream(target.model, system, history, user)
        else -> openAiStream(target, system, history, user)
    }

    // --- Claude (Anthropic SDK) ---

    private fun claudeStream(model: String, system: String, history: List<Pair<String, String>>, user: String) = callbackFlow {
        val job = launch(Dispatchers.IO) {
            try {
                val b = MessageCreateParams.builder()
                    .model(model)
                    .maxTokens(32000L) // the most every Claude accepts, and far more than a chat answer needs
                    .system(system)
                history.forEach { (role, text) ->
                    if (text.isBlank()) return@forEach
                    if (role == "user") b.addUserMessage(text) else b.addAssistantMessage(text)
                }
                b.addUserMessage(user)
                if (supportsAdaptive(model)) {
                    // Show a short summary of the reasoning in the "Raciocínio" block.
                    b.thinking(BetaThinkingConfigAdaptive.builder().display(BetaThinkingConfigAdaptive.Display.SUMMARIZED).build())
                    b.outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.MEDIUM).build())
                }
                if (supportsFallbacks(model)) {
                    // If a safety classifier declines, the server retries on a suitable model.
                    b.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                }
                claudeClient().beta().messages().createStreaming(b.build()).use { resp ->
                    var inThinking = false
                    resp.stream().forEach { ev ->
                        ensureActive() // "Parar" closes the connection, so the service stops writing (and charging)
                        ev.contentBlockDelta().ifPresent { d ->
                            d.delta().thinking().ifPresent { t ->
                                if (!inThinking) { trySendBlocking("<think>"); inThinking = true }
                                trySendBlocking(t.thinking())
                            }
                            d.delta().text().ifPresent { t ->
                                if (inThinking) { trySendBlocking("</think>\n"); inThinking = false }
                                trySendBlocking(t.text())
                            }
                        }
                        ev.messageDelta().ifPresent { m ->
                            if (m.delta().stopReason().orElse(null) == BetaStopReason.REFUSAL) {
                                trySendBlocking("\n\n_O Claude recusou responder a esta mensagem._")
                            }
                        }
                    }
                    if (inThinking) trySendBlocking("</think>\n")
                }
                channel.close()
            } catch (e: AnthropicServiceException) {
                channel.close(CloudException(httpMessage(e.statusCode(), Provider.CLAUDE)))
            } catch (e: Exception) {
                channel.close(if (e is CloudException) e else CloudException(netMessage(e, Provider.CLAUDE)))
            }
        }
        awaitClose { job.cancel() }
    }

    private fun supportsAdaptive(model: String) =
        Regex("""claude-(opus|sonnet|haiku|fable|mythos)-(5|4-[6-9])""").containsMatchIn(model)

    private fun supportsFallbacks(model: String) =
        Regex("""claude-(opus-5|sonnet-5-5|fable-5-[12])""").containsMatchIn(model)

    // --- OpenAI format (ChatGPT, Gemini, OpenRouter, Groq, Ollama server) ---

    private fun openAiStream(target: CloudTarget, system: String, history: List<Pair<String, String>>, user: String) = channelFlow {
        val messages = buildJsonArray {
            add(buildJsonObject { put("role", "system"); put("content", system) })
            history.forEach { (role, text) ->
                if (text.isNotBlank()) add(buildJsonObject { put("role", role); put("content", text) })
            }
            add(buildJsonObject { put("role", "user"); put("content", user) })
        }
        val body = buildJsonObject {
            put("model", target.model)
            put("stream", true)
            put("messages", messages)
        }.toString()
        // "Parar" closes the connection, even while the service is silent, so it stops writing (and charging).
        var closer: Job? = null
        try { http(target.provider, "POST", "/chat/completions", body) { conn ->
            closer = launch { try { awaitCancellation() } finally { conn.disconnect() } }
        }.useLines { lines ->
            var inThinking = false
            for (line in lines) {
                currentCoroutineContext().ensureActive()
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val delta = runCatching {
                    Json.parseToJsonElement(data).jsonObject["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("delta")?.jsonObject
                }.getOrNull() ?: continue
                // Some servers (Ollama, OpenRouter, DeepSeek) send reasoning in its own field.
                val reasoning = (delta["reasoning_content"] ?: delta["reasoning"])?.jsonPrimitive?.contentOrNull
                if (!reasoning.isNullOrEmpty()) {
                    if (!inThinking) { send("<think>"); inThinking = true }
                    send(reasoning)
                }
                val text = delta["content"]?.jsonPrimitive?.contentOrNull
                if (!text.isNullOrEmpty()) {
                    if (inThinking) { send("</think>\n"); inThinking = false }
                    send(text)
                }
            }
            if (inThinking) send("</think>\n")
        } } catch (e: Exception) {
            ensureActive() // the error is only the connection closed by "Parar"
            throw if (e is IOException) CloudException(netMessage(e, target.provider)) else e
        } finally { closer?.cancel() }
    }.flowOn(Dispatchers.IO)

    private fun http(p: Provider, method: String, path: String, body: String?, onOpen: (HttpURLConnection) -> Unit = {}): java.io.BufferedReader {
        val base = store.baseUrl(p)
        if (!CloudStore.isAllowedUrl(base)) throw CloudException("Endereço não permitido. Use https, ou http só na rede local.")
        val conn = try {
            (URL(base + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15_000
                readTimeout = 120_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", if (body != null) "text/event-stream" else "application/json")
                onOpen(this)
                store.key(p)?.let { setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) { doOutput = true; outputStream.use { it.write(body.toByteArray()) } }
            }
        } catch (e: IOException) {
            throw CloudException(netMessage(e, p))
        }
        val code = try { conn.responseCode } catch (e: IOException) { throw CloudException(netMessage(e, p)) }
        if (code !in 200..299) {
            conn.errorStream?.close()
            conn.disconnect()
            throw CloudException(httpMessage(code, p))
        }
        return conn.inputStream.bufferedReader()
    }

    private fun httpMessage(code: Int, p: Provider) = when (code) {
        401, 403 -> "${p.label}: chave inválida ou sem permissão. Confira a chave na aba IAs."
        402 -> "${p.label}: sem créditos na conta. Adicione no site da empresa."
        404 -> "${p.label}: esta IA não foi encontrada. Escolha outra na aba IAs."
        429 -> "${p.label}: limite de uso atingido. Tente de novo em instantes."
        in 500..599 -> "${p.label} está instável agora. Tente de novo daqui a pouco."
        else -> "${p.label} não aceitou o pedido. Tente de novo, ou escolha outra IA na aba IAs."
    }

    private fun netMessage(e: Exception, p: Provider) = when (if (e is AnthropicIoException) e.cause ?: e else e) {
        is java.net.UnknownHostException -> "Sem internet. Confira a conexão, e o endereço se você digitou um."
        is java.net.ConnectException ->
            if (p == Provider.OLLAMA) "Não foi possível conectar. Confira o endereço e se o PC está ligado e na mesma rede."
            else "Não foi possível conectar. Confira a internet e tente de novo."
        is java.net.SocketTimeoutException -> "O serviço demorou demais para responder. Tente de novo."
        else -> "A conexão falhou no meio do caminho. Tente de novo."
    }
}
