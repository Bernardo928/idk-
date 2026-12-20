package app.localllm.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Motion
import app.localllm.ui.theme.Palette
import app.localllm.ui.theme.Type

private val Palette.motion get() = !reduceMotion && Motion.enabled

/**
 * Background of every screen: the theme color plus three soft glows (Hellius "ambient").
 * Drawn once, no animation and no blur, so it costs nothing on weak phones.
 */
@Composable
fun AppBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val p = LocalPalette.current
    Box(
        modifier.fillMaxSize().background(p.background).then(
            if (p.ambientAlpha <= 0f) Modifier else Modifier.drawWithCache {
                val r = size.maxDimension * 0.55f
                fun glow(c: Color, x: Float, y: Float) = Brush.radialGradient(
                    listOf(c.copy(alpha = p.ambientAlpha), Color.Transparent), Offset(size.width * x, size.height * y), r,
                )
                val a = glow(p.ambientA, 0.10f, 0.12f)
                val b = glow(p.ambientB, 0.95f, 0.30f)
                val c = glow(p.ambientC, 0.45f, 0.95f)
                onDrawBehind { drawRect(a); drawRect(b); drawRect(c) }
            }
        ),
        content = content,
    )
}

/** Hellius glass without blur: translucent fill, edge lighter on top than at the bottom. */
fun Modifier.glass(p: Palette, shape: Shape = Dim.cellShape): Modifier =
    clip(shape)
        .background(p.cell, shape)
        .border(1.dp, Brush.verticalGradient(listOf(p.borderTop, p.borderSide, p.borderBottom)), shape)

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
            .background(p.best)
            .padding(horizontal = 9.dp, vertical = 3.dp)
            .semantics { contentDescription = "Quantização recomendada: Melhor" },
    )
}

@Composable
fun LargeTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = Dim.xl, end = Dim.l, top = Dim.l, bottom = Dim.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Type.largeTitle, color = LocalPalette.current.label, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** Small, quiet section title (Hellius: 11px semibold, faint). */
@Composable
fun SectionHeader(text: String) {
    Text(
        text,
        style = Type.footnote.copy(fontWeight = FontWeight.SemiBold),
        color = LocalPalette.current.label3,
        modifier = Modifier.padding(start = Dim.xl + Dim.xs, end = Dim.l, top = Dim.xxl, bottom = Dim.s),
    )
}

@Composable
fun SectionFooter(text: String) {
    Text(
        text,
        style = Type.footnote,
        color = LocalPalette.current.label3,
        modifier = Modifier.padding(start = Dim.xl + Dim.xs, end = Dim.xl + Dim.xs, top = Dim.s),
    )
}

/** Glass panel holding a group of rows. */
@Composable
fun Grouped(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Column(modifier.padding(horizontal = Dim.l).fillMaxWidth().glass(p), content = content)
}

@Composable
fun RowSeparator(inset: Boolean = true) {
    Box(
        Modifier
            .padding(start = if (inset) 60.dp else Dim.l)
            .fillMaxWidth()
            .height(1.dp)
            .background(LocalPalette.current.separator)
    )
}

/** Tinted glyph on a faint tile of the same hue. */
@Composable
fun IconTile(icon: ImageVector, tint: Color, size: Int = 32) {
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.3).dp)).background(tint.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size((size * 0.58).dp)) }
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
            .heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = Dim.l, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { IconTile(icon, iconTint); Spacer(Modifier.width(Dim.m)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = Type.footnote, color = p.label2)
        }
        Spacer(Modifier.width(Dim.s))
        trailing()
    }
}

/** Switch with a 48 dp touch target. On = accent. */
@Composable
fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit, label: String) {
    val p = LocalPalette.current
    val spec: AnimationSpec<Dp> = if (p.motion) spring(dampingRatio = 0.75f, stiffness = 700f) else snap()
    val offset by animateDpAsState(if (checked) 20.dp else 2.dp, spec, label = "knob")
    val track by animateColorAsState(
        if (checked) p.accentFill else p.fillActive, if (p.motion) tween(160) else snap(), label = "track"
    )
    Box(
        Modifier
            .size(width = 58.dp, height = Dim.touch)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Switch) {
                onChange(!checked)
            }
            .semantics {
                contentDescription = label
                stateDescription = if (checked) "ligado" else "desligado"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(width = 48.dp, height = 30.dp).clip(CircleShape).background(track)) {
            Box(Modifier.padding(start = offset, top = 2.dp).size(26.dp).shadow(2.dp, CircleShape).clip(CircleShape).background(Color.White))
        }
    }
}

