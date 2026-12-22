# App para todos: design

## Intenção
Uma pessoa que nunca ouviu falar de inteligência artificial instala o app, toca em um botão e conversa,
sem encontrar uma palavra que não entenda. Quem já usa o app não perde nada: Velocidade, Terminal,
versões do modelo e ajustes técnicos continuam lá, atrás do "Modo avançado".

## Problemas medidos (22/12/2026, modelos reais no computador de testes)
1. **Conversa corrompida no Qwen.** A partir da 2ª mensagem o modelo recebe ` manda 3 emojis…`: somem o fim da
   resposta anterior, a marca "usuário" e o começo do texto. Causa: `common_chat_format_single` corta o texto novo
   pelo tamanho do histórico, e o template do Qwen reescreve o histórico.
2. **Fim de resposta fora do contexto**, nos dois modelos.
3. **Raciocínio sempre ligado.** O Gemma gastou a maior parte de 487 tokens pensando em inglês. O limite de 512
   inclui o raciocínio, então a pessoa pode ficar sem resposta.
4. **RAM dobrada.** 2,6 GB do arquivo mapeado mais 1,6 GB da cópia otimizada.
5. **Descarga da RAM nunca acontece no Android 14+**: os avisos usados deixaram de ser enviados.
6. "Nova conversa" apaga tudo sem avisar; não há histórico.
7. Resposta cortada no limite não avisa; resposta vazia vira bolha vazia.
8. Download diz "Esperando Wi-Fi" para qualquer espera; não confere espaço livre; não mostra tempo.
9. A tela de conversa inteira é redesenhada 30 vezes por segundo durante a resposta.
10. Vocabulário técnico em todas as telas.

## Abordagens
- **A. Só trocar os textos.** Barato, mas cinco abas técnicas continuam na frente do iniciante.
- **B. Tirar as partes técnicas.** Simples, mas remove o que o dono do app pediu.
- **C. Modo avançado (escolhida).** Instalação nova: Chat, IAs, Ajustes. Ligado: também Velocidade e Terminal.
  Quem já tem um modelo instalado começa com ele ligado.

## O que a pessoa vê
**Primeira vez (aba Chat, sem IA instalada).** Explica em duas frases o que é e que funciona sem internet. Botão
"Baixar e começar", com o tamanho. Durante o download: progresso, tempo restante e "Pode sair do app". Ao terminar:
perguntas prontas para tocar. Não há etapas nem alerta na abertura.

**Chat.** Esquerda: "Conversas" (lista, abrir, apagar). Centro: nome da IA, toca para trocar. Direita: nova
conversa, sem apagar a atual. Resposta com formatação (negrito, listas, títulos, código). Embaixo da última
resposta: Copiar, Refazer e, se foi cortada, Continuar. Estados: "Abrindo a IA", "Lendo sua mensagem",
"Pensando", "Escrevendo". Trocar de IA mantém a conversa.

**IAs.** Mantém as duas abas, o botão "Instalar?" e a pílula azul "Melhor". Descrição em linguagem comum. Outras
versões ficam recolhidas no modo simples, com nome comum na frente e o técnico ao lado.

**Ajustes.** Aparência; Internet (Economia de dados com a folha verde); Respostas (tamanho, jeito, pensar antes,
personalidade); Memória; Conversas (apagar tudo); Ajuda (perguntas e respostas); Modo avançado e, com ele ligado,
as opções técnicas.

**Velocidade (avançado).** Veredito em palavras ("Mais rápido do que você lê"), números depois. Encontra e guarda a
melhor quantidade de núcleos.

**Fechamento inesperado.** Cartão no Chat com "Ver detalhes" e "Copiar", em vez de alerta na abertura.

## Regras de texto
Português do Brasil. Frase curta, "você", botão começa com verbo, um termo por coisa. Palavras permitidas: IA,
conversa, resposta, baixar, instalar, memória. Só no modo avançado, sempre com explicação: tokens, quantização,
contexto, temperatura, threads, GGUF, motor. Erro diz o que houve e o que fazer.

## Motor
- Recebe a conversa inteira a cada resposta, monta com o template do modelo e reaproveita o prefixo já lido. Modelos
  que não conseguem apagar só o fim da memória (Qwen3.5) usam um ponto de restauração.
- Conversa maior que o espaço: saem as mensagens mais antigas, nunca a personalidade nem a última pergunta.
- `think` liga ou desliga o raciocínio. Parar interrompe também a leitura. Todo fim informa o motivo.
- Temperatura e núcleos mudam sem recarregar o modelo.
- Depois de carregar, devolve ao sistema as páginas do arquivo já copiadas.
- Em segundo plano e sem uso por 2 minutos, ou se o sistema pedir, descarrega.
- Uma geração por vez: chat, terminal e teste de velocidade esperam a vez.

## Limites
Sem dependência nova. minSdk 26, só arm64. Vidro só na camada flutuante, desligado no modo leve, no tema OLED e na
economia de bateria do sistema. Contraste mínimo 4,5:1, alvo de toque 48 dp, fonte do sistema até 200%, estado nunca
só por cor. Conversas antigas são migradas, nunca perdidas.

## Fora do escopo
Voz, imagens, inferência na GPU, sincronização, outro nome para o app (decisão do dono).

## Risco aberto
O fechamento com sinal 9 no RedMagic 11 Pro+ não foi reproduzido. Menos RAM e a correção do contexto reduzem duas
hipóteses, mas só um teste no aparelho confirma.
