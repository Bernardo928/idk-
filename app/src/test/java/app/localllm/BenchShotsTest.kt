package app.localllm

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import app.localllm.bench.BenchResult
import app.localllm.bench.BenchStatus
import app.localllm.bench.BenchViewModel
import app.localllm.bench.SearchOutcome
import app.localllm.bench.ThreadScore
import app.localllm.bench.Threads
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import app.localllm.ui.screens.BenchScreen
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Prints of the whole Velocidade page (tall window, so nothing is hidden below the fold). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h1900dp-xhdpi")
class BenchShotsTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var app: TestApp

    @Before fun setUp() { app = ApplicationProvider.getApplicationContext() }

    private fun install() {
        val spec = app.models.catalog.models.first { it.id.startsWith("gemma") }
        val quant = spec.quants.first { it.type == "Q4_K_M" }
        val dir = app.models.dirOf(spec.id).apply { mkdirs() }
        File(dir, quant.file).writeText("GGUF")
        File(dir, "model.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant)))
        app.models.refresh()
    }

    private fun result(tg: Double, threads: Int, at: Long, quant: String = "Equilibrada", model: String = "Gemma 4 E2B") = BenchResult(
        model, quant, 3_110_000_000, 4_500_000_000, 256, 64, 3, 41.3, 2.1, tg, 0.6, threads, false, at,
    )

    private fun shoot(name: String, prepare: (BenchViewModel) -> Unit = {}) {
        val vm = BenchViewModel(app).also { it.fastCores = 6 }
        val shots = Shots(compose)
        shots.show { BenchScreen(vm, {}) }
        compose.runOnIdle { prepare(vm) }
        shots.save(name)
    }

    @Test fun empty() = shoot("velocidade_vazia")

    @Test fun ready() { install(); shoot("velocidade_pronta") }

    @Test fun testing() {
        install()
        shoot("velocidade_testando") { it.status.value = BenchStatus.Working(false, 1, 3) }
    }

    @Test fun result() {
        install()
        app.bench.add(result(5.0, 4, 1_766_300_000_000L, "Rápida", "Gemma 4 E2B"))
        app.bench.add(result(12.0, 4, 1_766_400_000_000L))
        shoot("velocidade_resultado")
    }

    @Test fun bestConfiguration() {
        install()
        runBlocking { app.settings.setThreads(2) }
        app.bench.add(result(9.6, 2, 1_766_400_000_000L))
        val scores = listOf(ThreadScore(2, 9.6), ThreadScore(4, 10.0), ThreadScore(6, 8.0))
        shoot("velocidade_melhor") { it.search.value = SearchOutcome(scores, 2, Threads.outcome(4, 2, scores)) }
    }
}
