package app.localllm

import android.content.ClipboardManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.localllm.chat.ChatViewModel
import app.localllm.chat.ConversationStore
import app.localllm.chat.SavedMessage
import app.localllm.settings.AppSettings
import app.localllm.settings.ThemeMode
import app.localllm.ui.components.AppBackground
import app.localllm.ui.screens.SAVE_DELAY_MS
import app.localllm.ui.screens.SettingsScreen
import app.localllm.ui.theme.LocalLlmTheme
import app.localllm.ui.theme.Palettes
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.first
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Ajustes screen as a person uses it. Prints:
 * `gw.sh :app:recordRoborazziDebug --tests 'app.localllm.SettingsFlowTest'` writes `settings_*` images into build/shots.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h852dp-xxhdpi")
class SettingsFlowTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var app: TestApp
    private lateinit var vm: ChatViewModel
    private lateinit var shots: Shots

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        // The DataStore instance outlives each test's app, so start every test from the defaults.
        val d = AppSettings()
        runBlocking {
            with(app.settings) {
                setTheme(d.theme); setDataSaver(d.dataSaver); setLiteMode(d.liteMode); setEngine(d.engine)
                setContextSize(d.contextSize); setTemperature(d.temperature); setMaxTokens(d.maxTokens)
                setSystemPrompt(d.systemPrompt); setThink(d.think); setThreads(d.threads); setAdvanced(d.advanced)
            }
        }
        CrashReport.setSafeCpu(app, false)
    }

    @After fun tearDown() { if (::vm.isInitialized) vm.stop() }

    private fun settings() = runBlocking { app.settings.flow.first() }
    private fun until(cond: () -> Boolean) = compose.waitUntil(5_000, cond)

    private fun saveChats(n: Int) = runBlocking {
        val store = ConversationStore(app.filesDir)
        repeat(n) { store.save("c$it", listOf(SavedMessage("user", "oi $it")), updated = it.toLong()) }
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit = { SettingsScreen(app, vm) }) {
        vm = ChatViewModel(app)
        shots = Shots(compose)
        shots.show(content)
        // The list only appears once the settings were read from disk.
        until { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun goTo(text: String) = compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(text))

    /** [goTo], then nudges the list until the text is really on screen (one list item can be taller than the screen). */
    private fun reveal(text: String) {
        if (compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty()) goTo(text)
        repeat(8) {
            if (runCatching { compose.onNode(hasText(text, substring = true)).assertIsDisplayed() }.isSuccess) return
            compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.8f, endY = bottom * 0.4f, durationMillis = 200) }
        }
    }

    /** Every text, description and state the screen shows right now. */
    private fun visibleTexts(): List<String> =
        compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { n ->
            listOfNotNull(
                n.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text },
                n.config.getOrNull(SemanticsProperties.EditableText)?.text,
                n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(),
                n.config.getOrNull(SemanticsProperties.StateDescription),
            )
        }

    /** Scrolls the whole list and gathers everything shown on the way. */
    private fun everyText(): Set<String> {
        val seen = linkedSetOf<String>()
        seen += visibleTexts()
        for (i in 0..30) {
            if (runCatching { compose.onAllNodes(hasScrollAction()).onFirst().performScrollToIndex(i) }.isFailure) break
            seen += visibleTexts()
        }
        return seen
    }

    private val EXAMPLE = "Exemplo: Responda sempre de forma curta e com exemplos do dia a dia."

    private val questions = listOf(
        "O que é uma IA?", "Ela pode errar?", "Precisa de internet?", "Alguém lê o que escrevo?",
        "Por que demora?", "Quanto espaço ocupa?", "O que é o modo avançado?", "O app fechou sozinho, e agora?",
    )

    @Test fun sectionsComeInThePlannedOrder() {
        saveChats(1)
        show()
        val seen = everyText().toList()
        fun at(t: String) = seen.indexOf(t).also { assertTrue("missing $t", it >= 0) }
        val order = listOf("Aparência", "Internet", "Respostas", "Memória", "Conversas", "Ajuda", "Modo avançado", "Sobre")
        assertEquals(order.sortedBy { at(it) }, order)
    }

    @Test fun simpleModeUsesNoTechnicalWord() {
        saveChats(2)
        show()
        val seen = linkedSetOf<String>()
        for (q in questions) {
            reveal(q)
            compose.onNodeWithText(q).performClick()
            seen += visibleTexts()
        }
        seen += everyText()
        val banned = listOf(
            "modelo", "modelos", "token", "tokens", "quantização", "contexto", "temperatura", "thread", "threads", "gguf",
            "prompt", "benchmark", "inferência", "ram", "cpu", "llm",
        )
        val found = banned.flatMap { w ->
            val re = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(w)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
            seen.filter { re.containsMatchIn(it) }.map { "$w in \"$it\"" }
        }
        assertEquals(emptyList<String>(), found)
        assertFalse(seen.any { it.contains("Temperatura exata") })
    }

    @Test fun dataSaverIsOnAndTurnsOff() {
        show()
        compose.onNodeWithText("Economia de dados").assertIsOn().performClick()
        until { !settings().dataSaver }
        compose.onNodeWithText("Economia de dados").assertIsOff()
    }

    @Test fun lengthStyleAndThinkingUseWords() {
        show()
        reveal("Longa")
        compose.onNodeWithText("Média").assertIsSelected()
        compose.onNodeWithText("Equilibrada").assertIsSelected()
        compose.onNodeWithText("Longa").performClick()
        until { settings().maxTokens == 3072 }
        compose.onNodeWithText("Criativa").performClick()
        until { settings().temperature == 1.0f }
        compose.onNodeWithText("Precisa").performClick()
        until { settings().temperature == 0.3f }
        compose.onNodeWithText("Curta").performClick()
        until { settings().maxTokens == 256 }
        reveal("Pensar antes de responder")
        compose.onNodeWithText("Pensar antes de responder").assertIsOff().performClick()
        until { settings().think }
    }

    @Test fun valueOutsideTheOptionsIsPersonalizedAndKept() {
        runBlocking { app.settings.setMaxTokens(500); app.settings.setTemperature(0.5f) }
        show()
        reveal("Longa")
        compose.onAllNodes(hasText("Personalizado")).onFirst().assertIsSelected().performClick()
        compose.waitForIdle()
        assertEquals(500, settings().maxTokens)
        assertEquals(0.5f, settings().temperature)
        assertEquals(2, compose.onAllNodesWithText("Personalizado").fetchSemanticsNodes().size)
    }

    @Test fun typingIsSavedAfterAPauseNotOnEveryKey() {
        show()
        reveal(EXAMPLE)
        compose.mainClock.autoAdvance = false
        compose.onNode(hasSetTextAction()).performTextReplacement("Fale")
        compose.onNode(hasSetTextAction()).performTextReplacement("Fale como pirata")
        compose.mainClock.advanceTimeBy(SAVE_DELAY_MS / 2)
        assertEquals(AppSettings().systemPrompt, settings().systemPrompt)
        compose.mainClock.advanceTimeBy(SAVE_DELAY_MS)
        compose.mainClock.autoAdvance = true
        until { settings().systemPrompt == "Fale como pirata" }
    }

    @Test fun typingIsSavedWhenTheScreenGoesAway() {
        var visible by mutableStateOf(true)
        show { if (visible) SettingsScreen(app, vm) }
        reveal(EXAMPLE)
        compose.mainClock.autoAdvance = false
        compose.onNode(hasSetTextAction()).performTextReplacement("Seja breve")
        visible = false
        compose.mainClock.advanceTimeBy(50)
        compose.mainClock.autoAdvance = true
        until { settings().systemPrompt == "Seja breve" }
    }

    @Test fun restoreBringsBackTheDefault() {
        runBlocking { app.settings.setSystemPrompt("Fale como pirata") }
        show()
        reveal("Restaurar o padrão")
        compose.onNodeWithText("Restaurar o padrão").performClick()
        until { settings().systemPrompt == AppSettings().systemPrompt }
        compose.onNodeWithText("Restaurar o padrão").assertDoesNotExist()
    }

    @Test fun deleteAllAsksFirstAndSaysHowMany() {
        saveChats(2)
        show()
        until { vm.conversations.value.size == 2 }
        reveal("Apagar todas as conversas")
        compose.onNodeWithText("Apagar todas as conversas").performClick()
        compose.onNodeWithText("Apagar 2 conversas?").assertIsDisplayed()
        compose.onAllNodes(hasText("não dá para desfazer", substring = true)).onFirst().assertIsDisplayed()
        compose.onNodeWithText("Cancelar").performClick()
        compose.waitForIdle()
        assertEquals(2, vm.conversations.value.size)
        compose.onNodeWithText("Apagar todas as conversas").performClick()
        compose.onNodeWithText("Apagar tudo").performClick()
        until { vm.conversations.value.isEmpty() }
        compose.onNodeWithText("Apagar todas as conversas").assertDoesNotExist()
    }

    @Test fun deleteAllIsHiddenWithoutConversations() {
        show()
        compose.waitForIdle()
        assertFalse(everyText().any { it.contains("Apagar todas as conversas") })
    }

    @Test fun helpAnswersHonestly() {
        show()
        reveal("Alguém lê o que escrevo?")
        compose.onNodeWithText("Alguém lê o que escrevo?").performClick()
        reveal("nada sai do aparelho")
        compose.onNodeWithText("a mensagem vai para a empresa", substring = true).assertIsDisplayed()
    }

    @Test fun reportCanBeCopied() {
        // The card in the chat already showed this closing: the report must still tell about it.
        java.io.File(app.filesDir, "last_crash.txt").writeText("Erro em Kotlin (thread main)")
        assertTrue(CrashReport.takePending(app) != null)
        assertEquals(null, CrashReport.takePending(app))
        show()
        reveal("O app fechou sozinho, e agora?")
        compose.onNodeWithText("O app fechou sozinho, e agora?").performClick()
        reveal("Copiar relatório técnico")
        compose.onNodeWithText("Ligue o Modo leve", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Copiar relatório técnico").performClick()
        reveal("Relatório copiado.")
        compose.onNodeWithText("Relatório copiado.").assertIsDisplayed()
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(clip, clip.startsWith("LocalLLM ") && "Modo leve: desligado" in clip)
        assertTrue(clip, "Último fechamento:\nErro em Kotlin" in clip)
    }

    @Test fun advancedShowsTechnicalOptionsEachWithASentence() {
        show()
        reveal("Modo avançado")
        assertFalse(everyText().any { it.contains("Temperatura exata") })
        reveal("Modo avançado")
        compose.onNode(hasText("Modo avançado") and isToggleable()).performClick()
        until { settings().advanced }
        reveal("Temperatura exata")
        val seen = everyText()
        for (t in listOf("Motor", "CPU seguro", "Contexto", "Temperatura exata", "Tamanho máximo da resposta", "Núcleos do processador")) {
            assertTrue("missing $t", seen.any { it == t || it.startsWith(t) })
        }
        assertTrue(seen.any { it.contains("Vale na próxima vez que a IA abrir.") })
        assertTrue(seen.any { it.contains("Auto escolhe os mais rápidos") })
    }

    @Test fun safeCpuAndCoresAreStored() {
        runBlocking { app.settings.setAdvanced(true) }
        show()
        reveal("CPU seguro")
        compose.onNodeWithText("CPU seguro").assertIsOff().performClick()
        compose.waitForIdle()
        assertTrue(CrashReport.safeCpu(app))
        CrashReport.setSafeCpu(app, false)
        reveal("Aceleração ARM")
        compose.onNodeWithText("2").performClick()
        until { settings().threads == 2 }
    }

    @Test fun aboutShowsTheVersion() {
        show()
        reveal("Versão")
        compose.onNodeWithText("Versão").assertIsDisplayed()
        compose.onNodeWithText("Um app para conversar", substring = true).assertIsDisplayed()
    }

    private fun layoutOf(text: String): androidx.compose.ui.text.TextLayoutResult {
        val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
        return out.first()
    }

    private fun tops() = ThemeMode.entries.associateWith { compose.onNodeWithText(it.label).fetchSemanticsNode().boundsInRoot.top }

    @Test fun themeNamesNeverBreakAndTwoPerRowWhenTight() {
        for (font in listOf(1f, 2f)) {
            compose.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
                    LocalLlmTheme(Palettes.of(ThemeMode.DARK)) {
                        AppBackground { Box(Modifier.width(320.dp)) { SettingsScreen(app, ChatViewModel(app).also { vm = it }) } }
                    }
                }
            }
            for (m in ThemeMode.entries) assertEquals("${m.label} at font $font", 1, layoutOf(m.label).lineCount)
            val t = tops()
            if (font == 1f) assertEquals(1, t.values.distinct().size)
            else {
                assertEquals(2, t.values.distinct().size)
                assertEquals(t[ThemeMode.LIGHT], t[ThemeMode.DARK])
                assertEquals(t[ThemeMode.GRAY], t[ThemeMode.OLED])
            }
            return // one setContent per test: the other size is covered by the screen test below
        }
    }

    @Test fun themeNamesBigFontTwoPerRow() {
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) {
                LocalLlmTheme(Palettes.of(ThemeMode.DARK)) {
                    AppBackground { Box(Modifier.width(320.dp)) { SettingsScreen(app, ChatViewModel(app).also { vm = it }) } }
                }
            }
        }
        for (m in ThemeMode.entries) assertEquals("${m.label} wraps", 1, layoutOf(m.label).lineCount)
        val t = tops()
        assertEquals(2, t.values.distinct().size)
        assertEquals(t[ThemeMode.LIGHT], t[ThemeMode.DARK])
        assertEquals(t[ThemeMode.GRAY], t[ThemeMode.OLED])
    }

    @Test fun themeNamesNormalFontFourInARow() {
        show()
        for (m in ThemeMode.entries) assertEquals(1, layoutOf(m.label).lineCount)
        assertEquals(1, tops().values.distinct().size)
    }

    @Test fun printsForReview() {
        saveChats(3)
        runBlocking { app.settings.setMaxTokens(1024) }
        show()
        until { vm.conversations.value.size == 3 }
        shots.save("settings_top")
        goTo(EXAMPLE)
        shots.save("settings_respostas")
        reveal(questions[3])
        compose.onNodeWithText(questions[3]).performClick()
        shots.save("settings_ajuda")
        compose.onNodeWithText(questions[3]).performClick()
        reveal(questions[7])
        compose.onNodeWithText(questions[7]).performClick()
        shots.save("settings_ajuda_relatorio")
        compose.onNodeWithText(questions[7]).performClick()
        reveal("Modo avançado")
        compose.onNode(hasText("Modo avançado") and isToggleable()).performClick()
        until { settings().advanced }
        reveal("Opções técnicas")
        shots.save("settings_avancado_1")
        reveal("Núcleos do processador")
        shots.save("settings_avancado_2")
        reveal("Apagar todas as conversas")
        compose.onNodeWithText("Apagar todas as conversas").performClick()
        val dir = System.getProperty("shots.dir") ?: "build/shots"
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("$dir/dark_settings_apagar.png")
    }
}
