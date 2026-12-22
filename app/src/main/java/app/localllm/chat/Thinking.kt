package app.localllm.chat

/** Splits a reply into (reasoning, answer) when the model wraps reasoning in <think>…</think>. */
object Thinking {
    private const val OPEN = "<think>"
    private const val CLOSE = "</think>"

    // Gemma 4 marks reasoning with its own channel tokens.
    private const val G_OPEN = "<|channel>thought"
    private const val G_CLOSE = "<channel|>"

    fun split(text: String): Pair<String, String> {
        val t = text.trimStart().let {
            if (it.startsWith(G_OPEN) || it.contains(G_CLOSE)) it.replace(G_OPEN, OPEN).replace(G_CLOSE, CLOSE) else it
        }
        // The opening mark arrives in pieces: do not flash "<|channel>" on the screen as if it were the answer.
        if (t.isNotEmpty() && (OPEN.startsWith(t) || G_OPEN.startsWith(t))) return "" to ""
        if (!t.startsWith(OPEN)) {
            // Some templates open the block in the prompt: the reply then only has the closing tag.
            val close = t.indexOf(CLOSE)
            return if (close >= 0) t.substring(0, close).trim() to t.substring(close + CLOSE.length).trimStart()
            else "" to text
        }
        val body = t.removePrefix(OPEN)
        val close = body.indexOf(CLOSE)
        return if (close < 0) body.trim() to "" else body.substring(0, close).trim() to body.substring(close + CLOSE.length).trimStart()
    }

    /** What goes back into the model's context: the answer only. */
    fun answer(text: String) = split(text).second
}
