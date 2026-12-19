package app.localllm.engine

/** JNI surface of liblocalllm.so (src/main/cpp/llm_jni.cpp). Not thread-safe: use one thread. */
object LlamaNative {
    init { System.loadLibrary("localllm") }

    external fun nativeInit(nativeLibDir: String)
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int, temp: Float, lite: Boolean): Int
    external fun nativeSetSystemPrompt(prompt: String): Int
    external fun nativeStartTurn(prompt: String, nPredict: Int): Int
    external fun nativeNextToken(): String?
    external fun nativeEndTurn()
    external fun nativeResetChat()
    external fun nativeAppendHistory(role: String, content: String): Int
    external fun nativeUnload()
    external fun nativeSystemInfo(): String
    external fun nativeBench(pp: Int, tg: Int): String
}
