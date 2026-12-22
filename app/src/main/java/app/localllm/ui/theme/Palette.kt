package app.localllm.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import app.localllm.settings.ThemeMode

/**
 * Color tokens taken from Hellius (src/theme/tokens.css): black, graphite, light.
 * OLED is ours: pure black, no ambient glow, opaque panels (pixels stay off).
 * Text pairs keep 4.5:1 or more on their background.
 */
@Immutable
data class Palette(
    val isDark: Boolean,
    val background: Color,      // --bg
    val cell: Color,            // --glass-fill: panels
    val cellSolid: Color,       // --surface-solid: dialogs, menus
    val fill: Color,            // --control-fill: fields, tracks, chips
    val fillActive: Color,      // --segment-selected / --control-active
    val label: Color,           // --text
    val label2: Color,          // --text-muted
    val label3: Color,          // --text-faint
    val separator: Color,       // --hairline
    val accent: Color,          // --accent: icons and blue text
    val accentFill: Color,      // the one primary button (white on dark, black on light)
    val onAccent: Color,        // text and icons on accentFill
    val best: Color,            // blue "Melhor" pill: the only decorative hue
    val green: Color,           // --success: data saver leaf
    val red: Color,             // --danger
    val orange: Color,          // --warning
    val userBubble: Color,
    val tabBar: Color,
    val terminalBg: Color,
    val terminalFg: Color,
    val borderTop: Color,       // glass edge: lighter on top...
    val borderSide: Color,
    val borderBottom: Color,    // ...darker at the bottom
    val ambientA: Color,
    val ambientB: Color,
    val ambientC: Color,
    val ambientAlpha: Float,    // 0 = no glow layer
    val reduceMotion: Boolean = false,
) {
    val accentText get() = accent
    /** Outline of what takes text or is dragged. Soft on purpose: the words inside already say what it is. */
    val controlEdge get() = label3.copy(alpha = 0.45f)
}

object Palettes {
    // Black, white and glass. The only hue is semantic: blue "Melhor", green leaf/ok, red danger.
    val Dark = Palette(
        isDark = true,
        background = Color(0xFF000000), cell = Color(0xFF111113), cellSolid = Color(0xFF1A1A1D),
        fill = Color(0x14FFFFFF), fillActive = Color(0x2EFFFFFF),
        label = Color(0xFFFFFFFF), label2 = Color(0xFFB4B4BA), label3 = Color(0xFF939397),
        separator = Color(0x24FFFFFF),
        accent = Color(0xFFFFFFFF), accentFill = Color(0xFFFFFFFF), onAccent = Color(0xFF000000),
        best = Color(0xFF0071E3),
        green = Color(0xFF30D158), red = Color(0xFFFF5950), orange = Color(0xFFFF9F0A),
        userBubble = Color(0xFF1F1F22), tabBar = Color(0xE6141416),
        terminalBg = Color(0xFF000000), terminalFg = Color(0xFFE5E5EA),
        borderTop = Color(0x33FFFFFF), borderSide = Color(0x1AFFFFFF), borderBottom = Color(0x0DFFFFFF),
        ambientA = Color.Transparent, ambientB = Color.Transparent, ambientC = Color.Transparent, ambientAlpha = 0f,
    )

    val Gray = Palette(
        isDark = true,
        background = Color(0xFF1C1C1E), cell = Color(0xFF2C2C2E), cellSolid = Color(0xFF2C2C2E),
        fill = Color(0x1AFFFFFF), fillActive = Color(0x33FFFFFF),
        label = Color(0xFFFFFFFF), label2 = Color(0xFFC7C7CC), label3 = Color(0xFFAEAEB2),
        separator = Color(0x29FFFFFF),
        accent = Color(0xFFFFFFFF), accentFill = Color(0xFFFFFFFF), onAccent = Color(0xFF1C1C1E),
        best = Color(0xFF0071E3),
        green = Color(0xFF30D158), red = Color(0xFFFF8E87), orange = Color(0xFFFF9F0A),
        userBubble = Color(0xFF3A3A3C), tabBar = Color(0xE62C2C2E),
        terminalBg = Color(0xFF141416), terminalFg = Color(0xFFE5E5EA),
        borderTop = Color(0x3DFFFFFF), borderSide = Color(0x1FFFFFFF), borderBottom = Color(0x0FFFFFFF),
        ambientA = Color.Transparent, ambientB = Color.Transparent, ambientC = Color.Transparent, ambientAlpha = 0f,
    )

    val Light = Palette(
        isDark = false,
        background = Color(0xFFFFFFFF), cell = Color(0xFFF4F4F6), cellSolid = Color(0xFFFFFFFF),
        fill = Color(0x0F000000), fillActive = Color(0xFFFFFFFF),
        label = Color(0xFF000000), label2 = Color(0xFF3C3C43), label3 = Color(0xFF67676A),
        separator = Color(0x1F000000),
        accent = Color(0xFF000000), accentFill = Color(0xFF000000), onAccent = Color(0xFFFFFFFF),
        best = Color(0xFF0071E3),
        green = Color(0xFF1F7A36), red = Color(0xFFD10014), orange = Color(0xFFC93400),
        userBubble = Color(0xFFEDEDF0), tabBar = Color(0xEBFFFFFF),
        terminalBg = Color(0xFFFFFFFF), terminalFg = Color(0xFF1C1C1E),
        borderTop = Color(0x14000000), borderSide = Color(0x14000000), borderBottom = Color(0x1F000000),
        ambientA = Color.Transparent, ambientB = Color.Transparent, ambientC = Color.Transparent, ambientAlpha = 0f,
    )

    // Low power: true black everywhere, no glass, no decorative motion.
    val Oled = Palette(
        isDark = true,
        background = Color(0xFF000000), cell = Color(0xFF000000), cellSolid = Color(0xFF0A0A0A),
        fill = Color(0xFF121212), fillActive = Color(0xFF262626),
        label = Color(0xFFE6E6E6), label2 = Color(0xFFA0A0A6), label3 = Color(0xFF8A8A90),
        separator = Color(0xFF222222),
        accent = Color(0xFFE6E6E6), accentFill = Color(0xFFE6E6E6), onAccent = Color(0xFF000000),
        best = Color(0xFF0071E3),
        green = Color(0xFF30D158), red = Color(0xFFFF453A), orange = Color(0xFFFF9F0A),
        userBubble = Color(0xFF161616), tabBar = Color(0xFF000000),
        terminalBg = Color(0xFF000000), terminalFg = Color(0xFFCFCFCF),
        borderTop = Color(0xFF2A2A2A), borderSide = Color(0xFF1F1F1F), borderBottom = Color(0xFF1A1A1A),
        ambientA = Color.Transparent, ambientB = Color.Transparent, ambientC = Color.Transparent, ambientAlpha = 0f,
        reduceMotion = true,
    )

    fun of(mode: ThemeMode) = when (mode) {
        ThemeMode.LIGHT -> Light
        ThemeMode.DARK -> Dark
        ThemeMode.GRAY -> Gray
        ThemeMode.OLED -> Oled
    }
}
