package app.localllm.ui.screens

import androidx.compose.ui.text.font.FontWeight
import app.localllm.CrashReport
import app.localllm.LocalBottomBar
import app.localllm.LocalLlmApp
import app.localllm.chat.ChatViewModel
import app.localllm.settings.AppSettings
import app.localllm.settings.EngineKind
import app.localllm.settings.ThemeMode
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Palettes
import app.localllm.ui.theme.Type
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

// Options of the simple mode: the value each word stands for.
private val lengths = listOf(256, 1024, 3072)
private val lengthNames = mapOf(256 to "Curta", 1024 to "Média", 3072 to "Longa")
private val styles = listOf(0.3f, 0.7f, 1.0f)
private val styleNames = mapOf(0.3f to "Exata", 0.7f to "Equilibrada", 1.0f to "Criativa")

/** Waits this long after the last key before saving what was typed. */
internal const val SAVE_DELAY_MS = 700L

@Composable
fun SettingsScreen(app: LocalLlmApp, chat: ChatViewModel) {
    val loaded by app.settings.flow.collectAsStateWithLifecycle(null)
    val s = loaded
    if (s == null) { LargeTitle("Ajustes"); return }
    SettingsContent(app, chat, s)
}

@Composable
private fun SettingsContent(app: LocalLlmApp, chat: ChatViewModel, s: AppSettings) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val repo = app.settings
    val conversations by chat.conversations.collectAsStateWithLifecycle()
    val clouds by app.cloud.configs.collectAsStateWithLifecycle()
    var askDelete by remember { mutableStateOf<Int?>(null) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Dim.xxxl + LocalBottomBar.current)) {
        item { LargeTitle("Ajustes") }

        item { SectionHeader("Aparência") }
        item {
            Grouped { ThemePicker(s.theme) { mode -> scope.launch { repo.setTheme(mode) } } }
            SectionFooter("OLED é preto total. Em celulares com esse tipo de tela, gasta menos bateria.")
        }

        item { SectionHeader("Internet") }
        item {
            Grouped {
                SwitchRow(
                    "Economia de dados", s.dataSaver, { v -> scope.launch { repo.setDataSaver(v) } },
                    note = "Baixa as IAs só no Wi-Fi, para não gastar seu plano de dados.",
                    icon = Icons.Rounded.Eco, tint = p.green,
                )
            }
            SectionFooter("O app só usa a internet para baixar uma IA ou para falar com uma IA da nuvem.")
        }

        item { SectionHeader("Respostas") }
        item {
            Grouped {
                Option("Tamanho das respostas", "Respostas mais longas levam mais tempo para ficar prontas.") {
                    val custom = s.maxTokens !in lengths
                    Segmented(
                        lengths + listOfNotNull(s.maxTokens.takeIf { custom }), s.maxTokens,
                        label = { lengthNames[it] ?: "Personalizado" },
                        onSelect = { v -> if (v in lengths) scope.launch { repo.setMaxTokens(v) } },
                    )
                }
                RowSeparator(inset = false)
                Option("Jeito de responder", "Exata muda pouco de uma resposta para outra. Criativa varia mais.") {
                    val current = styles.firstOrNull { abs(it - s.temperature) < 0.01f }
                    Segmented(
                        styles + listOfNotNull(s.temperature.takeIf { current == null }), current ?: s.temperature,
                        label = { styleNames[it] ?: "Personalizado" },
                        onSelect = { v -> if (v in styles) scope.launch { repo.setTemperature(v) } },
                    )
                }
                RowSeparator(inset = false)
                SwitchRow(
                    "Pensar antes de responder", s.think, { v -> scope.launch { repo.setThink(v) } },
                    note = "Respostas mais cuidadosas, e mais demoradas.",
                )
            }
            if (clouds.isNotEmpty()) SectionFooter("Estes três ajustes valem para as IAs do celular. As da nuvem decidem sozinhas.")
        }
        item {
            Grouped(Modifier.padding(top = Dim.l)) {
                PersonalityEditor(s.systemPrompt) { text -> app.appScope.launch { repo.setSystemPrompt(text) } }
            }
        }

        item { SectionHeader("Memória") }
        item {
            Grouped {
                SwitchRow(
                    "Modo leve", s.liteMode, { v -> scope.launch { repo.setLiteMode(v) } },
                    note = "Usa menos memória. As respostas podem demorar mais.",
                )
            }
            SectionFooter("Vale na próxima vez que a IA abrir.")
        }

        if (conversations.isNotEmpty()) {
            item { SectionHeader("Conversas") }
            item {
                Grouped {
                    SettingRow(
                        "Apagar todas as conversas", icon = Icons.Rounded.DeleteSweep, iconTint = p.red,
                        subtitle = if (conversations.size == 1) "Há 1 conversa neste celular." else "Há ${conversations.size} conversas neste celular.",
                        onClick = { askDelete = conversations.size },
                    )
                }
            }
        }

        item { SectionHeader("Ajuda") }
        item { HelpSection(app, s) }

        item {
            Spacer(Modifier.height(Dim.xxl))
            Grouped {
                SwitchRow(
                    "Modo avançado", s.advanced, { v -> scope.launch { repo.setAdvanced(v) } },
                    note = "Mostra opções técnicas, a rapidez da IA e o terminal.",
                    icon = Icons.Rounded.Tune, tint = p.label2,
                )
            }
        }
        if (s.advanced) {
            item { SectionHeader("Opções técnicas") }
            item { TechnicalOptions(app, s) }
        }

        item { SectionHeader("Sobre") }
        item {
            val context = LocalContext.current
            Grouped { InfoRow("Versão", remember { appVersion(context) }) }
            SectionFooter("Um app para conversar com uma IA, no seu celular ou na nuvem.")
        }
    }

    askDelete?.let { count ->
        AppAlert(
            title = if (count == 1) "Apagar a conversa?" else "Apagar $count conversas?",
            message = (if (count == 1) "Ela some deste celular" else "Elas somem deste celular") + " e não dá para desfazer.",
            actions = listOf(
                AlertAction("Cancelar") { askDelete = null },
                AlertAction("Apagar tudo", destructive = true, bold = true) { chat.deleteAll(); askDelete = null },
            ),
            onDismiss = { askDelete = null },
        )
    }
}

