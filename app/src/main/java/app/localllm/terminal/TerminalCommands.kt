package app.localllm.terminal

import app.localllm.bench.BenchConfig
import app.localllm.bench.Pace
import app.localllm.bench.combineRuns
import app.localllm.device.DeviceProfile
import app.localllm.engine.BenchNumbers
import app.localllm.engine.ChatMsg
import app.localllm.engine.EngineManager
import app.localllm.engine.GenEvent
import app.localllm.models.*
import app.localllm.settings.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.transformWhile
import java.util.Locale

/** Built-in commands an AI's shell forwards to the app (see ShellRc). */
class TerminalCommands(
    private val repo: ModelRepository,
    private val engines: EngineManager,
    private val settings: SettingsRepository,
    private val device: DeviceProfile,
) {
    private val green = "\u001b[32m"; private val blue = "\u001b[1;34m"; private val dim = "\u001b[2m"
    private val red = "\u001b[31m"; private val reset = "\u001b[0m"

    suspend fun handle(modelId: String, req: IpcRequest, out: (String) -> Unit) {
        fun println(s: String = "") = out(s + "\n")
        when (req.command) {
            "info" -> info(modelId, ::println)
            "quant" -> quant(modelId, ::println)
            "pull" -> pull(modelId, req, out)
            "run" -> run(modelId, req.args.joinToString(" "), out)
            "bench" -> bench(modelId, ::println)
            "set" -> set(modelId, req.positional, ::println)
            "models" -> repo.installed.value.forEach { println("${it.id}  ${dim}${it.quant.type}  ${gb(it.quant.sizeBytes)}$reset") }
                .also { if (repo.installed.value.isEmpty()) println("Nenhuma IA instalada. Instale uma na aba IAs.") }
            "rm" -> if ("yes" in req.flags) {
                engines.unload(); repo.delete(modelId); println("Arquivos da IA apagados.")
            } else println("Use: rm_model --yes  (apaga os arquivos desta IA do celular)")
            else -> println("Comando desconhecido: ${req.command}. Digite help para ver a lista.")
        }
    }

    private fun spec(id: String): ModelSpec? =
        repo.installed.value.firstOrNull { it.id == id }?.spec ?: repo.catalog.models.firstOrNull { it.id == id }

    private fun info(id: String, println: (String) -> Unit) {
        val installed = repo.installed.value.firstOrNull { it.id == id }
        val spec = spec(id) ?: return println("IA desconhecida.")
        println("$blue${spec.name}$reset  ${dim}(${spec.family}, ${spec.params})$reset")
        println(spec.summary)
        println("Licença: ${spec.license}")
        println("Repositório: https://huggingface.co/${spec.repo}")
        if (installed != null) {
            println("Instalado: ${installed.quant.type}, ${gb(installed.quant.sizeBytes)} em ${repo.ggufOf(installed).absolutePath}")
        } else println("${dim}Não instalada. Use: pull <versão>$reset")
        val p = engines.params(id)
        println("Ajustes: temp=${p.temperature ?: "app"} ctx=${p.contextSize ?: "auto"} system=${if (p.systemPrompt != null) "próprio" else "app"}")
        println()
        println("Aparelho: ${"%.1f".format(Locale.US, device.totalRamGb)} GB de memória, ${device.cores} núcleos (${device.bigCores} rápidos)")
        println("${dim}Recursos do processador que aceleram a IA: dotprod=${yes(device.hasDotProd)} i8mm=${yes(device.hasI8mm)}$reset")
    }

    private suspend fun quant(id: String, println: (String) -> Unit) {
        val spec = spec(id) ?: return println("IA desconhecida.")
        val s = settings.flow.first()
        val ctx = device.autoContext(s.liteMode)
        val best = QuantAdvisor.best(spec, device.totalRamBytes, ctx, s.liteMode)
        val installed = repo.installed.value.firstOrNull { it.id == id }?.quant?.file
        spec.quants.forEach { q ->
            val fits = QuantAdvisor.fits(spec, q, device.totalRamBytes, ctx, s.liteMode)
            val tag = buildString {
                if (q.file == best?.file) append(" $blue★ Melhor$reset")
                if (q.file == installed) append(" ${green}instalado$reset")
                if (!fits) append(" ${red}não cabe na memória$reset")
            }
            val ram = QuantAdvisor.estimateRamBytes(spec, q, ctx, s.liteMode)
            println("${q.type.padEnd(7)} ${gb(q.sizeBytes).padStart(8)}  ${dim}memória≈${gb(ram)}  ${q.quant?.friendly.orEmpty()}$reset$tag")
        }
    }

    private suspend fun pull(id: String, req: IpcRequest, out: (String) -> Unit) {
        fun println(s: String) = out(s + "\n")
        val arg = req.positional.firstOrNull() ?: return println("Use: pull <versão> (ex.: pull Q5_K_M) ou pull <link .gguf do Hugging Face>")
        val (spec, quant) = if (arg.startsWith("http")) {
            repo.specFromUrl(arg) ?: return println("Link inválido. Use o link 'resolve' de um arquivo .gguf do Hugging Face.")
        } else {
            val spec = spec(id) ?: return println("IA desconhecida.")
            val q = spec.quants.firstOrNull { it.type.equals(arg, true) }
                ?: return println("A versão '$arg' não existe para esta IA. Veja as opções com: quant")
            spec to q
        }
        val s = settings.flow.first()
        val metered = repo.isMetered()
        val confirmed = "4g" in req.flags
        if (NetworkPolicy.decide(s.dataSaver, metered) == DownloadDecision.ASK_METERED && !confirmed) {
            println("${green}🍃 Economia de dados ligada$reset: você está em rede móvel/medida.")
            println("Tamanho: ${gb(quant.sizeBytes)}. Para baixar mesmo assim: pull $arg --4g")
            println("Ou o download começa sozinho quando houver Wi-Fi: pull $arg --wifi")
            if ("wifi" !in req.flags) return
        }
        repo.download(spec, quant, NetworkPolicy.requireUnmetered(s.dataSaver, confirmed))
        println("Baixando ${spec.name} ${quant.type} -> ${repo.dirOf(spec.id)}")
        println("${dim}Ctrl+C para sair daqui; o download continua em segundo plano.$reset")
        var last = ""
        var end: DownloadState = DownloadState.Idle
        repo.downloadState(spec.id)
            .dropWhile { it is DownloadState.Idle || it is DownloadState.Done }
            .transformWhile { emit(it); it !is DownloadState.Done && it !is DownloadState.Failed }
            .collect { st ->
                end = st
                val line = when (st) {
                    is DownloadState.Running -> "\r${(st.fraction * 100).toInt()}%  ${gb(st.done)} / ${gb(st.total)}   "
                    is DownloadState.Waiting -> "\r${st.reason.text()}...   "
                    else -> ""
                }
                if (line.isNotEmpty() && line != last) { out(line); last = line }
            }
        when (val e = end) {
            is DownloadState.Failed -> println("\n${red}Falhou: ${e.message}$reset")
            DownloadState.Done -> println("\n${green}Pronto.$reset ${spec.name} está na aba IAs.")
            else -> println("")
        }
    }

    private suspend fun run(id: String, prompt: String, out: (String) -> Unit) {
        if (prompt.isBlank()) return out("Use: run <texto>\n")
        val model = repo.installed.value.firstOrNull { it.id == id }
            ?: return out("Esta IA não está instalada. Use: pull <versão>\n")
        val s = settings.flow.first()
        try {
            // One-shot: each run is a conversation of its own.
            engines.generate(model, s, listOf(ChatMsg("user", prompt))).collect { ev ->
                when (ev) {
                    GenEvent.Loading -> out("${dim}carregando...$reset\r")
                    is GenEvent.Reading -> out("${dim}lendo ${ev.percent}%   $reset\r")
                    is GenEvent.Text -> out(ev.piece.replace("\n", "\r\n"))
                    is GenEvent.Done -> out("\n${dim}${speed(ev.tokensPerSec)}$reset\n")
                }
            }
        } catch (e: Exception) {
            out("${red}${e.message}$reset\n")
        }
    }

    private suspend fun bench(id: String, println: (String) -> Unit) {
        val model = repo.installed.value.firstOrNull { it.id == id } ?: return println("Esta IA não está instalada.")
        val c = BenchConfig()
        println("Medindo (${c.pp} tokens lidos, ${c.tg} escritos, ${c.reps} vezes)...")
        // One repetition at a time, like the Velocidade tab, so the numbers are comparable.
        val s = settings.flow.first()
        val runs = ArrayList<BenchNumbers>()
        repeat(c.reps) { runs += engines.bench(model, s, c.pp, c.tg, 1) ?: return println("Esta medição só funciona com o motor llama.cpp.") }
        val r = combineRuns(runs)
        println(Pace.verdict(r.tgTps).title)
        println("Escrita:  ${speed(r.tgTps)} (± ${n1(r.tgSd)})")
        println("Leitura da pergunta: ${n1(r.ppTps)} tokens por segundo (± ${n1(r.ppSd)})")
        println("${dim}Token é um pedaço de palavra. Uma pessoa lê cerca de 4 palavras por segundo.$reset")
    }

    private fun set(id: String, args: List<String>, println: (String) -> Unit) {
        val p = engines.params(id)
        if (args.isEmpty()) {
            println("temp=${p.temperature ?: "(app)"}  ctx=${p.contextSize ?: "(auto)"}")
            println("system=${p.systemPrompt ?: "(app)"}")
            println("${dim}Use 'set <chave> <valor>' ou 'set <chave> reset' para voltar ao padrão do app.$reset")
            println("${dim}temp: quanto a IA arrisca nas respostas (0 a 2). ctx: quanto da conversa ela lembra, em tokens.$reset")
            println("${dim}system: como a IA deve agir.$reset")
            return
        }
        val key = args[0].lowercase()
        val value = args.drop(1).joinToString(" ").trim()
        val clear = value == "reset"
        val updated = when (key) {
            "temp" -> p.copy(temperature = if (clear) null else value.toFloatOrNull()?.coerceIn(0f, 2f)
                ?: return println("Valor inválido. Ex.: set temp 0.7"))
            "ctx" -> p.copy(contextSize = if (clear) null else value.toIntOrNull()?.coerceIn(256, 32768)
                ?: return println("Valor inválido. Ex.: set ctx 2048"))
            "system" -> p.copy(systemPrompt = if (clear) null else value.ifBlank { return println("Ex.: set system Responda curto.") })
            else -> return println("Chaves: temp (0 a 2), ctx (tamanho da conversa lembrada) e system (como a IA deve agir).")
        }
        engines.saveParams(id, updated)
        println("${green}Salvo.$reset Vale a partir da próxima resposta desta IA.")
    }

    private val br = Locale.forLanguageTag("pt-BR")
    private fun n1(v: Double) = "%.1f".format(br, v)

    /** "12,3 tokens por segundo (cerca de 9,2 palavras por segundo)". */
    private fun speed(tokensPerSec: Double) =
        "${n1(tokensPerSec)} tokens por segundo (cerca de ${n1(Pace.wordsPerSecond(tokensPerSec))} palavras por segundo)"

    private fun yes(b: Boolean) = if (b) "sim" else "não"

    companion object {
        fun gb(bytes: Long) = if (bytes <= 0) "?" else "%.2f GB".format(Locale.US, bytes / 1e9)
    }
}
