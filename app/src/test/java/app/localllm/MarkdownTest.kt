package app.localllm

import app.localllm.ui.components.Block
import app.localllm.ui.components.Markdown
import app.localllm.ui.components.Run
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    private fun parse(s: String) = Markdown.parse(s)
    private fun runs(vararg r: Run) = r.toList()
    private fun para(vararg r: Run) = Block.Paragraph(r.toList())

    @Test fun plainTextComesOutUnchanged() {
        val s = "Olá, tudo bem? Isso é 2 * 3 e 10% de 50, a_b_c, snake_case_name."
        assertEquals(listOf(para(Run(s))), parse(s))
        assertEquals(listOf(para(Run("linha um\nlinha dois"))), parse("linha um\nlinha dois"))
    }

    @Test fun emptyAndBlank() {
        assertEquals(emptyList<Block>(), parse(""))
        assertEquals(emptyList<Block>(), parse("\n\n  \n"))
    }

    @Test fun paragraphsSplitOnBlankLines() {
        assertEquals(listOf(para(Run("a")), para(Run("b"))), parse("a\n\n\nb\n"))
    }

    @Test fun headings() {
        assertEquals(
            listOf(Block.Heading(1, runs(Run("Título"))), Block.Heading(3, runs(Run("Sub"))), para(Run("#hashtag"))),
            parse("# Título\n### Sub\n#hashtag"),
        )
    }

    @Test fun boldItalicAndCombined() {
        assertEquals(
            listOf(para(Run("a "), Run("negrito", bold = true), Run(" e "), Run("itálico", italic = true), Run(" e "), Run("ambos", bold = true, italic = true), Run("."))),
            parse("a **negrito** e *itálico* e ***ambos***."),
        )
        assertEquals(listOf(para(Run("x "), Run("u", italic = true), Run(" "), Run("v", bold = true))), parse("x _u_ __v__"))
    }

    @Test fun underscoresInsideWordsStayLiteral() {
        assertEquals(listOf(para(Run("use snake_case_name aqui"))), parse("use snake_case_name aqui"))
    }

    @Test fun inlineCodeIgnoresMarkup() {
        assertEquals(
            listOf(para(Run("chame "), Run("a **b** *c*", code = true), Run(" agora"))),
            parse("chame `a **b** *c*` agora"),
        )
    }

    @Test fun codeBlockKeepsTextAndLanguage() {
        val b = parse("antes\n```kotlin\nfun a() {\n  # nao e titulo\n}\n```\ndepois")
        assertEquals(
            listOf(para(Run("antes")), Block.Code("kotlin", "fun a() {\n  # nao e titulo\n}"), para(Run("depois"))),
            b,
        )
    }

    @Test fun unclosedCodeBlockStillShowsAndHidesPartialFence() {
        assertEquals(listOf(Block.Code("py", "x = 1")), parse("```py\nx = 1"))
        assertEquals(listOf(Block.Code("py", "x = 1")), parse("```py\nx = 1\n``"))
        assertEquals(listOf(Block.Code("", "")), parse("```"))
    }

    @Test fun lists() {
        val b = parse("- um\n- dois com **b**\n  - filho\n1. primeiro\n2. segundo")
        assertEquals(
            listOf(
                Block.Item(null, 0, runs(Run("um"))),
                Block.Item(null, 0, runs(Run("dois com "), Run("b", bold = true))),
                Block.Item(null, 1, runs(Run("filho"))),
                Block.Item(1, 0, runs(Run("primeiro"))),
                Block.Item(2, 0, runs(Run("segundo"))),
            ),
            b,
        )
    }

    @Test fun listItemContinuesOnIndentedLine() {
        assertEquals(listOf(Block.Item(null, 0, runs(Run("um\ncontinua")))), parse("- um\n  continua"))
    }

    @Test fun starIsABulletOnlyWithSpace() {
        assertEquals(listOf(Block.Item(null, 0, runs(Run("a")))), parse("* a"))
        assertEquals(listOf(para(Run("coisa", italic = true))), parse("*coisa*"))
    }

    @Test fun quoteAndRule() {
        assertEquals(
            listOf(Block.Quote(runs(Run("a\nb"))), Block.Rule, para(Run("c"))),
            parse("> a\n> b\n\n---\nc"),
        )
        assertEquals(listOf(Block.Rule), parse("***"))
    }

    @Test fun linkShowsAsTextWithItsAddress() {
        assertEquals(
            listOf(para(Run("veja "), Run("o site", link = "https://exemplo.com"), Run("!"))),
            parse("veja [o site](https://exemplo.com)!"),
        )
    }

    @Test fun incompleteMarkupWhileTypingDoesNotBreak() {
        // Opened but not yet closed: already styled, so nothing jumps when the closer arrives.
        assertEquals(listOf(para(Run("oi "), Run("negr", bold = true))), parse("oi **negr"))
        assertEquals(listOf(para(Run("oi "), Run("cod", code = true))), parse("oi `cod"))
        assertEquals(listOf(para(Run("ver "), Run("site", link = ""))), parse("ver [site](http://ex"))
        // Lone markers at the very end are hidden.
        assertEquals(emptyList<Block>(), parse("##"))
        assertEquals(listOf(para(Run("a"))), parse("a\n-"))
        assertEquals(listOf(para(Run("oi"))), parse("oi**"))
        // No exception on junk.
        for (s in listOf("**", "*", "_", "`", "[", "[]()", "](", "\\", "> ", "- ", "1.", "```\n```\n```", "[a](b", "a\\")) parse(s)
    }

    @Test fun escapedMarkersAreLiteral() {
        assertEquals(listOf(para(Run("*não itálico*"))), parse("\\*não itálico\\*"))
    }

    @Test fun finishedPrefixIsStableWhileTheTailGrows() {
        val full = "# T\n\nPrimeiro **parágrafo** pronto.\n\n- a\n- b\n\n```kotlin\nval x = 1\n```\n\nFim em andamen"
        val before = parse(full.substring(0, full.indexOf("Fim")))
        val after = parse(full)
        assertEquals(before, after.take(before.size))
    }

    @Test fun parsingIsLinear() {
        fun time(n: Int): Long {
            val s = buildString { repeat(n) { append("texto **forte** com [a](http://x) e `c` *i* \n- item $it\n\n") } }
            parse(s) // warm up
            val t = System.nanoTime(); repeat(5) { parse(s) }
            return System.nanoTime() - t
        }
        time(2_000)
        val small = time(4_000)
        val big = time(16_000)
        // 4x the input must cost far less than 16x (quadratic) the time.
        assertTrue("small=$small big=$big", big < small * 10)
        // Pathological single line of brackets.
        val t = System.nanoTime(); parse("[".repeat(200_000) + "](" + "x".repeat(10)); assertTrue(System.nanoTime() - t < 2_000_000_000L)
    }

    private fun row(vararg cells: String) = cells.map { if (it.isEmpty()) emptyList() else listOf(Run(it)) }

    @Test fun tables() {
        assertEquals(
            listOf(para(Run("Veja:")), Block.Table(listOf(row("Fruta", "Cor"), row("Uva", "Roxa"), row("Kiwi", ""))), para(Run("Fim."))),
            parse("Veja:\n| Fruta | Cor |\n|:---|---:|\n| Uva | Roxa |\n| Kiwi |\nFim."),
        )
        assertEquals(listOf(Block.Table(listOf(listOf(listOf(Run("a|b")), listOf(Run("c|d", code = true)))))), parse("|a\\|b|`c|d`|"))
    }

    @Test fun aTableStillBeingWrittenNeverShowsBars() {
        val full = "| Fruta | Cor |\n|---|---|\n| Uva | **Roxa** |"
        for (n in 1..full.length) {
            val text = parse(full.take(n)).joinToString { b ->
                when (b) {
                    is Block.Table -> b.rows.flatten().flatten().joinToString("") { it.text }
                    is Block.Paragraph -> b.runs.joinToString("") { it.text }
                    else -> ""
                }
            }
            assertTrue("bar visible after $n characters: $text", '|' !in text && "--" !in text)
        }
    }

    @Test fun plainTextHasNoMarks() {
        assertEquals("oi", Markdown.plain("oi"))
        assertEquals(
            "Lista\n\n• um\n• dois\n\nval a = 1\n\nsite (https://a.b)",
            Markdown.plain("## Lista\n- um\n- **dois**\n\n```kotlin\nval a = 1\n```\n\n[site](https://a.b)"),
        )
        assertEquals("A | B\n1 | 2", Markdown.plain("| A | B |\n|---|---|\n| 1 | 2 |"))
    }

    @Test fun spokenTextHasNoMarksAddressesOrCode() {
        assertEquals(
            listOf("Lista", "um", "1. dois", "O código está na tela.", "Veja o site"),
            Markdown.spoken("## Lista\n- **um**\n\n1. dois\n\n```\nval a = 1\n```\n\n---\n\nVeja o [site](https://a.b)"),
        )
        assertEquals(emptyList<String>(), Markdown.spoken(""))
    }

    @Test fun longSpokenTextIsCutWithoutLosingAWord() {
        val text = (1..200).joinToString(" ") { "Frase número $it." }
        val parts = Markdown.spoken(text, 100)
        assertTrue(parts.all { it.length <= 100 && it.endsWith(".") })
        assertEquals(text, parts.joinToString(" "))
        assertEquals("a".repeat(250), Markdown.spoken("a".repeat(250), 100).joinToString(""))
    }
}
