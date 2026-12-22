package app.localllm.ui.components

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.localllm.ui.theme.Dim
import app.localllm.ui.theme.LocalPalette
import app.localllm.ui.theme.Mono
import app.localllm.ui.theme.Palette
import app.localllm.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Formatted answer text. The parse is remembered per text; each block is keyed by position and is an
 * immutable value, so while the answer grows only the last block is composed again.
 */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier, color: Color? = null) {
    val blocks = remember(text) { Markdown.parse(text) }
    val c = color ?: LocalPalette.current.label
    Column(modifier) {
        blocks.forEachIndexed { i, b ->
            key(i) {
                val gap = when {
                    i == 0 -> 0.dp
                    b is Block.Item && blocks[i - 1] is Block.Item -> 2.dp
                    b is Block.Heading -> Dim.m
                    else -> Dim.s
                }
                BlockView(b, c, Modifier.padding(top = gap))
            }
        }
    }
}

@Composable
private fun BlockView(b: Block, color: Color, modifier: Modifier) {
    val p = LocalPalette.current
    when (b) {
        is Block.Paragraph -> Text(rememberStyled(b.runs, p, color), modifier, style = Type.body, color = color)
        is Block.Heading -> Text(
            rememberStyled(b.runs, p, color),
            modifier.semantics { heading() },
            style = when (b.level) { 1 -> Type.title2; 2 -> Type.title3; else -> Type.headline },
            color = color,
        )
        is Block.Item -> Row(modifier.padding(start = Dim.l * b.depth).semantics(mergeDescendants = true) {}) {
            val marker = b.number?.let { "$it." } ?: "•"
            Text(
                marker, Modifier.widthIn(min = 24.dp).padding(end = Dim.xs).then(if (b.number == null) Modifier.clearAndSetSemantics {} else Modifier),
                style = Type.body, color = color,
            )
            Text(rememberStyled(b.runs, p, color), Modifier.weight(1f), style = Type.body, color = color)
        }
        is Block.Quote -> Row(modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(color.copy(alpha = 0.35f)))
            Text(rememberStyled(b.runs, p, color), Modifier.padding(start = Dim.m), style = Type.body, color = color)
        }
        is Block.Rule -> Box(modifier.fillMaxWidth().height(1.dp).background(p.separator))
        is Block.Code -> CodeBlock(b, color, modifier)
        is Block.Table -> TableBlock(b, color, modifier)
    }
}

@Composable
private fun rememberStyled(runs: List<Run>, p: Palette, color: Color): AnnotatedString = remember(runs, p, color) {
    buildAnnotatedString {
        for (r in runs) {
            val style = SpanStyle(
                fontWeight = if (r.bold) FontWeight.SemiBold else null,
                fontStyle = if (r.italic) FontStyle.Italic else null,
                fontFamily = if (r.code) Mono else null,
                fontSize = if (r.code) 0.9.em else androidx.compose.ui.unit.TextUnit.Unspecified,
                background = if (r.code) p.fill else Color.Unspecified,
                textDecoration = if (r.link != null) TextDecoration.Underline else null,
            )
            withStyle(style) { append(r.text) }
            // Show where a link goes: the label alone could hide the real address.
            if (!r.link.isNullOrEmpty() && r.link != r.text) withStyle(SpanStyle(color = p.label3)) { append(" (${r.link})") }
        }
    }
}

@Composable
private fun CodeBlock(b: Block.Code, color: Color, modifier: Modifier) {
    val p = LocalPalette.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2_000); copied = false } }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(Dim.radiusS)).background(p.fill)) {
        Row(Modifier.fillMaxWidth().padding(start = Dim.m), verticalAlignment = Alignment.CenterVertically) {
            Text(b.lang, Modifier.weight(1f), style = Type.caption, color = p.label2)
            Box(
                Modifier.heightIn(min = Dim.touch).widthIn(min = Dim.touch)
                    .clickable(onClickLabel = "Copiar o código", role = Role.Button) {
                        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("código", b.text))) }
                        copied = true
                    }
                    .padding(horizontal = Dim.m),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (copied) "Copiado" else "Copiar", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = p.label,
                )
            }
        }
        Text(
            b.text,
            Modifier.horizontalScroll(rememberScrollState()).padding(start = Dim.m, end = Dim.m, bottom = Dim.m),
            style = Type.mono, color = color, softWrap = false,
        )
    }
}

/** Columns as wide as their longest cell asks for, within limits; a wide table scrolls sideways. */
@Composable
private fun TableBlock(b: Block.Table, color: Color, modifier: Modifier) {
    val p = LocalPalette.current
    val scale = LocalDensity.current.fontScale
    val widths = remember(b, scale) {
        b.rows.firstOrNull().orEmpty().indices.map { col ->
            val chars = b.rows.maxOf { row -> row[col].sumOf { it.text.length } }
            (chars * 9 * scale).dp.coerceIn(64.dp, 200.dp * scale) + Dim.m * 2
        }
    }
    Column(
        modifier.clip(RoundedCornerShape(Dim.radiusS)).background(p.fill).horizontalScroll(rememberScrollState())
    ) {
        b.rows.forEachIndexed { i, row ->
            if (i > 0) Box(Modifier.width(widths.fold(0.dp) { a, w -> a + w }).height(1.dp).background(p.separator))
            // One row is one thing for the screen reader.
            Row(Modifier.semantics(mergeDescendants = true) {}) {
                row.forEachIndexed { col, runs ->
                    Text(
                        rememberStyled(runs, p, color), Modifier.width(widths[col]).padding(horizontal = Dim.m, vertical = Dim.s),
                        style = if (i == 0) Type.subhead.copy(fontWeight = FontWeight.SemiBold) else Type.subhead, color = color,
                    )
                }
            }
        }
    }
}
