package app.localllm

import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.localllm.chat.ConversationStore
import app.localllm.chat.SavedMessage
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import app.localllm.settings.ThemeMode
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Walks through the whole app, bars and sheets included, in every theme: first as someone who has just opened it,
 * then with an AI installed, then in Modo avançado. The images let the UI be reviewed without a phone.
 * Run: ./gradlew -PnoNative :app:recordRoborazziDebug  → app/build/shots/<theme>_app_<step>.png
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h852dp-xxhdpi")
class ScreenshotTest(private val theme: ThemeMode) {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<TestApp>()

    private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun tab(label: String) = compose.onNode(hasText(label) and isTab)
    private fun tabs() = compose.onAllNodes(isTab).fetchSemanticsNodes().size

    private fun until(text: String) = compose.waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun shot(step: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("${System.getProperty("shots.dir") ?: "build/shots"}/${theme.name.lowercase()}_app_$step.png")
    }

    /** What a person who never heard of AI would not understand must not be on the screen. */
    private fun plainWordsOnly(where: String) {
        val seen = compose.onAllNodes(SemanticsMatcher("any") { true }).fetchSemanticsNodes().flatMap { n ->
            n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }
        assertEquals(where, emptyList<String>(), seen.filter { JARGON.containsMatchIn(it) }.distinct())
    }

    /**
     * AndroidViewModelFactory keeps the first Application it sees in a static field. Every test has its own, and a
     * ViewModel created with an old one would show the AIs of an earlier test.
     */
    @Before fun forgetTheLastApplication() {
        ViewModelProvider.AndroidViewModelFactory::class.java.getDeclaredField("_instance").run { isAccessible = true; set(null, null) }
    }

    private fun open(advanced: Boolean, body: (ActivityScenario<MainActivity>) -> Unit) {
        // Before the activity starts: the settings outlive one test inside the same process.
        runBlocking { app.settings.setTheme(theme); app.settings.setAdvanced(advanced) }
        ActivityScenario.launch(MainActivity::class.java).use(body)
    }

    private fun back(s: ActivityScenario<MainActivity>) {
        s.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test fun firstTimeInTheApp() = open(advanced = false) {
        until("Baixar e começar")
        assertEquals(3, tabs())
        plainWordsOnly("welcome"); shot("1_boas_vindas")
        tab("IAs").performClick()
        plainWordsOnly("AIs"); shot("2_ias")
        tab("Ajustes").performClick()
        plainWordsOnly("settings"); shot("3_ajustes")
    }

    @Test fun talkingToAnInstalledAi() {
        install()
        open(advanced = false) { s ->
            until("pão de queijo")
            plainWordsOnly("chat"); shot("4_conversa")
            compose.onNode(hasContentDescription("Conversas")).performClick()
            plainWordsOnly("conversations"); shot("5_conversas")
            back(s)
            compose.onNode(hasContentDescription("Escolher outra IA")).performClick()
            plainWordsOnly("picker"); shot("6_escolher_ia")
            back(s)
            compose.onNode(hasContentDescription("Nova conversa")).performClick()
            until("Pergunte o que quiser")
            plainWordsOnly("empty chat"); shot("7_conversa_nova")
            tab("IAs").performClick()
            plainWordsOnly("AIs, one installed"); shot("8_ias_instalada")
        }
    }

    @Test fun advancedMode() {
        install()
        open(advanced = true) { s ->
            compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); tabs() == 5 }
            tab("IAs").performClick()
            shot("a1_ias")
            compose.onNode(hasContentDescription("Buscar no Hugging Face e Ollama")).performClick()
            shot("a2_busca")
            back(s)
            tab("Velocidade").performClick()
            compose.onNodeWithText("Testar").assertExists()
            shot("a3_velocidade")
            tab("Ajustes").performClick()
            shot("a4_ajustes")
        }
    }

    private fun install() = runBlocking {
        val spec = app.models.catalog.models.first { it.id.startsWith("gemma") }
        val quant = spec.quants.first { it.type == "Q4_K_M" }
        val dir = app.models.dirOf(spec.id).apply { mkdirs() }
        File(dir, quant.file).writeText("GGUF")
        File(dir, "model.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant)))
        app.models.refresh()
        app.settings.setActiveModel(spec.id)
        val now = System.currentTimeMillis()
        val store = ConversationStore(app.filesDir)
        store.save("c1", listOf(SavedMessage("user", "Mensagem de aniversário para minha mãe"), SavedMessage("assistant", "Parabéns, mãe!")), updated = now - 86_400_000)
        store.save(
            "c2",
            listOf(
                SavedMessage("user", "Como faço pão de queijo?"),
                SavedMessage(
                    "assistant",
                    "<think>Receita curta.</think>Você precisa de **poucos ingredientes**:\n\n" +
                        "| Ingrediente | Quanto |\n|---|---|\n| Polvilho azedo | 500 g |\n| Queijo ralado | 200 g |\n| Ovos | 2 |\n\n" +
                        "1. Ferva 1 copo de leite com meio copo de óleo.\n2. Jogue sobre o polvilho e misture.\n" +
                        "3. Junte os ovos e o queijo.\n4. Asse por 25 minutos a 180 graus.",
                ),
            ),
            updated = now,
        )
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun themes() = ThemeMode.entries.map { arrayOf<Any>(it) }
    }
}
