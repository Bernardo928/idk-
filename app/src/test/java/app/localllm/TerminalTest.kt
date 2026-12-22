package app.localllm

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import app.localllm.terminal.IpcRequest
import app.localllm.terminal.ShellRc
import app.localllm.terminal.TerminalCommands
import app.localllm.ui.screens.EXTRA_KEYS
import app.localllm.ui.screens.TermTab
import app.localllm.ui.screens.TerminalLayout
import app.localllm.ui.theme.LocalLlmTheme
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Palettes
import app.localllm.ui.theme.Type
import kotlinx.coroutines.runBlocking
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
import java.io.File

private fun helpLines(): List<String> {
    val rc = ShellRc.script("Teste").lines()
    return rc.dropWhile { !it.trimStart().startsWith("cat <<'HELP'") }.drop(1).takeWhile { it != "HELP" }.map { it.trimEnd() }
}

class TerminalHelpTest {
    private val commandLines get() = helpLines().filter { it.startsWith("  ") }

    @Test fun everyCommandHasExactlyOneLine() {
        val names = mapOf("rm" to "rm_model")
        ShellRc.COMMANDS.forEach { c ->
            val name = names[c] ?: c
            val hits = commandLines.filter { it.trim().split(" ").first() == name }
            assertEquals("lines for $name: $hits", 1, hits.size)
        }
        assertEquals(ShellRc.COMMANDS.size, commandLines.size)
    }

    @Test fun linesFitAPhoneTerminalAndSpeakPlainPortuguese() {
        commandLines.forEach { assertTrue("too long (${it.length}): $it", it.length <= 44) }
        val text = helpLines().joinToString("\n")
        listOf("Modelos", "modelo", "quantização", "GGUF", "tokens/s").forEach { assertFalse("$it in help", text.contains(it, ignoreCase = true)) }
    }

    @Test fun welcomeLineSuggestsHelp() {
        assertTrue(ShellRc.script("Gemma").contains("Digite help"))
    }
}

