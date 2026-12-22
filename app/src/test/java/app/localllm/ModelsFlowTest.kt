package app.localllm

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf
import app.localllm.cloud.Provider
import app.localllm.models.CatalogParser
import app.localllm.models.DownloadState
import app.localllm.models.DownloadTuning
import app.localllm.models.HubException
import app.localllm.models.HubFile
import app.localllm.models.HubModel
import app.localllm.models.HubSource
import app.localllm.models.InstalledModel
import app.localllm.models.ModelsViewModel
import app.localllm.models.PendingInstall
import app.localllm.models.WaitReason
import app.localllm.ui.screens.CloudSheet
import app.localllm.ui.screens.HubSheet
import app.localllm.ui.screens.ModelsBody
import app.localllm.ui.screens.WelcomeContent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The "IAs" screen: simple mode first, advanced behind the switch, cloud and search in sheets. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h852dp-xxhdpi")
class ModelsFlowTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var app: TestApp
    private lateinit var vm: ModelsViewModel
    private lateinit var shots: Shots
    private val states = mutableMapOf<String, Flow<DownloadState>>()
    private var chatOpened = 0
    private var terminalOf: String? = null

    private val gemma get() = vm.catalog.first { it.id.startsWith("gemma") }
    private val qwen get() = vm.catalog.first { it.id.startsWith("qwen") }

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        // The settings file outlives the test app: start every test from the simple mode with nothing in use.
        runBlocking { app.settings.setAdvanced(false); app.settings.setActiveModel(null) }
        vm = ModelsViewModel(app)
        await { vm.settings.value?.advanced == false }
        shots = Shots(compose)
        DownloadTuning.freeBytes = { Long.MAX_VALUE / 2 }
    }

    @After fun tearDown() { DownloadTuning.freeBytes = { it.usableSpace } }

    /** The settings reach the view model from a background thread: let the main thread take them in. */
    private fun await(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        assertTrue("timed out", what())
    }

    private fun advanced() {
        runBlocking { app.settings.setAdvanced(true) }
        await { vm.settings.value?.advanced == true }
    }

    private fun install(spec: app.localllm.models.ModelSpec, type: String) {
        val quant = spec.quants.first { it.type == type }
        val dir = app.models.dirOf(spec.id).apply { mkdirs() }
        File(dir, quant.file).writeText("GGUF")
        File(dir, "model.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant)))
        app.models.refresh()
    }

    private fun showScreen() = shots.show {
        ModelsBody(vm, { terminalOf = it }, { chatOpened++ }) { id -> states[id] ?: flowOf(DownloadState.Idle) }
    }

    // ---- reading the screen ----

    private fun collect(n: SemanticsNode): List<String> = buildList {
        n.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { add(it) }
        n.children.forEach { addAll(collect(it)) }
    }

    private fun everything() = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap(::collect)

    /** Words a first-time user must never meet (the badge's spoken label is T3's and listed in the report). */
    private fun assertNoJargon(where: String) {
        val bad = Regex(
            "(?<![\\p{L}\\p{N}])(modelo|modelos|token|tokens|quantização|contexto|temperatura|thread|threads|gguf|prompt|" +
                "benchmark|inferência|ram|cpu|llm|servidor|servidores)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE,
        )
        val hits = everything().filter { it != BADGE_SPOKEN }.filter { bad.containsMatchIn(it) }
        assertTrue("$where: technical words on screen: $hits", hits.isEmpty())
    }

    private fun scrollTo(text: String) {
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(text, substring = true))
    }

    // ---- simple mode ----

    @Test fun simpleWithNothingInstalledShowsTwoTabsInstallAndBest() {
        showScreen()
        compose.onNodeWithText("IAs").assertIsDisplayed()
        compose.onAllNodesWithText(gemma.name).onFirst().assertIsDisplayed()
        compose.onNodeWithText("Instalar?").assertIsDisplayed()
        compose.onAllNodesWithText("Melhor").onFirst().assertIsDisplayed()
        // The sentence about what it is for, the short comparison, the size and whether it fits.
        compose.onNodeWithText(gemma.plain, substring = true).assertIsDisplayed()
        // Tabs say what each AI is good at; the name sits on the card.
        compose.onAllNodesWithText(gemma.tagline).onFirst().assertIsDisplayed()
        compose.onAllNodesWithText(qwen.tagline).onFirst().assertIsDisplayed()
        compose.onAllNodesWithText(qwen.name).assertCountEquals(0)
        compose.onNodeWithText("No celular").assertIsDisplayed()
        compose.onNodeWithText("Funciona neste celular", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Outras versões").assertIsDisplayed()
        // Nothing technical, no search, no terminal.
        compose.onAllNodes(hasContentDescription("Buscar no Hugging Face e Ollama")).assertCountEquals(0)
        assertNoJargon("simples vazio")
        shots.save("simples_vazio")
    }

    @Test fun theOtherTabShowsItsOwnSentence() {
        showScreen()
        compose.onNodeWithText(qwen.tagline).performClick()
        compose.onNodeWithText(qwen.plain, substring = true).assertIsDisplayed()
        compose.onNodeWithText(qwen.name).assertIsDisplayed()
    }

    @Test fun otherVersionsOpenWithPlainNamesAndSizes() {
        showScreen()
        compose.onAllNodesWithText("Caprichada").assertCountEquals(0)
        compose.onNodeWithText("Outras versões").performClick()
        scrollTo("Original")
        compose.onNodeWithText("Caprichada", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("Rápida", substring = true).onFirst().assertIsDisplayed()
        compose.onAllNodesWithText("Q4_K_M", substring = true).assertCountEquals(0)
        assertNoJargon("simples versões")
        shots.save("simples_versoes")
    }

    @Test fun aVersionThatDoesNotFitSaysSoAndPointsToOneThatDoes() {
        showScreen()
        compose.onNodeWithText("Outras versões").performClick()
        scrollTo("Original")
        compose.onNodeWithText("Original", substring = true).performClick()
        scrollTo("pesada demais")
        compose.onAllNodesWithText("Pesada demais para este celular", substring = true).onFirst().assertIsDisplayed()
        compose.onNodeWithText("pesada demais", substring = true).assertIsDisplayed()
        compose.onNodeWithText("funciona.", substring = true).assertIsDisplayed()
        assertNoJargon("não cabe")
    }

    @Test fun cloudComesAfterThePhoneAndIsExplainedInOneSentence() {
        showScreen()
        scrollTo("Na nuvem")
        compose.onNodeWithText("Na nuvem").assertIsDisplayed()
        compose.onNodeWithText("quem responde é o computador de uma empresa", substring = true).assertIsDisplayed()
        compose.onNodeWithText("saem do celular", substring = true).assertIsDisplayed()
        compose.onNodeWithText("pago direto à empresa", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Claude").assertIsDisplayed()
        compose.onNodeWithText("ChatGPT").assertIsDisplayed()
        compose.onAllNodesWithText("Ollama", substring = true).assertCountEquals(0)
        assertNoJargon("simples nuvem")
    }

    // ---- install, download, wait, fail ----

    @Test fun downloadingShowsBarPercentTimeSpeedAndHowToLeave() {
        val spec = vm.recommended
        states[spec.id] = MutableStateFlow(DownloadState.Running(1_200_000_000, 3_100_000_000, 8_000_000))
        showScreen()
        compose.onNodeWithText("38%", substring = true).assertIsDisplayed()
        compose.onNodeWithText("faltam", substring = true).assertIsDisplayed()
        compose.onNodeWithText("8,0 MB/s", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Pode sair do app: o download continua sozinho.").assertIsDisplayed()
        compose.onNodeWithText("Cancelar").assertIsDisplayed()
        compose.onAllNodesWithText("Instalar?").assertCountEquals(0)
        assertNoJargon("baixando")
        shots.save("simples_baixando")
    }

    @Test fun waitingSaysWhy() {
        val spec = vm.recommended
        states[spec.id] = flowOf(DownloadState.Waiting(WaitReason.INTERNET))
        showScreen()
        compose.onNodeWithText("Sem internet. Continua sozinho quando voltar.").assertIsDisplayed()
        compose.onNodeWithText("Cancelar").assertIsDisplayed()
    }

    @Test fun failedShowsReadyTextAndRetryClearsTheNotice() {
        val spec = vm.recommended
        states[spec.id] = flowOf(DownloadState.Failed("O site não respondeu direito. Tente de novo daqui a pouco."))
        showScreen()
        vm.notice.value = "Faltam 1,8 GB livres no celular. Apague algo e tente de novo."
        compose.onNodeWithText("O site não respondeu direito. Tente de novo daqui a pouco.").assertIsDisplayed()
        compose.onNodeWithText("Tentar de novo").performClick()
        assertNull(vm.notice.value)
    }

    /** Leaves an unfinished download of [spec] on disk: [done] bytes saved of a 20 MB file. */
    private fun partial(spec: app.localllm.models.ModelSpec, done: Boolean) {
        val quant = vm.best(spec) ?: spec.quants.first()
        val dir = app.models.dirOf(spec.id).apply { mkdirs() }
        File(dir, "pending.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant)))
        java.io.RandomAccessFile(File(dir, quant.file + ".part"), "rw").use { it.setLength(20L shl 20) }
        File(dir, quant.file + ".chunks").writeText(if (done) "1" else "0")
    }

    private fun parts(spec: app.localllm.models.ModelSpec) =
        app.models.dirOf(spec.id).list().orEmpty().filter { it.endsWith(".part") || it.endsWith(".chunks") || it == "pending.json" }

    @Test fun cancelAsksFirstWhenSomethingWasDownloadedAndDeletesOnlyIfConfirmed() {
        val spec = vm.recommended
        partial(spec, done = true)
        states[spec.id] = MutableStateFlow(DownloadState.Running(16L shl 20, 20L shl 20, 1))
        showScreen()
        compose.onNodeWithText("Cancelar").performClick()
        compose.onNodeWithText("Cancelar o download?").assertIsDisplayed()
        compose.onNodeWithText("O que já foi baixado será apagado.").assertIsDisplayed()
        compose.onNodeWithText("Continuar baixando").performClick()
        compose.onAllNodesWithText("Cancelar o download?").assertCountEquals(0)
        assertEquals(3, parts(spec).size)

        compose.onNodeWithText("Cancelar").performClick()
        compose.onNodeWithText("Cancelar download").performClick()
        await { parts(spec).isEmpty() }
        assertNull(vm.confirmCancel.value)
    }

    @Test fun cancelWithNothingDownloadedYetDoesNotAsk() {
        val spec = vm.recommended
        partial(spec, done = false)
        states[spec.id] = MutableStateFlow(DownloadState.Running(0, 20L shl 20, 0))
        showScreen()
        compose.onNodeWithText("Cancelar").performClick()
        compose.onAllNodesWithText("Cancelar o download?").assertCountEquals(0)
        await { parts(spec).isEmpty() }
    }

    @Test fun failedWithNothingInstalledOffersRetryAndGivingUp() {
        val spec = vm.recommended
        partial(spec, done = true)
        states[spec.id] = flowOf(DownloadState.Failed("Sem internet."))
        showScreen()
        compose.onNodeWithText("Tentar de novo").assertIsDisplayed()
        compose.onNodeWithText("Desistir").performClick()
        await { parts(spec).isEmpty() }
        assertNoJargon("falha")
    }

    @Test fun welcomeFailureCanBeGivenUp() {
        var gaveUp = 0
        shots.show {
            WelcomeContent(
                "Gemma", "", "2,74 GB", DownloadState.Failed("Sem internet."), null, {}, {}, {}, onGiveUp = { gaveUp++ },
            )
        }
        compose.onNodeWithText("Tentar de novo").assertIsDisplayed()
        compose.onNodeWithText("Desistir").performClick()
        assertEquals(1, gaveUp)
    }

    @Test fun failedChangeOfVersionKeepsWhatIsInstalledUsable() {
        install(gemma, "Q4_K_M")
        runBlocking { app.settings.setActiveModel(gemma.id) }
        states[gemma.id] = flowOf(DownloadState.Failed("O dono desta IA pede cadastro no site para baixar. Escolha outra IA."))
        showScreen()
        compose.onNodeWithText("O dono desta IA pede cadastro", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Conversar").assertIsDisplayed()
        compose.onNodeWithText("Apagar").assertIsDisplayed()
        compose.onNodeWithText("Instalada neste celular").assertIsDisplayed()
        compose.onNodeWithText("Desistir").assertIsDisplayed()
    }

    @Test fun noRoomShowsTheNoticeAndClosingClearsIt() {
        DownloadTuning.freeBytes = { 1_000_000_000L }
        showScreen()
        compose.onNodeWithText("Instalar?").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Faltam", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Fechar").performClick()
        assertNull(vm.notice.value)
        compose.onAllNodesWithText("Faltam", substring = true).assertCountEquals(0)
    }

    @Test fun meteredQuestionSaysTheSizeAndTheDataCost() {
        val spec = vm.recommended
        val q = vm.best(spec)!!
        showScreen()
        vm.confirm.value = PendingInstall(spec, q)
        compose.onNodeWithText("Usar dados móveis?").assertIsDisplayed()
        compose.onNodeWithText("pacote de dados", substring = true).assertIsDisplayed()
        compose.onNodeWithText("tem 3", substring = true).assertIsDisplayed() // gemma and qwen are 2 to 3 GB
        compose.onNodeWithText("Esperar o Wi-Fi").performClick()
        assertNull(vm.confirm.value)
    }

    // ---- installed ----

    @Test fun installedInUseLivesInItsOwnCardAndNowhereElse() {
        install(gemma, "Q4_K_M")
        runBlocking { app.settings.setActiveModel(gemma.id) }
        showScreen()
        // One place only: no separate list, and the name appears once (the tabs use the short descriptions).
        compose.onAllNodesWithText("Outras instaladas").assertCountEquals(0)
        compose.onAllNodesWithText("Instaladas").assertCountEquals(0)
        compose.onAllNodesWithText(gemma.name).assertCountEquals(1)
        compose.onNodeWithText("Instalada neste celular").assertIsDisplayed()
        compose.onNodeWithText("Em uso").assertIsDisplayed()
        compose.onNodeWithText("Conversar").assertIsDisplayed()
        compose.onAllNodesWithText("Instalar?").assertCountEquals(0)
        compose.onAllNodesWithText("Abrir terminal").assertCountEquals(0)
        assertNoJargon("instalada em uso")
        shots.save("simples_instalada")

        compose.onNodeWithText("Apagar").performClick()
        compose.onNodeWithText("Apagar ${gemma.name}?").assertIsDisplayed()
        compose.onNodeWithText("Volta 3,11 GB", substring = true).assertIsDisplayed()
        compose.onNodeWithText("conversas ficam", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Cancelar").performClick()
        compose.onAllNodesWithText("Apagar ${gemma.name}?").assertCountEquals(0)
        assertTrue(File(app.models.dirOf(gemma.id), "model.json").exists())

        compose.onNodeWithText("Apagar").performClick()
        compose.onNode(hasText("Apagar") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5_000) { !File(app.models.dirOf(gemma.id), "model.json").exists() }
    }

    @Test fun installedButNotInUseOffersUsarEsta() {
        install(gemma, "Q4_K_M")
        install(qwen, "Q4_K_M")
        runBlocking { app.settings.setActiveModel(qwen.id) }
        showScreen() // opens on the recommended AI, which is not the one in use
        compose.onNodeWithText("Instalada neste celular").assertIsDisplayed()
        compose.onAllNodesWithText("Em uso").assertCountEquals(0)
        compose.onAllNodesWithText("Conversar").assertCountEquals(0)
        assertNoJargon("instalada fora de uso")
        shots.save("simples_instalada_fora_de_uso")
        compose.onNodeWithText("Usar esta").performClick()
        await { vm.settings.value?.activeModelId == gemma.id }
        assertEquals(0, chatOpened)
        compose.onNodeWithText("Conversar").performClick()
        assertEquals(1, chatOpened)
    }

    @Test fun pickingAnotherVersionAddsTrocarWithoutLosingConversar() {
        install(gemma, "Q4_K_M")
        runBlocking { app.settings.setActiveModel(gemma.id) }
        showScreen()
        compose.onNodeWithText("Outras versões").performClick()
        scrollTo("Caprichada")
        compose.onNodeWithText("Caprichada", substring = true).performClick()
        compose.onNodeWithText("Trocar para a versão Caprichada").assertIsDisplayed()
        compose.onNodeWithText("Conversar").assertIsDisplayed()
        compose.onNodeWithText("Apagar").assertIsDisplayed()
        compose.onNodeWithText("Instalada neste celular, versão Equilibrada").assertIsDisplayed()
        assertNoJargon("trocar de versão")
        shots.save("simples_trocar")
    }

    @Test fun anInstalledAiOutsideTheTabsIsListedAfterThem() {
        val other = qwen.copy(id = "outra-ia", name = "Outra IA", preinstalled = false)
        install(other, "Q4_K_M")
        advanced()
        showScreen()
        scrollTo("Outras instaladas")
        compose.onNodeWithText("Outras instaladas").assertIsDisplayed()
        compose.onNodeWithText("Outra IA").assertIsDisplayed()
        compose.onNodeWithText("Abrir terminal").performClick()
        assertEquals("outra-ia", terminalOf)
    }

    // ---- advanced ----

    @Test fun advancedOpensTheVersionListWithTechnicalNamesTerminalAndSearch() {
        install(gemma, "Q4_K_M")
        advanced()
        showScreen()
        compose.onNodeWithContentDescription("Buscar no Hugging Face e Ollama").assertIsDisplayed()
        compose.onAllNodesWithText("Q4_K_M", substring = true).onFirst().assertIsDisplayed()
        compose.onNodeWithText("Abrir terminal").performClick()
        assertEquals(gemma.id, terminalOf)
        shots.save("avancado")
        scrollTo("Ollama")
        compose.onAllNodesWithText("Ollama", substring = true).onFirst().assertIsDisplayed()
    }

    // ---- cloud sheet ----

    private fun showCloud(p: Provider, connect: suspend (Provider, String, String?) -> String?) = shots.show {
        CloudSheet(vm, p, {}, { chatOpened++ }, connect)
    }

    @Test fun cloudSheetExplainsTheKeyHidesItAndGivesTheSteps() {
        showCloud(Provider.CLAUDE) { _, _, _ -> null }
        compose.onNodeWithText("saem do celular", substring = true).assertIsDisplayed()
        compose.onNodeWithText("como uma senha", substring = true).assertIsDisplayed()
        compose.onNodeWithText("1. ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("2. ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Abrir o site da Anthropic").assertIsDisplayed()
        compose.onAllNodesWithText("Endereço", substring = true).assertCountEquals(0)
        assertNoJargon("nuvem")
        shots.save("nuvem_claude")

        // What the screen reader and the screen get is the masked text; the raw one is only the field's input.
        fun spoken() = compose.onNodeWithContentDescription("Cole a chave aqui").fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text
        compose.onNodeWithContentDescription("Cole a chave aqui").performTextInput("sk-ant-segredo")
        assertFalse(spoken().contains("segredo"))
        compose.onNodeWithContentDescription("Mostrar a chave").performClick()
        assertEquals("sk-ant-segredo", spoken())
        compose.onNodeWithContentDescription("Esconder a chave").performClick()
        assertFalse(spoken().contains("segredo"))
    }

    @Test fun keyTestResultIsToldInWords() {
        var answer: String? = "Claude: chave inválida ou sem permissão."
        showCloud(Provider.CLAUDE) { _, _, _ -> answer }
        compose.onNodeWithContentDescription("Cole a chave aqui").performTextInput("abc")
        compose.onNodeWithText("Conectar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("A chave não foi aceita", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertNoJargon("chave recusada")
        shots.save("nuvem_chave_recusada")
        answer = null
        compose.onNodeWithText("Conectar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Chave aceita", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun addressAndOllamaAreAdvancedOnly() {
        showCloud(Provider.OPENAI) { _, _, _ -> null }
        compose.onAllNodesWithText("Endereço", substring = true).assertCountEquals(0)
    }

    @Test fun advancedCloudSheetOffersTheAddress() {
        advanced()
        showCloud(Provider.OLLAMA) { _, _, _ -> null }
        compose.onNodeWithText("Endereço do servidor", substring = true).assertIsDisplayed()
        shots.save("nuvem_ollama")
    }

    // ---- search (advanced) ----

    private fun showSearch(search: suspend (HubSource, String) -> List<HubModel>) = shots.show {
        HubSheet(vm, {}, search) { emptyList<HubFile>() }
    }

    @Test fun searchShowsResults() {
        advanced()
        showSearch { _, q ->
            listOf(
                HubModel(HubSource.HF, "unsloth/Qwen3-4B-GGUF", downloads = 1_234_000, likes = 312),
                HubModel(HubSource.HF, "bartowski/Llama-3.2-3B-Instruct-GGUF", downloads = 88_000, likes = 40),
            ).filter { q.isNotBlank() }
        }
        compose.onNode(hasContentDescription("Nome", substring = true)).performTextInput("qwen")
        compose.onNodeWithText("Buscar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Qwen3-4B-GGUF").fetchSemanticsNodes().isNotEmpty() }
        shots.save("busca_resultado")
    }

    @Test fun onlyTheWordsAndTheCountAreSpokenAsTheySearchGoes() {
        advanced()
        showSearch { _, _ -> listOf(HubModel(HubSource.HF, "a/One"), HubModel(HubSource.HF, "b/Two")) }
        compose.onNode(hasContentDescription("Nome", substring = true)).performTextInput("x")
        compose.onNodeWithText("Buscar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("2 resultados").fetchSemanticsNodes().isNotEmpty() }
        val live = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        compose.onAllNodes(live).assertCountEquals(1) // the list itself is not announced when a percentage changes
        compose.onNode(live).assertTextEquals("2 resultados")
    }

    @Test fun searchCountsOneResultInTheSingular() {
        advanced()
        showSearch { _, _ -> listOf(HubModel(HubSource.HF, "a/One")) }
        compose.onNode(hasContentDescription("Nome", substring = true)).performTextInput("x")
        compose.onNodeWithText("Buscar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("1 resultado").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun searchSaysWhenNothingWasFound() {
        advanced()
        showSearch { _, _ -> emptyList() }
        compose.onNode(hasContentDescription("Nome", substring = true)).performTextInput("zzzz")
        compose.onNodeWithText("Buscar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Nada encontrado", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun searchSaysWhenThereIsNoInternetAndOffersRetry() {
        advanced()
        var offline = true
        showSearch { _, _ -> if (offline) throw HubException("Sem internet.") else emptyList() }
        compose.onNode(hasContentDescription("Nome", substring = true)).performTextInput("qwen")
        compose.onNodeWithText("Buscar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Sem internet", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shots.save("busca_sem_internet")
        offline = false
        compose.onNodeWithText("Tentar de novo").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Nada encontrado", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun searchSaysWhenSomethingElseWentWrong() {
        advanced()
        showSearch { _, _ -> throw HubException("Erro 500 ao buscar.") }
        compose.onNode(hasContentDescription("Nome", substring = true)).performTextInput("qwen")
        compose.onNodeWithText("Buscar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("não deu certo", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(everything().any { "500" in it })
    }

    companion object {
        private const val BADGE_SPOKEN = "Quantização recomendada: Melhor"
    }
}
