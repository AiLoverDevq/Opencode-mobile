> **Histórico dos PRs #1/#2.** A entrega atual usa o próprio DEX original como
> host visual, não a reconstrução abaixo. Consulte [ORIGINAL_UI.md](ORIGINAL_UI.md).

# Recuperação do APK 0.8.0

Entrada: APK da raiz no commit `92cf262aaf8aee923bc43238b9f76513ffd5595c`.
Ferramentas: JADX 1.5.3 `--export-gradle`; apktool 2.7.0 `d`.
O hash do original está em APK-SHA256.txt. O APK original não foi modificado.

## O que foi recuperado

- Manifesto: pacote `dev.openport.mobile`, minSdk 26, target/compile 35,
  versão 8 / 0.8.0; MainActivity e AlpineCallback; INTERNET e Termux RUN_COMMAND.
- Todos os prompts, licenças, rootfs Alpine e bibliotecas nativas são os bytes
  extraídos, sem dex incorporado ou dependência do APK para executar o novo build.
- Ícone vetorial extraído.
- Contratos de provedores OpenAI, Anthropic, Gemini de `m1.C0594d.b/c`.
  OpenRouter/Console/Go continuam via protocolo OpenAI e endpoint configurável.
- Workspace: confinamento canônico, UTF-8, 512 KiB, gravação atômica e edição
  com contexto único de `m1.i2.l/m/n`. R8 mesclou esta classe com código de layout.
- Callback Termux de `dev.openport.mobile.AlpineCallback` e registro `m1.AbstractC0606h`.
- Schemas read/write/edit/glob/grep/todo/alpine do construtor `m1.C0594d`.

## Por que reconstruir em Java legível

JADX termina com 28 erros; `m1.C0594d.d` (loop do agente) é um
`UnsupportedOperationException("Method not decompiled")`; a UI Compose foi
transformada pelo compilador/R8 em centenas de lambdas e classes mescladas.
Não é honesto dizer que o fonte Kotlin original foi restaurado.
Reescrevemos os métodos a partir dos contratos observáveis recuperados,
com nomes descritivos e testes. Nenhuma classe de biblioteca ofuscada é
copiada para o conjunto compilado. A UI usa os widgets Android da plataforma,
em vez de recompilar a implementação interna descompilada de Compose.

## Diferenças conhecidas da primeira reconstrução (histórico do PR 1)

- UI de chat/arquivos/conexão reconstruída, não réplica visual da UI Compose.
- Sem streaming de tokens (respostas completas), seletor/importação de pasta SAF,
  patch multi-arquivo, seleção automática de prompts por modelo ou migração completa
  do estado antigo. Esses recursos não são alegados como recuperados.
- `task` do original era investigação somente leitura. A implementação renovada
  é apresentada no PR seguinte, junto do terminal integrado e webfetch.
- Busca limitada a 200 resultados, 10 mil arquivos e profundidade 24;
  os parâmetros opcionais avançados do APK ainda não foram todos repostos.
- A API é real/configurável, mas nenhum provedor pago foi chamado para validação.
- Binários Alpine/nativos preservados; o primeiro PR mantém o caminho Termux.

## Licenças

`assets/OPENCODE-LICENSE.txt` (MIT) e `assets/licenses/*` preservados.
O APK contém PRoot GPL-2.0, talloc e libandroid-shmem; conservar os avisos
não substitui fornecer os fontes correspondentes exigidos pelas licenças.
A procedência exata/patches do PRoot e a oferta de fontes do distribuidor original
não são verificáveis somente pelo APK. Não atribuímos licença MIT a todo o app.

## Rodada de melhorias (PR 2)

TerminalSession/ProcessRunner implementam console persistente e execução limitada.
LocalRuntime/RootfsInstaller ativam os binários preservados com extração offline e
smoke test no dispositivo; os três arquivos Alpine são realmente extraídos nos testes JVM.
HarnessTools/ChildSessions adicionam bash, webfetch e sessões Explore sem privilégios de escrita.
A UI de WorkbenchActivity é nova e usa os tokens de DESIGN.md. Read ganhou paginação.
O transporte Gemini preserva partes opacas/thoughtSignature entre chamadas de ferramentas.
Os avisos/licenças e limitações de procedência dos binários continuam se aplicando.

Novas dependências não são código descompilado: Apache Commons Compress 1.27.1 e
suas dependências transitivas (Commons IO/Codec/Lang) são resolvidas por Gradle/Maven
Central sob Apache-2.0; seus avisos são preservados no empacotamento. Veja também
`assets/licenses/Apache-2.0.txt`.
