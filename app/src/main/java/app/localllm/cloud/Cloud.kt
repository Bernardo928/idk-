package app.localllm.cloud

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.localllm.models.CatalogParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Cloud AI services. Everything here is optional: the app runs fully offline without it.
 * Claude uses Anthropic's SDK; the rest speak the OpenAI chat-completions format.
 */
enum class Provider(
    val id: String,
    val label: String,
    val defaultBase: String,
    val keyHint: String,
    val keyUrl: String,
    val needsKey: Boolean = true,
    val editableBase: Boolean = false,
) {
    CLAUDE("claude", "Claude", "https://api.anthropic.com", "sk-ant-…", "console.anthropic.com"),
    OPENAI("openai", "ChatGPT", "https://api.openai.com/v1", "sk-…", "platform.openai.com/api-keys"),
    GEMINI("gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "AIza…", "aistudio.google.com/apikey"),
    OPENROUTER("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "sk-or-…", "openrouter.ai/keys"),
    GROQ("groq", "Groq", "https://api.groq.com/openai/v1", "gsk_…", "console.groq.com/keys"),
    OLLAMA("ollama", "Ollama no PC", "http://192.168.0.2:11434/v1", "", "ollama.com", needsKey = false, editableBase = true);

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** Names in a service's list that do not chat: they make images, sound, or numbers for other programs. */
private val NOT_CHAT = Regex("embed|whisper|tts|dall-e|image|moderation|babbage|davinci|audio|realtime|transcribe|sora|veo|guard")

internal fun chatModels(ids: List<String>) = ids.filterNot { NOT_CHAT.containsMatchIn(it) }

/**
 * The AI picked when a service is first connected, for a person who does not know their names: the newest of the
 * line that is fast and cheap to use. The versions change often, so the rule reads the number in the name.
 */
internal fun defaultModel(p: Provider, ids: List<String>): String? {
    fun newest(name: String): String? = Regex(name).let { re ->
        ids.mapNotNull { id -> re.matchEntire(id)?.let { id to it.groupValues[1].toDouble() } }.maxByOrNull { it.second }?.first
    }
    return when (p) {
        Provider.CLAUDE -> "claude-opus-5-5".takeIf { it in ids }
        Provider.OPENAI -> newest("""gpt-(\d+(?:\.\d+)?)-mini""") ?: newest("""gpt-(\d+(?:\.\d+)?)""")
        Provider.GEMINI -> newest("""(?:models/)?gemini-(\d+(?:\.\d+)?)-flash""")
        Provider.OPENROUTER -> "openrouter/auto".takeIf { it in ids }
        else -> null
    } ?: ids.firstOrNull()
}

/** What is saved per service, except the key (that one is encrypted apart). */
@Serializable
data class ProviderConfig(
    val baseUrl: String? = null,
    val model: String? = null,
    val models: List<String> = emptyList(),
)

/** A cloud chat target, kept in settings as "cloud:<provider>:<model>". */
data class CloudTarget(val provider: Provider, val model: String) {
    val key get() = "$PREFIX${provider.id}:$model"

    companion object {
        const val PREFIX = "cloud:"
        fun parse(s: String?): CloudTarget? {
            if (s == null || !s.startsWith(PREFIX)) return null
            val rest = s.removePrefix(PREFIX)
            val p = Provider.of(rest.substringBefore(':')) ?: return null
            return CloudTarget(p, rest.substringAfter(':').ifEmpty { return null })
        }
    }
}

/**
 * Keys are encrypted with an AES-GCM key that never leaves the Android Keystore.
 * Other settings are plain JSON in private storage.
 */
class CloudStore(context: Context) {
    private val prefs = context.getSharedPreferences("cloud", Context.MODE_PRIVATE)
    private val _configs = MutableStateFlow(load())
    val configs: StateFlow<Map<Provider, ProviderConfig>> = _configs.asStateFlow()

    private fun load(): Map<Provider, ProviderConfig> = Provider.entries.mapNotNull { p ->
        val raw = prefs.getString("cfg_${p.id}", null) ?: return@mapNotNull null
        runCatching { p to CatalogParser.json.decodeFromString(ProviderConfig.serializer(), raw) }.getOrNull()
    }.toMap()

    fun config(p: Provider) = _configs.value[p] ?: ProviderConfig()
    fun baseUrl(p: Provider) = config(p).baseUrl?.trimEnd('/') ?: p.defaultBase
    fun isConnected(p: Provider) = p in _configs.value && (!p.needsKey || hasKey(p))

    fun save(p: Provider, cfg: ProviderConfig) {
        prefs.edit().putString("cfg_${p.id}", CatalogParser.json.encodeToString(ProviderConfig.serializer(), cfg)).apply()
        _configs.value = _configs.value + (p to cfg)
    }

    fun disconnect(p: Provider) {
        prefs.edit().remove("cfg_${p.id}").remove("key_${p.id}").apply()
        _configs.value = _configs.value - p
    }

    fun hasKey(p: Provider) = prefs.contains("key_${p.id}")

    fun setKey(p: Provider, key: String) {
        val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, masterKey()) }
        val blob = c.iv + c.doFinal(key.trim().toByteArray())
        prefs.edit().putString("key_${p.id}", Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    fun key(p: Provider): String? = runCatching {
        val blob = Base64.decode(prefs.getString("key_${p.id}", null) ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(128, blob, 0, 12)) }
        String(c.doFinal(blob, 12, blob.size - 12))
    }.getOrNull()

    private fun masterKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()
    }

    companion object {
        private const val ALIAS = "localllm-cloud-keys"
        private const val AES = "AES/GCM/NoPadding"

        /**
         * Keys only travel over HTTPS. Plain HTTP is accepted for an Ollama server on the
         * local network (it has no TLS), never for a public address.
         */
        fun isAllowedUrl(url: String): Boolean = runCatching {
            val u = URI(url)
            when (u.scheme) {
                "https" -> !u.host.isNullOrEmpty()
                "http" -> isLocalHost(u.host ?: return false)
                else -> false
            }
        }.getOrDefault(false)

        fun isLocalHost(h: String): Boolean {
            if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan")) return true
            // Every part must be a number: "10.0.0.1.example.com" is a public address.
            val p = h.split('.').map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return false }
            if (p.size != 4) return false
            return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) ||
                (p[0] == 172 && p[1] in 16..31) || (p[0] == 100 && p[1] in 64..127)
        }
    }
}
