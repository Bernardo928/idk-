package app.localllm.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.chat.ChatViewModel
import app.localllm.chat.Conversation
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val br = Locale.forLanguageTag("pt-BR")

/** "agora", "hoje, 13:00", "ontem", "10 de dez." and, from another year, "5 de mar. de 2025". */
internal fun whenText(updated: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    if (now - updated < 60_000) return "agora"
    val day = Instant.ofEpochMilli(updated).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when {
        day.toLocalDate() == today -> "hoje, " + day.format(DateTimeFormatter.ofPattern("HH:mm", br))
        day.toLocalDate() == today.minusDays(1) -> "ontem"
        day.year == today.year -> day.format(DateTimeFormatter.ofPattern("d 'de' MMM", br))
        else -> day.format(DateTimeFormatter.ofPattern("d 'de' MMM 'de' yyyy", br))
    }
}

/** Saved conversations: open one, or delete one after being told what goes away. */
@Composable
internal fun ConversationsSheet(vm: ChatViewModel, close: () -> Unit) {
    val p = LocalPalette.current
    val list by vm.conversations.collectAsStateWithLifecycle()
    val current by vm.currentId
    var toDelete by remember { mutableStateOf<Conversation?>(null) }
    val now = remember { System.currentTimeMillis() }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = Dim.m)) {
        SheetHeader("Conversas", close)
        if (list.isEmpty()) {
            Text("Nenhuma conversa ainda", Modifier.padding(start = Dim.xl, end = Dim.xl, top = Dim.l), style = Type.headline, color = p.label)
            Text(
                "Suas conversas ficam guardadas aqui, só no celular.",
                Modifier.padding(start = Dim.xl, end = Dim.xl, top = Dim.xs, bottom = Dim.l), style = Type.subhead, color = p.label2,
            )
        }
        list.forEach { c ->
            key(c.id) {
                val open = c.id == current
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 56.dp)
                            .springClick(pressedScale = 0.97f) { vm.open(c.id); close() }
                            .semantics(mergeDescendants = true) { role = Role.Button; selected = open }
                            .padding(start = Dim.xl, top = Dim.s, bottom = Dim.s),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                c.title, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label,
                                maxLines = 3, overflow = TextOverflow.Ellipsis,
                            )
                            Text(whenText(c.updated, now), style = Type.footnote, color = p.label2)
                        }
                        if (open) {
                            Spacer(Modifier.width(Dim.s))
                            Icon(Icons.Rounded.Check, "Aberta", tint = p.label, modifier = Modifier.size(20.dp))
                        }
                    }
                    PlainIconButton(Icons.Rounded.DeleteOutline, "Apagar a conversa ${c.title}", { toDelete = c }, tint = p.red)
                    Spacer(Modifier.width(Dim.s))
                }
            }
        }
    }
    toDelete?.let { c ->
        AppAlert(
            title = "Apagar esta conversa?",
            message = "\"${c.title}\" some do celular e não dá para voltar.",
            actions = listOf(
                AlertAction("Cancelar", bold = true) { toDelete = null },
                AlertAction("Apagar", destructive = true) { vm.delete(c.id); toDelete = null },
            ),
            onDismiss = { toDelete = null },
        )
    }
}
