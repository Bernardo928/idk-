package app.localllm.ui.components

import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import java.util.Locale

/** Numbers as people in Brazil read them: "2,74 GB". */
object Fmt {
    val br: Locale = Locale.forLanguageTag("pt-BR")
    fun gb(bytes: Long) = if (bytes <= 0) "?" else "%.2f GB".format(br, bytes / 1e9)
    fun gb1(value: Double) = "%.1f GB".format(br, value)
    fun dec(value: Float, digits: Int = 2) = "%.${digits}f".format(br, value)
    /** 8422016 -> "8,4 M"; 3_800_000_000 -> "3,8 B". */
    fun params(n: Long) = when {
        n >= 1_000_000_000 -> "%.1f B".format(br, n / 1e9)
        n >= 1_000_000 -> "%.1f M".format(br, n / 1e6)
        n > 0 -> "%.0f mil".format(br, n / 1e3)
        else -> "?"
    }
    /** Time left: "menos de 1 min", "cerca de 4 min", "cerca de 1 h 20 min". */
    fun duration(seconds: Long): String {
        if (seconds < 60) return "menos de 1 min"
        val minutes = (seconds + 30) / 60
        if (minutes < 60) return "cerca de $minutes min"
        val h = minutes / 60
        val m = minutes % 60
        return if (m == 0L) "cerca de $h h" else "cerca de $h h $m min"
    }
    /** Download speed: "12,4 MB/s", "850 KB/s". */
    fun speed(bytesPerSec: Long) =
        if (bytesPerSec >= 1_000_000) "%.1f MB/s".format(br, bytesPerSec / 1e6) else "%d KB/s".format(br, maxOf(bytesPerSec, 0L) / 1000)
    /** Downloads and likes: 1234 -> "1,2 mil", 2_500_000 -> "2,5 mi". */
    fun count(n: Long) = when {
        n >= 1_000_000 -> "%.1f mi".format(br, n / 1e6)
        n >= 1_000 -> "%.1f mil".format(br, n / 1e3)
        else -> n.toString()
    }
}

/** One button of an [AppAlert]. */
class AlertAction(val label: String, val destructive: Boolean = false, val bold: Boolean = false, val onClick: () -> Unit)

/**
 * iOS-style alert (alerts.md): short title, optional message, buttons separated by hairlines.
 * Two actions sit side by side; more stack vertically. Put Cancel first.
 */
@Composable
fun AppAlert(title: String, message: String?, actions: List<AlertAction>, onDismiss: () -> Unit) {
    val p = LocalPalette.current
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(Dim.radiusL)).background(p.cellSolid)
                .border(1.dp, Brush.verticalGradient(listOf(p.borderTop, p.borderSide, p.borderBottom)), RoundedCornerShape(Dim.radiusL)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.padding(start = Dim.l, end = Dim.l, top = Dim.xl, bottom = Dim.l),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(title, style = Type.headline, color = p.label, textAlign = TextAlign.Center)
                if (message != null) {
                    Spacer(Modifier.height(Dim.xs))
                    Text(message, style = Type.footnote, color = p.label, textAlign = TextAlign.Center)
                }
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.separator))
            @Composable
            fun ActionButton(a: AlertAction, modifier: Modifier) {
                Box(
                    modifier.heightIn(min = Dim.touch).clickable(role = Role.Button) { a.onClick() }
                        .padding(horizontal = Dim.s, vertical = Dim.m),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        a.label,
                        style = Type.body.copy(fontWeight = if (a.bold) FontWeight.SemiBold else FontWeight.Normal),
                        color = if (a.destructive) p.red else p.accentText,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            if (actions.size == 2) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    ActionButton(actions[0], Modifier.weight(1f))
                    Box(Modifier.width(0.5.dp).fillMaxHeight().background(p.separator))
                    ActionButton(actions[1], Modifier.weight(1f))
                }
            } else {
                actions.forEachIndexed { i, a ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(0.5.dp).background(p.separator))
                    ActionButton(a, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** iOS-style slider: thin track, white round thumb. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSlider(
    value: Float, onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit,
    range: ClosedFloatingPointRange<Float>, label: String, valueLabel: String,
) {
    val p = LocalPalette.current
    val interaction = remember { MutableInteractionSource() }
    Slider(
        value = value, onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished,
        valueRange = range, interactionSource = interaction,
        modifier = Modifier.fillMaxWidth().heightIn(min = Dim.touch).semantics { contentDescription = label; stateDescription = valueLabel },
        thumb = {
            Box(Modifier.size(28.dp).shadow(3.dp, CircleShape).clip(CircleShape).background(Color.White).border(1.dp, p.controlEdge, CircleShape))
        },
        track = { state ->
            val f = ((state.value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(p.controlEdge)) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().clip(CircleShape).background(p.accentFill))
            }
        },
        colors = SliderDefaults.colors(),
    )
}

/** Determinate progress bar (progress-indicators.md: prefer determinate). */
@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Box(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(p.fill)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(p.accent))
    }
}
