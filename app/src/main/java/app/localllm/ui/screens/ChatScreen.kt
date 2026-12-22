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
import app.localllm.LocalBottomBar
import app.localllm.models.ModelsViewModel
import app.localllm.ui.components.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type

@Composable
fun ChatScreen(vm: ChatViewModel, models: ModelsViewModel, openModels: () -> Unit) {
    val p = LocalPalette.current
    val active by vm.activeModel.collectAsStateWithLifecycle()
    val cloud by vm.activeCloud.collectAsStateWithLifecycle()
    val engine by vm.engineState.collectAsStateWithLifecycle()
    val generating by vm.generating
    val listState = rememberLazyListState()
    val sheets = LocalSheets.current
    val menuAnchor = rememberAnchor()
    val titleAnchor = rememberAnchor()
    val openPicker = { a: Anchor -> sheets.open(a.rect) { close -> ModelPicker(vm, close, openModels) } }

    // Follow the newest message while it grows.
    val lastText = vm.messages.lastOrNull()?.text?.value
    LaunchedEffect(vm.messages.size, lastText?.length) {
        if (vm.messages.isNotEmpty()) listState.scrollToItem(vm.messages.lastIndex, Int.MAX_VALUE / 2)
    }

    Column(Modifier.fillMaxSize()) {
        // Header: menu (models) on the left, model name centered, new chat on the right.
        Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = Dim.m)) {
            GlassIconButton(
                Icons.Rounded.Menu, "Escolher modelo", { openPicker(menuAnchor) },
                Modifier.align(Alignment.CenterStart).anchor(menuAnchor),
            )
            Row(
                Modifier.align(Alignment.Center).anchor(titleAnchor).clip(CircleShape)
                    .springClick(pressedScale = 0.94f) { openPicker(titleAnchor) }
                    .padding(horizontal = Dim.m, vertical = Dim.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        cloud?.model ?: active?.spec?.name ?: "Chat", style = Type.headline, color = p.label,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (cloud != null) {
                            Icon(Icons.Rounded.Cloud, null, tint = p.label2, modifier = Modifier.size(12.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("${cloud!!.provider.label} · na nuvem", style = Type.caption, color = p.label2)
                        } else active?.let {
                            StatusDot(engine, it.id)
                            Spacer(Modifier.width(5.dp))
                            Text(it.quant.type + " · no celular", style = Type.caption, color = p.label2)
                        }
                    }
                }
            }
            if (vm.messages.isNotEmpty()) {
                GlassIconButton(Icons.Rounded.EditNote, "Nova conversa", vm::clear, Modifier.align(Alignment.CenterEnd))
            }
        }

        if (active == null && cloud == null) {
            EmptyState(openModels)
            return@Column
        }

        Box(Modifier.weight(1f)) {
            if (vm.messages.isEmpty()) {
                Column(
                    Modifier.align(Alignment.Center).padding(Dim.xxl).padding(bottom = LocalBottomBar.current),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        if (cloud != null) Icons.Rounded.Cloud else Icons.Rounded.AutoAwesome, null,
                        tint = p.label, modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(Dim.l))
                    Text(
                        if (cloud != null) "Conversando na nuvem" else "Tudo roda no seu celular",
                        style = Type.title3, color = p.label, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(Dim.xs))
                    Text(
                        if (cloud != null) "As mensagens vão para ${cloud!!.provider.label}. Para ficar offline, escolha um modelo local."
                        else "Funciona sem internet. Nada do que você escreve sai do aparelho.",
                        style = Type.subhead, color = p.label2, textAlign = TextAlign.Center,
                    )
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Dim.l, end = Dim.l, top = Dim.s, bottom = Dim.m + LocalBottomBar.current),
                verticalArrangement = Arrangement.spacedBy(Dim.m),
            ) {
                items(vm.messages, key = { it.id }, contentType = { it.role }) { m -> Bubble(m, generating && m === vm.messages.last()) }
                item(key = "footer") {
                    val err = vm.error.value
                    val spd = vm.speed.value
                    when {
                        err != null -> Text(err, style = Type.footnote, color = p.red, modifier = Modifier.padding(Dim.s))
                        engine is EngineState.Loading && cloud == null -> Text("Carregando modelo na memória…", style = Type.footnote, color = p.label2, modifier = Modifier.padding(Dim.s))
                        spd != null && !generating -> Text(spd, style = Type.caption, color = p.label2, modifier = Modifier.padding(start = Dim.s))
                    }
                    if (vm.messages.isNotEmpty()) Text(
                        "A IA pode errar. Confira informações importantes.",
                        style = Type.caption, color = p.label3, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = Dim.s),
                    )
                }
            }
        }
    }
}

