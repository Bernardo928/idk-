package app.localllm.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.LocalBottomBar
import app.localllm.cloud.CloudTarget
import app.localllm.models.*
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import kotlinx.coroutines.flow.Flow

@Composable
fun ModelsScreen(vm: ModelsViewModel, openTerminal: (String) -> Unit, openChat: () -> Unit) =
    ModelsBody(vm, openTerminal, openChat, vm::state)

/** The screen. [stateOf] is a seam: tests show a download in any state without WorkManager. */
@Composable
internal fun ModelsBody(
    vm: ModelsViewModel,
    openTerminal: (String) -> Unit,
    openChat: () -> Unit,
    stateOf: (String) -> Flow<DownloadState>,
) {
    val p = LocalPalette.current
    val installed by vm.installed.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val advanced = settings?.advanced == true
    val phones = remember { vm.catalog.filter { it.preinstalled } }
    // Opens on the AI that suits this phone best.
    var tab by rememberSaveable { mutableIntStateOf(phones.indexOfFirst { it.id == vm.recommended.id }.coerceAtLeast(0)) }
    var toDelete by remember { mutableStateOf<InstalledModel?>(null) }
    // Version the person picked, per AI; starts at the installed one or the best for this phone.
    val chosen = remember { mutableStateMapOf<String, String>() }
    val sheets = LocalSheets.current
    val searchAnchor = rememberAnchor()
    val active = settings?.activeModelId
    fun inUse(m: InstalledModel) = if (active == null) installed.firstOrNull()?.id == m.id else active == m.id
    val askToNotify = rememberAskToNotify()
    fun startInstall(spec: ModelSpec, q: QuantFile) { vm.notice.value = null; vm.install(spec, q); askToNotify() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Dim.xxl + LocalBottomBar.current)) {
        item(key = "title") {
            LargeTitle("IAs") {
                if (advanced) GlassIconButton(
                    Icons.Rounded.Search, "Buscar no Hugging Face e Ollama",
                    { sheets.open(searchAnchor.rect) { close -> HubSheet(vm, close) } },
                    Modifier.anchor(searchAnchor),
                )
            }
        }
        item(key = "device") {
            Text(
                if (advanced) "Este celular: ${Fmt.gb1(vm.device.totalRamGb)} de RAM (a memória) · ${vm.device.bigCores} núcleos rápidos"
                else "Estas IAs ficam no seu celular e funcionam sem internet depois de baixadas.",
                style = Type.subhead, color = p.label2,
                modifier = Modifier.padding(start = Dim.xl, end = Dim.l, bottom = Dim.s),
            )
        }
        vm.notice.value?.let { text ->
            item(key = "notice") {
                Notice(
                    Icons.Rounded.ErrorOutline, "Não foi possível baixar", text,
                    Modifier.padding(horizontal = Dim.l, vertical = Dim.s).semantics { liveRegion = LiveRegionMode.Polite },
                ) { LinkButton("Fechar", { vm.notice.value = null }) }
            }
        }

        item(key = "phone-title") { SectionHeader("No celular") }
        item(key = "tabs") {
            Segmented(
                options = phones.indices.toList(), selected = tab,
                label = { if (advanced) phones[it].name else phones[it].tagline.ifEmpty { phones[it].name } }, onSelect = { tab = it },
                modifier = Modifier.padding(horizontal = Dim.l),
            )
        }

        phones.getOrNull(tab)?.let { spec ->
            val inst = installed.firstOrNull { it.id == spec.id }
            val best = vm.best(spec)
            val pick = spec.quants.firstOrNull { it.file == chosen[spec.id] } ?: inst?.quant ?: best
            item(key = "card-${spec.id}") {
                val state = remember(spec.id) { stateOf(spec.id) }
                ModelCard(
                    spec, pick, isBest = pick != null && pick.file == best?.file, advanced = advanced,
                    fits = pick == null || vm.fits(spec, pick), advice = pick?.let { fitAdvice(vm, spec, phones) },
                    inst = inst, inUse = inst != null && inUse(inst), state = state,
                    onInstall = { q -> startInstall(spec, q) }, onCancel = { vm.cancel(spec.id) }, onGiveUp = { vm.giveUp(spec.id) },
                    onChat = { inst?.let { vm.use(it.id) }; openChat() }, onUse = { inst?.let { vm.use(it.id) } },
                    onDelete = { toDelete = inst }, onTerminal = { openTerminal(spec.id) },
                )
            }
            item(key = "versions-${spec.id}") {
                Versions(
                    spec, best, installedFile = inst?.quant?.file, pickFile = pick?.file, advanced = advanced,
                    fits = { q -> vm.fits(spec, q) },
                ) { chosen[spec.id] = it.file }
            }
        }

        // Installed AIs that are not one of the two tabs (found by search or added by the terminal).
        val others = installed.filter { m -> phones.none { it.id == m.id } }
        if (others.isNotEmpty()) item(key = "installed") {
            SectionHeader("Outras instaladas")
            Grouped {
                others.forEachIndexed { i, m ->
                    if (i > 0) RowSeparator(inset = false)
                    InstalledRow(
                        m, inUse = inUse(m), advanced = advanced,
                        onChat = { vm.use(m.id); openChat() }, onUse = { vm.use(m.id) },
                        onDelete = { toDelete = m }, onTerminal = { openTerminal(m.id) },
                    )
                }
            }
        }

        item(key = "cloud") { CloudSection(vm, advanced, openChat) }

        if (advanced) item(key = "add") {
            SectionHeader("Outras IAs")
            Grouped {
                SettingRow(
                    "Adicionar pelo terminal", subtitle = "pull <link .gguf do Hugging Face>",
                    icon = Icons.Rounded.Terminal, iconTint = p.label2,
                    onClick = { openTerminal(phones.firstOrNull()?.id ?: "") },
                ) { Icon(Icons.Rounded.ChevronRight, null, tint = p.label3) }
            }
            SectionFooter("Cada IA tem um terminal isolado: pasta, histórico e ajustes próprios.")
        }
    }

    AskMobileData(vm)
    AskCancelDownload(vm)

    toDelete?.let { m ->
        AppAlert(
            title = "Apagar ${m.spec.name}?",
            message = "Volta ${Fmt.gb(m.quant.sizeBytes)} de espaço no celular. Suas conversas ficam guardadas. " +
                "Para usar esta IA de novo, será preciso baixar outra vez.",
            actions = listOf(
                AlertAction("Cancelar", bold = true) { toDelete = null },
                AlertAction("Apagar", destructive = true) { vm.delete(m.id); toDelete = null },
            ),
            onDismiss = { toDelete = null },
        )
    }
}

