package app.localllm.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.LocalBottomBar
import app.localllm.bench.BenchConfig
import app.localllm.bench.BenchResult
import app.localllm.bench.BenchStatus
import app.localllm.bench.BenchViewModel
import app.localllm.bench.Pace
import app.localllm.bench.SearchOutcome
import app.localllm.bench.Verdict
import app.localllm.models.InstalledModel
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import java.text.DateFormat
import java.util.Date

/** A number a person may not know, with the sentence that explains it. Shown together, read together. */
internal data class Fact(val label: String, val value: String, val explanation: String)

private fun words(tokensPerSecond: Double) = Fmt.dec(Pace.wordsPerSecond(tokensPerSecond).toFloat(), 1)
private fun tokens(tokensPerSecond: Double) = Fmt.dec(tokensPerSecond.toFloat(), 1)

internal fun factsOf(r: BenchResult) = listOf(
    Fact(
        "Palavras por segundo", words(r.tgTps),
        "É a rapidez com que a IA escreve. Uma pessoa lê cerca de ${Pace.READ_WORDS_PER_SECOND.toInt()} palavras por segundo.",
    ),
    Fact(
        "Escrita", "${tokens(r.tgTps)} tokens por segundo (± ${tokens(r.tgSd)})",
        "Um token é um pedaço de palavra, cerca de 0,75 palavra. O valor depois de ± mostra o quanto a medida variou entre as repetições.",
    ),
    Fact(
        "Leitura da pergunta", "${tokens(r.ppTps)} tokens por segundo (± ${tokens(r.ppSd)})",
        "É a rapidez com que a IA lê o que você escreveu, antes de começar a responder. Pesa mais em conversas longas.",
    ),
    Fact(
        "Núcleos usados", r.threads.toString(),
        "Núcleos são as partes do processador que trabalham juntas. Usar mais núcleos nem sempre deixa a IA mais rápida.",
    ),
    Fact(
        "Tamanho do teste", "${r.reps} medições, ${r.pp} tokens lidos, ${r.tg} escritos",
        "O texto usado na medição. Para comparar dois resultados, use o mesmo tamanho.",
    ),
)

internal fun deviceFacts(name: String, system: String, ramGb: Double, cores: Int, bigCores: Int, inUse: Int) = listOf(
    Fact("Aparelho", "$name, $system", "Marca, modelo e versão do Android."),
    Fact("Memória", Fmt.gb1(ramGb), "É onde a IA trabalha. Quanto mais memória, maiores as IAs que cabem."),
    Fact(
        "Núcleos", "$cores, sendo $bigCores rápidos",
        "Núcleos são as partes do processador. A IA usa só os rápidos, porque os lentos a atrasam. Em uso agora: $inUse.",
    ),
)

private fun Modifier.asHeading() = semantics { heading() }

@Composable
private fun Heading(text: String) = Box(Modifier.asHeading()) { SectionHeader(text) }

private const val RECENT = 5

