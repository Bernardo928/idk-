package app.localllm.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.pow

/** WCAG 2.x contrast math. Pure, so tests and components share one definition. */
object Contrast {
    private fun lin(c: Float): Double = if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    fun luminance(c: Color): Double = 0.2126 * lin(c.red) + 0.7152 * lin(c.green) + 0.0722 * lin(c.blue)

    /** Ratio between two opaque colors, 1.0 to 21.0. */
    fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** [fg] drawn over [bg], for translucent fills. */
    fun over(fg: Color, bg: Color): Color {
        val a = fg.alpha
        return Color(
            fg.red * a + bg.red * (1 - a), fg.green * a + bg.green * (1 - a), fg.blue * a + bg.blue * (1 - a), 1f,
        )
    }

    /** White when it reads on [bg] (4.5:1), otherwise whichever of white or black reads better. */
    fun readable(bg: Color): Color {
        val white = ratio(Color.White, bg)
        return if (white >= 4.5 || white >= ratio(Color.Black, bg)) Color.White else Color.Black
    }
}
