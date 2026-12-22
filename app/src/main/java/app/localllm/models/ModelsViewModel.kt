package app.localllm.models

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.localllm.LocalLlmApp
import app.localllm.cloud.CloudStore
import app.localllm.cloud.CloudTarget
import app.localllm.cloud.defaultModel
import app.localllm.cloud.Provider
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** A download the user must confirm because the data saver is on and the network is metered. */
data class PendingInstall(val spec: ModelSpec, val quant: QuantFile)

class ModelsViewModel(app: Application) : AndroidViewModel(app) {
    private val a = app as LocalLlmApp
    val repo = a.models
    val device = a.device
    val catalog = repo.catalog.models
    val installed = repo.installed
    val settings = a.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val confirm = mutableStateOf<PendingInstall?>(null)

    /** A message for the screen to show, e.g. when the phone is too full to install. Null when there is none. */
    val notice = mutableStateOf<String?>(null)

    /** Gemma 4 E2B when it fits this phone; otherwise the one that fits. */
    val recommended: ModelSpec
        get() = recommendedSpec(catalog, device.totalRamBytes, ctx(), settings.value?.liteMode == true)

    /** Bytes the phone still lacks to install [q], counting what is already downloaded; 0 when it fits. */
    fun missingSpace(q: QuantFile): Long = spaceMissing(q.sizeBytes, repo.downloadedBytes(q), repo.freeBytes())

    fun ctx() = device.autoContext(settings.value?.liteMode == true)

    fun best(spec: ModelSpec): QuantFile? =
        QuantAdvisor.best(spec, device.totalRamBytes, ctx(), settings.value?.liteMode == true)

    fun fits(spec: ModelSpec, q: QuantFile) =
        QuantAdvisor.fits(spec, q, device.totalRamBytes, ctx(), settings.value?.liteMode == true)

    fun state(id: String) = repo.downloadState(id)

    fun install(spec: ModelSpec, quant: QuantFile) {
        val missing = missingSpace(quant)
        if (missing > 0) {
            notice.value = noSpaceMessage(missing)
            return
        }
        notice.value = null
        val saver = settings.value?.dataSaver ?: true
        // Offline is not "metered": the download is queued and says it waits for internet.
        when (NetworkPolicy.decide(saver, repo.network.value == NetKind.METERED)) {
            DownloadDecision.ASK_METERED -> confirm.value = PendingInstall(spec, quant)
            DownloadDecision.ALLOWED -> repo.download(spec, quant, NetworkPolicy.requireUnmetered(saver, false))
        }
    }

    /** User answer to the data saver dialog: download now on mobile data, or wait for Wi-Fi. */
    fun resolve(useMobileData: Boolean) {
        val p = confirm.value ?: return
        confirm.value = null
        repo.download(p.spec, p.quant, requireUnmetered = !useMobileData)
    }

    /** The download the person asked to cancel while something was already downloaded: waits for the answer. */
    val confirmCancel = mutableStateOf<String?>(null)

    /** Cancels at once when nothing was downloaded yet; otherwise asks first (the answer comes to [resolveCancel]). */
    fun cancel(id: String) {
        if (repo.partialBytes(id) > 0) confirmCancel.value = id else giveUp(id)
    }

    fun resolveCancel(really: Boolean) {
        val id = confirmCancel.value ?: return
        confirmCancel.value = null
        if (really) giveUp(id)
    }

    /** Stops the download, forgets a failure and deletes the parts already downloaded. */
    fun giveUp(id: String) { viewModelScope.launch { repo.giveUp(id) } }

    fun delete(id: String) = viewModelScope.launch {
        a.engines.unload()
        repo.delete(id)
    }

    fun use(id: String) = viewModelScope.launch { a.settings.setActiveModel(id) }

    // --- Hugging Face / Ollama ---

    fun installHub(m: HubModel, f: HubFile) {
        val (spec, q) = Hub.toSpec(m, f)
        install(spec, q)
    }

    /** "Melhor" for a hub file list: the advisor's pick among files whose quant it knows. */
    fun bestHub(files: List<HubFile>): HubFile? {
        val spec = ModelSpec("x", "x", "x", "?", "", "", repo = "x", quants = files.map { QuantFile(it.quant?.label ?: it.label, it.file, it.sizeBytes) })
        val pick = best(spec) ?: return null
        return files.firstOrNull { it.file == pick.file && it.quant != null }
    }

    fun fitsHub(f: HubFile) = QuantAdvisor.fits(
        ModelSpec("x", "x", "x", "?", "", "", repo = "x", quants = emptyList()),
        QuantFile(f.quant?.label ?: "GGUF", f.file, f.sizeBytes), device.totalRamBytes, ctx(), settings.value?.liteMode == true,
    )

    // --- Cloud services ---

    val cloudConfigs = a.cloud.configs
    fun isConnected(p: Provider) = a.cloud.isConnected(p)
    fun baseUrl(p: Provider) = a.cloud.baseUrl(p)

    /** Saves the key (and address), checks it by listing models. Returns an error or null. */
    suspend fun connect(p: Provider, key: String, base: String?): String? {
        val url = base?.trim()?.trimEnd('/')?.ifEmpty { null }
        if (url != null && !CloudStore.isAllowedUrl(url)) return "Use https, ou http só para um PC na rede local."
        if (p.needsKey && key.isBlank() && !a.cloud.hasKey(p)) return "Cole a chave primeiro."
        val oldKey = a.cloud.key(p)
        if (key.isNotBlank()) a.cloud.setKey(p, key)
        val old = a.cloud.config(p)
        a.cloud.save(p, old.copy(baseUrl = url ?: old.baseUrl))
        return try {
            val models = a.cloudClient.listModels(p)
            val pick = old.model?.takeIf { it in models } ?: defaultModel(p, models)
            a.cloud.save(p, a.cloud.config(p).copy(models = models, model = pick))
            null
        } catch (e: Exception) {
            // A failed try must not cost the person a connection that was working.
            if (old.models.isEmpty()) a.cloud.disconnect(p)
            else { if (oldKey != null) a.cloud.setKey(p, oldKey); a.cloud.save(p, old) }
            e.message ?: "Não foi possível conectar. Tente de novo."
        }
    }

    fun chooseCloud(p: Provider, model: String) = viewModelScope.launch {
        a.cloud.save(p, a.cloud.config(p).copy(model = model))
        a.settings.setActiveModel(CloudTarget(p, model).key)
    }

    fun disconnect(p: Provider) = viewModelScope.launch {
        a.cloud.disconnect(p)
        val active = CloudTarget.parse(a.settings.flow.first().activeModelId)
        if (active?.provider == p) a.settings.setActiveModel(null)
    }
}
