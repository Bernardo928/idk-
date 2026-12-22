package app.localllm.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.chat.ChatViewModel
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type

/** Sheet to pick which AI answers: the ones on the phone, the connected cloud ones, and a way to get more. */
@Composable
internal fun ModelPicker(vm: ChatViewModel, close: () -> Unit, openModels: () -> Unit) {
    val installed by vm.installed.collectAsStateWithLifecycle()
    val clouds by vm.cloudTargets.collectAsStateWithLifecycle()
    val active by vm.activeModel.collectAsStateWithLifecycle()
    val cloud by vm.activeCloud.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val advanced = settings?.advanced == true
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = Dim.m)) {
        SheetHeader("Escolher IA", close)
        if (installed.isNotEmpty()) PickerHeader("No celular")
        installed.forEach { m ->
            val size = Fmt.gb(m.quant.sizeBytes)
            PickerRow(
                m.spec.name, if (m.spec.tagline.isBlank()) size else "${m.spec.tagline} · $size",
                Icons.Rounded.PhoneAndroid, cloud == null && m.id == active?.id,
            ) { vm.selectModel(m.id); close() }
        }
        if (clouds.isNotEmpty()) PickerHeader("Na nuvem")
        clouds.forEach { t ->
            PickerRow(
                t.provider.label, (if (advanced) "${t.model}. " else "") + "As mensagens saem do celular.",
                Icons.Rounded.Cloud, cloud?.key == t.key,
            ) { vm.selectModel(t.key); close() }
        }
        PickerRow("Baixar outra IA", "Veja outras IAs para instalar.", Icons.Rounded.Add, false, bold = true) { close(); openModels() }
    }
}

@Composable
private fun PickerHeader(text: String) {
    Text(
        text, Modifier.semantics { heading() }.padding(start = Dim.xl, top = Dim.l, bottom = Dim.xs),
        style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = LocalPalette.current.label2,
    )
}

@Composable
private fun PickerRow(
    title: String, subtitle: String, icon: ImageVector, selected: Boolean, bold: Boolean = false, onClick: () -> Unit,
) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).springClick(pressedScale = 0.97f, onClick = onClick)
            .semantics(mergeDescendants = true) { role = Role.Button; this.selected = selected }
            .padding(horizontal = Dim.xl, vertical = Dim.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (bold) p.label else p.label2, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Dim.m))
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.body.copy(fontWeight = FontWeight.Medium), color = p.label)
            Text(subtitle, style = Type.footnote, color = p.label2)
        }
        if (selected) Icon(Icons.Rounded.Check, "Em uso", tint = p.label)
    }
}
