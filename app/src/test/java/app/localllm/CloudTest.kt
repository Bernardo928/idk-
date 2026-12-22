package app.localllm

import androidx.test.core.app.ApplicationProvider
import app.localllm.cloud.CloudStore
import app.localllm.cloud.Provider
import app.localllm.cloud.ProviderConfig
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
}
