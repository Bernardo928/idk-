package app.localllm.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.LocalBottomBar
import app.localllm.bench.BenchConfig
import app.localllm.bench.BenchResult
import app.localllm.bench.BenchViewModel
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import java.text.DateFormat
import java.util.Date

/** Speed test: prompt processing (pp) and generation (tg) in tokens per second, like llama-bench. */
@Composable
fun BenchScreen(vm: BenchViewModel, openModels: () -> Unit) {
    val p = LocalPalette.current
    val installed by vm.installed.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val running by vm.running
    val sheets = LocalSheets.current
    val pickAnchor = rememberAnchor()
    var advanced by rememberSaveable { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val model = installed.firstOrNull { it.id == vm.selected.value } ?: installed.firstOrNull()

    // The test takes minutes; the screen must not sleep mid-run.
    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Dim.xxl + LocalBottomBar.current)) {
        item(key = "title") { LargeTitle("Benchmark") }

        item(key = "device") {
            SectionHeader("Este aparelho")
            Grouped {
                InfoLine("Modelo", vm.deviceName)
                RowSeparator(inset = false)
                InfoLine("Sistema", vm.androidVersion)
                RowSeparator(inset = false)
                InfoLine("Memória", "${Fmt.gb1(vm.device.totalRamGb)} de RAM")
                RowSeparator(inset = false)
                InfoLine("Processador", "${vm.device.cores} núcleos · ${vm.device.bigCores} rápidos · ${vm.device.inferenceThreads} threads")
            }
        }

        item(key = "run") {
            SectionHeader("Teste")
            Grouped {
                if (model == null) {
                    Text(
                        "Instale um modelo para medir a velocidade deste celular.", style = Type.body, color = p.label2,
                        modifier = Modifier.padding(Dim.l),
                    )
                } else {
                    SettingRow(
                        title = model.spec.name,
                        subtitle = "${model.quant.type} · ${Fmt.gb(model.quant.sizeBytes)}",
                        icon = Icons.Rounded.AutoAwesome, iconTint = p.label,
                        onClick = if (installed.size > 1 && !running) ({
                            sheets.open(pickAnchor.rect) { close ->
                                Column(Modifier.padding(vertical = Dim.l)) {
                                    Text("Modelo para testar", style = Type.title3, color = p.label, modifier = Modifier.padding(horizontal = Dim.xl, vertical = Dim.s))
                                    installed.forEach { m ->
                                        SettingRow(m.spec.name, subtitle = "${m.quant.type} · ${Fmt.gb(m.quant.sizeBytes)}", onClick = {
                                            vm.selected.value = m.id; close()
                                        }) { if (m.id == model.id) Icon(Icons.Rounded.Check, "Selecionado", tint = p.label) }
                                    }
                                }
                            }
                        }) else null,
                    ) { if (installed.size > 1) Icon(Icons.Rounded.UnfoldMore, "Trocar modelo", tint = p.label2, modifier = Modifier.anchor(pickAnchor)) }
                    RowSeparator(inset = false)
                    SettingRow("Ajustes avançados", subtitle = vm.config.value.let { "PP ${it.pp} · TG ${it.tg} · ${it.reps} repetições" }, onClick = { advanced = !advanced }) {
                        Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = p.label2)
                    }
                    AnimatedVisibility(advanced) { Advanced(vm.config.value, enabled = !running) { vm.config.value = it } }
                }
            }
            Column(Modifier.padding(horizontal = Dim.l).padding(top = Dim.l), horizontalAlignment = Alignment.CenterHorizontally) {
                when {
                    model == null -> FilledButton("Ver modelos", openModels, Modifier.fillMaxWidth())
                    running -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = p.label, strokeWidth = 2.dp, trackColor = p.fill)
                            Spacer(Modifier.width(Dim.m))
                            Text("Rodando o teste…", style = Type.headline, color = p.label)
                        }
                        Spacer(Modifier.height(Dim.xs))
                        Text("Mantenha esta tela aberta.", style = Type.footnote, color = p.label2, textAlign = TextAlign.Center)
                    }
                    else -> FilledButton("Iniciar teste", vm::run, Modifier.fillMaxWidth())
                }
                vm.error.value?.let {
                    Spacer(Modifier.height(Dim.s))
                    Text(it, style = Type.footnote, color = p.red, textAlign = TextAlign.Center)
                }
            }
        }

        item(key = "results-h") {
            Row(Modifier.fillMaxWidth().padding(end = Dim.s), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.weight(1f)) { SectionHeader("Resultados") }
                if (results.isNotEmpty()) Text(
                    "Limpar tudo", style = Type.subhead, color = p.red,
                    modifier = Modifier.springClick { confirmClear = true }.padding(horizontal = Dim.m, vertical = Dim.s),
                )
            }
        }
        if (results.isEmpty()) item(key = "none") {
            Text(
                "Nenhum teste ainda. PP mede a leitura do prompt; TG mede a escrita da resposta.",
                style = Type.footnote, color = p.label3, modifier = Modifier.padding(horizontal = Dim.xl),
            )
        }
        items(results, key = { it.time }) { r -> ResultCard(r) { vm.remove(r) } }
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
private fun InfoLine(title: String, value: String) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = Dim.l, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = Type.body, color = p.label)
        Spacer(Modifier.width(Dim.m))
        Text(value, style = Type.body, color = p.label2, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Advanced(c: BenchConfig, enabled: Boolean, onChange: (BenchConfig) -> Unit) {
    Column(Modifier.padding(horizontal = Dim.l).padding(bottom = Dim.m)) {
        Stepper("Tokens do prompt (PP)", c.pp, listOf(64, 128, 256, 512, 1024), enabled) { onChange(c.copy(pp = it)) }
        Stepper("Tokens gerados (TG)", c.tg, listOf(16, 32, 64, 128, 256), enabled) { onChange(c.copy(tg = it)) }
        Stepper("Repetições", c.reps, listOf(1, 2, 3, 5), enabled) { onChange(c.copy(reps = it)) }
    }
}

@Composable
private fun Stepper(title: String, value: Int, steps: List<Int>, enabled: Boolean, onChange: (Int) -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.padding(top = Dim.s)) {
        Text(title, style = Type.footnote, color = p.label2, modifier = Modifier.padding(bottom = Dim.xs))
        Segmented(steps, value, { it.toString() }, { if (enabled) onChange(it) })
    }
}

