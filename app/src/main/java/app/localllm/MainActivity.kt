package app.localllm

import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.contentDescription
import app.localllm.ui.theme.Dim
import kotlin.math.roundToInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.bench.BenchViewModel
import app.localllm.chat.ChatViewModel
import app.localllm.models.ModelsViewModel
import app.localllm.settings.ThemeMode
import app.localllm.ui.components.AppBackground
import app.localllm.ui.theme.Glass
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import app.localllm.ui.theme.Motion
import app.localllm.ui.components.*
import app.localllm.ui.screens.BenchScreen
import app.localllm.ui.screens.ChatComposer
import app.localllm.ui.screens.ChatScreen
import app.localllm.ui.screens.ModelsScreen
import app.localllm.ui.screens.SettingsScreen
import app.localllm.ui.screens.TerminalScreen
import app.localllm.ui.theme.LocalLlmTheme
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Palettes
import app.localllm.ui.theme.Type
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Filled glyph when selected, outlined otherwise (tab-bars.md: prefer filled symbols).
internal enum class Tab(val label: String, val on: ImageVector, val off: ImageVector, val advancedOnly: Boolean = false) {
    CHAT("Chat", Icons.Rounded.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    MODELS("IAs", Icons.Rounded.AutoAwesome, Icons.Outlined.AutoAwesome),
    BENCH("Velocidade", Icons.Rounded.Speed, Icons.Outlined.Speed, advancedOnly = true),
    TERMINAL("Terminal", Icons.Rounded.Terminal, Icons.Outlined.Terminal, advancedOnly = true),
    SETTINGS("Ajustes", Icons.Rounded.Settings, Icons.Outlined.Settings),
}

class MainActivity : ComponentActivity() {
    private val chatVm: ChatViewModel by viewModels()
    private val modelsVm: ModelsViewModel by viewModels()
    private val benchVm: BenchViewModel by viewModels()
    private var barsTheme: ThemeMode? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as LocalLlmApp
        // DataStore answers after the first frame. The last theme is kept here so the window, the system bars and
        // the first frame already match it (no black or white flash).
        val ui = getSharedPreferences("ui", MODE_PRIVATE)
        val first = ui.getString("theme", null)?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.DARK
        applyBars(first)
        if (savedInstanceState == null) takeText(intent)
        setContent {
            val theme by remember { app.settings.flow.map { it.theme } }.collectAsStateWithLifecycle(first)
            LaunchedEffect(theme) {
                applyBars(theme)
                if (ui.getString("theme", null) != theme.name) ui.edit().putString("theme", theme.name).apply()
            }
            LocalLlmTheme(Palettes.of(theme)) { Root(app, chatVm, modelsVm, benchVm) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeText(intent)
    }

    private fun takeText(intent: Intent) {
        val text = sharedText(intent) ?: return
        if (text.length > SHARED_MAX) Toast.makeText(this, "Texto muito longo. Só o começo foi usado.", Toast.LENGTH_LONG).show()
        chatVm.receive(text.take(SHARED_MAX))
    }

    /** Window color and status bar icons for [theme]: light icons on the three dark themes, dark icons on Claro. */
    private fun applyBars(theme: ThemeMode) {
        if (theme == barsTheme) return
        barsTheme = theme
        val p = Palettes.of(theme)
        val bg = p.background.toArgb()
        val bar = if (p.isDark) SystemBarStyle.dark(bg) else SystemBarStyle.light(bg, bg)
        enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
        window.setBackgroundDrawable(ColorDrawable(bg))
        // The system draws the opening screen before the app runs: tell it which one matches, for the next time.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) splashScreen.setSplashScreenTheme(
            when (theme) {
                ThemeMode.LIGHT -> R.style.Theme_LocalLLM_StartLight
                ThemeMode.GRAY -> R.style.Theme_LocalLLM_StartGray
                ThemeMode.DARK, ThemeMode.OLED -> R.style.Theme_LocalLLM
            }
        )
    }
}

/** More than any AI on a phone reads at once, and little enough for the text field to stay smooth. */
internal const val SHARED_MAX = 20_000

/** Text another app sent (Compartilhar, or a selection), or null. Not again when reopened from the recent apps. */
internal fun sharedText(intent: Intent): String? {
    if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    val key = when (intent.action) {
        Intent.ACTION_SEND -> Intent.EXTRA_TEXT
        Intent.ACTION_PROCESS_TEXT -> Intent.EXTRA_PROCESS_TEXT
        else -> return null
    }
    // Written by another app: anything may be in there.
    return runCatching { intent.getCharSequenceExtra(key)?.toString()?.trim() }.getOrNull()?.ifEmpty { null }
}

/** Height the floating bars cover; scrolling screens pad their content by it. */
val LocalBottomBar = compositionLocalOf { 0.dp }
private val TabBarSpace = 80.dp // 64 bar + 2 x 8 margin

/**
 * Liquid glass needs RuntimeShader (Android 13+) and costs one extra draw of the screen per frame, so weak setups
 * keep the plain glass: Lite mode, OLED (low power), the system battery saver and older Android.
 */
@Composable
internal fun liquidGlassOn(lite: Boolean): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !lite && !LocalPalette.current.reduceMotion && glassOn()

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Root(app: LocalLlmApp, chatVm: ChatViewModel, modelsVm: ModelsViewModel, benchVm: BenchViewModel) {
    var tab by rememberSaveable { mutableStateOf(Tab.CHAT) }
    var terminalModel by rememberSaveable { mutableStateOf<String?>(null) }
    // null until the settings are read: a saved tab is not thrown away before we know the answer.
    val advanced by remember { app.settings.flow.map { it.advanced } }.collectAsStateWithLifecycle(initialValue = null as Boolean?)
    val lite by remember { app.settings.flow.map { it.liteMode } }.collectAsStateWithLifecycle(false)
    val cloud by chatVm.activeCloud.collectAsStateWithLifecycle()
    val active by chatVm.activeModel.collectAsStateWithLifecycle()
    val tabs = remember(advanced) { Tab.entries.filter { advanced == true || !it.advancedOnly } }
    LaunchedEffect(tabs, advanced) { if (advanced != null && tab !in tabs) tab = Tab.CHAT }

    // The app closed abnormally last time: say what happened inside the chat, never as an alert at launch.
    var crashMessage by rememberSaveable { mutableStateOf("") }
    var crashReport by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val notice = withContext(Dispatchers.IO) {
            val report = CrashReport.takePending(app) ?: return@withContext null
            CrashReport.explain(report, app.settings.flow.first().liteMode, CrashReport.safeCpu(app))
        } ?: return@LaunchedEffect
        when (notice.fix) {
            CrashReport.Fix.LITE_MODE -> app.settings.setLiteMode(true)
            CrashReport.Fix.SAFE_CPU -> CrashReport.setSafeCpu(app, true)
            CrashReport.Fix.NONE -> Unit
        }
        crashReport = notice.report
        crashMessage = notice.message
    }
    val liquid = liquidGlassOn(lite)
    val backdrop = rememberLayerBackdrop()
    val sheets = remember { SheetHost() }
    val saved = rememberSaveableStateHolder()
    val density = LocalDensity.current
    var dock by remember { mutableStateOf(TabBarSpace) }
    val keyboard = WindowInsets.isImeVisible
    val showComposer = tab == Tab.CHAT && (active != null || cloud != null)

