package app.localllm.settings

enum class ThemeMode(val label: String) { LIGHT("Claro"), DARK("Escuro"), GRAY("Cinza"), OLED("OLED") }

enum class EngineKind(val label: String) { LLAMA_CPP("llama.cpp"), MAGNITUDE("Magnitude (experimental)") }

data class AppSettings(
    val theme: ThemeMode = ThemeMode.DARK,
    val dataSaver: Boolean = true,
    val liteMode: Boolean = false,
    val engine: EngineKind = EngineKind.LLAMA_CPP,
    val contextSize: Int = 0, // 0 = automatic by RAM
    val temperature: Float = 0.7f,
    val maxTokens: Int = 512,
    val systemPrompt: String = "Você é um assistente útil. Responda em português do Brasil, de forma clara e direta.",
    val activeModelId: String? = null,
)
