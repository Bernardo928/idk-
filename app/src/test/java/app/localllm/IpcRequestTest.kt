package app.localllm

import app.localllm.terminal.IpcRequest
import app.localllm.terminal.ShellRc
import org.junit.Assert.*
import org.junit.Test

class IpcRequestTest {
    @Test fun parsesCommandAndArgs() {
        val r = IpcRequest.parse("pull\nQ5_K_M\n--4g\n")!!
        assertEquals("pull", r.command)
        assertEquals(listOf("Q5_K_M"), r.positional)
        assertEquals(setOf("4g"), r.flags)
    }

    @Test fun runKeepsPromptWithSpaces() {
        val r = IpcRequest.parse("run\nqual é a capital do Brasil?\n")!!
        assertEquals("qual é a capital do Brasil?", r.args.joinToString(" "))
    }

    @Test fun emptyIsNull() {
        assertNull(IpcRequest.parse(""))
        assertNull(IpcRequest.parse("\n"))
    }

    @Test fun commandIsCaseInsensitive() {
        assertEquals("info", IpcRequest.parse("INFO")!!.command)
    }

    @Test fun shellRcDefinesEveryCommand() {
        val rc = ShellRc.script("Teste")
        listOf("info()", "quant()", "pull()", "run()", "bench()", "models()", "chat()", "help()", "_ipc()")
            .forEach { assertTrue("missing $it", rc.contains(it)) }
        assertTrue(rc.lines().any { it == "HELP" }) // heredoc terminator at column 0
    }
}
