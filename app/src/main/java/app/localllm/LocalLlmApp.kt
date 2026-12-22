package app.localllm

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Bundle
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
    open val engines by lazy {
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

    /** True once the services below were built off the main thread; the callbacks never build them on it. */
    @Volatile private var warm = false
    private var visible = 0

    override fun onCreate() {
        super.onCreate()
        CrashReport.install(this)
        appScope.launch {
            // Scans the model folders and reads the CPU: disk work that must not hold the first frame.
            settings.decideAdvanced(usedBefore = models.installed.value.isNotEmpty() || cloud.configs.value.isNotEmpty())
            engines
            warm = true
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) {
                if (visible++ == 0) CrashReport.onScreen(this@LocalLlmApp, true)
                // Nothing can be waiting to unload before the engines exist.
                if (warm) engines.onForeground()
            }
            override fun onActivityStopped(a: Activity) {
                if (--visible == 0) CrashReport.onScreen(this@LocalLlmApp, false)
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityResumed(a: Activity) = Unit
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Android 14+ only sends these two levels: "off screen" and "off screen and may be killed".
        if (!warm) return // no engine built yet: nothing loaded to give back
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> engines.onBackground(appScope, 0)
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> engines.onBackground(appScope, IDLE_UNLOAD_MS)
        }
    }

    companion object {
        private const val IDLE_UNLOAD_MS = 2 * 60_000L
    }
}
