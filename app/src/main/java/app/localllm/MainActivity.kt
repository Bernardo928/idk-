package app.localllm

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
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
private enum class Tab(val label: String, val on: ImageVector, val off: ImageVector) {
    CHAT("Chat", Icons.Rounded.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    MODELS("Modelos", Icons.Rounded.AutoAwesome, Icons.Outlined.AutoAwesome),
    BENCH("Bench", Icons.Rounded.Speed, Icons.Outlined.Speed),
    TERMINAL("Terminal", Icons.Rounded.Terminal, Icons.Outlined.Terminal),
    SETTINGS("Ajustes", Icons.Rounded.Settings, Icons.Outlined.Settings),
}

class MainActivity : ComponentActivity() {
    private val chatVm: ChatViewModel by viewModels()
    private val modelsVm: ModelsViewModel by viewModels()
    private val benchVm: BenchViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as LocalLlmApp
        setContent {
            val theme by remember { app.settings.flow.map { it.theme } }
                .collectAsStateWithLifecycle(ThemeMode.DARK)
            val palette = Palettes.of(theme)
            LaunchedEffect(palette) {
                val bar = if (palette.isDark) SystemBarStyle.dark(palette.background.toArgb())
                else SystemBarStyle.light(palette.background.toArgb(), palette.background.toArgb())
                enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.background.toArgb()))
            }
            LocalLlmTheme(palette) { Root(app, chatVm, modelsVm, benchVm) }
        }
    }
}

/** Height the floating bars cover; scrolling screens pad their content by it. */
val LocalBottomBar = compositionLocalOf { 0.dp }
private val TabBarSpace = 80.dp // 64 bar + 2 x 8 margin

/**
 * Liquid glass needs RuntimeShader (Android 13+) and costs one extra draw of the screen per
 * frame, so weak setups keep the plain glass: Lite mode, OLED (low power) and older Android.
 */
