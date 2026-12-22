package app.localllm.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import app.localllm.CrashReport
import app.localllm.LocalLlmApp
import app.localllm.settings.AppSettings
import app.localllm.ui.components.Expandable
import app.localllm.ui.components.Grouped
import app.localllm.ui.components.LinkButton
import app.localllm.ui.components.RowSeparator
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Type
import java.io.File

/** Question and answer, one to three sentences each. The last one also carries a button to copy the report. */
private class Faq(val question: String, val answer: String, val withReport: Boolean = false)

private val faqs = listOf(
    Faq(
        "O que é uma IA?",
        "É um programa que responde em texto ao que você escreve, como numa conversa. Neste app ela pode rodar no seu celular ou na nuvem.",
    ),
    Faq(
        "Ela pode errar?",
        "Pode. A IA às vezes diz coisas erradas com muita segurança. Confira o que for importante.",
    ),
    Faq(
        "Precisa de internet?",
        "Só para baixar uma IA ou para usar uma da nuvem. Depois de instalada, a IA do celular responde sem internet.",
    ),
    Faq(
        "Alguém lê o que escrevo?",
        "Com uma IA no celular, não: nada sai do aparelho. Com uma IA da nuvem, a mensagem vai para a empresa dona dela.",
    ),
    Faq(
        "Por que demora?",
        "A IA faz todo o trabalho no seu celular, e as maiores pedem muito dele. Uma IA menor costuma responder mais rápido. " +
            "A primeira resposta também demora mais, porque a IA precisa abrir.",
    ),
    Faq(
        "Quanto espaço ocupa?",
        "Cada IA ocupa de algumas centenas de megabytes a vários gigabytes. A aba IAs mostra o tamanho antes de você baixar, " +
            "e você pode apagar a IA quando quiser.",
    ),
    Faq(
        "O que é o modo avançado?",
        "Ele mostra opções técnicas, a rapidez da IA e o terminal. Você não precisa dele para conversar.",
    ),
    Faq(
        "O app fechou sozinho, e agora?",
        "Quase sempre falta memória. Ligue o Modo leve e escolha uma IA menor na aba IAs. " +
            "Se continuar, copie o relatório técnico e envie para quem pode ajudar.",
        withReport = true,
    ),
)

/** The questions as one glass panel. */
@Composable
fun HelpSection(app: LocalLlmApp, settings: AppSettings) {
    Grouped {
        faqs.forEachIndexed { i, faq ->
            if (i > 0) RowSeparator(inset = false)
            Expandable(faq.question) {
                Column(Modifier.padding(start = Dim.l, end = Dim.l, bottom = Dim.m)) {
                    Text(faq.answer, style = Type.subhead, color = LocalPalette.current.label2)
                    if (faq.withReport) CopyReport(app, settings)
                }
            }
        }
    }
}

@Composable
private fun CopyReport(app: LocalLlmApp, settings: AppSettings) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LinkButton("Copiar relatório técnico", {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Relatório técnico", technicalReport(app, settings)))
        copied = true
    }, icon = Icons.Rounded.ContentCopy)
    // Spoken as soon as it appears, so the person knows the copy worked.
    if (copied) Text(
        "Relatório copiado.", style = Type.footnote, color = LocalPalette.current.label2,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

fun appVersion(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "desconhecida"

/**
 * Plain text for a person to paste into a message: app version, phone, chosen options and, when the app
 * was running an IA, the last breadcrumb and memory sample [CrashReport] wrote.
 */
fun technicalReport(app: LocalLlmApp, s: AppSettings): String {
    val d = app.device
    fun saved(name: String) = runCatching { File(app.filesDir, name).readText() }.getOrDefault("").trim()
    return buildString {
        appendLine("LocalLLM ${appVersion(app)}")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Memória: ${"%.1f".format(java.util.Locale.US, d.totalRamGb)} GB · núcleos: ${d.cores} (${d.bigCores} rápidos)")
        appendLine(
            "Modo leve: ${if (s.liteMode) "ligado" else "desligado"} · CPU seguro: " +
                "${if (CrashReport.safeCpu(app)) "ligado" else "desligado"} · motor: ${s.engine.label} · " +
                "contexto: ${if (s.contextSize == 0) "auto" else s.contextSize} · núcleos usados: ${if (s.threads == 0) "auto" else s.threads}"
        )
        // breadcrumb.txt and mem.txt are written by CrashReport in filesDir
        listOf("breadcrumb.txt", "mem.txt").map(::saved).filter { it.isNotEmpty() }.forEach { appendLine(it) }
    }.trim()
}
