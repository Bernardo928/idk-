package app.localllm.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import app.localllm.settings.ThemeMode

/**
 * Color roles from apple-design-skill (references/tokens.md, assets/apple-style.css):
 * label, label-2, bg-grouped, bg-cell, fill-2, accent, accent-fill, accent-text.
 * Text pairs keep 4.5:1 or more (checked with scripts/contrast.mjs).
 */
@Immutable
data class Palette(
    val isDark: Boolean,
    val background: Color,      // bg-grouped
    val cell: Color,            // bg-cell
    val fill: Color,            // fill-2: fields, chips, tracks
    val label: Color,
    val label2: Color,
    val separator: Color,
    val accent: Color,          // icons, focus
    val accentFill: Color,      // filled buttons, "Melhor" badge (white text >= 4.5:1)
    val accentText: Color,      // blue text on cells
    val green: Color,           // data saver leaf, toggles
    val red: Color,
    val userBubble: Color,
    val botBubble: Color,
    val tabBar: Color,
    val terminalBg: Color,
    val terminalFg: Color,
    val reduceMotion: Boolean = false,
)

object Palettes {
    val Light = Palette(
        isDark = false,
        background = Color(0xFFF2F2F7), cell = Color(0xFFFFFFFF), fill = Color(0x1F787880),
        label = Color(0xFF000000), label2 = Color(0xBA3C3C43), separator = Color(0xFFC6C6C8),
        accent = Color(0xFF007AFF), accentFill = Color(0xFF0071EC), accentText = Color(0xFF0062CE),
        green = Color(0xFF1F7A35), red = Color(0xFFD70015),
        userBubble = Color(0xFF0071EC), botBubble = Color(0xFFE9E9EB),
        tabBar = Color(0xFFF9F9F9), terminalBg = Color(0xFFFFFFFF), terminalFg = Color(0xFF1C1C1E),
    )
    val Dark = Palette(
        isDark = true,
        background = Color(0xFF1C1C1E), cell = Color(0xFF2C2C2E), fill = Color(0x3D787880),
        label = Color(0xFFFFFFFF), label2 = Color(0x99EBEBF5), separator = Color(0xFF3D3D41),
        accent = Color(0xFF0A84FF), accentFill = Color(0xFF0974DF), accentText = Color(0xFF3F9EFF),
        green = Color(0xFF30D158), red = Color(0xFFFF6961),
        userBubble = Color(0xFF0974DF), botBubble = Color(0xFF3A3A3C),
        tabBar = Color(0xFF232325), terminalBg = Color(0xFF161618), terminalFg = Color(0xFFE5E5EA),
    )
    val Gray = Palette(
        isDark = true,
        background = Color(0xFF2B2D31), cell = Color(0xFF383A40), fill = Color(0xFF4A4D55),
        label = Color(0xFFF2F3F5), label2 = Color(0xFFB5BAC1), separator = Color(0xFF4E5058),
        accent = Color(0xFF4FA3FF), accentFill = Color(0xFF0B6BD0), accentText = Color(0xFF7DBBFF),
        green = Color(0xFF4CC873), red = Color(0xFFFF8A8C),
        userBubble = Color(0xFF0B6BD0), botBubble = Color(0xFF45474E),
        tabBar = Color(0xFF313338), terminalBg = Color(0xFF232428), terminalFg = Color(0xFFDBDEE1),
    )
    /** Pure black: OLED pixels switch off. Dimmer text, no shadows, reduced motion. */
    val Oled = Palette(
        isDark = true,
        background = Color(0xFF000000), cell = Color(0xFF0D0D0D), fill = Color(0xFF1A1A1A),
        label = Color(0xFFE6E6E6), label2 = Color(0xFF9A9AA0), separator = Color(0xFF1F1F1F),
        accent = Color(0xFF0A84FF), accentFill = Color(0xFF0A5BC4), accentText = Color(0xFF4DA3FF),
        green = Color(0xFF2DB84C), red = Color(0xFFE5483F),
        userBubble = Color(0xFF0A4A9E), botBubble = Color(0xFF141414),
        tabBar = Color(0xFF000000), terminalBg = Color(0xFF000000), terminalFg = Color(0xFFCFCFCF),
        reduceMotion = true,
    )

    fun of(mode: ThemeMode) = when (mode) {
        ThemeMode.LIGHT -> Light
        ThemeMode.DARK -> Dark
        ThemeMode.GRAY -> Gray
        ThemeMode.OLED -> Oled
    }
}
