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
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/** Resumable GGUF download (HTTP Range) into files/models/<id>/<file>.part. */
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
            var have = if (part.exists()) part.length() else 0L
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "LocalLLM-Android")
                if (have > 0) setRequestProperty("Range", "bytes=$have-")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return@withContext if (code in 500..599) Result.retry()
                else Result.failure(workDataOf(KEY_ERROR to "HTTP $code"))
            }
            if (code == 200) have = 0 // server ignored Range: start over
            val total = have + conn.contentLengthLong.coerceAtLeast(0)
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(have)
                out.seek(have)
                conn.inputStream.use { input ->
                    val buf = ByteArray(1 shl 16)
                    var lastReport = 0L
                    while (true) {
                        if (isStopped) return@withContext Result.failure()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        have += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 500) {
                            lastReport = now
                            setProgress(workDataOf(KEY_DONE to have, KEY_TOTAL to total))
                            val pct = if (total > 0) (have * 100 / total).toInt() else 0
                            runCatching { setForeground(foreground(meta.spec.name, pct)) }
                        }
                    }
                }
            }
            conn.disconnect()
            if (total > 0 && have < total) return@withContext Result.retry()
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
    }
}
