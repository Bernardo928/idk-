package app.localllm

import app.localllm.chat.ConversationStore
import app.localllm.chat.SavedMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ConversationStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var clock = 1_000L
    private fun store(dir: File = tmp.root) = ConversationStore(dir) { clock++ }
    private fun chat(q: String, a: String = "ok") = listOf(SavedMessage("user", q), SavedMessage("assistant", a))

    @Test fun roundTripKeepsCutFlag() = runBlocking {
        val s = store()
        val msgs = listOf(SavedMessage("user", "oi"), SavedMessage("assistant", "meio", cut = true))
        s.save("a", msgs)
        assertEquals(msgs, s.load("a"))
    }

    @Test fun listIsNewestFirstWithTitleFromFirstQuestion() = runBlocking {
        val s = store()
        s.save("a", chat("primeira"))
        s.save("b", chat("segunda\n\n pergunta   com   espaços e um texto bem comprido que passa do limite"))
        s.save("a", chat("primeira") + SavedMessage("user", "mais uma"))
        assertEquals(listOf("a", "b"), s.list.value.map { it.id })
        assertEquals("primeira", s.list.value[0].title)
        val t = s.list.value[1].title
        assertTrue(t, t.startsWith("segunda pergunta com espaços"))
        assertTrue(t, t.length <= 41 && t.endsWith("…"))
    }

    @Test fun saveAgainUpdatesInsteadOfDuplicating() = runBlocking {
        val s = store()
        s.save("a", chat("x"))
        s.save("a", chat("x", "outra"))
        assertEquals(1, s.list.value.size)
        assertEquals("outra", s.load("a")[1].text)
    }

    @Test fun emptyConversationIsNotSaved() = runBlocking {
        val s = store()
        s.save("a", emptyList())
        assertTrue(s.list.value.isEmpty())
        assertFalse(File(tmp.root, "chats/a.json").exists())
    }

    @Test fun writesGoThroughTmpAndLeaveNoTmpBehind() = runBlocking {
        val s = store()
        s.save("a", chat("x"))
        val names = File(tmp.root, "chats").list()!!.toSet()
        assertEquals(setOf("a.json", "index.json"), names)
    }

    @Test fun listSurvivesANewInstance() = runBlocking {
        store().apply { save("a", chat("x")); save("b", chat("y")) }
        val again = store()
        again.load("a") // first use reads the disk
        assertEquals(listOf("b", "a"), again.list.value.map { it.id })
    }

    @Test fun lostIndexIsRebuiltFromFiles() = runBlocking {
        store().apply { save("a", chat("primeira")); save("b", chat("segunda")) }
        File(tmp.root, "chats/index.json").delete()
        val again = store()
        again.load("a")
        assertEquals(setOf("a", "b"), again.list.value.map { it.id }.toSet())
        assertEquals("primeira", again.list.value.first { it.id == "a" }.title)
    }

    @Test fun brokenIndexIsRebuiltToo() = runBlocking {
        store().save("a", chat("x"))
        File(tmp.root, "chats/index.json").writeText("{ não é json")
        val again = store()
        again.load("a")
        assertEquals(listOf("a"), again.list.value.map { it.id })
    }

    @Test fun fileMissingFromIndexIsFoundAgain() = runBlocking {
        // The app died after writing the conversation but before writing the index.
        store().save("a", chat("x"))
        File(tmp.root, "chats/b.json").writeText("""[{"role":"user","text":"salva sem índice"}]""")
        val again = store()
        again.load("a")
        assertEquals(setOf("a", "b"), again.list.value.map { it.id }.toSet())
    }

    @Test fun brokenFileDoesNotBringTheListDown() = runBlocking {
        store().save("a", chat("x"))
        File(tmp.root, "chats/bad.json").writeText("lixo")
        val again = store()
        assertEquals(emptyList<SavedMessage>(), again.load("bad"))
        assertEquals(listOf("a"), again.list.value.map { it.id })
    }

    @Test fun deleteAndDeleteAll() = runBlocking {
        val s = store()
        s.save("a", chat("x")); s.save("b", chat("y")); s.save("c", chat("z"))
        s.delete("b")
        assertEquals(setOf("a", "c"), s.list.value.map { it.id }.toSet())
        assertEquals(emptyList<SavedMessage>(), s.load("b"))
        s.deleteAll()
        assertTrue(s.list.value.isEmpty())
        val again = store()
        again.load("a")
        assertTrue(again.list.value.isEmpty())
    }

    private fun oldModelChat(model: String, text: String) {
        File(tmp.root, "models/$model").apply { mkdirs() }
        File(tmp.root, "models/$model/chat.json").writeText("""[{"role":"user","text":"$text"},{"role":"assistant","text":"r"}]""")
    }

    @Test fun migrateMovesOldChatsAndDeletesTheOldOnes() = runBlocking {
        oldModelChat("gemma", "pergunta antiga")
        File(tmp.root, "cloud_chats").mkdirs()
        File(tmp.root, "cloud_chats/claude_opus.json").writeText("""[{"role":"user","text":"da nuvem"}]""")
        val s = store()
        s.migrate()
        assertEquals(setOf("pergunta antiga", "da nuvem"), s.list.value.map { it.title }.toSet())
        assertFalse(File(tmp.root, "models/gemma/chat.json").exists())
        assertFalse(File(tmp.root, "cloud_chats/claude_opus.json").exists())
        assertEquals("r", s.load(s.list.value.first { it.title == "pergunta antiga" }.id)[1].text)
    }

    @Test fun migrateTwiceDoesNotDuplicate() = runBlocking {
        oldModelChat("gemma", "antiga")
        val s = store()
        s.migrate()
        // Crash between writing the new file and deleting the old one: the old one is still there.
        oldModelChat("gemma", "antiga")
        s.migrate()
        store().apply { migrate() }
        assertEquals(1, s.list.value.size)
        assertEquals(1, File(tmp.root, "chats").list()!!.count { it != "index.json" })
    }

    @Test fun migrateKeepsAnOldFileItCannotRead() = runBlocking {
        File(tmp.root, "models/x").mkdirs()
        File(tmp.root, "models/x/chat.json").writeText("quebrado")
        val s = store()
        s.migrate()
        assertTrue(File(tmp.root, "models/x/chat.json").exists())
        assertTrue(s.list.value.isEmpty())
    }

    @Test fun migrateDropsAnEmptyOldChat() = runBlocking {
        File(tmp.root, "models/x").mkdirs()
        File(tmp.root, "models/x/chat.json").writeText("[]")
        val s = store()
        s.migrate()
        assertFalse(File(tmp.root, "models/x/chat.json").exists())
        assertTrue(s.list.value.isEmpty())
    }

    @Test fun aFullPhoneDoesNotStopTheMove() = runBlocking {
        val old = File(tmp.root, "models/gemma").apply { mkdirs() }.resolve("chat.json")
        old.writeText("""[{"role":"user","text":"oi"}]""")
        File(tmp.root, "chats").writeText("") // not a folder: nothing can be written there
        store().migrate()
        assertTrue("the old conversation was lost", old.exists())
    }

    @Test fun searchLooksInsideEveryMessageIgnoringAccentsAndCapitals() = runBlocking {
        val s = store()
        s.save("a", chat("Receita de bolo", "Use FERMENTO em pó"))
        s.save("b", chat("Oi", "<think>bolo</think>Olá"))
        assertEquals(setOf("a"), s.search("em po"))
        assertEquals(setOf("a"), s.search(" Fermento "))
        assertEquals(setOf("a"), s.search("bolo")) // the reasoning does not count: the person never reads it as the answer
        assertEquals(setOf("b"), s.search("ola"))
        assertEquals(emptySet<String>(), s.search("nada disso"))
        assertEquals(emptySet<String>(), s.search("  "))
    }
}
