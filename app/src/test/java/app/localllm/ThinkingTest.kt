package app.localllm

import app.localllm.chat.Thinking
import org.junit.Assert.assertEquals
import org.junit.Test

class ThinkingTest {
    @Test fun plainText() = assertEquals("" to "Olá!", Thinking.split("Olá!"))
    @Test fun fullBlock() = assertEquals("pensar" to "Resposta", Thinking.split("<think>\npensar\n</think>\n\nResposta"))
    @Test fun streamingBlock() = assertEquals("pensando ainda" to "", Thinking.split("<think>pensando ainda"))
    @Test fun onlyClosingTag() = assertEquals("raciocínio" to "Fim", Thinking.split("raciocínio</think>Fim"))
    @Test fun answerOnly() = assertEquals("Fim", Thinking.answer("<think>x</think>Fim"))
    @Test fun gemma4Channel() = assertEquals("Analisar" to "Oi!", Thinking.split("<|channel>thought\nAnalisar\n<channel|>Oi!"))
    @Test fun gemma4Streaming() = assertEquals("Analis" to "", Thinking.split("<|channel>thought\nAnalis"))

    @Test fun halfAnOpeningMarkIsNotShownAsTheAnswer() {
        assertEquals("" to "", Thinking.split("<|channel>"))
        assertEquals("" to "", Thinking.split("<thi"))
        assertEquals("" to "<b>", Thinking.split("<b>"))
    }
}
