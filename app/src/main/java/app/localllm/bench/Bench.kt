package app.localllm.bench

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.localllm.LocalLlmApp
import app.localllm.engine.BenchNumbers
import app.localllm.engine.EngineState
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import app.localllm.settings.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One finished speed test. Prompt (pp) and generation (tg) speeds in tokens per second. */
@Serializable
data class BenchResult(
    val model: String,
    val quant: String,
    val sizeBytes: Long,
    val params: Long,
    val pp: Int,
    val tg: Int,
    val reps: Int,
    val ppTps: Double,
    val ppSd: Double,
    val tgTps: Double,
    val tgSd: Double,
    val threads: Int,
    val lite: Boolean,
    val time: Long,
)

/** How much to measure. Each repetition is its own run, so the bar moves and stopping is quick. */
data class BenchConfig(val pp: Int = 256, val tg: Int = 64, val reps: Int = 3)

class BenchStore(context: Context) {
    private val file = File(context.filesDir, "bench.json")
    private val _results = MutableStateFlow(load())
    val results: StateFlow<List<BenchResult>> = _results.asStateFlow()

    private fun load(): List<BenchResult> = runCatching {
        CatalogParser.json.decodeFromString(ListSerializer(BenchResult.serializer()), file.readText())
    }.getOrDefault(emptyList())

    private fun save(list: List<BenchResult>) {
        _results.value = list
        runCatching { file.writeText(CatalogParser.json.encodeToString(ListSerializer(BenchResult.serializer()), list)) }
    }

    fun add(r: BenchResult) = save(listOf(r) + _results.value.take(49))
    fun remove(r: BenchResult) = save(_results.value - r)
    fun clear() = save(emptyList())
}

/** A person reads about 4 words a second; a token is about 0.75 word. */
object Pace {
    const val READ_WORDS_PER_SECOND = 4.0
    const val WORDS_PER_TOKEN = 0.75

    /** Within a quarter of reading pace, either way, counts as "the same". */
    private const val BAND = 0.25

    fun wordsPerSecond(tokensPerSecond: Double) = tokensPerSecond * WORDS_PER_TOKEN

    fun verdict(tokensPerSecond: Double): Verdict {
        val words = wordsPerSecond(tokensPerSecond)
        return when {
            words >= READ_WORDS_PER_SECOND * (1 + BAND) -> Verdict.FASTER
            words >= READ_WORDS_PER_SECOND * (1 - BAND) -> Verdict.SAME
            else -> Verdict.SLOWER
        }
    }
}

/** What the writing speed means for the person, in words, before any number. */
enum class Verdict(val title: String, val detail: String) {
    FASTER("Mais rápido do que você lê", "A resposta aparece antes de você terminar de ler o que já saiu."),
    SAME("No ritmo da sua leitura", "A resposta aparece mais ou menos na velocidade em que você lê."),
    SLOWER(
        "Mais devagar do que você lê",
        "Você vai esperar o texto aparecer. Uma versão menor da IA costuma ser mais rápida: veja na aba IAs.",
    ),
}

/** Writing speed measured with [threads] cores. */
data class ThreadScore(val threads: Int, val tokensPerSec: Double)

/** Choosing how many fast cores to use. */
object Threads {
    /** Differences below this are noise: take the option that uses fewer cores (less battery). */
    const val TIE = 0.05

    /** 2, 4 and 6 cores, never more than the fast cores; the automatic choice is always among them. */
    fun candidates(fastCores: Int): List<Int> {
        val top = fastCores.coerceIn(2, 6)
        return (listOf(2, 4, 6).filter { it <= top } + top).distinct().sorted()
    }

    fun best(scores: List<ThreadScore>): Int {
        val top = scores.maxOf { it.tokensPerSec }
        return scores.filter { it.tokensPerSec >= top * (1 - TIE) }.minOf { it.threads }
    }

    /** What changed, in words. [before] is the number of cores in use until now. */
    fun outcome(before: Int, picked: Int, scores: List<ThreadScore>): String {
        if (picked == before) return "Seu celular já estava bem ajustado: continua com $picked núcleos."
        val top = scores.maxOf { it.tokensPerSec }
        val slower = ((1 - scores.first { it.threads == picked }.tokensPerSec / top) * 100).roundToInt()
        val why = when {
            slower == 0 && scores.first { it.threads == picked }.tokensPerSec >= top -> "Foi a configuração mais rápida nos testes."
            slower == 0 -> "Ficou praticamente igual à mais rápida e gasta menos bateria."
            else -> "É até $slower% mais devagar que a mais rápida, mas gasta menos bateria."
        }
        return "Antes a IA usava $before núcleos. Agora usa $picked. $why"
    }
}

/** Average and spread of runs made one at a time, as if they had been a single run of several repetitions. */
fun combineRuns(runs: List<BenchNumbers>): BenchNumbers {
    fun mean(v: List<Double>) = v.average()
    fun sd(v: List<Double>): Double {
        if (v.size < 2) return 0.0
        val m = mean(v)
        return sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
    }
    val pp = runs.map { it.ppTps }
    val tg = runs.map { it.tgTps }
    return BenchNumbers(mean(pp), sd(pp), mean(tg), sd(tg), runs.last().modelBytes, runs.last().params)
}

/** How the engine is asked to measure; tests replace it. */
typealias Measure = suspend (InstalledModel, AppSettings, pp: Int, tg: Int, reps: Int, threads: Int) -> BenchNumbers?

