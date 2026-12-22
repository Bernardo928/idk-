package app.localllm.models

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileDescriptor
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.SSLException
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// Pure download logic: no Android types, so it runs in plain unit tests.

/** Why a queued download is not moving yet. */
enum class WaitReason { WIFI, INTERNET, STARTING, RETRY }

fun WaitReason.text(): String = when (this) {
    WaitReason.WIFI -> "Esperando o Wi-Fi. Começa sozinho quando o celular conectar."
    WaitReason.INTERNET -> "Sem internet. Continua sozinho quando voltar."
    WaitReason.STARTING -> "Preparando para baixar"
    WaitReason.RETRY -> "Deu um problema. Vamos tentar de novo em instantes."
}

/** What the phone's network offers right now. */
enum class NetKind { NONE, UNMETERED, METERED }

/** [hasInternet] and [validated] must both hold, the same bar WorkManager uses for its network constraint. */
fun netKindOf(hasInternet: Boolean, validated: Boolean, notMetered: Boolean): NetKind = when {
    !hasInternet || !validated -> NetKind.NONE
    notMetered -> NetKind.UNMETERED
    else -> NetKind.METERED
}

/**
 * The reason a queued download waits, from the real network. No network always wins: even a Wi-Fi-only
 * download is not waiting for Wi-Fi if there is nothing at all.
 */
fun waitReason(net: NetKind, wifiOnly: Boolean, attempts: Int): WaitReason = when {
    net == NetKind.NONE -> WaitReason.INTERNET
    wifiOnly && net == NetKind.METERED -> WaitReason.WIFI
    attempts > 0 -> WaitReason.RETRY
    else -> WaitReason.STARTING
}

/** Average speed over the last [windowMs]; reports 0 (unknown) until [warmupMs] of measuring. */
class SpeedMeter(private val windowMs: Long = 5_000, private val warmupMs: Long = 3_000) {
    private val times = ArrayDeque<Long>()
    private val bytes = ArrayDeque<Long>()
    private var startedAt = -1L

    fun add(nowMs: Long, totalBytes: Long) {
        if (startedAt < 0) startedAt = nowMs
        times.addLast(nowMs); bytes.addLast(totalBytes)
        // Keep one sample at or before the window edge so the window is always fully covered.
        while (times.size > 1 && times[1] <= nowMs - windowMs) { times.removeFirst(); bytes.removeFirst() }
    }

    fun bytesPerSec(): Long {
        if (times.size < 2 || times.last() - startedAt < warmupMs) return 0
        val span = times.last() - times.first()
        if (span <= 0) return 0
        return max(0L, (bytes.last() - bytes.first()) * 1000 / span)
    }
}

/** At most one event per [intervalMs]: keeps the notification from being rewritten more than once a second. */
class RateLimit(private val intervalMs: Long) {
    private var last = Long.MIN_VALUE
    fun tryAcquire(nowMs: Long): Boolean {
        if (last != Long.MIN_VALUE && nowMs - last < intervalMs) return false
        last = nowMs
        return true
    }
}

/** "menos de 1 min", "5 min", "1 h 20 min". */
fun formatEta(seconds: Long): String {
    val minutes = ceil(seconds / 60.0).toLong()
    return when {
        seconds < 60 -> "menos de 1 min"
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h" + if (minutes % 60 > 0) " ${minutes % 60} min" else ""
    }
}

/** "42%, faltam 3 min"; no estimate yet: just the percentage. */
fun progressText(percent: Int, secondsLeft: Long?): String =
    if (secondsLeft == null) "$percent%" else "$percent%, faltam ${formatEta(secondsLeft)}"

fun readyText(name: String) = "Pronto! Toque para conversar com $name"

private val br = Locale("pt", "BR")

/** Rounds up, so the number shown is always enough to free. */
fun formatSizeUp(bytes: Long): String =
    if (bytes >= 1_000_000_000L) "%.1f GB".format(br, ceil(bytes / 1e8) / 10)
    else "${ceil(bytes / 1e6).toLong().coerceAtLeast(1)} MB"

/** Free space kept after the download, so the phone does not run dry. */
const val SPACE_MARGIN = 500L * 1024 * 1024

/** Bytes still missing to download [sizeBytes], counting what is [alreadyBytes] on disk; 0 when it fits. */
fun spaceMissing(sizeBytes: Long, alreadyBytes: Long, freeBytes: Long): Long =
    max(0L, sizeBytes - alreadyBytes.coerceIn(0, max(sizeBytes, 0)) + SPACE_MARGIN - freeBytes)

fun noSpaceMessage(missing: Long) =
    if (missing > 0) "Faltam ${formatSizeUp(missing)} livres no celular. Apague fotos, vídeos ou apps e tente de novo."
    else "Não há espaço livre suficiente no celular. Apague fotos, vídeos ou apps e tente de novo."

/** Size of piece [i] of a file of [total] bytes cut in pieces of [chunk] bytes. */
fun chunkLen(i: Int, total: Long, chunk: Long): Long = min(chunk, total - i * chunk)

/** Bytes already safe on disk, from the .chunks marker ('1' per finished piece). */
fun chunksDoneBytes(marker: String, total: Long, chunk: Long): Long =
    marker.indices.filter { marker[it] == '1' && it * chunk < total }.sumOf { chunkLen(it, total, chunk) }

/** Why a download ended for good, in words a person understands. */
enum class DownloadError { NO_SPACE, GONE, LOGIN, CORRUPT, NO_INTERNET, SERVER, SAVE }