/**
 * A switch with one sentence on what it changes. With a big system font the sentence moves under the row,
 * so it can use the full width instead of a narrow column beside the switch.
 */
@Composable
private fun SwitchRow(
    title: String, checked: Boolean, onChange: (Boolean) -> Unit, note: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null, tint: Color? = null,
) {
    if (LocalDensity.current.fontScale <= 1.3f) {
        ToggleRow(title, checked, onChange, subtitle = note, icon = icon, tint = tint)
    } else {
        Column(Modifier.padding(bottom = Dim.m)) {
            ToggleRow(title, checked, onChange, icon = icon, tint = tint)
            Text(note, style = Type.footnote, color = LocalPalette.current.label2, modifier = Modifier.padding(horizontal = Dim.l))
        }
    }
}

/** A setting with a title, its control and one sentence on what it changes. */
@Composable
private fun Option(title: String, note: String, control: @Composable () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.padding(Dim.l)) {
        Text(title, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label)
        Spacer(Modifier.height(Dim.s))
        control()
        Spacer(Modifier.height(Dim.s))
        Text(note, style = Type.footnote, color = p.label2)
    }
}

/**
 * "Como a IA deve agir". Saves a moment after the last key and again when the screen goes away,
 * so fast typing is not lost and the settings file is not written on every letter.
 */
