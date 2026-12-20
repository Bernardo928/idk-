package app.localllm.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Motion
import app.localllm.ui.theme.Palette
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The screen content recorded for liquid glass, or null when glass is off (old Android, OLED, Lite). */
val LocalBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

private val Palette.motion get() = !reduceMotion && Motion.enabled

/**
 * Liquid glass: what is behind is bent at the edges (lens), blurred and saturated, under a
 * specular rim. Only for elements drawn *above* the recorded screen (bars, sheets). Without a
 * backdrop it falls back to a flat translucent panel, which costs nothing.
 */
fun Modifier.liquidGlass(shape: Shape, strong: Boolean = false): Modifier = composed {
    val p = LocalPalette.current
    val backdrop = LocalBackdrop.current
    val tint = when {
        p.isDark && strong -> Color.Black.copy(alpha = 0.55f)
        p.isDark -> Color.Black.copy(alpha = 0.38f)
        strong -> Color.White.copy(alpha = 0.78f)
        else -> Color.White.copy(alpha = 0.6f)
    }
    if (backdrop != null) {
        Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur((if (strong) 16 else 8).dp.toPx())
                lens(refractionHeight = 18.dp.toPx(), refractionAmount = 36.dp.toPx(), depthEffect = true)
            },
            onDrawSurface = { drawRect(tint) },
        )
    } else {
        Modifier.clip(shape).background(if (strong) p.cellSolid else p.tabBar)
            .border(1.dp, Brush.verticalGradient(listOf(p.borderTop, p.borderSide, p.borderBottom)), shape)
    }
}

/**
 * "Slingshot" press: the control is pulled in while held and springs back past its size
 * when released, like a band let go. Off in OLED (low power) and when motion is reduced.
 */
fun Modifier.slingshot(source: MutableInteractionSource, pressedScale: Float = 0.9f): Modifier = composed {
    val p = LocalPalette.current
    if (!p.motion) return@composed this
    val scale = remember { Animatable(1f) }
    LaunchedEffect(source) {
        source.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> launch { scale.animateTo(pressedScale, spring(stiffness = 1600f)) }
                is PressInteraction.Release, is PressInteraction.Cancel -> launch {
                    scale.animateTo(1f, spring(dampingRatio = 0.32f, stiffness = 520f))
                }
            }
        }
    }
    graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

/** Clickable with the slingshot press and no ripple. */
fun Modifier.springClick(enabled: Boolean = true, pressedScale: Float = 0.9f, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    slingshot(source, pressedScale).clickable(source, indication = null, enabled = enabled, onClick = onClick)
}

// --- Sheets that grow out of the button that opened them ---

class SheetRequest(val from: Rect, val content: @Composable (close: () -> Unit) -> Unit)

class SheetHost {
    var current by mutableStateOf<SheetRequest?>(null)
        private set
    fun open(from: Rect, content: @Composable (close: () -> Unit) -> Unit) { current = SheetRequest(from, content) }
    fun close() { current = null }
}

val LocalSheets = staticCompositionLocalOf { SheetHost() }

/** Remembers where this element is on screen, so a sheet can start from it. */
class Anchor { var rect by mutableStateOf(Rect.Zero) }

@Composable
fun rememberAnchor() = remember { Anchor() }

fun Modifier.anchor(a: Anchor) = onGloballyPositioned { a.rect = it.boundsInRoot() }

/**
 * Draws the open sheet: it starts with the bounds and roundness of the button, then
 * springs into a glass card near the bottom. Closing plays it in reverse.
 */
@Composable
fun SheetLayer(host: SheetHost) {
    val req = host.current
    var shown by remember { mutableStateOf<SheetRequest?>(null) }
    val progress = remember { Animatable(0f) }
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(req) {
        if (req != null) {
            shown = req
            progress.snapTo(0f)
            if (p.motion) progress.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow))
            else progress.snapTo(1f)
        } else if (shown != null) {
            if (p.motion) progress.animateTo(0f, spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium))
            shown = null
        }
    }
    val s = shown ?: return
    val close: () -> Unit = { host.close() }
    BackHandler(enabled = req != null) { close() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val f = progress.value
        // Scrim: tap outside to close.
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { alpha = f.coerceIn(0f, 1f) }
                .background(Color.Black.copy(alpha = if (p.isDark) 0.5f else 0.25f))
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = close)
        )
        var contentH by remember(s) { mutableIntStateOf(0) }
        with(density) {
            val margin = 10.dp.toPx()
            val bottomInset = WindowInsets.navigationBars.getBottom(density).toFloat() + WindowInsets.ime.getBottom(density)
            val w = constraints.maxWidth - 2 * margin
            val maxH = constraints.maxHeight * 0.86f
            val h = contentH.toFloat().coerceIn(1f, maxH)
            val target = Rect(margin, constraints.maxHeight - bottomInset - margin - h, margin + w, constraints.maxHeight - bottomInset - margin)
            val from = if (s.from == Rect.Zero) target.copy(top = target.bottom) else s.from
            val t = f.coerceIn(0f, 1.05f)
            val left = lerp(from.left, target.left, t)
            val top = lerp(from.top, target.top, t)
            val right = lerp(from.right, target.right, t)
            val bottom = lerp(from.bottom, target.bottom, t)
            val radius = lerp(from.height / 2f, 30.dp.toPx(), f.coerceIn(0f, 1f)).toDp()
            val shape = RoundedCornerShape(radius)
            Box(
                Modifier
                    .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                    .size((right - left).coerceAtLeast(1f).toDp(), (bottom - top).coerceAtLeast(1f).toDp())
                    .liquidGlass(shape, strong = true)
                    .clip(shape)
                    .clickable(remember { MutableInteractionSource() }, indication = null) {},
            ) {
                // Content is laid out at full size and fades in as the glass opens.
                Box(
                    Modifier
                        .requiredWidth(w.toDp())
                        .wrapContentHeight(Alignment.Top, unbounded = true)
                        .heightIn(max = maxH.toDp())
                        .align(Alignment.TopCenter)
                        .onSizeChanged { contentH = it.height }
                        .graphicsLayer { alpha = ((f - 0.35f) / 0.65f).coerceIn(0f, 1f) },
                ) { s.content(close) }
            }
        }
    }
}
