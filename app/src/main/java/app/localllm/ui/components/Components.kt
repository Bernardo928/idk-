package app.localllm.ui.components

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import app.localllm.ui.theme.Contrast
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
import androidx.compose.ui.semantics.heading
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

/** Blue rounded pill with "Melhor": marks the recommended version. */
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
            .semantics { contentDescription = "Melhor para este celular" },
    )
}

@Composable
fun LargeTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = Dim.xl, end = Dim.l, top = Dim.l, bottom = Dim.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Type.largeTitle, color = LocalPalette.current.label, modifier = Modifier.weight(1f).semantics { heading() })
        trailing()
    }
}

/** Small, quiet section title. A heading for screen readers, which can jump from one to the next. */
@Composable
fun SectionHeader(text: String) {
    Text(
        text,
        style = Type.footnote.copy(fontWeight = FontWeight.SemiBold),
        color = LocalPalette.current.label3,
        modifier = Modifier.semantics { heading() }.padding(start = Dim.xl, end = Dim.l, top = Dim.xxl, bottom = Dim.s),
    )
}

@Composable
fun SectionFooter(text: String) {
    Text(
        text,
        style = Type.footnote,
        color = LocalPalette.current.label3,
        modifier = Modifier.padding(start = Dim.xl, end = Dim.xl, top = Dim.s),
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

/**
 * Settings row: icon, title and subtitle on the left, [trailing] on the right. Text wraps instead of
 * being cut. A long trailing value (more than 45% of the width) moves to its own line under the text.
 */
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
    val lead = if (icon != null) 32.dp + Dim.m else 0.dp
    Layout(
        content = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) { IconTile(icon, iconTint); Spacer(Modifier.width(Dim.m)) }
                Column(Modifier.weight(1f)) {
                    Text(title, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label)
                    if (subtitle != null) Text(subtitle, style = Type.footnote, color = p.label2)
                }
            }
            Box { trailing() }
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = Dim.l, vertical = 10.dp),
    ) { measurables, c ->
        val width = c.maxWidth
        val gap = Dim.s.roundToPx()
        val (text, side) = measurables
        val sideWanted = side.maxIntrinsicWidth(Int.MAX_VALUE)
        val stacked = sideWanted > width * 0.45f
        val sideP: Placeable
        val textP: Placeable
        val h: Int
        if (stacked) {
            textP = text.measure(Constraints(maxWidth = width))
            sideP = side.measure(Constraints(maxWidth = (width - lead.roundToPx()).coerceAtLeast(0)))
            h = textP.height + (if (sideP.height > 0) gap + sideP.height else 0)
        } else {
            sideP = side.measure(Constraints(maxWidth = width))
            textP = text.measure(Constraints(maxWidth = (width - sideP.width - gap).coerceAtLeast(0)))
            h = maxOf(textP.height, sideP.height)
        }
        val total = maxOf(h, c.minHeight)
        layout(width, total) {
            if (stacked) {
                val top = (total - h) / 2
                textP.place(0, top)
                sideP.place(lead.roundToPx(), top + textP.height + gap)
            } else {
                textP.place(0, (total - textP.height) / 2)
                sideP.place(width - sideP.width, (total - sideP.height) / 2)
            }
        }
    }
}