/** Speed test: does the AI write faster than you read? Words first, numbers after. */
@Composable
fun BenchScreen(vm: BenchViewModel, openModels: () -> Unit) {
    val installed by vm.installed.collectAsStateWithLifecycle()
    val model = installed.firstOrNull { it.id == vm.selected.value } ?: installed.firstOrNull()

    // A test takes a while; the screen must not sleep in the middle of it.
    val working = vm.status.value is BenchStatus.Working
    val view = LocalView.current
    DisposableEffect(working) {
        view.keepScreenOn = working
        onDispose { view.keepScreenOn = false }
    }

    if (model == null) {
        NoAi(openModels)
        return
    }
    val results by vm.results.collectAsStateWithLifecycle()
    var showAll by rememberSaveable { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Dim.xxl + LocalBottomBar.current)) {
        item(key = "title") { LargeTitle("Velocidade", Modifier.asHeading()) }
        item(key = "test") { TestCard(vm, installed, model) }
        item(key = "verdict") {
            val latest = results.firstOrNull()
            if (latest != null && vm.status.value == BenchStatus.Idle) LatestResult(latest) { vm.remove(latest) }
        }
        item(key = "best") { BestConfig(vm) }

        item(key = "past-h") {
            Row(Modifier.fillMaxWidth().padding(end = Dim.s), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.weight(1f)) { Heading("Resultados anteriores") }
                if (results.isNotEmpty()) Text(
                    "Limpar tudo", style = Type.subhead, color = LocalPalette.current.red,
                    modifier = Modifier.springClick { confirmClear = true }
                        .heightIn(min = Dim.touch).wrapContentHeight(Alignment.CenterVertically).padding(horizontal = Dim.m),
                )
            }
        }
        val past = results.drop(1)
        if (past.isEmpty()) item(key = "none") {
            SectionFooter(
                if (results.isEmpty()) "Nenhum teste ainda. Toque em Testar para começar."
                else "Rode o teste com outra IA, outra versão ou outros núcleos e compare aqui.",
            )
        }
        items(if (showAll) past else past.take(RECENT), key = { it.time }) { r -> PastResult(r) { vm.remove(r) } }
        if (past.size > RECENT) item(key = "more") {
            LinkButton(
                if (showAll) "Mostrar menos" else "Ver todos (${past.size})", { showAll = !showAll },
                Modifier.padding(horizontal = Dim.l),
            )
        }

        item(key = "tuning") {
            Spacer(Modifier.height(Dim.xl))
            Grouped {
                Expandable("Ajustes do teste", subtitle = "Mudam o tamanho do texto usado na medição.") {
                    TestSize(vm.config.value, enabled = vm.status.value == BenchStatus.Idle) { vm.config.value = it }
                }
                RowSeparator(inset = false)
                Expandable("Sobre este aparelho") {
                    val inUse by vm.threadsSetting.collectAsStateWithLifecycle()
                    deviceFacts(
                        vm.deviceName, vm.androidVersion, vm.device.totalRamGb, vm.device.cores, vm.device.bigCores,
                        inUse.takeIf { it > 0 } ?: vm.autoThreads,
                    ).forEach { FactRow(it) }
                }
            }
        }
    }

    if (confirmClear) AppAlert(
        title = "Apagar todos os resultados?", message = null,
        actions = listOf(
            AlertAction("Cancelar", bold = true) { confirmClear = false },
            AlertAction("Apagar", destructive = true) { vm.clear(); confirmClear = false },
        ),
        onDismiss = { confirmClear = false },
    )
}

@Composable
private fun NoAi(openModels: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().padding(bottom = LocalBottomBar.current)) {
        LargeTitle("Velocidade", Modifier.asHeading())
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = Dim.xl),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.Speed, contentDescription = null, tint = p.label2, modifier = Modifier.size(40.dp))
            Spacer(Modifier.height(Dim.m))
            Text("Ainda não há uma IA no celular", style = Type.title3, color = p.label, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Dim.s))
            Text(
                "Instale uma na aba IAs para ver se ela escreve mais rápido do que você lê.",
                style = Type.body, color = p.label2, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Dim.xl))
            FilledButton("Abrir a aba IAs", openModels, Modifier.fillMaxWidth())
        }
    }
}

private fun versionLine(m: InstalledModel) = "Versão ${m.quant.quant?.friendly ?: m.quant.type} · ${Fmt.gb(m.quant.sizeBytes)}"

@Composable
private fun TestCard(vm: BenchViewModel, installed: List<InstalledModel>, model: InstalledModel) {
    val p = LocalPalette.current
    val sheets = LocalSheets.current
    val pickAnchor = rememberAnchor()
    val status = vm.status.value

    Text(
        "Veja se a IA escreve mais rápido do que você lê.", style = Type.body, color = p.label2,
        modifier = Modifier.padding(horizontal = Dim.xl, vertical = Dim.s),
    )
    Spacer(Modifier.height(Dim.s))
    Grouped {
        SettingRow(
            title = model.spec.name, subtitle = versionLine(model), icon = Icons.Rounded.AutoAwesome, iconTint = p.label,
            onClick = if (installed.size > 1 && status == BenchStatus.Idle) ({
                sheets.open(pickAnchor.rect) { close ->
                    Column(Modifier.padding(vertical = Dim.l)) {
                        Text(
                            "IA para testar", style = Type.title3, color = p.label,
                            modifier = Modifier.padding(horizontal = Dim.xl, vertical = Dim.s).asHeading(),
                        )
                        installed.forEach { m ->
                            SettingRow(m.spec.name, subtitle = versionLine(m), onClick = { vm.selected.value = m.id; close() }) {
                                if (m.id == model.id) Icon(Icons.Rounded.Check, "Selecionada", tint = p.label)
                            }
                        }
                    }
                }
            }) else null,
        ) {
            if (installed.size > 1) Icon(Icons.Rounded.UnfoldMore, "Trocar a IA do teste", tint = p.label2, modifier = Modifier.anchor(pickAnchor))
        }
    }
    Column(Modifier.padding(horizontal = Dim.l).padding(top = Dim.l), horizontalAlignment = Alignment.CenterHorizontally) {
        when (status) {
            BenchStatus.Idle -> {
                FilledButton("Testar", vm::run, Modifier.fillMaxWidth())
                Text(
                    "Se a IA estiver escrevendo uma resposta, o teste começa quando ela terminar.",
                    style = Type.footnote, color = p.label3, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = Dim.s),
                )
            }
            is BenchStatus.Working -> Working(status, vm.opening.collectAsStateWithLifecycle().value, vm::stop)
        }
        vm.error.value?.let { Notice(Icons.Rounded.ErrorOutline, "Não deu certo", it, Modifier.padding(top = Dim.m)) }
        vm.message.value?.let {
            Text(it, style = Type.footnote, color = p.label2, textAlign = TextAlign.Center, modifier = Modifier.padding(top = Dim.s))
        }
    }
}

