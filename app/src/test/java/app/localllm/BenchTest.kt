package app.localllm

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.localllm.bench.BenchStatus
import app.localllm.bench.BenchViewModel
import app.localllm.bench.Pace
import app.localllm.bench.ThreadScore
import app.localllm.bench.Threads
import app.localllm.bench.Verdict
import app.localllm.bench.combineRuns
import app.localllm.engine.BenchNumbers
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

class BenchLogicTest {
    @Test fun readingPaceIsFourWordsAndThreeQuartersOfAWordPerToken() {
        assertEquals(4.0, Pace.READ_WORDS_PER_SECOND, 0.0)
        assertEquals(0.75, Pace.WORDS_PER_TOKEN, 0.0)
        assertEquals(7.5, Pace.wordsPerSecond(10.0), 1e-9)
    }

    @Test fun verdictComparesWritingSpeedWithReadingSpeed() {
        assertEquals(Verdict.FASTER, Pace.verdict(12.0)) // 9 words/s
        assertEquals(Verdict.FASTER, Pace.verdict(6.7)) // just over 5 words/s
        assertEquals(Verdict.SAME, Pace.verdict(5.3)) // 4 words/s: exactly reading pace
        assertEquals(Verdict.SAME, Pace.verdict(4.0)) // 3 words/s: lower edge
        assertEquals(Verdict.SLOWER, Pace.verdict(3.9))
        assertEquals(Verdict.SLOWER, Pace.verdict(0.0))
    }

    @Test fun verdictWordsAreTheOnesTheScreenPromises() {
        assertEquals("Mais rápido do que você lê", Verdict.FASTER.title)
        assertEquals("No ritmo da sua leitura", Verdict.SAME.title)
        assertEquals("Mais devagar do que você lê", Verdict.SLOWER.title)
        assertTrue("IAs" in Verdict.SLOWER.detail) // the tab is called IAs, never Modelos
    }

    @Test fun candidatesAreTwoFourSixUpToTheFastCoresAndIncludeTheAutomaticOne() {
        assertEquals(listOf(2, 4, 6), Threads.candidates(8))
        assertEquals(listOf(2, 4, 6), Threads.candidates(6))
        assertEquals(listOf(2, 4, 5), Threads.candidates(5))
        assertEquals(listOf(2, 4), Threads.candidates(4))
        assertEquals(listOf(2, 3), Threads.candidates(3))
        assertEquals(listOf(2), Threads.candidates(2))
        assertEquals(listOf(2), Threads.candidates(1))
    }

    private fun scores(vararg v: Pair<Int, Double>) = v.map { ThreadScore(it.first, it.second) }

    @Test fun clearlyFasterWinsEvenWithMoreCores() {
        assertEquals(6, Threads.best(scores(2 to 6.0, 4 to 9.0, 6 to 11.0)))
    }

    @Test fun closerThanFivePercentKeepsTheFewestCores() {
        assertEquals(4, Threads.best(scores(2 to 6.0, 4 to 10.0, 6 to 10.4)))
        assertEquals(2, Threads.best(scores(2 to 10.0, 4 to 10.2, 6 to 10.3)))
    }

    @Test fun exactlyFivePercentBelowTheBestStillCountsAsATie() {
        assertEquals(4, Threads.best(scores(4 to 9.5, 6 to 10.0)))
        assertEquals(6, Threads.best(scores(4 to 9.4, 6 to 10.0)))
    }

    @Test fun singleCandidateWins() = assertEquals(2, Threads.best(scores(2 to 3.0)))

    @Test fun outcomeSaysWhatChanged() {
        val s = scores(2 to 9.6, 4 to 10.0, 6 to 8.0)
        val saved = Threads.outcome(before = 4, picked = 2, scores = s)
        assertTrue(saved, "Antes a IA usava 4 núcleos. Agora usa 2." in saved)
        assertTrue(saved, "4% mais devagar" in saved && "gasta menos bateria" in saved)

        val faster = Threads.outcome(before = 2, picked = 4, scores = s)
        assertTrue(faster, "Foi a configuração mais rápida" in faster)

        val same = Threads.outcome(before = 4, picked = 4, scores = s)
        assertTrue(same, "continua com 4 núcleos" in same)
    }

    @Test fun runsMadeOneAtATimeAreAveragedWithTheirSpread() {
        fun n(pp: Double, tg: Double) = BenchNumbers(pp, 0.0, tg, 0.0, 1000L, 2000L)
        val r = combineRuns(listOf(n(40.0, 10.0), n(50.0, 12.0), n(60.0, 14.0)))
        assertEquals(50.0, r.ppTps, 1e-9)
        assertEquals(10.0, r.ppSd, 1e-9)
        assertEquals(12.0, r.tgTps, 1e-9)
        assertEquals(2.0, r.tgSd, 1e-9)
        assertEquals(1000L, r.modelBytes)
        assertEquals(0.0, combineRuns(listOf(n(1.0, 1.0))).tgSd, 0.0)
    }
}

