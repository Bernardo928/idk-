package app.localllm.settings

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.store by preferencesDataStore("settings")

class SettingsRepository(private val context: Context) {
    private object K {
        val theme = stringPreferencesKey("theme")
        val dataSaver = booleanPreferencesKey("data_saver")
        val lite = booleanPreferencesKey("lite_mode")
        val engine = stringPreferencesKey("engine")
        val ctx = intPreferencesKey("ctx")
        val temp = floatPreferencesKey("temperature")
        val maxTokens = intPreferencesKey("max_tokens")
        val system = stringPreferencesKey("system_prompt")
        val active = stringPreferencesKey("active_model")
        val think = booleanPreferencesKey("think")
        val threads = intPreferencesKey("threads")
        val advanced = booleanPreferencesKey("advanced")
    }

    val flow: Flow<AppSettings> = context.store.data.map { p ->
        val d = AppSettings()
        AppSettings(
            theme = p[K.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.theme,
            dataSaver = p[K.dataSaver] ?: d.dataSaver,
            liteMode = p[K.lite] ?: d.liteMode,
            engine = p[K.engine]?.let { runCatching { EngineKind.valueOf(it) }.getOrNull() } ?: d.engine,
            contextSize = p[K.ctx] ?: d.contextSize,
            temperature = p[K.temp] ?: d.temperature,
            maxTokens = p[K.maxTokens] ?: d.maxTokens,
            systemPrompt = p[K.system] ?: d.systemPrompt,
            activeModelId = p[K.active],
            think = p[K.think] ?: d.think,
            threads = p[K.threads] ?: d.threads,
            advanced = p[K.advanced] ?: d.advanced,
        )
    }

    /**
     * DataStore applies one change at a time, on the thread that asked. Away from the main thread, a busy or
     * finished screen can never hold the queue.
     */
    private suspend fun edit(change: (MutablePreferences) -> Unit) {
        withContext(Dispatchers.IO) { context.store.edit { change(it) } }
    }

    suspend fun setTheme(v: ThemeMode) = edit { it[K.theme] = v.name }
    suspend fun setDataSaver(v: Boolean) = edit { it[K.dataSaver] = v }
    suspend fun setLiteMode(v: Boolean) = edit { it[K.lite] = v }
    suspend fun setEngine(v: EngineKind) = edit { it[K.engine] = v.name }
    suspend fun setContextSize(v: Int) = edit { it[K.ctx] = v }
    suspend fun setTemperature(v: Float) = edit { it[K.temp] = v }
    suspend fun setMaxTokens(v: Int) = edit { it[K.maxTokens] = v }
    suspend fun setSystemPrompt(v: String) = edit { it[K.system] = v }
    suspend fun setActiveModel(id: String?) = edit {
        if (id == null) it.remove(K.active) else it[K.active] = id
    }
    suspend fun setThink(v: Boolean) = edit { it[K.think] = v }
    suspend fun setThreads(v: Int) = edit { it[K.threads] = v }
    suspend fun setAdvanced(v: Boolean) = edit { it[K.advanced] = v }

    /** Tests share one process, so one DataStore: each starts from an empty one. */
    @VisibleForTesting internal suspend fun reset() = edit { it.clear() }

    /** First start of this version: whoever already used the app keeps every tab. */
    suspend fun decideAdvanced(usedBefore: Boolean) = edit { if (K.advanced !in it) it[K.advanced] = usedBefore }
}
