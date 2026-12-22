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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.models.*
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Motion
import app.localllm.ui.theme.Type
import kotlinx.coroutines.launch

/** What went wrong with a search, in words. [offline] gets its own title and a retry. */
private class SearchProblem(val offline: Boolean, val text: String)

private val OFFLINE = Regex("sem internet|falha de rede|time.?out|timed out|failed to connect|unable to resolve|connection|reset|unreachable", RegexOption.IGNORE_CASE)

private fun problemOf(e: Exception): SearchProblem {
    val raw = e.message.orEmpty()
    return when {
        e is java.io.IOException || OFFLINE.containsMatchIn(raw) ->
            SearchProblem(true, "Confira a conexão do celular e tente de novo.")
        "encontrad" in raw -> SearchProblem(false, "Não encontramos essa IA. Confira o nome e tente de novo.")
        "Sem pesos" in raw -> SearchProblem(false, "Esta IA não tem um arquivo que rode no celular.")
        else -> SearchProblem(false, "A busca não deu certo agora. Tente de novo em instantes.")
    }
}

/** Search Hugging Face (GGUF repos) or the Ollama library, pick a file, download it. Advanced only. */
@Composable
fun HubSheet(
    vm: ModelsViewModel,
    close: () -> Unit,
    search: suspend (HubSource, String) -> List<HubModel> =
        { source, q -> if (source == HubSource.HF) Hub.searchHf(q) else Hub.searchOllama(q) },
    filesOf: suspend (HubModel) -> List<HubFile> = { Hub.files(it) },
) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(HubSource.HF) }
    var query by remember { mutableStateOf("") }
    var searched by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<HubModel>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<SearchProblem?>(null) }
    var open by remember { mutableStateOf<HubModel?>(null) }
    var files by remember { mutableStateOf<List<HubFile>?>(null) }

    fun runSearch() {
        if (query.isBlank()) return
        loading = true; problem = null; open = null; searched = query.trim()
        scope.launch {
            try { results = search(source, query) } catch (e: Exception) { results = null; problem = problemOf(e) } finally { loading = false }
        }
    }
    fun openModel(m: HubModel) {
        open = m; files = null; problem = null; loading = true
        scope.launch {
            try { files = filesOf(m) } catch (e: Exception) { problem = problemOf(e) } finally { loading = false }
        }
    }
    LaunchedEffect(source) {
        results = if (source == HubSource.OLLAMA && query.isBlank()) Hub.ollamaPicks else null
        open = null; problem = null
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = Dim.l)) {
        val m = open
        if (m == null) {
            SheetHeader("Buscar IAs", close)
            Segmented(HubSource.entries, source, { it.label }, { source = it }, Modifier.padding(horizontal = Dim.l))
            Spacer(Modifier.height(Dim.s))
            Field(
                query, { query = it },
                if (source == HubSource.HF) "Nome da IA, ex.: qwen" else "Nome na biblioteca, ex.: llama3.2",
                Modifier.padding(horizontal = Dim.l), leading = Icons.Rounded.Search, onDone = ::runSearch,
            )
            Spacer(Modifier.height(Dim.s))
            FilledButton("Buscar", ::runSearch, Modifier.padding(horizontal = Dim.l).fillMaxWidth(), enabled = query.isNotBlank() && !loading)
        } else {
            Row(Modifier.padding(horizontal = Dim.s), verticalAlignment = Alignment.CenterVertically) {
                PlainIconButton(Icons.Rounded.ChevronLeft, "Voltar para os resultados", { open = null; problem = null }, tint = p.label)
                Column(Modifier.weight(1f)) {
                    Text(m.author, style = Type.caption2, color = p.label2)
                    Text(m.name, style = Type.headline, color = p.label)
                }
            }
        }
        Spacer(Modifier.height(Dim.s))
        // Only the words that change meaning are announced: a download percentage inside the list must not be.
        val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        Column {
            when {
                loading -> Row(Modifier.fillMaxWidth().padding(Dim.xl), verticalAlignment = Alignment.CenterVertically) {
                    // A spinner that turns forever would keep the screen busy: only while motion is on.
                    if (Motion.enabled && !p.reduceMotion) {
                        CircularProgressIndicator(Modifier.size(24.dp), color = p.label, strokeWidth = 2.dp, trackColor = p.fill)
                        Spacer(Modifier.width(Dim.m))
                    }
                    Text("Procurando…", live, style = Type.body, color = p.label2)
                }
                problem != null -> {
                    val pr = problem!!
                    Notice(
                        if (pr.offline) Icons.Rounded.CloudOff else Icons.Rounded.ErrorOutline,
                        if (pr.offline) "Sem internet" else "A busca não funcionou", pr.text,
                        Modifier.padding(horizontal = Dim.l).then(live),
                    ) { LinkButton("Tentar de novo", { if (m == null) runSearch() else openModel(m) }) }
                }
                m == null -> {
                    val list = results
                    if (list != null && list.isEmpty()) Text(
                        "Nada encontrado para “$searched”. Tente outras palavras ou o nome de uma família de IAs, como qwen ou llama.",
                        style = Type.body, color = p.label2, modifier = Modifier.padding(Dim.xl).then(live),
                    )
                    if (!list.isNullOrEmpty()) Text(
                        if (list.size == 1) "1 resultado" else "${list.size} resultados",
                        style = Type.caption, color = p.label3, modifier = Modifier.padding(horizontal = Dim.xl).then(live),
                    )
                    list?.forEach { r -> HubRow(r) { openModel(r) } }
                }
                else -> FileList(vm, m, files.orEmpty())
            }
        }
        if (m == null) Text(
            "GGUF é o formato de arquivo das IAs que rodam no celular. Os downloads seguem a economia de dados.",
            style = Type.caption, color = p.label3, modifier = Modifier.padding(horizontal = Dim.xl, vertical = Dim.s),
        )
    }
}