@Composable
private fun PersonalityEditor(initial: String, save: (String) -> Unit) {
    val p = LocalPalette.current
    var text by rememberSaveable { mutableStateOf(initial) }
    var saved by remember { mutableStateOf(initial) }
    val commit by rememberUpdatedState { t: String -> if (t != saved) { saved = t; save(t) } }
    LaunchedEffect(text) { delay(SAVE_DELAY_MS); commit(text) }
    // Read the state itself, not a copy made at the last recomposition: the screen can leave right after a key.
    DisposableEffect(Unit) { onDispose { commit(text) } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { commit(text) }
    val default = remember { AppSettings().systemPrompt }
    val shape = RoundedCornerShape(Dim.radiusS)

    Column(Modifier.padding(Dim.l)) {
        Text("Como a IA deve agir", style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label)
        Text("Escreva como a IA deve responder a você.", style = Type.footnote, color = p.label2)
        Spacer(Modifier.height(Dim.s))
        BasicTextField(
            value = text, onValueChange = { text = it },
            textStyle = Type.body.copy(color = p.label), cursorBrush = SolidColor(p.label),
            modifier = Modifier.fillMaxWidth().semantics { if (text.isEmpty()) contentDescription = "Como a IA deve agir" },
            // The whole box takes the tap, not only the line of text.
            decorationBox = { field ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 120.dp).clip(shape).background(p.fill)
                        .border(1.dp, p.controlEdge, shape).padding(Dim.m),
                ) { field() }
            },
        )
        Spacer(Modifier.height(Dim.xs))
        Text("Exemplo: Responda sempre de forma curta e com exemplos do dia a dia.", style = Type.footnote, color = p.label2)
        if (text != default) LinkButton("Restaurar o padrão", { text = default; commit(default) })
    }
}

@Composable
private fun TechnicalOptions(app: LocalLlmApp, s: AppSettings) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val repo = app.settings
    val device = app.device
    val magnitudeOk = remember { app.engines.magnitude.available }
    val next = "Vale na próxima vez que a IA abrir."
    Grouped {
        Option(
            "Motor",
            "O programa que faz a IA responder. O padrão serve para quase todos os celulares." +
                if (magnitudeOk) "" else " Magnitude não veio neste app, porque ainda não tem suporte oficial ao Android.",
        ) {
            Segmented(
                EngineKind.entries, s.engine,
                label = { if (it == EngineKind.MAGNITUDE) "Magnitude (exp.)" else it.label },
                onSelect = { k -> if (k == EngineKind.LLAMA_CPP || magnitudeOk) scope.launch { repo.setEngine(k) } },
            )
        }
        RowSeparator(inset = false)
        var safe by remember { mutableStateOf(CrashReport.safeCpu(app)) }
        SwitchRow(
            "Modo seguro", safe, { v -> safe = v; CrashReport.setSafeCpu(app, v) },
            note = "Usa só as instruções básicas do processador. Ligue se o app fechar quando a IA responde. Vale depois de fechar e abrir o app.",
        )
        RowSeparator(inset = false)
        Option(
            "Contexto",
            "Quanto da conversa a IA lê de uma vez, em tokens (pedaços de palavras). Auto usa ${device.autoContext(s.liteMode)} tokens neste celular. $next",
        ) {
            Segmented(
                listOf(0, 1024, 2048, 4096), s.contextSize,
                label = { if (it == 0) "Auto" else "${it / 1024}K" },
                onSelect = { v -> scope.launch { repo.setContextSize(v) } },
            )
        }
        RowSeparator(inset = false)
        SliderOption("Temperatura exata", s.temperature, 0f..1.5f, Fmt.dec(s.temperature),
            "Mais baixa deixa as respostas mais previsíveis. Mais alta, mais variadas.") { v -> scope.launch { repo.setTemperature(v) } }
        RowSeparator(inset = false)
        SliderOption("Tamanho máximo da resposta", s.maxTokens.toFloat(), 64f..4096f, "${s.maxTokens} tokens",
            "O limite de uma resposta. Um token é um pedaço de palavra.") { v -> scope.launch { repo.setMaxTokens(v.toInt()) } }
        RowSeparator(inset = false)
        Option(
            "Núcleos do processador",
            "Quantos núcleos a IA usa. Auto escolhe os mais rápidos: ${device.inferenceThreads} neste celular. $next",
        ) {
            val options = (listOf(0, 2, 4, 6).filter { it == 0 || it <= device.cores } + s.threads).distinct().sorted()
            Segmented(options, s.threads, label = { if (it == 0) "Auto" else "$it" }, onSelect = { v -> scope.launch { repo.setThreads(v) } })
        }
        RowSeparator(inset = false)
        Column(Modifier.padding(vertical = Dim.xs)) {
            InfoRow("Memória", Fmt.gb1(device.totalRamGb))
            InfoRow("Núcleos", "${device.cores} (${device.bigCores} rápidos)")
            InfoRow(
                "Aceleração ARM",
                listOfNotNull("dotprod".takeIf { device.hasDotProd }, "i8mm".takeIf { device.hasI8mm }).joinToString().ifEmpty { "básica (NEON)" },
            )
            InfoRow("Motor", "llama.cpp b13518 (CPU)")
        }
    }
    SectionFooter("Dados do celular, lidos uma vez quando o app abre.")
}