@Composable
private fun ResultCard(r: BenchResult, onDelete: () -> Unit) {
    val p = LocalPalette.current
    Grouped(Modifier.padding(bottom = Dim.m)) {
        Column(Modifier.padding(Dim.l)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${r.model} · ${r.quant}", style = Type.headline, color = p.label)
                    Text(
                        "${Fmt.gb(r.sizeBytes)} · ${Fmt.params(r.params)} parâmetros",
                        style = Type.footnote, color = p.label2,
                    )
                }
                PlainIconButton(Icons.Rounded.DeleteOutline, "Apagar resultado", onDelete, tint = p.label3)
            }
            Spacer(Modifier.height(Dim.m))
            Row {
                Metric("Prompt", r.ppTps, r.ppSd, Modifier.weight(1f))
                Spacer(Modifier.width(Dim.m))
                Metric("Geração", r.tgTps, r.tgSd, Modifier.weight(1f))
            }
            Spacer(Modifier.height(Dim.m))
            Text(
                "PP: ${r.pp} • TG: ${r.tg} • Rep: ${r.reps} • ${r.threads} threads${if (r.lite) " • Lite" else ""}",
                style = Type.caption, color = p.label3,
            )
            Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(r.time)), style = Type.caption, color = p.label3)
        }
    }
}

@Composable
private fun Metric(label: String, tps: Double, sd: Double, modifier: Modifier) {
    val p = LocalPalette.current
    Column(modifier) {
        Text(label, style = Type.footnote, color = p.label2)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(Fmt.dec(tps.toFloat(), 1), style = Type.title2.copy(fontWeight = FontWeight.SemiBold), color = p.label)
            Spacer(Modifier.width(4.dp))
            Text("t/s", style = Type.footnote, color = p.label2, modifier = Modifier.padding(bottom = 3.dp))
        }
        Text("± ${Fmt.dec(sd.toFloat(), 1)}", style = Type.caption, color = p.label3)
    }
}