/** Sheet listing the models on the phone and the connected cloud services. */
@Composable
private fun ModelPicker(vm: ChatViewModel, close: () -> Unit, openModels: () -> Unit) {
    val p = LocalPalette.current
    val installed by vm.installed.collectAsStateWithLifecycle()
    val clouds by vm.cloudTargets.collectAsStateWithLifecycle()
    val active by vm.activeModel.collectAsStateWithLifecycle()
    val cloud by vm.activeCloud.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = Dim.l)) {
        Text("Modelos", style = Type.title3, color = p.label, modifier = Modifier.padding(horizontal = Dim.xl))
        if (installed.isNotEmpty()) PickerHeader("No celular")
        installed.forEach { m ->
            PickerRow(m.spec.name, "${m.quant.type} · ${Fmt.gb(m.quant.sizeBytes)}", Icons.Rounded.PhoneAndroid, cloud == null && m.id == active?.id) {
                vm.selectModel(m.id); close()
            }
        }
        if (clouds.isNotEmpty()) PickerHeader("Na nuvem")
        clouds.forEach { t ->
            PickerRow(t.model, t.provider.label, Icons.Rounded.Cloud, cloud?.key == t.key) { vm.selectModel(t.key); close() }
        }
        if (installed.isEmpty() && clouds.isEmpty()) Text(
            "Nenhum modelo ainda.", style = Type.body, color = p.label2,
            modifier = Modifier.padding(horizontal = Dim.xl, vertical = Dim.m),
        )
        Spacer(Modifier.height(Dim.m))
        TintedButton("Gerenciar modelos", { close(); openModels() }, Modifier.fillMaxWidth().padding(horizontal = Dim.l))
    }
}

@Composable
private fun PickerHeader(text: String) {
    Text(
        text, style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = LocalPalette.current.label3,
        modifier = Modifier.padding(start = Dim.xl, top = Dim.l, bottom = Dim.xs),
    )
}

@Composable
private fun PickerRow(title: String, subtitle: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).springClick(pressedScale = 0.96f, onClick = onClick)
            .semantics { this.selected = selected }.padding(horizontal = Dim.xl, vertical = Dim.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = p.label2, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Dim.m))
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = Type.footnote, color = p.label2, maxLines = 1)
        }
        if (selected) Icon(Icons.Rounded.Check, "Em uso", tint = p.label)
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

/** The message field: a liquid-glass capsule floating over the conversation, above the tab bar. */
@Composable
fun ChatComposer(vm: ChatViewModel) {
    val p = LocalPalette.current
    val generating by vm.generating
    var text by rememberSaveable { mutableStateOf("") }
    val sendSource = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = Dim.s)
            .liquidGlass(RoundedCornerShape(26.dp)).padding(start = Dim.l, end = 6.dp, top = 6.dp, bottom = 6.dp),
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
            Modifier.size(40.dp).slingshot(sendSource, 0.8f).clip(CircleShape)
                .background(if (generating || canSend) p.accentFill else p.fill)
                .clickable(sendSource, indication = null, enabled = generating || canSend, role = Role.Button) {
                    if (generating) vm.stop() else { vm.send(text); text = "" }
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
