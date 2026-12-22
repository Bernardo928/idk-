package app.localllm

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Eco
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.localllm.settings.ThemeMode
import app.localllm.ui.components.AppBackground
import app.localllm.ui.components.BestBadge
import app.localllm.ui.components.Expandable
import app.localllm.ui.components.FilledButton
import app.localllm.ui.components.Fmt
import app.localllm.ui.components.Grouped
import app.localllm.ui.components.LinkButton
import app.localllm.ui.components.MarkdownText
import app.localllm.ui.components.Notice
import app.localllm.ui.components.Portal
import app.localllm.ui.components.RowSeparator
import app.localllm.ui.components.Segmented
import app.localllm.ui.components.SettingRow
import app.localllm.ui.components.SheetHeader
import app.localllm.ui.components.SuggestionChip
import app.localllm.ui.components.TintedButton
import app.localllm.ui.components.Toggle
import app.localllm.ui.components.ToggleRow
import app.localllm.ui.theme.Glass
import app.localllm.ui.theme.LocalLlmTheme
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Motion
import app.localllm.ui.theme.Palettes
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Components in all four themes at font 1.0 and 2.0 on a 320 dp screen.
 * Prints: `./gradlew -PnoNative :app:recordRoborazziDebug --tests 'app.localllm.ComponentsTest'`
 * writes `comp_<theme>_<font>_<part>.png` into the "shots.dir" property (default build/shots).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w320dp-h1700dp-xhdpi")
class ComponentsTest(private val theme: ThemeMode, private val font: Float) {
    @get:Rule val compose = createComposeRule()

    @After fun restore() { Motion.enabled = false; Glass.liquid = false }

