package app.localllm.ui.components

import androidx.compose.runtime.Immutable

/** A stretch of text with one style. Links keep their address; an empty address means "still being typed". */
@Immutable
data class Run(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val link: String? = null,
)

/** Immutable on purpose: unchanged blocks compare equal between two parses, so Compose skips them. */
sealed interface Block {
    @Immutable data class Paragraph(val runs: List<Run>) : Block
    @Immutable data class Heading(val level: Int, val runs: List<Run>) : Block
    @Immutable data class Code(val lang: String, val text: String) : Block
    /** One list entry. [number] is null for bullets; [depth] is 0 or 1. */
    @Immutable data class Item(val number: Int?, val depth: Int, val runs: List<Run>) : Block
    @Immutable data class Quote(val runs: List<Run>) : Block
    /** Rows of cells; every row has the same number of cells and the first row is the header. */
    @Immutable data class Table(val rows: List<List<List<Run>>>) : Block
    @Immutable data object Rule : Block
}

/**
 * Small Markdown reader for chat answers. One pass over the lines, one pass over each paragraph:
 * linear in the text, because it runs up to 15 times a second while the answer is being written.
 *
 * Unclosed markup is already styled (an open `**` bolds the rest), and a lone marker at the very
 * end ("##", "-", "**") is hidden, so nothing jumps when the closing half arrives.
 * No HTML, no images.
 */
object Markdown {
    private const val ESCAPABLE = "\\`*_{}[]()#+-.!>~|"

    /** The answer as clean text, for apps that would show the marks (`**`, `##`) as they are. */
    fun plain(text: String): String {
        val out = StringBuilder()
        var before: Block? = null
        for (b in parse(text)) {
            if (before != null) out.append(if (b is Block.Item && before is Block.Item) "\n" else "\n\n")
            out.append(when (b) {
                is Block.Paragraph -> flat(b.runs)
                is Block.Heading -> flat(b.runs)
                is Block.Quote -> flat(b.runs)
                is Block.Code -> b.text
                is Block.Item -> "  ".repeat(b.depth) + (b.number?.let { "$it. " } ?: "• ") + flat(b.runs)
                is Block.Table -> b.rows.joinToString("\n") { row -> row.joinToString(" | ") { flat(it) } }
                Block.Rule -> "———"
            })
            before = b
        }
        return out.toString()
    }

    /** The answer in pieces to be read aloud: no marks, no addresses, no code. Each has at most [max] characters. */
    fun spoken(text: String, max: Int = 3000): List<String> = parse(text).flatMap { b ->
        fun say(runs: List<Run>) = runs.joinToString("") { it.text }
        val s = when (b) {
            is Block.Paragraph -> say(b.runs)
            is Block.Heading -> say(b.runs)
            is Block.Quote -> say(b.runs)
            is Block.Item -> (b.number?.let { "$it. " } ?: "") + say(b.runs)
            is Block.Table -> b.rows.joinToString(". ") { row -> row.joinToString(", ") { say(it) } }
            is Block.Code -> "O código está na tela."
            Block.Rule -> ""
        }
        split(s.trim(), max)
    }