/** The question before a download that would use the phone plan, with Economia de dados on. */
@Composable
internal fun AskMobileData(vm: ModelsViewModel) {
    val pending = vm.confirm.value ?: return
    AppAlert(
        title = "Usar dados móveis?",
        message = "${pending.spec.name} tem ${Fmt.gb(pending.quant.sizeBytes)}. Baixar agora, sem Wi-Fi, pode gastar " +
            "o pacote de dados do seu plano. Se esperar, o download começa quando o celular entrar no Wi-Fi.",
        actions = listOf(
            AlertAction("Usar dados móveis") { vm.resolve(useMobileData = true) },
            AlertAction("Esperar o Wi-Fi", bold = true) { vm.resolve(useMobileData = false) },
        ),
        onDismiss = { vm.confirm.value = null },
    )
}

/** The question before a cancel throws away what was already downloaded. */
@Composable
internal fun AskCancelDownload(vm: ModelsViewModel) {
    if (vm.confirmCancel.value == null) return
    AppAlert(
        title = "Cancelar o download?",
        message = "O que já foi baixado será apagado.",
        actions = listOf(
            AlertAction("Continuar baixando", bold = true) { vm.resolveCancel(false) },
            AlertAction("Cancelar download", destructive = true) { vm.resolveCancel(true) },
        ),
        onDismiss = { vm.resolveCancel(false) },
    )
}

internal fun QuantFile.friendly() = quant?.friendly ?: type

/** Says in words that [spec] does not fit and what does: another version, or the other AI. */
private fun fitAdvice(vm: ModelsViewModel, spec: ModelSpec, all: List<ModelSpec>): String {
    vm.best(spec)?.takeIf { vm.fits(spec, it) }?.let {
        return "Esta versão é pesada demais para este celular. A versão ${it.friendly()} funciona."
    }
    val other = all.firstOrNull { o -> o.id != spec.id && vm.best(o)?.let { vm.fits(o, it) } == true }
    return if (other != null) "Nenhuma versão desta IA funciona neste celular. A ${other.name} funciona."
    else "Esta IA é pesada demais para este celular."
}

