# App para todos: plano de implementação

> **Para agentes:** cada tarefa é de um agente, em uma worktree própria. Leia o design, "Regras globais" e só a sua
> tarefa. Passos com caixa (`- [ ]`).

**Objetivo:** uma pessoa que nunca ouviu falar de IA instala, toca em um botão e conversa; quem é avançado não perde nada.

**Arquitetura:** o motor não guarda conversa: recebe a conversa inteira (`GenRequest`) e reaproveita o prefixo já lido.
As conversas vivem em um armazém próprio, sem prender a um modelo. A interface lê estado pronto dos ViewModels.

**Tecnologias:** Kotlin 2.3, Jetpack Compose, llama.cpp via JNI, WorkManager, DataStore, Robolectric + Roborazzi.

**Design:** `docs/superpowers/specs/2026-12-22-app-para-todos-design.md`

## Regras globais
- Nenhuma dependência nova. minSdk 26. Só arm64.
- Mexa só nos arquivos da sua tarefa. Precisa de mudança fora deles? Escreva no relatório, não faça.
- Teste primeiro: escreva, veja falhar, implemente, veja passar.
- Teste: `export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ANDROID_HOME=/opt/android-sdk; ./gradlew --no-configuration-cache -q -PnoNative :app:testDebugUnitTest --tests '<classe>'`.
  No fim rode a suíte inteira com `:app:testDebugUnitTest`.
- Texto na tela: português do Brasil, frase curta, "você", botão começa com verbo. Fora do modo avançado são proibidos:
  modelo, token, quantização, contexto, temperatura, thread, GGUF, prompt, benchmark, inferência, RAM, CPU.
  Use: IA, conversa, resposta, baixar, instalar, memória, versão. Sem travessão no texto da tela.
- Erro: o que houve e o que fazer. Nunca código HTTP nem nome de exceção.
- Alvo de toque mínimo 48 dp. Estado nunca só por cor. Todo ícone clicável tem `contentDescription`. Títulos de seção com
  `Modifier.semantics { heading() }`. Texto quebra linha em vez de cortar quando a fonte do sistema cresce.
- Comentário no código em inglês, só onde o porquê não é óbvio. Sem nome de modelo de IA assistente em código ou commit.
- Commit em inglês no formato `feat: …`/`fix: …`, com as duas linhas finais de atribuição do último commit do repositório.
- Não faça push, não crie branch, não abra PR, não lance subagentes.

## Pontos de atenção na revisão
1. Pessoa toca em Parar enquanto a IA abre ou lê: a tela volta ao normal na hora e a próxima mensagem funciona. (T2)
2. Conversa maior que o espaço da IA: a resposta sai, sem erro e sem perder a última pergunta. (T1)
3. App morto no meio da resposta: a pergunta e o que já foi escrito estão lá ao reabrir. (T2)
4. Celular sem espaço ou sem internet ao tocar em baixar: a mensagem diz isso, não "Esperando Wi-Fi". (T4)
5. Fonte do sistema em 200% e tela de 320 dp: nada cortado nem fora do alcance. (T3, T5 a T9)

## Onda 1

### T1: Motor nativo
**Arquivos:** `app/src/main/cpp/llm_jni.cpp`, `tools/jni-smoke/**`.
**Contrato:** `app/src/main/java/app/localllm/engine/LlamaNative.kt` (já pronto; não mude).
- [ ] `tools/jni-smoke/java/.../LlamaNative.java`: declare os mesmos nativos e troque o roteiro por verificações que param
  com erro: 3 turnos com a conversa inteira; a segunda chamada reaproveita o prefixo; conversa de 200 mensagens em contexto
  512 responde; mensagem sozinha maior que o contexto devolve 3; `nativeCancel` de outra thread durante a leitura devolve 4
  em menos de 2 s e o turno seguinte funciona; `prefill` continua a resposta; emoji entra e sai inteiro; bench com 1 e 2
  threads; normal e leve. Imprime `SMOKE OK`.
- [ ] Gancho de teste só com `-DLOCALLLM_TEST`: `extern "C" JNIEXPORT jstring nativeDebugContext` devolve o texto dos tokens
  na memória e quantos foram reaproveitados no último turno. O smoke confere que o texto é igual ao template renderizado.
