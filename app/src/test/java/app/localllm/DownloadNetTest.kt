package app.localllm

import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.localllm.models.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Real network download. Runs only with -Dnet.test=1 (needs huggingface.co). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class DownloadNetTest {
    @Test
    fun parallelDownload() {
        assumeTrue(System.getProperty("net.test") == "1")
        val ctx = ApplicationProvider.getApplicationContext<LocalLlmApp>()
        val file = "SmolLM2-135M-Instruct-Q4_K_M.gguf"
        val url = "https://huggingface.co/unsloth/SmolLM2-135M-Instruct-GGUF/resolve/main/$file"
        val spec = ModelSpec("smol", "SmolLM2", "x", "135M", "", "", repo = "unsloth/SmolLM2-135M-Instruct-GGUF", quants = listOf(QuantFile("Q4_K_M", file, 105454144)))
        val dir = File(ctx.filesDir, "models/smol").apply { deleteRecursively(); mkdirs() }
        File(dir, "pending.json").writeText(CatalogParser.json.encodeToString(InstalledModel.serializer(), InstalledModel(spec, spec.quants[0])))
        val w = TestListenableWorkerBuilder<DownloadWorker>(ctx)
            .setInputData(workDataOf(DownloadWorker.KEY_ID to "smol", DownloadWorker.KEY_URL to url)).build()
        val t0 = System.nanoTime()
        val r = runBlocking { w.doWork() }
        val s = (System.nanoTime() - t0) / 1e9
        val f = File(dir, file)
        println("RESULT=$r size=${f.length()} time=${"%.1f".format(s)}s speed=${"%.1f".format(f.length() / 1e6 / s)} MB/s")
        assertTrue(r is ListenableWorker.Result.Success && f.length() == 105454144L)
    }
}
