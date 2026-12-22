package app.localllm.ui.screens

import android.graphics.Typeface
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Terminal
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.LocalLlmApp
import app.localllm.R
import app.localllm.ui.components.LinkButton
import app.localllm.ui.components.Notice
import app.localllm.ui.components.glass
import app.localllm.ui.components.slingshot
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

/** One terminal per AI. [installed] is false for catalog AIs not on the phone yet (they can still download from here). */
internal data class TermTab(val id: String, val name: String, val installed: Boolean)

/** A key phone keyboards lack. [spoken] is what a screen reader says; [seq] is what the shell receives. */
internal class ExtraKey(val label: String, val spoken: String, val seq: String)

internal val EXTRA_KEYS = listOf(
    ExtraKey("Esc", "Esc", "\u001b"), ExtraKey("Tab", "Tab", "\t"), ExtraKey("Ctrl", "Control", ""),
    ExtraKey("↑", "Seta para cima", "\u001b[A"), ExtraKey("↓", "Seta para baixo", "\u001b[B"),
    ExtraKey("←", "Seta para a esquerda", "\u001b[D"), ExtraKey("→", "Seta para a direita", "\u001b[C"),
    ExtraKey("/", "Barra", "/"), ExtraKey("-", "Hífen", "-"), ExtraKey("|", "Barra vertical", "|"),
)

private const val PREFS = "terminal"
private const val INTRO_SEEN = "intro_seen"

@Composable
fun TerminalScreen(app: LocalLlmApp, initialModelId: String?) {
    val p = LocalPalette.current
    val installed by app.models.installed.collectAsStateWithLifecycle()
    // Every catalog AI gets a terminal, installed or not, so "pull" works from there too. Installed ones first.
    val tabs = remember(installed) {
        (installed.map { TermTab(it.id, it.spec.name, true) } + app.models.catalog.models.map { TermTab(it.id, it.name, false) })
            .distinctBy { it.id }
    }
    var modelId by rememberSaveable { mutableStateOf(initialModelId?.takeIf { it.isNotEmpty() } ?: tabs.firstOrNull()?.id) }
    LaunchedEffect(initialModelId) { if (!initialModelId.isNullOrEmpty()) modelId = initialModelId }
    var ctrl by remember { mutableStateOf(false) }
    val prefs = remember { app.getSharedPreferences(PREFS, 0) }
    var intro by remember { mutableStateOf(!prefs.getBoolean(INTRO_SEEN, false)) }

    LaunchedEffect(p) { app.terminals.applyColors(p.terminalBg.toArgb(), p.terminalFg.toArgb(), p.accent.toArgb()) }

    val id = modelId
    val model = installed.firstOrNull { it.id == id }
    val name = tabs.firstOrNull { it.id == id }?.name ?: id
    val session = remember(id) {
        id?.let { app.terminals.session(it, name ?: it, app.models.dirOf(it), model?.let { m -> app.models.ggufOf(m) }) }
    }
    val context = LocalContext.current
    val fontPx = with(LocalDensity.current) { 13.sp.toPx().toInt() }
    val mono = remember(context) { ResourcesCompat.getFont(context, R.font.jetbrains_mono_regular) ?: Typeface.MONOSPACE }

    TerminalLayout(
        tabs, id, { modelId = it }, intro,
        { intro = false; prefs.edit().putBoolean(INTRO_SEEN, true).apply() },
        ctrl, { ctrl = !ctrl }, { seq -> seq.toByteArray().let { session?.write(it, 0, it.size) } },
    ) { modifier ->
        AndroidView(
            modifier = modifier.glass(p, RoundedCornerShape(Dim.radiusM)).background(p.terminalBg).padding(Dim.s),
            factory = { ctx ->
                TerminalView(ctx, null).apply {
                    setTextSize(fontPx)
                    setTypeface(mono)
                    isFocusable = true
                    isFocusableInTouchMode = true
                    setTerminalViewClient(ViewClient(this, { ctrl }) { ctrl = false })
                    keepScreenOn = false
                }
            },
            update = { v ->
                app.terminals.attach(v)
                v.contentDescription = "Terminal da IA $name. Toque para escrever."
                if (session != null && v.currentSession !== session) v.attachSession(session)
                v.setBackgroundColor(p.terminalBg.toArgb())
            },
            onRelease = { app.terminals.attach(null) },
        )
    }
}

