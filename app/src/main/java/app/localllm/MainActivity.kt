package app.localllm

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import app.localllm.ui.components.RowSeparator
import app.localllm.ui.screens.ChatScreen
import app.localllm.ui.screens.ModelsScreen
import app.localllm.ui.screens.SettingsScreen
import app.localllm.ui.screens.TerminalScreen
import app.localllm.ui.theme.LocalLlmTheme
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Palettes
import app.localllm.ui.theme.Type
import kotlinx.coroutines.flow.map

private enum class Tab(val label: String, val icon: ImageVector) {
    CHAT("Chat", Icons.Rounded.ChatBubble),
    MODELS("Modelos", Icons.Rounded.Memory),
    TERMINAL("Terminal", Icons.Rounded.Terminal),
    SETTINGS("Ajustes", Icons.Rounded.Settings),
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
        RowSeparator(inset = false)
        Row(Modifier.fillMaxWidth().background(p.tabBar).padding(top = 6.dp, bottom = 4.dp)) {
            Tab.entries.forEach { t ->
                val sel = t == tab
                Column(
                    Modifier.weight(1f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null, role = Role.Tab,
                        ) { tab = t }
                        .semantics { selected = sel }
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(t.icon, contentDescription = null, tint = if (sel) p.accent else p.label2, modifier = Modifier.size(26.dp))
                    Text(t.label, style = Type.caption2, color = if (sel) p.accent else p.label2)
                }
            }
        }
    }
}