fun DownloadError.text(missing: Long = 0): String = when (this) {
    DownloadError.NO_SPACE -> noSpaceMessage(missing)
    DownloadError.GONE -> "Este arquivo saiu do ar. Tente outra versão ou volte mais tarde."
    DownloadError.LOGIN -> "O dono desta IA pede cadastro no site para baixar. Escolha outra IA."
    DownloadError.CORRUPT -> "O arquivo veio com defeito. Toque em Tentar de novo."
    DownloadError.NO_INTERNET -> "Sem internet. Confira a conexão e toque em Tentar de novo. O que já foi baixado fica guardado."
    DownloadError.SERVER -> "O lugar de onde a IA é baixada não respondeu. Tente de novo daqui a pouco."
    DownloadError.SAVE -> "Não foi possível terminar a instalação. O que você já tinha continua funcionando. Toque em Tentar de novo."
}

/** Raised to end a download without retrying. */
class DownloadException(val error: DownloadError, val missing: Long = 0) : Exception(error.name)

fun isNoSpace(e: Throwable): Boolean =
    generateSequence(e) { it.cause }.any { it.message?.let { m -> "ENOSPC" in m || "No space left" in m } == true }

fun errorFor(e: Throwable): DownloadError = when {
    e is DownloadException -> e.error
    isNoSpace(e) -> DownloadError.NO_SPACE
    e is UnknownHostException || e is ConnectException || e is SocketTimeoutException ||
        e is SocketException || e is SSLException -> DownloadError.NO_INTERNET
    else -> DownloadError.SERVER
}

/** Answers worth trying again: the server is busy or slow, not saying no. */
fun isTransientHttp(code: Int) = code == 408 || code == 429 || code in 500..599

/** Other 4xx answers will not get better by waiting: the file is gone, or it needs an account. */
fun errorForHttp(code: Int): DownloadError = when {
    code == 401 || code == 403 -> DownloadError.LOGIN
    isTransientHttp(code) || code !in 400..499 -> DownloadError.SERVER
    else -> DownloadError.GONE
}

/** The SHA-256 an Ollama blob address carries ("sha256:<hex>" or "sha256-<hex>"), lowercase; null when it has none. */
fun shaFromUrl(url: String): String? =
    Regex("""sha256[:-]([0-9a-fA-F]{64})(?![0-9a-fA-F])""").find(url)?.groupValues?.get(1)?.lowercase()

/** The SHA-256 in a Hugging Face "x-linked-etag" header (64 hex digits in quotes), lowercase; null otherwise. */
fun shaFromEtag(etag: String?): String? =
    etag?.let { Regex(""""?([0-9a-fA-F]{64})"?""").matchEntire(it.trim().removePrefix("W/"))?.groupValues?.get(1)?.lowercase() }

/** SHA-256 of [f] as lowercase hex. Reads in big blocks and stops when the coroutine is cancelled. */
suspend fun sha256Hex(f: File): String = withContext(Dispatchers.IO) {
    val md = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { input ->
        val buf = ByteArray(1 shl 20)
        while (true) {
            ensureActive()
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    md.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Makes the finished [part] the model file. The old version of this model is deleted only after the new one
 * is in place; any failure leaves the old one (and its model.json) untouched.
 */
fun promote(dir: File, part: File, meta: InstalledModel): Boolean = try {
    val target = File(dir, meta.quant.file)
    Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
    val tmp = File(dir, "model.json.tmp")
    tmp.writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), meta))
    Files.move(tmp.toPath(), File(dir, "model.json").toPath(), StandardCopyOption.ATOMIC_MOVE)
    dir.listFiles()?.filter {
        (it.name.endsWith(".gguf") && it.name != target.name) || it.name.endsWith(".part") || it.name.endsWith(".chunks")
    }?.forEach { it.delete() }
    File(dir, "pending.json").delete()
    true
} catch (e: Exception) {
    false
}

/** Gemma 4 E2B when it fits the phone; otherwise the first one that fits; otherwise the smallest. */
fun recommendedSpec(models: List<ModelSpec>, totalRamBytes: Long, ctx: Int, liteMode: Boolean): ModelSpec {
    fun fits(m: ModelSpec) = QuantAdvisor.best(m, totalRamBytes, ctx, liteMode)
        ?.let { QuantAdvisor.fits(m, it, totalRamBytes, ctx, liteMode) } == true
    return models.firstOrNull { it.id.startsWith("gemma-4-e2b") && fits(it) }
        ?: models.firstOrNull(::fits)
        ?: models.minBy { m -> m.quants.minOfOrNull { it.sizeBytes } ?: Long.MAX_VALUE }
}

/** Test seams and tuning of the downloader. Defaults are the production values. */
internal object DownloadTuning {
    @Volatile var chunk = 16L shl 20            // 16 MB per request
    @Volatile var workers = 4                   // parallel connections
    @Volatile var parallelMin = 64L shl 20      // smaller files: one stream
    @Volatile var retryDelayMs = 1000L
    @Volatile var freeBytes: (File) -> Long = { it.usableSpace }

    /** Reserves [n] bytes for the file behind the descriptor, so another download cannot take the room. */
    @Volatile var reserve: (FileDescriptor, Long) -> Unit = { fd, n -> android.system.Os.posix_fallocate(fd, 0, n) }

    /** Space the file really occupies on disk: a reserved or sparse file differs from its length. 0 when unknown. */
    @Volatile var allocated: (File) -> Long = { f -> runCatching { android.system.Os.stat(f.path).st_blocks * 512 }.getOrDefault(0L) }

    /** Redirects must go https to https; tests with a local server turn this off. */
    @Volatile var httpsOnlyRedirects = true
}
