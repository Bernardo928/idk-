package app.localllm

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ApplicationProvider
import app.localllm.chat.ChatPhase
import app.localllm.chat.ChatViewModel
import app.localllm.chat.ConversationStore
import app.localllm.chat.SavedMessage
import app.localllm.cloud.CloudTarget
import app.localllm.cloud.Provider
import app.localllm.cloud.ProviderConfig
import app.localllm.engine.EngineException
import app.localllm.engine.FinishReason
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class ChatViewModelTest {
    private lateinit var app: TestApp
    private lateinit var vm: ChatViewModel
    private val fake get() = app.fake
    private var now = 0L
    private lateinit var modelId: String

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val spec = app.models.catalog.models.first { it.id.startsWith("gemma") }
        val quant = spec.quants.first { it.type == "Q4_K_M" }
        val dir = app.models.dirOf(spec.id).apply { mkdirs() }
        File(dir, quant.file).writeText("GGUF")
        File(dir, "model.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant)))
        modelId = spec.id
        runBlocking { app.settings.setActiveModel(spec.id) }
        app.models.refresh()
    }

    @After fun tearDown() { if (::vm.isInitialized) vm.stop() }

    private fun start(): ChatViewModel {
        vm = ChatViewModel(app)
        vm.clock = { now }
        await("model and settings") { (vm.activeModel.value != null || vm.activeCloud.value != null) && vm.settings.value != null }
        return vm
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

    private fun awaitDone() = await("end of reply") { !vm.generating.value }
    private fun awaitPhase(p: ChatPhase) = await("phase $p") { vm.phase.value == p }
    private fun awaitPaused(n: Int) = await("engine pause #$n") { fake.paused.get() >= n }

    /** Lets the paused engine go on, waits for its next pause and for the screen to take what it sent. */
    private fun step() { val n = fake.paused.get() + 1; fake.resume(); awaitPaused(n); idle() }

    private fun saved(id: String = vm.currentId.value): List<SavedMessage> = runBlocking {
        vm.awaitSaved()
        ConversationStore(app.filesDir).load(id)
    }

    private fun replyText() = vm.messages.last().text.value

    // --- basics ---

    @Test fun sendWritesTheReplyAndSavesIt() {
        start()
        fake.say("Olá", ", mundo")
        vm.send("  oi  ")
        awaitDone()
        assertEquals(listOf("user" to "oi", "assistant" to "Olá, mundo"), vm.messages.map { it.role to it.text.value })
        assertEquals(ChatPhase.Idle, vm.phase.value)
        assertNull(vm.error.value)
        assertEquals(listOf(SavedMessage("user", "oi"), SavedMessage("assistant", "Olá, mundo")), saved())
        assertEquals("oi", vm.conversations.value.single().title)
    }

    @Test fun engineGetsTheWholeConversationWithoutTheReasoning() {
        start()
        fake.say("<think>pensando</think>Primeira")
        vm.send("um"); awaitDone()
        fake.say("Segunda")
        vm.send("dois"); awaitDone()
        val sent = fake.requests.last().messages
        assertEquals(listOf("system", "user", "assistant", "user"), sent.map { it.role })
        assertEquals(listOf("um", "Primeira", "dois"), sent.drop(1).map { it.content })
    }

    @Test fun twoUserMessagesInARowAreMergedForTheEngine() {
        start()
        fake.loadGate = CompletableDeferred()
        vm.send("primeira"); awaitPhase(ChatPhase.Opening)
        vm.stop()
        fake.say("nova")
        vm.send("segunda")
        fake.loadGate!!.complete(Unit)
        awaitDone()
        val sent = fake.requests.last().messages
        assertEquals(listOf("system", "user"), sent.map { it.role })
        assertEquals("primeira\n\nsegunda", sent[1].content)
    }

    // --- stop ---

    @Test fun stopWhileTheAiIsOpeningResetsTheScreenAtOnceAndTheNextSendWorks() {
        start()
        fake.loadGate = CompletableDeferred() // the opening cannot be interrupted
        vm.send("primeira")
        awaitPhase(ChatPhase.Opening)
        assertTrue(vm.generating.value)

        vm.stop()
        assertEquals(ChatPhase.Idle, vm.phase.value)
        assertFalse(vm.generating.value)
        assertEquals(listOf("user"), vm.messages.map { it.role }) // the empty bubble is gone
        assertNull(vm.error.value)

        fake.say("nova")
        vm.send("segunda")
        assertTrue(vm.generating.value)
        fake.loadGate!!.complete(Unit)
        awaitDone()
        assertEquals("nova", replyText())
        assertEquals(listOf("user", "user", "assistant"), vm.messages.map { it.role })
    }

    @Test fun stopWhileReadingKeepsWhatWasWritten() {
        start()
        fake.script = listOf(Step.Text("meio"), Step.Pause)
        vm.send("oi")
        awaitPaused(1); idle()
        vm.stop()
        assertEquals(ChatPhase.Idle, vm.phase.value)
        assertEquals("meio", replyText())
        assertTrue(vm.messages.last().cut.value) // "Continuar" picks it up from here
        assertEquals(listOf("user" to "oi", "assistant" to "meio"), saved().map { it.role to it.text })
    }

    @Test fun anOldReplyNeverWritesIntoTheNewConversation() {
        start()
        fake.loadGate = CompletableDeferred()
        vm.send("primeira"); awaitPhase(ChatPhase.Opening)
        val old = vm.currentId.value
        vm.stop()
        vm.newChat()
        assertNotEquals(old, vm.currentId.value)
        fake.say("nova")
        vm.send("segunda")
        fake.loadGate!!.complete(Unit)
        awaitDone()
        assertEquals(listOf("user" to "segunda", "assistant" to "nova"), vm.messages.map { it.role to it.text.value })
        assertEquals(listOf(SavedMessage("user", "primeira")), saved(old))
    }

    // --- phases ---

    @Test fun phasesFollowTheEngine() {
        start()
        fake.loadGate = CompletableDeferred()
        fake.script = listOf(
            Step.Reading(30), Step.Pause,
            Step.Text("<think>hm"), Step.Pause,
            Step.Text("</think>Oi"), Step.Pause,
        )
        vm.send("oi")
        awaitPhase(ChatPhase.Opening)
        fake.loadGate!!.complete(Unit)
        awaitPaused(1); idle()
        assertEquals(ChatPhase.Reading(30), vm.phase.value)
        step()
        assertEquals(ChatPhase.Thinking, vm.phase.value)
        step()
        assertEquals(ChatPhase.Writing, vm.phase.value)
        fake.resume(); awaitDone()
        assertEquals(ChatPhase.Idle, vm.phase.value)
    }

    @Test fun phaseOnlyChangesWhenItReallyChanges() {
        start()
        fake.script = listOf(Step.Reading(10), Step.Pause, Step.Reading(10), Step.Pause, Step.Reading(20), Step.Pause)
        var changes = 0
        val handle = Snapshot.registerApplyObserver { changed, _ -> if (changed.any { it === vm.phase }) changes++ }
        try {
            vm.send("oi")
            Snapshot.sendApplyNotifications(); awaitPaused(1); idle(); Snapshot.sendApplyNotifications()
            val afterFirst = changes
            step(); Snapshot.sendApplyNotifications()
            assertEquals("same percent again", afterFirst, changes)
            step(); Snapshot.sendApplyNotifications()
            assertEquals(afterFirst + 1, changes)
        } finally { handle.dispose() }
    }

    // --- screen and disk timing ---

    @Test fun screenTextUpdatesAtMost15TimesPerSecond() {
        start()
        fake.script = listOf(
            Step.Text("a"), Step.Pause, Step.Text("b"), Step.Pause, Step.Text("c"), Step.Pause,
        )
        now = 1_000_000_000L
        vm.send("oi")
        awaitPaused(1); idle()
        assertEquals("a", replyText())
        now += 10_000_000L // 10 ms later
        step()
        assertEquals("b is held back", "a", replyText())
        now += 100_000_000L
        step()
        assertEquals("abc", replyText())
        fake.resume(); awaitDone()
        assertEquals("abc", replyText())
    }

    @Test fun lastTextAlwaysShowsAtTheEnd() {
        start()
        now = 5L
        fake.say("a", "b", "c") // all within the same instant
        vm.send("oi"); awaitDone()
        assertEquals("abc", replyText())
    }

    @Test fun savesOnSendThenEveryFiveSecondsThenAtTheEnd() {
        start()
        fake.script = listOf(Step.Text("um"), Step.Pause, Step.Text(" dois"), Step.Pause, Step.Text(" três"), Step.Pause)
        now = 0L
        vm.send("pergunta")
        awaitPaused(1); idle()
        assertEquals("question saved right away", listOf(SavedMessage("user", "pergunta")), saved())
        now = 1_000_000_000L
        step()
        assertEquals("not yet 5 s", 1, saved().size)
        now = 6_000_000_000L
        step()
        // The app could die now: what was written is there, and can be continued.
        assertEquals(SavedMessage("assistant", "um dois três", cut = true), saved()[1])
        fake.resume(); awaitDone()
        assertEquals(SavedMessage("assistant", "um dois três", cut = false), saved()[1])
    }

    // --- cut replies, retry ---

    @Test fun lengthLimitMarksTheReplyCutAndContinueUsesThePrefill() {
        start()
        fake.say("<think>a</think>Meio"); fake.reason = FinishReason.LENGTH
        vm.send("oi"); awaitDone()
        assertTrue(vm.messages.last().cut.value)
        assertTrue(saved()[1].cut)

        fake.say(" e fim"); fake.reason = FinishReason.END
        vm.continueReply(); awaitDone()
        val req = fake.requests.last()
        assertEquals("<think>a</think>Meio", req.prefill)
        assertEquals(listOf("system", "user"), req.messages.map { it.role })
        assertEquals(2, vm.messages.size)
        assertEquals("<think>a</think>Meio e fim", replyText())
        assertFalse(vm.messages.last().cut.value)
    }

    @Test fun continueOnTheCloudAsksToGoOnWithoutShowingThatMessage() {
        connectCloud()
        start()
        var seen: Triple<String, List<Pair<String, String>>, String>? = null
        var reply = "Parte um"
        vm.cloudStream = { _, system, history, user -> seen = Triple(system, history, user); flow { emit(reply) } }
        vm.send("oi"); awaitDone()
        assertEquals("oi", seen!!.third)
        assertEquals(emptyList<Pair<String, String>>(), seen!!.second)
        assertFalse(vm.messages.last().cut.value) // the cloud never says why it ended: normal end

        vm.messages.last().cut.value = true
        reply = " e dois"
        vm.continueReply(); awaitDone()
        assertEquals("Continue de onde parou.", seen!!.third)
        assertEquals(listOf("user" to "oi", "assistant" to "Parte um"), seen!!.second)
        assertEquals(listOf("user" to "oi", "assistant" to "Parte um e dois"), vm.messages.map { it.role to it.text.value })
    }

    @Test fun retryWritesTheLastReplyAgain() {
        start()
        fake.say("primeira")
        vm.send("oi"); awaitDone()
        fake.say("segunda")
        vm.retry(); awaitDone()
        assertEquals(listOf("user" to "oi", "assistant" to "segunda"), vm.messages.map { it.role to it.text.value })
        assertEquals(fake.requests[0].messages, fake.requests[1].messages)
    }

    @Test fun retryWorksAfterAnError() {
        start()
        fake.script = listOf(Step.Fail(EngineException("A IA fechou. Tente de novo.")))
        vm.send("oi"); awaitDone()
        assertEquals("A IA fechou. Tente de novo.", vm.error.value)
        assertEquals(listOf("user"), vm.messages.map { it.role })
        fake.say("agora vai")
        vm.retry(); awaitDone()
        assertNull(vm.error.value)
        assertEquals(listOf("user" to "oi", "assistant" to "agora vai"), vm.messages.map { it.role to it.text.value })
    }

    @Test fun unknownFailureShowsPlainWordsNotTheExceptionName() {
        start()
        fake.script = listOf(Step.Fail(IllegalStateException("boom")))
        vm.send("oi"); awaitDone()
        val e = vm.error.value!!
        assertFalse(e, e.contains("Exception") || e.contains("boom"))
        assertTrue(e, e.contains("Refazer"))
    }

    @Test fun failureAfterSomeTextKeepsTheText() {
        start()
        fake.script = listOf(Step.Text("meio"), Step.Pause, Step.Fail())
        vm.send("oi")
        awaitPaused(1); idle()
        fake.resume(); awaitDone()
        assertEquals("meio", replyText())
        assertNotNull(vm.error.value)
    }

    // --- empty replies ---

    @Test fun emptyReplyRemovesTheBubbleAndSaysSo() {
        start()
        fake.script = emptyList()
        vm.send("oi"); awaitDone()
        assertEquals(listOf("user"), vm.messages.map { it.role })
        assertEquals("A IA não respondeu. Toque em Refazer.", vm.error.value)
    }

    @Test fun reasoningOnlyReplyCountsAsEmpty() {
        start()
        fake.say("<think>só pensei</think>")
        vm.send("oi"); awaitDone()
        assertEquals(listOf("user"), vm.messages.map { it.role })
        assertEquals("A IA não respondeu. Toque em Refazer.", vm.error.value)
    }

    @Test fun reasoningCutByTheLimitIsCutNotEmpty() {
        start()
        fake.say("<think>pensando sem parar"); fake.reason = FinishReason.LENGTH
        vm.send("oi"); awaitDone()
        assertEquals(2, vm.messages.size)
        assertTrue(vm.messages.last().cut.value)
        assertNull(vm.error.value)
    }

    // --- conversations ---

    @Test fun newChatKeepsTheOldOneInTheList() {
        start()
        vm.newChat()
        assertTrue("an empty chat is not saved", saved().isEmpty() && vm.conversations.value.isEmpty())
        fake.say("a"); vm.send("primeira"); awaitDone()
        val first = vm.currentId.value
        vm.newChat()
        assertNotEquals(first, vm.currentId.value)
        assertTrue(vm.messages.isEmpty())
        fake.say("b"); vm.send("segunda"); awaitDone(); saved()
        assertEquals(listOf("segunda", "primeira"), vm.conversations.value.map { it.title })

        vm.open(first)
        await("conversation opened") { vm.messages.size == 2 }
        assertEquals(first, vm.currentId.value)
        assertEquals(listOf("primeira", "a"), vm.messages.map { it.text.value })
    }

    @Test fun clearIsNewChat() {
        start()
        fake.say("a"); vm.send("x"); awaitDone()
        vm.clear()
        assertTrue(vm.messages.isEmpty())
        saved()
        assertEquals(1, vm.conversations.value.size)
    }

    @Test fun deleteCurrentStartsAFreshChatAndDeleteAllEmptiesTheList() {
        start()
        fake.say("a"); vm.send("um"); awaitDone()
        val one = vm.currentId.value
        vm.newChat()
        fake.say("b"); vm.send("dois"); awaitDone()
        vm.delete(vm.currentId.value)
        assertTrue(vm.messages.isEmpty())
        saved()
        assertEquals(listOf(one), vm.conversations.value.map { it.id })
        vm.deleteAll()
        saved()
        assertTrue(vm.conversations.value.isEmpty())
    }

    @Test fun oldChatsAreMigratedAndTheLatestOpens() {
        File(app.models.dirOf(modelId), "chat.json").writeText(
            CatalogParser.json.encodeToString(
                ListSerializer(SavedMessage.serializer()),
                listOf(SavedMessage("user", "antiga"), SavedMessage("assistant", "resposta")),
            )
        )
        start()
        await("migration") { vm.messages.size == 2 }
        assertEquals("antiga", vm.conversations.value.single().title)
        assertEquals("resposta", replyText())
        assertFalse(File(app.models.dirOf(modelId), "chat.json").exists())
    }

    @Test fun switchingAiKeepsTheMessagesAndStopsTheReply() {
        start()
        fake.script = listOf(Step.Text("meio"), Step.Pause)
        vm.send("oi")
        awaitPaused(1); idle()
        vm.selectModel("outra")
        await("stopped") { !vm.generating.value }
        assertEquals(listOf("user" to "oi", "assistant" to "meio"), vm.messages.map { it.role to it.text.value })
        assertEquals("meio", saved()[1].text)
    }

    // --- warm up, speed ---

    @Test fun warmUpOpensTheAiOnceEvenWhenCalledAgain() {
        start()
        fake.loadGate = CompletableDeferred()
        repeat(3) { vm.warmUp() }
        await("opening") { fake.loads == 1 }
        fake.loadGate!!.complete(Unit)
        await("ready") { vm.engineState.value is app.localllm.engine.EngineState.Ready }
        vm.warmUp(); idle()
        assertEquals(1, fake.loads)
        assertFalse(vm.generating.value)
    }

    @Test fun speedIsInWordsAndInTokensWhenAdvanced() {
        start()
        fake.say("a"); fake.tokensPerSec = 16.0
        vm.send("oi"); awaitDone()
        assertEquals("12 palavras por segundo", vm.speed.value)

        runBlocking { app.settings.setAdvanced(true) }
        await("advanced") { vm.settings.value?.advanced == true }
        vm.send("de novo"); awaitDone()
        assertEquals("16.0 tokens/s", vm.speed.value)
    }

    // --- helpers ---

    private fun connectCloud(): CloudTarget {
        val t = CloudTarget(Provider.OLLAMA, "m")
        app.cloud.save(Provider.OLLAMA, ProviderConfig(model = "m"))
        runBlocking { app.settings.setActiveModel(t.key) }
        return t
    }

    // --- changing the last question ---

    @Test fun editingReplacesTheQuestionOnlyWhenSent() {
        start()
        fake.say("Primeira"); vm.send("um"); awaitDone()
        fake.say("Segunda"); vm.send("dois"); awaitDone()
        vm.draft.value = "rascunho"
        vm.editLast()
        assertEquals("dois", vm.draft.value)
        assertEquals(4, vm.messages.size)
        vm.cancelEdit()
        assertEquals("rascunho", vm.draft.value)
        assertEquals(4, saved().size)

        vm.editLast()
        fake.say("Nova"); vm.send("dois e meio"); awaitDone()
        val expected = listOf("user" to "um", "assistant" to "Primeira", "user" to "dois e meio", "assistant" to "Nova")
        assertEquals(expected, vm.messages.map { it.role to it.text.value })
        assertEquals(expected, saved().map { it.role to it.text })
        assertEquals(listOf("um", "Primeira", "dois e meio"), fake.requests.last().messages.takeLast(3).map { it.content })
        assertFalse(vm.editing.value)
        assertEquals("rascunho", vm.draft.value)
    }

    @Test fun editingWorksAfterAnErrorAndEndsWithTheConversation() {
        start()
        fake.script = listOf(Step.Fail(EngineException("falhou"))); vm.send("um"); awaitDone()
        vm.editLast()
        fake.say("ok"); vm.send("outra"); awaitDone()
        assertEquals(listOf("outra", "ok"), vm.messages.map { it.text.value })
        vm.editLast()
        vm.newChat()
        assertFalse(vm.editing.value)
        assertEquals("", vm.draft.value)
        // Sending now must not eat anything of the conversation that was left.
        val old = vm.conversations.value.single().id
        vm.send("de novo"); awaitDone()
        assertEquals(2, saved(old).size)
    }

    // --- text from another app ---

    @Test fun textFromAnotherAppWaitsInAConversationOfItsOwn() {
        start()
        vm.send("um"); awaitDone()
        vm.draft.value = "O que acha?"
        vm.receive("Texto do outro app")
        assertEquals("O que acha?\n\nTexto do outro app", vm.draft.value)
        assertTrue(vm.received.value)
        assertTrue(vm.messages.isEmpty())
        assertEquals(1, fake.requests.size)
        vm.send(vm.draft.value); awaitDone()
        assertFalse(vm.received.value)
        assertEquals(2, vm.conversations.value.size)
    }

    @Test fun textFromAnotherAppDoesNotStopAReply() {
        start()
        fake.script = listOf(Step.Text("a"), Step.Pause, Step.Text("b"))
        vm.send("um"); awaitPaused(1)
        vm.receive("texto")
        assertTrue(vm.generating.value)
        fake.resume(); awaitDone()
        assertEquals("ab", replyText())
        assertEquals("texto", vm.draft.value)
    }
}
