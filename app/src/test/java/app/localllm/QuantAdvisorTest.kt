package app.localllm

import app.localllm.models.CatalogParser
import app.localllm.models.QuantAdvisor
import app.localllm.models.QuantType
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class QuantAdvisorTest {
    private val catalog = CatalogParser.parse(File("src/main/assets/catalog.json").readText())
    private val qwen = catalog.models.first { it.id.startsWith("qwen3.5-4b") }
    private val gemma = catalog.models.first { it.id.startsWith("gemma-4-e2b") }
    private fun gib(x: Double) = (x * 1024 * 1024 * 1024).toLong()

    @Test fun catalogHasTwoPreinstalledModelsWithAllQuants() {
        val pre = catalog.models.filter { it.preinstalled }
        assertEquals(2, pre.size)
        pre.forEach { m -> assertTrue(m.quants.all { it.quant != null }) }
    }

    @Test fun eightGbPhonePicksQ4KM() {
        // An "8 GB" phone reports about 7.4 GiB.
        assertEquals("Q4_K_M", QuantAdvisor.best(qwen, gib(7.4), 4096, false)?.type)
        assertEquals("Q4_K_M", QuantAdvisor.best(gemma, gib(7.4), 4096, false)?.type)
    }

    @Test fun twelveGbPhonePicksQ5KM() {
        assertEquals("Q5_K_M", QuantAdvisor.best(qwen, gib(11.2), 4096, false)?.type)
    }

    @Test fun sixGbPhonePicksQ40() {
        assertEquals("Q4_0", QuantAdvisor.best(gemma, gib(5.5), 2048, false)?.type)
        assertEquals("Q4_0", QuantAdvisor.best(qwen, gib(5.5), 2048, false)?.type)
    }

    @Test fun fourGbPhoneFallsToSmallestThatFits() {
        val best = QuantAdvisor.best(qwen, gib(3.6), 1024, true)!!
        // Nothing fits a 4 GB phone well: the advisor still offers the smallest file.
        assertEquals("UD-Q2_K_XL", best.type)
    }

    @Test fun liteModeGoesOneTierDown() {
        assertEquals(QuantType.Q4_0, QuantAdvisor.targetFor(gib(7.4), liteMode = true))
        assertEquals(QuantType.Q4_K_M, QuantAdvisor.targetFor(gib(7.4), liteMode = false))
    }

    @Test fun ramEstimateGrowsWithContextAndShrinksInLiteMode() {
        val q = qwen.quants.first { it.type == "Q4_K_M" }
        val small = QuantAdvisor.estimateRamBytes(qwen, q, 1024)
        val big = QuantAdvisor.estimateRamBytes(qwen, q, 8192)
        assertTrue(big > small)
        assertTrue(QuantAdvisor.estimateRamBytes(qwen, q, 8192, liteMode = true) < big)
    }

    @Test fun quantTypeFromFileName() {
        assertEquals(QuantType.Q4_K_M, QuantType.fromFileName("Foo-7B-Instruct-Q4_K_M.gguf"))
        assertEquals(QuantType.Q8_0, QuantType.fromFileName("foo.q8_0.gguf"))
        assertNull(QuantType.fromFileName("foo-f16.gguf"))
        assertEquals(QuantType.UD_Q2_K_XL, QuantType.fromFileName("Qwen3.5-4B-UD-Q2_K_XL.gguf"))
    }

    @Test fun badgeRuleIsUntouchedAndFastIsQ40() {
        // "Melhor" still comes from the advisor; "Rápida" is only the plain name of Q4_0.
        assertEquals("Q4_0", QuantAdvisor.best(gemma, gib(5.5), 2048, false)?.type)
        assertEquals("Rápida", QuantType.Q4_0.friendly)
        assertEquals("Equilibrada", QuantAdvisor.best(qwen, gib(7.4), 4096, false)?.quant?.friendly)
    }
}
