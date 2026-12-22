package app.localllm.ui.components

import androidx.compose.ui.semantics.paneTitle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type

/** A suggested question: tap to send it. Wraps onto more lines when the text is long. */
@Composable
fun SuggestionChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(Dim.radiusM)
    Box(
        modifier
            .slingshot(source)
            .heightIn(min = Dim.touch)
            .clip(shape)
            .background(p.fill)
            .border(1.dp, p.separator, shape)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = Dim.l, vertical = Dim.m),
        contentAlignment = Alignment.CenterStart,
    ) { Text(text, style = Type.subhead, color = p.label) }
}

/** What happened and what to do about it. The icon repeats the message, so the state never rests on color. */
@Composable
fun Notice(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val p = LocalPalette.current
    Column(modifier.fillMaxWidth().glass(p).padding(Dim.l)) {
        Row {
            Icon(icon, contentDescription = null, tint = p.label, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(Dim.m))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(title, style = Type.headline, color = p.label)
                Text(message, style = Type.subhead, color = p.label2)
            }
        }
        // Actions bring their own 48 dp height, so an empty row adds nothing.
        Row(Modifier.padding(start = 24.dp + Dim.m - Dim.s), horizontalArrangement = Arrangement.spacedBy(Dim.s), content = actions)
    }
}

/** Text button with an underline, so it reads as tappable without relying on color. */
@Composable
fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val p = LocalPalette.current
    Row(
        modifier.heightIn(min = Dim.touch).widthIn(min = Dim.touch)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Dim.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, contentDescription = null, tint = p.accentText, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(Dim.xs)) }
        Text(
            text, style = Type.subhead.copy(fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline),
            color = p.accentText,
        )
    }
}

/** Row that opens and closes a block of content. The state is spoken ("aberto" / "fechado"), not only drawn. */
@Composable
fun Expandable(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = LocalPalette.current
    var open by rememberSaveable { mutableStateOf(false) }
    val motion = !p.reduceMotion && app.localllm.ui.theme.Motion.enabled
    val turn by animateFloatAsState(if (open) 90f else 0f, if (motion) tween(200) else snap(), label = "chevron")
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .clickable(onClickLabel = if (open) "Recolher" else "Expandir", role = Role.Button) { open = !open }
                .semantics { stateDescription = if (open) "aberto" else "fechado" }
                .padding(horizontal = Dim.l, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label)
                if (subtitle != null) Text(subtitle, style = Type.footnote, color = p.label2)
            }
            Spacer(Modifier.width(Dim.s))
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = p.label3, modifier = Modifier.rotate(turn))
        }
        if (motion) AnimatedVisibility(open) { Column(content = content) } else if (open) Column(content = content)
    }
}

/** Title of a sheet with a Fechar button. */
@Composable
fun SheetHeader(title: String, onClose: () -> Unit) {
    val p = LocalPalette.current
    Row(
        // A screen reader says the title when the sheet opens.
        Modifier.fillMaxWidth().semantics { paneTitle = title }.padding(start = Dim.xl, end = Dim.s, top = Dim.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = Type.title3, color = p.label)
        PlainIconButton(Icons.Rounded.Close, "Fechar", onClose, tint = p.label2)
    }
}

/** A setting with a switch. The whole row is one control and one thing for the screen reader. */
@Composable
fun ToggleRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: String? = null,
    icon: ImageVector? = null,
    tint: Color? = null,
) {
    val p = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = checked, interactionSource = source, indication = null, role = Role.Switch, onValueChange = onChange)
            .semantics { stateDescription = if (checked) "ligado" else "desligado" }
            .padding(horizontal = Dim.l, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { IconTile(icon, tint ?: p.accent); Spacer(Modifier.width(Dim.m)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label)
            if (subtitle != null) Text(subtitle, style = Type.footnote, color = p.label2)
        }
        Spacer(Modifier.width(Dim.s))
        SwitchVisual(checked, source)
    }
}
