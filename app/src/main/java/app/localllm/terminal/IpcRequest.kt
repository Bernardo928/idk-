package app.localllm.terminal

/**
 * A command sent from a model's shell to the app. The shell writes one
 * argument per line into "<id>.req" (see ShellRc), the app answers through
 * the FIFO "<id>.out".
 */
data class IpcRequest(val command: String, val args: List<String>) {
    companion object {
        fun parse(text: String): IpcRequest? {
            val lines = text.split('\n').let { if (it.lastOrNull() == "") it.dropLast(1) else it }
            val cmd = lines.firstOrNull()?.trim()?.lowercase().orEmpty()
            if (cmd.isEmpty()) return null
            return IpcRequest(cmd, lines.drop(1))
        }
    }

    /** Flags like --4g, and the remaining positional arguments. */
    val flags: Set<String> get() = args.filter { it.startsWith("--") }.map { it.removePrefix("--") }.toSet()
    val positional: List<String> get() = args.filterNot { it.startsWith("--") }
}