    val arrivals by chatVm.arrivals
    LaunchedEffect(arrivals) { if (arrivals > 0) { tab = Tab.CHAT; sheets.close() } }

    BackToChat(tab, sheets) { tab = Tab.CHAT }
    CompositionLocalProvider(LocalSheets provides sheets) {
        Box(Modifier.fillMaxSize()) {
            // Everything under the bars is recorded into a layer the glass refracts.
            AppBackground(if (liquid) Modifier.layerBackdrop(backdrop) else Modifier) {
                Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                    CompositionLocalProvider(LocalBottomBar provides dock, LocalBackdrop provides null) {
                        // Each tab keeps its scroll and what was typed while it is away; only the visible one is composed.
                        TabSwitch(tab) { shown -> saved.SaveableStateProvider(shown.name) { when (shown) {
                            Tab.CHAT -> Column(Modifier.fillMaxSize()) {
                                if (crashMessage.isNotEmpty()) CrashCard(crashMessage, crashReport) { crashMessage = "" }
                                Box(Modifier.weight(1f)) { ChatScreen(chatVm, modelsVm, openModels = { tab = Tab.MODELS }) }
                            }
                            Tab.MODELS -> ModelsScreen(
                                modelsVm,
                                openTerminal = { id -> terminalModel = id; tab = Tab.TERMINAL },
                                openChat = { tab = Tab.CHAT },
                            )
                            Tab.BENCH -> BenchScreen(benchVm, openModels = { tab = Tab.MODELS })
                            // The terminal is a fixed layout: it stops above the bar.
                            Tab.TERMINAL -> Box(Modifier.padding(bottom = dock)) { TerminalScreen(app, terminalModel) }
                            Tab.SETTINGS -> SettingsScreen(app, chatVm)
                        } } }
                    }
                }
            }
            CompositionLocalProvider(LocalBackdrop provides if (liquid) backdrop else null) {
                Box(Modifier.fillMaxSize().systemBarsPadding().imePadding(), contentAlignment = Alignment.BottomCenter) {
                    Column(Modifier.fillMaxWidth().onSizeChanged { dock = with(density) { it.height.toDp() } }) {
                        if (showComposer) ChatComposer(chatVm)
                        // While typing, the keyboard takes the bar's place.
                        if (!keyboard) TabBar(tabs, tab) { tab = it; sheets.close() }
                    }
                }
                SheetLayer(sheets)
            }
        }
    }
}

