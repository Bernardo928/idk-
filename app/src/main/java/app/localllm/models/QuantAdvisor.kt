package app.localllm.models

/**
 * Picks the quantization shown with the blue "Melhor" badge.
 *
 * On a phone CPU, decode speed is limited by memory bandwidth, so a bigger
 * file is slower on every token. The rule therefore targets the sweet spot
 * for the RAM tier instead of the biggest file that fits:
 *
 *  - >= 12 GB: Q5_K_M
 *  -  8–12 GB: Q4_K_M  (the community default for 3–4B models)
 *  -  6–8 GB:  Q4_0    (llama.cpp repacks it for ARM dotprod/i8mm: fastest 4-bit)
 *  -  < 6 GB:  Q3_K_M
 *
 * Lite mode moves one tier down. If the target does not fit in the RAM
 * budget, the next lower quant that fits wins.
 */
object QuantAdvisor {
    const val RAM_BUDGET_FRACTION = 0.6
    private const val OVERHEAD_BYTES = 350L * 1024 * 1024

    /**
     * Estimated resident memory for a model + KV cache at [ctx] tokens.
     * layers/kvHeads/headDim in the catalog count attention layers only
     * (hybrid models like Qwen3.5 keep a small fixed recurrent state instead).
     */
    fun estimateRamBytes(spec: ModelSpec, q: QuantFile, ctx: Int, liteMode: Boolean = false): Long {
        val kvBytesPerElem = if (liteMode) 1.07 else 2.0 // q8_0 vs f16
        val kv = (2.0 * spec.layers * spec.kvHeads * spec.headDim * ctx * kvBytesPerElem).toLong()
        // mmap keeps weights in the page cache; count them fully to stay safe.
        return q.sizeBytes + kv + OVERHEAD_BYTES
    }

    fun targetFor(totalRamBytes: Long, liteMode: Boolean): QuantType {
        val gib = totalRamBytes / (1024.0 * 1024 * 1024)
        // Phones report less than the marketed size (an "8 GB" phone shows ~7.2–7.6 GiB).
        val tiers = listOf(QuantType.Q3_K_M, QuantType.Q4_0, QuantType.Q4_K_M, QuantType.Q5_K_M)
        var idx = when {
            gib >= 10.5 -> 3
            gib >= 6.8 -> 2
            gib >= 5.0 -> 1
            else -> 0
        }
        if (liteMode) idx = (idx - 1).coerceAtLeast(0)
        return tiers[idx]
    }

    fun best(spec: ModelSpec, totalRamBytes: Long, ctx: Int, liteMode: Boolean): QuantFile? {
        val budget = (totalRamBytes * RAM_BUDGET_FRACTION).toLong()
        val target = targetFor(totalRamBytes, liteMode)
        val known = spec.quants.filter { it.quant != null }.sortedBy { it.quant!!.ordinal }
        val fitting = known.filter { estimateRamBytes(spec, it, ctx, liteMode) <= budget }
        return fitting.lastOrNull { it.quant!!.ordinal <= target.ordinal }
            ?: fitting.firstOrNull()
            ?: known.firstOrNull()
    }

    fun fits(spec: ModelSpec, q: QuantFile, totalRamBytes: Long, ctx: Int, liteMode: Boolean) =
        estimateRamBytes(spec, q, ctx, liteMode) <= totalRamBytes * RAM_BUDGET_FRACTION
}
