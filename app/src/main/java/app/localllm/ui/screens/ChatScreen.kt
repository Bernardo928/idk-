package app.localllm.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.LocalBottomBar
import app.localllm.chat.ChatMessage
import app.localllm.chat.ChatPhase
import app.localllm.chat.ChatViewModel
import app.localllm.chat.Speaker
import app.localllm.chat.Thinking
import app.localllm.cloud.CloudTarget
import app.localllm.models.ModelsViewModel
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/** Test seam: names each part of the chat when it is composed, to prove what a growing reply redraws. */
internal var composeProbe: ((String) -> Unit)? = null

internal val SUGGESTIONS = listOf(
    "Escreva uma mensagem de aniversário para minha mãe",
    "Explique como funciona a poupança, sem termos difíceis",
    "Sugira um jantar fácil com arroz, ovo e tomate",
    "Ajude a escrever um e-mail pedindo folga no trabalho",
)

/** Offered for a text that came from another app. The words are also what the AI reads before the text. */
internal val TEXT_TASKS = listOf(
    "Resuma este texto",
    "Explique este texto com palavras simples",
    "Corrija o português deste texto",
    "Escreva uma resposta para esta mensagem",
)

private const val DISCLAIMER = "A IA pode errar. Confira o que for importante."

@Composable
fun ChatScreen(vm: ChatViewModel, models: ModelsViewModel, openModels: () -> Unit) {
    composeProbe?.invoke("ChatScreen")
    val active by vm.activeModel.collectAsStateWithLifecycle()
    val cloud by vm.activeCloud.collectAsStateWithLifecycle()
    val generating by vm.generating
    // The screen stays on while the AI writes: a long answer can take minutes.
    val view = LocalView.current
    DisposableEffect(generating) {
        view.keepScreenOn = generating
        onDispose { view.keepScreenOn = false }
    }

    Column(Modifier.fillMaxSize()) {
        val title = cloud?.provider?.label ?: active?.spec?.name
        if (title == null) {
            Welcome(models, openModels)
        } else {
            ChatHeader(vm, title, if (cloud != null) "na nuvem" else "no celular", openModels)
            ChatBody(vm, cloud)
        }
    }
}

@Composable
private fun ChatHeader(vm: ChatViewModel, title: String, where: String, openModels: () -> Unit) {
    composeProbe?.invoke("Header")
    val p = LocalPalette.current
    val sheets = LocalSheets.current
    val listAnchor = rememberAnchor()
    val titleAnchor = rememberAnchor()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = Dim.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIconButton(
            Icons.Rounded.History, "Conversas",
            { sheets.open(listAnchor.rect) { close -> ConversationsSheet(vm, close) } },
            Modifier.anchor(listAnchor),
        )
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            Column(
                Modifier.anchor(titleAnchor).clip(RoundedCornerShape(Dim.radiusS))
                    .springClick(pressedScale = 0.96f) { sheets.open(titleAnchor.rect) { close -> ModelPicker(vm, close, openModels) } }
                    .semantics(mergeDescendants = true) { role = Role.Button }
                    .heightIn(min = Dim.touch).padding(horizontal = Dim.m, vertical = Dim.xs),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(title, style = Type.headline, color = p.label, textAlign = TextAlign.Center, maxLines = 2)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(where, style = Type.caption, color = p.label2)
                    Icon(Icons.Rounded.ExpandMore, "Escolher outra IA", tint = p.label2, modifier = Modifier.size(16.dp))
                }
            }
        }
        // A new conversation only makes sense once this one has something in it.
        if (vm.messages.isNotEmpty()) GlassIconButton(Icons.Rounded.EditNote, "Nova conversa", vm::newChat)
        else Spacer(Modifier.size(Dim.touch))
    }
}