- [ ] Reescreva o turno: renderize tudo com `common_chat_templates_apply` (`enable_thinking = think`,
  `add_generation_prompt = true`), cole `prefill`, tokenize, compare com `g_cached` (tokens na memória), apague do ponto de
  divergência em diante e leia só o resto. Remova `common_chat_format_single`, `shift_context`, `rebuild_context`, `g_msgs`.
- [ ] Memória que não apaga só o fim (`llama_memory_seq_rm` devolve false: Qwen3.5): antes de ler a marca de geração, salve
  um ponto com `llama_state_seq_get_data_ext(..., LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY)`. Na divergência, restaure se o ponto
  estiver dentro do prefixo comum; senão limpe tudo. Veja o uso em `third_party/llama.cpp/tools/server/server-context.cpp`.
- [ ] Conversa grande: reserve `min(nPredict, nCtx/2)` para a resposta; tire pares antigos (nunca o system nem a última
  mensagem) até caber na metade do contexto, para não repetir o corte a cada turno. Última mensagem não cabe: devolva 3.
- [ ] Se o template falhar com system, junte o texto do system na primeira mensagem do usuário.
- [ ] Se a marca de geração termina abrindo o raciocínio (`<think>`), devolva essa abertura como primeiro pedaço.
- [ ] Cancelamento: `std::atomic<bool>` lido por `llama_set_abort_callback` e entre lotes. Depois de abortar, a memória volta
  a um estado conhecido (corta em `g_cached` ou limpa).
- [ ] Temperatura: recrie o sampler só quando mudar. Threads: `llama_set_n_threads` por turno e por bench.
- [ ] Depois de carregar no modo normal: `madvise(MADV_DONTNEED)` nas páginas do arquivo mapeado (ache os trechos em
  `/proc/self/maps` pelo caminho). Meça antes e depois.
- [ ] Atualize `tools/jni-smoke/real/RealChat.java` à nova interface (3 turnos, tempo, RSS por fase, opção `think`).
- **Aceite:** `bash tools/jni-smoke/run.sh` verde; com os dois modelos reais de `/home/user/models`, o contexto do 2º e 3º
  turno contém as mensagens inteiras; `think=false` responde sem raciocínio; o 3º turno do Qwen lê bem menos que a conversa
  inteira; RSS depois de carregar cai pelo menos 1 GB no modo normal.

### T2: Conversas
**Arquivos:** `chat/*`, `app/src/test/java/app/localllm/{ConversationStoreTest,ChatViewModelTest,FakeEngine,TestApp,ThinkingTest}.kt`.
**Produz:**
```kotlin
@Serializable data class SavedMessage(val role: String, val text: String, val cut: Boolean = false)
@Serializable data class Conversation(val id: String, val title: String, val updated: Long)
class ConversationStore(filesDir: File) {
    val list: StateFlow<List<Conversation>>          // mais recente primeiro
    suspend fun load(id: String): List<SavedMessage>
    suspend fun save(id: String, messages: List<SavedMessage>)  // cria ou atualiza; título = começo da 1ª pergunta
    suspend fun delete(id: String); suspend fun deleteAll()
    suspend fun migrate()                             // models/<id>/chat.json e cloud_chats/*.json
}
class ChatMessage(val id: Long, val role: String, text: String, cut: Boolean = false) { val text: MutableState<String>; val cut: MutableState<Boolean> }
sealed interface ChatPhase { object Idle; object Opening; data class Reading(val percent: Int); object Thinking; object Writing }
// ChatViewModel
val messages: SnapshotStateList<ChatMessage>; val phase: State<ChatPhase>; val generating: State<Boolean>
val error: State<String?>; val speed: State<String?>; val conversations: StateFlow<List<Conversation>>; val currentId: State<String>
fun send(text: String); fun stop(); fun newChat(); fun open(id: String); fun delete(id: String); fun deleteAll()
fun retry(); fun continueReply(); fun warmUp(); fun selectModel(id: String)
```
- [ ] Armazém: um arquivo por conversa em `files/chats/<id>.json` e `files/chats/index.json`; grava em `.tmp` e renomeia;
  índice perdido é refeito a partir dos arquivos; arquivo ruim não derruba a lista. Migração só apaga o antigo depois de
  gravar o novo, e rodar duas vezes não duplica.
