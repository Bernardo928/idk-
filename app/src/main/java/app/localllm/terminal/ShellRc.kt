package app.localllm.terminal

/**
 * mksh startup file for a model's terminal. Loaded through $ENV. Built-in
 * commands are shell functions that forward to the app over a FIFO, so they
 * use the same engine and downloader as the UI.
 */
object ShellRc {
    val COMMANDS = listOf("help", "info", "quant", "pull", "run", "chat", "bench", "set", "rm", "models")

    fun script(modelName: String): String = """
        # LocalLLM: isolated terminal of one AI. HOME = the AI's folder.
        export PS1='${'$'}MODEL_ID ${'$'} '
        cd "${'$'}HOME" 2>/dev/null
        _ipc() {
          _id="${'$'}${'$'}_${'$'}RANDOM"
          mkfifo "${'$'}IPC/${'$'}_id.out" || { echo "erro: mkfifo indisponível"; return 1; }
          printf '%s\n' "${'$'}@" > "${'$'}IPC/${'$'}_id.tmp" && mv "${'$'}IPC/${'$'}_id.tmp" "${'$'}IPC/${'$'}_id.req"
          cat "${'$'}IPC/${'$'}_id.out"
          rm -f "${'$'}IPC/${'$'}_id.out"
        }
        info()   { _ipc info "${'$'}@"; }
        quant()  { _ipc quant "${'$'}@"; }
        pull()   { _ipc pull "${'$'}@"; }
        run()    { _ipc run "${'$'}*"; }
        bench()  { _ipc bench "${'$'}@"; }
        set_()   { _ipc set "${'$'}@"; }
        alias set=set_
        models() { _ipc models "${'$'}@"; }
        rm_model() { _ipc rm "${'$'}@"; }
        chat() {
          echo "Conversa no terminal. Linha vazia ou /sair para sair."
          while printf '\033[1;34mvocê>\033[0m ' && read -r _l; do
            [ -z "${'$'}_l" ] || [ "${'$'}_l" = "/sair" ] && break
            _ipc run "${'$'}_l"; echo
          done
        }
        help() {
          cat <<'HELP'
        Comandos desta IA:
          help           mostra esta lista
          info           dados da IA e do celular
          quant          lista as versões desta IA
          pull <versão>  baixa outra versão ou link
          run <texto>    uma resposta rápida
          chat           conversa contínua
          bench          mede a rapidez desta IA
          set            ajustes desta IA
          models         lista as IAs instaladas
          rm_model --yes apaga os arquivos desta IA
        Comandos do Android (ls, cat, cp, du, df) também funcionam.
        Tudo aqui é isolado: pasta e variáveis só desta IA.
        HELP
        }
        echo "Terminal da IA $modelName. Digite help para ver os comandos."
    """.trimIndent() + "\n"
}
