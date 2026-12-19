package app.localllm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.chat.ChatMessage
import app.localllm.chat.ChatViewModel
import app.localllm.chat.Thinking
import app.localllm.engine.EngineState
import app.localllm.ui.components.FilledButton
import app.localllm.ui.components.Portal
import app.localllm.ui.components.glass
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type

@Composable
fun ChatScreen(vm: ChatViewModel, openModels: () -> Unit) {
    val p = LocalPalette.current
    val active by vm.activeModel.collectAsStateWithLifecycle()
    val installed by vm.installed.collectAsStateWithLifecycle()
    val engine by vm.engineState.collectAsStateWithLifecycle()
    val generating by vm.generating
    val listState = rememberLazyListState()

    // Follow the newest message while it grows.
    val lastText = vm.messages.lastOrNull()?.text?.value
    LaunchedEffect(vm.messages.size, lastText?.length) {
        if (vm.messages.isNotEmpty()) listState.scrollToItem(vm.messages.lastIndex, Int.MAX_VALUE / 2)
    }

    Column(Modifier.fillMaxSize()) {
        // Top bar: model name centered (tap to switch), new chat on the right.
        Box(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Dim.s)) {
            var menu by remember { mutableStateOf(false) }
            Box(Modifier.align(Alignment.Center)) {
                Row(
                    Modifier.clip(CircleShape)
                        .clickable(enabled = installed.size > 1, role = Role.DropdownList) { menu = true }
                        .padding(horizontal = Dim.m, vertical = Dim.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StatusDot(engine, active?.id)
                    Spacer(Modifier.width(Dim.s))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            active?.spec?.name ?: "Chat", style = Type.headline, color = p.label,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp),
                        )
                        active?.let { Text(it.quant.type + " · no celular", style = Type.caption, color = p.label2) }
                    }
                    if (installed.size > 1) {
                        Spacer(Modifier.width(Dim.xs))
                        Icon(Icons.Rounded.UnfoldMore, "Trocar modelo", tint = p.label2, modifier = Modifier.size(18.dp))
                    }
                }
                DropdownMenu(
                    expanded = menu, onDismissRequest = { menu = false },
                    shape = RoundedCornerShape(Dim.radiusM), containerColor = p.cellSolid,
                ) {
                    installed.forEach { m ->
                        DropdownMenuItem(
                            text = { Text("${m.spec.name} · ${m.quant.type}", style = Type.body, color = p.label) },
                            trailingIcon = { if (m.id == active?.id) Icon(Icons.Rounded.Check, null, tint = p.accentText) },
                            onClick = { vm.selectModel(m.id); menu = false },
                        )
                    }
                }
            }
            if (vm.messages.isNotEmpty()) {
                Icon(
                    Icons.Rounded.EditNote, "Nova conversa", tint = p.accentText,
                    modifier = Modifier.align(Alignment.CenterEnd).size(Dim.touch).clip(CircleShape)
                        .clickable { vm.clear() }.padding(Dim.m),
                )
            }
        }

        if (active == null) {
            EmptyState(openModels)
            return@Column
        }

        Box(Modifier.weight(1f)) {
            if (vm.messages.isEmpty()) {
                Column(Modifier.align(Alignment.Center).padding(Dim.xxl), horizontalAlignment = Alignment.CenterHorizontally) {
                    Portal("LOCALLLM", size = 188.dp)
                    Spacer(Modifier.height(Dim.xxl))
                    Text("Tudo roda no seu celular", style = Type.title3, color = p.label, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(Dim.xs))
                    Text(
                        "Funciona sem internet. Nada do que você escreve sai do aparelho.",
                        style = Type.subhead, color = p.label2, textAlign = TextAlign.Center,
                    )
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = Dim.l, vertical = Dim.s),
                verticalArrangement = Arrangement.spacedBy(Dim.m),
            ) {
                items(vm.messages, key = { it.id }, contentType = { it.role }) { m -> Bubble(m, generating && m === vm.messages.last()) }
                item(key = "footer") {
                    val err = vm.error.value
                    val spd = vm.speed.value
                    when {
                        err != null -> Text(err, style = Type.footnote, color = p.red, modifier = Modifier.padding(Dim.s))
                        engine is EngineState.Loading -> Text("Carregando modelo na memória…", style = Type.footnote, color = p.label2, modifier = Modifier.padding(Dim.s))
                        spd != null && !generating -> Text(spd, style = Type.caption, color = p.label2, modifier = Modifier.padding(start = Dim.s))
                    }
                }
            }
        }

        InputBar(generating, onSend = vm::send, onStop = vm::stop)
        Text(
            "A IA pode errar. Confira informações importantes.",
            style = Type.caption, color = p.label3, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(bottom = Dim.xs),
        )
    }
}