@Composable
private fun SliderOption(
    title: String, value: Float, range: ClosedFloatingPointRange<Float>, valueLabel: String, note: String, onChange: (Float) -> Unit,
) {
    val p = LocalPalette.current
    var local by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(Dim.l)) {
        Row {
            Text(title, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(Dim.s))
            Text(valueLabel, style = Type.body, color = p.label2)
        }
        AppSlider(local, { local = it }, { onChange(local) }, range, title, valueLabel)
        Text(note, style = Type.footnote, color = p.label2)
    }
}

/** The four themes, four to a row; two to a row when a name would not fit (big system font, narrow screen). */
@Composable
private fun ThemePicker(selected: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val widest = remember(density) {
        ThemeMode.entries.maxOf { measurer.measure(it.label, Type.footnote, softWrap = false, maxLines = 1).size.width }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(Dim.l)) {
        val gap = Dim.m
        val perRow = with(density) { if (widest + 2 * Dim.xs.toPx() <= ((maxWidth - gap * 3) / 4).toPx()) 4 else 2 }
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            ThemeMode.entries.chunked(perRow).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { mode ->
                        ThemeSwatch(mode, mode == selected, if (perRow == 4) 0.62f else 1.5f, Modifier.weight(1f)) { onSelect(mode) }
                    }
                    repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun ThemeSwatch(mode: ThemeMode, selected: Boolean, ratio: Float, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val sp = Palettes.of(mode)
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }.padding(horizontal = Dim.xs, vertical = Dim.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Mini preview of the theme: its background, glow, a glass panel and the accent.
        val shape = RoundedCornerShape(12.dp)
        Box(
            Modifier.fillMaxWidth().aspectRatio(ratio).clip(shape).background(sp.background)
                .then(
                    if (sp.ambientAlpha > 0f) Modifier.background(
                        Brush.radialGradient(listOf(sp.ambientA.copy(alpha = sp.ambientAlpha * 1.6f), Color.Transparent))
                    ) else Modifier
                )
                .border(if (selected) 2.dp else 1.dp, if (selected) p.accent else p.separator, shape)
                .padding(6.dp),
        ) {
            Column(Modifier.align(Alignment.BottomCenter), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().wrapContentWidth(Alignment.End)) {
                    Box(Modifier.fillMaxWidth(0.6f).height(6.dp).clip(CircleShape).background(sp.userBubble))
                }
                Box(Modifier.fillMaxWidth(0.8f).height(5.dp).clip(CircleShape).background(sp.label2.copy(alpha = 0.5f)))
                Box(
                    Modifier.fillMaxWidth().height(14.dp).clip(CircleShape).background(sp.cell)
                        .border(1.dp, sp.borderTop, CircleShape)
                ) { Box(Modifier.align(Alignment.CenterEnd).padding(2.dp).size(10.dp).clip(CircleShape).background(sp.accentFill)) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(mode.label, style = Type.footnote, color = p.label, softWrap = false)
        Icon(
            if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
            tint = if (selected) p.accent else p.label2, modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun InfoRow(title: String, value: String) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = Dim.l, vertical = 10.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = Type.body, color = p.label, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(Dim.s))
        Text(value, style = Type.body, color = p.label2)
    }
}
