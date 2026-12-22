package app.localllm

import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import app.localllm.settings.AppSettings
import app.localllm.engine.ChatMsg
import android.os.Looper
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.localllm.bench.BenchResult
import app.localllm.bench.BenchStatus
import app.localllm.bench.BenchViewModel
import app.localllm.bench.SearchOutcome
import app.localllm.bench.ThreadScore
import app.localllm.bench.Threads
import app.localllm.engine.BenchNumbers
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import app.localllm.ui.screens.BenchScreen
import app.localllm.ui.theme.LocalLlmTheme
import app.localllm.ui.theme.Palettes
import app.localllm.ui.screens.deviceFacts
import app.localllm.ui.screens.factsOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h852dp-xxhdpi")
class BenchScreenTest {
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

    private fun result(tg: Double, threads: Int = 4, at: Long = 1_766_400_000_000L, quant: String = "Equilibrada") = BenchResult(
        "Gemma 3n E2B", quant, 2_740_000_000, 4_500_000_000, 256, 64, 3, 41.3, 2.1, tg, 0.6, threads, false, at,
    )

    private fun vm() = BenchViewModel(app).also { it.fastCores = 6 }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text, substring = true))
    }

    private fun top(text: String) = compose.onNode(hasText(text, substring = true)).getBoundsInRoot().top

    // --- no AI ---

    @Test fun withoutAnAiTheScreenSendsThePersonToTheIasTab() {
        var opened = 0
        val v = vm()
        compose.setContent { LocalLlmTheme(Palettes.Dark) { BenchScreen(v, openModels = { opened++ }) } }
        compose.onNodeWithText("Velocidade").assertIsDisplayed()
        compose.onNodeWithText("Ainda não há uma IA no celular").assertIsDisplayed()
        compose.onAllNodesWithText("Testar").assertCountEquals(0)
        compose.onNodeWithText("Abrir a aba IAs").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, opened)
    }

    // --- ready, working, result ---

    @Test fun readyShowsTheTestButton() {
        val v = vm()
        install()
        compose.setContent { LocalLlmTheme(Palettes.Dark) { BenchScreen(v, {}) } }
        compose.onNodeWithText("Testar").assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        compose.onNodeWithText("Nenhum teste ainda. Toque em Testar para começar.", substring = true).assertExists()
    }

    @Test fun workingShowsWhatHappensAndAStopThatWorks() {
        install()
        val v = vm()
        compose.setContent { LocalLlmTheme(Palettes.Dark) { BenchScreen(v, {}) } }
        compose.runOnIdle { v.status.value = BenchStatus.Working(false, 1, 3) }
        compose.onNodeWithText("Testando a rapidez").assertIsDisplayed()
        compose.onNodeWithText("Medição 2 de 3").assertIsDisplayed()
        compose.onAllNodesWithText("Testar").assertCountEquals(0)
        compose.onNodeWithText("Parar").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Testar").assertIsDisplayed()
        compose.onNodeWithText("Teste parado.").assertIsDisplayed()
    }

    @Test fun saysThatItWaitsWhileAReplyIsBeingWritten() {
        install()
        app.fake.script = listOf(Step.Pause)
        val model = app.models.installed.value.first()
        val reply = CoroutineScope(Dispatchers.Default).launch {
            app.engines.generate(model, AppSettings(), listOf(ChatMsg("user", "oi"))).collect()
        }
        val v = vm()
        compose.setContent { LocalLlmTheme(Palettes.Dark) { BenchScreen(v, {}) } }
        compose.runOnIdle { v.status.value = BenchStatus.Working(false, 0, 3) }
        fun waiting() = compose.onAllNodesWithText("Esperando a IA terminar a resposta…").fetchSemanticsNodes().isNotEmpty()
        compose.waitUntil(5_000) { idle(); waiting() }
        app.fake.resume()
        compose.waitUntil(5_000) { idle(); !waiting() }
        runBlocking { reply.join() }
    }

    @Test fun searchingNamesTheCoresBeingTried() {
        install()
        val v = vm()
        compose.setContent { LocalLlmTheme(Palettes.Dark) { BenchScreen(v, {}) } }
        compose.runOnIdle { v.status.value = BenchStatus.Working(true, 1, 3, 4) }
        compose.onNodeWithText("Procurando a melhor configuração").assertIsDisplayed()
        compose.onNodeWithText("Testando com 4 núcleos: 2 de 3").assertIsDisplayed()
    }

    @Test fun theVerdictComesBeforeTheNumbersAndEveryNumberHasItsExplanation() {
        val v = vm()
        install()
        app.bench.add(result(tg = 12.0))
        compose.setContent { LocalLlmTheme(Palettes.Dark) { BenchScreen(v, {}) } }
        compose.onNodeWithText("Mais rápido do que você lê").assertIsDisplayed()
        val facts = factsOf(result(12.0))
        assertTrue(top("Mais rápido do que você lê") < top(facts.first().label))
        // The rest of the numbers wait behind a row, so the answer is not buried.
        compose.onAllNodesWithText(facts[1].label).assertCountEquals(0)
        scrollTo("Ver todos os números")
        compose.onNodeWithText("Ver todos os números").performClick()
        facts.forEach { f ->
            assertTrue("no explanation for ${f.label}", f.explanation.length > 20 && f.explanation.trim().endsWith("."))
            scrollTo(f.explanation)
            compose.onNode(hasText(f.explanation)).assertExists()
            compose.onNode(hasText(f.value)).assertExists()
        }
    }

    @Test fun slowAndSameVerdictsUseTheirOwnWords() {
        val v = vm()
        install()
        app.bench.add(result(tg = 5.0, at = 2))
        compose.setContent { LocalLlmTheme(Palettes.Dark) { BenchScreen(v, {}) } }
        compose.onNodeWithText("No ritmo da sua leitura").assertIsDisplayed()
        app.bench.add(result(tg = 2.0, at = 3))
        idle(); compose.waitForIdle()
        compose.onNodeWithText("Mais devagar do que você lê").assertIsDisplayed()
        // The earlier result stays in the list, for comparing.
        scrollTo("palavras por segundo ·")
        compose.onNode(hasText("No ritmo da sua leitura")).assertExists()
    }

    @Test fun everyDeviceNumberAlsoHasItsExplanation() {
        deviceFacts("Marca Modelo", "Android 15", 8.0, 8, 4, 4).forEach {
            assertTrue(it.label, it.explanation.endsWith("."))
        }
    }

    @Test fun visibleButtonsAreAtLeast48dpHigh() {
        val v = vm()
        install()
        app.bench.add(result(12.0, at = 3)); app.bench.add(result(6.0, at = 2)); app.bench.add(result(3.0, at = 1))
        compose.setContent { LocalLlmTheme(Palettes.Dark) { BenchScreen(v, {}) } }
        var seen = 0
        for (target in listOf("Testar", "Achar a melhor configuração", "Sobre este aparelho")) {
            scrollTo(target)
            val nodes = compose.onAllNodes(hasClickAction())
            val n = nodes.fetchSemanticsNodes().size
            for (i in 0 until n) nodes[i].assertHeightIsAtLeast(48.dp)
            seen += n
        }
        assertTrue(seen >= 4)
    }

    // --- best configuration ---

    @Test fun bestConfigurationShowsTheChoiceAndHowToGoBack() {
        install()
        runBlocking { app.settings.setThreads(2) }
        val v = vm()
        compose.setContent { LocalLlmTheme(Palettes.Dark) { BenchScreen(v, {}) } }
        val scores = listOf(ThreadScore(2, 9.6), ThreadScore(4, 10.0), ThreadScore(6, 8.0))
        compose.runOnIdle { v.search.value = SearchOutcome(scores, 2, Threads.outcome(4, 2, scores)) }
        scrollTo("Achar a melhor configuração")
        compose.onNodeWithText("Antes a IA usava 4 núcleos. Agora usa 2.", substring = true).assertExists()
        compose.onNodeWithText("2 núcleos · escolhida").assertExists()
        compose.onNodeWithText("Em uso agora: 2 núcleos", substring = true).assertExists()
        compose.onNodeWithText("Voltar para o automático").assertHeightIsAtLeast(48.dp).assertExists()
        compose.onNodeWithText("Voltar para o automático").performClick()
        compose.waitUntil(5_000) { idle(); compose.onAllNodesWithText("Em uso agora: automático", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    // --- the whole flow ---

    @Test fun tappingTestRunsThreeMeasurementsAndShowsTheVerdict() {
        install()
        val v = vm()
        v.measure = { _, _, _, _, _, _ -> BenchNumbers(40.0, 1.0, 12.0, 0.5, 2_000_000_000L, 4_000_000_000L) }
        compose.setContent { LocalLlmTheme(Palettes.Dark) { BenchScreen(v, {}) } }
        compose.onNodeWithText("Testar").performClick()
        compose.waitUntil(10_000) { idle(); compose.onAllNodesWithText("Mais rápido do que você lê").fetchSemanticsNodes().isNotEmpty() }
        assertFalse(v.results.value.isEmpty())
    }
}
