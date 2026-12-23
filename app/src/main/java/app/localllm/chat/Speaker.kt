package app.localllm.chat

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import java.util.Locale

/**
 * Reads an answer aloud with the voice of the phone. Only voices that work inside the phone are used: some send
 * the text to a server, and the app says that nothing leaves the phone.
 *
 * The voice service is opened for each answer and closed at its end, so it takes no memory from the AI.
 * Main thread only.
 */
class Speaker(private val context: Context) {
    private val _speaking = mutableStateOf<Long?>(null)
    /** Id of the message being read, or null. */
    val speaking: State<Long?> = _speaking
    private val _problem = mutableStateOf<String?>(null)
    val problem: State<String?> = _problem

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val sound = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    /** Lowers the music while reading; a call or another player stops the reading. */
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(sound)
        .setOnAudioFocusChangeListener({ if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop() }, main)
        .build()
    private var tts: TextToSpeech? = null
    /** One number per reading: whatever a stopped one still reports is ignored. */
    private var turn = 0

    /** [parts] are read in order. */
    fun speak(id: Long, parts: List<String>) {
        stop()
        if (parts.isEmpty()) return
        _speaking.value = id
        val mine = turn
        // Posted: the service may answer before the constructor returns.
        tts = TextToSpeech(context) { status -> main.post { if (mine == turn) begin(status, parts, mine) } }
    }

    fun stop() {
        turn++
        _speaking.value = null
        _problem.value = null
        val t = tts ?: return
        tts = null
        runCatching { t.stop(); t.shutdown() }
        audio.abandonAudioFocusRequest(focus)
    }

    private fun fail(text: String) { stop(); _problem.value = text }

    private fun begin(status: Int, parts: List<String>, mine: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) return fail(NO_VOICE)
        val voice = localVoice(t) ?: return fail(NO_VOICE)
        t.voice = voice
        t.setAudioAttributes(sound)
        val last = "$mine/${parts.lastIndex}"
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            private fun then(block: () -> Unit) { main.post { if (mine == turn) block() } }
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { if (id == last) then { stop() } }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) = then { fail(FAILED) }
            override fun onError(id: String?, code: Int) = then { fail(FAILED) }
        })
        if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_FAILED) return fail(BUSY)
        for ((i, part) in parts.withIndex())
            if (t.speak(part, TextToSpeech.QUEUE_ADD, null, "$mine/$i") != TextToSpeech.SUCCESS) return fail(FAILED)
    }

    /** The Portuguese voice the person chose in the system, if it is a local one; else the best local one. */
    private fun localVoice(t: TextToSpeech): Voice? = runCatching {
        t.language = Locale.forLanguageTag("pt-BR")
        t.voice?.takeIf(::usable) ?: t.voices.orEmpty().filter(::usable)
            .maxWithOrNull(compareBy<Voice> { it.locale.country.startsWith("BR") }.thenBy { it.quality })
    }.getOrNull()

    private fun usable(v: Voice) = !v.isNetworkConnectionRequired &&
        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features.orEmpty() &&
        // Some engines name the language with three letters.
        v.locale.language.let { it == "pt" || it == "por" }

    companion object {
        const val NO_VOICE = "Este celular não tem uma voz em português instalada."
        private const val FAILED = "A voz do celular parou. Toque em Ouvir de novo."
        private const val BUSY = "Outro app está usando o som agora. Tente de novo depois."
    }
}
