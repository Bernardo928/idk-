package app.localllm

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

@Composable
private fun Root(app: LocalLlmApp, chatVm: ChatViewModel, modelsVm: ModelsViewModel) {
    val p = LocalPalette.current
    var tab by rememberSaveable { mutableStateOf(Tab.CHAT) }
    var terminalModel by rememberSaveable { mutableStateOf<String?>(null) }
    val installed by app.models.installed.collectAsStateWithLifecycle()
    // First launch with nothing installed: open on Models, where the "Instalar?" buttons are.
    LaunchedEffect(Unit) { if (installed.isEmpty()) tab = Tab.MODELS }

    Column(Modifier.fillMaxSize().background(p.background).systemBarsPadding().imePadding()) {
        Box(Modifier.weight(1f)) {
            when (tab) {
                Tab.CHAT -> ChatScreen(chatVm, openModels = { tab = Tab.MODELS })
                Tab.MODELS -> ModelsScreen(
                    modelsVm,
                    openTerminal = { id -> terminalModel = id; tab = Tab.TERMINAL },
                    openChat = { tab = Tab.CHAT },
                )
                Tab.TERMINAL -> TerminalScreen(app, terminalModel)
                Tab.SETTINGS -> SettingsScreen(app)
            }
        }
        TabBar(tab) { tab = it }
    }
}

/** Floating capsule tab bar; the selected tab sits on a pill. Solid fill: no blur cost on weak phones. */
@Composable
private fun TabBar(selected: Tab, onSelect: (Tab) -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(percent = 50)
    Box(Modifier.fillMaxWidth().background(p.background).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().height(62.dp).clip(shape).background(p.tabBar)
                .border(0.5.dp, p.separator, shape).padding(4.dp),
        ) {
            Tab.entries.forEach { t ->
                val sel = t == selected
                Column(
                    Modifier.weight(1f).fillMaxHeight().clip(shape)
                        .background(if (sel) p.fill else Color.Transparent)
                        .clickable(role = Role.Tab) { onSelect(t) }
                        .semantics { this.selected = sel },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(if (sel) t.on else t.off, null, tint = if (sel) p.accentText else p.label2, modifier = Modifier.size(24.dp))
                    Text(t.label, style = Type.caption2, color = if (sel) p.accentText else p.label2)
                }
            }
        }
    }
}
