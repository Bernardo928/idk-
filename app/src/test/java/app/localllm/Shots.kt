package app.localllm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.localllm.settings.ThemeMode
import app.localllm.ui.components.AppBackground
import app.localllm.ui.components.LocalSheets
import app.localllm.ui.components.SheetHost
import app.localllm.ui.components.SheetLayer
import app.localllm.ui.theme.LocalLlmTheme
import app.localllm.ui.theme.Palettes
import com.github.takahirom.roborazzi.captureRoboImage

/** Words someone who never heard of AI does not know. None may show while Modo avançado is off. */
val JARGON = Regex(
    "(?<![\\p{L}\\p{N}])(modelos?|tokens?|quantização|contexto|temperatura|threads?|gguf|prompt|benchmark|inferência|" +
        "ram|cpu|llm|servidor|servidores|api)(?![\\p{L}\\p{N}])",
    RegexOption.IGNORE_CASE,
)

/**
 * Shows one screen the way the app frames it and records it: [save] writes `<theme>_<name>.png` for the four
 * themes and `big_<name>.png` (dark, 320 dp wide, system font at 200%). The images are only written by
 * `:app:recordRoborazziDebug`; in a normal test run [save] still lays the screen out in every variant.
 */
class Shots(private val rule: ComposeContentTestRule) {
    private var theme by mutableStateOf(ThemeMode.DARK)
    private var big by mutableStateOf(false)
    val sheets = SheetHost()

    fun show(content: @Composable () -> Unit) = rule.setContent {
        LocalLlmTheme(Palettes.of(theme)) {
            val d = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(d.density, if (big) 2f else 1f),
                LocalBottomBar provides 80.dp,
                LocalSheets provides sheets,
            ) {
                Box((if (big) Modifier.width(320.dp).fillMaxHeight() else Modifier.fillMaxSize()).testTag("shot")) {
                    AppBackground(Modifier) { content() }
                    SheetLayer(sheets)
                }
            }
        }
    }

    fun save(name: String) {
        val dir = System.getProperty("shots.dir") ?: "build/shots"
        fun shot(file: String) { rule.waitForIdle(); rule.onNodeWithTag("shot").captureRoboImage("$dir/$file.png") }
        for (t in ThemeMode.entries) { theme = t; shot("${t.name.lowercase()}_$name") }
        theme = ThemeMode.DARK
        big = true; shot("big_$name"); big = false
        rule.waitForIdle()
    }
}