/**
 * Segmented control: faint track, selected segment raised. When a label would not fit its segment
 * (big system font, narrow screen) the segments stack, one per line, instead of cutting the text.
 */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labels = options.map(label)
    val widest = remember(labels, density) {
        labels.maxOfOrNull { measurer.measure(it, Type.subhead.copy(fontWeight = FontWeight.SemiBold), softWrap = false, maxLines = 1).size.width } ?: 0
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val inner = with(density) { (constraints.maxWidth - 6.dp.toPx()) / options.size.coerceAtLeast(1) - 2 * Dim.s.toPx() }
        val fits = widest <= inner
        val track = Modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.radiusS)).background(p.fill).padding(3.dp)
        @Composable
        fun Segment(o: T, text: String, m: Modifier) {
            val sel = o == selected
            val shape = RoundedCornerShape(10.dp)
            Box(
                m
                    .heightIn(min = Dim.touch)
                    .clip(shape)
                    .then(if (sel) Modifier.background(p.fillActive, shape).border(1.dp, Brush.verticalGradient(listOf(p.borderTop, Color.Transparent)), shape) else Modifier)
                    .selectable(selected = sel, role = Role.Tab) { onSelect(o) }
                    .padding(horizontal = Dim.s, vertical = Dim.xs),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text, textAlign = TextAlign.Center,
                    style = Type.subhead.copy(fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (sel) p.label else p.label2,
                )
            }
        }
        if (fits) Row(track) { options.forEachIndexed { i, o -> Segment(o, labels[i], Modifier.weight(1f)) } }
        else Column(track, verticalArrangement = Arrangement.spacedBy(2.dp)) { options.forEachIndexed { i, o -> Segment(o, labels[i], Modifier.fillMaxWidth()) } }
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
        Text(text, style = Type.headline, textAlign = TextAlign.Center, color = if (!enabled) p.label3 else if (color != null) Contrast.readable(color) else p.onAccent)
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
    ) { Text(text, style = Type.headline, textAlign = TextAlign.Center, color = color ?: p.label) }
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
 * The portal: Hellius' one expressive element, a turning conic ring with the app name.
 * Shown only on empty screens. It turns for [SPIN_MS] and then rests; it stays still in OLED and
 * when the system asks for reduced motion.
 */
@Composable
fun Portal(name: String, modifier: Modifier = Modifier, size: Dp = 220.dp) {
    val p = LocalPalette.current
    val ring = listOf(p.label, p.label.copy(alpha = 0.08f), p.label.copy(alpha = 0.5f), p.label)
    val angle = remember { Animatable(0f) }
    val spins = p.motion
    LaunchedEffect(spins) {
        // One slow turn of 26 s, played for its first 6 s and eased to a stop.
        if (spins) angle.animateTo(360f * SPIN_MS / 26_000f, tween(SPIN_MS, easing = LinearOutSlowInEasing))
    }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { rotationZ = angle.value }) {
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

const val SPIN_MS = 6_000

/**
 * Single-line text field on a faint pill; the whole pill takes the tap. [secret] is for keys: the keyboard does not
 * learn or correct them, and the text is hidden unless [reveal].
 */
@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    secret: Boolean = false,
    reveal: Boolean = false,
    leading: ImageVector? = null,
    onDone: (() -> Unit)? = null,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(percent = 50)
    androidx.compose.foundation.text.BasicTextField(
        value = value, onValueChange = onChange, singleLine = true,
        textStyle = Type.body.copy(color = p.label),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(p.label),
        visualTransformation = if (secret && !reveal) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            imeAction = if (onDone != null) androidx.compose.ui.text.input.ImeAction.Search else androidx.compose.ui.text.input.ImeAction.Done,
            keyboardType = if (secret) androidx.compose.ui.text.input.KeyboardType.Password else androidx.compose.ui.text.input.KeyboardType.Text,
            autoCorrectEnabled = !secret,
        ),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onAny = { onDone?.invoke() }),
        // Once there is text the screen reader reads it instead.
        modifier = modifier.fillMaxWidth().semantics { if (value.isEmpty()) contentDescription = placeholder },
        decorationBox = { field ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = Dim.touch).clip(shape).background(p.fill).border(1.dp, p.controlEdge, shape)
                    .padding(horizontal = Dim.l),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leading != null) { Icon(leading, null, tint = p.label2, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(Dim.s)) }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(
                        placeholder, Modifier.clearAndSetSemantics {}, style = Type.body, color = p.label3,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    field()
                }
            }
        },
    )
}
