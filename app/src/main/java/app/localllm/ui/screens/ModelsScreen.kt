package app.localllm.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.models.*
import app.localllm.terminal.TerminalCommands.Companion.gb
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type

@Composable
fun ModelsScreen(vm: ModelsViewModel, openTerminal: (String) -> Unit, openChat: () -> Unit) {
    val p = LocalPalette.current
    val installed by vm.installed.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val recommended = remember { vm.catalog.filter { it.preinstalled } }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var toDelete by remember { mutableStateOf<InstalledModel?>(null) }

    LazyColumn(Modifier.fillMaxSize().background(p.background), contentPadding = PaddingValues(bottom = Dim.xxxl)) {
        item(key = "title") { LargeTitle("Modelos") }

        item(key = "device") {
            Text(
                "Seu aparelho: %.1f GB de RAM · %d núcleos rápidos".format(vm.device.totalRamGb, vm.device.bigCores),
                style = Type.footnote, color = p.label2, modifier = Modifier.padding(horizontal = Dim.l + Dim.xs),
            )
        }

        item(key = "rec-header") { SectionHeader("Recomendados para 8 GB, sem GPU") }

        // The two default models, as two tabs, each with an "Instalar?" button.
        item(key = "tabs") {
            Row(Modifier.padding(horizontal = Dim.l), horizontalArrangement = Arrangement.spacedBy(Dim.m)) {
                recommended.forEachIndexed { i, spec ->
                    val stateFlow = remember(spec.id) { vm.state(spec.id) }
                    ModelTab(
                        spec = spec,
                        selected = tab == i,
                        best = vm.best(spec),
                        installed = installed.firstOrNull { it.id == spec.id },
                        state = stateFlow,
                        onSelect = { tab = i },
                        onInstall = { q -> vm.install(spec, q) },
                        onUse = { vm.use(spec.id); openChat() },
                        onCancel = { vm.cancel(spec.id) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        recommended.getOrNull(tab)?.let { spec ->
            item(key = "detail-${spec.id}") { QuantList(vm, spec, installed.firstOrNull { it.id == spec.id }) }
        }

        item(key = "inst-header") { SectionHeader("Instalados") }
        item(key = "installed") {
            Grouped {
                if (installed.isEmpty()) {
                    SettingRow("Nenhum modelo instalado ainda", icon = Icons.Rounded.Inventory2, iconTint = p.label2)
                }
                installed.forEachIndexed { i, m ->
                    if (i > 0) RowSeparator()
                    val active = settings?.activeModelId == m.id || (settings?.activeModelId == null && i == 0)
                    SettingRow(
                        title = m.spec.name,
                        subtitle = "${m.quant.type} · ${gb(m.quant.sizeBytes)}${if (active) " · em uso" else ""}",
                        icon = Icons.Rounded.Memory,
                        iconTint = if (active) p.green else p.accent,
                        onClick = { vm.use(m.id); openChat() },
                    ) {
                        Icon(
                            Icons.Rounded.Terminal, "Terminal de ${m.spec.name}", tint = p.accent,
                            modifier = Modifier.size(Dim.touch).clip(CircleShape).clickable { openTerminal(m.id) }.padding(Dim.m),
                        )
                        Icon(
                            Icons.Rounded.DeleteOutline, "Apagar ${m.spec.name}", tint = p.red,
                            modifier = Modifier.size(Dim.touch).clip(CircleShape).clickable { toDelete = m }.padding(Dim.m),
                        )
                    }
                }
            }
        }

        item(key = "add-header") { SectionHeader("Adicionar outro modelo") }
        item(key = "add") {
            Grouped {
                SettingRow(
                    "Abrir terminal",
                    subtitle = "pull <link .gguf do Hugging Face>",
                    icon = Icons.Rounded.Terminal, iconTint = p.label2.copy(alpha = 1f),
                    onClick = { openTerminal(recommended.firstOrNull()?.id ?: "") },
                ) { Icon(Icons.Rounded.ChevronRight, null, tint = p.label2) }
            }
            SectionFooter("Cada modelo tem um terminal isolado: pasta, histórico e ajustes próprios.")
        }
    }

    vm.confirm.value?.let { pending ->
        AlertDialog(
            onDismissRequest = { vm.confirm.value = null },
            icon = { Icon(Icons.Rounded.Eco, null, tint = p.green) },
            title = { Text("Economia de dados ligada") },
            text = {
                Text("Você está em dados móveis ou numa rede medida. ${pending.spec.name} ${pending.quant.type} tem ${gb(pending.quant.sizeBytes)}.")
            },
            confirmButton = { TextButton(onClick = { vm.resolve(useMobileData = false) }) { Text("Esperar Wi-Fi") } },
            dismissButton = { TextButton(onClick = { vm.resolve(useMobileData = true) }) { Text("Usar dados móveis", color = p.red) } },
            containerColor = p.cell, titleContentColor = p.label, textContentColor = p.label2,
        )
    }

    toDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Apagar ${m.spec.name}?") },
            text = { Text("Libera ${gb(m.quant.sizeBytes)}. A conversa e os ajustes deste modelo também saem.") },
            confirmButton = { TextButton(onClick = { vm.delete(m.id); toDelete = null }) { Text("Apagar", color = p.red) } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancelar") } },
            containerColor = p.cell, titleContentColor = p.label, textContentColor = p.label2,
        )
    }
}

@Composable
private fun ModelTab(
    spec: ModelSpec,
    selected: Boolean,
    best: QuantFile?,
    installed: InstalledModel?,
    state: kotlinx.coroutines.flow.Flow<DownloadState>,
    onSelect: () -> Unit,
    onInstall: (QuantFile) -> Unit,
    onUse: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = LocalPalette.current
    val st by state.collectAsStateWithLifecycle(DownloadState.Idle)
    Column(
        modifier
            .clip(Dim.cellShape)
            .background(p.cell)
            .border(if (selected) 2.dp else 0.dp, if (selected) p.accent else p.cell, Dim.cellShape)
            .clickable(role = Role.Tab, onClick = onSelect)
            .semantics { this.selected = selected }
            .padding(Dim.m),
    ) {
        Text(spec.name, style = Type.headline, color = p.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("${spec.family} · ${spec.params}", style = Type.footnote, color = p.label2)
        Spacer(Modifier.height(Dim.s))
        if (best != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${best.type} · ${gb(best.sizeBytes)}", style = Type.footnote, color = p.label2)
                Spacer(Modifier.width(6.dp))
                BestBadge()
            }
        }
        Spacer(Modifier.height(Dim.m))
        when {
            st is DownloadState.Running -> DownloadProgress((st as DownloadState.Running).fraction, onCancel)
            st is DownloadState.WaitingWifi -> Column {
                Text("Aguardando Wi-Fi…", style = Type.footnote, color = p.label2)
                TextButton(onClick = onCancel, contentPadding = PaddingValues(0.dp)) { Text("Cancelar", color = p.red) }
            }
            installed != null -> FilledButton("Usar", onUse, Modifier.fillMaxWidth(), color = p.green)
            else -> {
                FilledButton("Instalar?", { best?.let(onInstall) }, Modifier.fillMaxWidth(), enabled = best != null)
                if (st is DownloadState.Failed) Text((st as DownloadState.Failed).message, style = Type.caption, color = p.red)
            }
        }
    }
}

@Composable
private fun DownloadProgress(fraction: Float, onCancel: () -> Unit) {
    val p = LocalPalette.current
    Column {
        Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(p.fill)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(p.accent))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${(fraction * 100).toInt()}%", style = Type.footnote, color = p.label2, modifier = Modifier.weight(1f))
            TextButton(onClick = onCancel) { Text("Cancelar", color = p.red) }
        }
    }
}

@Composable
private fun QuantList(vm: ModelsViewModel, spec: ModelSpec, installed: InstalledModel?) {
    val p = LocalPalette.current
    val best = vm.best(spec)
    var chosen by remember(spec.id, best) { mutableStateOf(installed?.quant?.file ?: best?.file) }
    Column {
        SectionHeader("Quantizações de ${spec.name}")
        Grouped {
            spec.quants.forEachIndexed { i, q ->
                if (i > 0) RowSeparator(inset = false)
                val fits = vm.fits(spec, q)
                val sel = chosen == q.file
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Dim.touch)
                        .clickable(role = Role.RadioButton) { chosen = q.file }
                        .semantics { selected = sel }
                        .padding(horizontal = Dim.l, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(q.type, style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = p.label)
                            if (q.file == best?.file) { Spacer(Modifier.width(Dim.s)); BestBadge() }
                            if (installed?.quant?.file == q.file) {
                                Spacer(Modifier.width(Dim.s))
                                Text("instalado", style = Type.caption2, color = p.green)
                            }
                        }
                        Text(
                            "${gb(q.sizeBytes)} · ${q.quant?.note.orEmpty()}" + if (!fits) " · não cabe na RAM" else "",
                            style = Type.footnote, color = if (fits) p.label2 else p.red,
                        )
                    }
                    if (sel) Icon(Icons.Rounded.Check, "Selecionada", tint = p.accent)
                }
            }
        }
        val q = spec.quants.firstOrNull { it.file == chosen }
        if (q != null && installed?.quant?.file != q.file) {
            Row(Modifier.padding(horizontal = Dim.l, vertical = Dim.m)) {
                FilledButton(
                    if (installed == null) "Instalar? ${q.type}" else "Trocar para ${q.type}",
                    { vm.install(spec, q) }, Modifier.fillMaxWidth(),
                )
            }
        }
        SectionFooter(spec.summary + " Licença: " + spec.license + ".")
    }
}
