package app.localllm.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.FileObserver
import android.util.Log
import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalView
import kotlinx.coroutines.*
import java.io.File
import java.lang.ref.WeakReference

/**
 * One shell per model, kept alive while the app runs. Each shell starts in the
 * model's own folder with its own HOME, history, temp dir and variables.
 */
class TerminalManager(
    private val context: Context,
    private val commands: TerminalCommands,
) : TerminalSessionClient {

    private val sessions = HashMap<String, TerminalSession>()
    private val observers = HashMap<String, FileObserver>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var view: WeakReference<TerminalView>? = null

    fun attach(v: TerminalView?) { view = v?.let { WeakReference(it) } }

    fun session(modelId: String, modelName: String, modelDir: File, modelFile: File?): TerminalSession =
        sessions[modelId]?.takeIf { it.isRunning } ?: create(modelId, modelName, modelDir, modelFile).also {
            sessions[modelId] = it
        }

    private fun create(id: String, name: String, home: File, file: File?): TerminalSession {
        home.mkdirs()
        val ipc = File(home, ".ipc").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val tmp = File(home, "tmp").apply { mkdirs() }
        val rc = File(home, ".mkshrc").apply { writeText(ShellRc.script(name.replace("\"", ""))) }
        watch(id, ipc)
        val env = arrayOf(
            "HOME=${home.absolutePath}",
            "ENV=${rc.absolutePath}",
            "TMPDIR=${tmp.absolutePath}",
            "HISTFILE=${File(home, ".history").absolutePath}",
            "PATH=/system/bin:/system/xbin",
            "TERM=xterm-256color",
            "LANG=en_US.UTF-8",
            "MODEL_ID=$id",
            "MODEL_DIR=${home.absolutePath}",
            "MODEL_FILE=${file?.absolutePath.orEmpty()}",
            "IPC=${ipc.absolutePath}",
            "ANDROID_DATA=/data",
            "ANDROID_ROOT=/system",
        )
        return TerminalSession("/system/bin/sh", home.absolutePath, arrayOf("-sh", "-i"), env, 2000, this)
    }

    private fun watch(id: String, ipc: File) {
        observers[id]?.stopWatching()
        @Suppress("DEPRECATION")
        val obs = object : FileObserver(ipc.absolutePath, MOVED_TO or CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                if (path == null || !path.endsWith(".req")) return
                val req = File(ipc, path)
                val out = File(ipc, path.removeSuffix(".req") + ".out")
                val text = runCatching { req.readText() }.getOrNull() ?: return
                req.delete()
                val request = IpcRequest.parse(text) ?: return
                scope.launch {
                    runCatching {
                        // Opening a FIFO for writing blocks until the shell's `cat` reads it.
                        out.outputStream().bufferedWriter().use { w ->
                            commands.handle(id, request) { line ->
                                w.write(line); w.flush()
                            }
                        }
                    }.onFailure { Log.w("Terminal", "IPC $id: ${it.message}") }
                }
            }
        }
        obs.startWatching()
        observers[id] = obs
    }

    fun close(modelId: String) {
        sessions.remove(modelId)?.finishIfRunning()
        observers.remove(modelId)?.stopWatching()
    }

    /** Applies the app theme to every terminal. */
    fun applyColors(bg: Int, fg: Int, cursor: Int) {
        val d = TerminalColors.COLOR_SCHEME.mDefaultColors
        d[TextStyle.COLOR_INDEX_BACKGROUND] = bg
        d[TextStyle.COLOR_INDEX_FOREGROUND] = fg
        d[TextStyle.COLOR_INDEX_CURSOR] = cursor
        sessions.values.forEach { s ->
            s.emulator?.mColors?.mCurrentColors?.let {
                it[TextStyle.COLOR_INDEX_BACKGROUND] = bg
                it[TextStyle.COLOR_INDEX_FOREGROUND] = fg
                it[TextStyle.COLOR_INDEX_CURSOR] = cursor
            }
        }
        view?.get()?.onScreenUpdated()
    }

    // TerminalSessionClient
    override fun onTextChanged(changedSession: TerminalSession) {
        view?.get()?.takeIf { it.currentSession === changedSession }?.onScreenUpdated()
    }
    override fun onTitleChanged(changedSession: TerminalSession) {}
    override fun onSessionFinished(finishedSession: TerminalSession) {
        sessions.entries.removeAll { it.value === finishedSession }
    }
    override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("terminal", text))
    }
    override fun onPasteTextFromClipboard(session: TerminalSession?) {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
        val text = clip.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        session?.emulator?.paste(text)
    }
    override fun onBell(session: TerminalSession) {}
    override fun onColorsChanged(session: TerminalSession) {}
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun getTerminalCursorStyle(): Int? = null
    override fun logError(tag: String?, message: String?) { Log.e(tag, message.orEmpty()) }
    override fun logWarn(tag: String?, message: String?) { Log.w(tag, message.orEmpty()) }
    override fun logInfo(tag: String?, message: String?) {}
    override fun logDebug(tag: String?, message: String?) {}
    override fun logVerbose(tag: String?, message: String?) {}
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) { Log.e(tag, message, e) }
    override fun logStackTrace(tag: String?, e: Exception?) { Log.e(tag, "error", e) }
}