@Composable
private fun StatusDot(state: EngineState, activeId: String?) {
    val p = LocalPalette.current
    val (color, desc) = when {
        state is EngineState.Ready && state.modelId == activeId -> p.green to "Modelo carregado"
        state is EngineState.Loading -> Color(0xFFFF9F0A) to "Carregando"
        state is EngineState.Error -> p.red to "Erro"
        else -> p.label2 to "Não carregado"
    }
    Box(Modifier.size(8.dp).clip(CircleShape).background(color).semantics { contentDescription = desc })
}

@Composable
private fun Bubble(m: ChatMessage, streaming: Boolean) {
    val p = LocalPalette.current
    val user = m.role == "user"
    val raw = m.text.value
    val (thinking, answer) = if (user) "" to raw else Thinking.split(raw)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
        if (thinking.isNotEmpty()) ThinkingBlock(thinking, inProgress = streaming && answer.isEmpty())
        if (answer.isNotEmpty() || (streaming && thinking.isEmpty())) {
            SelectionContainer {
                // Hellius: the user's turn sits on a soft pill, the model's answer is plain text on the page.
                Text(
                    text = answer.ifEmpty { "…" },
                    style = Type.body,
                    color = p.label,
                    modifier = if (user) Modifier
                        .widthIn(max = 300.dp)
                        .clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                        .background(p.userBubble)
                        .border(1.dp, p.borderTop, RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                    else Modifier.fillMaxWidth().padding(horizontal = Dim.xs),
                )
            }
        }
    }
}

/** Model reasoning, collapsed by default. */
@Composable
private fun ThinkingBlock(text: String, inProgress: Boolean) {
    val p = LocalPalette.current
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier.widthIn(max = 340.dp).padding(bottom = 6.dp).clip(RoundedCornerShape(12.dp)).background(p.fill)
            .clickable(role = Role.Button) { open = !open }.padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Psychology, null, tint = p.label2, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(if (inProgress) "Raciocinando…" else "Raciocínio", style = Type.footnote, color = p.label2)
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Recolher" else "Expandir", tint = p.label2, modifier = Modifier.size(16.dp))
        }
        if (open) Text(text, style = Type.footnote, color = p.label2, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun InputBar(generating: Boolean, onSend: (String) -> Unit, onStop: () -> Unit) {
    val p = LocalPalette.current
    var text by rememberSaveable { mutableStateOf("") }
    // One glass capsule holding the field and the send button (Hellius composer).
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Dim.l, vertical = Dim.s)
            .glass(p, RoundedCornerShape(26.dp)).padding(start = Dim.l, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Box(Modifier.weight(1f).heightIn(min = 40.dp).padding(vertical = 9.dp), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) Text("Pergunte qualquer coisa", style = Type.body, color = p.label3)
            BasicTextField(
                value = text, onValueChange = { text = it },
                textStyle = Type.body.copy(color = p.label),
                cursorBrush = SolidColor(p.accent),
                maxLines = 6,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Mensagem" },
            )
        }
        Spacer(Modifier.width(Dim.s))
        val canSend = text.isNotBlank()
        Box(
            Modifier.size(40.dp).clip(CircleShape)
                .background(if (generating) p.label else if (canSend) p.accentFill else p.fill)
                .clickable(enabled = generating || canSend, role = Role.Button) {
                    if (generating) onStop() else { onSend(text); text = "" }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (generating) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward,
                contentDescription = if (generating) "Parar" else "Enviar",
                tint = if (generating) p.background else if (canSend) Color.White else p.label3,
            )
        }
    }
}

@Composable
private fun EmptyState(openModels: () -> Unit) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxSize().padding(Dim.xxl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Portal("LOCALLLM")
        Spacer(Modifier.height(Dim.xxl))
        Text("Nenhum modelo instalado", style = Type.title3, color = p.label, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Dim.s))
        Text(
            "Instale um dos modelos recomendados. Eles rodam só com o processador, em celulares com 8 GB de RAM.",
            style = Type.subhead, color = p.label2, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dim.xxl))
        FilledButton("Ver modelos", openModels, Modifier.fillMaxWidth(0.7f))
    }
}