/** The screen without the shell itself: the shell view comes in as [pane], so the layout can be shown and tested alone. */
@Composable
internal fun TerminalLayout(
    tabs: List<TermTab>,
    selected: String?,
    onSelect: (String) -> Unit,
    intro: Boolean,
    onDismissIntro: () -> Unit,
    ctrl: Boolean,
    onCtrl: () -> Unit,
    onKey: (String) -> Unit,
    pane: @Composable (Modifier) -> Unit,
) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize()) {
        Text(
            "Terminal", style = Type.title2, color = p.label,
            modifier = Modifier.padding(start = Dim.xl, end = Dim.l, top = Dim.l).semantics { heading() },
        )
        if (tabs.isEmpty() || selected == null) {
            Text(
                "Nenhuma IA ainda. Instale uma na aba IAs e volte aqui.", style = Type.body, color = p.label2,
                modifier = Modifier.padding(Dim.xl),
            )
            return@Column
        }
        TabStrip(tabs, selected, onSelect)
        if (intro) Notice(
            Icons.Rounded.Terminal, "O que é o terminal?",
            "É um jeito de controlar esta IA escrevendo comandos; digite help para ver quais existem.",
            Modifier.padding(horizontal = Dim.l).padding(bottom = Dim.s),
        ) { LinkButton("Entendi", onDismissIntro) }
        pane(Modifier.weight(1f).fillMaxWidth().padding(horizontal = Dim.l))
        ExtraKeys(ctrl, onCtrl, onKey)
    }
}

/** One tab per AI: the terminal of each is separate. */
@Composable
private fun TabStrip(tabs: List<TermTab>, selected: String, onSelect: (String) -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Dim.l, vertical = Dim.s),
        horizontalArrangement = Arrangement.spacedBy(Dim.s),
    ) {
        tabs.forEach { t ->
            val sel = t.id == selected
            val spoken = "Terminal da IA ${t.name}" + if (t.installed) "" else ", ainda não instalada"
            Box(
                Modifier.heightIn(min = Dim.touch).widthIn(min = Dim.touch).clip(CircleShape)
                    .background(if (sel) p.fillActive else p.fill)
                    .border(1.dp, if (sel) p.borderTop else Color.Transparent, CircleShape)
                    .selectable(selected = sel, role = Role.Tab) { onSelect(t.id) }
                    .semantics { contentDescription = spoken; if (sel) stateDescription = "selecionado" }
                    .padding(horizontal = Dim.l, vertical = Dim.s),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    t.name + if (t.installed) "" else " · não instalada",
                    style = Type.subhead.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (sel) p.label else p.label2,
                )
            }
        }
    }
}

@Composable
private fun ExtraKeys(ctrl: Boolean, onCtrl: () -> Unit, send: (String) -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Dim.l, vertical = Dim.s),
        horizontalArrangement = Arrangement.spacedBy(Dim.xs),
    ) {
        EXTRA_KEYS.forEach { k ->
            val isCtrl = k.label == "Ctrl"
            val active = isCtrl && ctrl
            val source = remember { MutableInteractionSource() }
            val look = Modifier.slingshot(source).heightIn(min = Dim.touch).widthIn(min = Dim.touch).clip(shape)
                .background(if (active) p.accentFill else p.fill).border(1.dp, p.separator, shape)
            Box(
                (if (isCtrl) look.toggleable(
                    value = active, interactionSource = source, indication = null, role = Role.Switch,
                    onValueChange = { onCtrl() },
                ).semantics { stateDescription = if (active) "ligado, vale para a próxima tecla" else "desligado" }
                else look.clickable(interactionSource = source, indication = null, role = Role.Button) { send(k.seq) })
                    .semantics { contentDescription = k.spoken },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    k.label, color = if (active) p.onAccent else p.label, style = Type.mono.copy(fontSize = 14.sp),
                    modifier = Modifier.padding(horizontal = Dim.s),
                )
            }
        }
    }
}

private class ViewClient(
    private val view: TerminalView,
    private val ctrlOn: () -> Boolean,
    private val onCtrlUsed: () -> Unit,
) : TerminalViewClient {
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
    override fun readControlKey(): Boolean = ctrlOn()
    override fun readAltKey() = false
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
        if (ctrlOn()) onCtrlUsed() // CTRL is one-shot, like a sticky modifier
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