@Composable
private fun ChatBody(vm: ChatViewModel, cloud: CloudTarget?) {
    composeProbe?.invoke("ChatBody")
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var follow by remember { mutableStateOf(true) }
    // The footer is the last item: asking for a far offset past it lands at the very end.
    val toEnd = remember(listState) { { listState.requestScrollToItem(vm.messages.size, Int.MAX_VALUE / 2) } }
    // The person stopped scrolling: follow the end of the answer only if they are looking at it.
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.drop(1).filter { !it }.collect { follow = !listState.canScrollForward }
    }
    LaunchedEffect(vm.messages.size) { follow = true; toEnd() }
    val grow = remember(listState) { { if (follow) toEnd() } }

    Box(Modifier.fillMaxSize()) {
        if (vm.messages.isEmpty()) {
            if (vm.received.value) ReceivedText(cloud) { ask -> val t = vm.draft.value; vm.draft.value = ""; vm.send("$ask:\n\n$t") }
            else EmptyChat(cloud) { vm.send(it) }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Dim.l, end = Dim.l, top = Dim.s, bottom = Dim.m + LocalBottomBar.current),
                verticalArrangement = Arrangement.spacedBy(Dim.m),
            ) {
                items(vm.messages, key = { it.id }, contentType = { it.role }) { m -> MessageItem(vm, m, grow) }
                item(key = "footer") { ChatFooter(vm) }
            }
            if (!follow) {
                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = LocalBottomBar.current + Dim.s)) {
                    ToEndButton { follow = true; scope.launch { listState.scrollToItem(vm.messages.size, Int.MAX_VALUE / 2) } }
                }
            }
        }
    }
}

@Composable
private fun ToEndButton(onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.liquidGlass(CircleShape).springClick(pressedScale = 0.94f, onClick = onClick)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .heightIn(min = Dim.touch).padding(horizontal = Dim.l),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.ArrowDownward, null, tint = p.label, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(Dim.xs))
        Text("Ir para o fim", style = Type.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
    }
}

@Composable
private fun EmptyChat(cloud: CloudTarget?, send: (String) -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = Dim.xl, end = Dim.xl, top = Dim.l, bottom = Dim.l + LocalBottomBar.current),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(if (cloud != null) Icons.Rounded.Cloud else Icons.Rounded.AutoAwesome, null, tint = p.label, modifier = Modifier.size(36.dp))
        Spacer(Modifier.height(Dim.m))
        Text(
            if (cloud != null) "Conversando na nuvem" else "Pergunte o que quiser",
            Modifier.semantics { heading() }, style = Type.title3, color = p.label, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dim.xs))
        Text(
            if (cloud != null) "As mensagens saem do celular e vão para ${cloud.provider.label}. Escolha uma pergunta ou escreva a sua."
            else "Tudo fica no seu celular e funciona sem internet. Escolha uma pergunta ou escreva a sua.",
            style = Type.subhead, color = p.label2, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dim.l))
        Column(verticalArrangement = Arrangement.spacedBy(Dim.s)) {
            SUGGESTIONS.forEach { SuggestionChip(it, { send(it) }, Modifier.fillMaxWidth()) }
        }
    }
}