@Composable
private fun liquidGlassOn(app: LocalLlmApp): Boolean {
    val p = LocalPalette.current
    val lite by remember { app.settings.flow.map { it.liteMode } }.collectAsStateWithLifecycle(false)
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !lite && !p.reduceMotion && Glass.liquid
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Root(app: LocalLlmApp, chatVm: ChatViewModel, modelsVm: ModelsViewModel, benchVm: BenchViewModel) {
    var tab by rememberSaveable { mutableStateOf(Tab.CHAT) }
    var terminalModel by rememberSaveable { mutableStateOf<String?>(null) }
    val installed by app.models.installed.collectAsStateWithLifecycle()
    val cloud by chatVm.activeCloud.collectAsStateWithLifecycle()
    val active by chatVm.activeModel.collectAsStateWithLifecycle()
    // First launch with nothing installed: open on Models, where the "Instalar?" buttons are.
    LaunchedEffect(Unit) { if (installed.isEmpty()) tab = Tab.MODELS }
    // The app closed abnormally last time: say why, so it can be copied and sent.
    var crash by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val report = withContext(Dispatchers.IO) { CrashReport.takePending(app) } ?: return@LaunchedEffect
        // It died while a model was loaded or answering. Memory kill: switch to lite mode.
        // Native crash (e.g. an instruction this CPU lacks): switch to the safe CPU build.
        val usingModel = "Último:" in report
        val memory = "memória" in report.substringBefore('\n')
        val native = report.startsWith("Crash no código nativo")
        val lite = app.settings.flow.first().liteMode
        var extra = ""
        if (usingModel && memory && !lite) {
            app.settings.setLiteMode(true)
            extra = "\n\nAtivei o Modo leve para evitar outro fechamento. Dá para desligar em Ajustes."
        } else if (native && !CrashReport.safeCpu(app)) {
            CrashReport.setSafeCpu(app, true)
            extra = "\n\nAtivei o modo CPU seguro (instruções básicas de ARM). Pode ficar mais lento."
        }
        crash = report + extra
    }
    val liquid = liquidGlassOn(app)
    val backdrop = rememberLayerBackdrop()
    val sheets = remember { SheetHost() }
    val density = LocalDensity.current
    var dock by remember { mutableStateOf(TabBarSpace) }
    val keyboard = WindowInsets.isImeVisible
    val showComposer = tab == Tab.CHAT && (active != null || cloud != null)

    CompositionLocalProvider(LocalSheets provides sheets) {
        Box(Modifier.fillMaxSize()) {
            // Everything under the bars is recorded into a layer the glass refracts.
            AppBackground(if (liquid) Modifier.layerBackdrop(backdrop) else Modifier) {
                Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                    CompositionLocalProvider(LocalBottomBar provides dock, LocalBackdrop provides null) {
                        TabSwitch(tab) { shown -> when (shown) {
                            Tab.CHAT -> ChatScreen(chatVm, modelsVm, openModels = { tab = Tab.MODELS })
                            Tab.MODELS -> ModelsScreen(
                                modelsVm,
                                openTerminal = { id -> terminalModel = id; tab = Tab.TERMINAL },
                                openChat = { tab = Tab.CHAT },
                            )
                            Tab.BENCH -> BenchScreen(benchVm, openModels = { tab = Tab.MODELS })
                            // The terminal is a fixed layout: it stops above the bar.
                            Tab.TERMINAL -> Box(Modifier.padding(bottom = dock)) { TerminalScreen(app, terminalModel) }
                            Tab.SETTINGS -> SettingsScreen(app, chatVm)
                        } }
                    }
                }
            }
            CompositionLocalProvider(LocalBackdrop provides if (liquid) backdrop else null) {
                Box(Modifier.fillMaxSize().systemBarsPadding().imePadding(), contentAlignment = Alignment.BottomCenter) {
                    Column(Modifier.fillMaxWidth().onSizeChanged { dock = with(density) { it.height.toDp() } }) {
                        if (showComposer) ChatComposer(chatVm)
                        // While typing, the keyboard takes the bar's place.
                        if (!keyboard) TabBar(tab) { tab = it; sheets.close() }
                    }
                }
                SheetLayer(sheets)
            }
            crash?.let { report ->
                AppAlert(
                    title = "O app fechou sozinho",
                    message = report.takeLast(900),
                    actions = listOf(
                        AlertAction("Fechar") { crash = null },
                        AlertAction("Copiar relatório", bold = true) {
                            val cm = app.getSystemService(android.content.ClipboardManager::class.java)
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("LocalLLM crash", report))
                            crash = null
                        },
                    ),
                    onDismiss = { crash = null },
                )
            }
        }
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

/**
 * Floating liquid-glass capsule. The selection pill slides to the tapped tab with a spring
 * that overshoots a little; icons spring back from the press (slingshot).
 */
@Composable
private fun TabBar(selected: Tab, onSelect: (Tab) -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(percent = 50)
    val index = selected.ordinal.toFloat()
    val pos = remember { Animatable(index) }
    LaunchedEffect(index) {
        if (p.reduceMotion || !Motion.enabled) pos.snapTo(index)
        else pos.animateTo(index, spring(dampingRatio = 0.62f, stiffness = 420f))
    }
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(64.dp)
            .liquidGlass(shape).padding(5.dp),
    ) {
        val n = Tab.entries.size
        val cell = maxWidth / n
        val cellPx = with(LocalDensity.current) { cell.toPx() }
        Box(
            Modifier.offset { IntOffset((pos.value * cellPx).toInt(), 0) }.width(cell).fillMaxHeight()
                .clip(shape).background(if (p.isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f)),
        )
        Row(Modifier.fillMaxSize()) {
            Tab.entries.forEach { t ->
                val sel = t == selected
                Column(
                    Modifier.weight(1f).fillMaxHeight()
                        .springClick(pressedScale = 0.8f) { onSelect(t) }
                        .semantics { this.selected = sel; role = Role.Tab },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(if (sel) t.on else t.off, null, tint = if (sel) p.label else p.label2, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.height(2.dp))
                    Text(t.label, style = Type.caption2, color = if (sel) p.label else p.label2, maxLines = 1)
                }
            }
        }
    }
}
