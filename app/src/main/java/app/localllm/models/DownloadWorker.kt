package app.localllm.models

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/** Resumable GGUF download into files/models/<id>/<file>.part: parallel ranges when the server allows. */
class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    private val speed = SpeedMeter()
    private val notifyLimit = RateLimit(1_000)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString(KEY_ID) ?: return@withContext Result.failure()
        val url = inputData.getString(KEY_URL) ?: return@withContext Result.failure()
        val dir = File(applicationContext.filesDir, "models/$id").apply { mkdirs() }
        val pending = File(dir, "pending.json")
        val meta = runCatching {
            CatalogParser.json.decodeFromString(InstalledModel.serializer(), pending.readText())
        }.getOrNull() ?: return@withContext Result.failure(workDataOf(KEY_ERROR to DownloadError.SERVER.text()))

        val part = File(dir, meta.quant.file + ".part")
        val chunks = File(dir, meta.quant.file + ".chunks")
        runCatching { setForeground(foreground(meta.spec.name, 0, null)) }
        runCatching { applicationContext.getSystemService(NotificationManager::class.java).cancel(noteId) } // an old "could not download"

        try {
            val probe = probe(url)
            val total = probe.total
            val ok = if (total != null && total >= DownloadTuning.parallelMin) {
                parallel(probe.url, url, part, total, chunks, meta.spec.name)
            } else {
                single(url, part, chunks, meta.spec.name)
            }
            if (ok == null) return@withContext Result.failure()
            if (!ok) return@withContext Result.retry()
            // Check the whole file when the source says what it must be (also after a resume: every attempt asks again).
            val wrong = probe.sha?.let { sha256Hex(part) != it } == true
            if (wrong || !isGguf(part)) {
                part.delete(); chunks.delete()
                throw DownloadException(DownloadError.CORRUPT)
            }
            val real = meta.copy(quant = meta.quant.copy(sizeBytes = part.length()))
            if (!promote(dir, part, real)) throw DownloadException(DownloadError.SAVE)
            notifyReady(meta.spec.name)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Waiting will not help when there is no space, the file is gone or broken. Network and server
            // trouble are retried a few times.
            val final = e is DownloadException || isNoSpace(e) || runAttemptCount >= MAX_ATTEMPTS
            if (!final) Result.retry()
            else {
                notifyFailed(meta.spec.name)
                Result.failure(workDataOf(KEY_ERROR to errorFor(e).text((e as? DownloadException)?.missing ?: 0)))
            }
        } finally {
            // The person gave up (pending.json is gone): the system stopping the work keeps it, so a resume goes on.
            if (!pending.exists()) { part.delete(); chunks.delete() }
        }
    }

    /** [url] is where ranges work (after redirects to the CDN); [total] is the file size, null when the site does not take ranges. */
    private class Probed(val url: String, val total: Long?, val sha: String?)

    /**
     * Asks for byte 0 only, following redirects by hand (https to https) to read the SHA-256 Hugging Face puts on the
     * first answer. Trouble that may pass (no network, 408, 429, 5xx) throws, so the work is tried again and nothing
     * is deleted; only a clear "no ranges" answer sends the file down the single-stream path.
     */
    private fun probe(url: String): Probed {
        var cur = url
        var sha = shaFromUrl(url)
        repeat(MAX_REDIRECTS + 1) {
            val c = open(cur).apply { instanceFollowRedirects = false; setRequestProperty("Range", "bytes=0-0") }
            try {
                val code = c.responseCode
                sha = sha ?: shaFromEtag(c.getHeaderField("x-linked-etag"))
                when {
                    code in 301..303 || code == 307 || code == 308 -> {
                        val next = URL(URL(cur), c.getHeaderField("Location") ?: throw IOException("redirect without a place")).toString()
                        val safe = cur.startsWith("https://") && next.startsWith("https://")
                        if (DownloadTuning.httpsOnlyRedirects && !safe) throw DownloadException(DownloadError.SERVER)
                        cur = next
                    }
                    code == 206 -> return Probed(cur, c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull(), sha)
                    isTransientHttp(code) -> throw IOException("HTTP $code")
                    code in 400..499 && code != 416 -> throw DownloadException(errorForHttp(code))
                    code in 200..299 || code == 416 -> return Probed(cur, null, sha)
                    else -> throw IOException("HTTP $code")
                }
            } finally { c.disconnect() }
        }
        throw IOException("too many redirects")
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = true
        connectTimeout = 20_000
        readTimeout = 60_000
        setRequestProperty("User-Agent", "LocalLLM-Android")
    }

    /** Stops early when the phone cannot hold what is still missing. A reserved file counts as on disk. */
    private fun checkSpace(file: File, total: Long, already: Long) {
        val missing = spaceMissing(total, maxOf(already, DownloadTuning.allocated(file)), DownloadTuning.freeBytes(file.parentFile ?: file))
        if (missing > 0) throw DownloadException(DownloadError.NO_SPACE, missing)
    }

    private suspend fun report(name: String, done: Long, total: Long) {
        val now = System.currentTimeMillis()
        speed.add(now, done)
        val bps = speed.bytesPerSec()
        setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total, KEY_SPEED to bps))
        if (notifyLimit.tryAcquire(now)) {
            val pct = if (total > 0) (done * 100 / total).toInt() else 0
            val left = if (bps > 0 && total > 0) (maxOf(total - done, 0) + bps - 1) / bps else null
            runCatching { setForeground(foreground(name, pct, left)) }
        }
    }

    /**
     * Several connections at once, each fetching 16 MB pieces from a shared queue: one stream
     * from the CDN is often capped well below the phone's bandwidth. Finished pieces are
     * written to a .chunks file, so a stopped download resumes without starting over.
     * Returns true when complete, false to retry later, null when stopped.
     */
    private suspend fun parallel(cdnUrl: String, origUrl: String, part: File, total: Long, state: File, name: String): Boolean? = coroutineScope {
        val chunk = DownloadTuning.chunk
        val n = ((total + chunk - 1) / chunk).toInt()
        val saved = state.takeIf { it.exists() && part.exists() && part.length() == total }?.readText().orEmpty()
            .takeIf { it.length == n }.orEmpty()
        val done = BooleanArray(n) { saved.getOrNull(it) == '1' }
        val bytes = AtomicLong((0 until n).filter { done[it] }.sumOf { chunkLen(it, total, chunk) })
        checkSpace(part, total, bytes.get())
        // Marks this as a piece-by-piece file from the start: its length is the full size, not the progress.
        if (!state.exists()) state.writeText("0".repeat(n))
        val queue = Channel<Int>(Channel.UNLIMITED).apply { (0 until n).filterNot { done[it] }.forEach { trySend(it) }; close() }
        var url = cdnUrl
        RandomAccessFile(part, "rw").use { raf ->
            if (raf.length() != total) raf.setLength(total)
            // Take the room now, so a second download cannot fill the phone meanwhile. Not every file system can.
            runCatching { DownloadTuning.reserve(raf.fd, total) }.exceptionOrNull()?.let {
                if (isNoSpace(it)) throw DownloadException(DownloadError.NO_SPACE, spaceMissing(total, maxOf(bytes.get(), DownloadTuning.allocated(part)), DownloadTuning.freeBytes(part)))
            }
            val ch = raf.channel
            val reporter = launch { while (true) { report(name, bytes.get(), total); delay(500) } }
            val ok = (0 until DownloadTuning.workers).map {
                async(Dispatchers.IO) {
                    for (i in queue) {
                        var tries = 0
                        val start = i * chunk
                        val len = chunkLen(i, total, chunk)
                        val end = start + len - 1
                        var got = 0L // bytes of this piece already written: a retry continues from there
                        while (true) {
                            if (isStopped) return@async false
                            val r = runCatching {
                                val c = open(url).apply { setRequestProperty("Range", "bytes=${start + got}-$end") }
                                try {
                                    // Signed CDN links expire: get a fresh one from the original URL.
                                    val code = c.responseCode
                                    if (code == 403 || code == 410) { url = runCatching { probe(origUrl).takeIf { it.total != null }?.url }.getOrNull() ?: url; error("expired") }
                                    if (code in 400..499 && !isTransientHttp(code)) throw DownloadException(errorForHttp(code))
                                    if (code != 206) error("HTTP $code")
                                    c.inputStream.use { input ->
                                        val buf = ByteArray(1 shl 17)
                                        while (true) {
                                            if (isStopped) return@runCatching
                                            val k = input.read(buf)
                                            if (k < 0) break
                                            // A channel may take only part of the buffer.
                                            val bb = ByteBuffer.wrap(buf, 0, k)
                                            var at = start + got
                                            while (bb.hasRemaining()) at += ch.write(bb, at)
                                            got += k; bytes.addAndGet(k.toLong())
                                        }
                                    }
                                } finally { c.disconnect() }
                            }
                            r.exceptionOrNull()?.let { if (it is DownloadException || isNoSpace(it)) throw it }
                            if (r.isSuccess && got == len) {
                                synchronized(done) {
                                    done[i] = true
                                    state.writeText(String(CharArray(n) { if (done[it]) '1' else '0' }))
                                }
                                break
                            }
                            if (isStopped) return@async false
                            if (++tries >= 4) return@async false
                            delay(DownloadTuning.retryDelayMs * tries)
                        }
                    }
                    true
                }
            }.awaitAll().all { it }
            reporter.cancel()
            when {
                isStopped -> null
                ok && done.all { it } -> { ch.force(false); true }
                else -> false
            }
        }
    }

    /** One stream with HTTP Range resume: for servers without range support or small files. */
    private suspend fun single(url: String, part: File, state: File, name: String): Boolean? {
        // A .part with a .chunks is a full-size file with holes, not a stream to continue: start clean.
        if (state.exists()) { part.delete(); state.delete() }
        var have = if (part.exists()) part.length() else 0L
        val conn = open(url).apply { if (have > 0) setRequestProperty("Range", "bytes=$have-") }
        try {
            val code = conn.responseCode
            if (code == 416) { part.delete(); return false } // the partial file is not usable: start over
            if (code !in 200..299) {
                if (isTransientHttp(code)) return false
                throw DownloadException(errorForHttp(code))
            }
            if (code == 200) have = 0 // server ignored Range: start over
            val total = have + conn.contentLengthLong.coerceAtLeast(0)
            if (total > 0) checkSpace(part, total, have)
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(have)
                out.seek(have)
                conn.inputStream.use { input ->
                    val buf = ByteArray(1 shl 17)
                    var lastReport = 0L
                    while (true) {
                        if (isStopped) return null
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        have += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 500) { lastReport = now; report(name, have, total) }
                    }
                }
            }
            return !(total > 0 && have < total)
        } finally { conn.disconnect() }
    }

    private fun isGguf(f: File): Boolean = runCatching {
        f.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && String(b) == "GGUF" }
    }.getOrDefault(false)

    private fun ensureChannels(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT < 26) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Baixando IAs", NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null) })
        nm.createNotificationChannel(NotificationChannel(CHANNEL_READY, "IA pronta", NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** Opens the app's launcher screen; immutable, so no other app can change what it starts. */
    private fun openApp(): PendingIntent? {
        val intent = applicationContext.packageManager.getLaunchIntentForPackage(applicationContext.packageName) ?: return null
        return PendingIntent.getActivity(applicationContext, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun foreground(name: String, pct: Int, secondsLeft: Long?): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        ensureChannels(nm)
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Baixando $name")
            .setContentText(progressText(pct, secondsLeft))
            .setProgress(100, pct, pct == 0)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(id.hashCode(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(id.hashCode(), n)
    }

    private fun notifyReady(name: String) = runCatching {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        ensureChannels(nm)
        val n = NotificationCompat.Builder(applicationContext, CHANNEL_READY)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("IA pronta")
            .setContentText(readyText(name))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        nm.notify(noteId, n)
    }

    private fun notifyFailed(name: String) = runCatching {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        ensureChannels(nm)
        val n = NotificationCompat.Builder(applicationContext, CHANNEL_READY)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Não foi possível baixar")
            .setContentText(name)
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        nm.notify(noteId, n)
    }

    private val noteId get() = READY_ID_BASE + inputData.getString(KEY_ID).orEmpty().hashCode()

    companion object {
        const val KEY_ID = "id"
        const val KEY_URL = "url"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_SPEED = "speed"
        const val KEY_ERROR = "error"
        private const val CHANNEL = "downloads"
        private const val CHANNEL_READY = "ia_ready"
        private const val READY_ID_BASE = 1_000_000
        private const val MAX_ATTEMPTS = 5
        private const val MAX_REDIRECTS = 5
    }
}
