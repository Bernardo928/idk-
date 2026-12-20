package app.localllm.device

import android.app.ActivityManager
import android.content.Context
import java.io.File

/** What the phone can do: RAM, fast cores, CPU features. Read once at start. */
data class DeviceProfile(
    val totalRamBytes: Long,
    val cores: Int,
    val bigCores: Int,
    val cpuFeatures: Set<String>,
) {
    val totalRamGb: Double get() = totalRamBytes / 1e9
    val hasDotProd get() = "asimddp" in cpuFeatures
    val hasI8mm get() = "i8mm" in cpuFeatures

    /** Threads for inference: the fast cores only. Little cores slow every token down. */
    val inferenceThreads: Int get() = bigCores.coerceIn(2, 6)

    /** Default context: smaller on low-RAM phones. */
    fun autoContext(liteMode: Boolean): Int = when {
        liteMode || totalRamBytes < 5.5e9 -> 1024
        totalRamBytes < 7.0e9 -> 2048
        else -> 4096
    }

    companion object {
        fun read(context: Context): DeviceProfile {
            val am = context.getSystemService(ActivityManager::class.java)
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val cores = Runtime.getRuntime().availableProcessors()
            return DeviceProfile(mi.totalMem, cores, countBigCores(cores), readFeatures())
        }

        /**
         * Cores whose max frequency is at least 70% of the fastest core.
         * 80% was too strict: on a 2+6 chip (prime 4.6 GHz, performance 3.62 GHz = 79%) it kept
         * only the 2 prime cores. Little cores sit near 60%, so 70% still leaves them out.
         */
        private fun countBigCores(cores: Int): Int {
            val freqs = (0 until cores).mapNotNull { i ->
                runCatching {
                    File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
                }.getOrNull()
            }
            if (freqs.isEmpty()) return (cores - 2).coerceAtLeast(2)
            val max = freqs.max()
            return freqs.count { it >= max * 0.7 }.coerceAtLeast(2)
        }

        private fun readFeatures(): Set<String> = runCatching {
            File("/proc/cpuinfo").useLines { lines ->
                lines.firstOrNull { it.startsWith("Features") }
                    ?.substringAfter(":")?.trim()?.split(" ")?.toSet() ?: emptySet()
            }
        }.getOrDefault(emptySet())
    }
}
