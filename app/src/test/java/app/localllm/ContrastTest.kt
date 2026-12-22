package app.localllm

import androidx.compose.ui.graphics.Color
import app.localllm.ui.theme.Contrast
import app.localllm.ui.theme.Palette
import app.localllm.ui.theme.Palettes
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every foreground/background pair the screens draw, in all four themes. */
class ContrastTest {
    private val themes = mapOf("dark" to Palettes.Dark, "gray" to Palettes.Gray, "light" to Palettes.Light, "oled" to Palettes.Oled)

    /** Opaque stand-ins for what sits under controls: the screen, a panel and a sheet. */
    private fun Palette.floors() = mapOf("background" to background, "cell" to cell, "cellSolid" to cellSolid)

    private fun check(minimum: Double, pairs: List<Triple<String, Color, Color>>, theme: String, bad: MutableList<String>) {
        for ((name, fg, bg) in pairs) {
            val r = Contrast.ratio(fg, bg)
            if (r < minimum) bad += "$theme: $name %.2f < %.1f".format(r, minimum)
        }
    }

    @Test
    fun textPairsPass4_5() {
        val bad = mutableListOf<String>()
        for ((t, p) in themes) {
            val pairs = mutableListOf<Triple<String, Color, Color>>()
            for ((floor, bg) in p.floors()) {
                val fill = Contrast.over(p.fill, bg)
                pairs += Triple("label on $floor", p.label, bg)
                pairs += Triple("label2 on $floor", p.label2, bg)
                pairs += Triple("label3 on $floor", p.label3, bg)
                pairs += Triple("red on $floor", p.red, bg)
                pairs += Triple("accent on $floor", p.accentText, bg)
                // Fields, tinted buttons and unselected segments sit on a translucent fill.
                pairs += Triple("label on fill/$floor", p.label, fill)
                pairs += Triple("label2 on fill/$floor", p.label2, fill)
                pairs += Triple("label3 on fill/$floor", p.label3, fill)
                pairs += Triple("red on fill/$floor", p.red, fill)
                pairs += Triple("label on selected segment/$floor", p.label, Contrast.over(p.fillActive, fill))
            }
            pairs += Triple("label on userBubble", p.label, p.userBubble)
            pairs += Triple("label2 on userBubble", p.label2, p.userBubble)
            pairs += Triple("label3 on userBubble", p.label3, p.userBubble)
            pairs += Triple("onAccent on accentFill", p.onAccent, p.accentFill)
            pairs += Triple("label3 on disabled button", p.label3, Contrast.over(p.fill, p.background))
            pairs += Triple("white on best", Color.White, p.best)
            pairs += Triple("terminal text", p.terminalFg, p.terminalBg)
            pairs += Triple("filled button text on red", Contrast.readable(p.red), p.red)
            check(4.5, pairs, t, bad)
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun iconsAndSwitchPartsPass3() {
        val bad = mutableListOf<String>()
        for ((t, p) in themes) {
            val pairs = mutableListOf<Triple<String, Color, Color>>()
            for ((floor, bg) in p.floors()) {
                pairs += Triple("green icon on $floor", p.green, bg)
                pairs += Triple("red icon on $floor", p.red, bg)
                pairs += Triple("orange icon on $floor", p.orange, bg)
                pairs += Triple("label3 icon on $floor", p.label3, bg)
                pairs += Triple("on track on $floor", p.green, bg)
                pairs += Triple("off track on $floor", p.red, bg)
                pairs += Triple("progress on $floor", p.accent, Contrast.over(p.fill, bg))
            }
            // The check and the cross are drawn on the track in the color that reads best.
            pairs += Triple("check on green track", Contrast.readable(p.green), p.green)
            pairs += Triple("cross on red track", Contrast.readable(p.red), p.red)
            check(3.0, pairs, t, bad)
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun glyphOnTrackPass4_5Too() {
        for ((t, p) in themes) for ((n, track) in listOf("green" to p.green, "red" to p.red)) {
            val r = Contrast.ratio(Contrast.readable(track), track)
            assertTrue("$t $n glyph %.2f".format(r), r >= 4.5)
        }
    }
}
