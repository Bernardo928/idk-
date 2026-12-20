package app.localllm.bench

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.localllm.LocalLlmApp
import app.localllm.models.CatalogParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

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

/** How much to measure. Defaults match llama-bench (pp512, tg128). */
data class BenchConfig(val pp: Int = 512, val tg: Int = 128, val reps: Int = 3)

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

class BenchViewModel(app: Application) : AndroidViewModel(app) {
    private val a = app as LocalLlmApp
    val installed = a.models.installed
    val results = a.bench.results
    val device = a.device
    val deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
    val androidVersion = "Android ${Build.VERSION.RELEASE}"

    val selected = mutableStateOf<String?>(null)
    val config = mutableStateOf(BenchConfig())
    val running = mutableStateOf(false)
    val error = mutableStateOf<String?>(null)
    private var job: Job? = null

    fun run() {
        val model = installed.value.firstOrNull { it.id == selected.value } ?: installed.value.firstOrNull() ?: return
        if (running.value) return
        running.value = true
        error.value = null
        val cfg = config.value
        job = viewModelScope.launch {
            try {
                val s = a.settings.flow.first()
                val r = withContext(Dispatchers.Default) { a.engines.bench(model, s, cfg.pp, cfg.tg, cfg.reps) }
                if (r == null) error.value = "O benchmark só roda com o motor llama.cpp."
                else a.bench.add(
                    BenchResult(
                        model.spec.name, model.quant.type, r.modelBytes, r.params, cfg.pp, cfg.tg, cfg.reps,
                        r.ppTps, r.ppSd, r.tgTps, r.tgSd, device.inferenceThreads, s.liteMode, System.currentTimeMillis(),
                    )
                )
            } catch (e: Exception) {
                error.value = e.message ?: "Falha no benchmark"
            } finally {
                running.value = false
            }
        }
    }

    fun remove(r: BenchResult) = a.bench.remove(r)
    fun clear() = a.bench.clear()
}
