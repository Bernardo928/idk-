package app.localllm

import app.localllm.chat.ChatViewModel
import app.localllm.ui.components.sheetMaxHeight
import android.content.Intent
import org.robolectric.shadows.ShadowActivityManager
import android.app.ApplicationExitInfo
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ActivityManager
import android.content.ClipboardManager
import android.content.Context
import android.os.PowerManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.localllm.settings.ThemeMode
import app.localllm.ui.theme.Glass
import app.localllm.ui.theme.LocalLlmTheme
import app.localllm.ui.theme.Motion
import app.localllm.ui.theme.Palettes
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

/** Words that must not reach the screen in simple mode (whole words, lower case). */
private val banned = listOf(
    "modelo", "modelos", "token", "tokens", "quantização", "contexto", "temperatura", "thread", "threads", "gguf",
    "prompt", "benchmark", "inferência", "ram", "cpu", "llm",
)

private fun bannedIn(text: String) = banned.filter { Regex("(?<![\\p{L}\\p{N}])${Regex.escape(it)}(?![\\p{L}\\p{N}])").containsMatchIn(text.lowercase()) }

private fun SemanticsNode.allText(): String =
    (config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty() + " " +
        config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty() + " " +
        children.joinToString(" ") { it.allText() }).trim()

/** The frame of the app: tabs, back button, the card for an unexpected closing, the sampler. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h852dp-xxhdpi")
class AppFrameTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<LocalLlmApp>()

    @After fun restore() { Motion.enabled = false; Glass.liquid = true }

    private fun tab(label: String) = compose.onNode(isTab and (hasText(label) or hasContentDescription(label)))

    private fun labels() = compose.onAllNodes(isTab).fetchSemanticsNodes().map { it.allText() }

    private fun launch(advanced: Boolean, crash: String? = null, block: (ActivityScenario<MainActivity>) -> Unit) {
        runBlocking { app.settings.setAdvanced(advanced) }
        // The report of the last closing is there before the app starts.
        if (crash != null) File(app.filesDir, "last_crash.txt").writeText(crash)
        ActivityScenario.launch(MainActivity::class.java).use { block(it) }
    }

    private fun back(s: ActivityScenario<MainActivity>) {
        s.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    // --- tabs ---

    @Test fun simpleModeHasThreeTabsAndOpensOnChat() = launch(advanced = false) {
        assertEquals(listOf("Chat", "IAs", "Ajustes"), labels())
        tab("Chat").assertIsSelected()
    }

    @Test fun advancedModeAddsSpeedAndTerminalBeforeSettings() = launch(advanced = true) {
        assertEquals(listOf("Chat", "IAs", "Velocidade", "Terminal", "Ajustes"), labels())
        tab("Chat").assertIsSelected()
    }

    @Test fun backFromAnotherTabGoesToChatAndThenLeavesTheApp() = launch(advanced = false) { s ->
        tab("Ajustes").performClick()
        tab("Ajustes").assertIsSelected()
        back(s)
        tab("Chat").assertIsSelected()
        assertTrue(s.state != Lifecycle.State.DESTROYED)
        back(s)
        s.onActivity { assertTrue("the app did not close", it.isFinishing) }
    }

    @Test fun turningAdvancedOffInATabThatGoesAwayLandsOnChat() = launch(advanced = true) {
        tab("Velocidade").performClick()
        tab("Velocidade").assertIsSelected()
        runBlocking { app.settings.setAdvanced(false) }
        compose.waitUntil(5_000) { labels().size == 3 }
        tab("Chat").assertIsSelected()
    }

    @Test fun eachTabKeepsItsScrollWhenYouComeBack() = launch(advanced = false) {
        fun scrolled() = compose.onAllNodes(hasScrollAction()).onFirst().fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        tab("Ajustes").performClick()
        compose.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }
        compose.waitForIdle()
        val before = scrolled()
        assertTrue("settings did not scroll", before > 0f)
        tab("IAs").performClick()
        tab("Ajustes").performClick()
        compose.waitForIdle()
        assertEquals(before, scrolled(), 0.5f)
    }

    // --- text from another app ---

    @Test fun sharedTextOpensTheChatWithTheTextAndSendsNothing() = launch(advanced = false) { s ->
        tab("Ajustes").performClick()
        s.onActivity { a -> MainActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java).run { isAccessible = true; invoke(a, share("Texto do outro app")) } }
        compose.waitForIdle()
        tab("Chat").assertIsSelected()
        s.onActivity { a ->
            val vm = androidx.lifecycle.ViewModelProvider(a)[ChatViewModel::class.java]
            assertEquals("Texto do outro app", vm.draft.value)
            assertTrue(vm.messages.isEmpty())
        }
    }

    private fun share(text: String?) = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

    @Test fun onlyRealTextIsTaken() {
        assertEquals("oi", sharedText(share(" oi ")))
        assertEquals("sel", sharedText(Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, "sel" as CharSequence)))
        assertEquals(null, sharedText(share("  ")))
        assertEquals(null, sharedText(share(null)))
        assertEquals(null, sharedText(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, 7)))
        assertEquals(null, sharedText(Intent(Intent.ACTION_MAIN)))
        assertEquals(null, sharedText(share("oi").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
    }

    @Test fun aTallSheetFitsAboveTheKeyboard() {
        assertEquals(860f, sheetMaxHeight(1000f, 30f, 20f, 10f), 0.01f)
        assertEquals(550f, sheetMaxHeight(1000f, 30f, 400f, 10f), 0.01f)
    }

    // --- unexpected closing ---

    private val longReport = "Fechado pelo Android por falta de memória\nXiaomi 23 · Android 15\nÚltimo: carregado gemma-3\n" +
        (1..40).joinToString("\n") { "linha $it do relatório" } + "\nFIM DO RELATÓRIO"

    @Test fun unexpectedClosingIsACardInTheChatNotAnAlert() = launch(advanced = false, crash = longReport) {
        // The report is read once the app is already on screen.
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("O app fechou sozinho")).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(isDialog()).fetchSemanticsNodes().let { assertTrue("alert on open", it.isEmpty()) }
        compose.onNodeWithText("Ver detalhes").assertExists()
        compose.onNodeWithText("Fechar").assertExists()
        tab("Chat").assertIsSelected()
        // It already acted: memory ran out with the AI loaded, so Lite mode is on.
        assertTrue(runBlocking { app.settings.flow.first() }.liteMode)
    }

    @Test fun theCardSpeaksPlainWords() = launch(advanced = false, crash = longReport) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("O app fechou sozinho")).fetchSemanticsNodes().isNotEmpty() }
        val card = compose.onNodeWithTag("crash-card", useUnmergedTree = true).fetchSemanticsNode().allText()
        assertTrue(card, bannedIn(card).isEmpty())
        assertTrue(card, "Modo leve" in card)
    }

    @Test fun detailsShowTheWholeReportAndCopyIt() = launch(advanced = false, crash = longReport) { s ->
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Ver detalhes")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Ver detalhes").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Copiar relatório").performClick()
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(clip.startsWith(longReport))
        compose.onNodeWithText("Copiado").assertExists()
        // Back closes the sheet first: the app stays and the card is still there.
        back(s)
        compose.onAllNodes(hasText("Copiado")).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
        assertTrue(s.state != Lifecycle.State.DESTROYED)
        compose.onNodeWithText("Fechar").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasText("O app fechou sozinho")).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test fun explainChoosesTheSameFixAsBefore() {
        val memory = "Fechado pelo Android por falta de memória\nÚltimo: carregado x"
        val native = "Crash no código nativo (llama.cpp)\nsinal 11"
        val nine = "Morto com sinal 9 (o Android não disse o motivo)\nÚltimo: carregado x"
        assertEquals(CrashReport.Fix.LITE_MODE, CrashReport.explain(memory, liteOn = false, safeCpuOn = false).fix)
        assertEquals(CrashReport.Fix.NONE, CrashReport.explain(memory, liteOn = true, safeCpuOn = false).fix)
        assertEquals(CrashReport.Fix.SAFE_CPU, CrashReport.explain(native, liteOn = false, safeCpuOn = false).fix)
        assertEquals(CrashReport.Fix.NONE, CrashReport.explain(native, liteOn = false, safeCpuOn = true).fix)
        assertEquals(CrashReport.Fix.NONE, CrashReport.explain(nine, liteOn = false, safeCpuOn = false).fix)
        // Every message is plain, names what happened and leaves the technical text whole in the report.
        for (r in listOf(memory, native, nine)) for (lite in listOf(false, true)) for (safe in listOf(false, true)) {
            val n = CrashReport.explain(r, lite, safe)
            assertTrue(n.message, bannedIn(n.message).isEmpty())
            assertTrue(n.report.startsWith(r))
        }
    }

    /** Android ends apps out of sight all the time: no card, no setting changed. On the screen it is a problem. */
    @Test fun onlyAClosingOnTheScreenIsReported() {
        val am = shadowOf(app.getSystemService(ActivityManager::class.java))
        fun ended(importance: Int, reason: Int, at: Long): String? {
            am.addApplicationExitInfo(
                ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName(app.packageName)
                    .setReason(reason).setStatus(9).setImportance(importance).setTimestamp(at).build()
            )
            return CrashReport.takePending(app)
        }
        val at = System.currentTimeMillis() + 10_000
        File(app.filesDir, "last_crash.txt").delete()
        assertEquals(null, ended(RunningAppProcessInfo.IMPORTANCE_CACHED, ApplicationExitInfo.REASON_LOW_MEMORY, at))
        assertTrue("kept in the technical report", "falta de memória" in CrashReport.trail(app))
        assertEquals(null, ended(RunningAppProcessInfo.IMPORTANCE_CACHED, ApplicationExitInfo.REASON_SIGNALED, at + 1))
        assertTrue(ended(RunningAppProcessInfo.IMPORTANCE_FOREGROUND, ApplicationExitInfo.REASON_SIGNALED, at + 2)!!.startsWith("Morto com sinal 9"))
    }

    // --- sampler ---

    @Test fun samplerSleepsWithNothingLoadedAndLeavesALastRecordOffScreen() {
        val mem = File(app.filesDir, "mem.txt").apply { delete() }
        CrashReport.phase = ""
        CrashReport.onScreen(app, true)
        Thread.sleep(1_300)
        assertFalse("wrote with nothing loaded", mem.exists())
        CrashReport.phase = "gerando token 3"
        val until = System.currentTimeMillis() + 5_000
        while (!mem.exists() && System.currentTimeMillis() < until) Thread.sleep(50)
        assertTrue("no record while an AI is loaded", mem.exists())
        CrashReport.phase = "gerando token 9"
        CrashReport.onScreen(app, false)
        val end = System.currentTimeMillis() + 5_000
        while (CrashReport.samplerAlive && System.currentTimeMillis() < end) Thread.sleep(50)
        assertFalse("thread kept running off screen", CrashReport.samplerAlive)
        assertTrue(mem.readText(), "gerando token 9" in mem.readText() && "saiu da tela" in mem.readText())
        CrashReport.phase = ""
    }
}

