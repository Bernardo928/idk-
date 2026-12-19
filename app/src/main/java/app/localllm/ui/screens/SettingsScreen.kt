package app.localllm.ui.screens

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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.LocalLlmApp
import app.localllm.settings.AppSettings
import app.localllm.settings.EngineKind
import app.localllm.settings.ThemeMode
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Palettes
import app.localllm.ui.theme.Type
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(app: LocalLlmApp) {
    val p = LocalPalette.current
    val s by app.settings.flow.collectAsStateWithLifecycle(AppSettings())
    val scope = rememberCoroutineScope()
    val repo = app.settings
    val device = app.device
    val magnitudeOk = remember { app.engines.magnitude.available }

    LazyColumn(Modifier.fillMaxSize().background(p.background), contentPadding = PaddingValues(bottom = Dim.xxxl)) {
        item { LargeTitle("Ajustes") }

        // Appearance
        item { SectionHeader("Aparência") }
        item {
            Grouped {
                Row(Modifier.fillMaxWidth().padding(Dim.l), horizontalArrangement = Arrangement.spacedBy(Dim.m)) {
                    ThemeMode.entries.forEach { mode ->
                        ThemeSwatch(mode, selected = s.theme == mode, Modifier.weight(1f)) {
                            scope.launch { repo.setTheme(mode) }
                        }
                    }
                }
            }
            SectionFooter("OLED usa preto puro: os pixels apagam e a bateria dura mais em telas OLED/AMOLED.")
        }

        // Data
        item { SectionHeader("Dados") }
        item {
            Grouped {
                SettingRow(
                    "Economia de dados", icon = Icons.Rounded.Eco, iconTint = p.green,
                    subtitle = if (s.dataSaver) "Ligada" else "Desligada",
                ) { Toggle(s.dataSaver, { v -> scope.launch { repo.setDataSaver(v) } }, "Economia de dados") }
            }
            SectionFooter(
                "Com a folha verde ligada, modelos só baixam no Wi-Fi (o app pergunta antes de usar dados móveis). " +
                    "O app não faz nenhum acesso à rede sozinho."
            )
        }

        // Performance
        item { SectionHeader("Desempenho") }
        item {
            Grouped {
                SettingRow(
                    "Modo leve", icon = Icons.Rounded.Speed, iconTint = Color(0xFFFF9F0A),
                    subtitle = "Para celulares com pouca RAM",
                ) { Toggle(s.liteMode, { v -> scope.launch { repo.setLiteMode(v) } }, "Modo leve") }
                RowSeparator()
                Column(Modifier.padding(Dim.l)) {
                    Text("Motor de inferência", style = Type.body, color = p.label)
                    Spacer(Modifier.height(Dim.s))
                    Segmented(
                        EngineKind.entries, s.engine,
                        label = { if (it == EngineKind.MAGNITUDE) "Magnitude (exp.)" else it.label },
                        onSelect = { k -> if (k == EngineKind.LLAMA_CPP || magnitudeOk) scope.launch { repo.setEngine(k) } },
                    )
                    if (!magnitudeOk) {
                        Spacer(Modifier.height(Dim.xs))
                        Text(
                            "Magnitude não veio neste APK: ele ainda não tem suporte oficial a Android.",
                            style = Type.footnote, color = p.label2,
                        )
                    }
                }
                RowSeparator(inset = false)
                Column(Modifier.padding(Dim.l)) {
                    Text("Contexto (memória da conversa)", style = Type.body, color = p.label)
                    Spacer(Modifier.height(Dim.s))
                    Segmented(
                        listOf(0, 1024, 2048, 4096), s.contextSize,
                        label = { if (it == 0) "Auto" else "${it / 1024}K" },
                        onSelect = { v -> scope.launch { repo.setContextSize(v) } },
                    )
                    Spacer(Modifier.height(Dim.xs))
                    Text(
                        "Auto = ${device.autoContext(s.liteMode)} tokens neste aparelho.",
                        style = Type.footnote, color = p.label2,
                    )
                }
                RowSeparator(inset = false)
                SliderRow("Temperatura", s.temperature, 0f..1.5f, "%.2f".format(s.temperature)) { v ->
                    scope.launch { repo.setTemperature(v) }
                }
                RowSeparator(inset = false)
                SliderRow("Tamanho máximo da resposta", s.maxTokens.toFloat(), 64f..2048f, "${s.maxTokens} tokens") { v ->
                    scope.launch { repo.setMaxTokens(v.toInt()) }
                }
            }
            SectionFooter(
                "Modo leve: lê os pesos do armazenamento sob demanda, guarda a memória da conversa em 8 bits, " +
                    "usa contexto menor e escolhe quantizações menores. Fica um pouco mais lento, mas cabe em menos RAM."
            )
        }

        // Conversation
        item { SectionHeader("Conversa") }
        item {
            var text by remember(s.systemPrompt) { mutableStateOf(s.systemPrompt) }
            Grouped {
                Box(Modifier.padding(Dim.l)) {
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = Type.body.copy(color = p.label),
                        cursorBrush = SolidColor(p.accent),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp)
                            .semantics { contentDescription = "Prompt de sistema" },
                    )
                }
                if (text != s.systemPrompt) {
                    Row(Modifier.padding(start = Dim.l, end = Dim.l, bottom = Dim.l)) {
                        FilledButton("Salvar", { scope.launch { repo.setSystemPrompt(text) } })
                    }
                }
            }
            SectionFooter("Prompt de sistema padrão. Cada modelo pode ter o seu: no terminal, use set system <texto>.")
        }

        // About
        item { SectionHeader("Sobre este aparelho") }
        item {
            Grouped {
                InfoRow("RAM", "%.1f GB".format(device.totalRamGb))
                RowSeparator(inset = false)
                InfoRow("Núcleos", "${device.cores} (${device.bigCores} rápidos usados)")
                RowSeparator(inset = false)
                InfoRow("Aceleração ARM", listOfNotNull("dotprod".takeIf { device.hasDotProd }, "i8mm".takeIf { device.hasI8mm }).joinToString().ifEmpty { "básica (NEON)" })
                RowSeparator(inset = false)
                InfoRow("Motor", "llama.cpp b13518 (CPU)")
            }
            SectionFooter("Tudo roda offline no seu celular. Nenhuma conversa sai do aparelho.")
        }
    }
}

