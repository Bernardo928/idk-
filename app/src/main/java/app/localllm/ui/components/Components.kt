package app.localllm.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type

/** Blue rounded pill with "Melhor": marks the recommended quantization. */
@Composable
fun BestBadge(modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Text(
        "Melhor",
        style = Type.caption2,
        color = Color.White,
        maxLines = 1,
        softWrap = false,
        modifier = modifier
            .wrapContentWidth(unbounded = true)
            .clip(CircleShape)
            .background(p.accentFill)
            .padding(horizontal = 8.dp, vertical = 3.dp)
            .semantics { contentDescription = "Quantização recomendada: Melhor" },
    )
}

@Composable
fun LargeTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = Dim.l, end = Dim.l, top = Dim.s, bottom = Dim.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Type.largeTitle, color = LocalPalette.current.label, modifier = Modifier.weight(1f))
        trailing()
    }
}

@Composable
fun SectionHeader(text: String) {
    Text(
        text,
        style = Type.subhead.copy(fontWeight = FontWeight.SemiBold),
        color = LocalPalette.current.label,
        modifier = Modifier.padding(start = Dim.l + Dim.xs, end = Dim.l, top = Dim.xxl, bottom = Dim.s),
    )
}

@Composable
fun SectionFooter(text: String) {
    Text(
        text,
        style = Type.footnote,
        color = LocalPalette.current.label2,
        modifier = Modifier.padding(start = Dim.l + Dim.xs, end = Dim.l + Dim.xs, top = Dim.s),
    )
}

/** iOS inset-grouped container: rounded cell background, rows separated by inset hairlines. */
@Composable
fun Grouped(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .padding(horizontal = Dim.l)
            .fillMaxWidth()
            .clip(Dim.cellShape)
            .background(LocalPalette.current.cell),
        content = content,
    )
}

@Composable
fun RowSeparator(inset: Boolean = true) {
    Box(
        Modifier
            .padding(start = if (inset) 60.dp else Dim.l)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(LocalPalette.current.separator)
    )
}

/** Colored rounded square with a white glyph, like iOS Settings icons. */
@Composable
fun IconTile(icon: ImageVector, tint: Color, size: Int = 30) {
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(7.dp)).background(tint),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size((size * 0.62).dp)) }
}

@Composable
fun SettingRow(
    title: String,
    icon: ImageVector? = null,
    iconTint: Color = LocalPalette.current.accent,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    val p = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Dim.touch)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = Dim.l, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { IconTile(icon, iconTint); Spacer(Modifier.width(14.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.body, color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = Type.footnote, color = p.label2)
        }
        Spacer(Modifier.width(Dim.s))
        trailing()
    }
}

/** iOS-style switch: green track, white knob, 51x31. */
@Composable
fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit, label: String) {
    val p = LocalPalette.current
    val spec: AnimationSpec<Dp> = if (p.reduceMotion) snap() else tween(180)
    val offset by animateDpAsState(if (checked) 22.dp else 2.dp, spec, label = "knob")
    val track by animateColorAsState(
        if (checked) p.green else p.fill, if (p.reduceMotion) snap() else tween(180), label = "track"
    )
    Box(
        Modifier
            .size(width = 59.dp, height = Dim.touch)
            .clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                role = Role.Switch,
            ) { onChange(!checked) }
            .semantics {
                contentDescription = label
                stateDescription = if (checked) "ligado" else "desligado"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(width = 51.dp, height = 31.dp).clip(CircleShape).background(track)) {
            Box(Modifier.padding(start = offset, top = 2.dp).size(27.dp).clip(CircleShape).background(Color.White))
        }
    }
}

/** iOS segmented control. */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(p.fill).padding(2.dp),
    ) {
        options.forEach { o ->
            val sel = o == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (sel) (if (p.isDark) p.label.copy(alpha = 0.18f) else Color.White) else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(o) }
                    .semantics { if (sel) stateDescription = "selecionado" },
                contentAlignment = Alignment.Center,
            ) {
                Text(label(o), style = Type.subhead.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal), color = p.label)
            }
        }
    }
}

@Composable
fun FilledButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color? = null) {
    val p = LocalPalette.current
    Box(
        modifier
            .heightIn(min = 40.dp)
            .clip(CircleShape)
            .background(if (enabled) (color ?: p.accentFill) else p.fill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Dim.l, vertical = Dim.s),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.subhead.copy(fontWeight = FontWeight.SemiBold), color = if (enabled) Color.White else p.label2)
    }
}

@Composable
fun TintedButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Box(
        modifier
            .heightIn(min = 40.dp)
            .clip(CircleShape)
            .background(p.fill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Dim.l, vertical = Dim.s),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Type.subhead.copy(fontWeight = FontWeight.SemiBold), color = p.accentText) }
}