/** The bar on its own, with the clock under control. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h852dp-xxhdpi")
class TabBarTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<LocalLlmApp>()

    @After fun restore() { Motion.enabled = false; Glass.liquid = true }

    private fun labels() = compose.onAllNodes(isTab).fetchSemanticsNodes().map { it.allText() }

    private var tabs by mutableStateOf(listOf(Tab.CHAT, Tab.MODELS, Tab.SETTINGS))
    private var selected by mutableStateOf(Tab.CHAT)

    private fun showBar(width: Int = 393, font: Float = 1f) = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, font)) {
            LocalLlmTheme(Palettes.Dark) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.width(width.dp)) { TabBar(tabs, selected) { selected = it } }
                }
            }
        }
    }

    private fun pill() = compose.onNodeWithTag("tab-pill").fetchSemanticsNode().boundsInRoot

    @Test fun theHighlightStopsOnTheRightTabWhenTheCountChanges() {
        Motion.enabled = true
        showBar()
        fun settle() { compose.mainClock.advanceTimeBy(3_000); compose.waitForIdle() }
        fun check(label: String) {
            settle()
            val t = compose.onNode(isTab and (hasText(label) or hasContentDescription(label))).fetchSemanticsNode().boundsInRoot
            val p = pill()
            assertEquals("$label left", t.left, p.left, 1.5f)
            assertEquals("$label right", t.right, p.right, 1.5f)
        }
        check("Chat")
        selected = Tab.SETTINGS; check("Ajustes")
        tabs = Tab.entries; check("Ajustes")
        selected = Tab.BENCH; check("Velocidade")
        tabs = listOf(Tab.CHAT, Tab.MODELS, Tab.SETTINGS); selected = Tab.CHAT; check("Chat")
        assertEquals(3, labels().size)
    }

    private fun textLayouts(): List<TextLayoutResult> = compose.onAllNodes(isTab).fetchSemanticsNodes().flatMap { n ->
        val out = mutableListOf<TextLayoutResult>()
        fun walk(x: SemanticsNode) {
            x.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
            x.children.forEach(::walk)
        }
        walk(n)
        out
    }

    private fun assertNothingCutAndTouchable(expected: List<String>) {
        assertEquals(expected, labels())
        // A name that is drawn is whole, on one line; one that does not fit is not drawn at all.
        for (l in textLayouts()) assertTrue("a name was cut", !l.didOverflowHeight && l.lineCount == 1 && !l.isLineEllipsized(0))
        val minPx = 48f * app.resources.displayMetrics.density * 0.99f
        compose.onAllNodes(isTab).fetchSemanticsNodes().forEach {
            assertTrue("tab narrower than 48 dp: ${it.boundsInRoot}", it.boundsInRoot.width >= minPx && it.boundsInRoot.height >= minPx)
        }
    }

    @Test fun fiveTabsOnASmallScreenAtDoubleFontDropTheNamesInsteadOfCuttingThem() {
        tabs = Tab.entries
        showBar(width = 320, font = 2f)
        compose.waitForIdle()
        assertNothingCutAndTouchable(listOf("Chat", "IAs", "Velocidade", "Terminal", "Ajustes"))
        assertTrue("names were drawn although they do not fit", textLayouts().isEmpty())
    }

    @Test fun threeTabsOnASmallScreenAtDoubleFontAreNeverCut() {
        showBar(width = 320, font = 2f)
        compose.waitForIdle()
        assertNothingCutAndTouchable(listOf("Chat", "IAs", "Ajustes"))
    }

    @Test fun fiveTabsFitWithNamesWhenThereIsRoom() {
        tabs = Tab.entries
        showBar(width = 393, font = 1f)
        compose.waitForIdle()
        assertNothingCutAndTouchable(listOf("Chat", "IAs", "Velocidade", "Terminal", "Ajustes"))
        assertEquals("names should show on a normal screen", 5, textLayouts().size)
    }

    // --- glass and power ---

    @Test fun glassStopsWhenTheSystemSavesBattery() {
        Glass.liquid = true
        var on = false
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(true)
        compose.setContent { LocalLlmTheme(Palettes.Dark) { on = liquidGlassOn(lite = false) } }
        compose.waitForIdle()
        assertFalse("glass while saving battery", on)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(false)
        app.sendBroadcast(android.content.Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        compose.waitForIdle()
        assertTrue("no glass with the battery fine", on)
    }

}

/** Prints for review: `:app:recordRoborazziDebug --tests 'app.localllm.FrameShots'` writes `<theme>_frame_<name>.png`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w393dp-h852dp-xxhdpi")
class FrameShots {
    @get:Rule val compose = createComposeRule()

    private val simple = Tab.entries.filter { !it.advancedOnly }
    private val report = "Fechado pelo Android por falta de memória\nXiaomi 23 · Android 15 (API 35) · arm64-v8a\n" +
        "Último: carregado Gemma 3 1B\nRAM usada: 1812 MB (PSS), 2104 MB (RSS)\nsinal/status: 9 · na tela (importance 100) · há 4s\n" +
        "Memória (último segundo): fase=gerando token 212 · RSS 2090 MB (pico 2104 MB, anon 1700 MB) · livre no sistema 310 MB · térmico 1"

    private fun bar(tabs: List<Tab>, selected: Tab, name: String) {
        val s = Shots(compose)
        s.show { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { TabBar(tabs, selected) {} } }
        s.save(name)
    }

    @Test fun threeTabs() = bar(simple, Tab.CHAT, "frame_bar3")

    @Test fun fiveTabs() = bar(Tab.entries, Tab.BENCH, "frame_bar5")

    @Test fun cardForAnUnexpectedClosing() {
        val s = Shots(compose)
        val n = CrashReport.explain(report, liteOn = false, safeCpuOn = false)
        s.show { CrashCard(n.message, n.report) {} }
        s.save("frame_crash_card")
    }

    @Test fun cardWithoutAKnownCause() {
        val s = Shots(compose)
        val n = CrashReport.explain("Morto com sinal 9 (o Android não disse o motivo)\nÚltimo: carregado x", liteOn = true, safeCpuOn = false)
        s.show { CrashCard(n.message, n.report) {} }
        s.save("frame_crash_card_unknown")
    }

    @Test fun detailsOpen() {
        val s = Shots(compose)
        val n = CrashReport.explain(report + "\n" + (1..30).joinToString("\n") { "linha $it do relatório" }, liteOn = false, safeCpuOn = false)
        s.show { CrashCard(n.message, n.report) {} }
        s.sheets.open(androidx.compose.ui.geometry.Rect.Zero) { close -> CrashDetails(n.report, close) {} }
        s.save("frame_crash_details")
    }
}
