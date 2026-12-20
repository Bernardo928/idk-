package app.localllm.ui.screens

import app.localllm.LocalBottomBar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.cloud.Provider
import app.localllm.models.*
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
    // Quantization the person picked, per model; starts at the installed one or "Melhor".
    val chosen = remember { mutableStateMapOf<String, String>() }
    val sheets = LocalSheets.current
    val searchAnchor = rememberAnchor()
    val clouds by vm.cloudConfigs.collectAsStateWithLifecycle()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Dim.xxl + LocalBottomBar.current)) {
        item(key = "title") {
            LargeTitle("Modelos") {
                GlassIconButton(
                    Icons.Rounded.Search, "Buscar no Hugging Face e Ollama",
                    { sheets.open(searchAnchor.rect) { close -> HubSheet(vm, close) } },
                    Modifier.anchor(searchAnchor),
                )
            }
        }
        item(key = "device") {
            Text(
                "Este celular: ${Fmt.gb1(vm.device.totalRamGb)} de RAM · ${vm.device.bigCores} núcleos rápidos",
                style = Type.subhead, color = p.label2,
                modifier = Modifier.padding(start = Dim.l + Dim.xs, end = Dim.l, bottom = Dim.l),
            )
        }

        // The two default models: two tabs (segmented control), one card, one "Instalar?" button.
        item(key = "tabs") {
            Segmented(
                options = recommended.indices.toList(), selected = tab,
                label = { recommended[it].name }, onSelect = { tab = it },
                modifier = Modifier.padding(horizontal = Dim.l),
            )
        }

        recommended.getOrNull(tab)?.let { spec ->
            val inst = installed.firstOrNull { it.id == spec.id }
            val best = vm.best(spec)
            val pick = spec.quants.firstOrNull { it.file == chosen[spec.id] } ?: inst?.quant ?: best
            item(key = "card-${spec.id}") {
                val state = remember(spec.id) { vm.state(spec.id) }
                ModelCard(
                    spec, pick, isBest = pick != null && pick.file == best?.file, installed = inst, state = state,
                    onInstall = { q -> vm.install(spec, q) },
                    onUse = { vm.use(spec.id); openChat() },
                    onCancel = { vm.cancel(spec.id) },
                )
            }
            item(key = "quants-${spec.id}") {
                SectionHeader("Quantizações")
                Grouped {
                    spec.quants.forEachIndexed { i, q ->
                        if (i > 0) RowSeparator(inset = false)
                        QuantRow(
                            q, isBest = q.file == best?.file, isInstalled = inst?.quant?.file == q.file,
                            fits = vm.fits(spec, q), selected = pick?.file == q.file,
                        ) { chosen[spec.id] = q.file }
                    }
                }
                SectionFooter("Melhor: a de maior qualidade que cabe na RAM deste celular. Toque em outra para trocar.")
            }
        }

        item(key = "inst") {
            SectionHeader("Instalados")
            Grouped {
                if (installed.isEmpty()) {
                    Text(
                        "Nenhum modelo ainda. Toque em Instalar? acima.", style = Type.body, color = p.label2,
                        modifier = Modifier.padding(horizontal = Dim.l, vertical = 14.dp),
                    )
                }
                installed.forEachIndexed { i, m ->
                    if (i > 0) RowSeparator()
                    val active = settings?.activeModelId == m.id || (settings?.activeModelId == null && i == 0)
                    SettingRow(
                        title = m.spec.name,
                        subtitle = "${m.quant.type} · ${Fmt.gb(m.quant.sizeBytes)}${if (active) " · em uso" else ""}",
                        icon = Icons.Rounded.AutoAwesome,
                        iconTint = if (active) p.green else p.label2,
                        onClick = { vm.use(m.id); openChat() },
                    ) {
                        Icon(
                            Icons.Rounded.Terminal, "Abrir terminal de ${m.spec.name}", tint = p.accentText,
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

        item(key = "cloud") {
            SectionHeader("Nuvem")
            Grouped {
                Provider.entries.forEachIndexed { i, prov ->
                    if (i > 0) RowSeparator()
                    val anchor = rememberAnchor()
                    val cfg = clouds[prov]
                    val on = cfg?.model != null && vm.isConnected(prov)
                    Box(Modifier.anchor(anchor)) {
                        SettingRow(
                            title = prov.label,
                            subtitle = if (on) cfg!!.model else if (prov == Provider.OLLAMA) "Servidor no seu PC, pela rede local" else "Conectar com chave de API",
                            icon = if (prov == Provider.OLLAMA) Icons.Rounded.Computer else Icons.Rounded.Cloud,
                            iconTint = if (on) p.green else p.label2,
                            onClick = { sheets.open(anchor.rect) { close -> CloudSheet(vm, prov, close, openChat) } },
                        ) { Icon(Icons.Rounded.ChevronRight, null, tint = p.label3) }
                    }
                }
            }
            SectionFooter("Modelos na nuvem rodam nos servidores do serviço: as mensagens saem do celular e a chave de API é cobrada à parte.")
        }

        item(key = "add") {
            SectionHeader("Outros modelos")
            Grouped {
                SettingRow(
                    "Adicionar pelo terminal",
                    subtitle = "pull <link .gguf do Hugging Face>",
                    icon = Icons.Rounded.Terminal, iconTint = p.label2,
                    onClick = { openTerminal(recommended.firstOrNull()?.id ?: "") },
                ) { Icon(Icons.Rounded.ChevronRight, null, tint = p.label3) }
            }
            SectionFooter("Cada modelo tem um terminal isolado: pasta, histórico e ajustes próprios.")
        }
    }

    vm.confirm.value?.let { pending ->
        AppAlert(
            title = "Baixar com dados móveis?",
            message = "${pending.spec.name} ${pending.quant.type} tem ${Fmt.gb(pending.quant.sizeBytes)}. " +
                "A economia de dados está ligada.",
            actions = listOf(
                AlertAction("Usar dados") { vm.resolve(useMobileData = true) },
                AlertAction("Esperar Wi-Fi", bold = true) { vm.resolve(useMobileData = false) },
            ),
            onDismiss = { vm.confirm.value = null },
        )
    }

    toDelete?.let { m ->
        AppAlert(
            title = "Apagar ${m.spec.name}?",
            message = "Libera ${Fmt.gb(m.quant.sizeBytes)}. A conversa e os ajustes deste modelo também são apagados.",
            actions = listOf(
                AlertAction("Cancelar", bold = true) { toDelete = null },
                AlertAction("Apagar", destructive = true) { vm.delete(m.id); toDelete = null },
            ),
            onDismiss = { toDelete = null },
        )
    }
}

@Composable
private fun ModelCard(
    spec: ModelSpec,
    pick: QuantFile?,
    isBest: Boolean,
    installed: InstalledModel?,
    state: kotlinx.coroutines.flow.Flow<DownloadState>,
    onInstall: (QuantFile) -> Unit,
    onUse: () -> Unit,
    onCancel: () -> Unit,
) {
    val p = LocalPalette.current
    val st by state.collectAsStateWithLifecycle(DownloadState.Idle)
    Grouped(Modifier.padding(top = Dim.m)) {
        Column(Modifier.padding(Dim.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.Rounded.AutoAwesome, p.label, size = 44)
                Spacer(Modifier.width(Dim.m))
                Column(Modifier.weight(1f)) {
                    Text(spec.name, style = Type.title3, color = p.label)
                    Text("${spec.params} parâmetros · ${spec.license}", style = Type.footnote, color = p.label2)
                }
            }
            Spacer(Modifier.height(Dim.m))
            Text(spec.summary, style = Type.subhead, color = p.label2)
        }
        RowSeparator(inset = false)
        if (pick != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Dim.l, vertical = Dim.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Quantização", style = Type.body, color = p.label, modifier = Modifier.weight(1f))
                Text(pick.type, style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = p.label)
                if (isBest) { Spacer(Modifier.width(Dim.s)); BestBadge() }
            }
            RowSeparator(inset = false)
            Row(Modifier.fillMaxWidth().padding(horizontal = Dim.l, vertical = Dim.m)) {
                Text("Download", style = Type.body, color = p.label, modifier = Modifier.weight(1f))
                Text(Fmt.gb(pick.sizeBytes), style = Type.body, color = p.label2)
            }
        }
        Column(Modifier.padding(start = Dim.l, end = Dim.l, bottom = Dim.l, top = Dim.xs)) {
            val s = st
            when {
                s is DownloadState.Running -> {
                    ProgressBar(s.fraction)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Baixando… ${(s.fraction * 100).toInt()}% de ${Fmt.gb(s.total)}",
                            style = Type.footnote, color = p.label2, modifier = Modifier.weight(1f),
                        )
                        Text(
                            "Cancelar", style = Type.body, color = p.red,
                            modifier = Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onCancel)
                                .padding(horizontal = Dim.s, vertical = Dim.m),
                        )
                    }
                }
                s is DownloadState.WaitingWifi -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Wifi, null, tint = p.label2, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Dim.s))
                    Text("Esperando Wi-Fi para baixar", style = Type.footnote, color = p.label2, modifier = Modifier.weight(1f))
                    Text(
                        "Cancelar", style = Type.body, color = p.red,
                        modifier = Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onCancel)
                            .padding(horizontal = Dim.s, vertical = Dim.m),
                    )
                }
                installed != null && installed.quant.file == pick?.file ->
                    FilledButton("Conversar", onUse, Modifier.fillMaxWidth())
                installed != null && pick != null ->
                    FilledButton("Trocar para ${pick.type}", { onInstall(pick) }, Modifier.fillMaxWidth())
                else -> {
                    FilledButton("Instalar?", { pick?.let(onInstall) }, Modifier.fillMaxWidth(), enabled = pick != null)
                    if (s is DownloadState.Failed) {
                        Spacer(Modifier.height(Dim.s))
                        Text("Não foi possível baixar: ${s.message}. Toque em Instalar? para tentar de novo.", style = Type.footnote, color = p.red)
                    }
                }
            }
        }
    }
}

@Composable
private fun QuantRow(q: QuantFile, isBest: Boolean, isInstalled: Boolean, fits: Boolean, selected: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = Dim.touch)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = Dim.l, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(q.type, style = Type.body, color = if (fits) p.label else p.label2)
                if (isBest) { Spacer(Modifier.width(Dim.s)); BestBadge() }
                if (isInstalled) {
                    Spacer(Modifier.width(Dim.s))
                    Icon(Icons.Rounded.CheckCircle, "Instalada", tint = p.green, modifier = Modifier.size(16.dp))
                }
            }
            Text(
                "${Fmt.gb(q.sizeBytes)} · " + if (fits) q.quant?.note.orEmpty() else "Não cabe na RAM deste celular",
                style = Type.footnote, color = if (fits) p.label2 else p.red,
            )
        }
        if (selected) {
            Spacer(Modifier.width(Dim.s))
            Icon(Icons.Rounded.Check, "Selecionada", tint = p.accentText)
        }
    }
}
