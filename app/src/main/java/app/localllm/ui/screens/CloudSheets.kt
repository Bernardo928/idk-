package app.localllm.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.cloud.Provider
import app.localllm.models.ModelsViewModel
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import kotlinx.coroutines.launch

/** Who runs the service, as a person knows it. */
private val Provider.company get() = when (this) {
    Provider.CLAUDE -> "Anthropic"
    Provider.OPENAI -> "OpenAI"
    Provider.GEMINI -> "Google"
    else -> label
}

/** "da Anthropic", "do Google": the company with the right article. */
private val Provider.fromCompany get() = if (this == Provider.GEMINI) "do $company" else "da $company"

/** Services a first-time user may meet; the others (and the address of the server) are advanced. */
private fun Provider.simple() = this == Provider.CLAUDE || this == Provider.OPENAI || this == Provider.GEMINI

/** The cloud block of the AI list: one sentence about what it means, then one row per service. */
@Composable
internal fun CloudSection(vm: ModelsViewModel, advanced: Boolean, openChat: () -> Unit) {
    val p = LocalPalette.current
    val sheets = LocalSheets.current
    val clouds by vm.cloudConfigs.collectAsStateWithLifecycle()
    SectionHeader("Na nuvem")
    Text(
        "Na nuvem, quem responde é o computador de uma empresa. Suas mensagens saem do celular, precisa de internet " +
            "e o uso costuma ser pago direto à empresa.",
        style = Type.subhead, color = p.label2,
        modifier = Modifier.padding(start = Dim.xl, end = Dim.xl, bottom = Dim.s),
    )
    Grouped {
        Provider.entries.filter { advanced || it.simple() }.forEachIndexed { i, prov ->
            if (i > 0) RowSeparator()
            val anchor = rememberAnchor()
            val cfg = clouds[prov]
            val on = cfg?.model != null && vm.isConnected(prov)
            Box(Modifier.anchor(anchor)) {
                SettingRow(
                    title = prov.label,
                    subtitle = if (on) (if (advanced) "Conectada · ${cfg!!.model}" else "Conectada") else if (prov == Provider.OLLAMA) "Servidor no seu PC, pela rede local" else "Toque para conectar",
                    icon = if (prov == Provider.OLLAMA) Icons.Rounded.Computer else Icons.Rounded.Cloud,
                    iconTint = if (on) p.label else p.label2,
                    onClick = { sheets.open(anchor.rect) { close -> CloudSheet(vm, prov, close, openChat) } },
                ) { Icon(Icons.Rounded.ChevronRight, null, tint = p.label3) }
            }
        }
    }
}

/** Text a person can act on, from what the connection said. Never a code. */
private fun keyProblem(raw: String): Pair<String, String> = when {
    "chave inválida" in raw -> "A chave não foi aceita" to "Confira se copiou a chave inteira, sem espaços, e tente de novo."
    "sem créditos" in raw -> "A conta está sem saldo" to "Adicione créditos no site da empresa e tente de novo."
    "limite de uso" in raw -> "Limite de uso atingido" to "Tente de novo em instantes."
    "Sem internet" in raw -> "Sem internet" to "Confira a conexão do celular e tente de novo."
    "instável" in raw -> "O serviço está instável" to "Tente de novo daqui a pouco."
    "Cole a chave" in raw -> "Falta a chave" to "Cole a chave no campo acima e toque em Conectar."
    else -> "Não foi possível conectar" to raw
}

