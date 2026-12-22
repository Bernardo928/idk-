package app.localllm

import android.app.ActivityManager
import androidx.lifecycle.ViewModelProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import app.localllm.engine.EngineManager
import app.localllm.engine.MagnitudeEngine
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf

/** Robolectric skips androidx.startup (WorkManager) and reports 0 B of RAM; fix both. */
class TestApp : LocalLlmApp() {
    /** The engine every chat test talks to: scripted, no native code. */
    val fake = FakeEngine()
    override val engines by lazy { EngineManager(models, device, { fake }, MagnitudeEngine("", cacheDir)) }

    override fun onCreate() {
        // Every test has its own Application, but these three live in static fields and would carry over: the settings,
        // the Application the ViewModel factory saw first (its ViewModels would show an earlier test's AIs), and the
        // downloads still waiting in the queue.
        runBlocking { settings.reset() }
        ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").run { isAccessible = true; set(null, null) }
        if (WorkManager.isInitialized()) WorkManager.getInstance(this).run { cancelAllWork().result.get(); pruneWork().result.get() }
        else WorkManager.initialize(this, Configuration.Builder().build())
        super.onCreate()
        app.localllm.ui.theme.Motion.enabled = false // infinite portal spin would keep Compose never idle
        val mi = ActivityManager.MemoryInfo().apply { totalMem = 8L * 1024 * 1024 * 1024; availMem = totalMem / 2 }
        shadowOf(getSystemService(ActivityManager::class.java)).setMemoryInfo(mi)
    }
}