@Composable
private fun ModelCard(
    spec: ModelSpec,
    pick: QuantFile?,
    isBest: Boolean,
    advanced: Boolean,
    fits: Boolean,
    advice: String?,
    inst: InstalledModel?,
    inUse: Boolean,
    state: Flow<DownloadState>,
    onInstall: (QuantFile) -> Unit,
    onCancel: () -> Unit,
    onGiveUp: () -> Unit,
    onChat: () -> Unit,
    onUse: () -> Unit,
    onDelete: () -> Unit,
    onTerminal: () -> Unit,
) {
    val p = LocalPalette.current
    val installedSame = inst != null && inst.quant.file == pick?.file
    val st by state.collectAsStateWithLifecycle(DownloadState.Idle)
    Grouped(Modifier.padding(top = Dim.m)) {
        Column(Modifier.padding(Dim.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.Rounded.AutoAwesome, p.label, size = 44)
                Spacer(Modifier.width(Dim.m))
                Column(Modifier.weight(1f)) {
                    Text(spec.name, style = Type.title3, color = p.label)
                    if (spec.tagline.isNotEmpty()) Text(spec.tagline, style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label2)
                    if (advanced) Text(
                        (if (spec.params.first().isDigit()) "${spec.params} de parâmetros" else spec.params) + " · ${spec.license}", style = Type.footnote, color = p.label2)
                }
            }
            Spacer(Modifier.height(Dim.m))
            Text(spec.plain.ifEmpty { spec.summary }, style = Type.subhead, color = p.label2)
        }
        if (pick != null) {
            RowSeparator(inset = false)
            InfoRow("Versão") {
                Text(
                    pick.friendly() + if (advanced && pick.quant != null) " · ${pick.type}" else "",
                    style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = p.label,
                )
                if (isBest) { Spacer(Modifier.width(Dim.s)); BestBadge() }
            }
            if (!installedSame) {
                RowSeparator(inset = false)
                InfoRow("Tamanho") { Text(Fmt.gb(pick.sizeBytes), style = Type.body, color = p.label2) }
                RowSeparator(inset = false)
                Column(Modifier.fillMaxWidth().padding(horizontal = Dim.l, vertical = Dim.m)) {
                    StatusLine(
                        if (fits) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                        if (fits) "Funciona neste celular" else "Pesada demais para este celular",
                    )
                    if (!fits && advice != null) Text(advice, style = Type.footnote, color = p.label2, modifier = Modifier.padding(top = Dim.xs))
                }
            }
        }
        Column(Modifier.padding(start = Dim.l, end = Dim.l, bottom = Dim.l, top = Dim.xs)) {
            val s = st
            val failed = s as? DownloadState.Failed
            when {
                s is DownloadState.Running -> Progress(spec.name, s, onCancel)
                s is DownloadState.Waiting -> {
                    StatusLine(Icons.Rounded.Schedule, s.reason.text())
                    Spacer(Modifier.height(Dim.s))
                    TintedButton("Cancelar", onCancel, Modifier.fillMaxWidth())
                }
                failed != null && inst == null && pick != null -> {
                    StatusLine(Icons.Rounded.ErrorOutline, failed.message)
                    Spacer(Modifier.height(Dim.m))
                    Row(horizontalArrangement = Arrangement.spacedBy(Dim.s)) {
                        FilledButton("Tentar de novo", { onInstall(pick) }, Modifier.weight(1f))
                        TintedButton("Desistir", onGiveUp, Modifier.weight(1f))
                    }
                }
                inst != null -> {
                    // A failed change of version: say so, and keep what is installed usable.
                    if (failed != null) { StatusLine(Icons.Rounded.ErrorOutline, failed.message); Spacer(Modifier.height(Dim.m)) }
                    StatusLine(
                        Icons.Rounded.CheckCircle,
                        "Instalada neste celular" + if (installedSame) "" else ", versão ${inst.quant.friendly()}",
                    )
                    if (inUse) Text("Em uso", style = Type.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label, modifier = Modifier.padding(start = 28.dp))
                    Spacer(Modifier.height(Dim.m))
                    InstalledActions(inUse, advanced, onChat, onUse, onDelete, onTerminal) {
                        if (!installedSame && pick != null) TintedButton(
                            "Trocar para a versão ${pick.friendly()}", { onInstall(pick) },
                        )
                        if (failed != null) TintedButton("Desistir", onGiveUp)
                    }
                }
                else -> FilledButton("Instalar?", { pick?.let(onInstall) }, Modifier.fillMaxWidth(), enabled = pick != null && (fits || advanced))
            }
        }
    }
}

