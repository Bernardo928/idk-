package app.localllm.ui.components

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.semantics.isTraversalGroup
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
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import app.localllm.ui.theme.Contrast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.Glass
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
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
    val backdrop = if (glassOn()) LocalBackdrop.current else null
    val tint = when {
        // Sheets hold a lot of text: dark enough to read it over a white button behind.
        p.isDark && strong -> Color.Black.copy(alpha = 0.72f)
        p.isDark -> Color.Black.copy(alpha = 0.38f)
        strong -> Color.White.copy(alpha = 0.86f)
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

/** A tall sheet shrinks when the keyboard opens, instead of pushing its title and search field off the top. */
internal fun sheetMaxHeight(screen: Float, top: Float, bottom: Float, margin: Float) =
    minOf(screen * 0.86f, screen - top - bottom - 2 * margin).coerceAtLeast(1f)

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
                .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = close)
                .semantics { contentDescription = "Fechar a janela" }
        )
        var contentH by remember(s) { mutableIntStateOf(0) }
        with(density) {
            val margin = 10.dp.toPx()
            val bottomInset = WindowInsets.navigationBars.getBottom(density).toFloat() + WindowInsets.ime.getBottom(density)
            val w = constraints.maxWidth - 2 * margin
            val topInset = WindowInsets.statusBars.getTop(density).toFloat()
            val maxH = sheetMaxHeight(constraints.maxHeight.toFloat(), topInset, bottomInset, margin)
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
                    // Taps on the sheet stop here. Not a clickable: that would make the whole sheet one button.
                    .pointerInput(Unit) { detectTapGestures {} }
                    .semantics { isTraversalGroup = true },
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

/**
 * Switch: green track with a check when on, red with a cross when off, so the state is never only a color.
 * The knob is liquid glass: while pressed it swells and turns into a clear lens that bends the colored
 * track under it, then springs to the other side. Plain white knob on Android < 13, in OLED (low power)
 * and while the system battery saver is on.
 *
 * One control for the screen reader: role Switch, name [label], state "ligado" or "desligado".
 */
@Composable
fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit, label: String) {
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(width = 64.dp, height = Dim.touch)
            .toggleable(value = checked, interactionSource = source, indication = null, role = Role.Switch, onValueChange = onChange)
            .semantics {
                contentDescription = label
                stateDescription = if (checked) "ligado" else "desligado"
            },
        contentAlignment = Alignment.Center,
    ) { SwitchVisual(checked, source) }
}

/** The drawing of a switch, with no semantics: the parent makes it a control. */
@Composable
internal fun SwitchVisual(checked: Boolean, source: MutableInteractionSource) {
    val p = LocalPalette.current
    val pressed by source.collectIsPressedAsState()
    val liquid = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && p.motion && glassOn()
    val x by animateFloatAsState(
        if (checked) 1f else 0f, if (p.motion) spring(dampingRatio = 0.55f, stiffness = 500f) else snap(), label = "knob",
    )
    val grow by animateFloatAsState(
        if (pressed && p.motion) 1f else 0f, if (p.motion) spring(dampingRatio = 0.6f, stiffness = 700f) else snap(), label = "grow",
    )
    val track by animateColorAsState(if (checked) p.green else p.red, if (p.motion) tween(180) else snap(), label = "track")
    val trackBackdrop = rememberLayerBackdrop()

    Box(Modifier.size(width = 52.dp, height = 32.dp)) {
        // Track, recorded so the knob can refract it. The check or cross sits in the half the knob leaves free.
        Box(
            Modifier.matchParentSize().then(if (liquid) Modifier.layerBackdrop(trackBackdrop) else Modifier)
                .clip(CircleShape).background(track)
                .drawBehind {
                    val glyph = Contrast.readable(track)
                    val stroke = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val r = 4.dp.toPx()
                    val cy = size.height / 2f
                    if (checked) {
                        val cx = 11.dp.toPx()
                        drawPath(Path().apply {
                            moveTo(cx - r, cy + 0.5.dp.toPx()); lineTo(cx - r * 0.3f, cy + r * 0.8f); lineTo(cx + r * 1.1f, cy - r * 0.8f)
                        }, glyph, style = stroke)
                    } else {
                        val cx = size.width - 11.dp.toPx()
                        drawPath(Path().apply {
                            moveTo(cx - r * 0.85f, cy - r * 0.85f); lineTo(cx + r * 0.85f, cy + r * 0.85f)
                            moveTo(cx + r * 0.85f, cy - r * 0.85f); lineTo(cx - r * 0.85f, cy + r * 0.85f)
                        }, glyph, style = stroke)
                    }
                }
        )
        val knobW = 28.dp + 10.dp * grow
        val knobH = 28.dp + 4.dp * grow
        val travel = 52.dp - 28.dp - 4.dp
        Box(
            Modifier
                .offset(x = 2.dp + travel * x - 5.dp * grow, y = 2.dp - 2.dp * grow)
                .size(knobW, knobH)
                .shadow(if (grow > 0.5f) 6.dp else 2.dp, CircleShape)
                .then(
                    if (liquid) Modifier.drawBackdrop(
                        backdrop = trackBackdrop,
                        shape = { CircleShape },
                        effects = { lens(refractionHeight = 8.dp.toPx(), refractionAmount = 14.dp.toPx(), depthEffect = true) },
                        onDrawSurface = { drawRect(Color.White.copy(alpha = 1f - 0.8f * grow)) },
                    )
                    else Modifier.clip(CircleShape).background(Color.White)
                ),
        )
    }
}

/**
 * Whether liquid glass may be drawn: not when a test turns it off ([Glass.liquid]) and not while the
 * system battery saver is on. Callers add their own conditions (old Android, OLED, light mode).
 */
@Composable
fun glassOn(): Boolean = Glass.liquid && !powerSaveOn()

/** True while the system battery saver is on. Follows changes while composed. */
@Composable
fun powerSaveOn(): Boolean {
    val context = LocalContext.current
    val pm = remember(context) { context.getSystemService(PowerManager::class.java) }
    var on by remember(pm) { mutableStateOf(pm?.isPowerSaveMode == true) }
    DisposableEffect(context, pm) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) { on = pm?.isPowerSaveMode == true }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        on = pm?.isPowerSaveMode == true // it may have changed before the receiver existed
        onDispose { context.unregisterReceiver(receiver) }
    }
    return on
}
