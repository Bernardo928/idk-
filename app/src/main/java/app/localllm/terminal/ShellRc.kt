package app.localllm.terminal

/**
 * mksh startup file for a model's terminal. Loaded through $ENV. Built-in
 * commands are shell functions that forward to the app over a FIFO, so they
 * use the same engine and downloader as the UI.
 */
object ShellRc {
    val COMMANDS = listOf("help", "info", "quant", "pull", "run", "chat", "bench", "set", "rm", "models")

    fun script(modelName: String): String = """
        # LocalLLM: terminal isolado deste modelo. HOME = pasta do modelo.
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
          echo "Chat no terminal. Linha vazia ou /sair para sair."
          while printf '\033[1;34mvocê>\033[0m ' && read -r _l; do
            [ -z "${'$'}_l" ] || [ "${'$'}_l" = "/sair" ] && break
            _ipc run "${'$'}_l"; echo
          done
        }
        help() {
          cat <<'HELP'
        Comandos deste modelo:
          info                 detalhes do modelo, RAM e CPU
          quant                lista as quantizações (★ = Melhor)
          pull <QUANT>         baixa outra quantização deste modelo (ex.: pull Q5_K_M)
          pull <url .gguf>     baixa qualquer GGUF do Hugging Face como novo modelo
          pull ... --4g        permite baixar em dados móveis com a economia ligada
          run <texto>          gera uma resposta única
          chat                 conversa contínua no terminal
          bench                mede tokens/s neste aparelho
          set                  mostra os ajustes deste modelo
          set temp 0.5         temperatura   | set ctx 2048   contexto
          set system <texto>   prompt de sistema só deste modelo
          models               lista os modelos instalados
          rm_model --yes       apaga os arquivos deste modelo
        Comandos comuns do Android (ls, cat, cp, rm, du, df...) também funcionam.
        Isolamento: pasta, HOME e variáveis próprias. Não é um container (exige root).
        HELP
        }
        echo "Terminal de $modelName. Digite 'help'."
    """.trimIndent() + "\n"
}