- [ ] A conversa não depende da IA: trocar de IA mantém as mensagens. Trocar durante a resposta para a resposta e guarda o
  que foi escrito.
- [ ] Salva ao enviar, a cada 5 s durante a resposta e no fim. Conversa vazia não é salva.
- [ ] `stop()` muda `phase` para `Idle` na hora, mesmo que o motor ainda esteja abrindo; o próximo `send` funciona.
- [ ] `cut = true` quando `FinishReason.LENGTH`; `continueReply()` usa `prefill` (IA local) ou pede "Continue de onde
  parou." sem mostrar essa mensagem (nuvem). `retry()` apaga a última resposta e gera de novo; serve também depois de erro.
- [ ] Resposta vazia ou só com raciocínio no fim: tira a bolha vazia e mostra "A IA não respondeu. Toque em Refazer." Com
  raciocínio cortado pelo limite: `cut = true`.
- [ ] Atualiza o texto na tela no máximo 15 vezes por segundo. `phase` só muda quando muda de verdade.
- [ ] `warmUp()`: abre a IA local em segundo plano se nada estiver sendo gerado; chamadas repetidas não acumulam.
- [ ] Local e nuvem passam pelo mesmo caminho de código. `speed` em palavras: "12 palavras por segundo" (tokens × 0,75);
  no avançado, tokens/s.
- [ ] `FakeEngine : LlmEngine` com roteiro (pedaços, atraso, motivo do fim, falha) ligado em `TestApp` por `engines`.
- **Aceite:** testes para cada passo acima, com o motor falso; suíte verde.

### T3: Componentes, texto formatado e acessibilidade
**Arquivos:** `ui/components/*`, `ui/theme/*`, `app/src/test/java/app/localllm/{MarkdownTest,ContrastTest,ComponentsTest}.kt`.
**Produz** (além do que existe, sem quebrar assinaturas):
```kotlin
@Composable fun MarkdownText(text: String, modifier: Modifier = Modifier, color: Color? = null)
object Markdown { fun parse(text: String): List<Block> }   // puro, testável
@Composable fun SuggestionChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier)
@Composable fun Notice(icon: ImageVector, title: String, message: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {})
@Composable fun LinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null)
@Composable fun Expandable(title: String, modifier: Modifier = Modifier, subtitle: String? = null, content: @Composable ColumnScope.() -> Unit)
@Composable fun SheetHeader(title: String, onClose: () -> Unit)   // título + botão "Fechar"
@Composable fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String? = null, icon: ImageVector? = null, tint: Color? = null)
fun Fmt.duration(seconds: Long): String   // "menos de 1 min", "cerca de 4 min", "cerca de 1 h 20 min"
fun Fmt.speed(bytesPerSec: Long): String  // "12,4 MB/s"
```
- [ ] Markdown: parágrafo, títulos, negrito, itálico, código na linha e em bloco (rola na horizontal, botão Copiar), listas
  com e sem número e um nível de recuo, citação, linha, link como texto. Marcação incompleta durante a escrita não pisca nem
  quebra. Texto comum sem marcação sai igual. Sem HTML, sem imagem. Análise fora da composição repetida (`remember(text)`).
- [ ] `Toggle`: semântica `toggleable` com `Role.Switch`, alvo 48 dp e segundo sinal além da cor: "✓" no verde e "✕" no
  vermelho, desenhados no botão. `ToggleRow`: a linha inteira liga e desliga e o leitor de tela lê uma coisa só.
- [ ] `SettingRow` deixa o texto quebrar linha; valor longo vai para a linha de baixo. `Segmented` cabe com fonte 200%
  (reduz o espaço ou empilha).
- [ ] `Portal`: a animação para depois de 6 s e não roda com movimento reduzido.
- [ ] `ContrastTest`: todo par de texto usado nos 4 temas passa de 4,5:1 (3:1 para ícone e texto grande). Corrija as cores
  que falharem, mantendo o visual preto e branco.
- [ ] `Glass`: uma propriedade que diz se o vidro líquido deve ficar ligado, considerando a economia de bateria do sistema
  (`PowerManager.isPowerSaveMode`, com aviso de mudança). Produz `@Composable fun powerSaveOn(): Boolean`.