/** Segmented control: faint track, selected segment raised. */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.radiusS)).background(p.fill).padding(3.dp),
    ) {
        options.forEach { o ->
            val sel = o == selected
            val shape = RoundedCornerShape(10.dp)
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 38.dp)
                    .clip(shape)
                    .then(if (sel) Modifier.background(p.fillActive, shape).border(1.dp, Brush.verticalGradient(listOf(p.borderTop, Color.Transparent)), shape) else Modifier)
                    .clickable(role = Role.Tab) { onSelect(o) }
                    .semantics { if (sel) stateDescription = "selecionado" },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label(o), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = Type.subhead.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (sel) p.label else p.label2,
                )
            }
        }
    }
}

/** The one primary button per screen: solid white on dark, black on light. Slingshot press. */
@Composable
fun FilledButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color? = null) {
    val p = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    val bg = if (enabled) (color ?: p.accentFill) else p.fill
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier
            .slingshot(source)
            .heightIn(min = 50.dp)
            .clip(shape)
            .background(bg)
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Dim.xl, vertical = Dim.m),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.headline, color = if (!enabled) p.label3 else if (color != null) Color.White else p.onAccent)
    }
}

/** Secondary button: faint fill and hairline, label in text color. */
@Composable
fun TintedButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color? = null) {
    val p = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier
            .slingshot(source)
            .heightIn(min = 50.dp)
            .clip(shape)
            .background(p.fill)
            .border(1.dp, p.separator, shape)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = Dim.xl, vertical = Dim.m),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Type.headline, color = color ?: p.label) }
}

/** Icon-only control inside glass: no background at rest (Hellius "plain"). */
@Composable
fun PlainIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color? = null) {
    val p = LocalPalette.current
    Icon(
        icon, description, tint = tint ?: p.label2,
        modifier = modifier.size(Dim.touch).springClick(onClick = onClick).semantics { role = Role.Button }.padding(Dim.m),
    )
}

/** Round liquid-glass button for screen headers (search, new chat, menu). */
@Composable
fun GlassIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color? = null) {
    val p = LocalPalette.current
    Box(
        modifier.size(Dim.touch).springClick(pressedScale = 0.82f, onClick = onClick)
            .semantics { role = Role.Button; contentDescription = description }
            .liquidGlass(CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint ?: p.label, modifier = Modifier.size(22.dp)) }
}

/**
 * The portal: Hellius' one expressive element, a slowly turning conic ring with the app name.
 * Shown only on empty screens. Still in OLED and when motion is reduced.
 */
@Composable
fun Portal(name: String, modifier: Modifier = Modifier, size: Dp = 220.dp) {
    val p = LocalPalette.current
    val ring = listOf(p.label, p.label.copy(alpha = 0.08f), p.label.copy(alpha = 0.5f), p.label)
    val angle = if (p.motion) {
        val t = rememberInfiniteTransition(label = "portal")
        t.animateFloat(0f, 360f, infiniteRepeatable(tween(26_000, easing = LinearEasing), RepeatMode.Restart), label = "spin").value
    } else 0f
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().rotate(angle)) {
            val r = this.size.minDimension / 2f
            val w = r * 0.30f
            drawCircle(
                Brush.sweepGradient(ring, center), radius = r - w / 2f, style = Stroke(width = w),
                alpha = if (p.reduceMotion && p.ambientAlpha == 0f) 0.7f else 0.85f,
            )
        }
        Box(
            Modifier.fillMaxSize(0.60f).clip(CircleShape)
                .background(p.background)
                .drawBehind { drawCircle(p.separator, radius = this.size.minDimension / 2f, style = Stroke(1.dp.toPx())) },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name, style = Type.title3.copy(fontWeight = FontWeight.Normal, letterSpacing = 3.sp),
                color = p.label, maxLines = 1,
            )
        }
    }
}

/** Single-line text field on a faint pill. [secret] hides the text (API keys). */
@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
    leading: ImageVector? = null,
    onDone: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    Row(
        modifier.fillMaxWidth().heightIn(min = Dim.touch).clip(RoundedCornerShape(percent = 50)).background(p.fill)
            .padding(horizontal = Dim.l),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) { Icon(leading, null, tint = p.label2, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(Dim.s)) }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, style = Type.body, color = p.label3, maxLines = 1)
            androidx.compose.foundation.text.BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = Type.body.copy(color = p.label),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(p.label),
                visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    imeAction = if (onDone != null) androidx.compose.ui.text.input.ImeAction.Search else androidx.compose.ui.text.input.ImeAction.Done,
                    autoCorrectEnabled = !secret,
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onAny = { onDone?.invoke() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
            )
        }
    }
}