/** Text arrived from another app: says so and offers the usual things to do with it. */
@Composable
private fun ReceivedText(cloud: CloudTarget?, ask: (String) -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = Dim.xl, end = Dim.xl, top = Dim.l, bottom = Dim.l + LocalBottomBar.current),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "O que a IA faz com este texto?", Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
            style = Type.title3, color = p.label, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dim.xs))
        Text(
            "Ele está no campo aqui embaixo. Nada foi enviado ainda." +
                (cloud?.let { " Ao enviar, ele sai do celular e vai para ${it.provider.label}." } ?: ""),
            style = Type.subhead, color = p.label2, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dim.l))
        Column(verticalArrangement = Arrangement.spacedBy(Dim.s)) {
            TEXT_TASKS.forEach { SuggestionChip(it, { ask(it) }, Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun MessageItem(vm: ChatViewModel, m: ChatMessage, onGrow: () -> Unit) {
    val isLast = m === vm.messages.lastOrNull()
    // Only the last message subscribes to the start and end of a reply.
    val streaming = isLast && vm.generating.value
    if (m.role == "user") Column(Modifier.fillMaxWidth()) {
        UserBubble(m)
        // Under the question itself, so it is clear what gets edited.
        if (!vm.generating.value && !vm.editing.value && m === vm.messages.lastOrNull { it.role == "user" })
            ActionButton(Icons.Rounded.Edit, "Editar", Modifier.align(Alignment.End).offset(x = Dim.s)) { vm.editLast() }
    } else Column(Modifier.fillMaxWidth()) {
        Reply(m, streaming, vm.phase, onGrow)
        if (isLast && !streaming && vm.error.value == null) ReplyActions(vm, m)
    }
}

@Composable
private fun UserBubble(m: ChatMessage) {
    composeProbe?.invoke("UserBubble")
    val p = LocalPalette.current
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        SelectionContainer {
            Text(
                m.text.value, style = Type.body, color = p.label,
                modifier = Modifier.semantics { contentDescription = "Você: ${m.text.value}" }.widthIn(max = 300.dp).clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                    .background(p.userBubble).padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

private fun ChatPhase.label() = when (this) {
    ChatPhase.Idle -> ""
    ChatPhase.Opening -> "Abrindo a IA. Na primeira vez demora um pouco."
    is ChatPhase.Reading -> "Lendo sua mensagem"
    ChatPhase.Thinking -> "Pensando"
    ChatPhase.Writing -> "Escrevendo"
}

/** The one place that reads the text while it changes: the reasoning, the answer and the status line. */
@Composable
private fun Reply(m: ChatMessage, streaming: Boolean, phase: State<ChatPhase>, onGrow: () -> Unit) {
    composeProbe?.invoke("Reply")
    val p = LocalPalette.current
    val raw = m.text.value
    val (thinking, answer) = remember(raw) { Thinking.split(raw) }
    if (streaming) {
        val grow by rememberUpdatedState(onGrow)
        LaunchedEffect(m) { snapshotFlow { m.text.value.length }.collect { grow() } }
    }
    Column(Modifier.fillMaxWidth()) {
        // For the screen reader only: says who is talking, and lets it jump from answer to answer.
        Spacer(Modifier.fillMaxWidth().height(1.dp).semantics { contentDescription = "Resposta da IA"; heading() })
        if (thinking.isNotEmpty()) ThinkingBlock(thinking, working = streaming && answer.isEmpty())
        if (answer.isNotEmpty()) SelectionContainer { MarkdownText(answer, Modifier.fillMaxWidth().padding(horizontal = Dim.xs)) }
        // While only the reasoning shows, its own title already says "Pensando".
        if (streaming && !(thinking.isNotEmpty() && answer.isEmpty())) {
            Row(Modifier.padding(start = Dim.xs, top = Dim.xs)) {
                Text(phase.value.label(), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Type.footnote, color = p.label2)
                // Outside the live region: a screen reader must not repeat every step of the count.
                val read = (phase.value as? ChatPhase.Reading)?.percent ?: 0
                if (read > 0) Text(" · $read%", style = Type.footnote, color = p.label2)
            }
        }
    }
}

/** Reasoning, closed until the person opens it. */
@Composable
private fun ThinkingBlock(text: String, working: Boolean) {
    val p = LocalPalette.current
    Box(Modifier.fillMaxWidth().padding(bottom = Dim.s).clip(RoundedCornerShape(Dim.radiusS)).background(p.fill)) {
        // The growing count shows that it is working, not stuck.
        val soFar = if (working) "${text.count { it == ' ' } + 1} palavras até agora" else null
        Expandable(if (working) "Pensando" else "Como a IA pensou", subtitle = soFar) {
            Text(text, Modifier.padding(start = Dim.l, end = Dim.l, bottom = Dim.m), style = Type.footnote, color = p.label2)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReplyActions(vm: ChatViewModel, m: ChatMessage) {
    composeProbe?.invoke("Actions")
    val p = LocalPalette.current
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    val canCopy = Thinking.answer(m.text.value).isNotBlank()
    val cut = m.cut.value
    val speed = vm.speed.value
    val reading = vm.speaker.speaking.value == m.id
    val voiceProblem = vm.speaker.problem.value
    Column(Modifier.fillMaxWidth()) {
        // Moved left by the padding of the button, so the icon lines up with the answer.
        FlowRow(Modifier.offset(x = -Dim.s), horizontalArrangement = Arrangement.spacedBy(Dim.xs)) {
            if (canCopy) {
                if (reading) ActionButton(Icons.Rounded.Stop, "Parar de ler") { vm.speaker.stop() }
                else ActionButton(Icons.AutoMirrored.Rounded.VolumeUp, "Ouvir") {
                    vm.speaker.speak(m.id, Markdown.spoken(Thinking.answer(m.text.value)))
                }
            }
            if (canCopy) ActionButton(Icons.Rounded.ContentCopy, if (copied) "Copiado" else "Copiar", live = true) {
                // Only the answer: the reasoning stays out of the clipboard.
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("resposta", Markdown.plain(Thinking.answer(m.text.value))))) }
                copied = true
            }
            if (canCopy) ActionButton(Icons.Rounded.Share, "Compartilhar") { share(context, Markdown.plain(Thinking.answer(m.text.value))) }
            ActionButton(Icons.Rounded.Refresh, "Refazer") { vm.retry() }
            if (cut) ActionButton(Icons.Rounded.PlayArrow, "Continuar") { vm.continueReply() }
        }
        voiceProblem?.let {
            Text(
                it, Modifier.padding(start = Dim.xs).semantics { liveRegion = LiveRegionMode.Polite },
                style = Type.footnote, color = p.label2,
            )
            if (it == Speaker.NO_VOICE) LinkButton("Instalar uma voz", { openVoiceSettings(context) })
        }
        if (cut) Text("A resposta parou antes do fim.", Modifier.padding(start = Dim.xs), style = Type.caption, color = p.label2)
        if (speed != null) Text(speed, Modifier.padding(start = Dim.xs), style = Type.caption, color = p.label2)
    }
}

@Composable
private fun ActionButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, live: Boolean = false, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        modifier.heightIn(min = Dim.touch).clip(CircleShape).springClick(pressedScale = 0.94f, onClick = onClick)
            .semantics(mergeDescendants = true) { role = Role.Button; if (live) liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = Dim.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = p.label2, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(Dim.xs))
        Text(label, style = Type.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
    }
}

/** The voice page of the system has no public name on every phone: the settings are the way out. */
private fun openVoiceSettings(context: Context) {
    for (action in listOf("com.android.settings.TTS_SETTINGS", Settings.ACTION_SETTINGS))
        if (runCatching { context.startActivity(Intent(action)) }.isSuccess) return
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null))
}

@Composable
private fun ChatFooter(vm: ChatViewModel) {
    val err = vm.error.value ?: return
    Notice(
        Icons.Rounded.ErrorOutline, "Não consegui responder", err,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) { TintedButton("Refazer", vm::retry, Modifier.padding(top = Dim.s)) }
}

/** The message field: a liquid-glass capsule floating over the conversation, above the tab bar. */
@Composable
fun ChatComposer(vm: ChatViewModel) {
    val p = LocalPalette.current
    val generating by vm.generating
    var text by vm.draft
    val sendSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(28.dp)
    // Text put here by the app (a question to edit, a text from another app) starts with the cursor at its end.
    var typed by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (typed.text != text) typed = TextFieldValue(text, TextRange(text.length))
    val editing by vm.editing
    val focus = remember { FocusRequester() }
    LaunchedEffect(editing) { if (editing) focus.requestFocus() }
    BackHandler(enabled = editing) { vm.cancelEdit() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = Dim.s)) {
        if (editing) Row(
            Modifier.padding(bottom = Dim.xs).liquidGlass(RoundedCornerShape(24.dp)).padding(start = Dim.l, end = Dim.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "A resposta antiga será trocada", Modifier.weight(1f, fill = false).padding(vertical = Dim.s).semantics { liveRegion = LiveRegionMode.Polite },
                style = Type.footnote, color = p.label,
            )
            LinkButton("Cancelar", vm::cancelEdit)
        }
        Row(
            Modifier.fillMaxWidth().liquidGlass(shape).border(1.dp, p.controlEdge, shape).padding(end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            BasicTextField(
                value = typed, onValueChange = { typed = it; text = it.text },
                textStyle = Type.body.copy(color = p.label),
                cursorBrush = SolidColor(p.accent),
                // Enter breaks the line; the field grows up to six lines and then scrolls.
                maxLines = 6,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.weight(1f).focusRequester(focus)
                    .onFocusChanged { if (it.isFocused) vm.warmUp() }
                    .semantics { if (text.isEmpty()) contentDescription = "Escreva sua pergunta" },
                // The whole capsule takes the tap, not only the line of text.
                decorationBox = { field ->
                    Box(Modifier.fillMaxWidth().heightIn(min = Dim.touch).padding(start = Dim.l, top = 13.dp, bottom = 13.dp), contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) Text("Escreva sua pergunta", Modifier.clearAndSetSemantics {}, style = Type.body, color = p.label2)
                        field()
                    }
                },
            )
            Spacer(Modifier.width(Dim.xs))
            val canSend = text.isNotBlank()
            Box(
                Modifier.size(Dim.touch).slingshot(sendSource, 0.8f).clip(CircleShape)
                    .background(if (generating || canSend) p.accentFill else p.fill)
                    .clickable(sendSource, indication = null, enabled = generating || canSend, role = Role.Button) {
                        if (generating) vm.stop() else { val t = text; text = ""; vm.send(t) }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (generating) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward,
                    contentDescription = if (generating) "Parar" else "Enviar",
                    tint = if (generating || canSend) p.onAccent else p.label3,
                )
            }
        }
        Text(
            DISCLAIMER, Modifier.fillMaxWidth().padding(top = Dim.xs),
            style = Type.caption, color = p.label2, textAlign = TextAlign.Center,
        )
    }
}