- **Aceite:** testes verdes; `ComponentsTest` grava prints dos componentes nos 4 temas com fonte 1,0 e 2,0 em
  `app/build/shots/comp_*.png`.

### T4: Downloads e catálogo
**Arquivos:** `models/*`, `app/src/main/assets/catalog.json`, `app/src/test/java/app/localllm/{DownloadStateTest,QuantAdvisorTest,DownloadNetTest,NetworkPolicyTest}.kt`.
**Produz:**
```kotlin
enum class WaitReason { WIFI, INTERNET, STARTING, RETRY }
sealed interface DownloadState { Idle; Running(done, total, bytesPerSec: Long) { fraction; secondsLeft: Long? }; Waiting(reason: WaitReason); Failed(message: String); Done }
fun WaitReason.text(): String        // "Esperando o Wi-Fi", "Sem internet. Continua sozinho quando voltar.", …
val QuantType.friendly: String       // "Menor", "Pequena", "Rápida", "Equilibrada", "Caprichada", "Quase original", "Original"
val ModelSpec.plain: String          // 1 frase comum, do catálogo (campo "plain")
val ModelSpec.tagline: String        // "Mais rápida" / "Mais caprichada" (campo "tagline")
// ModelsViewModel
val recommended: ModelSpec           // Gemma 4 E2B se couber; senão a que couber
fun missingSpace(q: QuantFile): Long // bytes que faltam, 0 se cabe (arquivo + 500 MB de folga, desconta o que já baixou)
val notice: MutableState<String?>    // ex.: "Faltam 1,8 GB livres no celular. Apague algo e tente de novo."
```
- [ ] `install()` confere o espaço antes de começar e preenche `notice`.
- [ ] O motivo da espera vem da rede de verdade (sem rede, rede medida com economia ligada, nova tentativa).
- [ ] Velocidade: média dos últimos 5 s. `secondsLeft` nulo até ter 3 s de medida.
- [ ] Retomada: nenhum byte já baixado é perdido ao fechar o app, perder a rede ou tentar de novo. Troca de versão só apaga a
  antiga depois da nova pronta; falha ao renomear mantém a antiga.
- [ ] Falhas em palavras: sem espaço, arquivo saiu do ar, arquivo com defeito, sem internet. Sem espaço não fica tentando.
- [ ] Notificação de andamento com porcentagem e tempo restante, no máximo 1 por segundo; ao terminar, "Pronto! Toque para
  conversar com <IA>", que abre o app. Canal "Downloads" sem som; canal "IA pronta" com importância padrão.
- [ ] `delete()` apaga também `.chunks` e `.part`.
- [ ] Reescreva `summary` do catálogo sem termos técnicos e acrescente `plain` e `tagline`.
- **Aceite:** testes verdes, incluindo `DownloadNetTest` com `-Pnet.test=1`.

## Onda 2 (depois de juntar a onda 1)

### T5: Tela de conversa
**Arquivos:** `ui/screens/ChatScreen.kt`, novos `ui/screens/{Welcome,ConversationsSheet,ModelPicker}.kt`, `app/src/test/java/app/localllm/ChatFlowTest.kt`.
**Assinatura:** `ChatScreen(vm: ChatViewModel, models: ModelsViewModel, openModels: () -> Unit)`; `ChatComposer(vm)`.
- [ ] Cabeçalho: esquerda "Conversas"; centro nome da IA e "no celular" ou "na nuvem"; direita "Nova conversa".
- [ ] Boas-vindas sem IA: textos do design, "Baixar e começar", tamanho em palavras, "Escolher outra IA"; durante o download,
  progresso, tempo, "Pode sair do app: avisamos quando terminar", "Cancelar"; pede a permissão de notificação ao tocar em baixar.
- [ ] Conversa vazia: 4 perguntas prontas de uso comum, tocar envia.
- [ ] Mensagens com `MarkdownText`; ações Copiar, Refazer e Continuar só na última resposta; toque longo copia qualquer uma.
- [ ] Estados de `ChatPhase` em palavras, com região viva para o leitor de tela; erro com botão Refazer.
- [ ] Só a bolha em escrita é redesenhada durante a resposta. A lista acompanha o fim só se a pessoa já estava no fim; se
  subiu, aparece "Ir para o fim".