/** Result row: author, name, then downloads and likes. */
@Composable
private fun HubRow(m: HubModel, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = Dim.touch).springClick(pressedScale = 0.96f, onClick = onClick)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .padding(horizontal = Dim.xl, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(m.author, style = Type.caption2, color = p.label2)
            Text(m.name, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label)
            Row(verticalAlignment = Alignment.CenterVertically) {
                m.downloads?.let {
                    Icon(Icons.Rounded.Download, "Downloads", tint = p.label3, modifier = Modifier.size(13.dp))
                    Text(" ${Fmt.count(it)}   ", style = Type.caption, color = p.label3)
                }
                m.likes?.let {
                    Icon(Icons.Rounded.FavoriteBorder, "Curtidas", tint = p.label3, modifier = Modifier.size(13.dp))
                    Text(" ${Fmt.count(it)}   ", style = Type.caption, color = p.label3)
                }
                m.note?.let { Text(it, style = Type.caption, color = p.label3) }
            }
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = p.label3)
    }
}

@Composable
private fun FileList(vm: ModelsViewModel, m: HubModel, files: List<HubFile>) {
    val p = LocalPalette.current
    // The download is started from here, so a "no room" message has to show here, not behind the sheet.
    vm.notice.value?.let { text ->
        Notice(Icons.Rounded.ErrorOutline, "Não foi possível baixar", text, Modifier.padding(horizontal = Dim.l, vertical = Dim.s)) {
            LinkButton("Fechar", { vm.notice.value = null })
        }
    }
    if (files.isEmpty()) {
        Text("Nenhum arquivo GGUF neste repositório.", style = Type.body, color = p.label2, modifier = Modifier.padding(Dim.xl))
        return
    }
    val best = remember(files) { vm.bestHub(files) }
    val askToNotify = rememberAskToNotify()
    files.forEach { f ->
        val id = remember(f) { Hub.toSpec(m, f).first.id }
        val st by remember(id) { vm.state(id) }.collectAsStateWithLifecycle(DownloadState.Idle)
        val fits = remember(f) { vm.fitsHub(f) }
        val busy = st is DownloadState.Running
        Row(
            Modifier.fillMaxWidth().heightIn(min = Dim.touch)
                .springClick(pressedScale = 0.96f, enabled = !busy) { vm.notice.value = null; vm.installHub(m, f); askToNotify() }
                .semantics(mergeDescendants = true) { role = Role.Button }
                .padding(horizontal = Dim.xl, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        f.quant?.let { "${it.friendly} · ${it.label}" } ?: f.label,
                        style = Type.body, color = if (fits) p.label else p.label2, modifier = Modifier.weight(1f, fill = false),
                    )
                    if (f == best) { Spacer(Modifier.width(Dim.s)); BestBadge() }
                }
                val s = st
                Text(
                    when (s) {
                        is DownloadState.Running -> progressText((s.fraction * 100).toInt(), s.secondsLeft)
                        is DownloadState.Waiting -> s.reason.text()
                        is DownloadState.Failed -> s.message
                        else -> "${Fmt.gb(f.sizeBytes)} · " + if (fits) (f.quant?.note ?: "GGUF") else "Pesada demais para este celular"
                    },
                    style = Type.footnote, color = p.label2,
                )
                if (s is DownloadState.Running) { Spacer(Modifier.height(4.dp)); ProgressBar(s.fraction) }
            }
            Spacer(Modifier.width(Dim.s))
            Text(
                if (st is DownloadState.Failed) "Tentar de novo" else "Instalar?",
                style = Type.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.label,
            )
        }
    }
}
