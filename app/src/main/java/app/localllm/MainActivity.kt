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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.chat.ChatViewModel
import app.localllm.models.ModelsViewModel
import app.localllm.settings.ThemeMode
import app.localllm.ui.components.AppBackground
import app.localllm.ui.theme.Glass
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import app.localllm.ui.screens.ChatScreen
import app.localllm.ui.screens.ModelsScreen
import app.localllm.ui.screens.SettingsScreen
import app.localllm.ui.screens.TerminalScreen
import app.localllm.ui.theme.LocalLlmTheme
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Palettes
import app.localllm.ui.theme.Type
import kotlinx.coroutines.flow.map

// Filled glyph when selected, outlined otherwise (tab-bars.md: prefer filled symbols).
private enum class Tab(val label: String, val on: ImageVector, val off: ImageVector) {
    CHAT("Chat", Icons.Rounded.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    MODELS("Modelos", Icons.Rounded.AutoAwesome, Icons.Outlined.AutoAwesome),
    TERMINAL("Terminal", Icons.Rounded.Terminal, Icons.Outlined.Terminal),
    SETTINGS("Ajustes", Icons.Rounded.Settings, Icons.Outlined.Settings),
}

class MainActivity : ComponentActivity() {
    private val chatVm: ChatViewModel by viewModels()
    private val modelsVm: ModelsViewModel by viewModels()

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
            LocalLlmTheme(palette) { Root(app, chatVm, modelsVm) }
        }
    }
}

/** Height the floating tab bar covers; scrolling screens pad their content by it. */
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

@Composable
private fun Root(app: LocalLlmApp, chatVm: ChatViewModel, modelsVm: ModelsViewModel) {
    var tab by rememberSaveable { mutableStateOf(Tab.CHAT) }
    var terminalModel by rememberSaveable { mutableStateOf<String?>(null) }
    val installed by app.models.installed.collectAsStateWithLifecycle()
    // First launch with nothing installed: open on Models, where the "Instalar?" buttons are.
    LaunchedEffect(Unit) { if (installed.isEmpty()) tab = Tab.MODELS }
    val liquid = liquidGlassOn(app)
    val backdrop = rememberLayerBackdrop()

    Box(Modifier.fillMaxSize()) {
        // Everything under the bar is recorded into a layer the bar refracts.
        AppBackground(if (liquid) Modifier.layerBackdrop(backdrop) else Modifier) {
            Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                CompositionLocalProvider(LocalBottomBar provides TabBarSpace) {
                    // Lists scroll under the bar; fixed layouts stop above it.
                    val fixed = Modifier.padding(bottom = TabBarSpace)
                    when (tab) {
                        Tab.CHAT -> Box(fixed) { ChatScreen(chatVm, openModels = { tab = Tab.MODELS }) }
                        Tab.MODELS -> ModelsScreen(
                            modelsVm,
                            openTerminal = { id -> terminalModel = id; tab = Tab.TERMINAL },
                            openChat = { tab = Tab.CHAT },
                        )
                        Tab.TERMINAL -> Box(fixed) { TerminalScreen(app, terminalModel) }
                        Tab.SETTINGS -> SettingsScreen(app)
                    }
                }
            }
        }
        Box(Modifier.fillMaxSize().systemBarsPadding().imePadding(), contentAlignment = Alignment.BottomCenter) {
            TabBar(tab, if (liquid) backdrop else null) { tab = it }
        }
    }
}

/**
 * Floating capsule. With [backdrop] it is liquid glass: the content behind is bent at the
 * edges (lens), blurred and saturated, with a specular rim. Without it, the plain glass.
 */
@Composable
private fun TabBar(selected: Tab, backdrop: LayerBackdrop?, onSelect: (Tab) -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(percent = 50)
    val tint = if (p.isDark) Color.Black.copy(alpha = 0.38f) else Color.White.copy(alpha = 0.6f)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(64.dp)
            .then(
                if (backdrop != null) Modifier.drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        vibrancy()
                        blur(8.dp.toPx())
                        lens(refractionHeight = 18.dp.toPx(), refractionAmount = 36.dp.toPx(), depthEffect = true)
                    },
                    onDrawSurface = { drawRect(tint) },
                )
                else Modifier.clip(shape).background(p.tabBar)
                    .border(1.dp, Brush.verticalGradient(listOf(p.borderTop, p.borderSide, p.borderBottom)), shape)
            )
            .padding(5.dp),
    ) {
        Tab.entries.forEach { t ->
            val sel = t == selected
            Column(
                Modifier.weight(1f).fillMaxHeight().clip(shape)
                    .then(if (sel) Modifier.background(if (p.isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.07f)) else Modifier)
                    .clickable(role = Role.Tab) { onSelect(t) }
                    .semantics { this.selected = sel },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(if (sel) t.on else t.off, null, tint = if (sel) p.accent else p.label2, modifier = Modifier.size(22.dp))
                Spacer(Modifier.height(2.dp))
                Text(t.label, style = Type.caption2, color = if (sel) p.label else p.label2)
            }
        }
    }
}
