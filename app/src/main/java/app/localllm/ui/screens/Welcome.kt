package app.localllm.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.localllm.LocalBottomBar
import app.localllm.models.*
import app.localllm.ui.components.*
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type

/**
 * First time, no AI on the phone: what this is, one button, and the download as it happens.
 * The AI offered is the one the "Melhor" rule picks for this phone.
 */
@Composable
fun Welcome(models: ModelsViewModel, openModels: () -> Unit) {
    val settings by models.settings.collectAsStateWithLifecycle()
    val spec = remember(settings?.liteMode) { models.recommended }
    val quant = remember(spec, settings?.liteMode) { models.best(spec) ?: spec.quants.minByOrNull { it.sizeBytes } }
    val state by remember(spec.id) { models.state(spec.id) }.collectAsStateWithLifecycle(DownloadState.Idle)
    val context = LocalContext.current
    val start = { quant?.let { models.install(spec, it) }; Unit }
    // The download goes on whatever the answer: without the permission it only loses the "finished" notification.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { start() }
    WelcomeContent(
        name = spec.name, plain = spec.plain, size = quant?.let { Fmt.gb(it.sizeBytes) } ?: "",
        state = state, notice = models.notice.value,
        onDownload = {
            val needsAsk = Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needsAsk) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else start()
        },
        onCancel = { models.cancel(spec.id) },
        onOther = openModels,
    )
    models.confirm.value?.let { pending ->
        AppAlert(
            title = "Baixar com dados móveis?",
            message = "A IA tem ${Fmt.gb(pending.quant.sizeBytes)} e a economia de dados está ligada. Baixar agora gasta dados do seu plano.",
            actions = listOf(
                AlertAction("Usar dados") { models.resolve(useMobileData = true) },
                AlertAction("Esperar Wi-Fi", bold = true) { models.resolve(useMobileData = false) },
            ),
            onDismiss = { models.confirm.value = null },
        )
    }
}

@Composable
internal fun WelcomeContent(
    name: String,
    plain: String,
    size: String,
    state: DownloadState,
    notice: String?,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onOther: () -> Unit,
) {
    val p = LocalPalette.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = Dim.xxl, end = Dim.xxl, top = Dim.xxl, bottom = Dim.xxl + LocalBottomBar.current),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconTile(Icons.Rounded.AutoAwesome, p.label, size = 56)
        Spacer(Modifier.height(Dim.xl))
        Text(
            "Converse com uma IA no seu celular", Modifier.semantics { heading() },
            style = Type.title2, color = p.label, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dim.s))
        Text(
            "Uma IA responde perguntas, escreve textos e ajuda com ideias. " +
                "Depois de baixar, ela funciona sem internet e suas conversas ficam no celular.",
            style = Type.body, color = p.label2, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dim.xl))
        Column(Modifier.fillMaxWidth().glass(p).padding(Dim.l)) {
            Text(name, style = Type.headline, color = p.label)
            if (plain.isNotBlank()) Text(plain, style = Type.subhead, color = p.label2)
        }
        Spacer(Modifier.height(Dim.l))
        if (notice != null) {
            Notice(Icons.Rounded.SdStorage, "Não foi possível começar", notice)
            Spacer(Modifier.height(Dim.l))
        }
        when (state) {
            is DownloadState.Running -> Progress(
                percent = (state.fraction * 100).toInt(), fraction = state.fraction,
                text = progressText((state.fraction * 100).toInt(), state.secondsLeft), onCancel = onCancel,
            )
            DownloadState.Done -> Progress(100, 1f, "Quase pronto", null)
            is DownloadState.Waiting -> Waiting(state.reason, onCancel)
            is DownloadState.Failed -> {
                Notice(Icons.Rounded.ErrorOutline, "Não foi possível baixar", state.message) {
                    TintedButton("Tentar de novo", onDownload, Modifier.padding(top = Dim.s))
                }
                Other(onOther)
            }
            DownloadState.Idle -> {
                FilledButton("Baixar e começar", onDownload, Modifier.fillMaxWidth())
                if (size.isNotBlank()) {
                    Spacer(Modifier.height(Dim.s))
                    Text("Ocupa $size de espaço no celular.", style = Type.footnote, color = p.label2, textAlign = TextAlign.Center)
                }
                Other(onOther)
            }
        }
    }
}

@Composable
private fun Other(onOther: () -> Unit) {
    Spacer(Modifier.height(Dim.xs))
    LinkButton("Escolher outra IA", onOther)
}

@Composable
private fun Progress(percent: Int, fraction: Float, text: String, onCancel: (() -> Unit)?) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Baixando a IA", style = Type.headline, color = p.label)
        Spacer(Modifier.height(Dim.s))
        ProgressBar(fraction, Modifier.semantics { stateDescription = "$percent por cento" })
        Spacer(Modifier.height(Dim.s))
        Text(text, style = Type.subhead, color = p.label2, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Dim.xs))
        KeepGoing()
        if (onCancel != null) {
            Spacer(Modifier.height(Dim.m))
            TintedButton("Cancelar", onCancel, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun Waiting(reason: WaitReason, onCancel: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            if (reason == WaitReason.INTERNET) Icons.Rounded.WifiOff else Icons.Rounded.Wifi, null,
            tint = p.label2, modifier = Modifier.size(28.dp),
        )
        Spacer(Modifier.height(Dim.s))
        Text(
            reason.text(), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = Type.headline, color = p.label, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Dim.xs))
        KeepGoing()
        Spacer(Modifier.height(Dim.m))
        TintedButton("Cancelar", onCancel, Modifier.fillMaxWidth())
    }
}

@Composable
private fun KeepGoing() {
    Text(
        "Pode sair do app: avisamos quando terminar.",
        style = Type.footnote, color = LocalPalette.current.label2, textAlign = TextAlign.Center,
    )
}
