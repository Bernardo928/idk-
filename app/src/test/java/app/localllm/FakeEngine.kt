package app.localllm

import app.localllm.engine.BenchNumbers
import app.localllm.engine.EngineException
import app.localllm.engine.FinishReason
import app.localllm.engine.GenEvent
import app.localllm.engine.GenRequest
import app.localllm.engine.LlmEngine
import app.localllm.engine.LoadConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.atomic.AtomicInteger

/** One thing the fake engine does while writing a reply. */
sealed interface Step {
    data class Reading(val percent: Int) : Step
    data class Text(val piece: String) : Step
    data class Delay(val ms: Long) : Step
    /** Waits until the test calls [FakeEngine.resume]. */
    data object Pause : Step
    data class Fail(val error: Exception = EngineException("falhou")) : Step
}

/** A scripted engine: no model, no native code. Tests steer it with [script], [loadGate] and [resume]. */
class FakeEngine : LlmEngine {
    override val name = "fake"

    var script: List<Step> = listOf(Step.Text("ok"))
    var reason = FinishReason.END
    var tokens = 8
    var tokensPerSec = 16.0

    /** When set, [load] waits for it, and cannot be interrupted (like the real one). */
    var loadGate: CompletableDeferred<Unit>? = null
    var loads = 0
    val requests = mutableListOf<GenRequest>()

    /** How many times a [Step.Pause] was reached: lets a test wait until the engine is idle. */
    val paused = AtomicInteger()

    private val resumes = Channel<Unit>(Channel.UNLIMITED)
    fun resume() { resumes.trySend(Unit) }

    fun say(vararg pieces: String) { script = pieces.map { Step.Text(it) } }

    override suspend fun load(cfg: LoadConfig) {
        loads++
        loadGate?.await()
    }

    override fun generate(req: GenRequest): Flow<GenEvent> = flow {
        requests += req
        for (step in script) when (step) {
            is Step.Reading -> emit(GenEvent.Reading(step.percent))
            is Step.Text -> emit(GenEvent.Text(step.piece))
            is Step.Delay -> delay(step.ms)
            Step.Pause -> { paused.incrementAndGet(); resumes.receive() }
            is Step.Fail -> throw step.error
        }
        emit(GenEvent.Done(reason, tokens, tokensPerSec))
    }

    override suspend fun unload() {}
    override suspend fun bench(pp: Int, tg: Int, reps: Int, threads: Int): BenchNumbers? = null
}
