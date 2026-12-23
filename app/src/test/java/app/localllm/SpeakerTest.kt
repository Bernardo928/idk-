package app.localllm

import android.media.AudioManager
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.test.core.app.ApplicationProvider
import app.localllm.chat.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class SpeakerTest {
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private lateinit var speaker: Speaker

    @Before fun setUp() { ShadowTextToSpeech.reset(); speaker = Speaker(app) }

    private fun voice(name: String, tag: String, online: Boolean = false, quality: Int = 300, features: Set<String> = emptySet()) =
        ShadowTextToSpeech.addVoice(Voice(name, Locale.forLanguageTag(tag), quality, 200, online, features))

    private val shadow get() = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun ready(status: Int = TextToSpeech.SUCCESS) { shadow.onInitListener.onInit(status); idle() }

    @Test fun readsEveryPieceWithALocalVoiceAndClosesAtTheEnd() {
        voice("nuvem", "pt-BR", online = true, quality = 500)
        voice("falta", "pt-BR", quality = 500, features = setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
        voice("ingles", "en-US", quality = 500)
        voice("portugal", "pt-PT", quality = 400)
        voice("brasil", "pt-BR")
        speaker.speak(7, listOf("Um.", "Dois."))
        assertEquals(7L, speaker.speaking.value)
        ready()
        assertEquals("brasil", shadow.currentVoice.name)
        assertEquals(listOf("Um.", "Dois."), shadow.spokenTextList.toList())
        idle()
        assertNull(speaker.speaking.value)
        assertNull(speaker.problem.value)
        assertTrue(shadow.isShutdown)
    }

    @Test fun neverUsesAVoiceThatSendsTheTextOut() {
        voice("nuvem", "pt-BR", online = true)
        speaker.speak(1, listOf("segredo"))
        ready()
        assertTrue(shadow.spokenTextList.isEmpty())
        assertEquals(Speaker.NO_VOICE, speaker.problem.value)
        assertNull(speaker.speaking.value)
        assertTrue(shadow.isShutdown)
    }

    @Test fun aPhoneWithoutAVoiceServiceSaysSo() {
        speaker.speak(1, listOf("oi"))
        ready(TextToSpeech.ERROR)
        assertEquals(Speaker.NO_VOICE, speaker.problem.value)
    }

    @Test fun stoppingBeforeTheServiceOpensReadsNothing() {
        voice("brasil", "pt-BR")
        speaker.speak(1, listOf("oi"))
        val old = shadow
        speaker.stop()
        old.onInitListener.onInit(TextToSpeech.SUCCESS); idle()
        assertTrue(old.spokenTextList.isEmpty())
        assertTrue(old.isShutdown)
        assertNull(speaker.speaking.value)
    }

    @Test fun busySoundIsExplained() {
        voice("brasil", "pt-BR")
        shadowOf(app.getSystemService(AudioManager::class.java)).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        speaker.speak(1, listOf("oi"))
        ready()
        assertTrue(shadow.spokenTextList.isEmpty())
        assertTrue(speaker.problem.value!!.startsWith("Outro app"))
    }
}
