package app.localllm.models

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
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
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/** Resumable GGUF download into files/models/<id>/<file>.part: parallel ranges when the server allows. */
class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString(KEY_ID) ?: return@withContext Result.failure()
        val url = inputData.getString(KEY_URL) ?: return@withContext Result.failure()
        val dir = File(applicationContext.filesDir, "models/$id").apply { mkdirs() }
        val pending = File(dir, "pending.json")
        val meta = runCatching {
            CatalogParser.json.decodeFromString(InstalledModel.serializer(), pending.readText())
        }.getOrNull() ?: return@withContext Result.failure(workDataOf(KEY_ERROR to "Metadados ausentes"))

        val target = File(dir, meta.quant.file)
        val part = File(dir, meta.quant.file + ".part")
        runCatching { setForeground(foreground(meta.spec.name, 0)) }

        try {
            val probe = probe(url)
            val ok = if (probe != null && probe.second >= PARALLEL_MIN) {
                parallel(probe.first, url, part, probe.second, File(dir, meta.quant.file + ".chunks"), meta.spec.name)
            } else {
                single(url, part, meta.spec.name)
            }
            if (ok == null) return@withContext Result.failure()
            if (!ok) return@withContext Result.retry()
            if (!isGguf(part)) {
                part.delete()
                return@withContext Result.failure(workDataOf(KEY_ERROR to "O arquivo não é GGUF"))
            }
            target.delete()
            part.renameTo(target)
            // Switching quantization: remove the previous GGUF of this model.
            dir.listFiles()?.filter { it.name.endsWith(".gguf") && it.name != target.name }?.forEach { it.delete() }
            val real = meta.copy(quant = meta.quant.copy(sizeBytes = target.length()))
            File(dir, "model.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), real))
            pending.delete()
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 5) Result.retry()
            else Result.failure(workDataOf(KEY_ERROR to (e.message ?: e.javaClass.simpleName)))
        }
    }

    /**
     * Asks for byte 0 only. Returns the final URL (after redirects to the CDN) and the file
     * size when the server supports ranges; null when it does not.
     */
    private fun probe(url: String): Pair<String, Long>? = runCatching {
        val c = open(url).apply { setRequestProperty("Range", "bytes=0-0") }
        try {
            if (c.responseCode != 206) return@runCatching null
            val total = c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: return@runCatching null
            c.url.toString() to total
        } finally { c.disconnect() }
    }.getOrNull()

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = true
        connectTimeout = 20_000
        readTimeout = 60_000
        setRequestProperty("User-Agent", "LocalLLM-Android")
    }

    private suspend fun report(name: String, done: Long, total: Long) {
        setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
        val pct = if (total > 0) (done * 100 / total).toInt() else 0
        runCatching { setForeground(foreground(name, pct)) }
    }

    /**
     * Several connections at once, each fetching 16 MB pieces from a shared queue: one stream
     * from the CDN is often capped well below the phone's bandwidth. Finished pieces are
     * written to a .chunks file, so a stopped download resumes without starting over.
     * Returns true when complete, false to retry later, null when stopped.
     */
    private suspend fun parallel(cdnUrl: String, origUrl: String, part: File, total: Long, state: File, name: String): Boolean? = coroutineScope {
        val n = ((total + CHUNK - 1) / CHUNK).toInt()
        val saved = state.takeIf { it.exists() && part.exists() && part.length() == total }?.readText().orEmpty()
        val done = BooleanArray(n) { saved.getOrNull(it) == '1' }
        val bytes = AtomicLong((0 until n).filter { done[it] }.sumOf { chunkLen(it, total) })
        val queue = Channel<Int>(Channel.UNLIMITED).apply { (0 until n).filterNot { done[it] }.forEach { trySend(it) }; close() }
        var url = cdnUrl
        RandomAccessFile(part, "rw").use { raf ->
            if (raf.length() != total) raf.setLength(total)
            val ch = raf.channel
            val reporter = launch { while (true) { report(name, bytes.get(), total); delay(500) } }
            val ok = (0 until WORKERS).map {
                async(Dispatchers.IO) {
                    for (i in queue) {
                        var tries = 0
                        while (true) {
                            if (isStopped) return@async false
                            val start = i * CHUNK
                            val end = start + chunkLen(i, total) - 1
                            var got = 0L
                            val r = runCatching {
                                val c = open(url).apply { setRequestProperty("Range", "bytes=$start-$end") }
                                try {
                                    // Signed CDN links expire: get a fresh one from the original URL.
                                    if (c.responseCode == 403 || c.responseCode == 410) { url = probe(origUrl)?.first ?: url; error("expired") }
                                    if (c.responseCode != 206) error("HTTP ${c.responseCode}")
                                    c.inputStream.use { input ->
                                        val buf = ByteArray(1 shl 17)
                                        while (true) {
                                            if (isStopped) return@runCatching
                                            val k = input.read(buf)
                                            if (k < 0) break
                                            ch.write(ByteBuffer.wrap(buf, 0, k), start + got)
                                            got += k; bytes.addAndGet(k.toLong())
                                        }
                                    }
                                } finally { c.disconnect() }
                            }
                            if (r.isSuccess && got == end - start + 1) {
                                synchronized(done) {
                                    done[i] = true
                                    state.writeText(String(CharArray(n) { if (done[it]) '1' else '0' }))
                                }
                                break
                            }
                            bytes.addAndGet(-got) // the piece is fetched again from its start
                            if (isStopped) return@async false
                            if (++tries >= 4) return@async false
                            delay(1000L * tries)
                        }
                    }
                    true
                }
            }.awaitAll().all { it }
            reporter.cancel()
            when {
                isStopped -> null
                ok && done.all { it } -> { ch.force(false); state.delete(); true }
                else -> false
            }
        }
    }

    private fun chunkLen(i: Int, total: Long) = minOf(CHUNK, total - i * CHUNK)

    /** One stream with HTTP Range resume: for servers without range support or small files. */
    private suspend fun single(url: String, part: File, name: String): Boolean? {
        var have = if (part.exists()) part.length() else 0L
        val conn = open(url).apply { if (have > 0) setRequestProperty("Range", "bytes=$have-") }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            if (code in 500..599) return false
            throw IllegalStateException("HTTP $code")
        }
        if (code == 200) have = 0 // server ignored Range: start over
        val total = have + conn.contentLengthLong.coerceAtLeast(0)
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
        conn.disconnect()
        return !(total > 0 && have < total)
    }

    private fun isGguf(f: File): Boolean = runCatching {
        f.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && String(b) == "GGUF" }
    }.getOrDefault(false)

    private fun foreground(name: String, pct: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Baixando $name")
            .setProgress(100, pct, pct == 0)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(id.hashCode(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(id.hashCode(), n)
    }

    companion object {
        const val KEY_ID = "id"
        const val KEY_URL = "url"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_ERROR = "error"
        private const val CHANNEL = "downloads"
        private const val CHUNK = 16L shl 20       // 16 MB per request
        private const val WORKERS = 4              // parallel connections
        private const val PARALLEL_MIN = 64L shl 20 // smaller files: one stream
    }
}
