package app.localllm.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.cloud.Provider
import app.localllm.models.*
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import kotlinx.coroutines.launch

/** Search Hugging Face (GGUF repos) or the Ollama library, pick a file, download it. */
@Composable
fun HubSheet(vm: ModelsViewModel, close: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(HubSource.HF) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<HubModel>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<HubModel?>(null) }
    var files by remember { mutableStateOf<List<HubFile>?>(null) }

    fun search() {
        if (query.isBlank()) return
        loading = true; error = null; open = null
        scope.launch {
            try {
                results = if (source == HubSource.HF) Hub.searchHf(query) else Hub.searchOllama(query)
            } catch (e: Exception) {
                error = e.message ?: "Falha na busca"
            } finally { loading = false }
        }
    }
    fun openModel(m: HubModel) {
        open = m; files = null; error = null; loading = true
        scope.launch {
            try { files = Hub.files(m) } catch (e: Exception) { error = e.message ?: "Falha ao listar arquivos" } finally { loading = false }
        }
    }
    LaunchedEffect(source) {
        results = if (source == HubSource.OLLAMA && query.isBlank()) Hub.ollamaPicks else null
        open = null
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = Dim.l)) {
        val m = open
        if (m == null) {
            Text("Buscar modelos", style = Type.title3, color = p.label, modifier = Modifier.padding(horizontal = Dim.xl))
            Spacer(Modifier.height(Dim.m))
            Segmented(HubSource.entries, source, { it.label }, { source = it }, Modifier.padding(horizontal = Dim.l))
            Spacer(Modifier.height(Dim.s))
            Field(
                query, { query = it },
                if (source == HubSource.HF) "Nome do modelo, ex.: qwen gguf" else "Nome na biblioteca, ex.: llama3.2",
                Modifier.padding(horizontal = Dim.l), leading = Icons.Rounded.Search, onDone = ::search,
            )
        } else {
            Row(Modifier.padding(horizontal = Dim.s), verticalAlignment = Alignment.CenterVertically) {
                PlainIconButton(Icons.Rounded.ChevronLeft, "Voltar", { open = null; error = null }, tint = p.label)
                Column(Modifier.weight(1f)) {
                    Text(m.author, style = Type.caption2, color = p.label2)
                    Text(m.name, style = Type.headline, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(Dim.s))
        when {
            loading -> Box(Modifier.fillMaxWidth().padding(Dim.xl), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp), color = p.label, strokeWidth = 2.dp, trackColor = p.fill)
            }
            error != null -> Text(error!!, style = Type.footnote, color = p.red, modifier = Modifier.padding(horizontal = Dim.xl, vertical = Dim.m))
            m == null -> {
                val list = results
                if (list != null && list.isEmpty()) Text("Nada encontrado.", style = Type.body, color = p.label2, modifier = Modifier.padding(Dim.xl))
                list?.forEach { r -> HubRow(r) { openModel(r) } }
            }
            else -> FileList(vm, m, files.orEmpty())
        }
        if (m == null) Text(
            "Arquivos GGUF rodam no celular com llama.cpp. Downloads seguem a economia de dados.",
            style = Type.caption, color = p.label3, modifier = Modifier.padding(horizontal = Dim.xl, vertical = Dim.s),
        )
    }
}