@Composable
private fun ThemeSwatch(mode: ThemeMode, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalPalette.current
    val sp = Palettes.of(mode)
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }.padding(vertical = Dim.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.62f).clip(RoundedCornerShape(10.dp)).background(sp.background)
                .border(if (selected) 2.5.dp else 1.dp, if (selected) p.accent else p.separator, RoundedCornerShape(10.dp))
                .padding(6.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth(0.7f).height(6.dp).clip(CircleShape).background(sp.botBubble))
                Box(Modifier.fillMaxWidth().wrapContentWidth(Alignment.End)) {
                    Box(Modifier.fillMaxWidth(0.6f).height(6.dp).clip(CircleShape).background(sp.userBubble))
                }
                Box(Modifier.fillMaxWidth(0.8f).height(6.dp).clip(CircleShape).background(sp.cell))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(mode.label, style = Type.footnote, color = p.label)
        Icon(
            if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
            tint = if (selected) p.accent else p.label2, modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, valueLabel: String, onChange: (Float) -> Unit) {
    val p = LocalPalette.current
    var local by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(horizontal = Dim.l, vertical = Dim.m)) {
        Row {
            Text(title, style = Type.body, color = p.label, modifier = Modifier.weight(1f))
            Text(valueLabel, style = Type.body, color = p.label2)
        }
        Slider(
            value = local, onValueChange = { local = it }, onValueChangeFinished = { onChange(local) },
            valueRange = range,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = p.accent, inactiveTrackColor = p.fill),
        )
    }
}

@Composable
private fun InfoRow(title: String, value: String) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = Dim.l, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = Type.body, color = p.label, modifier = Modifier.weight(1f))
        Text(value, style = Type.body, color = p.label2)
    }
}
