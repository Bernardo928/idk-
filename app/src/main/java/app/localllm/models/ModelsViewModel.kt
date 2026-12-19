package app.localllm.models

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.localllm.LocalLlmApp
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

    fun ctx() = device.autoContext(settings.value?.liteMode == true)

    fun best(spec: ModelSpec): QuantFile? =
        QuantAdvisor.best(spec, device.totalRamBytes, ctx(), settings.value?.liteMode == true)

    fun fits(spec: ModelSpec, q: QuantFile) =
        QuantAdvisor.fits(spec, q, device.totalRamBytes, ctx(), settings.value?.liteMode == true)

    fun state(id: String) = repo.downloadState(id)

    fun install(spec: ModelSpec, quant: QuantFile) {
        val saver = settings.value?.dataSaver ?: true
        when (NetworkPolicy.decide(saver, repo.isMetered())) {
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

    fun cancel(id: String) = repo.cancel(id)

    fun delete(id: String) = viewModelScope.launch {
        a.engines.unload()
        repo.delete(id)
    }

    fun use(id: String) = viewModelScope.launch { a.settings.setActiveModel(id) }
}