/** Result row like the model lists of PocketPal: author, name, then downloads and likes. */
@Composable
private fun HubRow(m: HubModel, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().springClick(pressedScale = 0.96f, onClick = onClick).padding(horizontal = Dim.xl, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(m.author, style = Type.caption2, color = p.label2, maxLines = 1)
            Text(m.name, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                m.downloads?.let {
                    Icon(Icons.Rounded.Download, null, tint = p.label3, modifier = Modifier.size(13.dp))
                    Text(" ${Fmt.count(it)}   ", style = Type.caption, color = p.label3)
                }
                m.likes?.let {
                    Icon(Icons.Rounded.FavoriteBorder, null, tint = p.label3, modifier = Modifier.size(13.dp))
                    Text(" ${Fmt.count(it)}   ", style = Type.caption, color = p.label3)
                }
                m.note?.let { Text(it, style = Type.caption, color = p.label3, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = p.label3)
    }
}

@Composable
private fun FileList(vm: ModelsViewModel, m: HubModel, files: List<HubFile>) {
    val p = LocalPalette.current
    if (files.isEmpty()) {
        Text("Nenhum arquivo GGUF neste repositório.", style = Type.body, color = p.label2, modifier = Modifier.padding(Dim.xl))
        return
    }
    val best = remember(files) { vm.bestHub(files) }
    files.forEach { f ->
        val id = remember(f) { Hub.toSpec(m, f).first.id }
        val st by remember(id) { vm.state(id) }.collectAsStateWithLifecycle(DownloadState.Idle)
        val fits = remember(f) { vm.fitsHub(f) }
        Row(
            Modifier.fillMaxWidth().springClick(pressedScale = 0.96f, enabled = st !is DownloadState.Running) { vm.installHub(m, f) }
                .padding(horizontal = Dim.xl, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.quant?.label ?: f.label, style = Type.body, color = if (fits) p.label else p.label2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (f == best) { Spacer(Modifier.width(Dim.s)); BestBadge() }
                }
                val s = st
                Text(
                    when (s) {
                        is DownloadState.Running -> "Baixando… ${(s.fraction * 100).toInt()}%"
                        is DownloadState.WaitingWifi -> "Esperando Wi-Fi"
                        is DownloadState.Failed -> "Falhou: ${s.message}"
                        else -> "${Fmt.gb(f.sizeBytes)} · " + if (fits) (f.quant?.note ?: "GGUF") else "Não cabe na RAM deste celular"
                    },
                    style = Type.footnote, color = if (!fits || s is DownloadState.Failed) p.red else p.label2,
                )
                if (s is DownloadState.Running) { Spacer(Modifier.height(4.dp)); ProgressBar(s.fraction) }
            }
            Spacer(Modifier.width(Dim.s))
            Text("Instalar?", style = Type.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label)
        }
    }
}

/** Connect a cloud service: API key (or address for Ollama), then pick a model. */
@Composable
fun CloudSheet(vm: ModelsViewModel, provider: Provider, close: () -> Unit, openChat: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    val configs by vm.cloudConfigs.collectAsStateWithLifecycle()
    val cfg = configs[provider]
    val connected = cfg?.model != null && vm.isConnected(provider)
    var key by remember { mutableStateOf("") }
    var base by remember { mutableStateOf(if (provider.editableBase) vm.baseUrl(provider) else "") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = Dim.l)) {
        Text(provider.label, style = Type.title3, color = p.label, modifier = Modifier.padding(horizontal = Dim.xl))
        Text(
            if (provider == Provider.OLLAMA) "Use os modelos do Ollama rodando no seu PC. Celular e PC na mesma rede; no PC, inicie com OLLAMA_HOST=0.0.0.0."
            else "Roda nos servidores ${when (provider) { Provider.CLAUDE -> "da Anthropic"; Provider.OPENAI -> "da OpenAI"; Provider.GEMINI -> "do Google"; else -> "de " + provider.label }}: as mensagens saem do celular. Precisa de uma chave de API (${provider.keyUrl}), cobrada à parte; assinaturas do app não incluem a API.",
            style = Type.footnote, color = p.label2, modifier = Modifier.padding(horizontal = Dim.xl, vertical = Dim.s),
        )
        if (provider.editableBase) {
            Field(base, { base = it }, "http://IP-do-PC:11434/v1", Modifier.padding(horizontal = Dim.l).padding(bottom = Dim.s))
        }
        if (provider.needsKey) {
            Field(
                key, { key = it }, if (connected) "Chave salva (cole outra para trocar)" else "Chave de API ${provider.keyHint}",
                Modifier.padding(horizontal = Dim.l), secret = true,
            )
        }
        Spacer(Modifier.height(Dim.m))
        Row(Modifier.padding(horizontal = Dim.l), verticalAlignment = Alignment.CenterVertically) {
            FilledButton(
                if (busy) "Conectando…" else if (connected) "Atualizar" else "Conectar",
                {
                    busy = true; error = null
                    scope.launch {
                        error = vm.connect(provider, key, base.takeIf { provider.editableBase })
                        busy = false
                        if (error == null) key = ""
                    }
                },
                Modifier.weight(1f), enabled = !busy,
            )
            if (connected) {
                Spacer(Modifier.width(Dim.s))
                TintedButton("Desconectar", { vm.disconnect(provider); close() }, color = p.red)
            }
        }
        error?.let { Text(it, style = Type.footnote, color = p.red, textAlign = TextAlign.Start, modifier = Modifier.padding(horizontal = Dim.xl, vertical = Dim.s)) }

        if (connected && cfg != null && cfg.models.isNotEmpty()) {
            Text(
                "Modelo", style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label3,
                modifier = Modifier.padding(start = Dim.xl, top = Dim.l, bottom = Dim.xs),
            )
            cfg.models.take(60).forEach { id ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Dim.touch)
                        .springClick(pressedScale = 0.96f) { vm.chooseCloud(provider, id); close(); openChat() }
                        .padding(horizontal = Dim.xl, vertical = Dim.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(id, style = Type.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (id == cfg.model) Icon(Icons.Rounded.Check, "Selecionado", tint = p.label)
                }
            }
            if (provider == Provider.CLAUDE) Text(
                "Se o modelo escolhido recusar uma mensagem, o Claude tenta outro modelo automaticamente (fallback).",
                style = Type.caption, color = p.label3, modifier = Modifier.padding(horizontal = Dim.xl, vertical = Dim.s),
            )
        }
    }
}
