package app.localllm

import app.localllm.ui.screens.SEARCH_FROM
import androidx.compose.ui.test.hasContentDescription
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.Locale
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.localllm.chat.ChatViewModel
import app.localllm.cloud.CloudTarget
import app.localllm.cloud.Provider
import app.localllm.cloud.ProviderConfig
import app.localllm.engine.EngineException
import app.localllm.engine.FinishReason
import app.localllm.models.CatalogParser
import app.localllm.models.DownloadState
import app.localllm.models.InstalledModel
import app.localllm.models.ModelSpec
import app.localllm.models.ModelsViewModel
import app.localllm.models.WaitReason
import app.localllm.ui.screens.ChatComposer
import app.localllm.ui.screens.ChatScreen
import app.localllm.ui.screens.SUGGESTIONS
import app.localllm.ui.screens.WelcomeContent
import app.localllm.ui.screens.composeProbe
import app.localllm.ui.screens.whenText
import app.localllm.ui.theme.Glass
import app.localllm.ui.theme.Motion
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * The chat tab as a person uses it: welcome, empty conversation, replies, sheets. Prints:
 * `gw.sh :app:recordRoborazziDebug --tests 'app.localllm.ChatFlowTest'` writes `chat_<name>` images into build/shots.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h852dp-xxhdpi")
class ChatFlowTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var app: TestApp
    private lateinit var vm: ChatViewModel
    private lateinit var models: ModelsViewModel
    private lateinit var shots: Shots
    private val fake get() = app.fake
    private var now = 0L
    private var opened = 0
    private lateinit var spec: ModelSpec

    @Before fun setUp() {
        Glass.liquid = false
        app = ApplicationProvider.getApplicationContext()
        spec = app.models.catalog.models.first { it.id.startsWith("gemma") }
    }

    @After fun tearDown() {
        composeProbe = null
        if (::vm.isInitialized) vm.stop()
        Motion.enabled = false; Glass.liquid = false
    }

    private fun installFake() {
        val quant = spec.quants.first { it.type == "Q4_K_M" }
        val dir = app.models.dirOf(spec.id).apply { mkdirs() }
        File(dir, quant.file).writeText("GGUF")
        File(dir, "model.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant)))
        runBlocking { app.settings.setActiveModel(spec.id) }
        app.models.refresh()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun await(what: String, cond: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (true) {
            idle(); compose.waitForIdle()
            if (cond()) return
            check(System.nanoTime() < end) { "timed out waiting for $what" }
            Thread.sleep(5)
        }
    }

    /** The chat tab with the composer above a stand-in for the tab bar, like the app lays it out. */
    private fun showChat(withAi: Boolean = true) {
        if (withAi) installFake()
        vm = ChatViewModel(app)
        vm.clock = { now }
        models = ModelsViewModel(app)
        if (withAi) await("model and settings") { vm.activeModel.value != null && vm.settings.value != null }
        shots = Shots(compose)
        shots.show {
            val dock = if (withAi) 150.dp else 80.dp
            CompositionLocalProvider(LocalBottomBar provides dock) {
                Box(Modifier.fillMaxSize()) {
                    ChatScreen(vm, models, openModels = { opened++ })
                    if (withAi) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 80.dp)) { ChatComposer(vm) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun sent(text: String) {
        vm.send(text)
        await("end of reply") { !vm.generating.value }
    }

    private fun clipText(): String =
        (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()

    // --- pure ---

    @Test fun whenTextSaysNowTodayYesterdayAndDate() {
        val zone = ZoneOffset.UTC
        fun ms(y: Int, mo: Int, d: Int, h: Int = 0, mi: Int = 0) = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()
        val now = ms(2026, 12, 22, 15, 0)
        assertEquals("agora", whenText(now - 30_000, now, zone))
        assertEquals("hoje, 13:00", whenText(ms(2026, 12, 22, 13, 0), now, zone))
        assertEquals("ontem", whenText(ms(2026, 12, 21, 23, 0), now, zone))
        assertEquals("10 de dez.", whenText(ms(2026, 12, 10, 8, 0), now, zone))
        assertEquals("5 de mar. de 2025", whenText(ms(2025, 3, 5, 8, 0), now, zone))
    }

    // --- welcome ---

    @Test fun welcomeOffersTheDownloadAndSaysItWorksOffline() {
        var taps = 0
        shots = Shots(compose)
        shots.show { WelcomeContent("Gemma", "Responde rápido.", "2,74 GB", DownloadState.Idle, null, { taps++ }, {}, { opened++ }) }
        compose.onNodeWithText("Baixar e começar").assertIsDisplayed().performClick()
        assertEquals(1, taps)
        compose.onNodeWithText("Escolher outra IA").performClick()
        assertEquals(1, opened)
        compose.onNode(hasText("funciona sem internet", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("ficam no celular", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("2,74 GB", substring = true)).assertIsDisplayed()
        shots.save("chat_boas_vindas")
    }

    @Test fun welcomeShowsProgressWaitingAndFailure() {
        var state by mutableStateOf<DownloadState>(DownloadState.Running(42, 100, 1))
        var cancels = 0
        var retries = 0
        shots = Shots(compose)
        shots.show { WelcomeContent("Gemma", "Responde rápido.", "2,74 GB", state, null, { retries++ }, { cancels++ }, {}) }
        compose.onNode(hasText("42%", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("faltam", substring = true)).assertIsDisplayed()
        compose.onNode(hasText("Pode sair do app", substring = true)).assertIsDisplayed()
        shots.save("chat_baixando")
        compose.onNodeWithText("Cancelar").performClick()
        assertEquals(1, cancels)

        state = DownloadState.Waiting(WaitReason.INTERNET)
        compose.onNodeWithText("Sem internet. Continua sozinho quando voltar.").assertIsDisplayed()
        shots.save("chat_sem_internet")

        state = DownloadState.Failed("O site não respondeu direito. Tente de novo daqui a pouco.")
        compose.onNode(hasText("O site não respondeu", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Tentar de novo").performClick()
        assertEquals(1, retries)
        shots.save("chat_falha_download")
    }

    @Test fun welcomeShowsTheNoticeFromTheViewModel() {
        shots = Shots(compose)
        shots.show { WelcomeContent("Gemma", "", "2,74 GB", DownloadState.Idle, "Faltam 1,2 GB livres no celular. Apague algo e tente de novo.", {}, {}, {}) }
        compose.onNode(hasText("Faltam 1,2 GB", substring = true)).assertIsDisplayed()
        compose.onNodeWithText("Baixar e começar").assertIsDisplayed()
    }

    @Test fun withoutAnAiTheChatTabIsTheWelcome() {
        showChat(withAi = false)
        compose.onNodeWithText("Baixar e começar").assertIsDisplayed()
    }

    // --- empty conversation ---

    @Test fun emptyConversationOffersFourQuestionsAndTappingOneSendsIt() {
        fake.say("Feliz aniversário, mãe!")
        showChat()
        compose.onNodeWithText("A IA pode errar. Confira o que for importante.").assertIsDisplayed()
        compose.onNode(hasText("Pergunte o que quiser")).assertIsDisplayed()
        shots.save("chat_vazia")
        assertEquals(4, SUGGESTIONS.size)
        compose.onNodeWithText("Escreva uma mensagem de aniversário para minha mãe").performClick()
        await("reply") { vm.messages.size == 2 && !vm.generating.value }
        assertEquals("Escreva uma mensagem de aniversário para minha mãe", vm.messages.first().text.value)
        compose.onNodeWithText("Feliz aniversário, mãe!").assertIsDisplayed()
    }

    // --- replies ---

    @Test fun formattedReplyHasCopyRedoAndTheSpeedAndNoContinue() {
        fake.say("Veja:\n\n- um\n- **dois**\n\n```kotlin\nval a = 1\n```")
        showChat()
        sent("lista")
        // One "Copiar" belongs to the code block, the other to the whole reply.
        assertEquals(2, compose.onAllNodesWithText("Copiar").fetchSemanticsNodes().size)
        compose.onNodeWithText("Refazer").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Continuar").fetchSemanticsNodes().size)
        compose.onNodeWithText("12 palavras por segundo").assertIsDisplayed()
        shots.save("chat_resposta")
    }

    @Test fun copyTakesOnlyTheAnswerAndRedoWritesAgain() {
        fake.say("<think>segredo do raciocínio</think>Resposta final")
        showChat()
        sent("oi")
        compose.onNodeWithText("Copiar").performClick()
        await("clipboard") { runCatching { clipText() }.getOrNull() == "Resposta final" }
        fake.say("Outra resposta")
        compose.onNodeWithText("Refazer").performClick()
        await("redo") { !vm.generating.value && vm.messages.last().text.value == "Outra resposta" }
        assertEquals(2, vm.messages.size)
    }

    @Test fun reasoningStartsClosedAndIsNamed() {
        fake.say("<think>segredo do raciocínio</think>Resposta final")
        showChat()
        sent("oi")
        compose.onNodeWithText("Como a IA pensou").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("segredo do raciocínio").fetchSemanticsNodes().size)
        compose.onNodeWithText("Como a IA pensou").performClick()
        compose.onNodeWithText("segredo do raciocínio").assertIsDisplayed()
    }

    @Test fun whileThinkingTheTitleIsPensandoAndStaysClosed() {
        fake.script = listOf(Step.Text("<think>vou pesar as opções"), Step.Pause)
        showChat()
        vm.send("oi")
        await("thinking") { fake.paused.get() >= 1 && compose.onAllNodesWithText("Pensando").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodesWithText("vou pesar as opções").fetchSemanticsNodes().size)
        shots.save("chat_pensando")
        fake.resume()
        await("end") { !vm.generating.value }
    }

    @Test fun aCutReplyCanContinue() {
        fake.say("Começo")
        fake.reason = FinishReason.LENGTH
        showChat()
        sent("conte uma história")
        compose.onNodeWithText("Continuar").assertIsDisplayed()
        fake.reason = FinishReason.END
        fake.say(" e fim")
        compose.onNodeWithText("Continuar").performClick()
        await("continued") { !vm.generating.value && vm.messages.last().text.value == "Começo e fim" }
        assertEquals(0, compose.onAllNodesWithText("Continuar").fetchSemanticsNodes().size)
    }

    @Test fun anErrorSaysWhatHappenedAndRedoWorks() {
        fake.script = listOf(Step.Fail(EngineException("A IA não conseguiu abrir. Feche outros apps e tente de novo.")))
        showChat()
        sent("oi")
        compose.onNode(hasText("A IA não conseguiu abrir", substring = true)).assertIsDisplayed()
        shots.save("chat_erro")
        fake.say("agora foi")
        compose.onNodeWithText("Refazer").performClick()
        await("redo") { !vm.generating.value && vm.messages.lastOrNull()?.text?.value == "agora foi" }
        assertEquals(0, compose.onAllNodesWithText("Não consegui responder").fetchSemanticsNodes().size)
    }

    // --- only the reply that is being written reads the changing text ---

    @Test fun aGrowingReplyOnlyRedrawsTheReply() {
        val counts = HashMap<String, Int>()
        composeProbe = { counts.merge(it, 1, Int::plus) }
        fake.script = (1..15).flatMap { listOf(Step.Text("a "), Step.Pause) }
        showChat()
        vm.send("oi")
        await("first piece") { fake.paused.get() >= 1 }
        val before = HashMap(counts)
        repeat(14) {
            now += 1_000_000_000L
            val next = fake.paused.get() + 1
            fake.resume()
            await("piece") { fake.paused.get() >= next }
        }
        val grew = counts.getValue("Reply") - before.getValue("Reply")
        assertTrue("the reply redraws as it grows ($grew)", grew >= 10)
        for (part in listOf("ChatScreen", "ChatBody", "Header", "UserBubble")) {
            assertEquals("$part must not redraw while the reply grows", before.getValue(part), counts.getValue(part))
        }
        fake.resume()
        await("end") { !vm.generating.value }
    }

    // --- composer ---

    @Test fun sendBecomesStopInTheSamePlaceAndSize() {
        fake.script = listOf(Step.Text("x"), Step.Pause)
        showChat()
        compose.onNode(hasSetTextAction()).performTextInput("oi")
        val send = compose.onNodeWithContentDescription("Enviar").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription("Enviar").performClick()
        await("stop") { fake.paused.get() >= 1 }
        val stop = compose.onNodeWithContentDescription("Parar").fetchSemanticsNode().boundsInRoot
        assertEquals(send, stop)
        assertTrue(stop.width >= with(androidx.compose.ui.unit.Density(app.resources.displayMetrics.density)) { 48.dp.toPx() } - 1)
        compose.onNodeWithContentDescription("Parar").performClick()
        await("stopped") { !vm.generating.value }
        assertEquals("", vm.draft.value)
    }

    @Test fun theDraftSurvivesLeavingTheTab() {
        shots = Shots(compose)
        var visible by mutableStateOf(true)
        installFake()
        vm = ChatViewModel(app)
        shots.show { if (visible) ChatComposer(vm) }
        compose.onNode(hasSetTextAction()).performTextInput("rascunho")
        assertEquals("rascunho", vm.draft.value)
        visible = false; compose.waitForIdle()
        visible = true; compose.waitForIdle()
        compose.onNodeWithText("rascunho").assertIsDisplayed()
    }

    // --- sheets ---

    @Test fun conversationsSheetListsOpensAndDeletesWithConfirmation() {
        fake.say("ok")
        showChat()
        sent("Primeira conversa")
        compose.onNodeWithContentDescription("Nova conversa").performClick()
        sent("Segunda conversa")
        await("saved") { vm.conversations.value.size == 2 }
        compose.onNodeWithContentDescription("Conversas").performClick()
        compose.onNodeWithText("Primeira conversa").assertIsDisplayed()
        compose.onAllNodesWithText("agora").fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
        shots.save("chat_conversas")
        compose.onNodeWithText("Primeira conversa").performClick()
        await("opened") { vm.messages.firstOrNull()?.text?.value == "Primeira conversa" }
        compose.onNodeWithContentDescription("Conversas").performClick()
        compose.onNodeWithContentDescription("Apagar a conversa Segunda conversa").performClick()
        compose.onNode(hasText("Apagar esta conversa?")).assertIsDisplayed()
        assertEquals(2, vm.conversations.value.size)
        compose.onNodeWithText("Cancelar").performClick()
        compose.onNodeWithContentDescription("Apagar a conversa Segunda conversa").performClick()
        compose.onNodeWithText("Apagar").performClick()
        await("deleted") { vm.conversations.value.size == 1 }
    }

    @Test fun conversationsSheetHasAnEmptyState() {
        showChat()
        compose.onNodeWithContentDescription("Conversas").performClick()
        compose.onNode(hasText("Nenhuma conversa ainda")).assertIsDisplayed()
    }

    @Test fun modelPickerListsInstalledCloudAndDownloadMore() {
        app.cloud.save(Provider.OLLAMA, ProviderConfig(model = "llama3"))
        showChat()
        compose.onNode(hasText("no celular") and hasClickAction()).performClick()
        compose.onNode(hasText(spec.tagline, substring = true)).assertIsDisplayed()
        compose.onNode(hasText("As mensagens saem do celular", substring = true)).assertIsDisplayed()
        shots.save("chat_escolher_ia")
        runBlocking { app.settings.setActiveModel(CloudTarget(Provider.OLLAMA, "llama3").key) }
        compose.onNodeWithText("Baixar outra IA").performClick()
        assertEquals(1, opened)
    }

    // --- words ---

    private val forbidden = setOf(
        "modelo", "modelos", "token", "tokens", "quantização", "contexto", "temperatura", "thread", "threads", "gguf",
        "prompt", "benchmark", "inferência", "ram", "cpu", "llm",
    )

    private fun texts(n: SemanticsNode, out: MutableList<String>) {
        n.config.getOrNull(SemanticsProperties.Text)?.forEach { out += it.text }
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { out += it }
        n.children.forEach { texts(it, out) }
    }

    private fun assertNoTechnicalWords(where: String) {
        val all = mutableListOf<String>()
        texts(compose.onRoot(useUnmergedTree = true).fetchSemanticsNode(), all)
        val bad = all.flatMap { it.lowercase().split(Regex("[^\\p{L}\\p{N}]+")) }.filter { it in forbidden }
        assertTrue("$where: $bad in $all", bad.isEmpty())
    }

    @Test fun noTechnicalWordsInTheSimpleMode() {
        app.cloud.save(Provider.OLLAMA, ProviderConfig(model = "llama3"))
        fake.say("<think>hm</think>Ok")
        showChat()
        assertNoTechnicalWords("empty conversation")
        compose.onNode(hasText("no celular") and hasClickAction()).performClick()
        assertNoTechnicalWords("picker")
        shots.sheets.close(); compose.waitForIdle()
        sent("oi")
        assertNoTechnicalWords("conversation")
        compose.onNodeWithContentDescription("Conversas").performClick()
        assertNoTechnicalWords("conversations")
        shots.sheets.close(); compose.waitForIdle()
    }

    @Test fun noTechnicalWordsInTheWelcome() {
        shots = Shots(compose)
        shots.show {
            WelcomeContent("Gemma", "Responde rápido.", "2,74 GB", DownloadState.Idle, "Faltam 1 GB livres no celular.", {}, {}, {})
        }
        assertNoTechnicalWords("welcome")
        assertFalse(forbidden.isEmpty())
    }

    // --- edit, share, text from other apps, search ---

    @Test fun editPutsTheQuestionInTheFieldAndSaysTheAnswerWillChange() {
        fake.say("Resposta")
        showChat()
        sent("pergunta com erro")
        assertEquals(1, compose.onAllNodesWithText("Editar").fetchSemanticsNodes().size)
        compose.onNodeWithText("Editar").performClick()
        compose.onNodeWithText("A resposta antiga será trocada").assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("pergunta com erro")).assertIsDisplayed()
        shots.save("chat_editar")
        compose.onNode(hasSetTextAction()).performTextInput("!") // typed where the cursor is: at the end
        assertEquals("pergunta com erro!", vm.draft.value)
        compose.onNodeWithText("Cancelar").performClick()
        assertEquals("", vm.draft.value)
        assertEquals(2, vm.messages.size)
    }

    @Test fun shareSendsOnlyTheCleanAnswer() {
        fake.say("<think>segredo</think>**Pronto**")
        showChat()
        sent("oi")
        compose.onNodeWithText("Compartilhar").performClick()
        val chooser = shadowOf(app).nextStartedActivity
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("Pronto", send.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test fun receivedTextOffersWhatToDoAndSendsItWithTheText() {
        fake.say("Resumo")
        showChat()
        vm.receive("Um texto longo")
        compose.onNodeWithText("O que a IA faz com este texto?").assertIsDisplayed()
        shots.save("chat_texto_recebido")
        compose.onNodeWithText("Resuma este texto").performClick()
        await("reply") { vm.messages.size == 2 && !vm.generating.value }
        assertEquals("Resuma este texto:\n\nUm texto longo", vm.messages.first().text.value)
        assertEquals("", vm.draft.value)
    }

    @Test fun searchAppearsWithManyConversationsAndFindsByTheAnswer() {
        showChat()
        repeat(SEARCH_FROM) { i ->
            fake.say(if (i == 2) "Leve casaco para Curitiba" else "ok")
            vm.newChat(); sent("Pergunta $i")
        }
        await("saved") { vm.conversations.value.size == SEARCH_FROM }
        compose.onNodeWithContentDescription("Conversas").performClick()
        val field = hasSetTextAction() and hasContentDescription("Buscar nas conversas")
        shots.save("chat_busca")
        compose.onNode(field).performTextInput("curitiba")
        compose.mainClock.advanceTimeBy(300)
        await("filtered") { compose.onAllNodesWithText("Pergunta 4").fetchSemanticsNodes().isEmpty() }
        compose.onAllNodesWithText("Pergunta 2")[0].assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("curitiba")).performTextInput(" xyz")
        compose.mainClock.advanceTimeBy(300)
        await("nothing") { compose.onAllNodesWithText("Nenhuma conversa tem isso.").fetchSemanticsNodes().isNotEmpty() }
    }

    // --- read aloud ---

    private fun voiceReady() {
        shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).onInitListener.onInit(TextToSpeech.SUCCESS)
        compose.waitForIdle()
    }

    @Test fun listenReadsOnlyTheAnswerAndANewQuestionStopsIt() {
        fake.say("<think>segredo</think>**Pronto**")
        showChat()
        ShadowTextToSpeech.addVoice(Voice("br", Locale.forLanguageTag("pt-BR"), 300, 200, false, emptySet()))
        sent("oi")
        compose.onNodeWithText("Ouvir").performClick()
        compose.onNodeWithText("Parar de ler").assertIsDisplayed()
        shots.save("chat_ouvindo")
        sent("outra")
        assertEquals(null, vm.speaker.speaking.value)
        compose.onNodeWithText("Ouvir").performClick()
        voiceReady()
        assertEquals(listOf("Pronto"), shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).spokenTextList.toList())
        await("end") { vm.speaker.speaking.value == null }
        compose.onNodeWithText("Ouvir").assertIsDisplayed()
    }

    @Test fun withoutAVoiceTheChatSaysHowToGetOne() {
        fake.say("Pronto")
        showChat()
        ShadowTextToSpeech.reset()
        sent("oi")
        compose.onNodeWithText("Ouvir").performClick()
        voiceReady()
        await("notice") { compose.onAllNodesWithText("Instalar uma voz").fetchSemanticsNodes().isNotEmpty() }
        shots.save("chat_sem_voz")
        compose.onNodeWithText("Instalar uma voz").performClick()
        assertEquals("com.android.settings.TTS_SETTINGS", shadowOf(app).nextStartedActivity.action)
    }
}
