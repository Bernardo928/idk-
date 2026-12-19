package app.localllm.ui.screens

import android.graphics.Typeface
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.res.ResourcesCompat
import app.localllm.R
import app.localllm.ui.components.glass
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.LocalLlmApp
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

@Composable
fun TerminalScreen(app: LocalLlmApp, initialModelId: String?) {
    val p = LocalPalette.current
    val installed by app.models.installed.collectAsStateWithLifecycle()
    // Every catalog model gets a terminal, installed or not, so "pull" works from there too.
    val choices = remember(installed) {
        (installed.map { it.id to it.spec.name } + app.models.catalog.models.map { it.id to it.name }).distinctBy { it.first }
    }
    var modelId by rememberSaveable { mutableStateOf(initialModelId?.takeIf { it.isNotEmpty() } ?: choices.firstOrNull()?.first) }
    LaunchedEffect(initialModelId) { if (!initialModelId.isNullOrEmpty()) modelId = initialModelId }
    val ctrl = remember { mutableStateOf(false) }

    LaunchedEffect(p) { app.terminals.applyColors(p.terminalBg.toArgb(), p.terminalFg.toArgb(), p.accent.toArgb()) }

    Column(Modifier.fillMaxSize()) {
        // Model selector: one isolated shell per model.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Dim.l, vertical = Dim.s),
            horizontalArrangement = Arrangement.spacedBy(Dim.s),
        ) {
            choices.forEach { (id, name) ->
                val sel = id == modelId
                Text(
                    name, style = Type.subhead.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (sel) p.label else p.label2,
                    modifier = Modifier.clip(CircleShape).background(if (sel) p.fillActive else p.fill)
                        .border(1.dp, if (sel) p.borderTop else Color.Transparent, CircleShape)
                        .clickable(role = Role.Tab) { modelId = id }
                        .heightIn(min = 40.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        val id = modelId
        if (id == null) {
            Text("Nenhum modelo.", color = p.label2, modifier = Modifier.padding(Dim.l))
            return@Column
        }
        val model = installed.firstOrNull { it.id == id }
        val name = model?.spec?.name ?: choices.firstOrNull { it.first == id }?.second ?: id
        val session = remember(id) {
            app.terminals.session(id, name, app.models.dirOf(id), model?.let { app.models.ggufOf(it) })
        }

        val context = LocalContext.current
        val fontPx = with(LocalDensity.current) { 13.sp.toPx().toInt() }
        val mono = remember(context) { ResourcesCompat.getFont(context, R.font.jetbrains_mono_regular) ?: Typeface.MONOSPACE }
        // The shell sits in a rounded glass panel, like Hellius' terminal card.
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = Dim.l)
                .glass(p, RoundedCornerShape(Dim.radiusM)).background(p.terminalBg).padding(Dim.s),
            factory = { ctx ->
                TerminalView(ctx, null).apply {
                    setTextSize(fontPx)
                    setTypeface(mono)
                    isFocusable = true
                    isFocusableInTouchMode = true
                    setTerminalViewClient(ViewClient(this, ctrl))
                    keepScreenOn = false
                }
            },
            update = { v ->
                app.terminals.attach(v)
                if (v.currentSession !== session) v.attachSession(session)
                v.setBackgroundColor(p.terminalBg.toArgb())
            },
            onRelease = { app.terminals.attach(null) },
        )

        ExtraKeys(ctrl) { bytes -> session.write(bytes, 0, bytes.size) }
    }
}

/** Keys missing on phone keyboards. */
@Composable
private fun ExtraKeys(ctrl: MutableState<Boolean>, send: (ByteArray) -> Unit) {
    val p = LocalPalette.current
    val keys = listOf(
        "ESC" to "\u001b", "TAB" to "\t", "CTRL" to "", "↑" to "\u001b[A", "↓" to "\u001b[B",
        "←" to "\u001b[D", "→" to "\u001b[C", "/" to "/", "-" to "-", "|" to "|",
    )
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Dim.l, vertical = Dim.s),
        horizontalArrangement = Arrangement.spacedBy(Dim.xs),
    ) {
        keys.forEach { (label, seq) ->
            val active = label == "CTRL" && ctrl.value
            Box(
                Modifier.heightIn(min = 40.dp).widthIn(min = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) p.accentFill else p.fill)
                    .border(1.dp, p.separator, RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) {
                        if (label == "CTRL") ctrl.value = !ctrl.value else send(seq.toByteArray())
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = if (active) Color.White else p.label, style = Type.mono.copy(fontSize = 14.sp))
            }
        }
    }
}

private class ViewClient(private val view: TerminalView, private val ctrl: MutableState<Boolean>) : TerminalViewClient {
    override fun onScale(scale: Float): Float = scale
    override fun onSingleTapUp(e: MotionEvent) {
        view.requestFocus()
        view.context.getSystemService(InputMethodManager::class.java)
            .showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }
    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) {}
    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false
    override fun onLongPress(event: MotionEvent): Boolean = false
    override fun readControlKey(): Boolean = ctrl.value
    override fun readAltKey() = false
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
        if (ctrl.value) ctrl.value = false // CTRL is one-shot, like a sticky modifier
        return false
    }
    override fun onEmulatorSet() { view.onScreenUpdated() }
    override fun logError(tag: String?, message: String?) {}
    override fun logWarn(tag: String?, message: String?) {}
    override fun logInfo(tag: String?, message: String?) {}
    override fun logDebug(tag: String?, message: String?) {}
    override fun logVerbose(tag: String?, message: String?) {}
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
    override fun logStackTrace(tag: String?, e: Exception?) {}
}
