package app.localllm.models

import android.content.Context
import android.net.ConnectivityManager
import androidx.work.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID
import kotlin.math.max

@Serializable
data class InstalledModel(val spec: ModelSpec, val quant: QuantFile) {
    val id get() = spec.id
}

sealed interface DownloadState {
    data object Idle : DownloadState

    /** [bytesPerSec] is the average of the last 5 s, 0 until 3 s of measuring. */
    data class Running(val done: Long, val total: Long, val bytesPerSec: Long) : DownloadState {
        val fraction get() = if (total > 0) done.toFloat() / total else 0f

        /** Null while the speed is unknown. */
        val secondsLeft: Long?
            get() = if (bytesPerSec <= 0 || total <= 0) null else (maxOf(total - done, 0) + bytesPerSec - 1) / bytesPerSec
    }

    data class Waiting(val reason: WaitReason) : DownloadState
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

    // One system callback for every download card on screen.
    private val watcher = NetworkWatcher(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val network: StateFlow<NetKind> =
        watcher.flow.stateIn(scope, SharingStarted.WhileSubscribed(5_000), watcher.current())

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
            // Older installs stored the old descriptions: show the catalog's current ones.
            ?.let { m -> runCatching { catalog.models.firstOrNull { it.id == m.id } }.getOrNull()?.let { m.copy(spec = it) } ?: m }
    }.sortedBy { it.spec.name }

    fun isMetered(): Boolean = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

    /** Free bytes where models are stored. */
    fun freeBytes(): Long = DownloadTuning.freeBytes(root)

    /** Bytes of [q] saved in [dir] by an earlier, unfinished download; with [reserved], what the file holds on disk if more. */
    private fun partialIn(dir: File, q: QuantFile, reserved: Boolean): Long {
        val part = File(dir, q.file + ".part")
        val chunks = File(dir, q.file + ".chunks")
        val saved = when {
            !part.exists() -> return 0L
            chunks.exists() -> chunksDoneBytes(runCatching { chunks.readText() }.getOrDefault(""), part.length(), DownloadTuning.chunk)
            else -> part.length()
        }
        return if (reserved) max(saved, DownloadTuning.allocated(part)) else saved
    }

    /** Bytes of [q] already on disk from an earlier, unfinished download. A reserved file counts whole: its space is taken. */
    fun downloadedBytes(q: QuantFile): Long = root.listFiles().orEmpty().maxOfOrNull { partialIn(it, q, reserved = true) } ?: 0L

    /** Bytes already downloaded by the unfinished download of [id]; 0 when there is none. */
    fun partialBytes(id: String): Long = runCatching {
        val q = CatalogParser.json.decodeFromString(InstalledModel.serializer(), File(dirOf(id), "pending.json").readText()).quant
        partialIn(dirOf(id), q, reserved = false)
    }.getOrDefault(0L)

    fun download(spec: ModelSpec, quant: QuantFile, requireUnmetered: Boolean) {
        dirOf(spec.id).mkdirs()
        File(dirOf(spec.id), "pending.json").writeText(
            CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, quant))
        )
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_ID to spec.id, DownloadWorker.KEY_URL to spec.url(quant)))
            // No storage constraint: a full phone would make the download wait silently. The space is checked
            // up front instead, with a message.
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (requireUnmetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build()
            )
            .addTag(TAG)
            // Remembered on the work itself so the waiting message can tell "Wi-Fi only" from "any network".
            .apply { if (requireUnmetered) addTag(TAG_WIFI_ONLY) }
            .build()
        wm.enqueueUniqueWork(workName(spec.id), ExistingWorkPolicy.REPLACE, req)
    }

    fun cancel(id: String) = wm.cancelUniqueWork(workName(id))

    // Failed works the person gave up on: WorkManager keeps them, the screens must not show them.
    private val dismissed = MutableStateFlow(emptySet<UUID>())

    /**
     * Stops the download of [id] (if any), forgets a failure and deletes what was downloaded so far. The worker
     * may still be winding down: it deletes again when it sees pending.json gone (see DownloadWorker).
     */
    suspend fun giveUp(id: String) = withContext(Dispatchers.IO) {
        wm.cancelUniqueWork(workName(id)).await()
        wm.getWorkInfosForUniqueWork(workName(id)).get().filter { it.state == WorkInfo.State.FAILED }
            .forEach { f -> dismissed.update { it + f.id } }
        dirOf(id).listFiles()?.filter { it.name == "pending.json" || it.name.endsWith(".part") || it.name.endsWith(".chunks") }
            ?.forEach { it.delete() }
        dirOf(id).delete() // only succeeds when empty
    }

    fun downloadState(id: String): Flow<DownloadState> =
        combine(wm.getWorkInfosForUniqueWorkFlow(workName(id)), network, dismissed) { infos, net, gone ->
            val info = infos.firstOrNull() ?: return@combine DownloadState.Idle
            when (info.state) {
                WorkInfo.State.RUNNING -> DownloadState.Running(
                    info.progress.getLong(DownloadWorker.KEY_DONE, 0),
                    info.progress.getLong(DownloadWorker.KEY_TOTAL, 0),
                    info.progress.getLong(DownloadWorker.KEY_SPEED, 0),
                )
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED ->
                    DownloadState.Waiting(waitReason(net, TAG_WIFI_ONLY in info.tags, info.runAttemptCount))
                WorkInfo.State.FAILED -> if (info.id in gone) DownloadState.Idle else DownloadState.Failed(
                    info.outputData.getString(DownloadWorker.KEY_ERROR) ?: DownloadError.SERVER.text()
                )
                // WorkManager keeps a finished job: after the AI was deleted it is not "almost ready" any more.
                WorkInfo.State.SUCCEEDED ->
                    if (File(dirOf(id), "model.json").exists()) { refresh(); DownloadState.Done } else DownloadState.Idle
                WorkInfo.State.CANCELLED -> DownloadState.Idle
            }
        }.distinctUntilChanged()

    fun delete(id: String) {
        cancel(id)
        dirOf(id).listFiles()
            ?.filter { n -> listOf(".gguf", ".part", ".chunks", ".json", ".tmp").any { n.name.endsWith(it) } }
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
        const val TAG_WIFI_ONLY = "wifi-only"
        fun workName(id: String) = "download-$id"
    }
}