- [ ] Tela acesa durante a resposta. `warmUp()` quando o campo ganha foco. Rascunho sobrevive à troca de aba.
- [ ] Apagar conversa pede confirmação que diz o que some.

### T6: Tela das IAs
**Arquivos:** `ui/screens/{ModelsScreen,HubSheets}.kt`, `app/src/test/java/app/localllm/ModelsFlowTest.kt`.
- [ ] Título "IAs". Duas abas, "Instalar?" e "Melhor" (azul) continuam. `plain`, `tagline`, tamanho e espera em palavras.
- [ ] Simples: "Outras versões" recolhido, nome comum na frente. Avançado: lista aberta com o nome técnico.
- [ ] Instaladas: em uso, usar, apagar (confirmação diz quanto espaço volta). Terminal só no avançado.
- [ ] Nuvem: explica que as mensagens saem do celular e que é pago à parte; passo a passo da chave; mostrar e esconder a chave.
- [ ] Busca (Hugging Face e Ollama) só no avançado, com estados de vazio, erro e sem internet.

### T7: Ajustes e Ajuda
**Arquivos:** `ui/screens/SettingsScreen.kt`, novo `ui/screens/HelpSection.kt`, `app/src/test/java/app/localllm/SettingsFlowTest.kt`.
**Assinatura:** `SettingsScreen(app: LocalLlmApp, chat: ChatViewModel)`.
- [ ] Ordem: Aparência; Internet; Respostas; Memória; Conversas; Ajuda; Modo avançado; Sobre.
- [ ] Respostas: tamanho Curta 256, Média 1024, Longa 3072; jeito Precisa 0,3, Equilibrada 0,7, Criativa 1,0; pensar antes;
  "Como a IA deve agir", com Restaurar. Valor fora das opções aparece como "Personalizado".
- [ ] Avançado: temperatura, tamanho máximo, contexto, núcleos, motor, CPU seguro, dados do celular, cada um com uma frase.
- [ ] Ajuda: 8 perguntas (O que é uma IA? Ela pode errar? Precisa de internet? Alguém lê o que escrevo? Por que demora?
  Quanto espaço ocupa? O que é o modo avançado? O app fechou sozinho, e agora?).

### T8: Velocidade e Terminal
**Arquivos:** `ui/screens/{BenchScreen,TerminalScreen}.kt`, `bench/Bench.kt`, `terminal/*`, testes.
- [ ] Título "Velocidade". Botão "Testar". Veredito em palavras (leitura humana: cerca de 4 palavras por segundo), depois os
  números com explicação.
- [ ] "Achar a melhor configuração": testa 2, 4 e 6 núcleos (até os rápidos do aparelho), curto, e guarda em `settings.threads`.
- [ ] Teclas e abas do terminal com 48 dp; textos citam a aba "IAs"; `help` explica cada comando em uma linha.

### T9: Moldura do app
**Arquivos:** `MainActivity.kt`, `AndroidManifest.xml`, `app/src/main/baseline-prof.txt`, `CrashReport.kt`, `LocalLlmApp.kt`.
- [ ] Abas: Chat, IAs, Ajustes; no avançado também Velocidade e Terminal. Desligar o avançado estando em uma aba que some
  leva ao Chat. O app sempre abre no Chat. Voltar em outra aba volta ao Chat.
- [ ] Fechamento inesperado: cartão no Chat em palavras simples, "Ver detalhes", "Copiar", "Dispensar".
- [ ] Vidro desligado com `powerSaveOn()`. Estado de rolagem de cada aba sobrevive à troca.
- [ ] Tire `largeHeap`. Perfil de inicialização: `HSPLapp/localllm/**->**(**)**` e `Lapp/localllm/**;`.

## Onda 3
- [ ] `ScreenshotTest` atualizado: simples e avançado, 4 temas; 320 dp com fonte 200% no tema escuro.
- [ ] Revisões independentes: código, texto e acessibilidade. Correções.
- [ ] Suíte inteira, prints, `jni-smoke`, modelos reais, APK de release. README atualizado.
- [ ] Push, Actions verde, link do APK.