/** Back on any tab but Chat goes to Chat; on Chat the app closes. An open sheet takes the press first. */
@Composable
private fun BackToChat(tab: Tab, sheets: SheetHost, toChat: () -> Unit) {
    BackHandler(enabled = tab != Tab.CHAT && sheets.current == null, onBack = toChat)
}

/**
 * The card for an unexpected closing: what happened, what the app already did, what the person can do.
 * It sits above the chat, keeps to 45% of the height (it scrolls past that) and goes away with "Fechar".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CrashCard(message: String, report: String, onDismiss: () -> Unit) {
    val sheets = LocalSheets.current
    val context = LocalContext.current
    val anchor = rememberAnchor()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Box(Modifier.heightIn(max = maxHeight * 0.45f).verticalScroll(rememberScrollState())) {
            Notice(
                Icons.Outlined.ErrorOutline, "O app fechou sozinho", message,
                Modifier.padding(horizontal = Dim.l, vertical = Dim.s).testTag("crash-card"),
            ) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(Dim.s)) {
                    LinkButton("Ver detalhes", {
                        sheets.open(anchor.rect) { close ->
                            CrashDetails(report, close) {
                                val cm = context.getSystemService(ClipboardManager::class.java)
                                cm.setPrimaryClip(ClipData.newPlainText("Relatório do app", report))
                            }
                        }
                    }, Modifier.anchor(anchor))
                    LinkButton("Fechar", onDismiss)
                }
            }
        }
    }
}

/** The technical report, whole and scrollable, with a button that copies it. */
@Composable
internal fun CrashDetails(report: String, onClose: () -> Unit, onCopy: () -> Unit) {
    val p = LocalPalette.current
    var copied by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Dim.radiusS)
    Column(Modifier.fillMaxWidth().padding(bottom = Dim.l)) {
        SheetHeader("Detalhes técnicos", onClose)
        Text(
            "Este texto é para quem cuida do app. Copie e envie se o problema continuar.",
            Modifier.padding(horizontal = Dim.xl, vertical = Dim.s), style = Type.subhead, color = p.label2,
        )
        Box(
            Modifier.weight(1f, fill = false).padding(horizontal = Dim.l).clip(shape).background(p.fill)
                .verticalScroll(rememberScrollState()).padding(Dim.m),
        ) { Text(report, style = Type.mono, color = p.label) }
        FilledButton(
            if (copied) "Copiado" else "Copiar relatório", { onCopy(); copied = true },
            Modifier.padding(horizontal = Dim.l, vertical = Dim.m).fillMaxWidth(),
        )
    }
}

/**
 * Tab change: the new screen slides in from the side of the tapped tab and fades over the
 * old one, with a slight zoom. Instant in OLED / reduced motion.
 */
@Composable
private fun TabSwitch(tab: Tab, content: @Composable (Tab) -> Unit) {
    val p = LocalPalette.current
    val animate = !p.reduceMotion && Motion.enabled
    AnimatedContent(
        targetState = tab,
        transitionSpec = {
            if (!animate) EnterTransition.None togetherWith ExitTransition.None
            else {
                val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                val enter = slideInHorizontally(spring(dampingRatio = 0.85f, stiffness = 380f)) { w -> dir * w / 6 } +
                    fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.97f)
                val exit = slideOutHorizontally(tween(220)) { w -> -dir * w / 10 } + fadeOut(tween(160))
                (enter togetherWith exit).using(SizeTransform(clip = false))
            }
        },
        label = "tab",
    ) { t -> Box(Modifier.fillMaxSize()) { content(t) } }
}

private val PillId = Any()

