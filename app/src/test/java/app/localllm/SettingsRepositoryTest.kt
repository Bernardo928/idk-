package app.localllm

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestApp::class, sdk = [35])
class SettingsRepositoryTest {
    /** DataStore runs each change on its caller's thread, one at a time: a busy main thread must not hold the queue. */
    @Test fun aChangeAskedOnABusyMainThreadDoesNotBlockTheOthers() {
        val settings = ApplicationProvider.getApplicationContext<TestApp>().settings
        val job = Job()
        CoroutineScope(Dispatchers.Main.immediate + job).launch { settings.setThink(true) }
        // From here on the main thread is busy: nothing posted to it runs.
        runBlocking { withTimeout(5_000) { settings.setThreads(3) } }
        assertEquals(3, runBlocking { settings.flow.first().threads })
        job.cancel()
    }
}
