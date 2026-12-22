package app.localllm

import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.localllm.models.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class DownloadStateTest {

    // ---- pure logic ----

    @Test fun noNetworkAlwaysSaysNoInternet() {
        assertEquals(WaitReason.INTERNET, waitReason(NetKind.NONE, wifiOnly = true, attempts = 0))
        assertEquals(WaitReason.INTERNET, waitReason(NetKind.NONE, wifiOnly = false, attempts = 3))
    }

    @Test fun meteredNetworkWithWifiOnlyWaitsForWifi() {
        assertEquals(WaitReason.WIFI, waitReason(NetKind.METERED, wifiOnly = true, attempts = 0))
        assertEquals(WaitReason.WIFI, waitReason(NetKind.METERED, wifiOnly = true, attempts = 2))
    }

    @Test fun goodNetworkIsStartingThenRetry() {
        assertEquals(WaitReason.STARTING, waitReason(NetKind.UNMETERED, wifiOnly = true, attempts = 0))
        assertEquals(WaitReason.STARTING, waitReason(NetKind.METERED, wifiOnly = false, attempts = 0))
        assertEquals(WaitReason.RETRY, waitReason(NetKind.UNMETERED, wifiOnly = true, attempts = 1))
        assertEquals(WaitReason.RETRY, waitReason(NetKind.METERED, wifiOnly = false, attempts = 4))
    }

    @Test fun waitTexts() {
        assertEquals("Esperando o Wi-Fi. Começa sozinho quando o celular conectar.", WaitReason.WIFI.text())
        assertEquals("Sem internet. Continua sozinho quando voltar.", WaitReason.INTERNET.text())
        assertEquals(4, WaitReason.entries.map { it.text() }.toSet().size)
    }

    @Test fun networkKind() {
        assertEquals(NetKind.NONE, netKindOf(hasInternet = false, validated = false, notMetered = true))
        assertEquals(NetKind.NONE, netKindOf(hasInternet = true, validated = false, notMetered = true))
        assertEquals(NetKind.UNMETERED, netKindOf(true, true, notMetered = true))
        assertEquals(NetKind.METERED, netKindOf(true, true, notMetered = false))
    }

    @Test fun runningFractionAndTimeLeft() {
        val r = DownloadState.Running(done = 250, total = 1000, bytesPerSec = 100)
        assertEquals(0.25f, r.fraction, 0.0001f)
        assertEquals(8L, r.secondsLeft) // 750 / 100 rounded up
        assertNull(DownloadState.Running(250, 1000, 0).secondsLeft)
        assertNull(DownloadState.Running(0, 0, 100).secondsLeft)
        assertEquals(0L, DownloadState.Running(1000, 1000, 100).secondsLeft)
    }

    @Test fun speedIsUnknownBeforeThreeSeconds() {
        val m = SpeedMeter()
        for (t in 0..2_900 step 500) m.add(t.toLong(), t * 1000L)
        assertEquals(0L, m.bytesPerSec())
        m.add(3_000, 3_000_000)
        assertEquals(1_000_000L, m.bytesPerSec())
    }

    @Test fun speedIsAverageOfLastFiveSeconds() {
        val m = SpeedMeter()
        // 1 MB/s for 10 s, then 2 MB/s for 5 s.
        for (t in 0..15_000 step 500) m.add(t.toLong(), if (t <= 10_000) t * 1000L else 10_000_000L + (t - 10_000) * 2000L)
        assertEquals(2_000_000L, m.bytesPerSec())
    }

    @Test fun speedDropsToZeroWhenStalled() {
        val m = SpeedMeter()
        for (t in 0..4_000 step 500) m.add(t.toLong(), t * 1000L)
        for (t in 4_500..10_000 step 500) m.add(t.toLong(), 4_000_000)
        assertEquals(0L, m.bytesPerSec())
    }

    @Test fun speedNeverNegative() {
        val m = SpeedMeter()
        m.add(0, 5_000_000); m.add(3_000, 1_000_000); m.add(4_000, 500_000)
        assertEquals(0L, m.bytesPerSec())
    }

    @Test fun notificationRateLimitIsOnePerSecond() {
        val r = RateLimit(1_000)
        assertTrue(r.tryAcquire(10_000))
        assertFalse(r.tryAcquire(10_400))
        assertFalse(r.tryAcquire(10_999))
        assertTrue(r.tryAcquire(11_000))
    }

    @Test fun etaText() {
        assertEquals("menos de 1 min", formatEta(30))
        assertEquals("1 min", formatEta(60))
        assertEquals("2 min", formatEta(61))
        assertEquals("59 min", formatEta(59 * 60))
        assertEquals("1 h", formatEta(3600))
        assertEquals("1 h 20 min", formatEta(80 * 60))
        assertEquals("42%", progressText(42, null))
        assertEquals("42%, faltam 3 min", progressText(42, 180))
    }

    @Test fun readyNotificationText() =
        assertEquals("Pronto! Toque para conversar com Gemma 4 E2B", readyText("Gemma 4 E2B"))

    @Test fun missingSpaceCountsFileAndMargin() {
        val gb = 1_000_000_000L
        assertEquals(0L, spaceMissing(3 * gb, 0, 3 * gb + SPACE_MARGIN))
        assertEquals(1L, spaceMissing(3 * gb, 0, 3 * gb + SPACE_MARGIN - 1))
        assertEquals(3 * gb + SPACE_MARGIN, spaceMissing(3 * gb, 0, 0))
    }

    @Test fun missingSpaceSubtractsWhatWasAlreadyDownloaded() {
        val gb = 1_000_000_000L
        assertEquals(0L, spaceMissing(3 * gb, 2 * gb, gb + SPACE_MARGIN))
        assertEquals(gb, spaceMissing(3 * gb, 2 * gb, SPACE_MARGIN)) // 1 GB still to fetch, nothing free beyond margin
        assertEquals(3 * gb + SPACE_MARGIN, spaceMissing(3 * gb, -5, 0))
        assertEquals(SPACE_MARGIN, spaceMissing(3 * gb, 9 * gb, 0)) // more than the file counts as the whole file
    }

    @Test fun noSpaceMessageNamesWhatIsMissing() {
        assertEquals("Faltam 1,8 GB livres no celular. Apague fotos, vídeos ou apps e tente de novo.", noSpaceMessage(1_750_000_000))
        assertEquals("Faltam 340 MB livres no celular. Apague fotos, vídeos ou apps e tente de novo.", noSpaceMessage(339_100_000))
        assertTrue(noSpaceMessage(0).startsWith("Não há espaço"))
    }

    @Test fun chunkBookkeeping() {
        assertEquals(10L, chunkLen(0, 25, 10))
        assertEquals(5L, chunkLen(2, 25, 10))
        assertEquals(15L, chunksDoneBytes("101", 25, 10)) // pieces 0 and 2: 10 + 5
        assertEquals(0L, chunksDoneBytes("000", 25, 10))
        assertEquals(0L, chunksDoneBytes("", 25, 10))
    }

    @Test fun errorMessagesAreForPeople() {
        DownloadError.entries.forEach {
            val t = it.text()
            assertFalse(t, Regex("HTTP|Exception|[0-9]{3}\\b", RegexOption.IGNORE_CASE).containsMatchIn(t))
        }
        assertEquals(DownloadError.GONE, errorForHttp(404))
        assertEquals(DownloadError.GONE, errorForHttp(410))
        assertEquals(DownloadError.SERVER, errorForHttp(503))
        assertEquals(DownloadError.SERVER, errorForHttp(408)) // busy, not gone: tried again
        assertEquals(DownloadError.SERVER, errorForHttp(429))
        assertEquals(DownloadError.LOGIN, errorForHttp(401))
        assertEquals(DownloadError.LOGIN, errorForHttp(403))
        assertEquals("O dono desta IA pede cadastro no site para baixar. Escolha outra IA.", DownloadError.LOGIN.text())
        assertEquals(DownloadError.NO_INTERNET, errorFor(java.net.UnknownHostException("x")))
        assertEquals(DownloadError.NO_SPACE, errorFor(java.io.IOException("write failed: ENOSPC (No space left on device)")))
        assertEquals(DownloadError.NO_SPACE, errorFor(RuntimeException(java.io.IOException("No space left on device"))))
        assertEquals(DownloadError.SERVER, errorFor(IllegalStateException("boom")))
    }

    @Test fun friendlyNamesOfEveryVersion() {
        assertEquals(
            listOf("Mínima", "Mínima", "Pequena", "Rápida", "Equilibrada", "Caprichada", "Quase original", "Original"),
            QuantType.entries.map { it.friendly },
        )
    }

    // ---- catalog ----

    private val catalog = CatalogParser.parse(File("src/main/assets/catalog.json").readText())
    private fun gib(x: Double) = (x * 1024 * 1024 * 1024).toLong()

    @Test fun everyModelHasPlainWordsAndTagline() {
        val banned = Regex("\\b(modelo|token|quantiza|contexto|temperatura|thread|gguf|prompt|benchmark|infer[eê]ncia|ram|cpu)", RegexOption.IGNORE_CASE)
        catalog.models.forEach { m ->
            assertTrue(m.id, m.plain.isNotBlank() && m.tagline.isNotBlank())
            listOf(m.summary, m.plain, m.tagline).forEach { t ->
                assertNull("${m.id}: '$t' has ${banned.find(t)?.value}", banned.find(t))
                assertFalse("${m.id}: dash in '$t'", '—' in t || '–' in t)
            }
        }
        assertEquals("Mais rápida", catalog.models.first { it.id.startsWith("gemma") }.tagline)
        assertEquals("Mais caprichada", catalog.models.first { it.id.startsWith("qwen") }.tagline)
    }

    @Test fun recommendedIsGemmaWhenItFits() {
        assertTrue(recommendedSpec(catalog.models, gib(7.4), 4096, false).id.startsWith("gemma-4-e2b"))
        assertTrue(recommendedSpec(catalog.models, gib(5.5), 2048, false).id.startsWith("gemma-4-e2b"))
    }

    @Test fun recommendedFallsBackToTheOneThatFitsOrSmallest() {
        // Only Qwen fits when Gemma is made too big.
        val big = catalog.models.map { if (it.id.startsWith("gemma")) it.copy(quants = it.quants.map { q -> q.copy(sizeBytes = q.sizeBytes * 10) }) else it }
        assertTrue(recommendedSpec(big, gib(7.4), 4096, false).id.startsWith("qwen"))
        // Nothing fits: still returns something, the smallest download.
        val tiny = recommendedSpec(catalog.models, gib(1.0), 1024, true)
        assertEquals(catalog.models.minBy { m -> m.quants.minOf { it.sizeBytes } }.id, tiny.id)
    }

    // ---- install(): space check ----

    private fun queued(app: LocalLlmApp, id: String) =
        androidx.work.WorkManager.getInstance(app).getWorkInfosForUniqueWork(ModelRepository.workName(id)).get().filter { !it.state.isFinished }

    @Test fun installOnAFullPhoneExplainsAndDoesNotQueue() {
        val app = ApplicationProvider.getApplicationContext<LocalLlmApp>()
        val vm = ModelsViewModel(app)
        val spec = catalog.models.first { it.id.startsWith("gemma") }
        val q = spec.quants.first { it.type == "Q4_0" }
        File(app.filesDir, "models").deleteRecursively()
        DownloadTuning.freeBytes = { 1_000_000_000L }
        val missing = q.sizeBytes + SPACE_MARGIN - 1_000_000_000L
        assertEquals(missing, vm.missingSpace(q))
        vm.install(spec, q)
        assertEquals(noSpaceMessage(missing), vm.notice.value)
        assertTrue(vm.notice.value!!.startsWith("Faltam 2,"))
        assertTrue(queued(app, spec.id).isEmpty())
    }

    @Test fun installWithRoomQueuesAndClearsTheNotice() {
        val app = ApplicationProvider.getApplicationContext<LocalLlmApp>()
        val vm = ModelsViewModel(app)
        val spec = catalog.models.first { it.id.startsWith("gemma") }
        val q = spec.quants.first { it.type == "Q4_0" }
        vm.notice.value = "old"
        DownloadTuning.freeBytes = { Long.MAX_VALUE / 2 }
        // Data saver is on by default: on a metered network the app asks first, otherwise it queues.
        vm.install(spec, q)
        assertNull(vm.notice.value)
        assertTrue(vm.confirm.value != null || queued(app, spec.id).size == 1)
    }

    // ---- files ----

    private fun tmp() = java.nio.file.Files.createTempDirectory("t4").toFile()

    private fun spec(file: String) = ModelSpec("m", "M", "f", "1B", "", "", repo = "r", quants = listOf(QuantFile("Q4_0", file, 4)))

    @Test fun promoteDeletesOldVersionOnlyAfterNewOneIsInPlace() {
        val dir = tmp()
        File(dir, "m-Q2.gguf").writeText("old")
        File(dir, "m-Q4.gguf.part").writeText("GGUFnew")
        File(dir, "m-Q4.gguf.chunks").writeText("1")
        File(dir, "pending.json").writeText("{}")
        val s = spec("m-Q4.gguf")
        assertTrue(promote(dir, File(dir, "m-Q4.gguf.part"), InstalledModel(s, s.quants[0])))
        assertEquals("GGUFnew", File(dir, "m-Q4.gguf").readText())
        assertEquals(listOf("m-Q4.gguf", "model.json"), dir.list()!!.sorted())
    }

    @Test fun promoteFailureKeepsOldVersion() {
        val dir = tmp()
        val old = spec("m-Q2.gguf")
        File(dir, "m-Q2.gguf").writeText("old")
        val oldJson = CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(old, old.quants[0]))
        File(dir, "model.json").writeText(oldJson)
        val s = spec("m-Q4.gguf")
        // The new file is not there to rename.
        assertFalse(promote(dir, File(dir, "m-Q4.gguf.part"), InstalledModel(s, s.quants[0])))
        assertEquals("old", File(dir, "m-Q2.gguf").readText())
        assertEquals(oldJson, File(dir, "model.json").readText())
    }

    @Test fun deleteRemovesChunksAndPartToo() {
        val ctx = ApplicationProvider.getApplicationContext<LocalLlmApp>()
        val repo = ModelRepository(ctx)
        val dir = repo.dirOf("del").apply { deleteRecursively(); mkdirs() }
        listOf("a.gguf", "a.gguf.part", "a.gguf.chunks", "model.json", "pending.json").forEach { File(dir, it).writeText("x") }
        repo.delete("del")
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test fun downloadedBytesCountsFinishedPiecesOfAnUnfinishedFile() {
        val ctx = ApplicationProvider.getApplicationContext<LocalLlmApp>()
        val repo = ModelRepository(ctx)
        val dir = repo.dirOf("dl").apply { deleteRecursively(); mkdirs() }
        val old = DownloadTuning.chunk
        try {
            DownloadTuning.chunk = 10
            allocate(File(dir, "x.gguf.part"), 25)
            File(dir, "x.gguf.chunks").writeText("101")
            assertEquals(15L, repo.downloadedBytes(QuantFile("Q4_0", "x.gguf", 25)))
            assertEquals(0L, repo.downloadedBytes(QuantFile("Q4_0", "other.gguf", 25)))
            File(dir, "x.gguf.chunks").delete() // no marker: a plain single-stream part counts whole
            assertEquals(25L, repo.downloadedBytes(QuantFile("Q4_0", "x.gguf", 25)))
        } finally { DownloadTuning.chunk = old; dir.deleteRecursively() }
    }

    private fun allocate(f: File, len: Long) = java.io.RandomAccessFile(f, "rw").use { it.setLength(len) }

    // ---- real download against a local server ----

    /** Minimal HTTP server on a plain socket (the JDK's own server is not on the Android test classpath). */
    private class Server(val data: ByteArray) {
        @Volatile var status = 0                 // forced status for every request (0 = normal)
        @Volatile var ranges = true              // false: ignores Range and always sends everything
        @Volatile var probeStatus = 0            // forced status for the first request only (Range: bytes=0-0)
        @Volatile var etag: String? = null       // sent as x-linked-etag, like Hugging Face does
        @Volatile var redirect = false           // "/f.gguf" answers 302 to "/real"
        @Volatile var onBody: (() -> Unit)? = null // called for every request after the first one (the probe)
        // piece index -> how many requests starting inside that piece still get a body cut short
        val cuts = java.util.concurrent.ConcurrentHashMap<Int, Int>()
        val requests = CopyOnWriteArrayList<String>()
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val pool = Executors.newCachedThreadPool()
        val url get() = "http://127.0.0.1:${socket.localPort}/f.gguf"

        init {
            pool.execute {
                while (true) {
                    val c = try { socket.accept() } catch (e: Exception) { break }
                    pool.execute { runCatching { serve(c) }; runCatching { c.close() } }
                }
            }
        }

        private fun serve(c: Socket) {
            val input = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return
            var range: String? = null
            while (true) {
                val line = input.readLine() ?: return
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
            }
            requests += range ?: "full"
            val out = c.getOutputStream().buffered()
            fun head(status: String, vararg headers: String) =
                out.write((listOf("HTTP/1.1 $status") + headers + listOfNotNull(etag?.let { "x-linked-etag: \"$it\"" }) + listOf("Connection: close", "", "")).joinToString("\r\n").toByteArray())
            if (range != "bytes=0-0") onBody?.invoke()
            if (redirect && path == "/f.gguf") {
                head("302 Found", "Location: http://127.0.0.1:${socket.localPort}/real", "Content-Length: 0"); out.flush(); return
            }
            if (range == "bytes=0-0" && probeStatus != 0) { head("$probeStatus Error", "Content-Length: 0"); out.flush(); return }
            if (status != 0) { head("$status Error", "Content-Length: 0"); out.flush(); return }
            val m = if (ranges) Regex("bytes=(\\d+)-(\\d*)").matchEntire(range ?: "") else null
            if (m == null) {
                head("200 OK", "Content-Length: ${data.size}")
                out.write(data)
            } else {
                val a = m.groupValues[1].toInt()
                if (a >= data.size) { head("416 Range Not Satisfiable", "Content-Range: bytes */${data.size}", "Content-Length: 0"); out.flush(); return }
                val b = m.groupValues[2].toIntOrNull() ?: (data.size - 1)
                head("206 Partial Content", "Content-Range: bytes $a-$b/${data.size}", "Content-Length: ${b - a + 1}")
                val piece = a / (64 * 1024)
                val cut = b > a && cuts.computeIfPresent(piece) { _, left -> left - 1 }?.let { it >= 0 } == true
                out.write(data, a, if (cut) (b - a + 1) / 2 else b - a + 1)
            }
            out.flush()
        }

        fun stop() { socket.close(); pool.shutdownNow() }
    }

    private fun content(size: Int, gguf: Boolean = true) = ByteArray(size) { (it * 31 + 7).toByte() }.also {
        if (gguf) "GGUF".toByteArray().copyInto(it) else "NOPE".toByteArray().copyInto(it)
    }

    private lateinit var server: Server
    private val saved = Triple(DownloadTuning.chunk, DownloadTuning.parallelMin, DownloadTuning.retryDelayMs)
    private val savedSpace = Pair(DownloadTuning.reserve, DownloadTuning.allocated)

    @Before fun smallPieces() {
        // WorkManager is a process-wide singleton: forget what earlier tests queued.
        androidx.work.WorkManager.getInstance(ApplicationProvider.getApplicationContext<LocalLlmApp>()).cancelAllWork().result.get()
        DownloadTuning.chunk = 64 * 1024
        DownloadTuning.parallelMin = 128 * 1024
        DownloadTuning.retryDelayMs = 0
        DownloadTuning.freeBytes = { Long.MAX_VALUE / 2 }
    }

    @After fun restore() {
        DownloadTuning.chunk = saved.first; DownloadTuning.parallelMin = saved.second; DownloadTuning.retryDelayMs = saved.third
        DownloadTuning.freeBytes = { it.usableSpace }
        DownloadTuning.reserve = savedSpace.first; DownloadTuning.allocated = savedSpace.second
        DownloadTuning.httpsOnlyRedirects = true
        if (::server.isInitialized) server.stop()
    }

    private val file = "m-Q4_0.gguf"

    private fun worker(url: String, expectedSize: Long): Pair<DownloadWorker, File> {
        val ctx = ApplicationProvider.getApplicationContext<LocalLlmApp>()
        val s = ModelSpec("srv", "Servidor", "x", "1B", "", "", repo = "r", quants = listOf(QuantFile("Q4_0", file, expectedSize)))
        val dir = File(ctx.filesDir, "models/srv").apply { deleteRecursively(); mkdirs() }
        File(dir, "pending.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(s, s.quants[0])))
        val w = TestListenableWorkerBuilder<app.localllm.models.DownloadWorker>(ctx)
            .setInputData(workDataOf(DownloadWorker.KEY_ID to "srv", DownloadWorker.KEY_URL to url)).build()
        return w to dir
    }

    private fun run(w: DownloadWorker) = runBlocking { w.doWork() }

    private fun message(r: ListenableWorker.Result) = (r as ListenableWorker.Result.Failure).outputData.getString(DownloadWorker.KEY_ERROR)

    @Test fun parallelDownloadCompletesAndInstalls() {
        server = Server(content(500_000))
        val (w, dir) = worker(server.url, 500_000)
        assertTrue(run(w) is ListenableWorker.Result.Success)
        assertArrayEquals(server.data, File(dir, file).readBytes())
        assertEquals(listOf(file, "model.json"), dir.list()!!.sorted())
        assertEquals(500_000L, CatalogParser.json.decodeFromString(InstalledModel.serializer(), File(dir, "model.json").readText()).quant.sizeBytes)
        assertTrue("several connections", server.requests.count { it.startsWith("bytes=") && it != "bytes=0-0" } >= 8)
    }

    @Test fun droppedConnectionResumesFromFinishedPieces() {
        server = Server(content(500_000)) // 8 pieces of 64 KB
        server.cuts[3] = Int.MAX_VALUE // piece 3 always arrives short
        val (w, dir) = worker(server.url, 500_000)
        val first = run(w)
        assertTrue("stays retryable, not failed: $first", first is ListenableWorker.Result.Retry)
        val marker = File(dir, "$file.chunks").readText()
        assertEquals('0', marker[3])
        assertEquals("every other piece is kept: $marker", 7, marker.count { it == '1' })

        server.cuts.clear()
        server.requests.clear()
        assertTrue(run(w) is ListenableWorker.Result.Success)
        assertArrayEquals(server.data, File(dir, file).readBytes())
        val fetched = server.requests.filter { it.startsWith("bytes=") && it != "bytes=0-0" }
            .map { it.substringAfter('=').substringBefore('-').toLong() / (64 * 1024) }
        assertEquals("only the missing piece is fetched again", listOf(3L), fetched)
    }

    @Test fun shortPieceContinuesWhereItStoppedInsteadOfStartingOver() {
        server = Server(content(500_000))
        server.cuts[3] = 1 // first request for piece 3 arrives half; the retry is whole
        val (w, dir) = worker(server.url, 500_000)
        assertTrue(run(w) is ListenableWorker.Result.Success)
        assertArrayEquals(server.data, File(dir, file).readBytes())
        val starts = server.requests.filter { it.startsWith("bytes=") }.map { it.substringAfter('=').substringBefore('-').toLong() }
        assertTrue("retry starts inside piece 3: $starts", starts.any { it > 3 * 64 * 1024 && it < 4 * 64 * 1024 })
    }

    @Test fun smallFileWithoutRangesDownloadsInOneStream() {
        server = Server(content(50_000)).also { it.ranges = false }
        val (w, dir) = worker(server.url, 50_000)
        assertTrue(run(w) is ListenableWorker.Result.Success)
        assertArrayEquals(server.data, File(dir, file).readBytes())
    }

    @Test fun singleStreamResumesFromPartialFile() {
        server = Server(content(50_000))
        val (w, dir) = worker(server.url, 50_000)
        File(dir, "$file.part").writeBytes(server.data.copyOf(20_000))
        assertTrue(run(w) is ListenableWorker.Result.Success)
        assertArrayEquals(server.data, File(dir, file).readBytes())
        assertTrue(server.requests.toString(), "bytes=20000-" in server.requests)
    }

    @Test fun missingFileSaysItIsGoneAndDoesNotRetry() {
        server = Server(content(500_000)).also { it.status = 404 }
        val (w, dir) = worker(server.url, 500_000)
        val r = run(w)
        assertTrue(r.toString(), r is ListenableWorker.Result.Failure)
        assertEquals(DownloadError.GONE.text(), message(r))
        assertFalse(File(dir, file).exists())
    }

    @Test fun fileThatIsNotGgufIsRejectedAndCleaned() {
        server = Server(content(500_000, gguf = false))
        val (w, dir) = worker(server.url, 500_000)
        val r = run(w)
        assertEquals(DownloadError.CORRUPT.text(), message(r))
        assertEquals(emptyList<String>(), dir.list()!!.filter { it != "pending.json" })
    }

    @Test fun fullPhoneFailsFastWithTheMissingAmount() {
        server = Server(content(500_000))
        DownloadTuning.freeBytes = { 100_000 }
        val (w, dir) = worker(server.url, 500_000)
        val r = run(w)
        assertEquals(noSpaceMessage(spaceMissing(500_000, 0, 100_000)), message(r))
        assertTrue(message(r)!!.startsWith("Faltam"))
        assertEquals("no body was fetched", emptyList<String>(), server.requests.filter { it != "bytes=0-0" })
        assertFalse(File(dir, file).exists())
    }

    @Test fun existingModelSurvivesAFailedUpgrade() {
        server = Server(content(500_000)).also { it.status = 404 }
        val (w, dir) = worker(server.url, 500_000)
        File(dir, "old-Q2.gguf").writeText("GGUFold")
        assertTrue(run(w) is ListenableWorker.Result.Failure)
        assertEquals("GGUFold", File(dir, "old-Q2.gguf").readText())
    }

    // ---- checking the file, ranges, space ----

    private val hex = "ab".repeat(32)

    private fun sha(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test fun shaComesFromTheOllamaAddressOrTheHuggingFaceHeader() {
        assertEquals(hex, shaFromUrl("https://registry.ollama.ai/v2/library/qwen3/blobs/sha256:$hex"))
        assertEquals(hex, shaFromUrl("https://registry.ollama.ai/blobs/sha256-${hex.uppercase()}"))
        assertNull(shaFromUrl("https://huggingface.co/a/b/resolve/main/x.gguf"))
        assertNull(shaFromUrl("https://x/sha256:${hex}0")) // 65 digits: not a SHA-256
        assertEquals(hex, shaFromEtag("\"$hex\""))
        assertNull(shaFromEtag("\"5d41402abc4b2a76b9719d911017c592\"")) // an md5-style etag is no SHA-256
        assertNull(shaFromEtag(null))
        assertEquals(sha("abc".toByteArray()), runBlocking { File.createTempFile("abc", ".bin").apply { writeText("abc") }.let { sha256Hex(it) } })
    }

    @Test fun searchIdsKeepTheOwnerAndNeverStartWithADot() {
        val f = HubFile("M-Q4_K_M", "M-Q4_K_M.gguf", 1, "u")
        val a = Hub.toSpec(HubModel(HubSource.HF, "alice/M-GGUF"), f).first.id
        val b = Hub.toSpec(HubModel(HubSource.HF, "bob/M-GGUF"), f).first.id
        assertNotEquals(a, b)
        assertTrue(a, a.startsWith("alice-"))
        listOf("..", ".", ".hidden").forEach { owner ->
            val id = Hub.toSpec(HubModel(HubSource.HF, "$owner/M"), HubFile("..", "...gguf", 1, "u")).first.id
            assertTrue(id, id.isNotEmpty() && !id.startsWith(".") && id != "." && id != "..")
        }
    }

    @Test fun busyOrBrokenAnswerToTheFirstRequestRetriesAndKeepsWhatWasDownloaded() {
        listOf(408, 429, 503).forEach { code ->
            server = Server(content(500_000)).also { it.probeStatus = code }
            val (w, dir) = worker(server.url, 500_000)
            File(dir, "$file.part").writeBytes(server.data) // a full-size file with every piece saved
            File(dir, "$file.chunks").writeText("1".repeat(8))
            assertTrue("$code", run(w) is ListenableWorker.Result.Retry)
            assertEquals("$code", 500_000L, File(dir, "$file.part").length())
            assertEquals("$code", "1".repeat(8), File(dir, "$file.chunks").readText())
            server.stop()
        }
    }

    @Test fun accountRequiredSaysSoAndDoesNotRetry() {
        listOf(401, 403).forEach { code ->
            server = Server(content(500_000)).also { it.status = code }
            val (w, _) = worker(server.url, 500_000)
            val r = run(w)
            assertTrue("$code: $r", r is ListenableWorker.Result.Failure)
            assertEquals(DownloadError.LOGIN.text(), message(r))
            server.stop()
        }
    }

    @Test fun busyAnswerToAPieceIsTriedAgainNotGone() {
        assertEquals(DownloadError.SERVER, errorForHttp(429))
        server = Server(content(50_000)).also { it.ranges = false; it.status = 429 }
        val (w, _) = worker(server.url, 50_000)
        assertTrue(run(w) is ListenableWorker.Result.Retry)
    }

    @Test fun rightShaInTheHeaderInstalls() {
        server = Server(content(500_000)).also { it.etag = sha(it.data) }
        val (w, dir) = worker(server.url, 500_000)
        assertTrue(run(w) is ListenableWorker.Result.Success)
        assertArrayEquals(server.data, File(dir, file).readBytes())
    }

    @Test fun wrongShaIsCorruptAndCleaned() {
        server = Server(content(500_000)).also { it.etag = hex }
        val (w, dir) = worker(server.url, 500_000)
        assertEquals(DownloadError.CORRUPT.text(), message(run(w)))
        assertEquals(emptyList<String>(), dir.list()!!.filter { it != "pending.json" })
    }

    @Test fun wrongShaIsCaughtOnTheSingleStreamToo() {
        server = Server(content(50_000)).also { it.ranges = false; it.etag = hex }
        val (w, dir) = worker(server.url, 50_000)
        assertEquals(DownloadError.CORRUPT.text(), message(run(w)))
        assertFalse(File(dir, file).exists())
    }

    @Test fun shaInTheAddressIsChecked() {
        server = Server(content(500_000))
        val (w, _) = worker(server.url + "/blobs/sha256:$hex", 500_000)
        assertEquals(DownloadError.CORRUPT.text(), message(run(w)))
        val (w2, _) = worker(server.url + "/blobs/sha256-${sha(server.data)}", 500_000)
        assertTrue(run(w2) is ListenableWorker.Result.Success)
    }

    @Test fun shaOnTheFirstRedirectIsFoundAndUsed() {
        DownloadTuning.httpsOnlyRedirects = false // the local server speaks http
        server = Server(content(500_000)).also { it.redirect = true; it.etag = hex }
        val (w, _) = worker(server.url, 500_000)
        assertEquals(DownloadError.CORRUPT.text(), message(run(w)))
        server.etag = sha(server.data)
        val (w2, dir) = worker(server.url, 500_000)
        assertTrue(run(w2) is ListenableWorker.Result.Success)
        assertArrayEquals(server.data, File(dir, file).readBytes())
    }

    @Test fun aRedirectThatLeavesHttpsIsNotFollowed() {
        server = Server(content(500_000)).also { it.redirect = true }
        val (w, _) = worker(server.url, 500_000) // http to http: refused while only https is allowed
        val r = run(w)
        assertTrue(r.toString(), r is ListenableWorker.Result.Failure)
        assertEquals(DownloadError.SERVER.text(), message(r))
        assertTrue(server.requests.none { it.startsWith("bytes=") && it != "bytes=0-0" })
    }

    @Test fun singleStreamNeverContinuesAFileThatHasPieces() {
        server = Server(content(500_000)).also { it.ranges = false }
        val (w, dir) = worker(server.url, 500_000)
        File(dir, "$file.part").writeBytes(ByteArray(500_000)) // full length, holes: not a stream to continue
        File(dir, "$file.chunks").writeText("11000000")
        assertTrue(run(w) is ListenableWorker.Result.Success)
        assertArrayEquals(server.data, File(dir, file).readBytes())
        assertFalse(server.requests.toString(), "bytes=500000-" in server.requests)
    }

    @Test fun roomIsReservedForTheWholeFile() {
        var reserved = 0L
        DownloadTuning.reserve = { _, n -> reserved = n }
        server = Server(content(500_000))
        val (w, _) = worker(server.url, 500_000)
        assertTrue(run(w) is ListenableWorker.Result.Success)
        assertEquals(500_000L, reserved)
    }

    @Test fun reservationRefusedForLackOfRoomStopsWithTheMessage() {
        DownloadTuning.reserve = { _, _ -> throw java.io.IOException("posix_fallocate failed: ENOSPC (No space left on device)") }
        server = Server(content(500_000))
        val (w, dir) = worker(server.url, 500_000)
        val r = run(w)
        assertTrue(r.toString(), r is ListenableWorker.Result.Failure)
        assertTrue(message(r)!!.contains("espaço") || message(r)!!.startsWith("Faltam"))
        assertEquals("no piece was fetched", emptyList<String>(), server.requests.filter { it != "bytes=0-0" })
        assertFalse(File(dir, file).exists())
    }

    @Test fun reservationThatTheFileSystemCannotDoIsIgnored() {
        DownloadTuning.reserve = { _, _ -> throw java.io.IOException("posix_fallocate failed: EOPNOTSUPP (Operation not supported)") }
        server = Server(content(500_000))
        val (w, _) = worker(server.url, 500_000)
        assertTrue(run(w) is ListenableWorker.Result.Success)
    }

    @Test fun resumingAReservedFileDoesNotAskForRoomItAlreadyHolds() {
        DownloadTuning.allocated = { it.length() } // as the real file system reports a reserved file
        server = Server(content(500_000))
        server.cuts[3] = Int.MAX_VALUE
        val (w, _) = worker(server.url, 500_000)
        assertTrue(run(w) is ListenableWorker.Result.Retry)
        server.cuts.clear()
        DownloadTuning.freeBytes = { SPACE_MARGIN } // nothing free beyond the margin: only the held room can pay for the rest
        assertTrue(run(w) is ListenableWorker.Result.Success)
    }

    @Test fun roomHeldByAReservedFileCountsAsDownloaded() {
        val ctx = ApplicationProvider.getApplicationContext<LocalLlmApp>()
        val repo = ModelRepository(ctx)
        val dir = repo.dirOf("held").apply { deleteRecursively(); mkdirs() }
        try {
            DownloadTuning.allocated = { it.length() }
            allocate(File(dir, "x.gguf.part"), 25)
            File(dir, "x.gguf.chunks").writeText("000")
            val q = QuantFile("Q4_0", "x.gguf", 25)
            assertEquals(25L, repo.downloadedBytes(q)) // room is taken even with no piece finished
            assertEquals(0L, repo.partialBytes("held")) // but nothing was downloaded: no need to ask before cancelling
        } finally { dir.deleteRecursively() }
    }

    // ---- giving up ----

    @Test fun workerThatSeesTheDownloadGivenUpDeletesTheParts() {
        server = Server(content(500_000))
        server.cuts[3] = Int.MAX_VALUE // ends with a retry, parts left behind...
        val (w, dir) = worker(server.url, 500_000)
        server.onBody = { File(dir, "pending.json").delete() } // ...but the person gave up meanwhile
        assertTrue(run(w) is ListenableWorker.Result.Retry)
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test fun giveUpDeletesPartsButKeepsTheInstalledModel() {
        val repo = ModelRepository(ApplicationProvider.getApplicationContext<LocalLlmApp>())
        val dir = repo.dirOf("gu").apply { deleteRecursively(); mkdirs() }
        listOf("old.gguf", "model.json", "new.gguf.part", "new.gguf.chunks", "pending.json").forEach { File(dir, it).writeText("x") }
        runBlocking { repo.giveUp("gu") }
        assertEquals(listOf("model.json", "old.gguf"), dir.list()!!.sorted())
        File(dir, "model.json").delete(); File(dir, "old.gguf").delete()
        runBlocking { repo.giveUp("gu") }
        assertFalse("an empty folder goes too", dir.exists())
    }

    // ---- what the screens are told ----

    private fun finished(repo: ModelRepository, id: String, fail: Boolean = false): DownloadState {
        val wm = androidx.work.WorkManager.getInstance(ApplicationProvider.getApplicationContext<LocalLlmApp>())
        wm.enqueueUniqueWork(
            ModelRepository.workName(id), androidx.work.ExistingWorkPolicy.REPLACE,
            androidx.work.OneTimeWorkRequestBuilder<QuickWorker>().setInputData(workDataOf("fail" to fail)).build(),
        ).result.get()
        // The job reports back through the main thread: let it.
        val end = System.currentTimeMillis() + 15_000
        while (wm.getWorkInfosForUniqueWork(ModelRepository.workName(id)).get().any { !it.state.isFinished } && System.currentTimeMillis() < end) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20)
        }
        return runBlocking { kotlinx.coroutines.withTimeout(5_000) { repo.downloadState(id).first() } }
    }

    @Test fun aFinishedJobOfADeletedAiIsNotAlmostReady() {
        val repo = ModelRepository(ApplicationProvider.getApplicationContext<LocalLlmApp>())
        repo.dirOf("ghost").deleteRecursively()
        assertEquals(DownloadState.Idle, finished(repo, "ghost"))
    }

    @Test fun aFinishedJobOfAnInstalledAiIsDone() {
        val repo = ModelRepository(ApplicationProvider.getApplicationContext<LocalLlmApp>())
        val dir = repo.dirOf("here").apply { deleteRecursively(); mkdirs() }
        File(dir, "model.json").writeText("{}")
        try { assertEquals(DownloadState.Done, finished(repo, "here")) } finally { dir.deleteRecursively() }
    }

    @Test fun aFailureGoesAwayWhenThePersonGivesUp() {
        val repo = ModelRepository(ApplicationProvider.getApplicationContext<LocalLlmApp>())
        assertTrue(finished(repo, "sad", fail = true) is DownloadState.Failed)
        runBlocking { repo.giveUp("sad") }
        assertEquals(DownloadState.Idle, runBlocking { repo.downloadState("sad").first() })
    }

    // ---- notification ----

    private fun notified(): List<Pair<String?, String?>> {
        val nm = ApplicationProvider.getApplicationContext<LocalLlmApp>().getSystemService(android.app.NotificationManager::class.java)
        return org.robolectric.Shadows.shadowOf(nm).allNotifications.map {
            it.extras.getString(android.app.Notification.EXTRA_TITLE) to it.extras.getString(android.app.Notification.EXTRA_TEXT)
        }
    }

    @Test fun aDownloadThatFailsForGoodSaysSoInANotification() {
        server = Server(content(500_000)).also { it.status = 404 }
        val (w, _) = worker(server.url, 500_000)
        assertTrue(run(w) is ListenableWorker.Result.Failure)
        assertTrue(notified().toString(), ("Não foi possível baixar" to "Servidor") in notified())
    }

    @Test fun aDownloadThatWillBeTriedAgainStaysQuiet() {
        server = Server(content(500_000)).also { it.probeStatus = 503 }
        val (w, _) = worker(server.url, 500_000)
        assertTrue(run(w) is ListenableWorker.Result.Retry)
        assertTrue(notified().toString(), notified().none { it.first == "Não foi possível baixar" })
    }
}

/** Finishes at once, as a download that succeeded or failed: lets the state tests have a job WorkManager keeps. */
class QuickWorker(c: android.content.Context, p: androidx.work.WorkerParameters) : androidx.work.Worker(c, p) {
    override fun doWork() = if (inputData.getBoolean("fail", false)) Result.failure() else Result.success()
}