/** What is happening, how far it is, and a way out. */
@Composable
private fun Working(st: BenchStatus.Working, opening: Boolean, onStop: () -> Unit) {
    val p = LocalPalette.current
    val step = (st.done + 1).coerceAtMost(st.total)
    val title = if (st.searching) "Procurando a melhor configuração" else "Testando a rapidez"
    val line = when {
        opening -> "Abrindo a IA…"
        st.searching -> "Testando com ${st.threads} núcleos: $step de ${st.total}"
        else -> "Medição $step de ${st.total}"
    }
    val fraction = st.done.toFloat() / st.total
    Column(Modifier.fillMaxWidth().glass(p).padding(Dim.l), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text(title, style = Type.headline, color = p.label)
            Text(line, style = Type.subhead, color = p.label2)
        }
        Spacer(Modifier.height(Dim.m))
        ProgressBar(
            fraction,
            Modifier.semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                contentDescription = "Progresso do teste"
            },
        )
        Text(
            "Se a IA estiver escrevendo uma resposta, o teste espera ela terminar. Mantenha esta tela aberta.",
            style = Type.footnote, color = p.label3, modifier = Modifier.padding(top = Dim.m),
        )
        Spacer(Modifier.height(Dim.m))
        TintedButton("Parar", onStop, Modifier.fillMaxWidth())
    }
}

@Composable
private fun LatestResult(r: BenchResult, onDelete: () -> Unit) {
    val p = LocalPalette.current
    val verdict = Pace.verdict(r.tgTps)
    Heading("Último resultado")
    Grouped {
        Row(Modifier.padding(start = Dim.l, top = Dim.l, end = Dim.xs), verticalAlignment = Alignment.Top) {
            Icon(verdictIcon(verdict), contentDescription = null, tint = p.label, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(Dim.m))
            Column(Modifier.weight(1f)) {
                Text(verdict.title, style = Type.title2, color = p.label)
                Text(verdict.detail, style = Type.subhead, color = p.label2, modifier = Modifier.padding(top = Dim.xs))
                Text(
                    "${r.model} · ${r.quant}${if (r.lite) " · Modo leve" else ""} · ${whenText(r.time)}",
                    style = Type.footnote, color = p.label3, modifier = Modifier.padding(top = Dim.s),
                )
            }
            PlainIconButton(Icons.Rounded.DeleteOutline, "Apagar este resultado", onDelete, tint = p.label3)
        }
        Spacer(Modifier.height(Dim.s))
        factsOf(r).forEach { RowSeparator(inset = false); FactRow(it) }
    }
}

private fun verdictIcon(v: Verdict) = when (v) {
    Verdict.FASTER -> Icons.Rounded.Bolt
    Verdict.SAME -> Icons.Rounded.MenuBook
    Verdict.SLOWER -> Icons.Rounded.HourglassBottom
}