/** Connect a cloud service: the key (or the address, for a server of your own), then pick the AI that answers. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CloudSheet(
    vm: ModelsViewModel,
    provider: Provider,
    close: () -> Unit,
    openChat: () -> Unit,
    connect: suspend (Provider, String, String?) -> String? = vm::connect,
) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val configs by vm.cloudConfigs.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val advanced = settings?.advanced == true
    val cfg = configs[provider]
    val connected = cfg?.model != null && vm.isConnected(provider)
    // Only advanced users change the address; Claude has none to change.
    val showBase = advanced && provider != Provider.CLAUDE
    var key by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    var base by remember { mutableStateOf(if (showBase) vm.baseUrl(provider) else "") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tested by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = Dim.l)) {
        SheetHeader(provider.label, close)
        val pad = Modifier.padding(horizontal = Dim.xl)
        if (provider == Provider.OLLAMA) {
            Text(
                "Use as IAs do Ollama que rodam no seu PC. O celular e o PC precisam estar na mesma rede. " +
                    "No PC, inicie o Ollama com OLLAMA_HOST=0.0.0.0.",
                style = Type.subhead, color = p.label2, modifier = pad.padding(vertical = Dim.s),
            )
        } else {
            Text(
                "Aqui quem responde é o computador ${provider.fromCompany}. Suas mensagens saem do celular e vão para a empresa, " +
                    "então precisa de internet. O uso costuma ser pago à parte, direto à empresa, mesmo que você já assine o app dela.",
                style = Type.subhead, color = p.label2, modifier = pad.padding(vertical = Dim.s),
            )
            Text(
                "Como conseguir a chave", style = Type.headline, color = p.label,
                modifier = pad.padding(top = Dim.m).semantics { heading() },
            )
            Text(
                "A chave é um código que a empresa te dá, como uma senha. Ela fica guardada só neste celular.",
                style = Type.subhead, color = p.label2, modifier = pad.padding(top = Dim.xs, bottom = Dim.s),
            )
            listOf(
                "Abra o site ${provider.fromCompany} (botão abaixo) e entre na sua conta. Se não tiver, crie uma.",
                "Procure a parte de chaves de acesso (o nome pode vir em inglês: keys) e crie uma chave nova.",
                "Copie a chave e cole no campo abaixo.",
                "Toque em Conectar. A chave é testada na hora.",
            ).forEachIndexed { i, step ->
                Row(pad.padding(vertical = 2.dp)) {
                    Text("${i + 1}.", style = Type.subhead, color = p.label, modifier = Modifier.padding(end = Dim.xs).widthIn(min = 16.dp))
                    Text(step, style = Type.subhead, color = p.label)
                }
            }
            LinkButton(
                "Abrir o site ${provider.fromCompany}", { uri.openUri("https://${provider.keyUrl}") },
                Modifier.padding(horizontal = Dim.m), icon = Icons.Rounded.OpenInBrowser,
            )
            Text("Sua chave", style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label3, modifier = pad.padding(top = Dim.s, bottom = Dim.xs))
            Row(Modifier.padding(start = Dim.l, end = Dim.s), verticalAlignment = Alignment.CenterVertically) {
                Field(
                    key, { key = it },
                    if (connected) "Chave salva. Cole outra para trocar" else "Cole a chave aqui",
                    Modifier.weight(1f), secret = true, reveal = shown,
                )
                PlainIconButton(
                    if (shown) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    if (shown) "Esconder a chave" else "Mostrar a chave",
                    { shown = !shown }, tint = p.label,
                )
            }
        }
        if (showBase) {
            Text(
                if (provider == Provider.OLLAMA) "Endereço do servidor" else "Endereço personalizado (opcional)",
                style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label3,
                modifier = pad.padding(top = Dim.m, bottom = Dim.xs),
            )
            Field(base, { base = it }, "http://IP-do-PC:11434/v1", Modifier.padding(horizontal = Dim.l))
        }
        Spacer(Modifier.height(Dim.m))
        FlowRow(Modifier.padding(horizontal = Dim.l), horizontalArrangement = Arrangement.spacedBy(Dim.s), verticalArrangement = Arrangement.spacedBy(Dim.s)) {
            FilledButton(
                if (busy) "Testando…" else if (connected) "Atualizar" else "Conectar",
                {
                    busy = true; error = null; tested = false
                    scope.launch {
                        error = connect(provider, key, base.takeIf { showBase })
                        tested = error == null
                        busy = false
                        if (error == null) key = ""
                    }
                },
                if (connected) Modifier else Modifier.fillMaxWidth(),
                enabled = !busy,
            )
            if (connected) TintedButton("Desconectar", { vm.disconnect(provider); close() })
        }

        // The result of the test, in words; read aloud when it appears.
        Column(Modifier.padding(horizontal = Dim.l, vertical = Dim.s).semantics { liveRegion = LiveRegionMode.Polite }) {
            val err = error
            if (err != null) {
                val (title, message) = keyProblem(err)
                Notice(Icons.Rounded.ErrorOutline, title, message)
            } else if (tested) {
                val n = cfg?.models?.size ?: 0
                Notice(
                    Icons.Rounded.CheckCircle, "Chave aceita",
                    if (!advanced) "Tudo certo. Já pode conversar." else if (n > 0) "Tudo certo. Encontramos $n IAs. Escolha uma abaixo." else "Tudo certo.",
                )
            } else if (connected && provider.needsKey) {
                Text("Conectada. A chave está guardada neste celular.", style = Type.footnote, color = p.label2)
            }
        }

        if (connected && cfg != null && cfg.models.isNotEmpty()) {
            val names: @Composable () -> Unit = {
                // The one in use comes first: some services list hundreds.
                (listOfNotNull(cfg.model) + cfg.models).distinct().take(60).forEach { id ->
                    val on = id == cfg.model
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = Dim.touch)
                            .selectable(on, role = Role.RadioButton) { vm.chooseCloud(provider, id); close(); openChat() }
                            .padding(horizontal = Dim.xl, vertical = Dim.s),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(id, style = Type.body, color = p.label, modifier = Modifier.weight(1f))
                        if (on) Icon(Icons.Rounded.Check, null, tint = p.label)
                    }
                }
            }
            if (advanced) {
                Text(
                    "Modelo", style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label3,
                    modifier = pad.padding(top = Dim.l, bottom = Dim.xs).semantics { heading() },
                )
                names()
            } else {
                // The names mean nothing to most people: one is already picked, the rest wait behind a tap.
                FilledButton(
                    "Conversar", { cfg.model?.let { vm.chooseCloud(provider, it) }; close(); openChat() },
                    Modifier.padding(horizontal = Dim.l).fillMaxWidth(),
                )
                Expandable("Escolher outra IA", subtitle = "Uma já foi escolhida para você.") { names() }
            }
            if (provider == Provider.CLAUDE) Text(
                "Se a IA escolhida recusar uma mensagem, o Claude tenta outra sozinho.",
                style = Type.caption, color = p.label3, modifier = pad.padding(vertical = Dim.s),
            )
        }
    }
}
