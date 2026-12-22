package app.localllm

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.localllm.chat.SavedMessage
import app.localllm.models.CatalogParser
import app.localllm.models.InstalledModel
import app.localllm.settings.ThemeMode
import java.io.File
import kotlinx.serialization.builtins.ListSerializer
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the real app screens in every theme so the UI can be reviewed without a phone.
 * Run: ./gradlew -PnoNative :app:recordRoborazziDebug  → app/build/shots/<theme>_<tab>.png
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h852dp-xxhdpi")
class ScreenshotTest(private val theme: ThemeMode) {
    @get:Rule val compose = createEmptyComposeRule()

    private fun tab(label: String) =
        compose.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    @Test
    fun screens() {
        val app = ApplicationProvider.getApplicationContext<LocalLlmApp>()
        runBlocking { app.settings.setTheme(theme); app.settings.setAdvanced(true) } // before the activity starts
        ActivityScenario.launch(MainActivity::class.java).use {
            val dir = System.getProperty("shots.dir") ?: "build/shots"
            val t = theme.name.lowercase()
            fun shot(name: String) { compose.waitForIdle(); compose.onRoot().captureRoboImage("$dir/${t}_$name.png") }
            for (label in listOf("IAs", "Chat", "Ajustes")) {
                tab(label).performClick()
                shot(label.lowercase())
            }
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Este celular"))
            shot("ajustes2")

            // Second pass: one model installed, with a saved conversation.
            installFake(app)
            tab("IAs").performClick()
            shot("modelos_instalado")
            compose.onNode(hasContentDescription("Buscar no Hugging Face e Ollama")).performClick()
            shot("sheet_busca")
            it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }; compose.mainClock.advanceTimeBy(1000)
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Outros modelos"))
            shot("modelos2")
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Nuvem"))
            compose.onNode(hasText("Claude")).performClick()
            shot("sheet_claude")
            it.onActivity { a -> a.onBackPressedDispatcher.onBackPressed() }; compose.mainClock.advanceTimeBy(1000)
            tab("Velocidade").performClick()
            shot("bench")
            tab("Chat").performClick()
            shot("chat_conversa")
            compose.onNode(hasContentDescription("Escolher modelo")).performClick()
            shot("sheet_modelo")
        }
    }

    private fun installFake(app: LocalLlmApp) {
        val spec = app.models.catalog.models.first { it.id.startsWith("gemma") }
        val quant = spec.quants.first { it.type == "Q4_K_M" }
        val dir = app.models.dirOf(spec.id).apply { mkdirs() }
        File(dir, quant.file).writeText("GGUF")
        File(dir, "model.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant)))
        File(dir, "chat.json").writeText(
            CatalogParser.json.encodeToString(
                ListSerializer(SavedMessage.serializer()),
                listOf(
                    SavedMessage("user", "Me explica em 2 frases o que é quantização?"),
                    SavedMessage(
                        "assistant",
                        "<think>O usuário quer algo curto. Explico pesos e bits.</think>" +
                            "Quantização guarda os pesos do modelo com menos bits, por exemplo 4 em vez de 16. " +
                            "O arquivo fica bem menor e roda mais rápido, com uma pequena perda de qualidade.",
                    ),
                    SavedMessage("user", "E qual devo usar no meu celular?"),
                ),
            )
        )
        runBlocking { app.settings.setActiveModel(spec.id) }
        app.models.refresh()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun themes() = ThemeMode.entries.map { arrayOf<Any>(it) }
    }
}
