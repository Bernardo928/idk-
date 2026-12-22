package app.localllm.ui.theme

import androidx.compose.ui.text.style.LineBreak
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.localllm.R

val LocalPalette = staticCompositionLocalOf { Palettes.Dark }

/** Global switch for decorative motion (tests turn it off; OLED palettes turn it off too). */
object Motion { @JvmStatic var enabled = true }

/** Off switch for liquid glass (tests: Robolectric has no RuntimeShader). */
object Glass { @JvmStatic var liquid = true }

/** Inter for the interface, JetBrains Mono for the terminal (both OFL, bundled). */
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)
val Mono = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
)

/** Type scale: HIG mobile sizes (body 16, min 11) in Inter, with tighter tracking on titles. */
object Type {
    private val base = TextStyle(fontFamily = Inter)
    val largeTitle = base.copy(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.6).sp, lineBreak = LineBreak.Heading)
    val title2 = base.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp, lineBreak = LineBreak.Heading)
    val title3 = base.copy(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    val headline = base.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val body = base.copy(fontSize = 16.sp, lineHeight = 23.sp)
    val callout = base.copy(fontSize = 15.sp, lineHeight = 21.sp)
    val subhead = base.copy(fontSize = 14.sp, lineHeight = 20.sp)
    val footnote = base.copy(fontSize = 13.sp, lineHeight = 18.sp)
    val caption = base.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val caption2 = base.copy(fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold)
    val mono = TextStyle(fontFamily = Mono, fontSize = 13.sp, lineHeight = 18.sp)
}

/** Spacing 4..32; radii from Hellius: 8 controls, 12 buttons, 16 panels, 22 dialogs. */
object Dim {
    val xs = 4.dp; val s = 8.dp; val m = 12.dp; val l = 16.dp; val xl = 20.dp; val xxl = 24.dp; val xxxl = 32.dp
    val radiusS = 12.dp; val radiusM = 16.dp; val radiusL = 22.dp
    val touch = 48.dp // Android minimum (HIG: 44 pt)
    val cellShape = RoundedCornerShape(radiusM)
}

@Composable
fun LocalLlmTheme(palette: Palette, content: @Composable () -> Unit) {
    val base = if (palette.isDark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = palette.accentFill, onPrimary = palette.onAccent,
        background = palette.background, onBackground = palette.label,
        surface = palette.cellSolid, onSurface = palette.label, onSurfaceVariant = palette.label2,
        surfaceVariant = palette.fill, outline = palette.separator, error = palette.red,
        surfaceContainer = palette.cellSolid,
    )
    val typography = Typography().run {
        copy(
            bodyLarge = bodyLarge.copy(fontFamily = Inter), bodyMedium = bodyMedium.copy(fontFamily = Inter),
            labelLarge = labelLarge.copy(fontFamily = Inter), titleMedium = titleMedium.copy(fontFamily = Inter),
        )
    }
    // The system "remove animations" setting counts as reduced motion in every theme.
    val context = LocalContext.current
    val reduced = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val effective = remember(palette, reduced) { if (reduced && !palette.reduceMotion) palette.copy(reduceMotion = true) else palette }
    CompositionLocalProvider(LocalPalette provides effective) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}
