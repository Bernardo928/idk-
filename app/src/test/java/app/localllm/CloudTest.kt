package app.localllm

import androidx.test.core.app.ApplicationProvider
import app.localllm.cloud.CloudStore
import app.localllm.cloud.Provider
import app.localllm.cloud.ProviderConfig
import app.localllm.cloud.chatModels
import app.localllm.cloud.defaultModel
import app.localllm.models.ModelsViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class CloudTest {
    @Test fun plainHttpOnlyReachesTheLocalNetwork() {
        for (ok in listOf("http://192.168.0.2:11434/v1", "http://10.0.0.5", "http://172.16.1.1", "http://localhost:1", "http://pc.local", "https://example.com"))
            assertTrue(ok, CloudStore.isAllowedUrl(ok))
        for (bad in listOf(
            "http://example.com", "http://8.8.8.8", "http://172.32.0.1", "ftp://10.0.0.1", "",
            "http://10.0.0.1.example.com", "http://192.168.example.0.1", "http://10.0.0.999",
        )) assertFalse(bad, CloudStore.isAllowedUrl(bad))
    }

    @Test fun aFailedTryKeepsTheConnectionThatWorked() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<TestApp>()
        val old = ProviderConfig("http://192.168.0.5:11434/v1", "qwen", listOf("qwen"))
        app.cloud.save(Provider.OLLAMA, old)
        // Nothing listens on port 1: the connection is refused at once.
        assertNotNull(ModelsViewModel(app).connect(Provider.OLLAMA, "", "http://127.0.0.1:1/v1"))
        assertEquals(old, app.cloud.config(Provider.OLLAMA))
    }

    @Test fun aNewConnectionStartsWithAnAiThatChats() {
        // Sorted as the services list them: the first name of OpenAI does not chat.
        val openai = listOf("babbage-002", "dall-e-3", "gpt-4o-mini-tts", "gpt-5", "gpt-5-mini", "gpt-5.4-mini", "gpt-5.4-mini-2026-03-17", "gpt-5.5", "whisper-1")
        assertEquals("gpt-5.4-mini", defaultModel(Provider.OPENAI, chatModels(openai)))
        assertEquals("gpt-5.5", defaultModel(Provider.OPENAI, listOf("gpt-5", "gpt-5.5")))
        assertEquals("models/gemini-3.8-flash", defaultModel(Provider.GEMINI, listOf("models/aqa", "models/gemini-3.6-flash", "models/gemini-3.8-flash", "models/gemini-3.8-flash-image")))
        assertEquals("qwen3", defaultModel(Provider.OLLAMA, chatModels(listOf("nomic-embed-text", "qwen3"))))
        assertEquals(null, defaultModel(Provider.GROQ, emptyList()))
    }
}
