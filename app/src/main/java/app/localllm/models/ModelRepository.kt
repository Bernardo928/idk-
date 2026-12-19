package app.localllm.models

import android.content.Context
import android.net.ConnectivityManager
import androidx.work.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class InstalledModel(val spec: ModelSpec, val quant: QuantFile) {
    val id get() = spec.id
}

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Running(val done: Long, val total: Long) : DownloadState {
        val fraction get() = if (total > 0) done.toFloat() / total else 0f
    }
    data object WaitingWifi : DownloadState
    data class Failed(val message: String) : DownloadState
    data object Done : DownloadState
}

/** Installed models live in files/models/<id>/ with a model.json next to the GGUF. */
class ModelRepository(private val context: Context) {
    val root = File(context.filesDir, "models").apply { mkdirs() }
    private val wm = WorkManager.getInstance(context)

    val catalog: Catalog by lazy {
        CatalogParser.parse(context.assets.open("catalog.json").bufferedReader().use { it.readText() })
    }

    private val _installed = MutableStateFlow(scan())
    val installed: StateFlow<List<InstalledModel>> = _installed.asStateFlow()

    fun dirOf(id: String) = File(root, id)
    fun ggufOf(m: InstalledModel) = File(dirOf(m.id), m.quant.file)

    fun refresh() { _installed.value = scan() }

    private fun scan(): List<InstalledModel> = root.listFiles().orEmpty().mapNotNull { dir ->
        val meta = File(dir, "model.json")
        if (!meta.exists()) return@mapNotNull null
        runCatching { CatalogParser.json.decodeFromString(InstalledModel.serializer(), meta.readText()) }
            .getOrNull()?.takeIf { File(dir, it.quant.file).exists() }
    }.sortedBy { it.spec.name }

    fun isMetered(): Boolean = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    fun download(spec: ModelSpec, quant: QuantFile, requireUnmetered: Boolean) {
        dirOf(spec.id).mkdirs()
        File(dirOf(spec.id), "pending.json").writeText(
            CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant))
        )
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_ID to spec.id, DownloadWorker.KEY_URL to spec.url(quant)))
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (requireUnmetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresStorageNotLow(true)
                    .build()
            )
            .addTag(TAG)
            .build()
        wm.enqueueUniqueWork(workName(spec.id), ExistingWorkPolicy.REPLACE, req)
    }

    fun cancel(id: String) = wm.cancelUniqueWork(workName(id))

    fun downloadState(id: String): Flow<DownloadState> =
        wm.getWorkInfosForUniqueWorkFlow(workName(id)).map { infos ->
            val info = infos.firstOrNull() ?: return@map DownloadState.Idle
            when (info.state) {
                WorkInfo.State.RUNNING -> DownloadState.Running(
                    info.progress.getLong(DownloadWorker.KEY_DONE, 0),
                    info.progress.getLong(DownloadWorker.KEY_TOTAL, 0),
                )
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> DownloadState.WaitingWifi
                WorkInfo.State.FAILED -> DownloadState.Failed(info.outputData.getString(DownloadWorker.KEY_ERROR) ?: "Falha")
                WorkInfo.State.SUCCEEDED -> { refresh(); DownloadState.Done }
                WorkInfo.State.CANCELLED -> DownloadState.Idle
            }
        }.distinctUntilChanged()

    fun delete(id: String) {
        cancel(id)
        dirOf(id).listFiles()?.filter { it.name.endsWith(".gguf") || it.name.endsWith(".part") || it.name.endsWith(".json") }
            ?.forEach { it.delete() }
        refresh()
    }

    /** Registers a model pulled from any Hugging Face GGUF URL (terminal "pull"). */
    fun specFromUrl(url: String): Pair<ModelSpec, QuantFile>? {
        val m = Regex("""huggingface\.co/([^/]+/[^/]+)/resolve/[^/]+/(.+\.gguf)""").find(url) ?: return null
        val repo = m.groupValues[1]
        val file = m.groupValues[2].substringAfterLast('/')
        val q = QuantType.fromFileName(file)
        val id = file.removeSuffix(".gguf").lowercase().replace(Regex("[^a-z0-9.]+"), "-")
            .let { if (q != null) it.replace("-${q.label.lowercase().replace('_', '-')}", "") else it }
        val qf = QuantFile(q?.label ?: "GGUF", file, 0)
        val spec = ModelSpec(
            id = id, name = file.removeSuffix(".gguf"), family = repo.substringBefore('/'), params = "?",
            summary = "Adicionado pelo terminal.", license = "Veja o repositório no Hugging Face", repo = repo,
            quants = listOf(qf),
        )
        return spec to qf
    }

    companion object {
        const val TAG = "model-download"
        fun workName(id: String) = "download-$id"
    }
}