    /** Cuts at the end of a sentence, else between words. */
    private fun split(s: String, max: Int): List<String> {
        val out = ArrayList<String>()
        var rest = s
        while (rest.length > max) {
            val at = listOf(". ", " ").map { rest.lastIndexOf(it, max - 1) }.firstOrNull { it > 0 }?.plus(1) ?: max
            out += rest.take(at).trim()
            rest = rest.drop(at).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    private fun flat(runs: List<Run>) = runs.joinToString("") { r ->
        if (r.link.isNullOrEmpty() || r.link == r.text) r.text else "${r.text} (${r.link})"
    }

    fun parse(text: String): List<Block> {
        val out = ArrayList<Block>()
        val pending = StringBuilder()
        var kind = NONE
        var itemNumber: Int? = null
        var itemDepth = 0

        fun flush() {
            if (kind == NONE) return
            if (kind == TABLE) {
                table(pending.toString())?.let { out += it }
                pending.setLength(0); kind = NONE
                return
            }
            val runs = inline(pending.toString())
            out += when (kind) {
                QUOTE -> Block.Quote(runs)
                ITEM -> Block.Item(itemNumber, itemDepth, runs)
                else -> Block.Paragraph(runs)
            }
            pending.setLength(0)
            kind = NONE
        }
        fun add(k: Int, line: String) {
            if (kind != k) { flush(); kind = k } else pending.append('\n')
            pending.append(line)
        }

        var inCode = false
        var fenceChar = '`'
        var fenceIndent = 0
        var lang = ""
        val code = StringBuilder()
        var codeLines = 0

        val n = text.length
        var i = 0
        while (i <= n) {
            var e = text.indexOf('\n', i)
            val last = e < 0
            if (last) e = n
            var end = e
            if (end > i && text[end - 1] == '\r') end--
            val line = text.substring(i, end)
            i = e + 1

            val trimmed = line.trimStart()
            var indent = 0
            for (c in line) { if (c == ' ') indent++ else if (c == '\t') indent += 4 else break }

            if (inCode) {
                val t = trimmed.trimEnd()
                if (t.length >= 3 && t.all { it == fenceChar }) {
                    out += Block.Code(lang, code.toString()); code.setLength(0); codeLines = 0; inCode = false
                } else if (last && (line.isEmpty() || t.length < 3 && t.all { it == fenceChar })) {
                    // Trailing newline, or a fence still being typed: hide it.
                } else {
                    if (codeLines++ > 0) code.append('\n')
                    code.append(if (indent > 0) line.substring(minOf(indent, fenceIndent, line.length - trimmed.length)) else line)
                }
                continue
            }
            if (trimmed.isBlank()) { flush(); continue }
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                flush()
                fenceChar = trimmed[0]; fenceIndent = indent
                lang = trimmed.trimStart(fenceChar).trim().substringBefore(' ')
                inCode = true
                continue
            }
            val t = trimmed.trimEnd()
            val hashes = t.takeWhile { it == '#' }.length
            if (hashes in 1..6 && (t.length == hashes || t[hashes] == ' ')) {
                flush()
                val raw = t.substring(hashes).trim()
                val cut = raw.trimEnd('#')
                // "# Title ##" closes with hashes; "# C#" does not.
                val body = if (cut.length < raw.length && (cut.isEmpty() || cut.last() == ' ')) cut.trimEnd() else raw
                if (body.isNotEmpty()) out += Block.Heading(hashes, inline(body)) else if (!last) out += para(t)
                continue
            }
            if (isRule(t)) { flush(); out += Block.Rule; continue }
            if (t[0] == '|') { add(TABLE, t); continue }
            if (t[0] == '>') { add(QUOTE, t.substring(1).removePrefix(" ")); continue }

            val marker = listMarker(t)
            if (marker != null) {
                val body = t.substring(marker.length)
                if (body.isBlank() && last) { flush(); continue } // marker still being typed
                flush()
                kind = ITEM
                itemNumber = if (t[0].isDigit()) t.takeWhile { it.isDigit() }.toInt() else null
                itemDepth = if (indent >= 2) 1 else 0
                pending.append(body.trimStart())
                continue
            }
            if (kind == ITEM && indent >= 2) { pending.append('\n').append(t); continue }
            if (last && t.length <= 3 && t.all { it == '-' || it == '*' || it == '+' || it.isDigit() || it == '.' || it == ')' }) {
                // "1." or "-" alone at the end: a list marker still being typed.
                if (listMarker("$t ") != null) { flush(); continue }
            }
            add(PARA, t)
        }
        flush()
        if (inCode) out += Block.Code(lang, code.toString())
        return out
    }

    private const val END = Int.MAX_VALUE
    private const val UNKNOWN = -1
    private const val NO_LINK = -2
    private fun orEnd(index: Int) = if (index < 0) END else index

    /** Index of the ")" closing a link that starts at [from]; [END] while the address is still being typed. */
    private fun linkEnd(s: String, from: Int): Int {
        val close = s.indexOf(')', from)
        return if (close >= 0) {
            if (s.substring(from, close).trim().any { it.isWhitespace() }) NO_LINK else close
        } else if (s.substring(from).none { it.isWhitespace() }) END else NO_LINK
    }

    private const val NONE = 0
    private const val PARA = 1
    private const val QUOTE = 2
    private const val ITEM = 3
    private const val TABLE = 4

    /** Lines that start with "|". The "|---|" line is dropped, short rows are filled. Null while there is no cell yet. */
    private fun table(lines: String): Block.Table? {
        val rows = lines.split('\n').map(::cells).filterNot { r -> r.all { c -> c.all { it == '-' || it == ':' } } }
        val columns = rows.maxOfOrNull { it.size } ?: return null
        return Block.Table(rows.map { r -> List(columns) { inline(r.getOrElse(it) { "" }) } })
    }

    /** "| a | b |" as [a, b]; an escaped bar or one inside `code` does not split. */
    private fun cells(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var code = false
        var i = 1
        while (i < line.length) {
            val c = line[i]
            when {
                c == '\\' && i + 1 < line.length -> { if (line[i + 1] != '|') sb.append(c); sb.append(line[++i]) }
                c == '`' -> { code = !code; sb.append(c) }
                c == '|' && !code -> { out += sb.toString().trim(); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        if (sb.isNotBlank()) out += sb.toString().trim()
        return out
    }

    private fun para(s: String) = Block.Paragraph(listOf(Run(s)))

    private fun isRule(t: String): Boolean {
        val c = t[0]
        if (c != '-' && c != '*' && c != '_') return false
        var count = 0
        for (x in t) if (x == c) count++ else if (x != ' ') return false
        return count >= 3
    }

    /** "- ", "* ", "+ ", "12. " or "3) " at the start of [t], else null. Returns the marker with its space. */
    private fun listMarker(t: String): String? {
        if (t.length >= 2 && (t[0] == '-' || t[0] == '*' || t[0] == '+') && t[1] == ' ') return t.substring(0, 2)
        var d = 0
        while (d < t.length && d < 3 && t[d].isDigit()) d++
        if (d in 1..3 && d + 1 < t.length && (t[d] == '.' || t[d] == ')') && t[d + 1] == ' ') return t.substring(0, d + 2)
        return null
    }

    internal fun inline(s: String): List<Run> {
        val runs = ArrayList<Run>(4)
        val sb = StringBuilder(s.length)
        var bold = false
        var italic = false
        var code = false
        fun flush() {
            if (sb.isNotEmpty()) { runs += Run(sb.toString(), bold, italic, code); sb.setLength(0) }
        }
        // The next "]" is cached so a line full of "[" costs one search, not one per bracket.
        var bracket = -2
        var paren = UNKNOWN
        var newline = -2
        val n = s.length
        var i = 0
        while (i < n) {
            val c = s[i]
            if (code) {
                if (c == '`') { flush(); code = false } else sb.append(c)
                i++
                continue
            }
            when {
                c == '\\' && i + 1 < n && s[i + 1] in ESCAPABLE -> { sb.append(s[i + 1]); i += 2 }
                c == '`' -> {
                    if (i + 1 < n && s[i + 1] != '`') { flush(); code = true } else sb.append(c)
                    i++
                }
                c == '*' || c == '_' -> {
                    val prev = if (i > 0) s[i - 1] else ' '
                    val double = i + 1 < n && s[i + 1] == c
                    val w = if (double) 2 else 1
                    val next = if (i + w < n) s[i + w] else ' '
                    val intraword = c == '_' && prev.isLetterOrDigit()
                    val closes = !prev.isWhitespace() && i > 0 && !(c == '_' && next.isLetterOrDigit())
                    val opens = !next.isWhitespace() && !intraword
                    if (double) {
                        if (bold && closes) { flush(); bold = false }
                        else if (!bold && opens) { flush(); bold = true }
                        else if (c == '*' && i + 2 == n) { /* trailing "**": hidden */ }
                        else sb.append(c).append(c)
                    } else {
                        if (italic && closes) { flush(); italic = false }
                        else if (!italic && opens) { flush(); italic = true }
                        else sb.append(c)
                    }
                    i += w
                }
                c == '[' -> {
                    if (bracket < i) { bracket = orEnd(s.indexOf(']', i + 1)); paren = UNKNOWN }
                    if (newline < i) newline = orEnd(s.indexOf('\n', i))
                    if (bracket != END && bracket > i + 1 && newline > bracket && bracket + 1 < n && s[bracket + 1] == '(') {
                        if (paren == UNKNOWN) paren = linkEnd(s, bracket + 2)
                        if (paren != NO_LINK) {
                            flush()
                            val url = if (paren == END) "" else s.substring(bracket + 2, paren).trim()
                            runs += Run(s.substring(i + 1, bracket), bold, italic, link = url)
                            i = if (paren == END) n else paren + 1
                            continue
                        }
                    }
                    sb.append(c); i++
                }
                else -> { sb.append(c); i++ }
            }
        }
        flush()
        return runs
    }
}