sealed interface BenchStatus {
    data object Idle : BenchStatus

    /** [done] of [total] measurements finished. [threads] is the core count being tried while searching. */
    data class Working(val searching: Boolean, val done: Int, val total: Int, val threads: Int? = null) : BenchStatus
}

/** What the search found. */
data class SearchOutcome(val scores: List<ThreadScore>, val picked: Int, val text: String)

class BenchViewModel(app: Application) : AndroidViewModel(app) {
    private val a = app as LocalLlmApp
    val installed = a.models.installed
    val results = a.bench.results
    val device = a.device
    val deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
    val androidVersion = "Android ${Build.VERSION.RELEASE}"

    /** Cores used when the setting is "automatic". */
    val autoThreads get() = device.inferenceThreads
    /** Fast cores of this phone: the most the search may try. */
    var fastCores = device.inferenceThreads
    val candidates get() = Threads.candidates(fastCores)

    /** Cores chosen by the person or by the search; 0 = automatic. */
    val threadsSetting: StateFlow<Int> = a.settings.flow.map { it.threads }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    /** The model file is being opened, which comes before the first measurement. */
    val opening: StateFlow<Boolean> = a.engines.state.map { it is EngineState.Loading }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** The AI is writing a reply: the test only starts after it. */
    val waiting: StateFlow<Boolean> = a.engines.replying

    val selected = mutableStateOf<String?>(null)
    val config = mutableStateOf(BenchConfig())
    val status = mutableStateOf<BenchStatus>(BenchStatus.Idle)
    val search = mutableStateOf<SearchOutcome?>(null)
    val error = mutableStateOf<String?>(null)
    val message = mutableStateOf<String?>(null)
    var measure: Measure = { m, s, pp, tg, reps, threads -> a.engines.bench(m, s, pp, tg, reps, threads) }
    private var job: Job? = null

    /** One speed test with the cores in use now. */
    fun run() = start(searching = false, total = config.value.reps) { model, s ->
        val cfg = config.value
        val threads = a.engines.threads(s)
        val runs = ArrayList<BenchNumbers>()
        repeat(cfg.reps) {
            runs += measure(model, s, cfg.pp, cfg.tg, 1, threads) ?: return@start unsupported()
            status.value = BenchStatus.Working(false, runs.size, cfg.reps)
        }
        val r = combineRuns(runs)
        a.bench.add(
            BenchResult(
                model.spec.name, model.quant.quant?.friendly ?: model.quant.type, r.modelBytes, r.params, cfg.pp, cfg.tg,
                cfg.reps, r.ppTps, r.ppSd, r.tgTps, r.tgSd, threads, s.liteMode, System.currentTimeMillis(),
            )
        )
    }

    /** Tries 2, 4 and 6 cores (up to the fast ones), keeps the best and says what changed. */
    fun findBest() {
        val cands = candidates
        if (cands.size < 2) return
        start(searching = true, total = cands.size) { model, s ->
            val before = a.engines.threads(s)
            val scores = ArrayList<ThreadScore>()
            for (t in cands) {
                status.value = BenchStatus.Working(true, scores.size, cands.size, t)
                val r = measure(model, s, SEARCH_PP, SEARCH_TG, SEARCH_REPS, t) ?: return@start unsupported()
                scores += ThreadScore(t, r.tgTps)
            }
            val picked = Threads.best(scores)
            a.settings.setThreads(if (picked == autoThreads) 0 else picked)
            search.value = SearchOutcome(scores, picked, Threads.outcome(before, picked, scores))
        }
    }

    private fun start(searching: Boolean, total: Int, body: suspend (InstalledModel, AppSettings) -> Unit) {
        val model = installed.value.firstOrNull { it.id == selected.value } ?: installed.value.firstOrNull() ?: return
        if (status.value != BenchStatus.Idle) return
        status.value = BenchStatus.Working(searching, 0, total, if (searching) candidates.first() else null)
        error.value = null
        message.value = null
        val j = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val mine = coroutineContext.job
            try {
                body(model, a.settings.flow.first())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = "Não deu para medir agora. Se a memória estiver cheia, feche outros apps e toque em Testar de novo."
            } finally {
                // A stopped run already gave the screen back; do not clobber a newer one.
                if (job === mine) { job = null; status.value = BenchStatus.Idle }
            }
        }
        job = j
        j.start()
    }

    private fun unsupported() {
        error.value = "Esta medição só funciona com o motor llama.cpp, o programa que faz a IA responder. Troque o motor em Ajustes."
    }

    /** Back to normal at once. A measurement already running ends by itself; the next test waits for it. */
    fun stop() {
        val wasSearching = (status.value as? BenchStatus.Working)?.searching == true
        job?.cancel()
        job = null
        status.value = BenchStatus.Idle
        message.value = if (wasSearching) "Busca parada. Nada foi mudado." else "Teste parado."
    }

    fun backToAutomatic() { viewModelScope.launch { a.settings.setThreads(0) }; search.value = null }

    fun remove(r: BenchResult) = a.bench.remove(r)
    fun clear() = a.bench.clear()

    companion object {
        // Short on purpose: three of these run back to back.
        const val SEARCH_PP = 64
        const val SEARCH_TG = 32
        const val SEARCH_REPS = 2
    }
}
