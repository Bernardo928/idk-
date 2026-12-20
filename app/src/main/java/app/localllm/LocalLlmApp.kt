package app.localllm

import android.app.Application
import android.content.ComponentCallbacks2
import app.localllm.device.DeviceProfile
import app.localllm.engine.EngineManager
import app.localllm.engine.LlamaCppEngine
import app.localllm.engine.MagnitudeEngine
import app.localllm.models.ModelRepository
import app.localllm.settings.SettingsRepository
import app.localllm.terminal.TerminalCommands
import app.localllm.terminal.TerminalManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Manual DI: one instance of each service for the whole app. */
open class LocalLlmApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings by lazy { SettingsRepository(this) }
    val device by lazy { DeviceProfile.read(this) }
    val models by lazy { ModelRepository(this) }
    val engines by lazy {
        val libDir = applicationInfo.nativeLibraryDir.orEmpty() // null under Robolectric
        val am = getSystemService(android.app.ActivityManager::class.java)
        EngineManager(models, device, { LlamaCppEngine(libDir, CrashReport.safeCpu(this)) }, MagnitudeEngine(libDir, cacheDir)) {
            android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
        }
    }
    val cloud by lazy { app.localllm.cloud.CloudStore(this) }
    val cloudClient by lazy { app.localllm.cloud.CloudClient(cloud) }
    val bench by lazy { app.localllm.bench.BenchStore(this) }
    val terminals by lazy { TerminalManager(this, TerminalCommands(models, engines, settings, device)) }

    override fun onCreate() {
        super.onCreate()
        CrashReport.install(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The system is about to kill us for memory: free the model first.
        @Suppress("DEPRECATION")
        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            appScope.launch { engines.unload() }
        }
    }
}