    private fun show(content: @Composable () -> Unit) {
        Glass.liquid = false
        compose.setContent {
            val d = LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
                LocalLlmTheme(Palettes.of(theme)) { AppBackground { content() } }
            }
        }
    }

    private fun shot(part: String) {
        val dir = System.getProperty("shots.dir") ?: "build/shots"
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$dir/comp_${theme.name.lowercase()}_${font}_$part.png")
    }

    private fun layouts(text: String): List<TextLayoutResult> {
        val out = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
        return out
    }

    private val sample = """
        # Resumo
        Uma resposta com **negrito**, *itálico*, `código` e um [link](https://exemplo.com).

        ## Passos
        1. Abra o app
        2. Toque em **Baixar**
           - detalhe com recuo
        - item solto

        | Fruta | Cor | Quando comprar |
        |---|---|---|
        | Uva | Roxa | De dezembro a março, quando está mais doce |
        | Kiwi | Verde | O ano todo |

        > Uma citação curta.

        ---
        ```kotlin
        fun soma(a: Int, b: Int) = a + b // linha longa que rola para o lado
        ```
        Fim.
    """.trimIndent()

    @Test fun shotsText() {
        show { Column(Modifier.padding(16.dp)) { MarkdownText(sample) } }
        shot("a_texto")
    }

    @Test fun shotsControls() {
        show {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Grouped {
                    ToggleRow("Economia de dados", true, {}, subtitle = "Só baixa pelo Wi-Fi.", icon = Icons.Rounded.Eco, tint = LocalPalette.current.green)
                    RowSeparator()
                    ToggleRow("Modo leve com um nome bem comprido para quebrar linha", false, {})
                    RowSeparator()
                    SettingRow("Versão") { Text("1.2.0", color = LocalPalette.current.label2) }
                    RowSeparator()
                    SettingRow("Memória livre neste celular", subtitle = "Muda quando você abre outros apps") {
                        Text("2,3 GB de 8 GB livres agora mesmo", color = LocalPalette.current.label2)
                    }
                    RowSeparator()
                    SettingRow("Ligar") { Toggle(true, {}, "Ligar") }
                    RowSeparator()
                    SettingRow("Desligar") { Toggle(false, {}, "Desligar") }
                }
                Segmented(listOf("Claro", "Escuro", "Automático"), "Escuro", { it }, {}, Modifier.padding(horizontal = 16.dp))
                Segmented(listOf("Hugging Face", "Ollama"), "Ollama", { it }, {}, Modifier.padding(horizontal = 16.dp))
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledButton("Conversar", {}, Modifier.fillMaxWidth())
                    FilledButton("Conectar", {}, Modifier.fillMaxWidth(), color = LocalPalette.current.red)
                    TintedButton("Desconectar", {}, Modifier.fillMaxWidth(), color = LocalPalette.current.red)
                    BestBadge()
                }
            }
        }
        shot("b_controles")
    }

    @Test fun shotsBlocks() {
        show {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SheetHeader("Escolher IA", {})
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SuggestionChip("Me explique o que você faz", {}, Modifier.fillMaxWidth())
                    SuggestionChip("Resuma um texto", {})
                }
                Notice(
                    Icons.Rounded.CloudOff, "Sem internet",
                    "Não deu para baixar. Conecte-se à internet e tente de novo.",
                    Modifier.padding(horizontal = 16.dp),
                ) { LinkButton("Tentar de novo", {}, icon = Icons.Rounded.Refresh) }
                Grouped { Expandable("Mais opções", subtitle = "Para quem quer ajustar") { Text("Conteúdo aberto", Modifier.padding(16.dp), color = LocalPalette.current.label) } }
                Box(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) { Portal("APP", size = 160.dp) }
            }
        }
        compose.onNodeWithText("Mais opções").performClick()
        shot("c_blocos")
    }

    // --- behavior ---

    @Test fun toggleRowIsOneSwitch() {
        var on by mutableStateOf(false)
        show { Grouped { ToggleRow("Economia de dados", on, { on = it }, subtitle = "Só baixa pelo Wi-Fi.") } }
        val row = compose.onNode(isToggleable())
        row.assertIsOff().assertHeightIsAtLeast(48.dp)
        // Title and subtitle are inside the one node the reader lands on.
        assertEquals(1, compose.onAllNodesWithText("Economia de dados").fetchSemanticsNodes().size)
        compose.onNode(isToggleable() and hasText("Economia de dados") and hasText("Só baixa pelo Wi-Fi.")).assertExists()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)).assertExists()
        compose.onNodeWithText("Economia de dados").performClick() // the whole row is the target
        row.assertIsOn()
        assertEquals("ligado", compose.onNode(isToggleable()).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    }

    @Test fun toggleIsASwitchWithAName() {
        var on by mutableStateOf(true)
        show { Toggle(on, { on = it }, "Modo leve") }
        compose.onNode(isToggleable()).assertIsOn().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        compose.onNode(hasContentDescription("Modo leve") and isToggleable()).assertExists()
        compose.onNode(isToggleable()).performClick().assertIsOff()
        assertEquals("desligado", compose.onNode(isToggleable()).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    }

    @Test fun markdownHeadingsAreHeadingsAndCodeCopies() {
        show { MarkdownText(sample, Modifier.padding(16.dp)) }
        compose.onNode(hasText("Resumo") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
        compose.onNodeWithText("Copiar").assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()
        val cm = ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java)
        assertTrue(cm.primaryClip!!.getItemAt(0).text.toString().startsWith("fun soma"))
        compose.onNodeWithText("Copiado").assertExists()
    }

    @Test fun settingRowWrapsLongTextInsteadOfCutting() {
        val title = "Um título de ajuste bem comprido que precisa quebrar em várias linhas"
        show { Grouped { SettingRow(title) { Text("valor") } } }
        val l = layouts(title).single()
        assertFalse(l.didOverflowHeight)
        assertTrue("lines=${l.lineCount}", l.lineCount > 1 || font < 1.5f)
        assertEquals(l.lineCount, (0 until l.lineCount).count { !l.isLineEllipsized(it) })
    }

    @Test fun longValueGoesBelowTheTitle() {
        val value = "2,3 GB de 8 GB livres agora mesmo"
        show { Grouped { SettingRow("Memória") { Text(value, Modifier.testTag("v")) } } }
        val title = compose.onNodeWithText("Memória").fetchSemanticsNode().boundsInRoot
        val v = compose.onNodeWithTag("v").fetchSemanticsNode().boundsInRoot
        if (font >= 2f) assertTrue("value should sit under the title", v.top >= title.bottom - 1f)
        assertFalse(layouts(value).single().didOverflowWidth)
    }

    @Test fun segmentedNeverCutsALabel() {
        val labels = listOf("Claro", "Escuro", "Automático")
        show { Segmented(labels, "Escuro", { it }, {}) }
        for (t in labels) {
            val l = layouts(t).single()
            assertFalse("$t is cut", l.didOverflowHeight || l.isLineEllipsized(0))
            assertEquals("$t on one line", 1, l.lineCount)
            compose.onNodeWithText(t).assertHeightIsAtLeast(0.dp)
        }
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and hasText("Escuro")).assertExists()
    }

    @Test fun expandableSpeaksItsState() {
        show { Expandable("Avançado") { Text("dentro") } }
        fun state() = compose.onNodeWithText("Avançado").fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals("fechado", state())
        compose.onAllNodesWithText("dentro").assertCountEquals(0)
        compose.onNodeWithText("Avançado").performClick()
        assertEquals("aberto", state())
        compose.onNodeWithText("dentro").assertExists()
    }

    @Test fun sheetHeaderClosesAndIsAHeading() {
        var closed = false
        show { SheetHeader("Escolher IA") { closed = true } }
        compose.onNode(hasText("Escolher IA") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
        compose.onNode(hasContentDescription("Fechar")).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        assertTrue(closed)
    }

    @Test fun portalStopsAfterSixSeconds() {
        Motion.enabled = true
        compose.mainClock.autoAdvance = false
        show { Portal("APP") }
        compose.mainClock.autoAdvance = true
        val start = compose.mainClock.currentTime
        // waitForIdle only returns once no animation is left; a spin that never ends times out here.
        compose.waitForIdle()
        val ran = compose.mainClock.currentTime - start
        // OLED never spins (covered below).
        if (theme != ThemeMode.OLED) assertTrue("ran $ran ms", ran in 5_000..8_000)
    }

    @Test fun portalDoesNotTurnWithReducedMotion() {
        Motion.enabled = true
        compose.mainClock.autoAdvance = false
        show { Portal("APP") }
        compose.mainClock.autoAdvance = true
        val start = compose.mainClock.currentTime
        compose.waitForIdle()
        val ran = compose.mainClock.currentTime - start
        // OLED asks for reduced motion, so nothing animates there.
        if (theme == ThemeMode.OLED) assertTrue("ran $ran ms", ran < 1_000)
    }

    @Test fun durationAndSpeedReadInPortuguese() {
        assertEquals("menos de 1 min", Fmt.duration(20))
        assertEquals("cerca de 4 min", Fmt.duration(240))
        assertEquals("cerca de 1 h 20 min", Fmt.duration(4_800))
        assertEquals("cerca de 2 h", Fmt.duration(7_200))
        assertEquals("cerca de 1 h", Fmt.duration(3_580))
        assertEquals("12,4 MB/s", Fmt.speed(12_400_000))
        assertEquals("850 KB/s", Fmt.speed(850_000))
        assertEquals("0 KB/s", Fmt.speed(0))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} font {1}")
        fun params() = ThemeMode.entries.flatMap { t -> listOf(1.0f, 2.0f).map { arrayOf<Any>(t, it) } }
    }
}