private fun whenText(time: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

/** One number with its explanation underneath, read as one thing. */
@Composable
private fun FactRow(f: Fact) {
    val p = LocalPalette.current
    Box(Modifier.semantics(mergeDescendants = true) {}) {
        SettingRow(title = f.label, subtitle = f.explanation) {
            Text(f.value, style = Type.body, color = p.label, textAlign = TextAlign.End)
        }
    }
}

@Composable
private fun BestConfig(vm: BenchViewModel) {
    val p = LocalPalette.current
    val inUse by vm.threadsSetting.collectAsStateWithLifecycle()
    val cands = vm.candidates
    Heading("Achar a melhor configuração")
    Grouped {
        Column(Modifier.padding(Dim.l)) {
            Text(
                if (cands.size < 2) "Seu aparelho tem só ${vm.autoThreads} núcleos rápidos, então não há o que comparar."
                else "Testa com ${cands.dropLast(1).joinToString(", ")} e ${cands.last()} núcleos e guarda o que deixa a IA " +
                    "mais rápida. Núcleos são as partes do processador que trabalham juntas; usar mais nem sempre ajuda.",
                style = Type.subhead, color = p.label2,
            )
            Text(
                if (inUse > 0) "Em uso agora: $inUse núcleos, escolhidos por você ou pelo teste."
                else "Em uso agora: automático, com ${vm.autoThreads} núcleos.",
                style = Type.subhead.copy(fontWeight = FontWeight.Medium), color = p.label,
                modifier = Modifier.padding(top = Dim.m),
            )
            vm.search.value?.let { Outcome(it) }
            if (vm.status.value == BenchStatus.Idle) {
                if (cands.size >= 2) TintedButton("Achar a melhor configuração", vm::findBest, Modifier.fillMaxWidth().padding(top = Dim.l))
                if (inUse > 0) TintedButton("Voltar para o automático", vm::backToAutomatic, Modifier.fillMaxWidth().padding(top = Dim.s))
            }
        }
    }
}

/** What each number of cores wrote, as bars with their words: the chosen one is named, never only marked by color. */
@Composable
private fun Outcome(o: SearchOutcome) {
    val p = LocalPalette.current
    val top = o.scores.maxOf { it.tokensPerSec }
    Column(Modifier.padding(top = Dim.m)) {
        Text(o.text, style = Type.subhead, color = p.label)
        o.scores.forEach { s ->
            Column(Modifier.padding(top = Dim.m).semantics(mergeDescendants = true) {}) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${s.threads} núcleos${if (s.threads == o.picked) " · escolhida" else ""}",
                        style = Type.subhead.copy(fontWeight = if (s.threads == o.picked) FontWeight.SemiBold else FontWeight.Normal),
                        color = p.label, modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(Dim.s))
                    Text("${words(s.tokensPerSec)} palavras por segundo", style = Type.footnote, color = p.label2)
                }
                ProgressBar((s.tokensPerSec / top).toFloat(), Modifier.padding(top = Dim.xs))
            }
        }
    }
}

@Composable
private fun PastResult(r: BenchResult, onDelete: () -> Unit) {
    val p = LocalPalette.current
    val verdict = Pace.verdict(r.tgTps)
    Grouped(Modifier.padding(bottom = Dim.s)) {
        Row(Modifier.padding(start = Dim.l, top = Dim.s, bottom = Dim.s, end = Dim.xs), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text("${r.model} · ${r.quant}", style = Type.headline, color = p.label)
                Text(verdict.title, style = Type.subhead, color = p.label)
                Text(
                    "${words(r.tgTps)} palavras por segundo · ${r.threads} núcleos do processador" +
                        "${if (r.lite) " · Modo leve" else ""} · ${whenText(r.time)}",
                    style = Type.footnote, color = p.label2,
                )
            }
            PlainIconButton(Icons.Rounded.DeleteOutline, "Apagar resultado de ${r.model} ${r.quant}", onDelete, tint = p.label3)
        }
    }
}

@Composable
private fun TestSize(c: BenchConfig, enabled: Boolean, onChange: (BenchConfig) -> Unit) {
    Column(Modifier.padding(horizontal = Dim.l).padding(bottom = Dim.m)) {
        Stepper(
            "Texto lido (em tokens)", "Quanto texto a IA lê antes de responder. Um token é um pedaço de palavra.",
            c.pp, listOf(64, 128, 256, 512, 1024), enabled,
        ) { onChange(c.copy(pp = it)) }
        Stepper(
            "Texto escrito (em tokens)", "Quanto a IA escreve durante a medição. É esta parte que decide o resultado.",
            c.tg, listOf(16, 32, 64, 128, 256), enabled,
        ) { onChange(c.copy(tg = it)) }
        Stepper(
            "Medições", "Quantas vezes medir. Mais vezes dão um resultado mais firme, mas demoram mais.",
            c.reps, listOf(1, 2, 3, 5), enabled,
        ) { onChange(c.copy(reps = it)) }
    }
}

@Composable
private fun Stepper(title: String, explanation: String, value: Int, steps: List<Int>, enabled: Boolean, onChange: (Int) -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.padding(top = Dim.m)) {
        Text(title, style = Type.subhead.copy(fontWeight = FontWeight.Medium), color = p.label)
        Text(explanation, style = Type.footnote, color = p.label2, modifier = Modifier.padding(bottom = Dim.s))
        Segmented(steps, value, { it.toString() }, { if (enabled) onChange(it) })
    }
}