/**
 * Floating liquid-glass capsule. Each tab owns a share of the width that grows from 0 to 1 when the tab appears (and
 * back), so the bar opens room smoothly when Modo avançado changes the tab count. The selection pill follows the shares,
 * with a spring that overshoots a little, and always ends exactly over the selected tab.
 *
 * Names that do not fit the width of a tab (five tabs on a small screen, or a big system font) are dropped for all
 * tabs at once; every tab then keeps its name for the screen reader, and the filled icon and the pill still show
 * which one is open. A name is never cut.
 */
@Composable
internal fun TabBar(tabs: List<Tab>, selected: Tab, onSelect: (Tab) -> Unit) {
    val p = LocalPalette.current
    val motion = !p.reduceMotion && Motion.enabled
    val shape = RoundedCornerShape(percent = 50)
    val current by rememberUpdatedState(tabs)
    val share = Tab.entries.map { t ->
        animateFloatAsState(if (t in tabs) 1f else 0f, if (motion) tween(280) else snap(), label = "share")
    }
    // Tabs that are going away stay composed until their share reaches 0.
    val shown by remember {
        derivedStateOf(structuralEqualityPolicy()) { Tab.entries.filter { it in current || share[it.ordinal].value > 0.001f } }
    }
    val pos = remember { Animatable(selected.ordinal.toFloat()) }
    LaunchedEffect(selected) {
        val to = selected.ordinal.toFloat()
        if (motion) pos.animateTo(to, spring(dampingRatio = 0.62f, stiffness = 420f)) else pos.snapTo(to)
    }
    val pillColor = if (p.isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f)
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(64.dp)
            .liquidGlass(shape).padding(5.dp),
    ) {
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val cell = constraints.maxWidth / tabs.size
        // Five names do not fit a small phone at the usual size, but do at one size less (what a tab bar on iOS uses).
        val nameStyle = remember(tabs, cell, density) {
            listOf(Type.caption2, Type.caption2.copy(fontSize = 10.sp)).firstOrNull { st ->
                tabs.all { measurer.measure(it.label, st, softWrap = false, maxLines = 1).size.width <= cell - with(density) { 8.dp.toPx() } }
            }
        }
        Layout(
            content = {
                Box(Modifier.layoutId(PillId).testTag("tab-pill").clip(shape).background(pillColor))
                shown.forEach { t ->
                    key(t) { TabCell(t, t == selected, nameStyle, t in tabs, { share[t.ordinal].value }) { onSelect(t) } }
                }
            },
            modifier = Modifier.fillMaxSize().selectableGroup(),
        ) { measurables, c ->
            val w = c.maxWidth
            val shares = FloatArray(Tab.entries.size) { share[it].value.coerceAtLeast(0f) }
            val total = shares.sum().coerceAtLeast(0.001f)
            // x of the left edge of the tab at (fractional) index t.
            fun edge(t: Float): Int {
                val i = t.toInt().coerceIn(0, shares.size)
                var x = 0f
                for (k in 0 until i) x += shares[k]
                if (i < shares.size) x += (t - i) * shares[i]
                return (x / total * w).roundToInt()
            }
            val at = pos.value.coerceIn(0f, Tab.entries.size - 1f)
            val placed = measurables.map { m ->
                val (l, r) = if (m.layoutId === PillId) edge(at) to edge(at + 1f)
                else (m.layoutId as Tab).let { edge(it.ordinal.toFloat()) to edge(it.ordinal + 1f) }
                m.measure(Constraints.fixed((r - l).coerceAtLeast(0), c.maxHeight)) to l
            }
            layout(w, c.maxHeight) { placed.forEach { (pl, x) -> pl.place(x, 0) } }
        }
    }
}

@Composable
private fun TabCell(t: Tab, selected: Boolean, name: TextStyle?, enabled: Boolean, alpha: () -> Float, onClick: () -> Unit) {
    val p = LocalPalette.current
    val color = if (selected) p.label else p.label2
    Column(
        Modifier.layoutId(t)
            .graphicsLayer { this.alpha = alpha().coerceIn(0f, 1f) }
            .springClick(enabled = enabled, pressedScale = 0.8f, onClick = onClick)
            .semantics(mergeDescendants = true) {
                this.selected = selected
                role = Role.Tab
                if (name == null) contentDescription = t.label
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(if (selected) t.on else t.off, null, tint = color, modifier = Modifier.size(24.dp))
        if (name != null) {
            Spacer(Modifier.height(2.dp))
            Text(t.label, style = name, color = color, maxLines = 1)
        }
    }
}