/** Label on the left, value on the right; when the value does not fit beside the label it drops to the next line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InfoRow(label: String, value: @Composable RowScope.() -> Unit) {
    val p = LocalPalette.current
    FlowRow(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Dim.l, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label, modifier = Modifier.padding(end = Dim.s))
        Row(verticalAlignment = Alignment.CenterVertically, content = value)
    }
}

/** An icon and a sentence: the state is always written, never only drawn. */
@Composable
private fun StatusLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    val p = LocalPalette.current
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = p.label, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Dim.s))
        Text(text, style = Type.subhead, color = p.label, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Progress(name: String, s: DownloadState.Running, onCancel: () -> Unit) {
    val p = LocalPalette.current
    ProgressBar(s.fraction, Modifier.semantics {
        contentDescription = "Baixando $name"
        progressBarRangeInfo = ProgressBarRangeInfo(s.fraction, 0f..1f)
    })
    Spacer(Modifier.height(Dim.s))
    Text(progressText((s.fraction * 100).toInt(), s.secondsLeft), style = Type.headline, color = p.label)
    Text(
        (if (s.bytesPerSec > 0) "${Fmt.speed(s.bytesPerSec)} · " else "") + "${Fmt.gb(s.done)} de ${Fmt.gb(s.total)}",
        style = Type.footnote, color = p.label2,
    )
    Text("Pode sair do app: o download continua sozinho.", style = Type.footnote, color = p.label2, modifier = Modifier.padding(top = Dim.xs))
    Spacer(Modifier.height(Dim.m))
    TintedButton("Cancelar", onCancel, Modifier.fillMaxWidth())
}

/** Every version of an AI. Simple mode folds them under "Outras versões" with common names; advanced shows them open. */
@Composable
private fun Versions(
    spec: ModelSpec,
    best: QuantFile?,
    installedFile: String?,
    pickFile: String?,
    advanced: Boolean,
    fits: (QuantFile) -> Boolean,
    onPick: (QuantFile) -> Unit,
) {
    @Composable
    fun Rows() = spec.quants.forEachIndexed { i, q ->
        if (i > 0) RowSeparator(inset = false)
        VersionRow(q, isBest = q.file == best?.file, isInstalled = q.file == installedFile, fits = fits(q), selected = q.file == pickFile, advanced = advanced) { onPick(q) }
    }
    if (advanced) {
        SectionHeader("Versões")
        Grouped { Rows() }
        SectionFooter("Cada versão guarda a IA com mais ou menos detalhe (a quantização). Melhor é a de maior qualidade que cabe na RAM, a memória deste celular.")
    } else {
        Grouped(Modifier.padding(top = Dim.m)) {
            Expandable("Outras versões", subtitle = "Mais leves ou mais caprichadas") { RowSeparator(inset = false); Rows() }
        }
    }
}

@Composable
private fun VersionRow(q: QuantFile, isBest: Boolean, isInstalled: Boolean, fits: Boolean, selected: Boolean, advanced: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = Dim.touch).selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = Dim.l, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(q.friendly(), style = Type.body, color = if (fits) p.label else p.label2)
                if (advanced && q.quant != null) Text("  ${q.type}", style = Type.footnote, color = p.label3)
                if (isBest) { Spacer(Modifier.width(Dim.s)); BestBadge() }
            }
            val note = if (advanced && fits) q.quant?.note?.let { " · $it" }.orEmpty() else ""
            Text(
                Fmt.gb(q.sizeBytes) + (if (fits) note else " · Pesada demais para este celular") + if (isInstalled) " · Instalada" else "",
                style = Type.footnote, color = p.label2,
            )
        }
        if (selected) { Spacer(Modifier.width(Dim.s)); Icon(Icons.Rounded.Check, "Selecionada", tint = p.label) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledRow(
    m: InstalledModel, inUse: Boolean, advanced: Boolean,
    onChat: () -> Unit, onUse: () -> Unit, onDelete: () -> Unit, onTerminal: () -> Unit,
) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(Dim.l)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(Icons.Rounded.AutoAwesome, p.label)
            Spacer(Modifier.width(Dim.m))
            Column(Modifier.weight(1f)) {
                Text(m.spec.name, style = Type.headline, color = p.label)
                Text(
                    "Versão ${m.quant.friendly()} · ${Fmt.gb(m.quant.sizeBytes)}" + if (advanced && m.quant.quant != null) " · ${m.quant.type}" else "",
                    style = Type.footnote, color = p.label2,
                )
                if (inUse) Text("Em uso", style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label)
            }
        }
        Spacer(Modifier.height(Dim.m))
        InstalledActions(inUse, advanced, onChat, onUse, onDelete, onTerminal)
    }
}

/** What can be done with an installed AI: talk to it (or pick it), delete it, and in advanced open its terminal. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledActions(
    inUse: Boolean, advanced: Boolean,
    onChat: () -> Unit, onUse: () -> Unit, onDelete: () -> Unit, onTerminal: () -> Unit,
    extra: @Composable () -> Unit = {},
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Dim.s), verticalArrangement = Arrangement.spacedBy(Dim.s)) {
        if (inUse) FilledButton("Conversar", onChat) else TintedButton("Usar esta", onUse)
        extra()
        TintedButton("Apagar", onDelete)
        if (advanced) LinkButton("Abrir terminal", onTerminal, icon = Icons.Rounded.Terminal)
    }
}
