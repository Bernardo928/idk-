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
    val accentFill: Color,      // --accent-strong: the one primary button, "Melhor" pill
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
}

object Palettes {
    val Dark = Palette(
        isDark = true,
        background = Color(0xFF000000), cell = Color(0x9E12141A), cellSolid = Color(0xFF0E1014),
        fill = Color(0x12FFFFFF), fillActive = Color(0x29FFFFFF),
        label = Color(0xFFF2F4F8), label2 = Color(0xFFA4ACBA), label3 = Color(0xFF7D8594),
        separator = Color(0x1AFFFFFF),
        accent = Color(0xFF8AB4FF), accentFill = Color(0xFF2F5FE0),
        green = Color(0xFF7EE7A8), red = Color(0xFFFF7B8A), orange = Color(0xFFFFD479),
        userBubble = Color(0x26FFFFFF), tabBar = Color(0xE60E1014),
        terminalBg = Color(0xFF050608), terminalFg = Color(0xFFE6E9F0),
        borderTop = Color(0x38FFFFFF), borderSide = Color(0x24FFFFFF), borderBottom = Color(0x0DFFFFFF),
        ambientA = Color(0xFF2A4BFF), ambientB = Color(0xFF7A2CFF), ambientC = Color(0xFF00C8D8), ambientAlpha = 0.25f,
    )

    val Gray = Palette(
        isDark = true,
        background = Color(0xFF15171C), cell = Color(0xA822252D), cellSolid = Color(0xFF1D2027),
        fill = Color(0x12FFFFFF), fillActive = Color(0x2BFFFFFF),
        label = Color(0xFFE8EAF0), label2 = Color(0xFFAAB1BF), label3 = Color(0xFF8A91A0),
        separator = Color(0x1CFFFFFF),
        accent = Color(0xFF9AB8FF), accentFill = Color(0xFF3462E0),
        green = Color(0xFF86E8B2), red = Color(0xFFFF8A96), orange = Color(0xFFFFD98A),
        userBubble = Color(0x26FFFFFF), tabBar = Color(0xE61D2027),
        terminalBg = Color(0xFF111317), terminalFg = Color(0xFFE8EAF0),
        borderTop = Color(0x52FFFFFF), borderSide = Color(0x24FFFFFF), borderBottom = Color(0x0FFFFFFF),
        ambientA = Color(0xFF3D5CFF), ambientB = Color(0xFF8A4DFF), ambientC = Color(0xFF20D0E0), ambientAlpha = 0.2f,
    )

    val Light = Palette(
        isDark = false,
        background = Color(0xFFEEF1F6), cell = Color(0xADFFFFFF), cellSolid = Color(0xFFFFFFFF),
        fill = Color(0x0F141E3C), fillActive = Color(0xFFFFFFFF),
        label = Color(0xFF15181F), label2 = Color(0xFF4A5263), label3 = Color(0xFF5B6375),
        separator = Color(0x1F141E3C),
        accent = Color(0xFF2357D6), accentFill = Color(0xFF2357D6),
        green = Color(0xFF17703E), red = Color(0xFFB3263A), orange = Color(0xFF8A5A00),
        userBubble = Color(0x14141E3C), tabBar = Color(0xEBFFFFFF),
        terminalBg = Color(0xFFFBFCFE), terminalFg = Color(0xFF15181F),
        borderTop = Color(0xF2FFFFFF), borderSide = Color(0x12141E3C), borderBottom = Color(0x1F141E3C),
        ambientA = Color(0xFF7FA6FF), ambientB = Color(0xFFC39DFF), ambientC = Color(0xFF79E3F0), ambientAlpha = 0.22f,
    )

    val Oled = Palette(
        isDark = true,
        background = Color(0xFF000000), cell = Color(0xFF000000), cellSolid = Color(0xFF000000),
        fill = Color(0xFF141414), fillActive = Color(0xFF262626),
        label = Color(0xFFE6E6E6), label2 = Color(0xFF9A9AA0), label3 = Color(0xFF85858C),
        separator = Color(0xFF1F1F1F),
        accent = Color(0xFF8AB4FF), accentFill = Color(0xFF2A55CC),
        green = Color(0xFF5FD08A), red = Color(0xFFFF6B78), orange = Color(0xFFFFD479),
        userBubble = Color(0xFF1A1A1A), tabBar = Color(0xFF000000),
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