/** What the shell may ask of the app stays as narrow as before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class TerminalSecurityTest {
    private lateinit var app: TestApp
    private lateinit var commands: TerminalCommands
    private lateinit var id: String

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val spec = app.models.catalog.models.first { it.id.startsWith("gemma") }
        val quant = spec.quants.first { it.type == "Q4_K_M" }
        val dir = app.models.dirOf(spec.id).apply { mkdirs() }
        File(dir, quant.file).writeText("GGUF")
        File(dir, "model.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant)))
        app.models.refresh()
        id = spec.id
        commands = TerminalCommands(app.models, app.engines, app.settings, app.device)
    }

    private fun ask(text: String): String {
        val out = StringBuilder()
        val req = IpcRequest.parse(text) ?: return ""
        runBlocking { commands.handle(id, req) { out.append(it) } }
        return out.toString()
    }

    @Test fun unknownCommandsDoNothingAndPointToHelp() {
        val reply = ask("sh\n-c\nrm -rf /\n")
        assertTrue(reply, reply.startsWith("Comando desconhecido: sh"))
        assertTrue(reply, "help" in reply)
        assertTrue(app.models.installed.value.isNotEmpty())
    }

    @Test fun eraseNeedsTheExplicitFlag() {
        val reply = ask("rm\n")
        assertTrue(reply, "rm_model --yes" in reply)
        assertTrue(File(app.models.dirOf(id), "model.json").exists())
    }

    @Test fun parsingIsUnchanged() {
        assertEquals(IpcRequest("rm", listOf("--yes")), IpcRequest.parse("RM\n--yes\n"))
        assertEquals(null, IpcRequest.parse("\n"))
    }

    @Test fun repliesSayIAsNotModelos() {
        val text = listOf(ask("models\n"), ask("quant\n"), ask("nada\n"), ask("rm\n"), ask("set\n")).joinToString("\n")
        assertFalse(text, text.contains("Modelos"))
        assertFalse(text, text.contains("modelo", ignoreCase = true))
        assertFalse(text, text.contains("RAM"))
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h852dp-xxhdpi")
class TerminalScreenTest {
    @get:Rule val compose = createComposeRule()

    private val tabs = listOf(TermTab("a", "Gemma 4 E2B", true), TermTab("b", "Qwen 3.5 4B", true), TermTab("c", "Llama 3.2 3B", false))

    @Composable
    private fun Mock(m: Modifier) {
        val p = LocalPalette.current
        Column(m.fillMaxWidth().background(p.terminalBg).padding(8.dp)) {
            listOf(
                "Terminal da IA Gemma 4 E2B. Digite help", "para ver os comandos.", "gemma-4 \$ help", "Comandos desta IA:",
                "  help           mostra esta lista", "  info           dados da IA e do celular", "  bench          mede a rapidez desta IA",
                "gemma-4 \$ ",
            ).forEach { Text(it, style = Type.mono, color = p.terminalFg) }
        }
    }

    private var selected by mutableStateOf("a")
    private var intro by mutableStateOf(true)
    private var ctrl by mutableStateOf(false)
    private val sent = mutableListOf<String>()

    private fun show(tabs: List<TermTab> = this.tabs, sel: String? = selected) = compose.setContent {
        LocalLlmTheme(Palettes.Dark) {
            Box(Modifier.background(LocalPalette.current.background)) {
                TerminalLayout(tabs, sel, { selected = it }, intro, { intro = false }, ctrl, { ctrl = !ctrl }, { sent += it }) { Mock(it) }
            }
        }
    }

    @Test fun tabsAreTabsWithSpokenNamesAndBigTargets() {
        show()
        val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        compose.onNode(hasContentDescription("Terminal da IA Gemma 4 E2B") and tab).assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        compose.onNode(hasContentDescription("Terminal da IA Llama 3.2 3B, ainda não instalada") and tab).assertExists()
        compose.onNode(hasContentDescription("Terminal da IA Qwen 3.5 4B") and tab).performClick()
        assertEquals("b", selected)
    }

    @Test fun extraKeysHaveASpokenLabelAnd48dpTargetsAndSendTheirBytes() {
        show()
        assertEquals(listOf("Esc", "Tab", "Control"), EXTRA_KEYS.take(3).map { it.spoken })
        assertTrue(EXTRA_KEYS.map { it.spoken }.containsAll(listOf("Seta para cima", "Seta para baixo", "Seta para a esquerda", "Seta para a direita")))
        EXTRA_KEYS.forEach {
            compose.onNode(hasContentDescription(it.spoken) and hasClickAction()).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        }
        compose.onNode(hasContentDescription("Seta para cima")).performClick()
        compose.onNode(hasContentDescription("Esc")).performClick()
        assertEquals(listOf("\u001b[A", "\u001b"), sent)
        compose.onNode(hasContentDescription("Control")).performClick()
        assertTrue(ctrl)
        assertTrue(sent.size == 2) // Ctrl alone sends nothing
    }

    @Test fun firstUseExplainsInOneSentenceSuggestsHelpAndGoesAway() {
        show()
        compose.onNodeWithText("É um jeito de controlar esta IA escrevendo comandos; digite help para ver quais existem.").assertIsDisplayed()
        compose.onNodeWithText("Entendi").assertHeightIsAtLeast(48.dp).performClick()
        assertFalse(intro)
        compose.onAllNodesWithText("Entendi").assertCountEquals(0)
    }

    @Test fun withoutAnyAiTheTextPointsToTheIasTab() {
        show(tabs = emptyList(), sel = null)
        compose.onNode(hasText("Instale uma na aba IAs", substring = true)).assertIsDisplayed()
    }

    @Test fun print() {
        val shots = Shots(compose)
        shots.show { TerminalLayout(tabs, "a", {}, true, {}, false, {}, {}) { Mock(it) } }
        shots.save("terminal")
    }
}
