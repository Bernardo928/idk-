package app.localllm

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Why the app closed last time, shown once on the next launch so the person can copy it.
 * Kotlin crashes: our own handler writes the stack trace. Native crashes (llama.cpp) and
 * kills for lack of memory: Android's exit history (Android 11+).
 */
object CrashReport {
    private const val FILE = "last_crash.txt"
    private const val PREFS = "crash"
    private const val SEEN = "seen_exit"

    private var dir: File? = null
    private const val SAFE_CPU = "safe_cpu"

    /** CPU features chosen by the native init (written into the breadcrumb). */
    @Volatile var cpuNote: String = ""

    /** After a native crash with a model in use: load the plain ARMv8.2 CPU build. */
    fun safeCpu(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(SAFE_CPU, false)
    fun setSafeCpu(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(SAFE_CPU, on).apply()

    /** Last thing the app was doing (model, context size...), added to the report. */
    fun note(text: String) { runCatching { dir?.let { File(it, "breadcrumb.txt").writeText("$text\nCPU: $cpuNote") } } }

    /** What the engine is doing right now ("" = nothing loaded). Sampled with memory below. */
    @Volatile var phase: String = ""

    private fun breadcrumb(context: Context) =
        runCatching { File(context.filesDir, "breadcrumb.txt").readText() }.getOrDefault("") +
            runCatching { "\n" + File(context.filesDir, MEM).readText() }.getOrDefault("")

    private const val MEM = "mem.txt"

    /**
     * Once a second while a model is in use, write memory and heat to [MEM]. A kill
     * (SIGKILL) gives no stack trace: this last sample is what shows what led to it.
     */
    private fun startSampler(context: Context) {
        val pm = context.getSystemService(android.os.PowerManager::class.java)
        val file = File(context.filesDir, MEM)
        val start = System.currentTimeMillis()
        Thread({
            while (true) {
                runCatching {
                    val ph = phase
                    if (ph.isNotEmpty()) {
                        val status = File("/proc/self/status").readLines()
                        fun kb(key: String) = status.firstOrNull { it.startsWith(key) }
                            ?.filter { it.isDigit() }?.toLongOrNull()?.div(1024) ?: -1
                        val avail = File("/proc/meminfo").useLines { l -> l.firstOrNull { it.startsWith("MemAvailable") } }
                            ?.filter { it.isDigit() }?.toLongOrNull()?.div(1024) ?: -1
                        val heat = if (Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else -1
                        file.writeText(
                            "Memória (último segundo): fase=$ph · RSS ${kb("VmRSS")} MB (pico ${kb("VmHWM")} MB, " +
                                "anon ${kb("RssAnon")} MB) · livre no sistema $avail MB · térmico $heat · " +
                                "app aberto há ${(System.currentTimeMillis() - start) / 1000}s"
                        )
                    }
                }
                Thread.sleep(1000)
            }
        }, "mem-sampler").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    fun install(context: Context) {
        dir = context.filesDir
        startSampler(context)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                File(context.filesDir, FILE).writeText("Erro em Kotlin (thread ${thread.name})\n${device()}\n${breadcrumb(context)}\n\n$sw")
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** The report of the last abnormal exit not shown yet, or null. Marks it as shown. */
    fun takePending(context: Context): String? =
        takePendingInner(context).also { runCatching { File(context.filesDir, MEM).delete() } }

    private fun takePendingInner(context: Context): String? {
        val own = File(context.filesDir, FILE)
        if (own.exists()) {
            val text = own.readText()
            own.delete()
            markExitSeen(context)
            return text
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val am = context.getSystemService(ActivityManager::class.java)
        val last = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 1) }.getOrNull()?.firstOrNull() ?: return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (last.timestamp <= prefs.getLong(SEEN, 0)) return null
        prefs.edit().putLong(SEEN, last.timestamp).apply()
        val why = when (last.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "Crash no código nativo (llama.cpp)"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "Fechado pelo Android por falta de memória"
            ApplicationExitInfo.REASON_ANR -> "Travou (não respondeu)"
            ApplicationExitInfo.REASON_CRASH -> "Crash em Kotlin"
            ApplicationExitInfo.REASON_SIGNALED -> if (last.status == 9) "Morto com sinal 9 (o Android não disse o motivo)" else "Encerrado por sinal ${last.status}"
            else -> return null // normal exits: closed by the person, update, etc.
        }
        val mem = "RAM usada: ${last.pss / 1024} MB (PSS), ${last.rss / 1024} MB (RSS)"
        // Was the app on screen or in the background when it died? Tells a memory kill
        // from a vendor battery manager or a swipe from recents.
        val where = when {
            last.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND -> "na tela"
            last.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> "visível"
            last.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE -> "em serviço"
            else -> "em segundo plano"
        }
        val ago = (System.currentTimeMillis() - last.timestamp) / 1000
        return "$why\n${last.description.orEmpty()}\n$mem\nsinal/status: ${last.status} · ${where} (importance ${last.importance}) · há ${ago}s\n${device()}\n${breadcrumb(context)}"
    }

    private fun markExitSeen(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = context.getSystemService(ActivityManager::class.java)
        val ts = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()?.timestamp }.getOrNull() ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(SEEN, ts).apply()
    }

    private fun device() =
        "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SUPPORTED_ABIS.joinToString()}"
}
