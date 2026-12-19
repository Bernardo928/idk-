package app.localllm

import android.app.ActivityManager
import androidx.work.Configuration
import androidx.work.WorkManager
import org.robolectric.Shadows.shadowOf

/** Robolectric skips androidx.startup (WorkManager) and reports 0 B of RAM; fix both. */
class TestApp : LocalLlmApp() {
    override fun onCreate() {
        super.onCreate()
        app.localllm.ui.theme.Motion.enabled = false // infinite portal spin would keep Compose never idle
        if (!WorkManager.isInitialized()) WorkManager.initialize(this, Configuration.Builder().build())
        val mi = ActivityManager.MemoryInfo().apply { totalMem = 8L * 1024 * 1024 * 1024; availMem = totalMem / 2 }
        shadowOf(getSystemService(ActivityManager::class.java)).setMemoryInfo(mi)
    }
}