/** The flow behind the buttons: one test, many tests, stopping and keeping the best cores. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class BenchViewModelTest {
    private lateinit var app: TestApp
    private lateinit var vm: BenchViewModel
    private val calls = mutableListOf<Int>() // threads asked by each measurement

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val spec = app.models.catalog.models.first { it.id.startsWith("gemma") }
        val quant = spec.quants.first { it.type == "Q4_K_M" }
        val dir = app.models.dirOf(spec.id).apply { mkdirs() }
        File(dir, quant.file).writeText("GGUF")
        File(dir, "model.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant)))
        app.models.refresh()
        vm = BenchViewModel(app)
        vm.fastCores = 6 // the machine running the tests decides nothing
        await("installed model") { vm.installed.value.isNotEmpty() }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun await(what: String, cond: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (true) {
            idle()
            if (cond()) return
            if (System.nanoTime() > end) fail("timed out waiting for $what")
            Thread.sleep(2)
        }
    }

    private fun numbers(tg: Double) = BenchNumbers(40.0, 1.0, tg, 0.5, 2_000_000_000L, 4_000_000_000L)
    private fun savedThreads() = runBlocking { app.settings.flow.first().threads }

    @Test fun aTestMeasuresOnceMoreThanOneTimeAndStoresTheResult() {
        vm.measure = { _, _, _, _, reps, threads -> calls += threads; assertEquals(1, reps); numbers(12.0) }
        vm.run()
        await("end of test") { vm.status.value == BenchStatus.Idle && vm.results.value.isNotEmpty() }
        assertEquals(3, calls.size)
        val r = vm.results.value.single()
        assertEquals(12.0, r.tgTps, 1e-9)
        assertEquals("Equilibrada", r.quant)
        assertEquals(calls.first(), r.threads)
        assertNull(vm.error.value)
    }

    @Test fun theBarAdvancesWithEveryMeasurement() {
        val gate = CompletableDeferred<Unit>()
        var n = 0
        vm.measure = { _, _, _, _, _, _ -> if (++n == 3) gate.await(); numbers(12.0) }
        vm.run()
        await("two measurements done") { (vm.status.value as? BenchStatus.Working)?.done == 2 }
        assertEquals(3, (vm.status.value as BenchStatus.Working).total)
        gate.complete(Unit)
        await("end") { vm.status.value == BenchStatus.Idle }
    }

    @Test fun stoppingGivesTheScreenBackAtOnceAndStoresNothing() {
        val gate = CompletableDeferred<Unit>()
        vm.measure = { _, _, _, _, _, _ -> gate.await(); numbers(12.0) }
        vm.run()
        await("working") { vm.status.value is BenchStatus.Working }
        vm.stop()
        assertEquals(BenchStatus.Idle, vm.status.value)
        assertEquals("Teste parado.", vm.message.value)
        gate.complete(Unit)
        idle(); Thread.sleep(50); idle()
        assertTrue(vm.results.value.isEmpty())
        // The next test starts normally.
        vm.measure = { _, _, _, _, _, _ -> numbers(8.0) }
        vm.run()
        await("second test") { vm.results.value.size == 1 && vm.status.value == BenchStatus.Idle }
    }

    @Test fun findingTheBestTriesEveryCandidateAndKeepsTheBestInTheSettings() {
        val fast = vm.candidates
        assertTrue(fast.size >= 2)
        // Speed grows with cores up to the last one, which is far ahead.
        vm.measure = { _, _, _, _, _, threads -> calls += threads; numbers(threads * 2.0) }
        vm.findBest()
        await("search done") { vm.search.value != null && vm.status.value == BenchStatus.Idle }
        assertEquals(fast, calls)
        val out = vm.search.value!!
        assertEquals(fast.last(), out.picked)
        await("saved") { savedThreads() == (if (out.picked == vm.autoThreads) 0 else out.picked) }
        assertTrue("Antes a IA usava" in out.text || "continua com" in out.text)
    }

    @Test fun nearTieKeepsFewerCores() {
        vm.measure = { _, _, _, _, _, threads -> numbers(10.0 + threads * 0.01) }
        vm.findBest()
        await("search done") { vm.search.value != null }
        assertEquals(vm.candidates.first(), vm.search.value!!.picked)
    }

    @Test fun stoppingTheSearchChangesNothing() {
        val gate = CompletableDeferred<Unit>()
        vm.measure = { _, _, _, _, _, _ -> gate.await(); numbers(10.0) }
        vm.findBest()
        await("working") { vm.status.value is BenchStatus.Working }
        vm.stop()
        gate.complete(Unit)
        assertEquals("Busca parada. Nada foi mudado.", vm.message.value)
        idle(); Thread.sleep(50); idle()
        assertNull(vm.search.value)
        assertEquals(0, savedThreads())
        assertEquals(BenchStatus.Idle, vm.status.value)
    }

    @Test fun backToAutomaticClearsTheChoice() {
        runBlocking { app.settings.setThreads(2) }
        await("2 saved") { vm.threadsSetting.value == 2 }
        vm.backToAutomatic()
        await("automatic") { vm.threadsSetting.value == 0 }
        assertNull(vm.search.value)
    }

    @Test fun anEngineThatCannotMeasureGivesAnExplanationNotAnException() {
        vm.measure = { _, _, _, _, _, _ -> null }
        vm.run()
        await("error") { vm.error.value != null && vm.status.value == BenchStatus.Idle }
        assertTrue("llama.cpp" in vm.error.value!!)
        vm.measure = { _, _, _, _, _, _ -> throw IllegalStateException("boom") }
        vm.run()
        await("failure") { vm.error.value?.contains("boom") == false && vm.error.value!!.startsWith("Não deu") }
        assertNotNull(vm.error.value)
        assertEquals(BenchStatus.Idle, vm.status.value)
    }

    @Test fun aSecondTestWaitsWhileOneIsRunning() {
        val gate = CompletableDeferred<Unit>()
        var started = 0
        vm.measure = { _, _, _, _, _, _ -> started++; gate.await(); numbers(9.0) }
        vm.run()
        await("working") { started == 1 }
        vm.run(); vm.findBest()
        assertEquals(1, started)
        gate.complete(Unit)
        await("end") { vm.status.value == BenchStatus.Idle }
    }
}
