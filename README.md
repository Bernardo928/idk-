# LocalLLM

App Android que roda LLMs **no próprio celular**, offline, só com CPU.

- **Chat** com streaming, histórico por modelo e velocidade em tokens/s.
- **Modelos**: os 2 recomendados (**Qwen3.5 4B** e **Gemma 4 E2B**, ambos Apache-2.0, escolhidos para 8 GB de RAM sem GPU) aparecem como 2 abas com o botão **Instalar?**. Cada um mostra todas as quantizações, e a recomendada ganha a pílula azul **Melhor**.
- **Terminal isolado por modelo** (bibliotecas de terminal do Termux): cada modelo tem pasta, HOME, histórico, variáveis e ajustes próprios.
- **Temas**: Claro, **Escuro (padrão)**, Cinza e OLED (preto puro, para economizar bateria em telas OLED/AMOLED).
- **Economia de dados** 🍃 ligada por padrão: downloads só no Wi-Fi, a não ser que você confirme.
- **Modo leve** para celulares com pouca RAM, e **Magnitude** como motor experimental (veja abaixo).

## Baixar o APK

O APK é compilado no GitHub Actions (workflow **Android APK**):

1. Abra a aba **Actions** do repositório.
2. Entre na execução mais recente do workflow **Android APK**.
3. Baixe o artifact **LocalLLM-apk** e instale o `LocalLLM-arm64.apk`.

Tags `v*` também publicam o APK numa Release.

Requisitos: Android 8.0+ e processador **arm64** (quase todo celular atual).

## Modelos padrão

| Modelo | Melhor em 8 GB | Arquivo | Por quê |
| --- | --- | --- | --- |
| Qwen3.5 4B | Q4_K_M | 2,74 GB | O 4B mais recomendado para 8 GB em 2026. Pode mostrar o raciocínio (fica recolhido no chat). |
| Gemma 4 E2B | Q4_K_M | 3,11 GB | Calcula como 2B, então é rápido. O arquivo é maior por causa dos embeddings por camada. |

Os tamanhos e links são conferidos no CI (job `check-models`).

## Como a pílula "Melhor" é escolhida

Num celular, gerar cada token é limitado pela velocidade da memória: arquivo maior = resposta mais lenta. Por isso a regra mira o ponto ideal para a sua RAM, e não o maior arquivo que cabe:

| RAM do aparelho | Melhor |
| --- | --- |
| 12 GB ou mais | Q5_K_M |
| 8 GB | Q4_K_M |
| 6 GB | Q4_0 (o llama.cpp reempacota para ARM e roda mais rápido) |
| menos de 6 GB | Q3_K_M |

O Modo leve desce um nível. Se a escolhida não couber em 60% da RAM (pesos + memória da conversa + folga), vale a próxima menor que couber. Código: `app/src/main/java/app/localllm/models/QuantAdvisor.kt`.

## Terminal

Aba **Terminal**, escolha o modelo. Comandos:

```
help                 lista os comandos
info                 detalhes do modelo, RAM e CPU
quant                quantizações (★ = Melhor)
pull Q5_K_M          baixa outra quantização deste modelo
pull <url .gguf>     baixa qualquer GGUF do Hugging Face como novo modelo
run <texto>          uma resposta
chat                 conversa contínua no terminal
bench                mede tokens/s
set temp 0.5         ajustes só deste modelo (temp, ctx, system)
rm_model --yes       apaga os arquivos do modelo
```

Comandos do Android (`ls`, `cat`, `du`…) também funcionam. O isolamento é por pasta e ambiente: um container real exige root.

Exemplo para adicionar um modelo:

```
pull https://huggingface.co/<usuario>/<repo>/resolve/main/<arquivo>-Q4_K_M.gguf
```

## Magnitude (experimental)

O [Magnitude](https://github.com/magnitudedev/magnitude) é um motor de inferência para macOS, Windows e Linux. **Ele não tem suporte oficial a Android.** O workflow `magnitude-android.yml` tenta compilá-lo para arm64 Android. Para incluir no APK, rode o workflow **Android APK** manualmente com a opção *Tentar compilar o Magnitude*. Se a compilação funcionar, o app mostra o motor "Magnitude (experimental)" em Ajustes. Se falhar, o log fica salvo como artifact e o APK sai só com o llama.cpp.

O **Modo leve** traz para o llama.cpp a ideia principal do Magnitude para pouca RAM: ler pesos do armazenamento sob demanda (`lazy_mode`), sem cópia extra dos pesos, e memória da conversa em 8 bits.

## Compilar localmente

```bash
git clone --recurse-submodules https://github.com/bernardo928/idk-.git
```

```bash
./gradlew :app:assembleRelease
```

Precisa do Android SDK 36, NDK 29.0.13113456 e CMake 3.31.6.

## Testes

- `./gradlew :app:testDebugUnitTest`: regra da pílula Melhor, economia de dados, parser do terminal.
- `tools/jni-smoke/run.sh`: compila a ponte JNI contra o llama.cpp no PC e roda um modelo minúsculo (modo normal e leve).

## Licenças

Veja `NOTICE`. llama.cpp (MIT), Termux terminal-view/terminal-emulator (Apache 2.0), Magnitude (Apache 2.0). Cada modelo tem a sua licença (mostrada no app).
