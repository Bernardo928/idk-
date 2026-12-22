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
    private const val LAST = "last_report.txt"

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

    private const val MEM = "mem.txt"

    /**
     * What the engine is doing right now ("" = nothing loaded). Sampled with memory below.
     * Going from idle to busy wakes the sampler; it sleeps for good while nothing is loaded.
     */
    @Volatile var phase: String = ""
        set(value) {
            val wasIdle = field.isEmpty()
            field = value
            if (wasIdle && value.isNotEmpty()) synchronized(lock) { lock.notifyAll() }
        }

    private fun read(context: Context, name: String) = runCatching { File(context.filesDir, name).readText() }.getOrDefault("")

    private fun breadcrumb(context: Context) = (read(context, "breadcrumb.txt") + "\n" + read(context, MEM)).trim()

    /** What the AI was doing, and the last closing: still there after the card in the chat was dismissed. */
    fun trail(context: Context): String {
        val last = read(context, LAST)
        return breadcrumb(context) + if (last.isEmpty()) "" else "\n\nÚltimo fechamento:\n$last"
    }

    private val lock = Object()
    private var sampler: Sampler? = null // guarded by lock
    private var installedAt = 0L

    /** True while the sampling thread exists (tests check that it ends). */
    internal val samplerAlive get() = synchronized(lock) { sampler?.isAlive == true }

    /**
     * The app is on screen ([on]) or no longer. Memory and heat are sampled once a second while an AI is loaded and
     * the app is visible: a kill (SIGKILL) gives no stack trace, so the last sample is what shows what led to it.
     * Leaving the screen writes one last sample and ends the thread, so a parked phone does not wake for it.
     */
    fun onScreen(context: Context, on: Boolean) {
        synchronized(lock) {
            if (on) {
                if (sampler?.isAlive == true && sampler?.leaving == false) return
                sampler = Sampler(context.applicationContext).apply { start() }
            } else {
                sampler?.leaving = true
                lock.notifyAll()
            }
        }
    }

    private class Sampler(context: Context) : Thread("mem-sampler") {
        @Volatile var leaving = false
        private val pm = context.getSystemService(android.os.PowerManager::class.java)
        private val file = File(context.filesDir, MEM)

        init { isDaemon = true; priority = MIN_PRIORITY }

        override fun run() {
            try {
                while (true) {
                    synchronized(lock) { while (!leaving && phase.isEmpty()) lock.wait() }
                    if (phase.isNotEmpty()) sample()
                    if (leaving) return
                    synchronized(lock) { if (!leaving) lock.wait(1000) }
                }
            } catch (_: InterruptedException) {
            } finally {
                synchronized(lock) { if (sampler === this) sampler = null }
            }
        }

        private fun sample() = runCatching {
            val status = File("/proc/self/status").readLines()
            fun kb(key: String) = status.firstOrNull { it.startsWith(key) }
                ?.filter { it.isDigit() }?.toLongOrNull()?.div(1024) ?: -1
            val avail = File("/proc/meminfo").useLines { l -> l.firstOrNull { it.startsWith("MemAvailable") } }
                ?.filter { it.isDigit() }?.toLongOrNull()?.div(1024) ?: -1
            val heat = if (Build.VERSION.SDK_INT >= 29) pm.currentThermalStatus else -1
            file.writeText(
                "Memória (último segundo): fase=$phase · RSS ${kb("VmRSS")} MB (pico ${kb("VmHWM")} MB, " +
                    "anon ${kb("RssAnon")} MB) · livre no sistema $avail MB · térmico $heat · " +
                    "app aberto há ${(System.currentTimeMillis() - installedAt) / 1000}s" +
                    if (leaving) " · saiu da tela" else ""
            )
        }
    }

    fun install(context: Context) {
        dir = context.filesDir
        installedAt = System.currentTimeMillis()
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

    /** What the app does about a closing: turn on Lite mode, turn on the safe CPU build, or nothing. */
    enum class Fix { LITE_MODE, SAFE_CPU, NONE }

    /** [message] is for the person, in plain words. [report] is the whole technical text, for copying. */
    class Notice(val message: String, val fix: Fix, val report: String)

    /**
     * Turns a report into what the person reads and what the app does about it. The rule is the same as always:
     * a memory kill with an AI loaded turns on Lite mode; a native crash turns on the safe CPU build.
     * A closing with no clear cause (signal 9 without a reason) changes nothing: the report is the only clue.
     */
    fun explain(report: String, liteOn: Boolean, safeCpuOn: Boolean): Notice {
        val usingModel = "Último:" in report
        val memory = "memória" in report.substringBefore('\n')
        val native = report.startsWith("Crash no código nativo")
        val fix = when {
            usingModel && memory && !liteOn -> Fix.LITE_MODE
            native && !safeCpuOn -> Fix.SAFE_CPU
            else -> Fix.NONE
        }
        val message = when {
            fix == Fix.LITE_MODE ->
                "A memória do celular acabou enquanto a IA respondia. Liguei o Modo leve, que usa menos memória. " +
                    "Você pode desligar em Ajustes."
            fix == Fix.SAFE_CPU ->
                "A IA parou de funcionar de repente. Liguei o Modo seguro, que pode deixar as respostas mais lentas. " +
                    "Para desligar, ative o Modo avançado em Ajustes."
            memory ->
                "O Android fechou o app porque a memória do celular acabou. Feche outros apps antes de abrir a IA. " +
                    "Se acontecer de novo, escolha uma IA menor na aba IAs."
            native ->
                "A IA parou de funcionar de novo, mesmo no Modo seguro. Escolha outra IA na aba IAs. " +
                    "Se continuar, copie o relatório e envie para quem cuida do app."
            else ->
                "O app fechou sem avisar e o motivo não ficou claro. Feche outros apps e tente de novo. " +
                    "Se continuar, copie o relatório e envie para quem cuida do app."
        }
        val did = when (fix) {
            Fix.LITE_MODE -> "\n\nAção do app: ligou o Modo leve."
            Fix.SAFE_CPU -> "\n\nAção do app: ligou o Modo seguro (instruções básicas de ARM)."
            Fix.NONE -> ""
        }
        return Notice(message, fix, report + did)
    }

    /** The report of the last abnormal exit not shown yet, or null. Marks it as shown. */
    fun takePending(context: Context): String? =
        takePendingInner(context)?.also { runCatching { File(context.filesDir, LAST).writeText(it) } }
            .also { runCatching { File(context.filesDir, MEM).delete() } }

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
        val report = "$why\n${last.description.orEmpty()}\n$mem\nsinal/status: ${last.status} · ${where} (importance ${last.importance}) · há ${ago}s\n${device()}\n${breadcrumb(context)}"
        // Android ends apps that are out of sight all the time, to free memory. That is not a problem to tell anyone
        // about, nor a reason to change a setting: it only stays in the technical report.
        val ended = last.reason == ApplicationExitInfo.REASON_LOW_MEMORY || last.reason == ApplicationExitInfo.REASON_SIGNALED && last.status == 9
        if (ended && last.importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED) {
            runCatching { File(context.filesDir, LAST).writeText(report) }
            return null
        }
        return report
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
