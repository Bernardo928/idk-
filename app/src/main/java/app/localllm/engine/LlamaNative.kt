package app.localllm.engine

/**
 * JNI surface of liblocalllm.so (src/main/cpp/llm_jni.cpp). Not thread-safe: use one thread,
 * except [nativeCancel] and [nativePromptProgress], which any thread may call.
 */
object LlamaNative {
    init { System.loadLibrary("localllm") }

    external fun nativeInit(nativeLibDir: String, safe: Boolean): String
    /** 0 = ok, 1 = cannot open the file, 2 = no memory for the context, other = failure. */
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, lite: Boolean): Int

    /**
     * Reads the whole conversation, reusing the part already in memory, and gets ready to write the reply.
     * 0 = ok, 1 = no model, 2 = read failure, 3 = the last message does not fit, 4 = cancelled.
     */
    external fun nativeStartTurn(
        roles: Array<String>, contents: Array<String>, prefill: String,
        nPredict: Int, temp: Float, think: Boolean, nThreads: Int,
    ): Int
    /** Next piece of text ("" = half a character so far), or null when the reply is over. */
    external fun nativeNextToken(): String?
    /** Why the reply ended: 0 = the model finished, 1 = length limit, 2 = cancelled, 3 = failure. */
    external fun nativeFinishReason(): Int
    /** How much of the conversation was read by the running [nativeStartTurn], 0..100. */
    external fun nativePromptProgress(): Int
    /** Stops the running [nativeStartTurn] or reply as soon as possible. */
    external fun nativeCancel()

    external fun nativeUnload()
    external fun nativeSystemInfo(): String
    /** [pp t/s, pp sd, tg t/s, tg sd, model bytes, params], or null on failure. */
    external fun nativeBench(pp: Int, tg: Int, reps: Int, nThreads: Int): DoubleArray?
}
